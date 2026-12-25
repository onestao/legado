package io.legado.app.help.storage

import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.Cache
import io.legado.app.help.ai.RoleCacheAtomicCommit
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AtomicByteFileStore
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import kotlinx.coroutines.CancellationException
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Actual private archive staging/normal CURRENT consumption. No source fetch,
 * AI, voice synthesis, speculative NEXT, or character writes. */
internal object RestoreRoleCacheReferences {
    const val EVIDENCE_FILE="restoreRoleCacheEvidenceV1.json"
    private const val PROOF_PREFIX="readaloud.role.local-proof.v1."
    private const val MAX_ROWS=4096
    private const val MAX_PROOF=256L*1024
    private const val MAX_METADATA=16L*1024*1024
    private const val MAX_PENDING=8L*1024*1024
    private const val MAX_QUEUE=512
    private const val MAX_QUEUE_BYTES=96L*1024*1024
    private val shaPattern=Regex("[0-9a-f]{64}")
    private val md5Pattern=Regex("[0-9a-f]{32}")

    data class Evidence(val rowKey:String,val proof:RestoreReadAloudCacheProjection.SourceProof,
                        val roles:List<RestoreReadAloudCacheProjection.RoleIdentity>)
    data class BackupSnapshot(val rows:List<AiReadAloudRoleCache>,val evidence:List<Evidence>)
    private data class Envelope(val version:Int,val evidence:List<Evidence>)
    private data class Archive(val rows:List<AiReadAloudRoleCache>,val evidence:Map<String,Evidence>)
    data class Preview(val present:Boolean,val valid:Boolean,val available:Int,val total:Int,val fingerprint:String,
                       val pendingReason:String?=null)
    data class StageResult(val queued:Int,val alreadyQueued:Int,val pending:Boolean)
    private data class RouteEvidence(val raw:String,val mapped:String,val http:RestoreIdentityPlan.HttpMapping,
                                     val plugins:ExtendedFeatureBackup.PluginIdentityMap)
    private data class Pending(val version:Int=1,val archive:String,val originalKey:String,
        val targetKey:String,val bookUrl:String,val origin:String,val originProof:String,val workKey:String,
        val row:AiReadAloudRoleCache,val proof:RestoreReadAloudCacheProjection.SourceProof,
        val targetScope:String,val roles:List<RestoreReadAloudCacheProjection.RoleMapping>,
        val routes:Map<Long,RouteEvidence>)
    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun proofKey(key:String)=PROOF_PREFIX+hash(key)
    private fun activeKey(key:String)="restore.identity.role-cache.active.v1."+hash(key)
    private fun activeDigest(db:AppDatabase,key:String):String?=
        db.cacheDao.getBoundedValue(activeKey(key),System.currentTimeMillis(),128)?.value?.takeIf{it.matches(shaPattern)}
    fun hasAppliedIndex(db:AppDatabase,row:AiReadAloudRoleCache):Boolean=
        activeDigest(db,row.cacheKey)?.let{it==RestoreReadAloudCacheProjection.rowDigest(row)}==true
    private fun targetKey(scope:String,index:Int,contentHash:String)=MessageDigest.getInstance("MD5")
        .digest("read-aloud-role-playback|$scope|$index|$contentHash|playback-v1".toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun facts(role:BookCharacter)=RestoreReadAloudCacheProjection.roleFactsDigest(
        RestoreReadAloudCacheProjection.RoleFacts(role.gender,role.identity,role.skills,role.attributes,role.appearance,
            role.personality,role.biography,role.speechRouteJson,role.autoCreated,role.source,
            role.roleLevel,role.voiceBindingPolicy,role.roleLevelSource))
    private fun identity(role:BookCharacter):RestoreReadAloudCacheProjection.RoleIdentity? {
        if(role.id<=0||!BookCharacter.validEntityUuid(role.entityUuid)||role.bookUrl.isBlank()||role.name.isBlank())return null
        return facts(role)?.let{RestoreReadAloudCacheProjection.RoleIdentity(role.id,role.entityUuid,role.bookUrl,role.name,it)}
    }
    private fun sourceProof(row:AiReadAloudRoleCache,current:RestoreReadAloudCacheProjection.Current,
                            content:RestoreReadAloudCacheProjection.ContentProof)=
        RestoreReadAloudCacheProjection.SourceProof(RestoreReadAloudCacheProjection.rowDigest(row),current.scope,current.chapterUrl,
            content,current.preprocessVersion,current.characterHash,current.voiceHash,true)

    /** Only an actually accepted CURRENT local row, actual paragraphs and
     * actual service guard are admissible. Strict projection self-check rejects
     * legacy payload, name-only roles, invalid offsets and stale state. */
    fun observeCurrent(db:AppDatabase,row:AiReadAloudRoleCache,paragraphs:List<String>,
        current:()->RestoreReadAloudCacheProjection.Current?,owner:()->Boolean) {
        try{
            val context=current()?:return
            if(!owner()||row.cacheKey!=targetKey(context.scope,context.chapterIndex,row.contentHash))return
            val content=RestoreReadAloudCacheProjection.contentProof(paragraphs)?:return
            val proof=sourceProof(row,context,content)
            val previous=db.cacheDao.getBoundedValue(proofKey(row.cacheKey),System.currentTimeMillis(),MAX_PROOF)?.value
            if(previous!=null&&runCatching{
                    GSONStrict.fromJson(previous,Evidence::class.java)?.proof==proof
                }.getOrDefault(false))return
            val roles=db.bookCharacterDao.characters(context.scope)
            if(roles.size>MAX_ROWS)return
            val identities=roles.mapNotNull(::identity)
            val map=identities.groupBy{it.id}.mapNotNull{(id,items)->
                val role=items.singleOrNull()?:return@mapNotNull null
                id to RestoreReadAloudCacheProjection.RoleMapping(id,id,role.uuid,role.scope,role.scope,role,role)
            }.toMap()
            val projected=RestoreReadAloudCacheProjection.project(row,proof,context,paragraphs,
                mapOf(context.scope to context.scope),map,false)
                as? RestoreReadAloudCacheProjection.Result.Candidate?:return
            val evidence=Evidence(row.cacheKey,proof,projected.expectedRoleMappings.map{it.source})
            val encoded=GSON.toJson(evidence)
            if(encoded.toByteArray(Charsets.UTF_8).size>MAX_PROOF)return
            // No write when exact source evidence is already present.
            if(db.cacheDao.getBoundedValue(proofKey(row.cacheKey),System.currentTimeMillis(),MAX_PROOF)?.value==encoded)return
            RoleCacheAtomicCommit.mutate(db,mapOf(row.cacheKey to row),{
                owner()&&current()==context
            }){
                if(projected.expectedRoleMappings.any{mapEntry->
                        db.bookCharacterDao.getCharacterByUuid(mapEntry.uuid)?.let(::identity)!=mapEntry.target
                    })return@mutate false
                db.cacheDao.insert(Cache(proofKey(row.cacheKey),encoded,0L));true
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){/* Normal local cache remains usable. */}
    }

    /** Called inside the same actual backup snapshot transaction as roles. */
    fun captureBackup(db:AppDatabase,originalRoles:List<BookCharacter>):BackupSnapshot {
        db.query("""SELECT count(*),COALESCE(sum(length(CAST(segmentsJson AS BLOB))+length(CAST(createdCharacterIdsJson AS BLOB))+length(CAST(mode AS BLOB))+length(CAST(lastError AS BLOB))+length(CAST(chapterTitle AS BLOB))+length(CAST(bookUrl AS BLOB))+length(CAST(chapterKey AS BLOB))),0)
                    FROM ai_read_aloud_role_caches WHERE status NOT IN ('running','pending')""",emptyArray()).use{
            require(it.moveToFirst()&&it.getInt(0)<=MAX_ROWS&&it.getLong(1)<=MAX_METADATA)
        }
        val rows=db.aiReadAloudRoleCacheDao.backupCommittedRows()
        require(rows.size<=MAX_ROWS&&GSON.toJson(rows).toByteArray(Charsets.UTF_8).size.toLong()<=MAX_METADATA)
        val original=originalRoles.groupBy{it.id}
        val rowMap=rows.associateBy{proofKey(it.cacheKey)}
        val proofs=mutableListOf<Evidence>();var total=0L
        db.query("""SELECT `key`,CASE WHEN length(CAST(value AS BLOB))<=? THEN value ELSE NULL END FROM caches
                    WHERE substr(`key`,1,length(?))=? ORDER BY `key` LIMIT 30001""",
            arrayOf<Any>(MAX_PROOF,PROOF_PREFIX,PROOF_PREFIX)).use{cursor->
            while(cursor.moveToNext()){
                val row=rowMap[cursor.getString(0)]?:continue
                if(cursor.isNull(1))continue
                val raw=cursor.getString(1)
                val e=runCatching{requireNotNull(GSONStrict.fromJson(raw,Evidence::class.java))}.getOrNull()?:continue
                if(e.rowKey!=row.cacheKey||e.proof.rowDigest!=RestoreReadAloudCacheProjection.rowDigest(row)||
                    e.roles.size>MAX_ROWS||e.roles.any{source->original[source.id]?.singleOrNull()?.let(::identity)!=source})continue
                total+=raw.toByteArray(Charsets.UTF_8).size;require(total<=MAX_METADATA)
                proofs.add(e)
            }
        }
        require(proofs.map{it.rowKey}.distinct().size==proofs.size)
        return BackupSnapshot(rows,proofs)
    }
    fun exportEvidence(dir:File,snapshot:BackupSnapshot,encrypt:(String)->String,decrypt:(String)->String){
        if(snapshot.evidence.isEmpty())return
        val raw=GSON.toJson(Envelope(1,snapshot.evidence))
        require(raw.toByteArray(Charsets.UTF_8).size.toLong()<=MAX_METADATA)
        val encoded=ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt)
        AtomicByteFileStore(File(dir,EVIDENCE_FILE)).writeVerified(encoded.toByteArray(Charsets.UTF_8)){
            decrypt(RestoreIdentityPlan.readBounded(it,24L*1024*1024))==raw
        }
    }
    private fun load(dir:File,decrypt:(String)->String):Archive {
        val rowsFile=File(dir,ExtendedFeatureBackup.AI_ROLE_CACHE_FILE)
        val proofFile=File(dir,EVIDENCE_FILE)
        if(!rowsFile.isFile){require(!proofFile.exists());return Archive(emptyList(),emptyMap())}
        val array=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(rowsFile,MAX_METADATA),
            Array<AiReadAloudRoleCache>::class.java)).toList()
        require(array.size<=MAX_ROWS&&array.map{it.cacheKey}.distinct().size==array.size)
        if(!proofFile.isFile)return Archive(array,emptyMap())
        val raw=decrypt(RestoreIdentityPlan.readBounded(proofFile,24L*1024*1024))
        require(raw.toByteArray(Charsets.UTF_8).size.toLong()<=MAX_METADATA)
        val e=requireNotNull(GSONStrict.fromJson(raw,Envelope::class.java))
        require(e.version==1&&e.evidence.size<=MAX_ROWS&&e.evidence.map{it.rowKey}.distinct().size==e.evidence.size)
        val rows=array.associateBy{it.cacheKey}
        e.evidence.forEach{item->
            val row=checkNotNull(rows[item.rowKey])
            require(item.proof.rowDigest==RestoreReadAloudCacheProjection.rowDigest(row)&&item.proof.committedCurrent&&
                item.proof.scope==row.bookUrl&&item.proof.chapterUrl==row.chapterKey&&item.proof.content.md5==row.contentHash&&
                item.roles.size<=MAX_ROWS&&item.roles.map{it.id}.distinct().size==item.roles.size)
        }
        return Archive(array,e.evidence.associateBy{it.rowKey})
    }
    fun preview(dir:File,archive:String,decrypt:(String)->String,protectedArchive:Boolean):Preview{
        val present=File(dir,ExtendedFeatureBackup.AI_ROLE_CACHE_FILE).exists()||File(dir,EVIDENCE_FILE).exists()
        if(!present)return Preview(false,true,0,0,"")
        if(!protectedArchive)return Preview(true,true,0,0,hash(archive),"旧版角色缓存缺少可验证当前章节证据，原资料保留")
        return try{
            val value=load(dir,decrypt)
            Preview(true,true,value.evidence.size,value.rows.size,hash(GSON.toJson(listOf(archive,value.evidence.values.map{it.proof.rowDigest}))),
                if(value.evidence.size!=value.rows.size)"部分旧角色缓存缺少当前章节证据，保留原备份"else null)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){Preview(true,false,0,0,hash(archive),"角色缓存或身份资料无法核验")}
    }

    private fun queue(q:File):File{
        val root=File(checkNotNull(q.parentFile).canonicalFile,q.name)
        require(q.canonicalFile==root) // only platform parent alias, never a queue symlink
        return File(root,"role-cache-v1")
    }
    private fun chapterDir(q:File,scope:String,index:Int)=File(queue(q),hash("$scope:$index"))
    private fun pendingFile(q:File,scope:String,index:Int,key:String)=File(chapterDir(q,scope,index),hash(key)+".pending")
    private fun safe(file:File)=file.absoluteFile==file.canonicalFile
    private fun receipt(db:AppDatabase,q:File,archive:String,encrypt:(String)->String,decrypt:(String)->String)=
        RestoreIdentityReceipt(db,q,archive,encrypt,decrypt,"role-cache")
    private fun readPending(file:File,decrypt:(String)->String):Pending {
        require(file.isFile&&safe(file))
        val raw=decrypt(RestoreIdentityPlan.readBounded(file,MAX_PENDING))
        require(raw.toByteArray(Charsets.UTF_8).size.toLong()<=MAX_PENDING)
        return requireNotNull(GSONStrict.fromJson(raw,Pending::class.java)).also{
            require(it.version==1&&it.archive.matches(shaPattern)&&it.targetKey.matches(md5Pattern)&&
                it.originalKey==it.row.cacheKey&&it.proof.rowDigest==RestoreReadAloudCacheProjection.rowDigest(it.row))
        }
    }
    private fun pendingProof(pending:Pending)=hash(GSON.toJson(pending))
    private fun queueFiles(q:File):List<File>{
        val dir=queue(q)
        if(!dir.exists())return emptyList()
        require(dir.isDirectory&&safe(dir))
        val children=checkNotNull(dir.listFiles())
        require(children.size<=MAX_QUEUE)
        val files=children.flatMap{child->
            require(child.isDirectory&&safe(child)&&child.name.matches(shaPattern))
            checkNotNull(child.listFiles()).onEach{file->
                require(file.isFile&&safe(file)&&file.name.matches(Regex("[0-9a-f]{64}\\.pending")))
            }.toList()
        }
        require(files.size<=MAX_QUEUE&&files.sumOf{it.length()}<=MAX_QUEUE_BYTES)
        return files
    }
    private fun routeEvidence(db:AppDatabase,old:String,http:RestoreIdentityPlan.HttpMapping,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,prefs:Map<String,*>):RouteEvidence? {
        if(old.isBlank())return RouteEvidence("","",RestoreIdentityPlan.HttpMapping(),ExtendedFeatureBackup.PluginIdentityMap())
        val mapped=RestoreMappedReferences.mapRoute(db,old,http,plugins,installed,prefs)?:return null
        val rawId=old.toLongOrNull()
        val node=if(rawId==null)runCatching{requireNotNull(GSONStrict.fromJson(old,com.google.gson.JsonObject::class.java))}.getOrNull()else null
        val type=if(rawId!=null)"http" else node?.get("engineType")?.asString
        if(type=="http"){
            val id=rawId?:node?.get("engineValue")?.asString?.toLongOrNull()?:return null
            val target=http.exact[id]?:return null
            val proof=http.targetProofs[target]?:return null
            return RouteEvidence(old,mapped,RestoreIdentityPlan.HttpMapping(mapOf(id to target),targetProofs=mapOf(target to proof)),
                ExtendedFeatureBackup.PluginIdentityMap())
        }
        if(type!="plugin")return null
        val obj=node?:return null
        val code=obj.get("engineValue")?.asString?.trim()?.lowercase()?:return null
        val target=plugins.engineCodes[code]?:return null
        val tone=obj.get("toneID")?.asString?.takeIf{it.isNotBlank()}?:obj.get("toneId")?.asString?:return null
        val speaker=db.ttsPluginDao.getSpeaker(target,tone)?:return null
        val sourceSpeaker=plugins.speakerIds.filterValues{it==speaker.id}.keys.singleOrNull()?:return null
        return RouteEvidence(old,mapped,RestoreIdentityPlan.HttpMapping(),ExtendedFeatureBackup.PluginIdentityMap(
            engineCodes=mapOf(code to target),speakerIds=mapOf(sourceSpeaker to speaker.id),
            engineProofs=mapOf(target to (plugins.engineProofs[target]?:return null)),
            speakerProofs=mapOf(speaker.id to (plugins.speakerProofs[speaker.id]?:return null))))
    }
    private fun liveBook(db:AppDatabase,p:Pending):Book?{
        val book=db.bookDao.getBook(p.bookUrl)?:return null
        if(book.isLocal||book.origin!=p.origin||BookIdentity.key(book)!=p.workKey||
            db.bookSourceDao.getBookSource(p.origin)?.let(RestoreSourceApproval::contract)!=p.originProof)return null
        return book
    }
    private fun liveRoles(db:AppDatabase,p:Pending,installed:Map<String,String>,prefs:Map<String,*>):Boolean =
        p.roles.all{mapping->
            val target=db.bookCharacterDao.getCharacterByUuid(mapping.uuid)?:return@all false
            val expected=p.routes[mapping.sourceId]?:return@all false
            identity(target)==mapping.target&&RestoreMappedReferences.mapRoute(db,expected.raw,expected.http,expected.plugins,installed,prefs)==expected.mapped
        }

    /** Only explicit role-cache consent. Does not write the live role cache,
     * create characters, or promote a NEXT candidate. */
    fun stage(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,knowledge:RestoreKnowledgeReferences.Result,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,archiveDecrypt:(String)->String,
        encrypt:(String)->String,decrypt:(String)->String,prefs:()->Map<String,*>,busy:()->Boolean):StageResult{
        val archive=load(dir,archiveDecrypt)
        if(archive.evidence.isEmpty())return StageResult(0,0,archive.rows.isNotEmpty())
        val originalBooks=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(File(dir,"bookshelf.json"),MAX_METADATA),
            Array<Book>::class.java)).toList()
        val rolesFile=File(dir,Backup.bookCharactersFileName)
        val originalRoles=(if(rolesFile.isFile)requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(rolesFile,MAX_METADATA),
            Array<BookCharacter>::class.java)).toList()else emptyList()).groupBy{it.id}
        val booksByWork=originalBooks.groupBy{BookIdentity.key(it)}
        val rows=archive.rows.filter{it.cacheKey in archive.evidence}
        var queued=0;var existing=0;var pending=rows.size!=archive.rows.size
        val queueSnapshot=queueFiles(q)
        var count=queueSnapshot.size;var bytes=queueSnapshot.sumOf{it.length()}
        rows.forEach{row->
            if(busy()){pending=true;return@forEach}
            try{
                val e=archive.evidence.getValue(row.cacheKey)
                val scope=knowledge.provenScopes[row.bookUrl]?:run{pending=true;return@forEach}
                val archivedBook=booksByWork[row.bookUrl]?.singleOrNull()?:run{pending=true;return@forEach}
                if(archivedBook.isLocal){pending=true;return@forEach}
                val target=db.bookDao.getBook(archivedBook.bookUrl)?:run{pending=true;return@forEach}
                val originProof=source.bookProofs[archivedBook.origin]?:run{pending=true;return@forEach}
                if(target.isLocal||target.origin!=archivedBook.origin||BookIdentity.key(target)!=scope||
                    row.chapterIndex<0||row.chapterKey.isBlank()||row.cacheKey!=targetKey(row.bookUrl,row.chapterIndex,row.contentHash)){
                    pending=true;return@forEach
                }
                val routes=linkedMapOf<Long,RouteEvidence>()
                val mappings=mutableListOf<RestoreReadAloudCacheProjection.RoleMapping>()
                val policy=prefs()
                e.roles.forEach{oldIdentity->
                    val archived=originalRoles[oldIdentity.id]?.singleOrNull()?:error("Unverified role")
                    require(identity(archived)==oldIdentity)
                    val ref=knowledge.roles[oldIdentity.id]?:error("Unmapped role")
                    require(ref.entityUuid==oldIdentity.uuid&&ref.sourceScope==row.bookUrl&&ref.targetScope==scope)
                    val local=db.bookCharacterDao.getCharacterByUuid(ref.entityUuid)?:error("Unverified target")
                    val route=routeEvidence(db,archived.speechRouteJson,source.http,plugins,installed,policy)?:error("Unmapped route")
                    val mappedIdentity=checkNotNull(identity(archived.copy(speechRouteJson=route.mapped)))
                    val localIdentity=checkNotNull(identity(local))
                    require(localIdentity.id==ref.targetId&&localIdentity.uuid==oldIdentity.uuid&&localIdentity.scope==scope&&
                        localIdentity.name==oldIdentity.name&&localIdentity.factsDigest==mappedIdentity.factsDigest)
                    routes[oldIdentity.id]=route
                    mappings+=RestoreReadAloudCacheProjection.RoleMapping(oldIdentity.id,local.id,oldIdentity.uuid,row.bookUrl,scope,
                        mappedIdentity,localIdentity)
                }
                val key=targetKey(scope,row.chapterIndex,row.contentHash)
                val p=Pending(archive=source.archiveDigest,originalKey=row.cacheKey,targetKey=key,bookUrl=target.bookUrl,
                    origin=target.origin,originProof=originProof,workKey=scope,row=row,proof=e.proof,targetScope=scope,
                    roles=mappings,routes=routes)
                val file=pendingFile(q,scope,row.chapterIndex,key)
                val digest=pendingProof(p)
                val result=db.runInTransaction(Callable{
                    if(busy()||liveBook(db,p)==null||!liveRoles(db,p,installed,prefs()))return@Callable -1
                    val guard=receipt(db,q,p.archive,encrypt,decrypt)
                    if(guard.hasMarker("applied",p.originalKey))return@Callable -1
                    val current=db.aiReadAloudRoleCacheDao.get(key)
                    if(current!=null){
                        // Local data always wins, including before the original
                        // archive is selected. Remember observation, no undo authority.
                        if(!guard.hasMarker("stage",p.originalKey)){
                            guard.record("stage",p.originalKey,key,RestoreReadAloudCacheProjection.rowDigest(current))
                            guard.finish()
                        }
                        return@Callable -1
                    }
                    if(file.exists()&&(!file.isFile||!safe(file)))return@Callable -1
                    if(file.isFile){
                        if(readPending(file,decrypt)!=p)return@Callable -1
                        if(guard.hasMarker("stage",p.originalKey))
                            return@Callable if(guard.allows("stage",p.originalKey,key,digest))0 else -1
                    }else if(guard.hasMarker("stage",p.originalKey))return@Callable -1
                    if(!file.exists()){
                        require(count<MAX_QUEUE)
                        val plain=GSON.toJson(p)
                        require(plain.toByteArray(Charsets.UTF_8).size.toLong()<=MAX_PENDING)
                        val encoded=ExtendedFeatureBackup.encryptVerified(plain,encrypt,decrypt).toByteArray(Charsets.UTF_8)
                        require(bytes+encoded.size<=MAX_QUEUE_BYTES&&encoded.size.toLong()<=MAX_PENDING)
                        val parent=checkNotNull(file.parentFile)
                        require((parent.isDirectory||parent.mkdirs())&&safe(parent)&&safe(file)&&!file.exists())
                        require(parent.usableSpace-encoded.size>32L*1024*1024)
                        AtomicByteFileStore(file).writeVerified(encoded){readPending(it,decrypt)==p}
                        count++;bytes+=encoded.size
                    }
                    guard.record("stage",p.originalKey,key,digest);guard.finish()
                    1
                })
                when(result){1->queued++;0->existing++;else->pending=true}
            }catch(e:CancellationException){throw e}catch(_:Exception){pending=true}
        }
        return StageResult(queued,existing,pending)
    }

    fun hasPending(q:File,scope:String,index:Int,key:String):Boolean=
        runCatching{val file=pendingFile(q,scope,index,key);file.isFile&&safe(file)}.getOrDefault(false)

    /** Authoritative CURRENT service only. Existing local cache wins. The
     * actual service supplies fresh content, chapter identity and owner guard. */
    fun activate(db:AppDatabase,q:File,key:String,book:Book,paragraphs:List<String>,
        current:()->RestoreReadAloudCacheProjection.Current?,owner:()->Boolean,
        installed:()->Map<String,String>,prefs:()->Map<String,*>,retained:(String)->Boolean,
        encrypt:(String)->String,decrypt:(String)->String):AiReadAloudRoleCache? {
        val context=current()?:return null
        val file=pendingFile(q,context.scope,context.chapterIndex,key)
        if(!file.isFile)return null
        return try{
            val p=readPending(file,decrypt)
            if(p.targetKey!=key||p.targetScope!=context.scope||p.bookUrl!=book.bookUrl||book.isLocal||
                book.origin!=p.origin||BookIdentity.key(book)!=p.workKey||!retained(p.archive)||
                !owner()||db.aiReadAloudRoleCacheDao.get(key)!=null)return null
            val needsSigner=p.routes.values.any{it.plugins.engineCodes.isNotEmpty()}
            val signer=if(needsSigner)installed()else emptyMap()
            if(liveBook(db,p)==null||!liveRoles(db,p,signer,prefs()))return null
            val projection=RestoreReadAloudCacheProjection.project(p.row,p.proof,context,paragraphs,
                mapOf(p.row.bookUrl to p.targetScope),p.roles.associateBy{it.sourceId},false)
                as? RestoreReadAloudCacheProjection.Result.Candidate?:return null
            val candidate=projection.row.copy(createdCharacterIdsJson="[]") // no remote undo / creation ownership
            val result=RoleCacheAtomicCommit.mutate(db,mapOf(key to null),{
                owner()&&retained(p.archive)&&current()==context
            }) {
                if(readPending(file,decrypt)!=p||liveBook(db,p)==null||
                    needsSigner&&installed()!=signer||!liveRoles(db,p,signer,prefs()))return@mutate nullResult()
                val guard=receipt(db,q,p.archive,encrypt,decrypt)
                if(!guard.hasMarker("stage",p.originalKey)||!guard.allows("stage",p.originalKey,key,pendingProof(p))||
                    guard.hasMarker("applied",p.originalKey))return@mutate nullResult()
                db.aiReadAloudRoleCacheDao.insertRestored(candidate)
                require(db.aiReadAloudRoleCacheDao.get(key)==candidate)
                val digest=RestoreReadAloudCacheProjection.rowDigest(candidate)
                guard.record("applied",p.originalKey,key,digest)
                // Local index records which exact live cache came from an
                // archive, even if its encrypted staged payload is damaged.
                db.cacheDao.insert(Cache(activeKey(key),digest,0L))
                guard.finish()
                Activated(candidate)
            }?.row
            // Receipt marker remains forever; normal delete cannot resurrect.
            result
        }catch(e:CancellationException){throw e}catch(_:Exception){null}
    }
    private data class Activated(val row:AiReadAloudRoleCache?)
    private fun nullResult()=Activated(null)

    enum class AppliedState { LOCAL, VERIFIED, STALE }
    /** Already activated exact row must not enter legacy name-based repair.
     * A normal explicit edit/reidentify writes a different rowDigest, which
     * is ordinary local data. No archived data or roles are recreated here. */
    fun appliedState(db:AppDatabase,q:File,row:AiReadAloudRoleCache,paragraphs:List<String>,
        current:()->RestoreReadAloudCacheProjection.Current?,owner:()->Boolean,
        installed:()->Map<String,String>,prefs:()->Map<String,*>,
        encrypt:(String)->String,decrypt:(String)->String):AppliedState {
        val file=pendingFile(q,row.bookUrl,row.chapterIndex,row.cacheKey)
        val digest=RestoreReadAloudCacheProjection.rowDigest(row)
        val known=activeDigest(db,row.cacheKey)==digest
        val unverified=if(known)AppliedState.STALE else AppliedState.LOCAL
        if(!file.isFile)return unverified
        val p=try{readPending(file,decrypt)}catch(e:CancellationException){throw e}catch(_:Exception){return unverified}
        val guard=try{receipt(db,q,p.archive,encrypt,decrypt)}catch(e:CancellationException){throw e}catch(_:Exception){return unverified}
        if(guard.intentProof("applied",p.originalKey,row.cacheKey)!=digest)return unverified
        return try{
            if(!guard.allows("applied",p.originalKey,row.cacheKey,digest)||!owner())return AppliedState.STALE
            val context=current()?:return AppliedState.STALE
            val signer=if(p.routes.values.any{it.plugins.engineCodes.isNotEmpty()})installed()else emptyMap()
            if(liveBook(db,p)==null||!liveRoles(db,p,signer,prefs()))return AppliedState.STALE
            val candidate=RestoreReadAloudCacheProjection.project(p.row,p.proof,context,paragraphs,
                mapOf(p.row.bookUrl to p.targetScope),p.roles.associateBy{it.sourceId},false)
                as? RestoreReadAloudCacheProjection.Result.Candidate?:return AppliedState.STALE
            if(candidate.row.cacheKey==row.cacheKey&&candidate.row.segmentsJson==row.segmentsJson&&
                candidate.row.chapterKey==row.chapterKey&&row.createdCharacterIdsJson=="[]"&&
                owner()&&current()==context)AppliedState.VERIFIED else AppliedState.STALE
        }catch(e:CancellationException){throw e}catch(_:Exception){AppliedState.STALE}
    }

    fun hasChapterPending(q:File,scope:String,index:Int):Boolean=runCatching{
        val dir=chapterDir(q,scope,index);dir.isDirectory&&safe(dir)&&dir.listFiles()?.any{it.name.endsWith(".pending")}==true
    }.getOrDefault(false)

    /** Called from actual normal-success/clear Room mutations only. No queue
     * lock inversion, no extra crypto for a key without a staged file. */
    fun supersede(db:AppDatabase,q:File,scope:String,index:Int,key:String?,encrypt:(String)->String,decrypt:(String)->String){
        val dir=chapterDir(q,scope,index)
        if(!dir.isDirectory||!safe(dir))return
        val files=if(key!=null)listOf(pendingFile(q,scope,index,key))else dir.listFiles()?.toList().orEmpty()
        files.filter{it.isFile&&safe(it)&&it.name.endsWith(".pending")}.take(MAX_QUEUE).forEach{file->
            val p=try{readPending(file,decrypt)}catch(e:CancellationException){throw e}catch(_:Exception){return@forEach}
            if(p.targetScope!=scope||p.row.chapterIndex!=index||key!=null&&p.targetKey!=key)return@forEach
            val guard=try{receipt(db,q,p.archive,encrypt,decrypt)}catch(e:CancellationException){throw e}catch(_:Exception){return@forEach}
            guard.invalidate("stage",p.originalKey)
        }
    }
    /** Called after actual original retained owner discard. Exact file read
     * outside Room; only short invalidation transaction, no live cache delete. */
    fun discardStaged(db:AppDatabase,q:File,archive:String,encrypt:(String)->String,decrypt:(String)->String){
        val files=runCatching{queueFiles(q)}.getOrDefault(emptyList())
        files.forEach{file->
            val p=try{readPending(file,decrypt)}catch(e:CancellationException){throw e}catch(_:Exception){return@forEach}
            if(p.archive!=archive)return@forEach
            val remove=try{db.runInTransaction(Callable{
                val guard=receipt(db,q,archive,encrypt,decrypt)
                val live=db.aiReadAloudRoleCacheDao.get(p.targetKey)
                if(live!=null&&guard.intentProof("applied",p.originalKey,p.targetKey)==
                    RestoreReadAloudCacheProjection.rowDigest(live))return@Callable false
                guard.invalidate("stage",p.originalKey)
                true
            })}catch(e:CancellationException){throw e}catch(_:Exception){false}
            if(remove)runCatching{if(safe(file)&&readPending(file,decrypt)==p)file.delete()}
        }
    }
}
