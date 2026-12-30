package io.legado.app.help.storage

import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.BuildConfig
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.DefaultData
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiReadAloudRoleState
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicInteger

/**
 * Original V3 P0-R only. Host must independently qualify two disposable,
 * isolated, offline fresh installs and attest the exact signed APK/test pair.
 * No cloud/HTTP server, no actual provider, no audio or UI acceptance claim.
 * The NEXT callback aborts BEFORE the actual request is constructed/sent.
 */
@RunWith(AndroidJUnit4::class)
class RoleCacheIndependentRestoreDeviceTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val prefs get()=context.defaultSharedPreferences
    private val book=Book(bookUrl="https://fixture.invalid/role-cache-v3-book",origin="https://fixture.invalid/role-cache-v3-source",
        name="Role cache V3 fixture",author="Synthetic")
    private val scope get()=BookIdentity.key(book)
    private val count=100
    private val uuidA="aa20f325abb944b7a4057f8fd134616c"
    private val uuidB="bb20f325abb944b7a4057f8fd134616c"
    private val endpoint="http://127.0.0.1:1/v1/"
    private val syntheticProvider=AiProviderConfig("role-cache-v3-provider","Synthetic forbidden endpoint",endpoint,apiKey="synthetic-only")
    private val syntheticModel=AiModelConfig("role-cache-v3-model","role-cache-v3-provider","synthetic-role-model")
    private val root get()=File(context.filesDir,"role-cache-v3-owned")
    private val quarantine get()=File(context.filesDir,"restore-quarantine")
    private val ownerMarker get()=File(context.filesDir,"role-cache-v3-host-owner")
    private fun password()="synthetic role cache V3 archive password".toCharArray()
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun text(i:Int)=listOf("“请打开第${i+1}扇门。”")
    private fun chapter(i:Int)=TextChapter(BookChapter(url="https://fixture.invalid/role-cache-v3-chapter/$i",
        bookUrl=book.bookUrl,title="Chapter $i",index=i),i,"Chapter $i",count+1,false,false,false,null).apply{isCompleted=true}
    private fun key(i:Int,c:TextChapter=chapter(i))=checkNotNull(AiReadAloudRoleService.cacheKeyFor(book,c,text(i)))
    private fun current(c:TextChapter){ReadBook.book=book;ReadBook.curTextChapter=c;ReadBook.durChapterIndex=c.chapter.index}
    private fun resetCurrent(){ReadBook.curTextChapter=null;ReadBook.nextTextChapter=null;ReadBook.book=null}
    private fun status(vararg values:Pair<String,String>)=instrumentation.sendStatus(2,Bundle().apply{
        values.forEach{(k,v)->putString(k,v)}
    })
    private fun offline(){
        assertFalse("No usable network",NetworkUtils.isAvailable())
        assertFalse("No playback service",BaseReadAloudService.isRun)
        // Use boolean checks: no actual provider/key/header object is
        // included in exception text, even for a malformed restored state.
        check(AppConfig.aiReadAloudRoleEnabled&&AppConfig.aiReadAloudNextPreanalysis&&
            AppConfig.aiReadAloudRoleMode==AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL){"Role and NEXT full-mode selection required"}
        check(AppConfig.aiProviderList==listOf(syntheticProvider)&&AppConfig.aiModelConfigList==listOf(syntheticModel)&&
            AppConfig.aiReadAloudRoleModelId==syntheticModel.id&&AppConfig.aiReadAloudRoleModelConfig==syntheticModel&&
            AppConfig.aiProviderForModel(syntheticModel)==syntheticProvider&&AppConfig.aiReadAloudRoleBackupModelConfig==null){
            "Exact synthetic provider/model authority required"
        }
    }
    private data class BundledVoiceRow(val id:Long,val name:String,val speakers:String,val emotions:String)
    private fun List<HttpTTS>.bundledVoiceRows()=map{BundledVoiceRow(it.id,it.name,it.speakersJson,it.emotionsJson)}.toSet()
    private suspend fun initialize(owner:String){
        check(BuildConfig.DEBUG&&context.packageName=="io.legado.app.tts.test"&&context.applicationInfo.uid==android.os.Process.myUid())
        check(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        check(args.getString("role_cache_v3_fixture")=="disposable-emulator-only")
        val run=checkNotNull(args.getString("role_cache_v3_run")).also{check(it.matches(Regex("[0-9a-f]{48}")))}
        check(args.getString("role_cache_v3_owner")==owner)
        val files=context.filesDir.canonicalFile
        check(ownerMarker.isFile&&ownerMarker.canonicalFile.parentFile==files&&ownerMarker.canonicalFile.name==ownerMarker.name)
        check(ownerMarker.length()==50L&&ownerMarker.readText(Charsets.US_ASCII)=="$run:$owner")
        check(!NetworkUtils.isAvailable()&&!BaseReadAloudService.isRun&&ReadBook.book==null&&ReadBook.curTextChapter==null)
        check(root.isDirectory&&root.canonicalFile.parentFile==files&&root.canonicalFile.name==root.name)
        val expected=if(owner=="A") emptySet() else setOf("input.zip")
        check(root.listFiles()?.map{it.name}?.toSet()==expected)
        assertEquals(0,appDb.bookDao.allBookCount)
        assertEquals(0,appDb.bookSourceDao.allCount())
        assertTrue(appDb.bookCharacterDao.allCharacters().isEmpty())
        assertTrue(appDb.bookCharacterDao.allRelations().isEmpty())
        assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty())
        assertTrue(RestorePendingArchives.list(context).isEmpty())
        // Inspect exact raw keys before any getter can migrate/sanitize them.
        // Never print values; reject wrong types, nonempty lists or selectors.
        val lists=setOf(PreferKey.aiProviderList,PreferKey.aiModelConfigList,PreferKey.aiModelList,PreferKey.aiImageProviderList)
        val scalars=setOf(PreferKey.aiCurrentProviderId,PreferKey.aiCurrentModelId,PreferKey.aiAskModelId,
            PreferKey.aiSummaryModelId,PreferKey.aiReadAloudRoleModelId,PreferKey.aiReadAloudRoleBackupModelId,
            PreferKey.aiReadAloudAudioModelId,PreferKey.aiReadAloudAudioBackupModelId,PreferKey.aiCurrentImageProviderId,
            PreferKey.aiBaseUrl,PreferKey.aiApiKey,PreferKey.aiCurrentModel,PreferKey.aiTavilyApiKey,PreferKey.aiTavilyBaseUrl)
        val raw=prefs.all
        check(lists.all{key->raw[key].let{it==null||it is String&&(it.isBlank()||it.trim()=="[]")}}&&
            scalars.all{key->raw[key].let{it==null||it is String&&it.isBlank()}}){"Fresh raw AI preferences required"}
        check(LocalConfig.all["password"].let{it==null||it is String&&it.isBlank()}&&LocalConfig.password.isNullOrBlank()){
            "Fresh local receipt password required"
        }
        check(File(root,"started-$owner").createNewFile()) // never reuse a started fixture
        LocalConfig.password="synthetic independent V3 local receipt $owner"
        check(prefs.edit().putBoolean(PreferKey.syncBookProgress,false)
            .putBoolean(PreferKey.syncBookProgressPlus,false).putBoolean(PreferKey.autoCheckNewBackup,false)
            .putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false).putBoolean(PreferKey.aiReadAloudBgmEnabled,false).commit())
        AppConfig.aiProviderList=listOf(syntheticProvider)
        AppConfig.aiModelConfigList=listOf(syntheticModel)
        AppConfig.aiReadAloudRoleModelId=syntheticModel.id
        AppConfig.aiReadAloudRoleBackupModelId=null
        AppConfig.aiReadAloudRoleMode=AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL
        AppConfig.aiReadAloudRoleEnabled=true
        AppConfig.aiReadAloudNextPreanalysis=true
        val bundled=DefaultData.httpTTS.bundledVoiceRows()
        check(bundled.isNotEmpty()&&bundled.size==DefaultData.httpTTS.size)
        withTimeout(5_000L){
            TtsPluginManager.catalogVersion.first{it>0L}
            appDb.httpTTSDao.flowAll().first{it.size==bundled.size&&it.bundledVoiceRows()==bundled}
        }
        assertEquals(bundled,appDb.httpTTSDao.all.bundledVoiceRows())
        offline()
    }
    private fun seedRoles(firstId:Long):Pair<BookCharacter,BookCharacter>{
        appDb.bookSourceDao.insert(BookSource(bookSourceUrl=book.origin,bookSourceName="Synthetic role cache V3"))
        appDb.bookDao.insert(book)
        val a=BookCharacter(id=firstId,bookUrl=scope,name="张甲",gender="男",entityUuid=uuidA,
            roleLevel=BookCharacter.ROLE_MAIN,roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL).withManualVoiceRoute("")
        val b=BookCharacter(id=firstId+1L,bookUrl=scope,name="李乙",gender="女",entityUuid=uuidB,
            roleLevel=BookCharacter.ROLE_MAIN,roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL).withManualVoiceRoute("")
        assertEquals(a.id,appDb.bookCharacterDao.insertCharacter(a));assertEquals(b.id,appDb.bookCharacterDao.insertCharacter(b))
        return a to b
    }
    private fun row(i:Int)=checkNotNull(appDb.aiReadAloudRoleCacheDao.get(key(i)))
    private fun expectedRole(i:Int,a:BookCharacter,b:BookCharacter)=if(i%2==0)b else a
    private fun emotion(i:Int)=if(i%2==0)"平静" else "喜悦"
    private fun emotionTag(i:Int)=if(i%2==0)"calm" else "happy"
    private fun segment(row:AiReadAloudRoleCache)=JSONObject(row.segmentsJson).getJSONArray("segments").let{
        assertEquals(1,it.length());it.getJSONObject(0)
    }
    private fun assertSemantic(i:Int,row:AiReadAloudRoleCache,a:BookCharacter,b:BookCharacter):String{
        assertEquals(AiReadAloudRoleCache.STATUS_SUCCESS,row.status)
        assertEquals(i,row.chapterIndex);assertEquals(scope,row.bookUrl)
        val s=segment(row);val expected=expectedRole(i,a,b)
        assertEquals(0,s.getInt("paragraphIndex"));assertEquals(0,s.getInt("start"));assertEquals(text(i).single().length,s.getInt("end"))
        assertEquals("character",s.getString("roleType"));assertEquals(expected.name,s.getString("characterName"))
        assertEquals(expected.id,s.getLong("characterId"));assertEquals(emotion(i),s.getString("emotionName"))
        assertEquals(emotionTag(i),s.getString("emotionTag"))
        assertEquals("[]",row.createdCharacterIdsJson)
        // Independent semantic digest binds original content and mapped UUID, not DB numeric ID.
        return sha(listOf(i.toString(),text(i).single(),expected.entityUuid,s.getInt("paragraphIndex").toString(),
            s.getInt("start").toString(),s.getInt("end").toString(),s.getString("roleType"),s.getString("characterName"),
            s.getString("emotionName"),s.getString("emotionTag")).joinToString("\u001f").toByteArray(Charsets.UTF_8))
    }
    private fun digestAll(a:BookCharacter,b:BookCharacter)=sha((0 until count).joinToString("\n"){assertSemantic(it,row(it),a,b)}.toByteArray(Charsets.US_ASCII))
    private fun assertRoles(a:BookCharacter,b:BookCharacter){
        val roles=appDb.bookCharacterDao.allCharacters()
        assertEquals(2,roles.size)
        assertEquals(setOf(a.id,b.id),roles.map{it.id}.toSet())
        check(roles.all{it.bookUrl==scope}&&roles.map{it.entityUuid}.toSet()==setOf(uuidA,uuidB)){"Exact fixture role scope required"}
        assertEquals(a.id,appDb.bookCharacterDao.getCharacterByUuid(uuidA)?.id)
        assertEquals(b.id,appDb.bookCharacterDao.getCharacterByUuid(uuidB)?.id)
        for(id in listOf(uuidA,uuidB)) assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,appDb.bookCharacterDao.getCharacterByUuid(id)?.voiceBindingPolicy)
    }
    private fun archiveFile()=File(root,"input.zip").also{
        check(it.isFile&&it.canonicalFile.parentFile==root.canonicalFile&&it.canonicalFile.name==it.name&&it.length() in 1..64L*1024*1024)
    }
    private fun checkPending(indices:IntRange){
        for(i in indices) assertTrue("Missing queued chapter $i",RestoreRoleCacheReferences.hasPending(quarantine,scope,i,key(i)))
    }

    @Test fun sourcePublish100RoleProofs()=runBlocking(Dispatchers.IO){
        initialize("A")
        val(a,b)=seedRoles(41L)
        val detected=AtomicInteger()
        val catalogEpoch=TtsPluginManager.catalogVersion.value
        try{
            AiReadAloudRoleService.batchAssignmentExecutorOverride={_,c,p,_->
                detected.incrementAndGet()
                assertEquals(text(c.chapter.index),p)
                AiReadAloudRoleService.RequestResult(segments=listOf(AiReadAloudRoleService.Segment(0,0,p.single().length,
                    "character",a.name,characterId=a.id,confidence=1.0)),aiRequired=true,aiSatisfied=true)
            }
            for(i in 0 until count){
                val c=chapter(i);current(c);offline()
                val result=AiReadAloudRoleService.reidentifyChapter(book,c,text(i))
                assertEquals(AiReadAloudRoleState.STATUS_SUCCESS,result.status);assertEquals(key(i,c),result.cacheKey)
                val original=segment(row(i));assertEquals(0,original.getInt("start"));assertEquals(text(i).single().length,original.getInt("end"))
                val role=expectedRole(i,a,b)
                assertTrue(AiReadAloudRoleService.updateCachedSegmentAssignment(book,c,text(i),
                    AiReadAloudRoleService.ManualSegmentAssignment(0,0,text(i).single().length,"character",role.id,role.name,emotion(i),emotionTag(i))).success)
                val recapture=AiReadAloudRoleService.ensurePlayableCache(book,c,text(i),allowNewRequest=false)
                assertEquals(AiReadAloudRoleState.STATUS_SUCCESS,recapture.status);assertSemantic(i,row(i),a,b)
                assertEquals(i+1,detected.get())
            }
            assertEquals(catalogEpoch,TtsPluginManager.catalogVersion.value)
            assertRoles(a,b)
            val snapshot=appDb.runInTransaction(Callable{RestoreRoleCacheReferences.captureBackup(appDb,appDb.bookCharacterDao.allCharacters())})
            assertEquals(count,snapshot.rows.size);assertEquals(count,snapshot.evidence.size)
            assertEquals((0 until count).map{key(it)}.toSet(),snapshot.evidence.map{it.rowKey}.toSet())
            val sourceRows=snapshot.rows.associateBy{it.cacheKey}
            assertTrue(snapshot.evidence.all{it.proof.rowDigest==RestoreReadAloudCacheProjection.rowDigest(checkNotNull(sourceRows[it.rowKey]))})
            val semantic=digestAll(a,b)
            AiReadAloudRoleService.batchAssignmentExecutorOverride=null
            resetCurrent();offline()
            val output=File(root,"publication").apply{check(mkdir())}
            val pass=password()
            val published=try{Backup.backupLocked(context,output.absolutePath,BackupProtection.Full.authorized(pass),uploadCloud=false)}
                finally{pass.fill('\u0000')}
            assertFalse(published.basicOnly)
            val file=File(output,published.fileName)
            assertTrue(file.isFile&&file.canonicalFile.parentFile==output.canonicalFile&&file.length() in 1..64L*1024*1024)
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(file))
            val exact=File(root,"source.zip");check(!exact.exists()&&file.renameTo(exact));check(output.delete())
            offline()
            status("phase" to "SOURCE_COMPLETE","proofs" to "$count","recognitionFixtureCalls" to "${detected.get()}",
                "archiveSha" to sha(exact.readBytes()),"archiveBytes" to "${exact.length()}","semanticSha" to semantic)
        }finally{AiReadAloudRoleService.batchAssignmentExecutorOverride=null;resetCurrent()}
    }

    /** Abort before real dispatch: request callback is invoked inside the
     * production request-builder prior to newCall. Independent offline guard
     * and denied endpoint are additional fail-closed boundaries. */
    private suspend fun nextProbe(i:Int):Pair<Int,Boolean>{
        offline()
        val c=chapter(i);ReadBook.nextTextChapter=c
        val dispatch=AtomicInteger()
        var completed=false
        try{
            val result=withTimeout(15_000L){
                AiReadAloudRoleService.prepareNextCandidate(book,c,text(i),onDispatch={
                    dispatch.incrementAndGet()
                    throw CancellationException("Synthetic next probe forbids dispatch")
                },owner={ReadBook.book===book&&ReadBook.nextTextChapter===c})
            }
            // No promotion: all NEXT preview must remain speculative.
            completed=true
            if(result!=null) assertEquals(0,dispatch.get())
        }catch(ex:CancellationException){
            // A non-dispatch timeout/cancellation must never pass as zero.
            if(dispatch.get()==0)throw ex
        }finally{ReadBook.nextTextChapter=null}
        offline()
        return dispatch.get() to completed
    }

    @Test fun targetActivate100RoleProofsWithoutRecognition()=runBlocking(Dispatchers.IO){
        initialize("B")
        val expectedSha=checkNotNull(args.getString("role_cache_v3_expected_sha")).also{check(it.matches(Regex("[0-9a-f]{64}")))}
        val expectedSemantic=checkNotNull(args.getString("role_cache_v3_semantic_sha")).also{check(it.matches(Regex("[0-9a-f]{64}")))}
        val archive=archiveFile()
        assertEquals(expectedSha,sha(archive.readBytes()))
        val(a,b)=seedRoles(1041L)
        try{
            current(chapter(0))
            // Same pending-target chapter before import is a deliberate
            // pre-send control. It must attempt recognition but is cancelled
            // before network, and excluded from the 100 restored cohort.
            val control=nextProbe(1)
            assertEquals("Unqueued NEXT control must actually reach the dispatch boundary",1,control.first)
            assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty());assertRoles(a,b)
            resetCurrent()
            val fetched=Restore.fetchLocal(context,Uri.fromFile(archive))
            assertEquals(expectedSha,fetched.digest)
            val preview=Restore.prepareFetched(fetched,password())
            try{
                assertEquals(expectedSha,preview.preview.archiveDigest);assertFalse(preview.allowRemoteAssets)
                Restore.commitPrepared(preview,emptySet())
            }finally{Restore.discardPrepared(preview)}
            offline();assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty());assertRoles(a,b)
            val pending=Restore.prepareFetched(Restore.fetchPending(context,expectedSha),password())
            try{
                val token=pending.pendingSections.single{it.kind==Restore.PendingSectionKind.ROLE_CACHE}
                assertTrue(token.available)
                val staged=Restore.commitPendingSections(pending,setOf(token.token))
                assertEquals(count,staged.roleCachesQueued);assertFalse(Restore.PendingSectionKind.ROLE_CACHE in staged.applied)
            }finally{Restore.discardPrepared(pending)}
            offline();assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty());checkPending(0 until count)
            assertRoles(a,b)
            // Post-import control: an actual nonqueued chapter outside the
            // 100 valid records must still reach dispatch with current settings.
            // This prevents a disabled or broken NEXT path passing as zero.
            current(chapter(count-1))
            assertFalse(RestoreRoleCacheReferences.hasPending(quarantine,scope,count,key(count)))
            assertNull(appDb.aiReadAloudRoleCacheDao.get(key(count)))
            val afterImportControl=nextProbe(count)
            assertEquals("Post-import unqueued NEXT must reach dispatch",1,afterImportControl.first)
            assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty());checkPending(0 until count);assertRoles(a,b)
            current(chapter(0))
            val probe=nextProbe(1)
            // Receipt emitted BEFORE assertion: current implementation can
            // dispatch with an exact pending cache. Stop immediately if so.
            status("phase" to "PENDING_NEXT_GATE","archiveSha" to expectedSha,"queued" to "$count",
                "unqueuedControlDispatch" to "${control.first}","postImportControlDispatch" to "${afterImportControl.first}",
                "pendingDispatch" to "${probe.first}",
                "pendingCompleted" to "${probe.second}","activeRows" to "${appDb.aiReadAloudRoleCacheDao.all().size}")
            assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty());checkPending(0 until count);assertRoles(a,b)
            assertEquals("Exact pending NEXT must not dispatch recognition",0,probe.first)
            assertTrue("NEXT must complete, not timeout/cancel",probe.second)
            // Actual CURRENT cache admission, with no permission to request a
            // replacement on a miss. A miss is a failed gate, never retried.
            for(i in 0 until count){
                val c=chapter(i);current(c);offline()
                val result=AiReadAloudRoleService.ensurePlayableCache(book,c,text(i),allowNewRequest=false)
                assertEquals("CURRENT chapter $i failed",AiReadAloudRoleState.STATUS_SUCCESS,result.status)
                assertSemantic(i,row(i),a,b);assertEquals(i+1,appDb.aiReadAloudRoleCacheDao.all().size)
                if(i+1<count){
                    val next=nextProbe(i+1)
                    if(next.first!=0||!next.second){
                        status("phase" to "LATER_PENDING_NEXT_FAILURE","chapter" to "${i+1}",
                            "pendingDispatch" to "${next.first}","pendingCompleted" to "${next.second}",
                            "activeRows" to "${appDb.aiReadAloudRoleCacheDao.all().size}")
                    }
                    assertEquals("Queued NEXT chapter ${i+1} dispatched",0,next.first);assertTrue(next.second)
                    assertEquals(i+1,appDb.aiReadAloudRoleCacheDao.all().size)
                    assertTrue(RestoreRoleCacheReferences.hasPending(quarantine,scope,i+1,key(i+1)))
                }
            }
            assertEquals(expectedSemantic,digestAll(a,b));assertRoles(a,b);offline()
            status("phase" to "TARGET_100_CURRENT_COMPLETE","archiveSha" to expectedSha,"activeRows" to "$count",
                "semanticSha" to expectedSemantic,"pendingDispatch" to "0","newRecognitionAllowed" to "false")
        }finally{AiReadAloudRoleService.batchAssignmentExecutorOverride=null;resetCurrent()}
    }
}
