package io.legado.app.help.storage

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.data.appDb
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.LocalConfig
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
import java.util.zip.ZipFile

/** Real local archive entrypoints, synthetic application and DB only, no uploads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeExtendedFeatureBackupZipTest {
    @Test fun actualZipKeepsSetsAndSafePluginRowsAndReportsQuarantine() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        // Real framework Settings API, isolated synthetic device ID; set
        // before AppConst.androidId is initialized or source login is saved.
        assertTrue(android.provider.Settings.System.putString(app.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID,"0123456789abcdef"))
        assertEquals("0123456789abcdef",io.legado.app.constant.AppConst.androidId)
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs=app.defaultSharedPreferences
        val videoPrefs=app.getSharedPreferences(VIDEO_PREF_NAME,Context.MODE_PRIVATE)
        prefs.edit().clear().putStringSet("fixture_set",setOf("alpha","beta")).putStringSet("fixture_empty",emptySet()).commit()
        videoPrefs.edit().clear().putStringSet("fixture_video",setOf("v1","v2")).commit()
        val out=File(app.cacheDir,"synthetic-extended-backup").apply{mkdirs()}
        fun <T> background(label:String, block:suspend ()->T):T {
            println("EXTENDED-ZIP $label begin");System.out.flush()
            val job=FutureTask { runBlocking { block() } }
            val worker=Thread(job,"extended-backup-fixture").apply{isDaemon=true;start()}
            try {
                repeat(600) { i ->
                    if(job.isDone) return job.get(2,TimeUnit.SECONDS).also {println("EXTENDED-ZIP $label end");System.out.flush()}
                    if(i%50==0){println("EXTENDED-ZIP $label pump $i");System.out.flush()}
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    Thread.sleep(20)
                }
                throw AssertionError("Synthetic local fixture timed out: $label")
            } finally {if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        val engine= TtsVoicePackEngine(engineCode="fixture_e",name="Fixture",sourcePluginId="fixture.pkg",configJson="{\"token\":\"synthetic-only\"}")
        val track=TtsVoicePackSpeaker(id="fixture_e:one",engineCode="fixture_e",code="one",name="One")
        val role=AiReadAloudRoleCache(cacheKey="fixture-role",bookUrl="fixture://book",chapterIndex=0,segmentsJson="[{\"characterId\":123}]")
        val memory=io.legado.app.data.entities.AiMemoryItem(memoryId="fixture-ai-memory",content="synthetic-memory-secret").let{
            it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))
        }
        val source=io.legado.app.data.entities.BookSource(bookSourceUrl="https://fixture.invalid/source",bookSourceName="Synthetic")
        val book=io.legado.app.data.entities.Book(bookUrl="https://fixture.invalid/book",origin=source.bookSourceUrl,
            name="Synthetic",author="Fixture")
        val chapter=io.legado.app.data.entities.BookChapter(bookUrl=book.bookUrl,url="https://fixture.invalid/chapter",title="One",index=0)
        val summaryInput=io.legado.app.help.ai.AiChapterSummaryService.SummaryInput(book,chapter,"synthetic actual full content")
        val summary=io.legado.app.data.entities.BookAiChapterSummary(cacheKey=summaryInput.cacheKey,bookUrl=book.bookUrl,
            bookName=book.name,chapterIndex=0,chapterKey=summaryInput.chapterKey,chapterTitle=chapter.title,
            contentHash=summaryInput.contentHash,summary="synthetic-private-summary",modelId="old-model",modelName="Historical")
        val rule=io.legado.app.data.entities.ParagraphRule(id=883,name="Private fixture rule",script="java.put('never','executed')")
        val button=io.legado.app.data.entities.ReadMenuCustomButton(id=884,name="Private fixture button",script="java.put('never','button')")
        val layout=io.legado.app.ui.book.read.ReadMenuButtonConfig.ButtonLayout(
            listOf(io.legado.app.ui.book.read.ReadMenuButtonConfig.ButtonRef("custom",button.id.toString(),"layout-fixture-private-sentinel")),emptyList())
        prefs.edit().putString(PreferKey.readMenuButtonLayout,io.legado.app.utils.GSON.toJson(layout)).commit()
        try {
            background("seed") {
                appDb.ttsPluginDao.upsertEngine(engine)
                appDb.ttsPluginDao.upsertSpeakers(listOf(track))
                appDb.ttsPluginDao.upsertTrust(TtsPluginTrust("fixture.pkg",true,"AB".repeat(32)))
                appDb.aiReadAloudRoleCacheDao.upsert(role)
                appDb.aiMemoryDao.upsertItemWithFts(memory)
                appDb.bookSourceDao.insert(source);appDb.bookDao.insert(book);appDb.bookChapterDao.insert(chapter)
                appDb.bookAiChapterSummaryDao.upsert(summary)
                appDb.paragraphRuleDao.insert(rule);appDb.readMenuCustomButtonDao.insert(button)
                appDb.paragraphRuleDao.insertBookRule(io.legado.app.data.entities.BookParagraphRule(book.bookUrl,rule.id,true))
                appDb.paragraphRuleDao.putVar(io.legado.app.data.entities.ParagraphRuleVar(rule.id,"token","synthetic-rule-token"))
                io.legado.app.help.CacheManager.put("v_paragraph_rule_${rule.id}_auth","synthetic-script-runtime")
                io.legado.app.help.CacheManager.put("sourceVariable_read_menu_button_${button.id}","synthetic-menu-runtime")
            }
            background("backup") { ProtectedZipFixture.write(app,out.absolutePath) }
            val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
            ProtectedZipFixture.inner(zip) { archive ->
                val entry=checkNotNull(archive.getEntry(ExtendedFeatureBackup.TTS_PLUGINS_FILE))
                val encoded=archive.getInputStream(entry).bufferedReader().use{it.readText()}
                assertFalse(encoded.contains("synthetic-only"))
                assertTrue(ProtectedZipFixture.decrypt(encoded).contains("synthetic-only"))
                assertNotNull(archive.getEntry("config.xml"));assertNotNull(archive.getEntry("videoConfig.xml"))
                assertNull(archive.getEntry(ExtendedFeatureBackup.AI_MEMORY_FILE))
                val encryptedMemory=archive.getInputStream(checkNotNull(archive.getEntry(RestoreAiMemoryReferences.MEMORY_V1))).bufferedReader().readText()
                assertFalse(encryptedMemory.contains("synthetic-memory-secret"))
                assertTrue(ProtectedZipFixture.decrypt(encryptedMemory).contains("synthetic-memory-secret"))
                assertNull(archive.getEntry(ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE))
                val encryptedSummary=archive.getInputStream(checkNotNull(archive.getEntry(RestoreAiMemoryReferences.SUMMARY_V1))).bufferedReader().readText()
                assertFalse(encryptedSummary.contains("synthetic-private-summary"))
                assertTrue(ProtectedZipFixture.decrypt(encryptedSummary).contains("synthetic-private-summary"))
                assertNull(archive.getEntry(ExtendedFeatureBackup.PARAGRAPH_RULES_FILE))
                assertNull(archive.getEntry(ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE))
                assertNull(archive.getEntry(RestoreExecutableRules.OLD_RUNTIME))
                listOf(RestoreExecutableRules.PARAGRAPH_V1 to "synthetic-rule-token",
                    RestoreExecutableRules.BUTTONS_V1 to "Private fixture button",
                    RestoreExecutableRules.LAYOUT_V1 to "layout-fixture-private-sentinel",
                    RestoreExecutableRules.RUNTIME_V2 to "synthetic-script-runtime").forEach{(name,privateValue)->
                    val encoded=archive.getInputStream(checkNotNull(archive.getEntry(name))).bufferedReader().readText()
                    assertFalse(encoded.contains(privateValue));assertTrue(ProtectedZipFixture.decrypt(encoded).contains(privateValue))
                }
                assertFalse(archive.getInputStream(checkNotNull(archive.getEntry("config.xml"))).bufferedReader().readText().contains(PreferKey.readMenuButtonLayout))
            }
            val recordedTime=LocalConfig.lastBackup
            background("target-state") {
                appDb.ttsPluginDao.updateEngineConfig("fixture_e","{}",1L)
                appDb.ttsPluginDao.upsertSpeakers(listOf(TtsVoicePackSpeaker(id="extra",engineCode="fixture_e",code="extra",name="Keep")))
                appDb.ttsPluginDao.deleteTrust("fixture.pkg")
                // Delete the synthetic source cache before restore; imported numeric IDs must not activate.
                appDb.aiReadAloudRoleCacheDao.deleteByBook("fixture://book")
                appDb.aiMemoryDao.deleteItem(memory.memoryId)
                appDb.bookAiChapterSummaryDao.deleteByBook(book.bookUrl)
                appDb.paragraphRuleDao.deleteWithRelations(rule);appDb.readMenuCustomButtonDao.delete(button)
                io.legado.app.help.CacheManager.delete("v_paragraph_rule_${rule.id}_auth")
                io.legado.app.help.CacheManager.delete("sourceVariable_read_menu_button_${button.id}")
            }
            prefs.edit().remove(PreferKey.readMenuButtonLayout).putStringSet("fixture_set",setOf("wrong")).putStringSet("fixture_empty",setOf("wrong")).commit()
            videoPrefs.edit().putStringSet("fixture_video",setOf("old")).commit()
            val complete=background("restore") {
                ProtectedZipFixture.restore(app,zip)
            }
            assertFalse(complete)
            assertEquals(recordedTime,LocalConfig.lastBackup)
            assertEquals(setOf("alpha","beta"),prefs.getStringSet("fixture_set",null))
            assertEquals(emptySet<String>(),prefs.getStringSet("fixture_empty",null))
            assertEquals(setOf("v1","v2"),videoPrefs.getStringSet("fixture_video",null))
            background("verify") {
                assertEquals("{}",appDb.ttsPluginDao.getEngine("fixture_e")?.configJson)
                assertEquals("Keep",appDb.ttsPluginDao.getSpeakerById("extra")?.name)
                assertFalse(appDb.ttsPluginDao.getTrust("fixture.pkg")!!.enabled)
                assertNull(appDb.aiReadAloudRoleCacheDao.get("fixture-role"))
                assertNull(appDb.aiMemoryDao.item(memory.memoryId))
                assertNull(io.legado.app.help.ai.AiChapterSummaryService.cached(summaryInput))
                assertTrue(appDb.paragraphRuleDao.all().isEmpty());assertTrue(appDb.readMenuCustomButtonDao.all().isEmpty())
                assertFalse(prefs.contains(PreferKey.readMenuButtonLayout))
            }
            val pending=File(app.filesDir,"restore-quarantine/${ExtendedFeatureBackup.AI_ROLE_CACHE_FILE}.pending")
            assertTrue(pending.isFile)
            assertFalse(pending.readText().contains("characterId"))
            assertTrue(BackupAES().decryptStr(pending.readText().split("\n",limit=3)[2]).contains("fixture-role"))
            val approval=background("private preview"){ProtectedZipFixture.preparePending(app,zip)}
            assertTrue(approval.aiPrivate.present&&approval.aiPrivate.valid)
            background("private explicit ZIP consent"){Restore.commitPendingSections(approval,setOf(approval.aiPrivate.token))}
            background("actual consumer cache"){
                assertEquals(memory,appDb.aiMemoryDao.item(memory.memoryId))
                assertNull(appDb.bookAiChapterSummaryDao.get(summaryInput.cacheKey))
                assertNull(io.legado.app.help.ai.AiChapterSummaryService.cached(summaryInput.copy(content="different content")))
                assertEquals(summary.copy(modelId=""),io.legado.app.help.ai.AiChapterSummaryService.cached(summaryInput))
                appDb.bookAiChapterSummaryDao.deleteByBook(book.bookUrl)
                assertNull(io.legado.app.help.ai.AiChapterSummaryService.cached(summaryInput))
            }
            val exec=background("executable preview"){ProtectedZipFixture.preparePending(app,zip)}
            assertTrue(exec.executable.executableValid&&exec.executable.runtimeValid)
            background("executable and runtime explicit ZIP consent"){
                Restore.commitPendingSections(exec,setOf(exec.executable.executableToken,exec.executable.runtimeToken))
                val savedRule=appDb.paragraphRuleDao.all().single()
                val savedButton=appDb.readMenuCustomButtonDao.all().single()
                assertTrue(savedRule.id!=rule.id);assertTrue(savedButton.id!=button.id)
                assertFalse(appDb.paragraphRuleDao.bookRules(book.bookUrl).single().enabled)
                assertEquals("synthetic-rule-token",appDb.paragraphRuleDao.varValue(savedRule.id,"token"))
                assertEquals("synthetic-script-runtime",appDb.cacheDao.get("v_paragraph_rule_${savedRule.id}_auth")?.value)
                assertEquals("synthetic-menu-runtime",appDb.cacheDao.get("sourceVariable_read_menu_button_${savedButton.id}")?.value)
                assertNull(appDb.cacheDao.get("v_paragraph_rule_${savedRule.id}_never"))
                assertFalse(prefs.contains(PreferKey.readMenuButtonLayout))
            }
        } finally {out.deleteRecursively()}
    }
}
