package io.legado.app.help.storage

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.DefaultData
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiReadAloudRoleState
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.OfflinePrivateDavFixture
import io.legado.app.lib.cloud.CloudBackupScanFailure
import io.legado.app.lib.cloud.CloudBackupTargetOutcome
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.lib.cloud.S3ContainerScope
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Callable

/**
 * ONLY on disposable test emulator installs, explicit fixture gate and loopback
 * reverse port. A and B are separate instrumentations with fresh app data,
 * never two states of one cached appDb. Actual production backup, transport,
 * restore and continuation. Source synthetic role detection result is injected
 * exactly as the existing role fixture; no AI or non-loopback calls permitted.
 */
@RunWith(AndroidJUnit4::class)
class ProtectedCloudIndependentInstallDeviceTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val prefs get()=context.defaultSharedPreferences
    private val book=Book(bookUrl="https://fixture.invalid/independent-book",origin="https://fixture.invalid/independent-source",
        name="Independent fixture book",author="Fixture")
    private val scope get()=BookIdentity.key(book)
    private val roleUuid="bd26f325abb944b7a4057f8fd134616c"
    private val text=listOf("张甲说话")
    private fun chapter()=TextChapter(BookChapter(url="https://fixture.invalid/independent-chapter",bookUrl=book.bookUrl,
        title="Chapter 1",index=0),0,"Chapter 1",1,false,false,false,null).apply{isCompleted=true}
    private fun password()="synthetic independent protected archive password".toCharArray()
    private fun digest(bytes:ByteArray,algorithm:String="SHA-256")=MessageDigest.getInstance(algorithm).digest(bytes).joinToString(""){"%02x".format(it)}
    private fun silence(frames:Int):ByteArray {
        val size=frames*2
        return ByteBuffer.allocate(44+size).order(ByteOrder.LITTLE_ENDIAN).apply{
            put("RIFF".toByteArray());putInt(36+size);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(1);putInt(8000);putInt(16000);putShort(2);putShort(16)
            put("data".toByteArray());putInt(size)
        }.array()
    }
    private suspend fun initialize(owner:String):String{
        require(context.packageName=="io.legado.app.tts.test"&&context.applicationInfo.uid==android.os.Process.myUid())
        require(args.getString("independent_fixture")=="disposable-emulator-only")
        require(android.os.Build.FINGERPRINT.lowercase().contains("generic")||
            android.os.Build.MODEL.lowercase().contains("sdk"))
        val run=checkNotNull(args.getString("fixture_run")).also{require(it.matches(Regex("[0-9a-f]{32}")))}
        require(args.getString("fixture_owner")==owner)
        val port=checkNotNull(args.getString("fixture_port")).toInt().also{require(it in 1024..65535)}
        val marker=File(context.noBackupFilesDir,"independent-fixture-owner")
        check(marker.createNewFile()){"A fresh independent installation is required"}
        marker.writeText("$run:$owner")
        assertNull(appDb.bookDao.getBook(book.bookUrl))
        assertNull(appDb.bookCharacterDao.getCharacterByUuid(roleUuid))
        assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty())
        assertTrue(appDb.readAloudBgmDao.tracks().none{it.name.startsWith("Independent fixture")})
        assertTrue(RestorePendingArchives.list(context).isEmpty())
        val base="http://127.0.0.1:$port/"
        require(!NetworkUtils.isAvailable())
        LocalConfig.password="synthetic local receipt key $owner"
        assertTrue(prefs.edit().putString(PreferKey.cloudStorageType,"webdav")
            .putString(PreferKey.webDavUrl,"${base}dav/$run/")
            .putString(PreferKey.webDavDir,"").putString(PreferKey.webDavAccount,"fixture-user")
            .putString(PreferKey.webDavPassword,"synthetic-fixture-dav")
            .putString(PreferKey.webDavDeviceName,"independent-fixture")
            .putBoolean(PreferKey.onlyLatestBackup,false)
            .putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
            .putBoolean(PreferKey.autoCheckNewBackup,false)
            .putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false)
            .putBoolean(PreferKey.aiReadAloudBgmEnabled,owner=="A").commit())
        AppConfig.aiProviderList=listOf(AiProviderConfig("fixture-provider","Fixture","${base}forbidden-ai/",apiKey="synthetic-ai-$owner"))
        AppConfig.aiModelConfigList=listOf(AiModelConfig("fixture-model","fixture-provider","synthetic-model"))
        AppConfig.aiReadAloudRoleModelId="fixture-model"
        AppConfig.aiReadAloudRoleEnabled=true
        val container=S3Container(id="same-id",name="Fixture $owner",endpoint=base.trimEnd('/'),
            bucket=if(owner=="A")"archive-bucket" else "local-bucket",prefix="private",
            region="us-east-1",pathStyle=true,accessKey="synthetic-$owner",secretKey="synthetic-secret-$owner")
        S3ContainerManager.saveContainers(listOf(container))
        S3ContainerManager.selectContainer(S3ContainerScope.MAIN_BACKUP,container.id)
        awaitActualStartupCatalog(owner)
        return base
    }

    // The role proof's voiceHash depends on the actual HTTP catalog and the
    // plugin catalog publication. App startup imports bundled HTTP rows in a
    // separate coroutine and refreshes plugins asynchronously after onCreate.
    // Both independent installs must observe those real inputs before using
    // CURRENT. Do not force initialization, insert substitute engines, retry
    // reidentification, or set an arbitrary catalog version in the fixture.
    private data class BundledVoiceRow(val id:Long,val name:String,val speakers:String,val emotions:String)
    private fun List<HttpTTS>.bundledVoiceRows()=map{
        BundledVoiceRow(it.id,it.name,it.speakersJson,it.emotionsJson)
    }.toSet()
    private fun actualBundledVoiceRows()=appDb.httpTTSDao.all.bundledVoiceRows()
    private suspend fun awaitActualStartupCatalog(owner:String) {
        val bundled=DefaultData.httpTTS.bundledVoiceRows()
        check(bundled.isNotEmpty()&&bundled.size==DefaultData.httpTTS.size){
            "Fixture requires actual bundled HTTP engine declarations"
        }
        try{
            // Within the existing outer instrumentation cap; no sleep or
            // retries after a failed scientific/safety assertion.
            withTimeout(5_000L){
                TtsPluginManager.catalogVersion.first{it>0L}
                appDb.httpTTSDao.flowAll().first{it.size==bundled.size&&it.bundledVoiceRows()==bundled}
            }
            assertTrue("Real initial plugin catalog must have been published",TtsPluginManager.catalogVersion.value>0L)
            assertTrue("Exact fresh bundled HTTP engine membership must match",bundled==actualBundledVoiceRows())
        }finally{
            // Only fixed counts and booleans from the disposable fixture.
            runCatching{
                val actual=actualBundledVoiceRows()
                android.util.Log.i("LegadoFixtureRole","owner=$owner startupCatalogReady="+
                    (TtsPluginManager.catalogVersion.value>0L&&actual==bundled)+
                    " bundledRows=${bundled.size} actualRows=${actual.size}")
            }.onFailure{
                android.util.Log.i("LegadoFixtureRole","owner=$owner startupProbeFailed=true")
            }
        }
    }
    private fun proofRowCount():Int=appDb.query(
        "SELECT count(*) FROM caches WHERE substr(`key`,1,length(?))=?",
        arrayOf<Any>("readaloud.role.local-proof.v1.","readaloud.role.local-proof.v1.")
    ).use{cursor->check(cursor.moveToFirst());cursor.getInt(0)}

    private fun seedRole(id:Long):BookCharacter{
        appDb.bookSourceDao.insert(BookSource(bookSourceUrl=book.origin,bookSourceName="Synthetic independent"))
        appDb.bookDao.insert(book)
        val role=BookCharacter(id=id,bookUrl=scope,name="张甲",gender="男",entityUuid=roleUuid,
            roleLevel=BookCharacter.ROLE_MAIN,roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL).withManualVoiceRoute("")
        assertEquals(id,appDb.bookCharacterDao.insertCharacter(role))
        return role
    }
    private fun seedAudio(owner:String,frames:Int):ReadAloudBgmTrack{
        val f=File(context.filesDir,"readAloudAudio/bgm/independent-$owner.wav")
        check(!f.exists());f.parentFile!!.mkdirs();val data=silence(frames);f.writeBytes(data)
        val row=ReadAloudBgmTrack(name="Independent fixture $owner",fileName=f.name,filePath=f.absolutePath,
            assetType="bgm",checksum=digest(data,"MD5"),enabled=true)
        return row.copy(id=appDb.readAloudBgmDao.insertTrack(row))
    }
    private fun currentChapter(c:TextChapter){
        ReadBook.book=book;ReadBook.curTextChapter=c;ReadBook.durChapterIndex=c.chapter.index
    }
    private suspend fun offlineDenied(){
        assertFalse(NetworkUtils.isAvailable())
        val denied=AppCloudStorage.scanBackupEntries()
        assertFalse(denied.complete)
        assertEquals(CloudBackupScanFailure.NETWORK,(denied.outcomes.single() as CloudBackupTargetOutcome.Failed).reason)
    }
    private suspend fun <T> throughExactOfflineFixture(block:suspend()->T):T {
        val run=checkNotNull(args.getString("fixture_run"))
        val port=checkNotNull(args.getString("fixture_port")).toInt()
        offlineDenied() // no general pre-existing offline bypass
        val first=OfflinePrivateDavFixture.begin(context,run,port)
        val root=prefs.getString(PreferKey.webDavUrl,null)
        try{
            assertNotNull(OfflinePrivateDavFixture.current(CloudStorageType.WEBDAV))
            assertNull(OfflinePrivateDavFixture.current(CloudStorageType.S3))
            // Current authority change, even on the same host/port, must not
            // dispatch any request. Restore and take a NEW lease afterwards.
            assertTrue(prefs.edit().putString(PreferKey.webDavUrl,"http://127.0.0.1:$port/different/").commit())
            offlineDenied()
        }finally{
            first.close()
            assertTrue(prefs.edit().putString(PreferKey.webDavUrl,root).commit())
        }
        offlineDenied()
        val lease=OfflinePrivateDavFixture.begin(context,run,port)
        val result=try{block()}catch(error:Exception){
            // The production BackupGenerationFailed deliberately hides the
            // cause. Preserve fixed, synthetic lease-only trace before close,
            // then rethrow the original failure unchanged.
            runCatching{status("fixture_failure_trace" to OfflinePrivateDavFixture.diagnosticSummary())}
            throw error
        }finally{
            runCatching{android.util.Log.i("LegadoFixtureDAV",OfflinePrivateDavFixture.diagnosticSummary())}
            lease.close()
        }
        offlineDenied()
        return result
    }
    private fun status(vararg values:Pair<String,String>){
        instrumentation.sendStatus(2,Bundle().apply{values.forEach{(k,v)->putString(k,v)}})
    }
    @Test fun sourceActualCloudPublish()=runBlocking(Dispatchers.IO){
        initialize("A")
        val role=seedRole(41L);seedAudio("A",6000)
        val chapter=chapter();currentChapter(chapter)
        val roleKey=try{
            AiReadAloudRoleService.batchAssignmentExecutorOverride={_,_,_,_->
                AiReadAloudRoleService.RequestResult(segments=listOf(
                    AiReadAloudRoleService.Segment(0,0,4,"character",role.name,characterId=role.id,confidence=1.0)),
                    aiRequired=true,aiSatisfied=true)}
            val beforeCatalog=TtsPluginManager.catalogVersion.value
            val beforeBundled=actualBundledVoiceRows()
            val result=AiReadAloudRoleService.reidentifyChapter(book,chapter,text)
            val row=checkNotNull(appDb.aiReadAloudRoleCacheDao.get(result.cacheKey))
            // Match the actual writer's read snapshot boundary; never create
            // proof here or change the original hard acceptance requirement.
            val snapshot=appDb.runInTransaction(Callable {
                RestoreRoleCacheReferences.captureBackup(appDb,appDb.bookCharacterDao.allCharacters())
            })
            runCatching{
                android.util.Log.i("LegadoFixtureRole","owner=A roleSuccess=${result.status==AiReadAloudRoleState.STATUS_SUCCESS}"+
                    " rowSuccess=${row.status==AiReadAloudRoleCache.STATUS_SUCCESS} segments=${result.segmentCount}"+
                    " sameCurrentOwner=${ReadBook.book===book&&ReadBook.curTextChapter===chapter&&chapter.isCompleted}"+
                    " pluginEpochStable=${TtsPluginManager.catalogVersion.value==beforeCatalog}"+
                    " bundledRowsStable=${actualBundledVoiceRows()==beforeBundled}"+
                    " committedRows=${snapshot.rows.size} rawProofRows=${proofRowCount()} evidenceRows=${snapshot.evidence.size}")
            }.onFailure{
                android.util.Log.i("LegadoFixtureRole","owner=A roleProbeFailed=true evidenceRows=${snapshot.evidence.size}")
            }
            assertEquals(AiReadAloudRoleState.STATUS_SUCCESS,result.status)
            assertEquals(AiReadAloudRoleCache.STATUS_SUCCESS,row.status)
            assertTrue(result.segmentCount>0)
            assertEquals(1,snapshot.evidence.size)
            result.cacheKey
        }finally{AiReadAloudRoleService.batchAssignmentExecutorOverride=null;ReadBook.curTextChapter=null;ReadBook.book=null}
        val out=File(context.cacheDir,"independent-source-local").apply{check(mkdir())}
        val key=password()
        val result=try{throughExactOfflineFixture{Backup.backupLocked(context,out.absolutePath,BackupProtection.Full.authorized(key),uploadCloud=true)}}
            catch(error:BackupGenerationFailed){
                // Only the synthetic fixture local publication: no path,
                // prefs, user archive or raw transport exception emitted.
                runCatching{
                    val local=out.listFiles()?.singleOrNull{it.isFile&&it.extension=="zip"&&it.length() in 1..64L*1024*1024}
                    status("fixture_failure_local_sha" to (local?.let{digest(it.readBytes())}?:"missing"),
                        "fixture_failure_local_size" to (local?.length()?:0L).toString(),
                        "fixture_failure_cache_free" to context.cacheDir.usableSpace.toString())
                }
                throw error
            }finally{key.fill('\u0000')}
        assertFalse(result.basicOnly)
        val file=File(out,result.fileName)
        assertTrue(file.isFile)
        assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(file))
        java.util.zip.ZipFile(file).use{z->
            assertNull(z.getEntry("bookshelf.json"));assertNull(z.getEntry("bookSource.json"))
            val publicProjection=z.getInputStream(checkNotNull(z.getEntry("config.xml"))).bufferedReader().use{it.readText()}
            for(secret in listOf("synthetic-fixture-dav","synthetic-secret-A","synthetic-ai-A","synthetic local receipt key A"))
                assertFalse(publicProjection.contains(secret))
        }
        status("fixture_source_sha" to digest(file.readBytes()),"fixture_source_name" to file.name,"fixture_role_key" to roleKey)
    }
    @Test fun targetActualCloudRestore()=runBlocking(Dispatchers.IO){
        initialize("B")
        val expectedSha=checkNotNull(args.getString("fixture_expected_sha")).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        val expectedName=checkNotNull(args.getString("fixture_expected_name"))
        val roleKey=checkNotNull(args.getString("fixture_role_key"))
        val targetRole=seedRole(1041L)
        val localAudio=seedAudio("B",2000)
        val originalS3=S3ContainerManager.listContainers().single()
        val selection=S3ContainerManager.selectedContainerId(S3ContainerScope.MAIN_BACKUP)
        val beforePrefs=prefs.all.filterKeys{it in setOf(PreferKey.cloudStorageType,PreferKey.webDavUrl,PreferKey.webDavDir,
            PreferKey.webDavAccount,PreferKey.webDavPassword,PreferKey.s3ContainerSelections,PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus)}
        val beforeClock=LocalConfig.lastBackup
        val fetched=throughExactOfflineFixture{
            val entries=AppCloudStorage.scanBackupEntries().requireComplete()
            val entry=entries.single{it.displayName==expectedName}
            assertEquals(CloudStorageType.WEBDAV,entry.backend)
            // Actual production exact selected entry fetch, including format gate.
            AppCloudStorage.fetchRestore(entry).also{
                assertEquals(entry.size,it.archive.length())
            }
        }
        assertEquals(expectedSha,fetched.digest)
        assertEquals(expectedSha,digest(fetched.archive.readBytes()))
        val wrong="wrong synthetic password".toCharArray()
        try{Restore.prepareFetched(fetched,wrong);fail("Wrong key accepted")}catch(_:Restore.ArchivePasswordRejected){}
        assertTrue(wrong.all{it=='\u0000'})
        assertEquals(beforeClock,LocalConfig.lastBackup)
        assertEquals(beforePrefs,prefs.all.filterKeys{it in beforePrefs.keys})
        assertEquals(localAudio,appDb.readAloudBgmDao.tracks().single{it.id==localAudio.id})
        assertEquals(targetRole.id,appDb.bookCharacterDao.getCharacterByUuid(roleUuid)?.id)
        assertNull(appDb.aiReadAloudRoleCacheDao.get(roleKey))
        val preview=Restore.prepareFetched(fetched,password())
        try{
            assertEquals(expectedSha,preview.preview.archiveDigest)
            assertFalse(preview.allowRemoteAssets)
            assertFalse(Restore.commitPrepared(preview,emptySet()))
        }finally{Restore.discardPrepared(preview)}
        assertEquals("synthetic local receipt key B",LocalConfig.password)
        assertEquals(beforePrefs,prefs.all.filterKeys{it in beforePrefs.keys})
        assertEquals(listOf(originalS3.toConfig()),S3ContainerManager.listContainers().map{it.toConfig()})
        assertEquals(listOf(localAudio),appDb.readAloudBgmDao.tracks())
        assertNull(appDb.aiReadAloudRoleCacheDao.get(roleKey))
        val pending=Restore.prepareFetched(Restore.fetchPending(context,expectedSha),password())
        try{
            val selected=pending.pendingSections.filter{it.kind in setOf(Restore.PendingSectionKind.CLOUD_S3_ACCOUNT,
                Restore.PendingSectionKind.BGM_ASSETS,Restore.PendingSectionKind.ROLE_CACHE)}
            assertEquals(3,selected.size);assertTrue(selected.all{it.available})
            val result=Restore.commitPendingSections(pending,selected.map{it.token}.toSet())
            assertEquals(1,result.cloudAccountsApplied);assertEquals(1,result.bgmTracksApplied);assertEquals(1,result.roleCachesQueued)
            assertTrue(Restore.PendingSectionKind.CLOUD_S3_ACCOUNT in result.applied)
            assertTrue(Restore.PendingSectionKind.BGM_ASSETS in result.applied)
            assertFalse(Restore.PendingSectionKind.ROLE_CACHE in result.applied)
        }finally{Restore.discardPrepared(pending)}
        assertNull(appDb.aiReadAloudRoleCacheDao.get(roleKey))
        val archived=S3ContainerManager.listContainers().single{it.bucket=="archive-bucket"}
        assertFalse(archived.enabled);assertNotEquals(originalS3.id,archived.id)
        assertEquals(selection,S3ContainerManager.selectedContainerId(S3ContainerScope.MAIN_BACKUP))
        assertEquals(beforePrefs,prefs.all.filterKeys{it in beforePrefs.keys})
        val imported=appDb.readAloudBgmDao.tracks().single{it.name=="Independent fixture A"}
        assertFalse(imported.enabled);assertArrayEquals(silence(6000),File(imported.filePath).readBytes())
        assertEquals(localAudio,appDb.readAloudBgmDao.tracks().single{it.id==localAudio.id})
        assertFalse(prefs.getBoolean(PreferKey.aiReadAloudBgmEnabled,true))
        assertTrue(appDb.readAloudBgmDao.allAssignmentCaches().isEmpty())
        for(domain in listOf("cloud-accounts","bgm-assets","role-cache"))
            assertTrue("Missing actual consent receipt $domain",appDb.cacheDao.restoreKnowledgeReceipts("restore.identity.$domain.v1.$expectedSha.").isNotEmpty())
        val chapter=chapter()
        try{
            currentChapter(chapter)
            val activated=AiReadAloudRoleService.ensureCache(book,chapter,text)
            assertTrue(activated.segmentCount>0)
            val row=checkNotNull(appDb.aiReadAloudRoleCacheDao.get(roleKey))
            val segment=org.json.JSONObject(row.segmentsJson).getJSONArray("segments").getJSONObject(0)
            assertEquals(targetRole.id,segment.getLong("characterId"))
            assertEquals("[]",row.createdCharacterIdsJson)
        }finally{ReadBook.curTextChapter=null;ReadBook.book=null}
        assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,appDb.bookCharacterDao.getCharacterByUuid(roleUuid)?.voiceBindingPolicy)
        val reopened=Restore.prepareFetched(Restore.fetchPending(context,expectedSha),password())
        try{
            assertFalse(reopened.pendingSections.any{it.kind in setOf(Restore.PendingSectionKind.CLOUD_S3_ACCOUNT,Restore.PendingSectionKind.BGM_ASSETS)})
        }finally{Restore.discardPrepared(reopened)}
        status("fixture_target_sha" to expectedSha,"fixture_target_complete" to "1")
    }
}
