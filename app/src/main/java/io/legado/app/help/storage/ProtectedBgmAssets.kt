package io.legado.app.help.storage

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable

/** One actual mutation authority shared with the existing local audio import/delete
 * and backup/restore. Never hold it across network, UI, or playback activity. */
internal object BgmAssetOwnership {
    private val mutex=Mutex()
    suspend fun <T> withOperation(block:suspend()->T):T=mutex.withLock{block()}
}

/** User-owned, already managed local audio only. No external paths, download,
 * historic playback assignment or synthesis. Protected inner archive only. */
internal object ProtectedBgmAssets {
    const val DIRECTORY="readAloudAudioAssetsV1"
    private const val MANIFEST="manifest.json"
    private const val MAX_FILE=512L*1024*1024
    private const val MAX_TOTAL=8L*1024*1024*1024
    private const val MAX_METADATA=16L*1024*1024
    private const val MAX_TRACKS=4096
    private const val RESERVE=256L*1024*1024
    private val types=setOf(ReadAloudBgmTrack.TYPE_BGM,ReadAloudBgmTrack.TYPE_SFX)
    private val extensions=setOf("mp3","wav","m4a","aac","ogg","flac")
    private val hex32=Regex("[0-9a-f]{32}")
    private val hex64=Regex("[0-9a-f]{64}")

    data class Asset(val assetType:String,val trackId:Long,val md5:String,val sha256:String,
                     val bytes:Long,val extension:String)
    data class Manifest(val version:Int,val snapshotSha256:String,val assets:List<Asset>)
    data class Preview(val present:Boolean,val available:Boolean,val fingerprint:String,val count:Int,
                       val blockedReason:String?=null,val catalogueProof:String="",val complete:Boolean=false)
    data class Outcome(val applied:Int,val complete:Boolean,val pending:Boolean)
    private data class Input(val snapshot:ExtendedFeatureBackup.ReadAloudBgmBackupSnapshot,val manifest:Manifest)
    private data class Digest(val md5:String,val sha256:String,val bytes:Long)
    private data class Owned(val canonical:File,val dev:Long,val ino:Long,val digest:Digest)

    private fun bytesHex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private fun sha(text:String)=bytesHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
    private fun digestValue(value:Any)=sha(GSON.toJson(value))
    private fun validType(type:String)=type in types
    private fun safeDirectory(file:File):File{
        require(file.isDirectory&&file.absoluteFile==file.canonicalFile&&OsConstants.S_ISDIR(Os.lstat(file.absolutePath).st_mode))
        return file
    }
    private fun ownedDirectory(file:File):File{
        if(!file.exists()){
            safeDirectory(checkNotNull(file.parentFile))
            require(file.mkdir())
        }
        return safeDirectory(file)
    }
    private fun root(filesDir:File,type:String,create:Boolean=false):File{
        require(validType(type))
        val parent=File(safeDirectory(filesDir.canonicalFile),"readAloudAudio")
        require(parent.absoluteFile==parent.canonicalFile)
        if(create)ownedDirectory(parent) else safeDirectory(parent)
        val child=File(parent,type)
        return if(create)ownedDirectory(child)else safeDirectory(child)
    }
    private fun mediaFile(filesDir:File,track:ReadAloudBgmTrack):File {
        val folder=root(filesDir,track.assetType)
        val file=File(track.filePath)
        val platformDeclared=File(File(filesDir.absoluteFile,"readAloudAudio"),track.assetType)
        require(file.isAbsolute&&(file.parentFile==folder||file.parentFile==platformDeclared))
        // Android may expose the platform's filesDir through its own alias.
        // Only that exact known root is allowed, never an arbitrary path or
        // symlink within the managed audio subtree.
        val canonical=File(folder,file.name)
        require(file.canonicalFile==canonical&&OsConstants.S_ISREG(Os.lstat(file.absolutePath).st_mode))
        return canonical
    }
    private fun extension(track:ReadAloudBgmTrack):String =
        track.fileName.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT).also{require(it in extensions)}
    private fun regular(file:File):android.system.StructStat {
        require(file.absoluteFile==file.canonicalFile)
        return Os.lstat(file.absolutePath).also{
            require(OsConstants.S_ISREG(it.st_mode)&&it.st_size in 1..MAX_FILE)
        }
    }
    private fun identity(a:android.system.StructStat,b:android.system.StructStat)=
        a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_size==b.st_size&&a.st_mtime==b.st_mtime
    /** Exact no-follow descriptor, stream both hashes without buffering media. */
    private fun readAsset(file:File,checkCancelled:()->Unit,out:FileOutputStream?=null):Digest {
        val initial=regular(file)
        val fd=Os.open(file.absolutePath,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW,0)
        val descriptor=try{
            require(identity(initial,Os.fstat(fd)))
            ParcelFileDescriptor.dup(fd)
        }finally{Os.close(fd)}
        val md5=MessageDigest.getInstance("MD5")
        val sha=MessageDigest.getInstance("SHA-256")
        var total=0L
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use{input->
            val buffer=ByteArray(128*1024)
            while(true){
                checkCancelled()
                val count=input.read(buffer);if(count<0)break
                total+=count;require(total<=initial.st_size&&total<=MAX_FILE)
                md5.update(buffer,0,count);sha.update(buffer,0,count)
                out?.write(buffer,0,count)
            }
            require(total==initial.st_size&&identity(initial,Os.fstat(input.fd)))
        }
        require(identity(initial,regular(file)))
        return Digest(bytesHex(md5.digest()),bytesHex(sha.digest()),total)
    }
    /** Actual Android demuxer proves an audio stream rather than trusting suffix,
     * MD5 alone, or a claimed duration. No decoder/player/network invocation. */
    private fun mediaReadable(file:File):Boolean {
        val before=regular(file)
        val fd=Os.open(file.absolutePath,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW,0)
        var media:MediaExtractor?=null
        try {
            val extractor=MediaExtractor().also{media=it}
            if(!identity(before,Os.fstat(fd)))return false
            extractor.setDataSource(fd)
            var audio=-1
            for(i in 0 until extractor.trackCount){
                val format=extractor.getTrackFormat(i)
                val mime=format.getString(MediaFormat.KEY_MIME).orEmpty()
                if(mime.startsWith("video/"))return false
                if(audio<0&&mime.startsWith("audio/"))audio=i
            }
            if(audio<0)return false
            extractor.selectTrack(audio)
            return extractor.sampleTime>=0L&&identity(before,Os.fstat(fd))&&identity(before,regular(file))
        }finally{try{media?.release()}finally{Os.close(fd)}}
    }
    private fun createNew(target:File,source:File,expected:Digest?,checkCancelled:()->Unit):Owned {
        safeDirectory(checkNotNull(target.parentFile))
        require(target.absoluteFile==target.canonicalFile&&!target.exists())
        val fd=Os.open(target.absolutePath,OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW,384)
        val initial=try{Os.fstat(fd)}catch(t:Throwable){Os.close(fd);throw t}
        val descriptor=try{ParcelFileDescriptor.dup(fd)}finally{Os.close(fd)}
        var success=false
        try {
            val actual=ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use{out->
                require(OsConstants.S_ISREG(initial.st_mode))
                val read=readAsset(source,checkCancelled,out);out.fd.sync();read
            }
            require(expected==null||expected==actual)
            val final=regular(target)
            require(initial.st_dev==final.st_dev&&initial.st_ino==final.st_ino)
            require(readAsset(target,checkCancelled)==actual)
            success=true
            return Owned(target,final.st_dev,final.st_ino,actual)
        }finally{
            if(!success)runCatching{
                // Only remove our exclusive created inode, never a replacement.
                val now=Os.lstat(target.absolutePath)
                if(target.absoluteFile==target.canonicalFile&&initial.st_dev==now.st_dev&&initial.st_ino==now.st_ino)
                    target.delete()
            }
        }
    }
    private fun ownedStill(owned:Owned):Boolean=runCatching{
        val stat=regular(owned.canonical)
        stat.st_dev==owned.dev&&stat.st_ino==owned.ino&&readAsset(owned.canonical,{})==owned.digest
    }.getOrDefault(false)
    private fun syncDir(dir:File){
        val path=safeDirectory(dir).absolutePath
        val before=Os.lstat(path)
        val f=Os.open(path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW,0)
        try{
            val actual=Os.fstat(f)
            require(OsConstants.S_ISDIR(actual.st_mode)&&actual.st_dev==before.st_dev&&actual.st_ino==before.st_ino)
            Os.fsync(f)
        }finally{Os.close(f)}
    }
    private fun validateSnapshot(snapshot:ExtendedFeatureBackup.ReadAloudBgmBackupSnapshot){
        require(snapshot.groups.size<=MAX_TRACKS&&snapshot.tracks.size<=MAX_TRACKS)
        require(snapshot.groups.all{it.id>0&&validType(it.assetType)&&it.name.isNotBlank()&&it.name.length<=4096})
        require(snapshot.groups.map{it.id}.distinct().size==snapshot.groups.size)
        val groups=snapshot.groups.associate{it.id to it.assetType}
        require(snapshot.tracks.all{it.id>0&&validType(it.assetType)&&
            (it.groupId==0L||groups[it.groupId]==it.assetType)&&it.defaultVolume.isFinite()&&
            it.defaultVolume in 0f..1f&&it.durationMs>=0&&it.name.length<=4096&&it.fileName.length<=4096&&it.tags.length<=65536})
        require(snapshot.tracks.map{it.id}.distinct().size==snapshot.tracks.size)
    }
    /** Called with same captured snapshot and real manager ownership. */
    fun export(filesDir:File,innerStage:File,snapshot:ExtendedFeatureBackup.ReadAloudBgmBackupSnapshot,
               checkCancelled:()->Unit={}){
        if(snapshot.groups.isEmpty()&&snapshot.tracks.isEmpty()&&snapshot.assignmentCaches.isEmpty())return
        validateSnapshot(snapshot)
        val raw=GSON.toJson(snapshot)
        require(raw.toByteArray(Charsets.UTF_8).size.toLong()<=MAX_METADATA)
        val stage=File(safeDirectory(innerStage),DIRECTORY);require(!stage.exists());ownedDirectory(stage)
        val blobs=ownedDirectory(File(stage,"blobs"))
        val assets=mutableListOf<Asset>()
        val known=linkedMapOf<String,Digest>()
        var total=0L;var totalRead=0L
        snapshot.tracks.forEach{track->
            checkCancelled()
            val checksum=track.checksum.lowercase(java.util.Locale.ROOT)
            require(checksum.matches(hex32))
            val source=mediaFile(filesDir,track)
            val size=regular(source).st_size
            totalRead=Math.addExact(totalRead,size);require(totalRead<=MAX_TOTAL)
            require(blobs.usableSpace>=size+RESERVE)
            val temp=File(blobs,"stage-${UUID.randomUUID()}")
            val copy=createNew(temp,source,null,checkCancelled)
            try{
                require(copy.digest.md5==checksum&&mediaReadable(temp))
                val d=copy.digest;val final=File(blobs,d.sha256)
                if(d.sha256 in known){
                    require(known[d.sha256]==d&&readAsset(final,checkCancelled)==d)
                    require(ownedStill(copy)&&temp.delete())
                }else{
                    total=Math.addExact(total,d.bytes);require(total<=MAX_TOTAL)
                    require(!final.exists()&&final.absoluteFile==final.canonicalFile)
                    // Only exclusive private stage names, no overwrite of live data.
                    require(temp.renameTo(final))
                    require(readAsset(final,checkCancelled)==d)
                    known[d.sha256]=d
                }
                assets+=Asset(track.assetType,track.id,d.md5,d.sha256,d.bytes,extension(track))
            }finally{
                if(temp.exists()&&ownedStill(copy))temp.delete()
            }
        }
        val manifest=Manifest(1,sha(raw),assets)
        val file=File(stage,MANIFEST)
        require(file.createNewFile())
        FileOutputStream(file).use{it.write(GSON.toJson(manifest).toByteArray(Charsets.UTF_8));it.fd.sync()}
        syncDir(blobs);syncDir(stage)
    }
    fun verifySnapshot(innerStage:File,checkCancelled:()->Unit={}){
        val dir=File(innerStage,DIRECTORY)
        if(!dir.exists()){
            require(!File(innerStage,ExtendedFeatureBackup.READ_ALOUD_BGM_FILE).exists())
            return
        }
        load(innerStage,verifyBlobs=true,checkCancelled=checkCancelled)
    }
    private fun text(file:File):String{
        val size=regular(file).st_size
        require(size<=MAX_METADATA)
        return file.readText(Charsets.UTF_8).also{require(it.toByteArray(Charsets.UTF_8).size.toLong()==size)}
    }
    private fun load(dir:File,verifyBlobs:Boolean,checkCancelled:()->Unit={}):Input {
        val root=safeDirectory(File(dir,DIRECTORY));val blobs=safeDirectory(File(root,"blobs"))
        require(root.list()?.toSet()==setOf(MANIFEST,"blobs"))
        val raw=text(File(dir,ExtendedFeatureBackup.READ_ALOUD_BGM_FILE))
        val snapshot=requireNotNull(GSONStrict.fromJson(raw,ExtendedFeatureBackup.ReadAloudBgmBackupSnapshot::class.java))
        validateSnapshot(snapshot)
        val manifest=requireNotNull(GSONStrict.fromJson(text(File(root,MANIFEST)),Manifest::class.java))
        require(manifest.version==1&&manifest.snapshotSha256==sha(raw)&&manifest.assets.size==snapshot.tracks.size)
        val byId=snapshot.tracks.associateBy{it.id}
        require(manifest.assets.map{it.trackId}.distinct().size==manifest.assets.size)
        val unique=manifest.assets.groupBy{it.sha256}
        require(blobs.list()?.toSet()==unique.keys)
        var total=0L;var declared=0L
        manifest.assets.forEach{a->
            checkCancelled()
            val row=checkNotNull(byId[a.trackId])
            require(a.assetType==row.assetType&&a.md5==row.checksum.lowercase(java.util.Locale.ROOT)&&
                a.md5.matches(hex32)&&a.sha256.matches(hex64)&&a.bytes in 1..MAX_FILE&&a.extension==extension(row))
            // Bound restored bytes even if one blob appears in many track rows.
            declared=Math.addExact(declared,a.bytes);require(declared<=MAX_TOTAL)
        }
        unique.forEach{(hash,entries)->
            val first=entries.first()
            require(entries.all{it.md5==first.md5&&it.bytes==first.bytes})
            total=Math.addExact(total,first.bytes);require(total<=MAX_TOTAL)
            val blob=File(blobs,hash)
            require(regular(blob).st_size==first.bytes)
            if(verifyBlobs){
                checkCancelled()
                require(readAsset(blob,checkCancelled)==Digest(first.md5,first.sha256,first.bytes)&&mediaReadable(blob))
            }
        }
        return Input(snapshot,manifest)
    }
    private fun groupProof(group:ReadAloudBgmGroup)=digestValue(group)
    private fun trackProof(track:ReadAloudBgmTrack,digest:Digest)=digestValue(listOf(track,digest))
    private fun targetFingerprint(db:AppDatabase):String=db.runInTransaction(Callable{
        val groups=db.readAloudBgmDao.groups();val tracks=db.readAloudBgmDao.tracks()
        require(groups.size<=MAX_TRACKS&&tracks.size<=MAX_TRACKS)
        var chars=0L
        groups.forEach{chars+=it.name.length.toLong()}
        tracks.forEach{chars+=it.name.length.toLong()+it.fileName.length+it.filePath.length+it.tags.length+it.checksum.length}
        require(chars<=MAX_METADATA/2)
        digestValue(listOf(groups,tracks))
    })
    fun preview(db:AppDatabase,filesDir:File,dir:File,archive:String,protectedArchive:Boolean,
        receiptFactory:()->RestoreIdentityReceipt,checkCancelled:()->Unit={}):Preview {
        val metadata=File(dir,ExtendedFeatureBackup.READ_ALOUD_BGM_FILE)
        val modern=File(dir,DIRECTORY)
        if(!metadata.isFile)return if(modern.exists())
            Preview(true,false,sha(archive),0,"现代音频清单缺少资料，保留原备份") else Preview(false,false,"",0)
        if(!protectedArchive||!modern.isDirectory)
            return Preview(true,false,sha(archive),0,"旧版或未认证音频资料，缺少可核验音频文件")
        return try{
            val input=load(dir,verifyBlobs=false,checkCancelled)
            val receipt=receiptFactory()
            val catalogue=targetFingerprint(db)
            val groups=db.readAloudBgmDao.groups();val tracks=db.readAloudBgmDao.tracks()
            val markers=mutableListOf<List<Any>>()
            var available=false;var all=true;var conflict=false
            val mappedGroups=hashMapOf<Long,Long>()
            input.snapshot.groups.forEach{group->
                checkCancelled()
                val old="${group.assetType}:${group.id}"
                val marked=receipt.hasMarker("group",old)
                val same=groups.filter{it.assetType==group.assetType&&it.name==group.name&&it.createdAt==group.createdAt}
                    .singleOrNull()
                val valid=marked&&same!=null&&receipt.allows("group",old,same.id.toString(),groupProof(same))
                markers.add(listOf("group",old,marked,valid))
                if(!valid)all=false
                if(valid&&same!=null){
                    mappedGroups[group.id]=same.id
                    if(same.copy(id=group.id)!=group)conflict=true
                }
                if(!marked)available=true
            }
            val digests=hashMapOf<Long,Digest?>()
            val localByChecksum=tracks.groupBy{it.assetType to it.checksum.lowercase(java.util.Locale.ROOT)}
            var checkedBytes=0L
            val sourceTracks=input.snapshot.tracks.associateBy{it.id}
            input.manifest.assets.forEach{asset->
                checkCancelled()
                val old="${asset.assetType}:${asset.trackId}"
                val marked=receipt.hasMarker("track",old)
                val matches=if(marked)localByChecksum[asset.assetType to asset.md5].orEmpty().filter{track->
                    if(track.id !in digests)digests[track.id]=try{
                        val file=mediaFile(filesDir,track)
                        checkedBytes=Math.addExact(checkedBytes,regular(file).st_size);require(checkedBytes<=MAX_TOTAL)
                        readAsset(file,checkCancelled)
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){null}
                    val d=digests[track.id]
                    d==Digest(asset.md5,asset.sha256,asset.bytes)&&receipt.allows("track",old,track.id.toString(),trackProof(track,checkNotNull(d)))
                }else emptyList()
                val match=matches.singleOrNull()
                val valid=match!=null
                if(match!=null){
                    val source=sourceTracks.getValue(asset.trackId)
                    val mapped=if(source.groupId==0L)0L else mappedGroups[source.groupId]
                    if(match.groupId!=mapped||match.copy(id=source.id,groupId=source.groupId,
                            filePath=source.filePath,enabled=source.enabled)!=source)conflict=true
                }
                markers.add(listOf("track",old,marked,valid))
                if(!valid)all=false
                if(!marked)available=true
            }
            require(targetFingerprint(db)==catalogue)
            val hasAssets=markers.isNotEmpty()
            Preview(true,available,digestValue(listOf(archive,input.manifest,catalogue,markers)),input.snapshot.tracks.size,
                if(input.snapshot.assignmentCaches.isNotEmpty())"历史播放映射仍待章节和当前音色验证"
                else if(conflict)"保留本机音频自定义资料；归档差异未覆盖"
                else if(!available&&!all)"先前音频资料已变化或提交记录无法核验，保留本机" else null,
                catalogue,hasAssets&&all&&!conflict)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Preview(true,false,sha(archive),0,"音频清单或本机目录无法核验")}
    }
    private fun sequence(db:AppDatabase,table:String):Long =
        db.query("SELECT seq FROM sqlite_sequence WHERE name=?",arrayOf<Any?>(table)).use{
            if(it.moveToFirst())it.getLong(0).also{n->require(n>=0)}else 0L
        }
    /** Exact existing player schema uses only trackId in these two arrays.
     * Preserve dangling local assignments, do not read arbitrary numeric text. */
    private fun nextTrackBase(db:AppDatabase,local:List<ReadAloudBgmTrack>):Long?=try{
        var largest=maxOf(sequence(db,"read_aloud_bgm_tracks"),local.maxOfOrNull{it.id}?:0L)
        var count=0;var bytes=0L
        db.query("SELECT CASE WHEN length(CAST(assignmentsJson AS BLOB))<=262144 THEN assignmentsJson ELSE NULL END FROM read_aloud_bgm_assignment_caches",
            emptyArray()).use{cursor->
            while(cursor.moveToNext()){
                require(++count<=100_000&&!cursor.isNull(0))
                val raw=cursor.getString(0);bytes+=raw.toByteArray(Charsets.UTF_8).size
                require(bytes<=32L*1024*1024)
                if(raw.isBlank())continue
                val root=org.json.JSONObject(raw)
                listOf("assignments","soundEffects").forEach{key->
                    if(!root.has(key))return@forEach
                    val rows=root.getJSONArray(key)
                    require(rows.length()<=16_384)
                    for(index in 0 until rows.length()){
                        val row=rows.getJSONObject(index)
                        val value=row.get("trackId")
                        require(value is Int || value is Long)
                        val id=(value as Number).toLong()
                        require(id>0)
                        largest=maxOf(largest,id)
                    }
                }
            }
        }
        largest.takeIf{it<=Long.MAX_VALUE-MAX_TRACKS}
    }catch(_:Exception){null}
    private fun nextGroupBase(db:AppDatabase,groups:List<ReadAloudBgmGroup>,tracks:List<ReadAloudBgmTrack>):Long?=try{
        maxOf(sequence(db,"read_aloud_bgm_groups"),groups.maxOfOrNull{it.id}?:0L,
            tracks.maxOfOrNull{it.groupId}?:0L).takeIf{it<=Long.MAX_VALUE-MAX_TRACKS}
    }catch(_:Exception){null}

    private data class TrackPlan(val source:ReadAloudBgmTrack,val digest:Digest,
                                 val match:ReadAloudBgmTrack?,val created:Owned?,val blocked:Boolean)
    /** One explicit selected archive scope. File IO outside Room transaction;
     * recheck local metadata snapshot and immutable inode ownership in Room. */
    suspend fun apply(db:AppDatabase,filesDir:File,dir:File,archive:String,expected:Preview,
        receiptFactory:()->RestoreIdentityReceipt,busy:()->Boolean,checkCancelled:()->Unit={}):Outcome =
        BgmAssetOwnership.withOperation{
        require(expected.present&&expected.available&&preview(db,filesDir,dir,archive,true,receiptFactory,checkCancelled)==expected)
        check(!busy())
        val input=load(dir,true,checkCancelled)
        val blobs=File(File(dir,DIRECTORY),"blobs")
        val owned=mutableListOf<Owned>()
        val dao=db.readAloudBgmDao
        val local=db.runInTransaction(Callable{dao.groups() to dao.tracks()})
        val localGroups=local.first;val localTracks=local.second
        val receipt=receiptFactory()
        val groupCandidates=input.snapshot.groups.associateWith{group->
            localGroups.filter{it.assetType==group.assetType&&it.name==group.name&&it.createdAt==group.createdAt}}
        val duplicateGroups=input.snapshot.groups.groupingBy{listOf(it.assetType,it.name,it.createdAt)}.eachCount()
        val groupAllowed=input.snapshot.groups.filter{group->
            val old="${group.assetType}:${group.id}"
            val candidates=groupCandidates.getValue(group)
            val match=candidates.singleOrNull()
            duplicateGroups[listOf(group.assetType,group.name,group.createdAt)]==1&&candidates.size<=1&&
                receipt.allows("group",old,match?.id?.toString(),match?.let(::groupProof))
        }.mapTo(hashSetOf()){it.id}
        val assets=input.manifest.assets.associateBy{it.trackId}
        val duplicates=input.manifest.assets.groupingBy{it.assetType to it.sha256}.eachCount()
        val digestCache=hashMapOf<Long,Digest?>()
        val localByChecksum=localTracks.groupBy{it.assetType to it.checksum.lowercase(java.util.Locale.ROOT)}
        var checkedBytes=0L
        fun checkedLocal(track:ReadAloudBgmTrack):Digest?{
            if(digestCache.containsKey(track.id))return digestCache[track.id]
            val result=try{
                val file=mediaFile(filesDir,track)
                checkedBytes=Math.addExact(checkedBytes,regular(file).st_size);require(checkedBytes<=MAX_TOTAL)
                readAsset(file,checkCancelled)
            }
                catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){null}
            digestCache[track.id]=result;return result
        }
        try{
            val plans=input.snapshot.tracks.map{track->
                checkCancelled()
                val old="${track.assetType}:${track.id}"
                val asset=assets.getValue(track.id)
                val digest=Digest(asset.md5,asset.sha256,asset.bytes)
                fun blocked()=TrackPlan(track,digest,null,null,true)
                if(track.groupId!=0L&&track.groupId !in groupAllowed)return@map blocked()
                val candidates=localByChecksum[track.assetType to asset.md5].orEmpty()
                val proven=candidates.filter{localTrack->checkedLocal(localTrack)==digest}
                val marked=receipt.hasMarker("track",old)
                val eligible=if(marked)proven.filter{receipt.allows("track",old,it.id.toString(),trackProof(it,digest))}
                    else proven
                val match=eligible.singleOrNull()
                if(marked&&match==null||eligible.size>1||
                    !marked&&proven.isNotEmpty()&&duplicates[asset.assetType to asset.sha256]!=1)return@map blocked()
                if(match!=null)return@map TrackPlan(track,digest,match,null,false)
                // Equal advertised checksum but invalid bytes/colliding local row is not identity.
                if(candidates.isNotEmpty())return@map blocked()
                val folder=root(filesDir,track.assetType,create=true)
                val name="restored-${sha("$archive:$old").take(40)}.${asset.extension}"
                val target=File(folder,name)
                if(target.exists())return@map blocked()
                require(folder.usableSpace>=asset.bytes+RESERVE)
                val created=createNew(target,File(blobs,asset.sha256),digest,checkCancelled)
                owned.add(created);require(mediaReadable(target));syncDir(folder)
                TrackPlan(track,digest,null,created,false)
            }
            checkCancelled();check(!busy())
            db.runInTransaction(Callable{
                require(targetFingerprint(db)==expected.catalogueProof)
                val fresh=receiptFactory()
                val groupMap=linkedMapOf<Long,Long>()
                var groupBase=nextGroupBase(db,localGroups,localTracks)
                var trackBase=nextTrackBase(db,localTracks)
                var applied=0;var pending=false
                input.snapshot.groups.forEach{group->
                    checkCancelled()
                    if(group.id !in groupAllowed){pending=true;return@forEach}
                    val old="${group.assetType}:${group.id}"
                    val match=groupCandidates.getValue(group).singleOrNull()
                    require(fresh.allows("group",old,match?.id?.toString(),match?.let(::groupProof)))
                    val result=match?:run{
                        val base=groupBase
                        if(base==null){pending=true;return@forEach}
                        val next=Math.addExact(base,1L);groupBase=next
                        group.copy(id=next).also{require(dao.insertRestoredGroup(it)==next)}
                    }
                    if(!fresh.hasMarker("group",old))fresh.record("group",old,result.id.toString(),groupProof(result))
                    groupMap[group.id]=result.id
                    if(match!=null&&match.copy(id=group.id)!=group)pending=true
                }
                val used=hashSetOf<Long>()
                plans.forEach{plan->
                    val track=plan.source
                    val old="${track.assetType}:${track.id}"
                    if(plan.blocked){pending=true;return@forEach}
                    val groupId=if(track.groupId==0L)0L else groupMap[track.groupId]?:run{pending=true;return@forEach}
                    val match=plan.match
                    require(fresh.allows("track",old,match?.id?.toString(),match?.let{trackProof(it,plan.digest)}))
                    if(match!=null){
                        if(!used.add(match.id)){pending=true;return@forEach}
                        if(!fresh.hasMarker("track",old))fresh.record("track",old,match.id.toString(),trackProof(match,plan.digest))
                        if(match.groupId!=groupId||match.copy(id=track.id,groupId=track.groupId,
                                filePath=track.filePath,enabled=track.enabled)!=track)pending=true
                        return@forEach
                    }
                    val created=checkNotNull(plan.created)
                    val actualFile=regular(created.canonical)
                    require(actualFile.st_dev==created.dev&&actualFile.st_ino==created.ino&&actualFile.st_size==created.digest.bytes)
                    val base=trackBase
                    if(base==null){pending=true;return@forEach}
                    val next=Math.addExact(base,1L);trackBase=next
                    val row=track.copy(id=next,groupId=groupId,filePath=created.canonical.absolutePath,enabled=false)
                    val id=dao.insertRestoredTrack(row);require(id==next)
                    val actual=checkNotNull(dao.track(id))
                    require(actual==row.copy(id=id))
                    fresh.record("track",old,id.toString(),trackProof(actual,plan.digest))
                    applied++
                }
                // Intent and readback receipts precede Room commit. Imported
                // files and groups remain dormant. Assignment cache is separate.
                fresh.finish()
                Outcome(applied,!pending,pending||input.snapshot.assignmentCaches.isNotEmpty()||
                    input.snapshot.tracks.any{it.enabled})
            })
        }finally{
            // Never remove an owned file if a committed row or ambiguous alias
            // references it; otherwise only our exact inode+bytes are removed.
            val current=runCatching{dao.tracks()}.getOrNull()
            if(current!=null)owned.forEach{file->
                runCatching{
                    if(current.none{it.filePath==file.canonical.absolutePath||
                            runCatching{File(it.filePath).canonicalFile==file.canonical}.getOrDefault(false)}&&ownedStill(file)){
                        file.canonical.delete();syncDir(checkNotNull(file.canonical.parentFile))
                    }
                }
            }
        }
    }

    /** Existing explicit local delete, only actual managed files, no arbitrary
     * old paths and no deletion of shared bytes referenced by surviving rows. */
    fun deleteManaged(filesDir:File,track:ReadAloudBgmTrack,surviving:List<ReadAloudBgmTrack>){
        runCatching{
            val path=mediaFile(filesDir,track)
            if(surviving.none{it.filePath==path.absolutePath||runCatching{File(it.filePath).canonicalFile==path}.getOrDefault(false)}){
                // Local deletion should still permit exact managed corrupt/empty
                // or oversize files, even though full backup refuses them.
                require(path.absoluteFile==path.canonicalFile&&OsConstants.S_ISREG(Os.lstat(path.absolutePath).st_mode))
                path.delete()
            }
        }
    }
}
