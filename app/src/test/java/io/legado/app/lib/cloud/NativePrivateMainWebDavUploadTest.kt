package io.legado.app.lib.cloud

import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.VerifiedBackupPublication
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.constant.PreferKey
import io.legado.app.help.AppCloudStorage
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual guarded MAIN WebDAV backend and owned production backup entrypoints;
 * no real account or user file. Invalid status never yields an acknowledgement. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@Suppress("DEPRECATION")
class NativePrivateMainWebDavUploadTest {
    private lateinit var app:Context
    private val filename="backup2026-12-25-fixture phone.zip"
    private val auth=Credentials.basic("fixture-user","fixture-password")
    private val zipBytes=ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("fixture.json"))
            zip.write("""{"data":"synthetic only"}""".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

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
    private fun configure(server:MockWebServer,dir:String="legado",backend:CloudStorageType=CloudStorageType.WEBDAV){
        app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,backend.name.lowercase())
            .putString(PreferKey.webDavUrl,server.url("/dav/").toString())
            .putString(PreferKey.webDavDir,dir)
            .putString(PreferKey.webDavAccount,"fixture-user")
            .putString(PreferKey.webDavPassword,"fixture-password").commit()
    }
    private fun collection(href:String="/dav/legado/")=MockResponse().setResponseCode(207).setBody(
        """<d:multistatus xmlns:d="DAV:"><d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""")
    private fun file()=File.createTempFile("fixture-backup-",".zip",app.cacheDir).apply{writeBytes(zipBytes)}
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun assertClean(){
        assertTrue(File(app.cacheDir,"webdav-main-upload-stage").listFiles().orEmpty().isEmpty())
    }
    private fun assertOriginal(file:File){assertArrayEquals(zipBytes,file.readBytes());assertClean()}
    private fun request(server:MockWebServer):RecordedRequest = server.takeRequest(5,TimeUnit.SECONDS)!!.also{
        assertEquals(auth,it.getHeader("Authorization"))
        if(it.method=="PROPFIND") assertEquals("0",it.getHeader("Depth"))
    }
    private suspend fun fails(status:Int?=null,block:suspend()->Any?){
        try{block();fail("Expected actual private WebDAV failure")}
        catch(error:Exception){
            if(status!=null) assertEquals(status,(error as PrivateBackupHttpException).status)
            assertFalse(error.message.orEmpty().contains("fixture-password"))
        }
    }

    @Test fun actualMainBackupUsesExactConfiguredRootAndSealedZipAcknowledgement()=runBlocking {
        MockWebServer().use{server->
            server.start();configure(server)
            server.enqueue(collection())
            server.enqueue(MockResponse().setResponseCode(201).setHeader("ETag","\"opaque-upload\""))
            val original=file()
            try{
                val receipt=WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)
                val find=request(server);val put=request(server)
                assertEquals("PROPFIND",find.method);assertEquals("/dav/legado/",find.path)
                assertEquals("PUT",put.method);assertEquals("/dav/legado/backup2026-12-25-fixture%20phone.zip",put.path)
                assertArrayEquals(zipBytes,put.body.clone().readByteArray())
                assertEquals(CloudStorageType.WEBDAV,receipt.backend)
                assertEquals(filename,receipt.objectName);assertEquals(zipBytes.size.toLong(),receipt.size)
                assertEquals(sha(zipBytes),receipt.sealedLocalSha256);assertEquals(201,receipt.httpStatus)
                assertEquals("\"opaque-upload\"",receipt.opaqueETag)
                assertFalse(receipt.toString().contains("fixture"));assertEquals(2,server.requestCount)
                assertOriginal(original)
            }finally{original.delete()}
        }
    }

    @Test fun explicitS3FallbackCreatesOnlyConfiguredMissingDavChildrenAndPreservesBackendSetting()=runBlocking {
        MockWebServer().use{server->
            server.start();configure(server,"legado/phone",CloudStorageType.S3)
            val existing=java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply{add("/dav/")}
            server.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse{
                    val path=request.path.orEmpty()
                    return when(request.method){
                        "PROPFIND" -> if(path in existing)collection(path)else MockResponse().setResponseCode(404)
                        "MKCOL" -> if(path=="/dav/legado/" || path=="/dav/legado/phone/"){
                            existing.add(path);MockResponse().setResponseCode(201)
                        }else MockResponse().setResponseCode(403)
                        "PUT" -> MockResponse().setResponseCode(204)
                        else -> MockResponse().setResponseCode(405)
                    }
                }
            }
            val original=file()
            try {
                val receipt=WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.S3)
                assertEquals(204,receipt.httpStatus)
                assertEquals(CloudStorageType.S3,AppCloudStorage.type)
                val actual=List(9){request(server)}
                assertEquals(listOf(
                    "PROPFIND" to "/dav/legado/phone/","PROPFIND" to "/dav/",
                    "PROPFIND" to "/dav/legado/","MKCOL" to "/dav/legado/","PROPFIND" to "/dav/legado/",
                    "PROPFIND" to "/dav/legado/phone/","MKCOL" to "/dav/legado/phone/","PROPFIND" to "/dav/legado/phone/",
                    "PUT" to "/dav/legado/phone/backup2026-12-25-fixture%20phone.zip"
                ),actual.map{it.method to it.path})
                assertArrayEquals(zipBytes,actual.last().body.clone().readByteArray())
                assertEquals(9,server.requestCount);assertOriginal(original)
            }finally{original.delete()}
        }
    }

    @Test fun ownedBackupPublishesAndUploadsExactRoomZipToConfiguredWebDav() = ownedWebDav(false)

    @Test fun ownedBackupExplicitWebDavFallbackDoesNotChangeConfiguredS3Backend() = ownedWebDav(true)

    private fun ownedWebDav(fallback:Boolean) {
        MockWebServer().use { server ->
            server.start()
            val selected=if(fallback) CloudStorageType.S3 else CloudStorageType.WEBDAV
            configure(server,backend=selected)
            val stored=java.util.concurrent.ConcurrentHashMap<String,ByteArray>()
            val observed=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    val path=request.path.orEmpty()
                    observed.add(request.method.orEmpty() to path)
                    if(request.getHeader("Authorization")!=auth) return MockResponse().setResponseCode(401)
                    return when {
                        request.method=="PROPFIND" && path=="/dav/legado/" &&
                            request.getHeader("Depth")=="0" -> collection()
                        request.method=="PUT" && path.startsWith("/dav/legado/") &&
                            isBackupZipName(path.removePrefix("/dav/legado/")) -> {
                            stored[path]=request.body.clone().readByteArray()
                            MockResponse().setResponseCode(201).setHeader("ETag","\"owned-webdav\"")
                        }
                        else -> MockResponse().setResponseCode(403)
                    }
                }
            }
            val result=OwnedMainBackupProducerFixture.publish(app,uploadWebDavFallback=fallback)
            val privatePath="/dav/legado/"+result.name
            assertEquals(setOf(privatePath),stored.keys)
            result.assertRetained(stored.getValue(privatePath))
            // New protected backup contains actual managed appearance bytes in its
            // encrypted archive. No ordinary background/auth/list/PUT is permitted.
            assertEquals(listOf("PROPFIND" to "/dav/legado/","PUT" to privatePath),
                synchronized(observed){observed.toList()})
            assertEquals(selected,AppCloudStorage.type)
            assertClean()
        }
    }

    @Test fun basicWebDavConditionalCreateListsSeparatelyAndFetchesOnlyVerifiedBasic()=runBlocking {
        MockWebServer().use { server ->
            server.start();configure(server)
            val name="basic-backup-2026-12-25-12345678-1234-1234-1234-123456789abc.zip"
            val path="/dav/legado/$name"
            val full="/dav/legado/backup.zip"
            val stored=java.util.concurrent.ConcurrentHashMap<String,ByteArray>()
            stored[full]=zipBytes
            val actual=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
            val values=mapOf("themeMode" to "2")
            CompatibleProtectedBackupZip.sealBasic(app.cacheDir,values).use { stage ->
                val proof=VerifiedBackupPublication.verifyZip(stage.file){}
                val second=name.replace("123456789abc","123456789abd")
                val secondPath="/dav/legado/$second"
                val wrong=name.replace("123456789abc","123456789abe")
                val wrongPath="/dav/legado/$wrong"
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        val where=request.path.orEmpty();val method=request.method.orEmpty()
                        actual.add(method to where)
                        if(request.getHeader("Authorization")!=auth)return MockResponse().setResponseCode(401)
                        return when{
                            method=="PROPFIND" && where=="/dav/legado/" && request.getHeader("Depth")=="0" -> collection()
                            method=="HEAD" && where.startsWith("/dav/legado/") ->
                                if(stored.containsKey(where))MockResponse().setResponseCode(200)
                                else MockResponse().setResponseCode(404)
                            method=="PUT" && where.startsWith("/dav/legado/basic-backup-") -> {
                                if(request.getHeader("If-None-Match")!="*")MockResponse().setResponseCode(403)
                                else {
                                    if(where==secondPath)stored.putIfAbsent(where,zipBytes)
                                    if(stored.putIfAbsent(where,request.body.clone().readByteArray())!=null)
                                        MockResponse().setResponseCode(412)
                                    else MockResponse().setResponseCode(201)
                                }
                            }
                            method=="PROPFIND" && where=="/dav/legado/" && request.getHeader("Depth")=="1" -> {
                                val entries=listOf(full to zipBytes.size,path to proof.bytes.toInt(),wrongPath to zipBytes.size,
                                    "/dav/legado/basic-backup-bad.zip" to 10)
                                MockResponse().setResponseCode(207).setBody("<multistatus xmlns=\"DAV:\">"+
                                    entries.joinToString(""){(href,len)->
                                        "<response><href>$href</href><propstat><prop><getcontentlength>$len</getcontentlength>"+
                                            "<getlastmodified>"+(if(href==full)"Fri, 25 Dec 2026 12:00:00 GMT" else "Fri, 25 Dec 2026 13:00:00 GMT")+"</getlastmodified>"+
                                            "<resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat></response>"
                                    }+"</multistatus>")
                            }
                            method=="GET" && (where==path || where==wrongPath) -> MockResponse().setResponseCode(200)
                                .setHeader("Last-Modified","Fri, 25 Dec 2026 13:00:00 GMT")
                                .setBody(okio.Buffer().write(stored.getValue(where)))
                            else -> MockResponse().setResponseCode(403)
                        }
                    }
                }
                val backend=WebDavCloudStorageBackend()
                fails { backend.uploadPrivateMainBackup(name,stage.file,CloudStorageType.WEBDAV) }
                fails { backend.uploadPrivateBasicBackup(filename,stage.file,CloudStorageType.WEBDAV,proof) }
                assertTrue(actual.isEmpty())
                fails { backend.uploadPrivateBasicBackup(name,stage.file,CloudStorageType.WEBDAV,proof.copy(sha256="0".repeat(64))) }
                assertEquals(listOf("PROPFIND" to "/dav/legado/"),actual.toList());actual.clear()
                val bogus=file()
                try {
                    fails { backend.uploadPrivateBasicBackup(name,bogus,CloudStorageType.WEBDAV,VerifiedBackupPublication.verifyZip(bogus){}) }
                    assertEquals(listOf("PROPFIND" to "/dav/legado/"),actual.toList());actual.clear()
                }finally{bogus.delete()}
                val receipt=backend.uploadPrivateBasicBackup(name,stage.file,CloudStorageType.WEBDAV,proof)
                assertEquals(CloudBackupPurpose.BASIC,receipt.purpose);assertEquals(proof.sha256,receipt.sealedLocalSha256)
                assertEquals(proof.bytes,receipt.size);assertArrayEquals(stage.file.readBytes(),stored[path])
                assertArrayEquals(zipBytes,stored[full])
                assertEquals(listOf("PROPFIND" to "/dav/legado/","HEAD" to path,"PUT" to path),actual.toList());actual.clear()
                fails{ backend.uploadPrivateBasicBackup(name,stage.file,CloudStorageType.WEBDAV,proof) }
                assertEquals(listOf("PROPFIND" to "/dav/legado/","HEAD" to path),actual.toList());actual.clear()
                fails(412){ backend.uploadPrivateBasicBackup(second,stage.file,CloudStorageType.WEBDAV,proof) }
                assertArrayEquals(zipBytes,stored[secondPath]);assertEquals(listOf("PROPFIND" to "/dav/legado/","HEAD" to secondPath,"PUT" to secondPath),actual.toList());actual.clear()
                stored[wrongPath]=zipBytes
                val listing=AppCloudStorage.scanBackupEntries()
                assertEquals(listOf("backup.zip"),listing.knownFullEntries.map{it.displayName})
                assertEquals(setOf(name,wrong),listing.knownBasicEntries.map{it.displayName}.toSet())
                assertEquals("backup.zip",AppCloudStorage.lastBackup().getOrThrow()?.displayName)
                assertFalse(AppCloudStorage.hasBackup(name))
                val target=File.createTempFile("basic-dav-fetch-",".zip",app.cacheDir).apply { check(delete()) }
                try{
                    AppCloudStorage.fetchSelectedBackup(listing.knownBasicEntries.single{it.displayName==name},target)
                    assertEquals(values,CompatibleProtectedBackupZip.openBasic(target));assertArrayEquals(stage.file.readBytes(),target.readBytes())
                    fails{AppCloudStorage.fetchSelectedBackup(listing.knownBasicEntries.single{it.displayName==wrong},target)}
                    assertArrayEquals(stage.file.readBytes(),target.readBytes())
                    assertTrue(target.delete())
                    fails{AppCloudStorage.fetchSelectedBackup(listing.knownBasicEntries.single{it.displayName==wrong},target)}
                    assertFalse(target.exists()) // wrong namespace payload not published to the decoder
                }finally{target.delete()}
                assertClean()
            }
        }
    }

    @Test fun redirectNeverForwardsProbeCreateOrPrivatePutToSecondServer()=runBlocking {
        MockWebServer().use{server->MockWebServer().use{other->
            server.start();other.start();configure(server,"")
            val original=file()
            try{
                for(code in listOf(301,307,308)){
                    for(step in listOf("PROPFIND","MKCOL","PUT")){
                        if(step=="MKCOL")server.enqueue(MockResponse().setResponseCode(404))
                        if(step=="PUT")server.enqueue(collection("/dav/"))
                        server.enqueue(MockResponse().setResponseCode(code).setHeader("Location",other.url("/external")))
                        fails(code){WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                        if(step!="PROPFIND")assertEquals("PROPFIND",request(server).method)
                        assertEquals(step,request(server).method)
                        assertEquals(0,other.requestCount)
                        assertOriginal(original)
                    }
                }
            }finally{original.delete()}
        }}
    }

    @Test fun authorizationPermissionRateLimitAndNonAcknowledgementNeverChangeSettings()=runBlocking {
        MockWebServer().use{server->
            server.start();configure(server,"")
            val original=file()
            val prefs=app.defaultSharedPreferences
            val before=prefs.all.toMap()
            try{
                for(code in listOf(401,403,429,500)){
                    server.enqueue(MockResponse().setResponseCode(code).setBody("fixture-password"))
                    fails(code){WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                    assertEquals("PROPFIND",request(server).method)
                    assertEquals(before,prefs.all)
                    assertOriginal(original)
                }
                for(code in listOf(401,403,429,500,202,207)){
                    server.enqueue(collection("/dav/"))
                    server.enqueue(MockResponse().setResponseCode(code).setBody("fixture-password"))
                    fails(code){WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                    assertEquals("PROPFIND",request(server).method)
                    assertEquals("PUT",request(server).method)
                    assertEquals(before,prefs.all)
                    assertOriginal(original)
                }
            }finally{original.delete()}
        }
    }

    @Test fun invalidRootAndForeignCollectionCannotReachPrivatePut()=runBlocking {
        MockWebServer().use{server->MockWebServer().use{other->
            server.start();other.start()
            val original=file()
            try{
                configure(server,"../outside")
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals(0,server.requestCount)
                configure(server,"%2e%2e/outside")
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals(0,server.requestCount)
                configure(server,"")
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup("../backup.zip",original,CloudStorageType.WEBDAV)}
                assertEquals(0,server.requestCount)
                server.enqueue(collection(other.url("/dav/").toString()))
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals("PROPFIND",request(server).method)
                assertEquals(0,other.requestCount)
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setResponseCode(201))
                server.enqueue(MockResponse().setResponseCode(404))
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals(listOf("PROPFIND","MKCOL","PROPFIND"),List(3){request(server).method})
                assertOriginal(original)
            }finally{original.delete()}
        }}
    }

    @Test fun routeChangeDuringProbeOrAcceptedPutCannotYieldReceiptOrRetry()=runBlocking {
        MockWebServer().use{server->
            server.start();configure(server,"")
            val original=file()
            try{
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        app.defaultSharedPreferences.edit().putString(PreferKey.webDavPassword,"new-password").commit()
                        return collection("/dav/")
                    }
                }
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals("PROPFIND",request(server).method)
                assertEquals("new-password",app.defaultSharedPreferences.getString(PreferKey.webDavPassword,""))
                configure(server,"")
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        if(request.method=="PROPFIND")return collection("/dav/")
                        app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"s3").commit()
                        return MockResponse().setResponseCode(201)
                    }
                }
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals("PROPFIND",request(server).method)
                assertEquals("PUT",request(server).method) // already accepted bytes cannot be rolled back
                assertEquals(3,server.requestCount)
                assertEquals(CloudStorageType.S3,AppCloudStorage.type)
                assertOriginal(original)
            }finally{original.delete()}
        }
    }

    @Test fun cancelInFlightPutLeavesNoAcknowledgementAndOwnedStageIsClean()=runBlocking {
        MockWebServer().use{server->
            server.start();configure(server,"")
            val putStarted=CountDownLatch(1)
            server.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse{
                    if(request.method=="PROPFIND")return collection("/dav/")
                    putStarted.countDown()
                    return MockResponse().setResponseCode(201).setHeadersDelay(4,TimeUnit.SECONDS)
                }
            }
            val original=file()
            try{
                val operation=async(Dispatchers.IO){WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertTrue(putStarted.await(5,TimeUnit.SECONDS))
                operation.cancelAndJoin()
                assertTrue(operation.isCancelled)
                assertEquals(listOf("PROPFIND","PUT"),List(2){request(server).method})
                assertEquals(2,server.requestCount);assertOriginal(original)
            }finally{original.delete()}
        }
    }

    @Test fun sourceChangedAfterProbeNeverPutsOrDeletesOriginalAndOrdinaryGetStillWorks()=runBlocking{
        MockWebServer().use{server->
            server.start();configure(server,"")
            val original=file()
            try{
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        original.writeText("changed")
                        return collection("/dav/")
                    }
                }
                fails{WebDavCloudStorageBackend().uploadPrivateMainBackup(filename,original,CloudStorageType.WEBDAV)}
                assertEquals("PROPFIND",request(server).method)
                assertEquals("changed",original.readText());assertClean()
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse=if(request.method=="PROPFIND")
                        collection("/dav/") else MockResponse().setResponseCode(200).setBody("ordinary-cache")
                }
                assertEquals("ordinary-cache",String(WebDavCloudStorageBackend().download("books/fixture.txt")))
                assertEquals("PROPFIND",request(server).method)
                val get=request(server);assertEquals("GET",get.method);assertEquals("/dav/books/fixture.txt",get.path)
            }finally{original.delete()}
        }
    }
}
