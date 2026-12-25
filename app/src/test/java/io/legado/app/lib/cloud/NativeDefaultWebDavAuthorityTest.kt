package io.legado.app.lib.cloud

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.constant.PreferKey
import io.legado.app.help.AppWebDav
import io.legado.app.lib.webdav.Authorization
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.lib.webdav.WebDav
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkInfo
import splitties.init.injectAsAppCtx
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Actual default WebDAV HTTP path with distinct loopback origins and synthetic credentials. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDefaultWebDavAuthorityTest {
    private val prefs get()=RuntimeEnvironment.getApplication().defaultSharedPreferences
    private val oldUser="fixture-old";private val oldPassword="fixture-old-secret"
    private val newUser="fixture-new";private val newPassword="fixture-new-secret"

    @Before fun setup(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        assertTrue(prefs.edit().clear().putString(PreferKey.cloudStorageType,"WEBDAV").commit())
        if(!NetworkUtils.isAvailable()){
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
    }
    private fun configure(server:MockWebServer,user:String=oldUser,password:String=oldPassword){
        DefaultWebDavAuthority.setAccount(server.url("/dav/").toString(),user,password)
        DefaultWebDavAuthority.setDirectory("legado")
    }
    private fun ok()=MockResponse().setResponseCode(207).setBody("<multistatus xmlns=\"DAV:\"/>")
    private fun request(server:MockWebServer,path:String,method:String,user:String,password:String){
        val request=checkNotNull(server.takeRequest(5,TimeUnit.SECONDS))
        // Check actual Basic value without including either secret in assertion diagnostics.
        assertTrue("Exact synthetic authorization",request.getHeader("Authorization")==Credentials.basic(user,password))
        assertEquals(path,request.requestUrl!!.encodedPath)
        assertEquals(method,request.method)
    }

    @Test fun actualDefaultSetupIsLocalAndOnlyConfiguredOriginRootGetsAuthorization()=runBlocking{
        MockWebServer().use{one->MockWebServer().use{two->
            one.start();two.start();configure(one)
            val backend=WebDavCloudStorageBackend()
            backend.upConfig();AppWebDav.upConfig()
            assertNotNull(backend.defaultBookWebDav);assertNotNull(AppWebDav.defaultBookWebDav)
            val auth=checkNotNull(AppWebDav.authorization)
            assertEquals(0,one.requestCount);assertEquals(0,two.requestCount)
            one.enqueue(ok());backend.check()
            request(one,"/dav/legado/","PROPFIND",oldUser,oldPassword)
            one.enqueue(MockResponse().setBody("synthetic local bytes"))
            assertArrayEquals("synthetic local bytes".toByteArray(),backend.download("books/example.txt"))
            request(one,"/dav/legado/books/example.txt","GET",oldUser,oldPassword)
            assertTrue(runCatching{WebDav(two.url("/dav/legado/").toString(),auth).check()}.isFailure)
            assertTrue(runCatching{WebDav(one.url("/dav/legado-other/").toString(),auth).check()}.isFailure)
            assertEquals(2,one.requestCount);assertEquals(0,two.requestCount)
            one.enqueue(MockResponse().setResponseCode(307).setHeader("Location",two.url("/dav/legado/")))
            assertTrue(runCatching{WebDav(one.url("/dav/legado/").toString(),auth).check()}.isFailure)
            request(one,"/dav/legado/","PROPFIND",oldUser,oldPassword)
            assertEquals(0,two.requestCount)
            // Independent explicitly configured server remains unchanged.
            two.enqueue(ok())
            assertTrue(WebDav(two.url("/another/").toString(),Authorization(newUser,newPassword)).check())
            request(two,"/another/","PROPFIND",newUser,newPassword)
        }}
    }

    @Test fun late401FromOldOriginCannotClearNewAccountAndCurrent401MayClearExactOwner()=runBlocking{
        MockWebServer().use{old->MockWebServer().use{fresh->
            old.start();fresh.start();configure(old)
            val oldAuth=checkNotNull(AppWebDav.authorization)
            val oldSnapshot=checkNotNull(DefaultWebDavAuthority.current())
            val entered=CountDownLatch(1);val release=CountDownLatch(1)
            old.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse{
                    entered.countDown()
                    check(release.await(10,TimeUnit.SECONDS))
                    return MockResponse().setResponseCode(401)
                }
            }
            val backend=WebDavCloudStorageBackend()
            val result=async(Dispatchers.IO){runCatching{backend.check()}}
            try{
                assertTrue("Old real request reached the loopback server",entered.await(10,TimeUnit.SECONDS))
                configure(fresh,newUser,newPassword)
                backend.upConfig();AppWebDav.upConfig()
                assertNotNull(AppWebDav.defaultBookWebDav);assertNotNull(backend.defaultBookWebDav)
                assertEquals(0,fresh.requestCount)
            }finally{release.countDown()}
            assertTrue(result.await().isFailure)
            request(old,"/dav/legado/","PROPFIND",oldUser,oldPassword)
            assertTrue("New account must remain",prefs.getString(PreferKey.webDavPassword,null)==newPassword)
            assertFalse(DefaultWebDavAuthority.clearPasswordIfCurrent(oldSnapshot))
            assertTrue(runCatching{WebDav(old.url("/dav/legado/").toString(),oldAuth).check()}.isFailure)
            assertTrue(runCatching{WebDav(fresh.url("/dav/legado/").toString(),oldAuth).check()}.isFailure)
            assertEquals(1,old.requestCount);assertEquals(0,fresh.requestCount)
            fresh.enqueue(ok());backend.check()
            request(fresh,"/dav/legado/","PROPFIND",newUser,newPassword)
            fresh.enqueue(MockResponse().setResponseCode(401))
            assertTrue(runCatching{backend.check()}.isFailure)
            request(fresh,"/dav/legado/","PROPFIND",newUser,newPassword)
            assertFalse(prefs.contains(PreferKey.webDavPassword))
            assertNull(AppWebDav.authorization)
        }}
    }

    @Test fun directoryEditAndAbaAccountRevisionRejectOldHandlesWithoutNetwork()=runBlocking{
        MockWebServer().use{server->
            server.start();configure(server)
            val first=checkNotNull(DefaultWebDavAuthority.current())
            val firstAuth=checkNotNull(AppWebDav.authorization)
            DefaultWebDavAuthority.setDirectory("legado-next")
            assertTrue(runCatching{WebDav(server.url("/dav/legado-next/").toString(),firstAuth).check()}.isFailure)
            assertTrue(runCatching{WebDav(server.url("/dav/legado/").toString(),firstAuth).check()}.isFailure)
            DefaultWebDavAuthority.setDirectory("legado")
            assertFalse(first.isCurrent())
            assertFalse(DefaultWebDavAuthority.clearPasswordIfCurrent(first))
            assertTrue(runCatching{WebDav(server.url("/dav/legado/").toString(),firstAuth).check()}.isFailure)
            assertEquals(0,server.requestCount)
            val current=checkNotNull(AppWebDav.authorization)
            server.enqueue(ok())
            assertTrue(WebDav(server.url("/dav/legado/").toString(),current).check())
            request(server,"/dav/legado/","PROPFIND",oldUser,oldPassword)
            DefaultWebDavAuthority.setDirectory("../other")
            assertNull(DefaultWebDavAuthority.current())
            assertNull(AppWebDav.authorization)
            assertEquals(1,server.requestCount)
        }
    }
}
