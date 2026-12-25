package io.legado.app.lib.cloud

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.CacheCloudIndex
import io.legado.app.help.book.CacheCloudIndexItem
import io.legado.app.help.book.CacheCloudIndexStore
import io.legado.app.help.book.CacheIndexCodec
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** Actual CACHE transport, preferences, index codec and physical-route mirror.
 * Only synthetic loopback bytes, no real cloud credentials or user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@Suppress("DEPRECATION")
class NativeCacheCloudSafetyTest {
    private lateinit var app:Context
    @Before fun setup(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        app=RuntimeEnvironment.getApplication()
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        app.defaultSharedPreferences.edit().clear().commit()
        if(!NetworkUtils.isAvailable()){
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
    }
    private val row=CacheCloudIndexItem(cacheKey="BOOK\u001Ffixture\u001Fbook",
        groupKey="BOOK\u001FTest book\u001FAuthor",sourceKey="fixture\u001Fbook",mode="BOOK",
        bookUrl="https://fixture.invalid/book",origin="fixture",originName="Fixture",
        name="Test book",author="Author",type=1,totalChapterCount=4,cachedChapterCount=2,
        zipFileName="existing-cache",updatedAt=100L)
    private val second=row.copy(cacheKey="BOOK\u001Fother\u001Fbook",sourceKey="other\u001Fbook",
        name="Other book",zipFileName="other-cache",updatedAt=200L)
    private val original=CacheCloudIndex(items=listOf(row,second))
    private val exactBytes=GSON.toJson(original).toByteArray()
    private val auth=Credentials.basic("fixture-user","fixture-password")
    private class Harness(val verifier:(RecordedRequest)->Boolean):AutoCloseable{
        val server=MockWebServer()
        val objects=ConcurrentHashMap<String,ByteArray>()
        data class Seen(val method:String,val path:String,val authorized:Boolean)
        val seen=Collections.synchronizedList(mutableListOf<Seen>())
        @Volatile var action:((RecordedRequest)->MockResponse?)?=null
        init{
            server.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse{
                    val method=request.method.orEmpty()
                    val path=request.path.orEmpty()
                    val valid=verifier(request)
                    seen.add(Seen(method,path,valid))
                    if(!valid)return MockResponse().setResponseCode(403)
                    action?.invoke(request)?.let{return it}
                    return when(method){
                        "GET"->objects[path]?.let{MockResponse().setResponseCode(200).setBody(okio.Buffer().write(it))}
                            ?:MockResponse().setResponseCode(404)
                        "HEAD"->objects[path]?.let{MockResponse().setResponseCode(200).setHeader("Content-Length",it.size)}
                            ?:MockResponse().setResponseCode(404)
                        "PUT"->{
                            val data=request.body.clone().readByteArray()
                            if(request.getHeader("If-None-Match")=="*"&&objects.putIfAbsent(path,data)!=null)
                                MockResponse().setResponseCode(412)
                            else {objects[path]=data;MockResponse().setResponseCode(201)}
                        }
                        "DELETE"->if(objects.remove(path)!=null)MockResponse().setResponseCode(204)else MockResponse().setResponseCode(404)
                        "MKCOL"->MockResponse().setResponseCode(405)
                        else->MockResponse().setResponseCode(405)
                    }
                }
            }
            server.start()
        }
        fun paths():List<Pair<String,String>> = synchronized(seen){
            assertTrue("Every request uses synthetic authorized route",seen.all{it.authorized})
            seen.map{it.method to it.path}
        }
        fun clear(){seen.clear()}
        override fun close(){server.shutdown()}
    }
    private fun dav(h:Harness,dir:String="fixture"){
        app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"webdav").commit()
        DefaultWebDavAuthority.setAccount(h.server.url("/dav/").toString(),"fixture-user","fixture-password")
        DefaultWebDavAuthority.setDirectory(dir)
    }
    private suspend fun fails(status:Int?=null,block:suspend()->Any?){
        try{block();fail("Expected actual CACHE failure")}
        catch(error:Exception){
            if(status!=null)assertEquals(status,(error as CacheHttpFailure).status)
            assertFalse(error.message.orEmpty().contains("fixture-password"))
        }
    }
    private fun work():File=File.createTempFile("cache-safety-",".tmp",app.cacheDir).apply{check(delete());check(mkdir())}

    @Test fun strictActualIndexFailureAndMissingNeverEraseMirrorOrWrite()=runBlocking{
        assertEquals(original,CacheIndexCodec.decode(exactBytes)) // exact previous Gson writer shape
        assertEquals(CacheCloudIndex(),CacheIndexCodec.decode(GSON.toJson(CacheCloudIndex()).toByteArray()))
        val legacyNames=CacheCloudIndex(items=listOf(row.copy(zipFileName="旧缓存 book name #1",intro=null)))
        assertEquals(legacyNames,CacheIndexCodec.decode(GSON.toJson(legacyNames).toByteArray()))
        val bad=listOf("{}", """{"version":2,"items":[]}""","""{"version":1,"version":1,"items":[]}""",
            GSON.toJson(CacheCloudIndex(items=listOf(row,row))),
            GSON.toJson(CacheCloudIndex(items=listOf(row.copy(zipFileName="../foreign")))),
            GSON.toJson(CacheCloudIndex(items=listOf(row.copy(zipFileName="cache_index.json")))))
        bad.forEach{assertThrows(java.io.IOException::class.java){CacheIndexCodec.decode(it.toByteArray())}}
        Harness{it.getHeader("Authorization")==auth}.use{h->
            dav(h);val route=CacheCloudSession.capture()
            val key=route.mirrorKey
            val path="/dav/fixture/books/cache_index.json"
            h.objects[path]=exactBytes
            assertEquals(CacheIndexRead.Found(original),route.refreshMirror())
            val saved=CacheCloudIndexStore.readLocalStrict(key)
            assertEquals(original.items.sortedByDescending{it.updatedAt},saved)
            for(status in listOf(401,403,429,500)){
                h.clear();h.action={MockResponse().setResponseCode(status)}
                fails(status){route.refreshMirror()}
                assertEquals(listOf("GET" to path),h.paths())
                assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            }
            Harness{true}.use{elsewhere->
                h.action={MockResponse().setResponseCode(307).setHeader("Location",elsewhere.server.url("/other/").toString())}
                h.clear();fails(307){route.refreshMirror()}
                assertEquals(listOf("GET" to path),h.paths())
                assertTrue(elsewhere.paths().isEmpty())
                assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            }
            val entered=CountDownLatch(1)
            h.action={entered.countDown();MockResponse().setResponseCode(200).setBody(GSON.toJson(CacheCloudIndex()))
                .setBodyDelay(2,TimeUnit.SECONDS)}
            h.clear()
            val job=async(Dispatchers.IO){route.refreshMirror()}
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertEquals(listOf("GET" to path),h.paths())
            assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            for(unsafe in listOf("%2e%2e","%63ache_index.json","%2Fforeign")){
                h.action={MockResponse().setResponseCode(200).setBody(GSON.toJson(CacheCloudIndex(items=listOf(row.copy(zipFileName=unsafe)))))}
                h.clear();fails{route.refreshMirror()}
                assertEquals(listOf("GET" to path),h.paths())
                assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            }
            h.action={MockResponse().setResponseCode(200).setBody("not JSON")}
            h.clear();fails{route.refreshMirror()}
            assertEquals(listOf("GET" to path),h.paths())
            assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            h.action={MockResponse().setResponseCode(404)}
            assertEquals(CacheIndexRead.Missing,route.refreshMirror())
            fails{route.readIndexForMutation()}
            assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
            DefaultWebDavAuthority.setDirectory("separate")
            val other=CacheCloudSession.capture()
            assertNotEquals(key,other.mirrorKey)
            assertEquals(CacheIndexRead.Missing,other.readIndexForMutation())
            fails{route.readIndex()}
            assertEquals(saved,CacheCloudIndexStore.readLocalStrict(key))
        }
    }

    @Test fun actualDavAliasOnlyOn404AndFailedDeleteOrIndexPutRetainMirror()=runBlocking{
        Harness{it.getHeader("Authorization")==auth}.use{h->
            dav(h)
            val work=work()
            try{
                val route=CacheCloudSession.capture()
                val root="/dav/fixture/books/"
                val index=root+"cache_index.json"
                val legacy=root+"existing-cache"
                h.objects[index]=exactBytes
                h.objects[legacy]="old synthetic package".toByteArray()
                h.objects[root+"other-cache.zip"]="unrelated bytes".toByteArray()
                route.refreshMirror()
                val before=CacheCloudIndexStore.readLocalStrict(route.mirrorKey)
                val target=File(work,"download.zip")
                h.clear();h.action={if(it.method=="GET")MockResponse().setResponseCode(401)else null}
                fails(401){route.downloadPackage(row.zipFileName,target)}
                assertEquals(listOf("GET" to (root+"existing-cache.zip")),h.paths())
                assertFalse(target.exists())
                h.clear();h.action=null
                route.downloadPackage(row.zipFileName,target)
                assertArrayEquals("old synthetic package".toByteArray(),target.readBytes())
                assertEquals(listOf("GET" to (root+"existing-cache.zip"),"GET" to legacy),h.paths())
                h.clear();h.action={if(it.method=="DELETE")MockResponse().setResponseCode(403)else null}
                fails(403){route.delete(row.cacheKey,row.zipFileName,row.updatedAt)}
                assertFalse(h.paths().any{it.first=="PUT"})
                assertArrayEquals(exactBytes,h.objects[index])
                assertEquals(before,CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
                h.action=null;val expected=route.readIndexForMutation()
                val file=File(work,"upload.zip").apply{writeText("new synthetic package")}
                h.action={r->if(r.method=="PUT"){
                    if(r.path==index)MockResponse().setResponseCode(500)
                    else {assertEquals("*",r.getHeader("If-None-Match"));null}
                }else null}
                h.clear();fails{route.publish(row.copy(updatedAt=201),file,expected)}
                val failedWrites=h.paths().filter{it.first=="PUT"}
                val orphan=failedWrites.first().second
                assertTrue(orphan.startsWith(root+"cache-generation-"))
                assertEquals(listOf("PUT" to orphan,"PUT" to index),failedWrites)
                assertArrayEquals(file.readBytes(),h.objects[orphan])
                assertArrayEquals("old synthetic package".toByteArray(),h.objects[legacy])
                assertArrayEquals(exactBytes,h.objects[index])
                assertEquals(before,CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
                assertFalse(h.paths().any{it.first=="DELETE"})
                assertTrue(h.paths().all{it.second.startsWith(root)})
                // Simulate a concurrent collision after HEAD preflight; the
                // conditional generation PUT refuses it, never writes index.
                h.action={r->if(r.method=="PUT"&&r.path!=index){
                    assertEquals("*",r.getHeader("If-None-Match"))
                    h.objects[checkNotNull(r.path)]="collision bytes".toByteArray()
                    null
                }else null}
                h.clear();fails(412){route.publish(row.copy(updatedAt=201),file,expected)}
                val collision=h.paths().single{it.first=="PUT"}.second
                assertArrayEquals("collision bytes".toByteArray(),h.objects[collision])
                assertArrayEquals(exactBytes,h.objects[index])
                assertEquals(before,CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
                h.action=null;h.clear()
                route.publish(row.copy(updatedAt=201),file,route.readIndexForMutation())
                val updated=CacheIndexCodec.decode(checkNotNull(h.objects[index]))
                val selected=updated.items.single{it.cacheKey==row.cacheKey}
                val generation=root+selected.zipFileName
                assertEquals(201L,selected.updatedAt)
                assertTrue(generation.startsWith(root+"cache-generation-"))
                assertNotEquals(orphan,generation)
                assertNotEquals(collision,generation)
                assertEquals(listOf("PUT" to generation,"PUT" to index),h.paths().filter{it.first=="PUT"})
                assertArrayEquals(file.readBytes(),h.objects[generation])
                assertArrayEquals("old synthetic package".toByteArray(),h.objects[legacy])
                assertArrayEquals(file.readBytes(),h.objects[orphan])
                assertEquals(second,updated.items.single{it.cacheKey==second.cacheKey})
                assertEquals(updated.items,CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
                assertTrue(route.delete(row.cacheKey,selected.zipFileName,201L))
                assertNull(h.objects[generation])
                assertArrayEquals("old synthetic package".toByteArray(),h.objects[legacy])
                assertArrayEquals(file.readBytes(),h.objects[orphan])
                assertArrayEquals("unrelated bytes".toByteArray(),h.objects[root+"other-cache.zip"])
                assertEquals(listOf(second),CacheIndexCodec.decode(checkNotNull(h.objects[index])).items)
                assertEquals(listOf(second),CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
            }finally{work.deleteRecursively()}
        }
    }

    @Test fun actualS3OverlapAndFixedRouteStopBeforeDifferentSelectionWrites()=runBlocking{
        fun valid(r:RecordedRequest)=r.getHeader("Authorization")?.startsWith("AWS4-HMAC-SHA256 Credential=cache-fixture/")==true
        Harness(::valid).use{first->Harness(::valid).use{other->
            fun container(id:String,h:Harness,prefix:String)=S3Container(id=id,name=id,endpoint=h.server.url("/").toString(),
                bucket="fixture-bucket",prefix=prefix,region="us-east-1",pathStyle=true,
                accessKey="cache-fixture",secretKey="synthetic-cache-secret")
            val a=container("a",first,"private")
            val b=container("b",other,"private")
            app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"s3")
                .putBoolean(PreferKey.autoSwitchS3Container,true).commit()
            S3ContainerManager.saveContainers(listOf(a,b))
            S3ContainerManager.selectContainer(S3ContainerScope.CACHE,a.id)
            val base="/fixture-bucket/private/books/"
            first.objects[base+"cache_index.json"]=exactBytes
            first.objects[base+"existing-cache.zip"]="old synthetic".toByteArray()
            first.objects[base+"other-cache.zip"]="other synthetic".toByteArray()
            val shared=LibraryContainerConfig(container=a.copy(id="shared",prefix="private/books",enabled=false))
            app.defaultSharedPreferences.edit().putString(PreferKey.libraryS3Containers,GSON.toJson(listOf(shared))).commit()
            val read=CacheCloudSession.capture()
            val expected=read.refreshMirror()
            val work=work()
            try{
                val file=File(work,"package.zip").apply{writeText("fixture cache bytes")}
                first.clear();fails{read.publish(row.copy(updatedAt=300),file,expected)}
                assertTrue(first.paths().isEmpty());assertTrue(other.paths().isEmpty())
                val disjoint=shared.copy(container=shared.container.copy(prefix="private/library"))
                app.defaultSharedPreferences.edit().putString(PreferKey.libraryS3Containers,GSON.toJson(listOf(disjoint))).commit()
                // Retaining the previous package requires full capacity for
                // the new one, not just a replacement-size delta.
                S3ContainerManager.updateContainer(a.copy(capacityMb=1,usedBytes=1024L*1024-1))
                val limited=CacheCloudSession.capture();val limitedState=limited.readIndexForMutation()
                first.clear();fails{limited.publish(row.copy(updatedAt=300),file,limitedState)}
                assertFalse(first.paths().any{it.first=="PUT"})
                assertArrayEquals("old synthetic".toByteArray(),first.objects[base+"existing-cache.zip"])
                S3ContainerManager.updateContainer(a)
                val route=CacheCloudSession.capture();val state=route.readIndexForMutation()
                first.clear()
                // Switch actual selected CACHE target after a real package PUT
                // response; no index PUT may be sent to either target.
                first.action={r->if(r.method=="PUT"&&r.path.orEmpty().startsWith(base+"cache-generation-")){
                    assertEquals("*",r.getHeader("If-None-Match"))
                    first.objects[r.path!!]=r.body.clone().readByteArray()
                    S3ContainerManager.selectContainer(S3ContainerScope.CACHE,b.id)
                    MockResponse().setResponseCode(200)
                }else null}
                fails{route.publish(row.copy(updatedAt=300),file,state)}
                val written=first.paths().single{it.first=="PUT"}.second
                assertTrue(written.startsWith(base+"cache-generation-"))
                assertArrayEquals(file.readBytes(),first.objects[written])
                assertArrayEquals("old synthetic".toByteArray(),first.objects[base+"existing-cache.zip"])
                assertTrue(other.paths().isEmpty())
                assertArrayEquals(exactBytes,first.objects[base+"cache_index.json"])
                assertEquals(original.items.sortedByDescending{it.updatedAt},CacheCloudIndexStore.readLocalStrict(route.mirrorKey))
                assertNotEquals(route.mirrorKey,CacheCloudSession.capture().mirrorKey)
                // Same logical ID with a different actual endpoint is not
                // entitled to either the old route or its physical mirror.
                S3ContainerManager.selectContainer(S3ContainerScope.CACHE,a.id)
                S3ContainerManager.updateContainer(a.copy(endpoint=other.server.url("/").toString()))
                assertNotEquals(route.mirrorKey,CacheCloudSession.capture().mirrorKey)
                fails{route.readIndex()}
                assertTrue(other.paths().isEmpty())
            }finally{work.deleteRecursively()}
        }}
    }
}
