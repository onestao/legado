package io.legado.app.lib.cloud

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkInfo
import io.legado.app.constant.PreferKey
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
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Actual loopback list/GET protocol and private file staging; no real account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class, manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCloudBackupEntryTest {
    private lateinit var app: Context
    private val data = "synthetic-backup".toByteArray()
    private val filename = "backup A.zip"
    private val tag = "\"opaque-multipart-9\""

    @Before fun setup() {
        check(System.getProperty("native.qa.resources.enabled") == "true")
        app = RuntimeEnvironment.getApplication()
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        app.defaultSharedPreferences.edit().clear().putString(PreferKey.cloudStorageType,"s3").commit()
    }

    private fun ensureSyntheticNetwork() {
        if(!NetworkUtils.isAvailable()) {
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue("Synthetic network must be available",NetworkUtils.isAvailable())
    }

    private fun timedS3List(time: String?):MockResponse = MockResponse().setResponseCode(200).setBody(
        "<ListBucketResult><IsTruncated>false</IsTruncated><Contents><Key>private/$filename</Key><Size>${data.size}</Size>" +
            (time?.let { "<LastModified>$it</LastModified>" } ?: "") +
            "<ETag>$tag</ETag></Contents></ListBucketResult>"
    )

    @Test fun actualS3PartialListShowsKnownProtectedFailedAndAllowsOnlyExplicitKnownDownload()=runBlocking {
        ensureSyntheticNetwork()
        MockWebServer().use { server ->
            server.start()
            val a=s3(server,"a","bucket-a")
            val b=s3(server,"b","bucket-b")
            val c=s3(server,"c","bucket-c")
            S3ContainerManager.saveContainers(listOf(a,b,c))
            S3ContainerManager.selectContainer(S3ContainerScope.MAIN_BACKUP,a.id)
            app.defaultSharedPreferences.edit().putString(PreferKey.libraryS3Containers,
                GSON.toJson(listOf(LibraryContainerConfig(container=c.copy(enabled=false),password="fixture-password")))).commit()
            val paths=java.util.Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    val path=request.requestUrl!!.encodedPath; paths.add(path)
                    return when(path) {
                        "/bucket-a" -> timedS3List("2026-12-25T12:00:00Z")
                        "/bucket-b" -> MockResponse().setResponseCode(401).setBody("fixture-secret")
                        "/bucket-a/private/backup%20A.zip" -> actualGet().setHeader("Last-Modified","Fri, 25 Dec 2026 12:00:00 GMT")
                        else -> MockResponse().setResponseCode(500)
                    }
                }
            }
            val listing=AppCloudStorage.scanBackupEntries()
            assertFalse(listing.complete)
            assertTrue(listing.outcomes[0] is CloudBackupTargetOutcome.Listed)
            assertEquals(CloudBackupScanFailure.AUTHORIZATION,(listing.outcomes[1] as CloudBackupTargetOutcome.Failed).reason)
            assertTrue(listing.outcomes[2] is CloudBackupTargetOutcome.Protected)
            val entry=listing.knownEntries.single()
            assertEquals("a",entry.storageLabel);assertEquals("a",entry.containerId)
            assertEquals(listOf("/bucket-a","/bucket-b"),paths.toList())
            fails { AppCloudStorage.getBackupNames() }
            assertTrue(AppCloudStorage.lastBackup().isFailure)
            val dir=stage()
            try { entry.fetch(target(dir));assertArrayEquals(data,target(dir).readBytes()) }
            finally { dir.deleteRecursively() }
            assertTrue(paths.none { it.startsWith("/bucket-c") })
            assertTrue(paths.last().endsWith("backup%20A.zip"))
        }
    }

    @Test fun actualS3CompleteListingStillRefusesUnknownAndTiedNewestAndLegacyDuplicate()=runBlocking {
        ensureSyntheticNetwork()
        MockWebServer().use { server ->
            server.start()
            val a=s3(server,"a","bucket-a");val b=s3(server,"b","bucket-b")
            S3ContainerManager.saveContainers(listOf(a,b))
            val times=java.util.concurrent.atomic.AtomicReference<Pair<String?,String?>>(
                "2026-12-25T12:00:00Z" to "2026-12-25T12:00:00Z")
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse =
                    if(request.requestUrl!!.encodedPath=="/bucket-a") timedS3List(times.get().first)
                    else timedS3List(times.get().second)
            }
            val complete=AppCloudStorage.scanBackupEntries()
            assertTrue(complete.complete);assertEquals(2,complete.knownEntries.size)
            assertTrue(AppCloudStorage.lastBackup().isFailure)
            fails { AppCloudStorage.hasBackup(filename) }
            times.set("2026-12-25T12:00:00Z" to null)
            assertTrue(AppCloudStorage.lastBackup().isFailure)
            times.set("2026-12-25T12:00:00Z" to "2026-12-25T11:00:00Z")
            assertEquals("a",AppCloudStorage.lastBackup().getOrThrow()?.backupEntry?.containerId)
        }
    }

    @Test fun actualWebDavFailedScanNotEmptySuccessAndBackendSwitchInvalidatesWholeResult()=runBlocking {
        ensureSyntheticNetwork()
        MockWebServer().use { server ->
            server.start();webdav(server)
            server.enqueue(MockResponse().setResponseCode(403).setBody("fixture-secret"))
            val failed=AppCloudStorage.scanBackupEntries()
            assertFalse(failed.complete);assertTrue(failed.knownEntries.isEmpty())
            assertEquals(CloudBackupScanFailure.AUTHORIZATION,(failed.outcomes.single() as CloudBackupTargetOutcome.Failed).reason)
            server.enqueue(davList())
            val complete=AppCloudStorage.scanBackupEntries()
            assertTrue(complete.complete);assertEquals(filename,complete.knownEntries.single().displayName)
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"s3").commit()
                    return davList()
                }
            }
            fails { AppCloudStorage.scanBackupEntries() }
            assertEquals(3,server.requestCount)
        }
    }

    private fun s3(server: MockWebServer, id: String, bucket: String) = S3Container(
        id=id, name=id, endpoint=server.url("/").toString(), bucket=bucket, prefix="private",
        region="us-east-1", pathStyle=true, accessKey="fixture-access", secretKey="fixture-secret"
    )

    private fun s3List(key: String = "private/$filename", size: Int = data.size): MockResponse =
        MockResponse().setResponseCode(200).setBody(
            "<ListBucketResult><IsTruncated>false</IsTruncated><Contents><Key>$key</Key><Size>$size</Size>" +
                "<ETag>$tag</ETag></Contents></ListBucketResult>"
        )

    private fun actualGet(bytes: ByteArray = data, eTag: String = tag): MockResponse =
        MockResponse().setResponseCode(200).setHeader("ETag",eTag).setBody(okio.Buffer().write(bytes))

    private fun webdav(server: MockWebServer) {
        app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"webdav")
            .putString(PreferKey.webDavUrl,server.url("/dav/").toString())
            .putString(PreferKey.webDavDir,"")
            .putString(PreferKey.webDavAccount,"fixture-user")
            .putString(PreferKey.webDavPassword,"fixture-password").commit()
    }

    private fun davList(href:String="/dav/backup%20A.zip"):MockResponse = MockResponse().setResponseCode(207).setBody(
        """<multistatus xmlns="DAV:"><response><href>/dav/</href><propstat><prop><resourcetype><collection/></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>
           <response><href>$href</href><propstat><prop><getcontentlength>${data.size}</getcontentlength><getetag>$tag</getetag><resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""
    )

    private fun stage():File = File(app.cacheDir, "cloud-fixture-${java.util.UUID.randomUUID()}").apply { check(mkdir()) }
    private fun target(stage:File)=File(stage,"archive.zip")
    private fun assertClean(stage:File) { assertEquals(emptyList<String>(),stage.list().orEmpty().toList()) }
    private suspend fun fails(call:suspend()->Unit) {
        try { call(); fail("Expected private download to fail") } catch(e:Exception) {
            assertFalse(e.message.orEmpty().contains("fixture-secret"))
        }
    }

    @Test fun bothProtocolListingsOnlyOfferHistoricZipFilesNotOtherObjectsOrDirectories()=runBlocking {
        MockWebServer().use { server ->
            server.start()
            val a=s3(server,"a","bucket-a")
            S3ContainerManager.saveContainers(listOf(a))
            val entries=listOf("backup.zip","backup2026-12-25-phone.ZIP","backup.json","backup.zip.txt","backup-folder.zip/","other.zip")
            val s3Xml = "<ListBucketResult><IsTruncated>false</IsTruncated>" +
                entries.joinToString("") { "<Contents><Key>private/$it</Key><Size>${data.size}</Size></Contents>" } +
                "<CommonPrefixes><Prefix>private/backup-other.zip/</Prefix></CommonPrefixes></ListBucketResult>"
            server.enqueue(MockResponse().setResponseCode(200).setBody(s3Xml))
            assertEquals(entries.take(2),S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP).listPrivateBackupEntries("a").map { it.displayName })
            webdav(server)
            val davXml = """<d:multistatus xmlns:d="DAV:">""" + entries.joinToString("") {
                """<d:response><d:href>/dav/$it</d:href><d:propstat><d:prop><d:getcontentlength>${data.size}</d:getcontentlength><d:resourcetype>${if(it.endsWith('/')) "<d:collection/>" else ""}</d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
            } + """<d:response><d:href>/dav/backup-collection.zip</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>"""
            server.enqueue(MockResponse().setResponseCode(207).setBody(davXml))
            assertEquals(entries.take(2),WebDavCloudStorageBackend().listPrivateBackupEntries().map { it.displayName })
            assertEquals(2,server.requestCount)
        }
    }

    @Test fun s3ExactPrefixKeyAndDuplicateNamesRequireExplicitEntry()=runBlocking {
        MockWebServer().use { server ->
            server.start()
            val a=s3(server,"a","bucket-a"); val b=s3(server,"b","bucket-b")
            S3ContainerManager.saveContainers(listOf(a,b))
            server.enqueue(s3List()); server.enqueue(s3List())
            val backend=S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP)
            val aEntry=backend.listPrivateBackupEntries("a").single()
            val bEntry=backend.listPrivateBackupEntries("b").single()
            assertEquals(filename,aEntry.objectPath)
            assertEquals("b",bEntry.containerId)
            assertEquals(aEntry,uniqueBackupEntry(listOf(aEntry),filename))
            fails { uniqueBackupEntry(listOf(aEntry,bEntry),filename) }
            val aList=server.takeRequest(5,TimeUnit.SECONDS)!!
            val bList=server.takeRequest(5,TimeUnit.SECONDS)!!
            assertEquals("/bucket-a",aList.requestUrl!!.encodedPath)
            assertEquals("/bucket-b",bList.requestUrl!!.encodedPath)
            assertEquals("private/",bList.requestUrl!!.queryParameter("prefix"))
            server.enqueue(actualGet())
            val dir=stage()
            try {
                bEntry.fetch(target(dir))
                assertArrayEquals(data,target(dir).readBytes())
                val request=server.takeRequest(5,TimeUnit.SECONDS)!!
                assertEquals("/bucket-b/private/backup%20A.zip",request.path)
                assertEquals(tag,request.getHeader("If-Match"))
                assertTrue(request.getHeader("Authorization")!!.startsWith("AWS4-HMAC-SHA256 Credential=fixture-access/"))
                assertEquals(listOf("archive.zip"),dir.list().orEmpty().toList())
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun webdavDefaultNamespaceEncodedHrefAndBasicAuthStayOnConfiguredRoot()=runBlocking {
        MockWebServer().use { server ->
            server.start(); webdav(server); server.enqueue(davList()); server.enqueue(actualGet())
            val entry=WebDavCloudStorageBackend().listPrivateBackupEntries().single()
            assertEquals(filename,entry.displayName)
            assertEquals("/dav/backup%20A.zip",entry.objectPath)
            val dir=stage()
            try {
                entry.fetch(target(dir))
                assertArrayEquals(data,target(dir).readBytes())
                val list=server.takeRequest(5,TimeUnit.SECONDS)!!
                val get=server.takeRequest(5,TimeUnit.SECONDS)!!
                assertEquals("PROPFIND",list.method);assertEquals("/dav/",list.path)
                assertEquals("1",list.getHeader("Depth"))
                assertEquals("GET",get.method);assertEquals(entry.objectPath,get.path)
                assertEquals(Credentials.basic("fixture-user","fixture-password"),get.getHeader("Authorization"))
                assertEquals(tag,get.getHeader("If-Match"))
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun webdavForeignHrefAndReadRedirectNeverReachSecondServer()=runBlocking {
        MockWebServer().use { server -> MockWebServer().use { other ->
            server.start();other.start();webdav(server)
            server.enqueue(davList(other.url("/dav/backup%20A.zip").toString()))
            fails { WebDavCloudStorageBackend().listPrivateBackupEntries() }
            assertEquals(0,other.requestCount)
            server.enqueue(davList())
            val entry=WebDavCloudStorageBackend().listPrivateBackupEntries().single()
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location",other.url("/backup.zip")))
            val dir=stage()
            try { fails { entry.fetch(target(dir)) };assertClean(dir);assertEquals(0,other.requestCount) }
            finally { dir.deleteRecursively() }
        } }
    }

    @Test fun bothProtocolsRejectAuthorizationChangedTagAndTruncatedBodyWithoutReplacingLocal()=runBlocking {
        MockWebServer().use { server ->
            server.start(); val config=s3(server,"a","bucket-a")
            S3ContainerManager.saveContainers(listOf(config))
            server.enqueue(s3List())
            val s3entry=S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP).listPrivateBackupEntries("a").single()
            suspend fun reject(entry:CloudBackupEntry) {
                val dir=stage()
                try {
                    server.enqueue(MockResponse().setResponseCode(401).setBody("fixture-secret"))
                    fails { entry.fetch(target(dir)) };assertClean(dir)
                    server.enqueue(actualGet(eTag="\"changed\""))
                    fails { entry.fetch(target(dir)) };assertClean(dir)
                    server.enqueue(actualGet(data.copyOf(data.size-1)))
                    fails { entry.fetch(target(dir)) };assertClean(dir)
                    server.enqueue(actualGet().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
                    fails { entry.fetch(target(dir)) };assertClean(dir)
                    server.enqueue(actualGet())
                    target(dir).writeText("existing")
                    fails { entry.fetch(target(dir)) };assertEquals("existing",target(dir).readText())
                    assertEquals(listOf("archive.zip"),dir.list().orEmpty().toList())
                } finally { dir.deleteRecursively() }
            }
            reject(s3entry)
            webdav(server);server.enqueue(davList())
            reject(WebDavCloudStorageBackend().listPrivateBackupEntries().single())
        }
    }

    @Test fun s3OutOfPrefixListAndStaleCredentialsStopBeforeGet()=runBlocking {
        MockWebServer().use { server ->
            server.start();val a=s3(server,"a","bucket-a")
            S3ContainerManager.saveContainers(listOf(a))
            val backend=S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP)
            server.enqueue(s3List("other/$filename"))
            fails { backend.listPrivateBackupEntries("a") }
            server.enqueue(s3List())
            val entry=backend.listPrivateBackupEntries("a").single()
            S3ContainerManager.saveContainers(listOf(a.copy(secretKey="changed")))
            val dir=stage()
            try { fails { entry.fetch(target(dir)) };assertClean(dir);assertEquals(2,server.requestCount) }
            finally { dir.deleteRecursively() }
        }
    }

    @Test fun webdavMidBodyRouteChangeAndCancellationLeaveNoPublishedArchive()=runBlocking {
        MockWebServer().use { server ->
            server.start();webdav(server)
            val started=java.util.concurrent.atomic.AtomicReference(CountDownLatch(1))
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    if(request.method=="PROPFIND") return davList()
                    started.get().countDown()
                    return actualGet().setBodyDelay(3,TimeUnit.SECONDS)
                }
            }
            val entry=WebDavCloudStorageBackend().listPrivateBackupEntries().single()
            val dir=stage()
            try {
                val task=async(Dispatchers.IO) { entry.fetch(target(dir)) }
                assertTrue(started.get().await(5,TimeUnit.SECONDS))
                task.cancelAndJoin()
                repeat(40) { if(dir.list().orEmpty().isNotEmpty()) Thread.sleep(50) }
                assertClean(dir)
                started.set(CountDownLatch(1))
                val second = async(Dispatchers.IO) { runCatching { entry.fetch(target(dir)) } }
                assertTrue(started.get().await(5,TimeUnit.SECONDS))
                app.defaultSharedPreferences.edit().putString(PreferKey.webDavPassword,"changed").commit()
                assertTrue(second.await().isFailure)
                assertClean(dir)
                fails { entry.fetch(target(dir)) };assertClean(dir)
                assertEquals(3,server.requestCount)
            } finally { dir.deleteRecursively() }
        }
    }
}
