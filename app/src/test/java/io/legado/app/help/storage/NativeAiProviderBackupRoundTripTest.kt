package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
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
            background { ProtectedZipFixture.write(app,out.absolutePath) }
            println("AI-ZIP-FIXTURE backup end"); System.out.flush()
            val zip = checkNotNull(out.listFiles()?.singleOrNull { it.extension=="zip" })
            val originalConfig=ProtectedZipFixture.inner(zip) { archive ->
                archive.getInputStream(checkNotNull(archive.getEntry("config.xml"))).use{it.readBytes()}
            }
            val configFile=File(out,"captured-config.xml").apply{writeBytes(originalConfig)}
            val archived=BackupPreferenceXml.read(configFile)
            assertTrue((archived[PreferKey.aiProviderList] as String).contains("synthetic-key-a"))
            assertEquals("b1",archived[PreferKey.aiCurrentModelId])
            assertEquals("a1",archived[PreferKey.aiAskModelId])
            assertEquals(AppConfig.AI_FOLLOW_DEFAULT,archived[PreferKey.aiSummaryModelId])
            assertFalse(archived.containsKey(PreferKey.aiReadAloudRoleModelId))
            AppConfig.aiProviderList = listOf(a,b)
            assertTrue(AppConfig.setDefaultAiProvider("a","a1"))
            AppConfig.aiAskModelId = "b1"
            AppConfig.aiSummaryModelId = "a1"
            AppConfig.aiReadAloudRoleModelId = "a1"
            println("AI-ZIP-FIXTURE restore begin"); System.out.flush()
            background {
                val value=ProtectedZipFixture.prepare(app,zip)
                assertTrue("连接与账户配置待单独确认" in value.pendingReview)
                try{assertFalse(Restore.commitPrepared(value,emptySet()))}finally{Restore.discardPrepared(value)}
            }
            println("AI-ZIP-FIXTURE restore end"); System.out.flush()
            assertEquals(listOf(a,b), AppConfig.aiProviderList)
            assertEquals("a1",AppConfig.aiCurrentModelId)
            assertEquals("b1",AppConfig.aiAskModelId)
            assertEquals("a1",prefs.getString(PreferKey.aiSummaryModelId,null))
            assertEquals("a1",AppConfig.aiSummaryModelId)
            val pending=File(app.filesDir,"restore-quarantine/config.xml.pending")
            assertTrue(pending.isFile)
            assertFalse(pending.readText().contains("synthetic-key-a"))
            assertEquals(String(originalConfig,Charsets.UTF_8),BackupAES().decryptStr(pending.readText().split("\n",limit=3)[2]))
            // Actual explicitly selected catalogue only, then independently selected
            // default/function route, each reauthenticates the same retained archive.
            val extra=AiProviderConfig("local-extra","Keep local","https://local.invalid/v1",apiKey="local-only")
            AppConfig.aiProviderList=listOf(a,b,extra)
            AppConfig.aiModelConfigList=AppConfig.aiModelConfigList+AiModelConfig("extra-model","local-extra","keep")
            val cat=background{ProtectedZipFixture.preparePending(app,zip)}
            val catToken=cat.pendingSections.single{it.kind==Restore.PendingSectionKind.AI_CATALOGUE}
            assertTrue(catToken.available)
            val catResult=background{Restore.commitPendingSections(cat,setOf(catToken.token))}
            assertTrue(Restore.PendingSectionKind.AI_CATALOGUE in catResult.applied)
            assertEquals(listOf(b,a,extra),AppConfig.aiProviderList)
            assertEquals("a1",AppConfig.aiCurrentModelId)
            assertEquals("b1",AppConfig.aiAskModelId)
            assertEquals("a1",AppConfig.aiSummaryModelId)
            val routes=background{ProtectedZipFixture.preparePending(app,zip)}
            assertTrue(routes.pendingSections.none{it.kind==Restore.PendingSectionKind.AI_CATALOGUE})
            val routeToken=routes.pendingSections.single{it.kind==Restore.PendingSectionKind.AI_ROUTES}
            assertTrue(routeToken.available)
            val routeResult=background{Restore.commitPendingSections(routes,setOf(routeToken.token))}
            assertTrue(Restore.PendingSectionKind.AI_ROUTES in routeResult.applied)
            assertEquals("b1",AppConfig.aiCurrentModelId)
            assertEquals("a1",AppConfig.aiAskModelId)
            assertEquals(AppConfig.AI_FOLLOW_DEFAULT,prefs.getString(PreferKey.aiSummaryModelId,null))
            assertEquals("b1",AppConfig.aiSummaryModelId)
            // Missing old scene key never overwrites explicit local route.
            assertEquals("a1",AppConfig.aiReadAloudRoleModelId)
            assertEquals(listOf(b,a,extra),AppConfig.aiProviderList)
            assertEquals("extra-model",AppConfig.aiModelConfigList.single{it.providerId==extra.id}.id)
            // A later manual credential change is never automatically replayed from
            // previously completed archive; fresh status explicitly blocks old section.
            AppConfig.aiProviderList=AppConfig.aiProviderList.map{if(it.id==b.id)it.copy(apiKey="manual-new")else it}
            val changed=background{ProtectedZipFixture.preparePending(app,zip)}
            assertFalse(changed.pendingSections.single{it.kind==Restore.PendingSectionKind.AI_CATALOGUE}.available)
            assertFalse(changed.pendingSections.single{it.kind==Restore.PendingSectionKind.AI_ROUTES}.available)
            background{Restore.discardPrepared(changed)}
            assertEquals("manual-new",AppConfig.aiProviderList.single{it.id==b.id}.apiKey)

            assertEquals("a1",AppConfig.aiReadAloudRoleModelId)
        } finally { out.deleteRecursively() }
    }

    @Test fun actualTypedProviderConflictAndStaleRouteKeepLocalNoGatewayRequest() {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        val prefs=app.defaultSharedPreferences;prefs.edit().clear().commit()
        val root=File(app.cacheDir,"provider-conflict-fixture").apply{mkdirs()}
        val localCipher=BackupAES()
        fun <T> background(block:()->T):T{
            val work=FutureTask(block);Thread(work).apply{isDaemon=true;start()}
            try{
                repeat(600){if(work.isDone)return work.get(2,TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)}
                error("Provider fixture timed out")
            }finally{if(!work.isDone)work.cancel(true)}
        }
        try{
            okhttp3.mockwebserver.MockWebServer().use{a->okhttp3.mockwebserver.MockWebServer().use{b->
                val keep=AiProviderConfig("keep","Keep",a.url("/v1").toString(),apiKey="current-keep")
                val local=AiProviderConfig("conflict","Current",b.url("/local").toString(),apiKey="local-secret")
                val foreign=local.copy(baseUrl=b.url("/archived").toString(),apiKey="archived-secret")
                val m1=AiModelConfig("keep-model","keep","model-a")
                val m2=AiModelConfig("conflict-model","conflict","model-b")
                AppConfig.aiProviderList=listOf(keep,local);AppConfig.aiModelConfigList=listOf(m1,m2)
                assertTrue(AppConfig.setDefaultAiProvider(keep.id,m1.id));AppConfig.aiAskModelId=m1.id
                val incoming=mapOf(PreferKey.aiProviderList to io.legado.app.utils.GSON.toJson(listOf(foreign,keep)),
                    PreferKey.aiModelConfigList to io.legado.app.utils.GSON.toJson(listOf(m2,m1)),
                    PreferKey.aiCurrentProviderId to foreign.id,PreferKey.aiCurrentModelId to m2.id,
                    PreferKey.aiAskModelId to m2.id,PreferKey.aiSummaryModelId to AppConfig.AI_FOLLOW_DEFAULT)
                val expected=prefs.all
                val outcome=background{
                    RestoreAiProviderConfiguration.apply(appDb,root,"e".repeat(64),incoming,expected,true,true,
                        localCipher::encryptBase64,localCipher::decryptStr,{prefs.all},{false})
                }
                assertFalse(outcome.catalogueComplete);assertFalse(outcome.routesComplete);assertEquals(0,outcome.changed)
                assertEquals(listOf(keep,local),AppConfig.aiProviderList)
                assertEquals(m1.id,AppConfig.aiCurrentModelId);assertEquals(m1.id,AppConfig.aiAskModelId)
                val stale=prefs.all;AppConfig.aiAskModelId=m2.id
                val refused=background{
                    RestoreAiProviderConfiguration.apply(appDb,root,"f".repeat(64),incoming,stale,true,true,
                        localCipher::encryptBase64,localCipher::decryptStr,{prefs.all},{false})
                }
                assertFalse(refused.catalogueComplete);assertFalse(refused.routesComplete);assertEquals(m2.id,AppConfig.aiAskModelId)
                assertEquals("local-secret",AppConfig.aiProviderList.single{it.id==local.id}.apiKey)
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            }}
        }finally{prefs.edit().clear().commit();root.deleteRecursively()}
    }
}
