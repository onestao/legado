package io.legado.app.help.storage

import android.app.Application
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.os.Bundle
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.tts.plugin.api.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual manager, PackageManager service discovery and provider classloader.
 * The registered fixture factory has no network/native dependency. SDK27 uses
 * the actual legacy package-signature branch (SDK28+ signed proof is separately
 * represented in the two-Room restore tests). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[27],application=Application::class,manifest=Config.NONE)
class NativeRestorePluginReconcileTest {
    @Test fun reconcileNeverLoadsTrustedUnloadedAndOnlyRevokesInvalidLiveProvider() {
        check(System.getProperty("native.qa.resources.enabled") == "true")
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val pkg=app.packageName
        val pm=shadowOf(app.packageManager)
        val sig=byteArrayOf(42,23,12,10)
        @Suppress("DEPRECATION")
        checkNotNull(pm.getInternalMutablePackageInfo(pkg)).signatures=arrayOf(Signature(sig))
        val cert=MessageDigest.getInstance("SHA-256").digest(sig).joinToString(""){"%02x".format(it)}
        val service=ServiceInfo().apply {
            packageName=pkg
            name="$pkg.RestoreIdentityFixtureService"
            applicationInfo=app.applicationInfo
            exported=true
            enabled=true
            metaData=Bundle().apply {
                putString(TtsPluginContract.META_FACTORY_CLASS,RestoreIdentityFixtureFactory::class.java.name)
                putInt(TtsPluginContract.META_API_VERSION,TtsPluginContract.API_VERSION)
                putString(TtsPluginContract.META_DISPLAY_NAME,"Synthetic fixture")
            }
        }
        pm.addResolveInfoForIntent(Intent(TtsPluginContract.ACTION_TTS_PLUGIN),ResolveInfo().apply{serviceInfo=service})
        fun <T> onIo(block:()->T):T {
            val task=FutureTask<T> { block() }
            Thread(task,"restore-reconcile-fixture").apply{isDaemon=true;start()}
            return task.get(10,TimeUnit.SECONDS)
        }
        val evidence=mapOf(pkg to cert)
        assertEquals(cert,TtsPluginManager.installedTrustIdentities()[pkg])
        assertEquals(0,RestoreIdentityFixtureFactory.created)
        onIo {
            appDb.ttsPluginDao.upsertTrust(TtsPluginTrust(pkg,true,cert))
            // Restore-like reconciliation may not call the factory.
            TtsPluginManager.reconcileRestoredTrust(evidence)
            assertEquals(0,RestoreIdentityFixtureFactory.created)
            assertNull(TtsPluginManager.findProvider("restore_fixture_engine",includeDisabled=true))
            // Explicit normal refresh, not Restore, is the supported loading route.
            val info=TtsPluginManager.refreshPlugins(notifyReadAloud=false).single{it.packageName==pkg}
            assertEquals(TtsPluginStatus.LOADED,info.status)
            val live=checkNotNull(TtsPluginManager.findProvider("restore_fixture_engine",includeDisabled=true))
            assertEquals(1,RestoreIdentityFixtureFactory.created)
            TtsPluginManager.reconcileRestoredTrust(evidence)
            assertSame(live,TtsPluginManager.findProvider("restore_fixture_engine",includeDisabled=true))
            assertEquals(1,RestoreIdentityFixtureFactory.created)
            assertEquals(0,RestoreIdentityFixtureFactory.released)
            appDb.ttsPluginDao.upsertTrust(TtsPluginTrust(pkg,false,cert))
            TtsPluginManager.reconcileRestoredTrust(evidence)
            assertNull(TtsPluginManager.findProvider("restore_fixture_engine",includeDisabled=true))
            assertEquals(1,RestoreIdentityFixtureFactory.released)
            assertEquals(1,RestoreIdentityFixtureFactory.created)
            TtsPluginManager.reconcileRestoredTrust(evidence)
            assertEquals(1,RestoreIdentityFixtureFactory.released)
        }
    }
}

class RestoreIdentityFixtureFactory : TtsPluginFactory {
    companion object { var created=0; var released=0 }
    override val pluginId="restore.fixture"
    override val displayName="Restore fixture"
    override fun createProviders(host:TtsPluginHost):List<TtsEngineProvider> {
        created++
        return listOf(object:TtsEngineProvider {
            override val descriptor=TtsEngineDescriptor(engineCode="restore_fixture_engine",
                displayName="Fixture",mode=TtsEngineMode.ONLINE)
            override fun synthesize(request:TtsSynthesisRequest,cancellation:TtsCancellationSignal):TtsAudioData =
                error("Restore must not invoke synthesis")
            override fun release() { released++ }
        })
    }
}
