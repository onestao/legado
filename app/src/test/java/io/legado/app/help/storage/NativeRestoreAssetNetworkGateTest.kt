package io.legado.app.help.storage

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.constant.PreferKey
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.help.config.ThemePackageManager
import io.legado.app.help.config.TopBarConfig
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import splitties.init.injectAsAppCtx

/** Actual theme/package helper path. A configured synthetic loopback DAV
 * endpoint makes forbidden lookups observable; the explicit remote path must
 * still reach it. No external services and no fixtures bypassing restore code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class NativeRestoreAssetNetworkGateTest {
    @Test fun localAssetLookupNeverContactsCloudButExplicitRemoteLookupStillDoes() = runBlocking {
        check(System.getProperty("native.qa.resources.enabled") == "true")
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        MockWebServer().use { server ->
            server.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse = MockResponse().setResponseCode(207)
                    .setHeader("Content-Type","application/xml")
                    .setBody("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"></d:multistatus>""")
            }
            val prefs=app.defaultSharedPreferences
            prefs.edit().clear()
                .putString(PreferKey.cloudStorageType,"webdav")
                .putString(PreferKey.webDavUrl,server.url("/dav/").toString())
                .putString(PreferKey.webDavAccount,"fixture")
                .putString(PreferKey.webDavPassword,"fixture-password")
                .putString(PreferKey.topBarPackageDay,"fixture-missing-top")
                .putString(PreferKey.navigationBarPackageDay,"fixture-missing-bottom")
                .putString(PreferKey.dThemeName,"fixture-missing-theme")
                .putString(PreferKey.dThemeDirName,"fixture-missing-theme")
                .commit()
            // Actual connectivity gate. Fail rather than silently exercising
            // an offline fallback if this emulator's default network is absent.
            if(!NetworkUtils.isAvailable()){
                val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                    NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
            }
            assertTrue("Synthetic network must be available",NetworkUtils.isAvailable())
            AppCloudStorage.upConfig()
            assertEquals(0,server.requestCount)
            assertNull(TopBarConfig.restoreApplied(false,allowRemote=false))
            assertNull(NavigationBarIconConfig.restoreApplied(false,allowRemote=false))
            assertFalse(ThemePackageManager.restoreAppliedThemes(app,allowRemote=false))
            assertEquals("fixture-missing-theme",prefs.getString(PreferKey.dThemeName,null))
            assertEquals("fixture-missing-top",prefs.getString(PreferKey.topBarPackageDay,null))
            assertEquals("fixture-missing-bottom",prefs.getString(PreferKey.navigationBarPackageDay,null))
            assertEquals(0,server.requestCount)
            // Explicit cloud-enabled lookup retains the pre-existing remote branch.
            assertNull(TopBarConfig.restoreApplied(false,allowRemote=true))
            assertTrue("Cloud branch must perform a real loopback lookup",server.requestCount>0)
        }
    }
}
