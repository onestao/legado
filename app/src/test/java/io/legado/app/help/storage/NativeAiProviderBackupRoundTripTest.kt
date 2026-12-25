package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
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
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** Complete local synthetic archive via the real Backup/Restore entrypoints. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiProviderBackupRoundTripTest {
    @Test fun actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs = app.defaultSharedPreferences
        prefs.edit().clear().commit()
        // Synthetic data only; uploads disabled and no cloud accounts configured.
        val a = AiProviderConfig("a","Fixture A","https://a.invalid/v1",apiKey="synthetic-key-a")
        val b = AiProviderConfig("b","Fixture B","https://b.invalid/v1",apiKey="synthetic-key-b")
        AppConfig.aiProviderList = listOf(a,b)
        AppConfig.aiModelConfigList = listOf(AiModelConfig("a1","a","alpha"),AiModelConfig("b1","b","beta"))
        assertTrue(AppConfig.reorderAiProviders(listOf("a","b"),listOf("b","a")))
        assertTrue(AppConfig.setDefaultAiProvider("b","b1"))
        AppConfig.aiAskModelId = "a1"
        AppConfig.aiSummaryModelId = null
        // Explicitly absent legacy key must not clear a target choice.
        prefs.edit().remove(PreferKey.aiReadAloudRoleModelId).commit()
        val out = File(app.cacheDir,"synthetic-ai-backup").apply{mkdirs()}
        fun <T> background(block: suspend () -> T): T {
            val job = FutureTask { runBlocking { block() } }
            val worker = Thread(job, "synthetic-backup-worker").apply { isDaemon = true; start() }
            try {
                // Restore may post immediate main work while the IO job is still
                // active. One queued runnable per iteration is bounded, unlike a
                // drain of recursively posted tasks. Preserve original budget.
                repeat(600) { i ->
                    if(i%50==0) { println("AI-ZIP-FIXTURE pump $i begin"); System.out.flush() }
                    if(job.isDone) return job.get(2,TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    if(i%50==0) { println("AI-ZIP-FIXTURE pump $i end"); System.out.flush() }
                    if(job.isDone) return job.get(2,TimeUnit.SECONDS)
                    Thread.sleep(20)
                }
                throw AssertionError("Actual Backup/Restore did not finish")
            } finally {
                if(!job.isDone) { job.cancel(true); worker.interrupt() }
            }
        }
        try {
            println("AI-ZIP-FIXTURE backup begin"); System.out.flush()
            background { Backup.backupLocked(app,out.absolutePath,uploadCloud=false) }
            println("AI-ZIP-FIXTURE backup end"); System.out.flush()
            val zip = checkNotNull(out.listFiles()?.singleOrNull { it.extension=="zip" })
            ZipFile(zip).use { archive ->
                assertNotNull(archive.getEntry("config.xml"))
            }
            AppConfig.aiProviderList = listOf(a,b)
            assertTrue(AppConfig.setDefaultAiProvider("a","a1"))
            AppConfig.aiAskModelId = "b1"
            AppConfig.aiSummaryModelId = "a1"
            AppConfig.aiReadAloudRoleModelId = "a1"
            println("AI-ZIP-FIXTURE restore begin"); System.out.flush()
            background {
                BackupArchiveExtractor.extract(zip,File(Backup.backupPath))
                Restore.restoreLocked(Backup.backupPath)
            }
            println("AI-ZIP-FIXTURE restore end"); System.out.flush()
            assertEquals(listOf(b,a), AppConfig.aiProviderList)
            assertEquals("b1",AppConfig.aiCurrentModelId)
            assertEquals("a1",AppConfig.aiAskModelId)
            assertEquals(AppConfig.AI_FOLLOW_DEFAULT,prefs.getString(PreferKey.aiSummaryModelId,null))
            assertEquals("b1",AppConfig.aiSummaryModelId)
            assertEquals("a1",AppConfig.aiReadAloudRoleModelId)
        } finally { out.deleteRecursively() }
    }
}
