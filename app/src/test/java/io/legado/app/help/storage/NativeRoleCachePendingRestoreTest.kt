package io.legado.app.help.storage

import android.app.Application
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiReadAloudRoleState
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual current source service commit, real full protected backup/retained
 * scope, then actual CURRENT ensureCache consumes without AI or role creation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRoleCachePendingRestoreTest {
    @Test fun actualCurrentRoleCacheRoundtripRequiresContentAndPreservesExplicitDefault(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        val prefs=app.defaultSharedPreferences;assertTrue(prefs.edit().clear().commit())
        val out=File(app.cacheDir,"role-cache-original").apply{mkdirs()}
        val book=Book(bookUrl="https://fixture.invalid/book",origin="https://fixture.invalid/source",
            name="Fixture book",author="Fixture author")
        val scope=BookIdentity.key(book)
        val role=BookCharacter(bookUrl=scope,name="张甲",gender="男",
            entityUuid=BookCharacter.newEntityUuid(),roleLevel=BookCharacter.ROLE_MAIN,
            roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL).withManualVoiceRoute("")
        val text=listOf("张甲说话")
        // The second restored chapter genuinely requires model recognition
        // without its archive. This makes the pre-send control non-trivial.
        val nextText=listOf("张甲说：“这是专门用于下一章角色识别验证的长对话。”")
        fun chapter(i:Int)=TextChapter(BookChapter(url="https://fixture.invalid/chapter/$i",bookUrl=book.bookUrl,
            title="Chapter $i",index=i),i,"Chapter $i",2,false,false,false,null).apply{isCompleted=true}
        val first=chapter(0);val second=chapter(1)
        fun ioChapter(c:TextChapter){ReadBook.book=book;ReadBook.curTextChapter=c;ReadBook.durChapterIndex=c.chapter.index}
        fun <T> io(label:String,block:suspend()->T):T{
            val job=FutureTask{runBlocking{block()}}
            val worker=Thread(job,"role-cache-qa-worker").apply{isDaemon=true;start()}
            try{
                repeat(900){
                    if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
                }
                error("Fixture timed out: $label")
            }finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        try{MockWebServer().use{server->
            server.start()
            AppConfig.aiProviderList=listOf(AiProviderConfig("fixture-provider","Fixture",server.url("/v1/").toString(),apiKey="synthetic-only"))
            AppConfig.aiModelConfigList=listOf(AiModelConfig("fixture-model","fixture-provider","synthetic-model"))
            AppConfig.aiReadAloudRoleModelId="fixture-model"
            AppConfig.aiReadAloudRoleEnabled=true
            prefs.edit().putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false).commit()
            io("seed source role"){
                appDb.bookSourceDao.insert(BookSource(bookSourceUrl=book.origin,bookSourceName="Synthetic"))
                appDb.bookDao.insert(book)
                role.id=appDb.bookCharacterDao.insertCharacter(role)
            }
            var syntheticRoleCalls=0
            AiReadAloudRoleService.batchAssignmentExecutorOverride={_,_,paragraphs,_->
                syntheticRoleCalls++
                AiReadAloudRoleService.RequestResult(segments=listOf(
                    AiReadAloudRoleService.Segment(0,0,paragraphs.single().length,"character",role.name,characterId=role.id,confidence=1.0)),
                    aiRequired=true,aiSatisfied=true)
            }
            ioChapter(first)
            val noRequest=io("uncached current local-only") {
                AiReadAloudRoleService.ensurePlayableCache(book,first,text,allowNewRequest=false)
            }
            assertEquals(AiReadAloudRoleState.STATUS_FAILED,noRequest.status)
            assertTrue(noRequest.error.contains("点击继续"))
            assertEquals(0,syntheticRoleCalls)
            assertEquals(0,server.requestCount)
            io("no speculative running or failed row"){assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty())}
            val old0=io("real source CURRENT first"){
                val result=AiReadAloudRoleService.reidentifyChapter(book,first,text)
                val key=result.cacheKey;check(key.isNotBlank())
                checkNotNull(appDb.aiReadAloudRoleCacheDao.get(key))
            }
            val cached=io("cached current local-only") {
                AiReadAloudRoleService.ensurePlayableCache(book,first,text,allowNewRequest=false)
            }
            assertEquals(AiReadAloudRoleState.STATUS_SUCCESS,cached.status)
            assertEquals(old0.cacheKey,cached.cacheKey)
            assertEquals(1,syntheticRoleCalls)
            assertEquals(0,server.requestCount)
            ioChapter(second)
            val old1=io("real source CURRENT second"){
                val result=AiReadAloudRoleService.reidentifyChapter(book,second,nextText)
                checkNotNull(appDb.aiReadAloudRoleCacheDao.get(result.cacheKey))
            }
            assertEquals(2,syntheticRoleCalls)
            AiReadAloudRoleService.batchAssignmentExecutorOverride=null
            assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,io("source explicit default"){appDb.bookCharacterDao.getCharacter(role.id)?.voiceBindingPolicy})
            val sourceRows=io("proof snapshot"){RestoreRoleCacheReferences.captureBackup(appDb,appDb.bookCharacterDao.allCharacters())}
            assertEquals(2,sourceRows.evidence.size)
            io("protected original"){ProtectedZipFixture.write(app,out.absolutePath)}
            val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
            ProtectedZipFixture.inner(zip){archive->
                assertNotNull(archive.getEntry(ExtendedFeatureBackup.AI_ROLE_CACHE_FILE))
                assertNotNull(archive.getEntry(RestoreRoleCacheReferences.EVIDENCE_FILE))
            }
            // Different numeric local ID, same actual UUID and explicit
            // manual-default policy; no legacy-unknown inference.
            val target=role.copy(id=role.id+1000)
            io("new target device state"){
                appDb.aiReadAloudRoleCacheDao.deleteByKey(old0.cacheKey)
                appDb.aiReadAloudRoleCacheDao.deleteByKey(old1.cacheKey)
                appDb.bookCharacterDao.deleteCharacter(role)
                appDb.bookCharacterDao.insertCharacter(target)
            }
            val pre=io("initial archive"){ProtectedZipFixture.prepare(app,zip)}
            io("initial no role cache consent"){Restore.commitPrepared(pre,emptySet())}
            io("no initial activation"){
                assertNull(appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey))
                assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,appDb.bookCharacterDao.getCharacterByUuid(role.entityUuid)?.voiceBindingPolicy)
            }
            val pending=io("exact retained source"){ProtectedZipFixture.preparePending(app,zip)}
            val archiveDigest=pending.preview.archiveDigest
            val token=pending.pendingSections.single{it.kind==Restore.PendingSectionKind.ROLE_CACHE}
            assertTrue(token.available)
            val result=io("explicit queue only"){Restore.commitPendingSections(pending,setOf(token.token))}
            assertEquals(2,result.roleCachesQueued)
            assertFalse(Restore.PendingSectionKind.ROLE_CACHE in result.applied)
            io("queued but not active"){assertNull(appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey));assertNull(appDb.aiReadAloudRoleCacheDao.get(old1.cacheKey))}
            val q=File(app.filesDir,"restore-quarantine")
            val local=BackupAES()
            // Direct service test, no actual provider call. An unqueued
            // adjacent chapter must reach the production onDispatch boundary;
            // abort there before newCall. The staged exact next chapter must
            // instead return normally without dispatch, row or queued mutation.
            AppConfig.aiReadAloudNextPreanalysis=true
            assertTrue(AppConfig.aiReadAloudNextPreanalysis)
            assertTrue(AppConfig.aiReadAloudRoleEnabled)
            assertEquals("fixture-model",AppConfig.aiReadAloudRoleModelConfig?.id)
            assertEquals(server.url("/v1/").toString(),AppConfig.aiProviderForModel(
                checkNotNull(AppConfig.aiReadAloudRoleModelConfig))?.baseUrl)
            assertTrue(ReadAloudRolePreprocessor.process(nextText).units.any{it.needsAi})
            fun probeNext(target:TextChapter,expectedDispatch:Int,ownerAllowed:Boolean=true){
                var dispatches=0
                var completed=false
                var speculative:AiReadAloudRoleService.NextRoleCandidate?=null
                ReadBook.nextTextChapter=target
                try{
                    io("next pre-send control or pending admission"){
                        try{
                            speculative=withTimeout(15_000L){
                                AiReadAloudRoleService.prepareNextCandidate(book,target,nextText,onDispatch={
                                    dispatches++
                                    throw CancellationException("Fixture forbids provider dispatch before newCall")
                                },owner={ownerAllowed&&ReadBook.book===book&&ReadBook.nextTextChapter===target})
                            }
                            completed=true
                        }catch(e:CancellationException){
                            if(dispatches==0)throw e
                        }
                    }
                    assertEquals(expectedDispatch,dispatches)
                    assertEquals(expectedDispatch==0,completed)
                    assertNull(speculative)
                    assertEquals(0,server.requestCount)
                }finally{ReadBook.nextTextChapter=null}
            }
            ioChapter(second)
            val unqueued=chapter(2)
            probeNext(unqueued,1)
            // Actual direct service admission also preserves the disabled,
            // incomplete and caller-revoked paths. No paid endpoint is used.
            probeNext(unqueued,0,ownerAllowed=false)
            unqueued.isCompleted=false
            probeNext(unqueued,0)
            unqueued.isCompleted=true
            AppConfig.aiReadAloudNextPreanalysis=false
            try{probeNext(unqueued,0)}finally{AppConfig.aiReadAloudNextPreanalysis=true}
            val unqueuedKey=io("unrelated exact live key"){
                checkNotNull(AiReadAloudRoleService.cacheKeyFor(book,unqueued,nextText))
            }
            for((status,retries) in listOf(AiReadAloudRoleCache.STATUS_PENDING to 0,
                AiReadAloudRoleCache.STATUS_RUNNING to 0,AiReadAloudRoleCache.STATUS_FAILED to 3)){
                val row=old1.copy(cacheKey=unqueuedKey,chapterIndex=2,chapterKey=unqueued.chapter.url.orEmpty(),
                    chapterTitle=unqueued.chapter.title,status=status,retryCount=retries,
                    segmentsJson="",createdCharacterIdsJson="")
                io("seed unrelated guarded live row"){appDb.aiReadAloudRoleCacheDao.upsert(row)}
                try{
                    probeNext(unqueued,0)
                    io("guarded live row unchanged"){
                        assertEquals(row,appDb.aiReadAloudRoleCacheDao.get(unqueuedKey))
                    }
                }finally{io("remove unrelated guarded live row"){appDb.aiReadAloudRoleCacheDao.deleteByKey(unqueuedKey)}}
            }
            ioChapter(first)
            io("exact second pending before NEXT"){
                assertTrue(RestoreRoleCacheReferences.hasPending(q,scope,1,old1.cacheKey))
            }
            probeNext(second,0)
            io("NEXT preserves exact pending and no live mutation"){
                assertTrue(RestoreRoleCacheReferences.hasPending(q,scope,1,old1.cacheKey))
                assertTrue(appDb.aiReadAloudRoleCacheDao.all().isEmpty())
                assertEquals(target.id,appDb.bookCharacterDao.getCharacterByUuid(role.entityUuid)?.id)
            }

            val pendingContext=RestoreReadAloudCacheProjection.Current("fixture-current-owner",scope,first.chapter.url,0,first.chapter.title,
                old0.mode,ReadAloudRolePreprocessor.VERSION,old0.characterHash,old0.voiceHash,true)
            // Actual queued data cannot yield a cache when current content or
            // owner has changed. No model call made in these direct admission checks.
            io("changed content"){
                assertNull(RestoreRoleCacheReferences.activate(appDb,q,old0.cacheKey,book,listOf("不是原文"),
                    {pendingContext},{true},{emptyMap()},{prefs.all},{it==archiveDigest},local::encryptBase64,local::decryptStr))
                assertNull(RestoreRoleCacheReferences.activate(appDb,q,old0.cacheKey,book,text,
                    {pendingContext},{false},{emptyMap()},{prefs.all},{it==archiveDigest},local::encryptBase64,local::decryptStr))
                assertNull(appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey))
            }
            ioChapter(first)
            val actual=io("actual current ensureCache"){AiReadAloudRoleService.ensureCache(book,first,text)}
            assertTrue(actual.segmentCount>0)
            val activated=io("actual restored row"){checkNotNull(appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey))}
            val segments=org.json.JSONObject(activated.segmentsJson).getJSONArray("segments")
            assertEquals(target.id,segments.getJSONObject(0).getLong("characterId"))
            assertEquals("[]",activated.createdCharacterIdsJson)
            assertEquals(0,server.requestCount)
            // A completed real live success is still eligible for the
            // preexisting read-only cache candidate path; a retained pending
            // file must not hide already activated local results.
            ReadBook.nextTextChapter=first
            try{
                val reused=io("NEXT live success remains usable"){
                    AiReadAloudRoleService.prepareNextCandidate(book,first,text,onDispatch={
                        fail("Live success must not recognize again")
                    },owner={ReadBook.book===book&&ReadBook.nextTextChapter===first})
                }
                assertNotNull(reused)
                assertEquals(activated,reused?.priorSuccess)
                assertEquals(0,server.requestCount)
                io("live reuse is read-only"){assertEquals(activated,appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey))}
            }finally{ReadBook.nextTextChapter=null}
            val replay=io("actual repeated CURRENT"){AiReadAloudRoleService.ensureCache(book,first,text)}
            assertTrue(replay.segmentCount>0)
            assertEquals(target.id,io("local UUID stable"){appDb.bookCharacterDao.getCharacterByUuid(role.entityUuid)?.id})
            // Delete one live role and ensure legacy repair cannot recreate it
            // from exact restored archive segments; no AI request follows.
            io("delete local role"){appDb.bookCharacterDao.deleteCharacter(target)}
            val stale=io("stale restored cache"){AiReadAloudRoleService.ensureCache(book,first,text)}
            assertTrue(stale.error.contains("明确重新识别"))
            io("no name resurrection"){assertNull(appDb.bookCharacterDao.getCharacterByUuid(role.entityUuid))}
            assertEquals(0,server.requestCount)
            // User clear of still queued second chapter invalidates receipt,
            // and explicit discard keeps the already live first cache intact.
            io("clear queued chapter"){AiReadAloudRoleService.clearChapterCache(scope,1)}
            io("discard original owner"){assertTrue(Restore.discardPending(app,archiveDigest))}
            io("live remains, pending no resurrection"){
                assertEquals(activated,appDb.aiReadAloudRoleCacheDao.get(old0.cacheKey))
                val context2=pendingContext.copy(chapterUrl=second.chapter.url,chapterIndex=1,chapterTitle=second.chapter.title)
                assertNull(RestoreRoleCacheReferences.activate(appDb,q,old1.cacheKey,book,nextText,
                    {context2},{true},{emptyMap()},{prefs.all},{false},local::encryptBase64,local::decryptStr))
                assertNull(appDb.aiReadAloudRoleCacheDao.get(old1.cacheKey))
            }
            assertEquals(0,server.requestCount)
        }}finally{
            AiReadAloudRoleService.batchAssignmentExecutorOverride=null
            ReadBook.nextTextChapter=null;ReadBook.curTextChapter=null;ReadBook.book=null
            out.deleteRecursively()
        }
    }
}
