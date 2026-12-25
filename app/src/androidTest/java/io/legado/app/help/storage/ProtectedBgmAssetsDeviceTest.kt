package io.legado.app.help.storage

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.LocalConfig
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.data.entities.ReadAloudBgmAssignmentCache
import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real Android MediaExtractor + real Room, only generated non-musical silence.
 * All paths/preferences are isolated from the installed app's actual data. */
@RunWith(AndroidJUnit4::class)
class ProtectedBgmAssetsDeviceTest {
    private fun silence(file:File,frames:Int):String {
        val size=frames*2
        val buffer=ByteBuffer.allocate(44+size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray());buffer.putInt(36+size);buffer.put("WAVEfmt ".toByteArray())
        buffer.putInt(16);buffer.putShort(1);buffer.putShort(1);buffer.putInt(8000)
        buffer.putInt(16000);buffer.putShort(2);buffer.putShort(16)
        buffer.put("data".toByteArray());buffer.putInt(size)
        file.parentFile!!.mkdirs();file.writeBytes(buffer.array())
        return MessageDigest.getInstance("MD5").digest(buffer.array()).joinToString(""){"%02x".format(it)}
    }
    @Test fun actualProtectedAudioBytesDormantNoAliasAndNoResurrection()=runBlocking(kotlinx.coroutines.Dispatchers.IO){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="io.legado.app.tts.test"&&context.applicationInfo.uid==android.os.Process.myUid())
        val root=File(context.cacheDir.canonicalFile,"bgm-device-${UUID.randomUUID()}").apply{mkdirs()}
        val sourceFiles=File(root,"source").apply{mkdir()}
        val targetFiles=File(root,"target").apply{mkdir()}
        val stage=File(root,"inner-stage").apply{mkdir()}
        val extracted=File(root,"extracted")
        val q=File(root,"quarantine")
        val source=Room.inMemoryDatabaseBuilder(context,AppDatabase::class.java).build()
        val target=Room.inMemoryDatabaseBuilder(context,AppDatabase::class.java).build()
        val archiveDigest="a".repeat(64)
        val password="fixture protected audio archive".toCharArray()
        val receiptPassword="fixture separate local receipt key".toCharArray()
        try{
            ArchiveTransferCipher.fromPassword(receiptPassword).use{local->
                fun receipt()=RestoreIdentityReceipt(target,q,archiveDigest,local::encrypt,local::decrypt,"bgm-assets")
                val g=source.readAloudBgmDao.insertGroup(ReadAloudBgmGroup(name="Archived group",assetType="bgm",createdAt=42))
                val bgm=File(sourceFiles,"readAloudAudio/bgm/silence.wav")
                val effects=File(sourceFiles,"readAloudAudio/sfx/silence.wav")
                val bmd5=silence(bgm,8000);val smd5=silence(effects,4000)
                source.readAloudBgmDao.insertTrack(ReadAloudBgmTrack(id=15,groupId=g,assetType="bgm",
                    name="Silent BGM",fileName="silence.wav",filePath=bgm.absolutePath,checksum=bmd5,enabled=true))
                source.readAloudBgmDao.insertTrack(ReadAloudBgmTrack(id=16,assetType="sfx",name="Silent SFX",
                    fileName="silence.wav",filePath=effects.absolutePath,checksum=smd5,enabled=false))
                source.readAloudBgmDao.upsertAssignmentCache(ReadAloudBgmAssignmentCache(cacheKey="foreign",
                    bookUrl="fixture",assignmentsJson="""{"assignments":[{"trackId":15}],"soundEffects":[{"trackId":16}]}"""))
                val snapshot=ExtendedFeatureBackup.captureBgm(source)
                BgmAssetOwnership.withOperation{
                    ProtectedBgmAssets.export(sourceFiles,stage,snapshot)
                }
                ExtendedFeatureBackup.exportAll(source,stage,local::encrypt,local::decrypt,capturedBgm=snapshot)
                ProtectedBgmAssets.verifySnapshot(stage)
                val projection=BasicBackupProjection.project(emptyMap<String,Any>())
                BackupPreferenceXml.write(File(stage,"config.xml"),emptyMap<String,Any>())
                File(stage,BasicBackupProjection.proofName).writeBytes(BasicBackupProjection.proof(BasicBackupProjection.encode(projection)))
                val inner=File(root,"inner.zip")
                ZipOutputStream(inner.outputStream()).use{zip->
                    stage.walkTopDown().filter{it.isFile}.forEach{f->
                        zip.putNextEntry(ZipEntry(f.relativeTo(stage).invariantSeparatorsPath))
                        f.inputStream().use{it.copyTo(zip)};zip.closeEntry()
                    }
                }
                CompatibleProtectedBackupZip.seal(inner,root,password,projection).use{sealed->
                    CompatibleProtectedBackupZip.openVerified(sealed.file,root,password).use{opened->
                        BackupArchiveExtractor.extract(opened.file,extracted)
                        opened.verifyProjectionOf(BackupPreferenceXml.read(File(extracted,"config.xml")))
                    }
                }
                val keep=ReadAloudBgmGroup(id=1,name="Local manual group",assetType="bgm",createdAt=991)
                target.readAloudBgmDao.insertGroup(keep)
                val existing=File(targetFiles,"readAloudAudio/bgm/local.wav")
                val localHash=silence(existing,2000)
                val localTrack=ReadAloudBgmTrack(id=2,groupId=1,assetType="bgm",name="Local custom",fileName="local.wav",
                    filePath=existing.absolutePath,checksum=localHash,defaultVolume=.34f,enabled=true)
                target.readAloudBgmDao.insertTrack(localTrack)
                val orphan=ReadAloudBgmAssignmentCache(cacheKey="local-orphan",bookUrl="local",
                    assignmentsJson="""{"assignments":[{"trackId":8000}],"soundEffects":[{"trackId":9000}]}""")
                target.readAloudBgmDao.upsertAssignmentCache(orphan)
                val preview=ProtectedBgmAssets.preview(target,targetFiles,extracted,archiveDigest,true,::receipt)
                assertTrue(preview.available);assertEquals(2,preview.count)
                assertEquals(listOf(localTrack),target.readAloudBgmDao.tracks())
                val outcome=ProtectedBgmAssets.apply(target,targetFiles,extracted,archiveDigest,preview,::receipt,{false})
                assertEquals(2,outcome.applied);assertTrue(outcome.complete);assertTrue(outcome.pending)
                assertEquals(keep,target.readAloudBgmDao.groups().single{it.id==1L})
                assertEquals(localTrack,target.readAloudBgmDao.track(2))
                val imported=target.readAloudBgmDao.tracks().filter{it.id!=2L}
                assertTrue(imported.all{it.id>9000&&!it.enabled})
                assertEquals(setOf("bgm","sfx"),imported.map{it.assetType}.toSet())
                imported.forEach{
                    val actual=File(it.filePath)
                    assertTrue(actual.isFile)
                    assertArrayEquals(if(it.assetType=="bgm")bgm.readBytes()else effects.readBytes(),actual.readBytes())
                }
                assertEquals(listOf(orphan),target.readAloudBgmDao.allAssignmentCaches())
                assertTrue(ProtectedBgmAssets.preview(target,targetFiles,extracted,archiveDigest,true,::receipt).complete)
                // A distinct authorized archive matching real existing bytes
                // must preserve the user's updated metadata and never duplicate.
                val edited=imported.last().copy(name="Local edited",groupId=0,tags="manual",defaultVolume=.17f)
                target.readAloudBgmDao.updateTrack(edited)
                val otherDigest="b".repeat(64)
                fun otherReceipt()=RestoreIdentityReceipt(target,q,otherDigest,local::encrypt,local::decrypt,"bgm-assets")
                val otherPreview=ProtectedBgmAssets.preview(target,targetFiles,extracted,otherDigest,true,::otherReceipt)
                val otherResult=ProtectedBgmAssets.apply(target,targetFiles,extracted,otherDigest,otherPreview,::otherReceipt,{false})
                assertEquals(0,otherResult.applied);assertFalse(otherResult.complete)
                assertEquals(edited,target.readAloudBgmDao.track(edited.id))
                assertEquals(3,target.readAloudBgmDao.tracks().size)
                // Explicit local delete permanently removes that row's authority.
                val removed=imported.first()
                BgmAssetOwnership.withOperation{
                    ProtectedBgmAssets.deleteManaged(targetFiles,removed,target.readAloudBgmDao.tracks().filter{it.id!=removed.id})
                    target.readAloudBgmDao.deleteTracks(listOf(removed.id))
                }
                val retry=ProtectedBgmAssets.preview(target,targetFiles,extracted,archiveDigest,true,::receipt)
                assertFalse(retry.available);assertFalse(retry.complete)
                assertNull(target.readAloudBgmDao.track(removed.id))
                assertFalse(File(removed.filePath).exists())
                assertEquals(listOf(orphan),target.readAloudBgmDao.allAssignmentCaches())
                // Source mutation/corruption and symlink never become a full export.
                val bad=File(root,"bad-stage").apply{mkdir()}
                val intactBgm=bgm.readBytes()
                bgm.appendBytes(byteArrayOf(1))
                assertTrue(runCatching{ProtectedBgmAssets.export(sourceFiles,bad,snapshot)}.isFailure)
                bgm.writeBytes(intactBgm)
                assertEquals(bmd5,MessageDigest.getInstance("MD5").digest(bgm.readBytes()).joinToString(""){"%02x".format(it)})
                val link=File(sourceFiles,"readAloudAudio/sfx/link.wav")
                android.system.Os.symlink(effects.absolutePath,link.absolutePath)
                val linked=snapshot.copy(tracks=snapshot.tracks.map{if(it.assetType=="sfx")it.copy(filePath=link.absolutePath)else it})
                val badLink=File(root,"bad-link-stage").apply{mkdir()}
                assertTrue(runCatching{ProtectedBgmAssets.export(sourceFiles,badLink,linked)}.isFailure)
                // Correct checksum and supported extension alone do not prove audio.
                val fake=File(sourceFiles,"readAloudAudio/sfx/not-audio.wav").apply{writeBytes(byteArrayOf(1,2,3,4,5))}
                val fakeHash=MessageDigest.getInstance("MD5").digest(fake.readBytes()).joinToString(""){"%02x".format(it)}
                val fakeSnapshot=snapshot.copy(tracks=snapshot.tracks.map{if(it.assetType=="sfx")
                    it.copy(fileName=fake.name,filePath=fake.absolutePath,checksum=fakeHash)else it})
                val fakeStage=File(root,"fake-stage").apply{mkdir()}
                assertTrue(runCatching{ProtectedBgmAssets.export(sourceFiles,fakeStage,fakeSnapshot)}.isFailure)
                assertEquals(smd5,MessageDigest.getInstance("MD5").digest(effects.readBytes()).joinToString(""){"%02x".format(it)})
            }
        }finally{password.fill('\u0000');receiptPassword.fill('\u0000');source.close();target.close();root.deleteRecursively()}
    }

    /** The real writer, actual retained archive owner and explicit restore
     * orchestration, not merely a helper-only zip. Fresh disposable offline
     * test installation is mandatory. No provider/decoder/playback calls. */
    @Test fun actualFullWriterAndExplicitRetainedContinuation() =
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="io.legado.app.tts.test"&&context.applicationInfo.uid==android.os.Process.myUid())
        check(appDb.readAloudBgmDao.groups().isEmpty()&&appDb.readAloudBgmDao.tracks().isEmpty()&&
            appDb.readAloudBgmDao.allAssignmentCaches().isEmpty())
        assertTrue(RestorePendingArchives.list(context).isEmpty())
        val root=File(context.cacheDir.canonicalFile,"bgm-real-writer-${UUID.randomUUID()}").apply{check(mkdir())}
        val owner=File(context.filesDir.canonicalFile,"readAloudAudio")
        val src=File(owner,"bgm/fixture-${UUID.randomUUID()}.wav")
        val localFile=File(owner,"bgm/local-${UUID.randomUUID()}.wav")
        val prefs=context.defaultSharedPreferences
        val priorPrefs=prefs.all.toMap()
        val oldPassword=LocalConfig.password
        val oldTime=LocalConfig.lastBackup
        fun password()="actual protected audio fixture password".toCharArray()
        var retainedId:String?=null
        var sourceId:Long?=null
        var localId:Long?=null
        var createdId:Long?=null
        var localAssignment:ReadAloudBgmAssignmentCache?=null
        try{
            LocalConfig.password="separate synthetic local audio receipt secret"
            assertTrue(prefs.edit().putBoolean(PreferKey.onlyLatestBackup,true)
                .putBoolean(PreferKey.aiReadAloudBgmEnabled,true).commit())
            val md5=silence(src,6000)
            val saved=src.readBytes()
            val source=ReadAloudBgmTrack(name="Archival silence",assetType="bgm",
                fileName="archive-silence.wav",filePath=src.absolutePath,checksum=md5,enabled=true)
            sourceId=appDb.readAloudBgmDao.insertTrack(source)
            val key=password()
            val result=try{Backup.backupLocked(context,root.absolutePath,
                BackupProtection.Full.authorized(key),uploadCloud=false)}finally{key.fill('\u0000')}
            assertFalse(result.basicOnly)
            val archive=checkNotNull(root.listFiles()?.singleOrNull{it.extension=="zip"})
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(archive))
            retainedId=MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString(""){"%02x".format(it)}
            val originalId=checkNotNull(sourceId)
            BgmAssetOwnership.withOperation{
                appDb.readAloudBgmDao.deleteTracks(listOf(originalId))
                ProtectedBgmAssets.deleteManaged(context.filesDir,source.copy(id=originalId),emptyList())
            }
            assertFalse(src.exists())
            sourceId=null
            val local=ReadAloudBgmTrack(name="Keep local BGM",assetType="bgm",
                fileName="local.wav",filePath=localFile.absolutePath,checksum=silence(localFile,2000),
                defaultVolume=.31f,enabled=true)
            localId=appDb.readAloudBgmDao.insertTrack(local)
            val kept=local.copy(id=checkNotNull(localId))
            val localAssignmentRow=ReadAloudBgmAssignmentCache(cacheKey="fixture-bgm-local-orphan",bookUrl="fixture",
                assignmentsJson="""{"assignments":[{"trackId":9001}],"soundEffects":[]}""")
            localAssignment=localAssignmentRow
            appDb.readAloudBgmDao.upsertAssignmentCache(localAssignmentRow)
            assertTrue(prefs.edit().putBoolean(PreferKey.aiReadAloudBgmEnabled,false).commit())

            val prepared=Restore.prepareFetched(Restore.fetchLocal(context,android.net.Uri.fromFile(archive)),password())
            try{
                assertFalse(prepared.isContinuation)
                assertTrue(prepared.pendingSections.none{it.kind==Restore.PendingSectionKind.BGM_ASSETS})
                assertFalse(Restore.commitPrepared(prepared,emptySet()))
            }finally{Restore.discardPrepared(prepared)}
            assertEquals(listOf(kept),appDb.readAloudBgmDao.tracks())
            assertEquals(listOf(localAssignmentRow),appDb.readAloudBgmDao.allAssignmentCaches())
            assertFalse(prefs.getBoolean(PreferKey.aiReadAloudBgmEnabled,false))
            val id=checkNotNull(retainedId)
            assertEquals(RestorePendingArchives.State.READY,RestorePendingArchives.list(context).single{it.id==id}.state)
            val pending=Restore.prepareFetched(Restore.fetchPending(context,id),password())
            try{
                val section=pending.pendingSections.single{it.kind==Restore.PendingSectionKind.BGM_ASSETS}
                assertTrue(section.available)
                val outcome=Restore.commitPendingSections(pending,setOf(section.token))
                assertEquals(1,outcome.bgmTracksApplied)
                assertTrue(Restore.PendingSectionKind.BGM_ASSETS in outcome.applied)
            }finally{Restore.discardPrepared(pending)}
            val actual=appDb.readAloudBgmDao.tracks().single{it.id!=kept.id}
            createdId=actual.id
            assertTrue(actual.id>9001&&!actual.enabled)
            assertEquals(md5,actual.checksum)
            assertArrayEquals(saved,File(actual.filePath).readBytes())
            assertEquals(kept,appDb.readAloudBgmDao.track(kept.id))
            assertEquals(listOf(localAssignmentRow),appDb.readAloudBgmDao.allAssignmentCaches())
            assertFalse(prefs.getBoolean(PreferKey.aiReadAloudBgmEnabled,false))
            val complete=Restore.prepareFetched(Restore.fetchPending(context,id),password())
            try{assertTrue(complete.pendingSections.none{it.kind==Restore.PendingSectionKind.BGM_ASSETS})}
            finally{Restore.discardPrepared(complete)}
            BgmAssetOwnership.withOperation{
                appDb.readAloudBgmDao.deleteTracks(listOf(actual.id))
                ProtectedBgmAssets.deleteManaged(context.filesDir,actual,listOf(kept))
            }
            createdId=null
            val retry=Restore.prepareFetched(Restore.fetchPending(context,id),password())
            try{
                val blocked=retry.pendingSections.single{it.kind==Restore.PendingSectionKind.BGM_ASSETS}
                assertFalse(blocked.available)
                assertTrue(runCatching{Restore.commitPendingSections(retry,setOf(blocked.token))}.isFailure)
            }finally{Restore.discardPrepared(retry)}
            assertNull(appDb.readAloudBgmDao.track(actual.id));assertFalse(File(actual.filePath).exists())
            assertEquals(listOf(kept),appDb.readAloudBgmDao.tracks())
            assertEquals(listOf(localAssignmentRow),appDb.readAloudBgmDao.allAssignmentCaches())
            assertTrue(Restore.discardPending(context,id));retainedId=null
        }finally{
            BgmAssetOwnership.withOperation{
                val ids=listOfNotNull(sourceId,localId,createdId)
                val selected=ids.mapNotNull(appDb.readAloudBgmDao::track)
                appDb.readAloudBgmDao.deleteTracks(ids)
                val surviving=appDb.readAloudBgmDao.tracks()
                selected.forEach{ProtectedBgmAssets.deleteManaged(context.filesDir,it,surviving)}
            }
            localAssignment?.let{appDb.openHelper.writableDatabase.execSQL(
                "DELETE FROM read_aloud_bgm_assignment_caches WHERE cacheKey=?",arrayOf<Any?>(it.cacheKey))}
            retainedId?.let{Restore.discardPending(context,it)}
            prefs.edit().clear().also{edit->priorPrefs.forEach{(k,v)->Restore.putPreferenceValue(edit,k,v)}}.commit()
            LocalConfig.password=oldPassword;LocalConfig.lastBackup=oldTime
            src.delete();localFile.delete();root.deleteRecursively()
        }
        Unit
    }

}
