package io.legado.app.lib.cloud

import io.legado.app.help.AppCloudStorage
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.VerifiedBackupPublication
import android.app.Application
import android.content.Context
import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkInfo
import io.legado.app.utils.NetworkUtils
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkInfo
import android.os.ParcelFileDescriptor
import io.legado.app.help.book.library.LibraryCloudBackend
import org.robolectric.android.controller.ContentProviderController
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import io.legado.app.lib.cronet.CronetInterceptor
import io.legado.app.lib.cronet.CronetCoroutineInterceptor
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** True S3CloudStorageBackend + ordinary manager + signed loopback HTTP.
 * No real credentials, provider, shared account or mocked storage implementation.
 * Deliberately independent signature verification rejects a false positive PUT.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeS3TargetRoutingTest {
    private lateinit var app:Context
    private val scope=S3ContainerScope.MAIN_BACKUP
    private val data="synthetic-backup-zip-bytes".toByteArray()
    private val objectName="backup2026-12-25.zip"

    @Before fun setup() {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        app=RuntimeEnvironment.getApplication()
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        app.defaultSharedPreferences.edit().clear().putString(PreferKey.cloudStorageType,"s3")
            .putBoolean(PreferKey.autoSwitchS3Container,true).commit()
    }

    private class Harness:AutoCloseable {
        val server=MockWebServer()
        data class Observed(val method:String,val path:String,val validSignature:Boolean)
        val seen=Collections.synchronizedList(mutableListOf<Observed>())
        val objects=ConcurrentHashMap<String,ByteArray>()
        @Volatile var action:((RecordedRequest)->MockResponse?)?=null
        init {
            server.dispatcher=object:Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse {
                    val path=request.path.orEmpty().substringBefore('?')
                    val method=request.method.orEmpty()
                    val body=request.body.clone().readByteArray()
                    val valid=verifySignature(request,body)
                    seen.add(Observed(method,path,valid))
                    if(!valid) return MockResponse().setResponseCode(403)
                    action?.invoke(request)?.let{return it}
                    return when(method) {
                        "HEAD" -> objects[path]?.let {
                            MockResponse().setResponseCode(200).setHeader("Content-Length",it.size)
                        } ?: MockResponse().setResponseCode(404)
                        "PUT" -> { objects[path]=body;MockResponse().setResponseCode(200) }
                        "GET" -> objects[path]?.let {
                            MockResponse().setResponseCode(200).setBody(okio.Buffer().write(it))
                        } ?: if(path.split('/').filter{it.isNotBlank()}.size==1)
                            MockResponse().setResponseCode(200).setBody("<ListBucketResult/>")
                        else MockResponse().setResponseCode(404)
                        else -> MockResponse().setResponseCode(405)
                    }
                }
            }
            server.start()
        }
        fun container(id:String,bucket:String,prefix:String="private",
            capacityMb:Long=0,used:Long=0,enabled:Boolean=true)=S3Container(
            id=id,name="test $id",endpoint=server.url("/").toString(),bucket=bucket,prefix=prefix,
            region="us-east-1",pathStyle=true,accessKey="fixture-access",secretKey="fixture-secret",
            capacityMb=capacityMb,usedBytes=used,enabled=enabled)
        fun paths():List<Pair<String,String>> = synchronized(seen) {
            assertTrue("Every actual HTTP request must carry valid independently verified SigV4",seen.all{it.validSignature})
            seen.map{it.method to it.path}
        }
        fun clearRecords(){seen.clear()}
        override fun close(){server.shutdown()}

        private fun sha(bytes:ByteArray):String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString(""){"%02x".format(it)}
        private fun mac(key:ByteArray,text:String):ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key,"HmacSHA256"));doFinal(text.toByteArray(Charsets.UTF_8))
        }
        private fun enc(s:String)=URLEncoder.encode(s,"UTF-8").replace("+","%20").replace("%7E","~")
        private fun verifySignature(r:RecordedRequest,body:ByteArray):Boolean = runCatching {
            val auth=r.getHeader("Authorization")?:return false
            val parsed=Regex("AWS4-HMAC-SHA256 Credential=fixture-access/([^,]+), SignedHeaders=([^,]+), Signature=([a-f0-9]{64})")
                .matchEntire(auth)?:return false
            val credential=parsed.groupValues[1]
            val signed=parsed.groupValues[2]
            val expected=parsed.groupValues[3]
            val date=r.getHeader("x-amz-date")?:return false
            val content=r.getHeader("x-amz-content-sha256")?:return false
            if(content!=sha(body))return false
            val fields=credential.split('/')
            if(fields.size!=4 || fields[1]!="us-east-1" || fields[2]!="s3" || fields[3]!="aws4_request")return false
            if(date.take(8)!=fields[0])return false
            val url=r.requestUrl?:return false
            val canonicalQuery=(0 until url.querySize).map{i->
                enc(url.queryParameterName(i)) to enc(url.queryParameterValue(i).orEmpty())
            }.sortedWith(compareBy<Pair<String,String>>{it.first}.thenBy{it.second})
                .joinToString("&") { "${it.first}=${it.second}" }
            val headerBlock=signed.split(';').joinToString(""){name->
                "$name:${r.getHeader(name)?.trim()?:error("missing signed header")}\n"
            }
            val canonical=listOf(r.method.orEmpty(),url.encodedPath,canonicalQuery,headerBlock,signed,content)
                .joinToString("\n")
            val toSign=listOf("AWS4-HMAC-SHA256",date,credential,sha(canonical.toByteArray())).joinToString("\n")
            val signing=mac(mac(mac(mac("AWS4fixture-secret".toByteArray(),fields[0]),fields[1]),"s3"),"aws4_request")
            val actual=mac(signing,toSign).joinToString(""){"%02x".format(it)}
            MessageDigest.isEqual(actual.toByteArray(),expected.toByteArray())
        }.getOrDefault(false)
    }

    private fun setTargets(vararg configs:S3Container, selected:String=configs.first().id) {
        S3ContainerManager.saveContainers(configs.toList())
        S3ContainerManager.selectContainer(scope,selected)
        AppConfig.autoSwitchS3Container=true
    }

    private fun protect(vararg configs:S3Container) {
        app.defaultSharedPreferences.edit().putString(PreferKey.libraryS3Containers,GSON.toJson(
            configs.map{LibraryContainerConfig(container=it,password="fixture-password")})).commit()
    }

    private suspend fun failWith(fragment:String,block:suspend()->Unit) {
        try { block();fail("Expected fail-closed operation") }
        catch(e:Exception) {
            assertTrue("Expected explicit failure category: $fragment",e.message.orEmpty().contains(fragment,ignoreCase=true))
            assertFalse("Private error must not expose echoed fixture credential",e.message.orEmpty().contains("fixture-secret"))
        }
    }

    /** Real synthetic ContentProvider serves different same-length files
     * for successive opens; hashing+upload must use the same second-open bytes. */
    private class SwitchingProvider(private val versions:List<File>) : ContentProvider() {
        val opens=AtomicInteger()
        override fun onCreate()=true
        private fun next():File=versions[opens.getAndIncrement().coerceAtMost(versions.lastIndex)]
        override fun openAssetFile(uri:Uri,mode:String):AssetFileDescriptor {
            val file=next()
            return AssetFileDescriptor(ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY),0,file.length())
        }
        override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor =
            ParcelFileDescriptor.open(next(),ParcelFileDescriptor.MODE_READ_ONLY)
        override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
        override fun getType(uri:Uri)="application/octet-stream"
        override fun insert(uri:Uri,values:ContentValues?):Uri?=null
        override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
        override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
    }

    /** Independent fixture seam: actual descriptor size then actual URI stream must
     * address the registered provider, with exactly one open per operation. */
    @Test fun actualContentProviderFixtureExposesDeclaredLengthAndSubsequentBytes() {
        val first=File(app.cacheDir,"provider-proof-first").apply{writeBytes(ByteArray(128){1})}
        val second=File(app.cacheDir,"provider-proof-second").apply{writeBytes(ByteArray(128){2})}
        val provider=SwitchingProvider(listOf(first,second))
        val authority="fixture.s3.provider-proof"
        val controller=ContentProviderController.of(provider).create(authority)
        val uri=Uri.parse("content://$authority/object")
        try{
            assertNotNull(provider.context)
            assertEquals(128L,checkNotNull(app.contentResolver.openAssetFileDescriptor(uri,"r")).use{it.length})
            assertEquals(1,provider.opens.get())
            assertArrayEquals(second.readBytes(),checkNotNull(app.contentResolver.openInputStream(uri)).use{it.readBytes()})
            assertEquals(2,provider.opens.get())
        }finally{controller.shutdown();first.delete();second.delete()}
    }

    private fun assertUploadStageClean(){
        assertTrue(File(app.cacheDir,"s3-upload-stage").listFiles().orEmpty().isEmpty())
    }

    @Test fun allExistingScopesAndSharedLibrarySendIndependentlyVerifiedSealedBytes()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            setTargets(a)
            val bytes=ByteArray(96*1024){(it*17).toByte()}
            val source=File(app.cacheDir,"fixture-source").apply{writeBytes(bytes)}
            try {
                for(scope in S3ContainerScope.entries){
                    val key="fixture-${scope.key}"
                    if(scope==S3ContainerScope.MAIN_BACKUP || scope==S3ContainerScope.CACHE)
                        S3CloudStorageBackend(scope).upload(key,source)
                    else S3CloudStorageBackend(scope).upload(key,bytes)
                    assertArrayEquals(bytes,h.objects["/bucket-a/private/$key"])
                    assertUploadStageClean()
                }
                val lib=LibraryCloudBackend(LibraryContainerConfig(
                    container=h.container("lib","bucket-lib",prefix="shared"),password="fixture-password"))
                lib.upload("chapter",bytes)
                assertArrayEquals(bytes,h.objects["/bucket-lib/shared/chapter"])
                assertEquals(S3ContainerScope.entries.size+1,h.paths().count{it.first=="PUT"})
                assertEquals(S3ContainerScope.entries.size,h.paths().count{it.first=="HEAD"})
                assertArrayEquals(bytes,source.readBytes())
                assertUploadStageClean()
            }finally{source.delete()}
        }
    }

    @Test fun sourceChangedAfterCapacityHeadFailsBeforePutWithoutDeletingOriginalOrSwitching()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            val b=h.container("b","bucket-b")
            setTargets(a,b)
            val source=File(app.cacheDir,"fixture-original").apply{writeBytes(ByteArray(96*1024){3})}
            try {
                h.action={request->
                    if(request.method=="HEAD"){
                        source.writeText("changed")
                        MockResponse().setResponseCode(404)
                    }else null
                }
                failWith("source changed"){S3CloudStorageBackend(scope).upload(objectName,source)}
                assertEquals(listOf("HEAD" to "/bucket-a/private/$objectName"),h.paths())
                assertEquals("changed",source.readText())
                assertEquals("a",S3ContainerManager.selectedContainerId(scope))
                assertEquals(0L,S3ContainerManager.container("a")!!.usedBytes)
                assertUploadStageClean()
            }finally{source.delete()}
        }
    }

    @Test fun actualUriSameLengthChangingProviderIsOpenedOnceForSnapshotNotAgainForPut()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            setTargets(a)
            val first=ByteArray(96*1024){1}
            val second=ByteArray(first.size){2}
            val third=ByteArray(first.size){3}
            val originals=listOf(first,second,third).mapIndexed{i,bytes->
                File(app.cacheDir,"fixture-provider-$i").apply{writeBytes(bytes)}
            }
            val authority="fixture.s3.snapshot"
            val provider=SwitchingProvider(originals)
            ContentProviderController.of(provider).create(authority)
            assertNotNull(provider.context)
            assertEquals(0,provider.opens.get())
            try{
                S3CloudStorageBackend(scope).upload(objectName,Uri.parse("content://$authority/object"))
                assertEquals(2,provider.opens.get())
                assertArrayEquals(second,h.objects["/bucket-a/private/$objectName"])
                assertEquals(listOf("HEAD" to "/bucket-a/private/$objectName","PUT" to "/bucket-a/private/$objectName"),h.paths())
                assertArrayEquals(first,originals[0].readBytes());assertArrayEquals(second,originals[1].readBytes())
                assertArrayEquals(third,originals[2].readBytes())
                assertUploadStageClean()
            }finally{originals.forEach{it.delete()}}
        }
    }

    @Test fun actualUriTruncatedAfterCapacityHeadNeverUploadsOrChangesAccounting()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            setTargets(a)
            val original=File(app.cacheDir,"fixture-provider-size").apply{writeBytes(ByteArray(96*1024){1})}
            val short=File(app.cacheDir,"fixture-provider-short").apply{writeText("short")}
            val authority="fixture.s3.truncated"
            val provider=SwitchingProvider(listOf(original,short))
            ContentProviderController.of(provider).create(authority)
            assertNotNull(provider.context)
            assertEquals(0,provider.opens.get())
            try{
                failWith("source incomplete"){S3CloudStorageBackend(scope).upload(objectName,Uri.parse("content://$authority/object"))}
                assertEquals(2,provider.opens.get())
                assertEquals(listOf("HEAD" to "/bucket-a/private/$objectName"),h.paths())
                assertTrue(h.objects.isEmpty())
                assertEquals(0L,S3ContainerManager.container("a")!!.usedBytes)
                assertEquals(original.length(),96*1024L)
                assertEquals("short",short.readText())
                assertUploadStageClean()
            }finally{original.delete();short.delete()}
        }
    }

    @Test fun actualMainBackupReceiptIdentifiesExactSuccessfulProtectedCapacityFallback()=runBlocking {
        if(!NetworkUtils.isAvailable()){
            val manager=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(manager).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
        Harness().use{h->
            val first=h.container("a","first-bucket",capacityMb=1,used=1024*1024)
            val shared=h.container("c","shared-bucket",prefix="Library")
            val eligible=h.container("b","next-bucket")
            setTargets(first,shared,eligible)
            protect(shared.copy(id="shared-only",prefix="Library/chapters",enabled=false))
            val zip=File.createTempFile("fixture-main-receipt-",".zip",app.cacheDir)
            java.util.zip.ZipOutputStream(zip.outputStream()).use{
                it.putNextEntry(java.util.zip.ZipEntry("fixture.txt"));it.write(data);it.closeEntry()
            }
            val original=zip.readBytes()
            h.action={request->
                if(request.method=="PUT"){
                    h.objects[request.path.orEmpty().substringBefore('?')]=request.body.clone().readByteArray()
                    MockResponse().setResponseCode(200).setHeader("ETag","\"opaque-s3\"")
                }else null
            }
            try{
                val receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,zip)
                assertEquals(CloudStorageType.S3,receipt.backend)
                assertEquals(eligible.id,receipt.containerId)
                assertEquals("test b",receipt.storageLabel)
                assertEquals(objectName,receipt.objectName)
                assertEquals(original.size.toLong(),receipt.size)
                assertEquals(MessageDigest.getInstance("SHA-256").digest(original).joinToString(""){"%02x".format(it)},receipt.sealedLocalSha256)
                assertEquals(200,receipt.httpStatus)
                assertEquals("\"opaque-s3\"",receipt.opaqueETag)
                assertEquals(CloudTargetPolicy.target(eligible.toConfig()),receipt.targetIdentity)
                assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName",
                    "HEAD" to "/next-bucket/private/$objectName","PUT" to "/next-bucket/private/$objectName"),h.paths())
                assertArrayEquals(original,h.objects["/next-bucket/private/$objectName"])
                assertArrayEquals(original,zip.readBytes())
                assertEquals(eligible.id,S3ContainerManager.selectedContainerId(scope))
                assertEquals(original.size.toLong(),S3ContainerManager.container(eligible.id)!!.usedBytes)
                assertFalse(receipt.toString().contains("next-bucket"))
                val serialized=GSON.toJson(receipt)
                assertFalse(serialized.contains("targetIdentity"));assertFalse(serialized.contains("opaqueETag"))
                assertFalse(serialized.contains("next-bucket"));assertFalse(serialized.contains("fixture-secret"))
                assertUploadStageClean()
            }finally{zip.delete()}
        }
    }

    @Test fun ownedBackupPublishesAndUploadsExactRoomZipToSelectedProtectedS3() {
        Harness().use { h ->
            val main=h.container("main","main-fixture")
            val background=h.container("bg","background-fixture",prefix="assets")
            setTargets(main,background)
            S3ContainerManager.selectContainer(S3ContainerScope.DEFAULT,background.id)
            val result=OwnedMainBackupProducerFixture.publish(app)
            val privatePath="/main-fixture/private/"+result.name
            assertEquals(setOf(privatePath),h.objects.keys)
            result.assertRetained(h.objects.getValue(privatePath))
            val paths=h.paths() // independently verifies each actual SigV4 request
            // Protected appearance lives in the sealed inner archive: no DEFAULT
            // listing or plaintext background transfer, even with separate DEFAULT configured.
            assertEquals(listOf("HEAD" to privatePath,"PUT" to privatePath),paths)
            assertEquals(0L,S3ContainerManager.container(background.id)!!.usedBytes)
            assertEquals(main.id,S3ContainerManager.selectedContainerId(scope))
            assertEquals(result.size,S3ContainerManager.container(main.id)!!.usedBytes)
            assertUploadStageClean()
        }
    }

    @Test fun basicS3RequiresCanonicalSealedArchiveAndSignedCreateOnlyNeverSwitchesTarget()=runBlocking {
        if(!NetworkUtils.isAvailable()){
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            val b=h.container("b","bucket-b")
            setTargets(a)
            val name="basic-backup-2026-12-25-12345678-1234-1234-1234-123456789abc.zip"
            val path="/bucket-a/private/$name"
            val full="/bucket-a/private/backup.zip"
            h.objects[full]=data
            val basicValues=mapOf("themeMode" to "2")
            CompatibleProtectedBackupZip.sealBasic(app.cacheDir,basicValues).use { stage ->
                val file=stage.file
                val proof=VerifiedBackupPublication.verifyZip(file){}
                val backend=S3CloudStorageBackend(scope)
                failsBasic { backend.uploadMainBackup(name,file) }
                failsBasic { backend.uploadBasicBackup("backup.zip",file,proof) }
                failsBasic { backend.uploadBasicBackup(name.replace("12-25","02-30"),file,proof) }
                failsBasic { backend.upload(name,file) }
                assertTrue(h.paths().isEmpty())
                failsBasic { backend.uploadBasicBackup(name,file,proof.copy(sha256="0".repeat(64))) }
                assertEquals(listOf("HEAD" to path),h.paths());h.clearRecords()
                val bogus=File.createTempFile("not-basic-",".zip",app.cacheDir)
                try {
                    java.util.zip.ZipOutputStream(bogus.outputStream()).use{
                        it.putNextEntry(java.util.zip.ZipEntry("private.json"));it.write(data);it.closeEntry()
                    }
                    failsBasic { backend.uploadBasicBackup(name,bogus,VerifiedBackupPublication.verifyZip(bogus){}) }
                    assertEquals(listOf("HEAD" to path),h.paths());h.clearRecords()
                }finally{bogus.delete()}
                val conditional=AtomicInteger()
                h.action={request->
                    if(request.method=="PUT" && request.path==path) {
                        if(request.getHeader("If-None-Match")!="*" ||
                            !request.getHeader("Authorization").orEmpty().substringAfter("SignedHeaders=").substringBefore(',').split(';').contains("if-none-match"))
                            MockResponse().setResponseCode(403)
                        else if(h.objects.putIfAbsent(path,request.body.clone().readByteArray())!=null)
                            MockResponse().setResponseCode(412)
                        else { conditional.incrementAndGet();MockResponse().setResponseCode(201) }
                    }else if(request.method=="GET" && request.path==path) {
                        MockResponse().setResponseCode(200).setHeader("Last-Modified","Fri, 25 Dec 2026 13:00:00 GMT")
                            .setBody(okio.Buffer().write(h.objects.getValue(path)))
                    }else if(request.method=="GET" && request.requestUrl?.encodedPath=="/bucket-a"){
                        MockResponse().setResponseCode(200).setBody("<ListBucketResult><IsTruncated>false</IsTruncated>"+
                            listOf("backup.zip" to data.size,name to file.length().toInt(),"basic-backup-bad.zip" to 10).joinToString(""){(n,size)->
                                "<Contents><Key>private/$n</Key><Size>$size</Size><LastModified>"+(if(n==name)"2026-12-25T13:00:00Z" else "2026-12-25T12:00:00Z")+"</LastModified></Contents>"
                            }+"</ListBucketResult>")
                    }else null
                }
                val receipt=backend.uploadBasicBackup(name,file,proof)
                assertEquals(CloudBackupPurpose.BASIC,receipt.purpose);assertEquals(proof.sha256,receipt.sealedLocalSha256)
                assertEquals(proof.bytes,receipt.size);assertEquals(a.id,receipt.containerId)
                assertEquals(1,conditional.get());assertArrayEquals(file.readBytes(),h.objects[path])
                assertArrayEquals(data,h.objects[full])
                assertEquals(listOf("HEAD" to path,"PUT" to path),h.paths());h.clearRecords()
                failsBasic { backend.uploadBasicBackup(name,file,proof) }
                assertEquals(listOf("HEAD" to path),h.paths());h.clearRecords()
                // A concurrent creator after the 404 probe must win.
                val next=name.replace("123456789abc","123456789abd")
                val nextPath="/bucket-a/private/$next"
                val normal=h.action
                h.action={request->
                    if(request.method=="PUT" && request.path==nextPath){
                        assertEquals("*",request.getHeader("If-None-Match"))
                        h.objects[nextPath]=data
                        MockResponse().setResponseCode(412)
                    }else normal?.invoke(request)
                }
                failsBasic { backend.uploadBasicBackup(next,file,proof) }
                assertArrayEquals(data,h.objects[nextPath]);assertEquals(listOf("HEAD" to nextPath,"PUT" to nextPath),h.paths());h.clearRecords()
                // Independent verifier rejects changing a signed create-only header.
                val negativeName=name.replace("123456789abc","123456789aff")
                val negativeUrl=h.server.url("/bucket-a/private/$negativeName")
                S3PreparedPayload.fromBytes(file.readBytes(),app.cacheDir,0,1024*1024,{ }).use { payload ->
                    val builder=Request.Builder().url(negativeUrl)
                    S3Signer.signPrepared(builder,a.toConfig(),negativeUrl,payload,null,{},true)
                    val request=builder.header("If-None-Match","invalid").build()
                    withContext(Dispatchers.IO) {
                        OkHttpClient().newCall(request).execute().use { assertEquals(403,it.code) }
                    }
                }
                assertFalse(h.seen.single().validSignature)
                assertFalse(h.objects.containsKey("/bucket-a/private/$negativeName"));h.clearRecords()
                val listing=AppCloudStorage.scanBackupEntries()
                assertEquals(listOf("backup.zip"),listing.knownFullEntries.map{it.displayName})
                assertEquals(listOf(name),listing.knownBasicEntries.map{it.displayName})
                assertEquals("backup.zip",AppCloudStorage.lastBackup().getOrThrow()?.displayName)
                assertFalse(AppCloudStorage.hasBackup(name))
                val destination=File.createTempFile("basic-fetch-",".zip",app.cacheDir).apply{check(delete())}
                try {
                    AppCloudStorage.fetchSelectedBackup(listing.knownBasicEntries.single(),destination)
                    assertArrayEquals(file.readBytes(),destination.readBytes())
                    assertEquals(basicValues,CompatibleProtectedBackupZip.openBasic(destination))
                    failsBasic { AppCloudStorage.fetchSelectedBackup(listing.knownBasicEntries.single(),destination) }
                    assertArrayEquals(file.readBytes(),destination.readBytes())
                }finally{destination.delete()}
                h.clearRecords()
                setTargets(a.copy(capacityMb=1,usedBytes=1024*1024),b)
                // Existing selector remains a even with auto-switch enabled.
                val newName=name.replace("123456789abc","123456789abe")
                failsBasic { backend.uploadBasicBackup(newName,file,proof) }
                assertEquals(listOf("HEAD" to "/bucket-a/private/$newName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
                assertUploadStageClean()
            }
        }
    }

    private suspend fun failsBasic(block:suspend()->Any?) {
        try { block();fail("Expected Basic upload or selection failure") }
        catch(error:Exception) { assertFalse(error.message.orEmpty().contains("fixture-secret")) }
    }

    @Test fun exactMainReceiptNotReturnedOnFailedAuthCapacityBackendOrAcceptedThenChangedRoute()=runBlocking {
        Harness().use{h->
            val a=h.container("a","first-bucket")
            val b=h.container("b","second-bucket")
            val original=File(app.cacheDir,"fixture-receipt-source").apply{writeBytes(data)}
            var receipt:CloudBackupUploadReceipt.S3Acknowledged?=null
            try{
                setTargets(a,b)
                h.action={request->if(request.method=="HEAD")MockResponse().setResponseCode(403)else null}
                failWith("403"){receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,original)}
                assertNull(receipt);assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
                h.clearRecords()
                h.action={request->if(request.method=="PUT")MockResponse().setResponseCode(429)else null}
                failWith("429"){receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,original)}
                assertNull(receipt);assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope));assertEquals(0L,S3ContainerManager.container(a.id)!!.usedBytes)
                h.clearRecords();h.action=null
                setTargets(a.copy(capacityMb=1,usedBytes=1024*1024),b)
                AppConfig.autoSwitchS3Container=false
                failWith("full"){receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,original)}
                assertNull(receipt);assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
                h.clearRecords()
                setTargets(a,b)
                app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"webdav").commit()
                try{
                    receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,original)
                    fail("Stale backend must fail before a request")
                }catch(error:Exception){assertTrue(error.message.orEmpty().contains("目标已变化"))}
                assertNull(receipt);assertTrue(h.paths().isEmpty())
                app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"s3").commit()
                h.action={request->
                    if(request.method=="PUT")S3ContainerManager.selectContainer(scope,b.id)
                    null
                }
                failWith("changed"){receipt=S3CloudStorageBackend(scope).uploadMainBackup(objectName,original)}
                assertNull(receipt);assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName"),h.paths())
                assertArrayEquals(data,h.objects["/first-bucket/private/$objectName"])
                assertEquals(b.id,S3ContainerManager.selectedContainerId(scope))
                assertEquals(0L,S3ContainerManager.container(a.id)!!.usedBytes)
                assertArrayEquals(data,original.readBytes());assertUploadStageClean()
            }finally{original.delete()}
        }
    }

    @Test fun fixedAbsentDisabledAndBlankNeverUseDefaultOrMigrateLegacy()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","bucket-a")
            val disabled=h.container("disabled","bucket-disabled",enabled=false)
            setTargets(a,disabled)
            for(id in listOf("unknown","","disabled")) {
                val f=S3CloudStorageBackend(scope,id)
                assertFalse(f.isOk)
                failWith(if(id=="disabled")"disabled" else "not found"){f.upload(objectName,data)}
                failWith(if(id=="disabled")"disabled" else "not found"){f.check()}
                failWith(if(id=="disabled")"disabled" else "not found"){f.listFiles("")}
            }
            assertEquals(emptyList<Pair<String,String>>(),h.paths())
            assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
            // Unknown fixed id must not trigger old preference migration/write.
            val p=app.defaultSharedPreferences
            p.edit().remove(PreferKey.s3Containers).remove(PreferKey.s3ContainerSelections)
                .putString(PreferKey.s3Endpoint,h.server.url("/").toString())
                .putString(PreferKey.s3Bucket,"legacy-bucket").putString(PreferKey.s3Region,"us-east-1")
                .putString(PreferKey.s3AccessKey,"fixture-access").putString(PreferKey.s3SecretKey,"fixture-secret")
                .putString(PreferKey.s3Prefix,"legacy-prefix").putBoolean(PreferKey.s3PathStyle,true).commit()
            failWith("not found"){S3CloudStorageBackend(scope,"missing-again").check()}
            assertFalse(p.contains(PreferKey.s3Containers))
            assertTrue(h.paths().isEmpty())
            val legacy=S3CloudStorageBackend(scope,S3Container.LEGACY_DEFAULT_ID)
            assertTrue(legacy.isOk)
            legacy.check()
            assertEquals(listOf("GET" to "/legacy-bucket"),h.paths())
            assertFalse("Read-only explicit lookup/check must not migrate local settings",p.contains(PreferKey.s3Containers))
        }
    }

    @Test fun sharedOverlapAndMalformedLibraryFailBeforeAnyPrivateRequestButDisjointStillUploads()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","same-bucket",prefix="Library")
            val b=h.container("b","same-bucket",prefix="private")
            val shared=h.container("library-id","same-bucket",prefix="Library/chapters",enabled=false)
            setTargets(a,b)
            protect(shared)
            failWith("shared-library"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertTrue(h.paths().isEmpty())
            assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
            setTargets(a,b,selected=b.id)
            // Distinct prefix in same physical endpoint+bucket = valid private target.
            S3CloudStorageBackend(scope).upload(objectName,data)
            assertEquals(listOf("HEAD" to "/same-bucket/private/$objectName","PUT" to "/same-bucket/private/$objectName"),h.paths())
            assertArrayEquals(data,h.objects["/same-bucket/private/$objectName"])
            // Malformed shared config protects MAIN_BACKUP but does not disable CACHE/DEFAULT.
            app.defaultSharedPreferences.edit().putString(PreferKey.libraryS3Containers,"{not-a-list").commit()
            val before=h.paths().size
            failWith("shared-library"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertEquals(before,h.paths().size)
            S3ContainerManager.selectContainer(S3ContainerScope.CACHE,b.id)
            S3CloudStorageBackend(S3ContainerScope.CACHE).upload("books/fixture.zip",data)
            assertEquals(before+2,h.paths().size)
            assertArrayEquals(data,h.objects["/same-bucket/private/books/fixture.zip"])
        }
    }

    @Test fun genuineCapacityFallbackSkipsSharedAndPreservesExistingAuthorizedSelection()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","first-bucket",capacityMb=1,used=1024*1024)
            val c=h.container("c","shared-bucket",prefix="Library")
            val b=h.container("b","next-bucket")
            setTargets(a,c,b)
            protect(c.copy(id="shared-only",prefix="Library/chapters"))
            S3CloudStorageBackend(scope).upload(objectName,data)
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName",
                "HEAD" to "/next-bucket/private/$objectName","PUT" to "/next-bucket/private/$objectName"),h.paths())
            assertArrayEquals(data,h.objects["/next-bucket/private/$objectName"])
            assertEquals(b.id,S3ContainerManager.selectedContainerId(scope))
            assertTrue(S3ContainerManager.container(a.id)!!.isFull)
            assertEquals(data.size.toLong(),S3ContainerManager.container(b.id)!!.usedBytes)
            // Explicit fixed upload uses its sole authorized destination, never
            // changes another scope's selected container.
            S3ContainerManager.selectContainer(S3ContainerScope.CACHE,b.id)
            S3CloudStorageBackend(S3ContainerScope.CACHE,c.id).upload("books/fixture.zip",data)
            assertEquals(b.id,S3ContainerManager.selectedContainerId(S3ContainerScope.CACHE))
            assertArrayEquals(data,h.objects["/shared-bucket/Library/books/fixture.zip"])
        }
    }

    @Test fun nonCapacityHttpFailureNeverFallsBackOrChangesSelector()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","first-bucket")
            val b=h.container("b","second-bucket")
            setTargets(a,b)
            for(status in listOf(401,403,429,500)){
                h.clearRecords()
                h.action={request->if(request.method=="HEAD")MockResponse().setResponseCode(status)else null}
                failWith(status.toString()){S3CloudStorageBackend(scope).upload(objectName,data)}
                assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
                assertEquals(0L,S3ContainerManager.container(b.id)!!.usedBytes)
                h.clearRecords()
                h.action={request->if(request.method=="PUT")MockResponse().setResponseCode(status).setBody("synthetic echo fixture-secret")else null}
                failWith(status.toString()){S3CloudStorageBackend(scope).upload(objectName,data)}
                assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName"),h.paths())
                assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
            }
            h.clearRecords()
            h.action=null
            // Actual capacity failure when existing user setting disables autoSwitch.
            setTargets(a.copy(capacityMb=1,usedBytes=1024*1024),b)
            AppConfig.autoSwitchS3Container=false
            failWith("full"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
            assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
        }
    }

    @Test fun privateDerivedClientRemovesBothActualCronetInterceptorsAndInheritsTransport() {
        Harness().use { h ->
            val base=OkHttpClient.Builder()
                .addInterceptor(CronetInterceptor(CookieJar.NO_COOKIES))
                .addInterceptor(CronetCoroutineInterceptor(CookieJar.NO_COOKIES))
                .followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(true)
                .build()
            val isolated=privateBackupS3Client(base)
            assertTrue(base.interceptors.any{it is CronetInterceptor})
            assertTrue(base.interceptors.any{it is CronetCoroutineInterceptor})
            assertTrue("Private signed request cannot invoke either Cronet interceptor",
                isolated.interceptors.none{it is CronetInterceptor||it is CronetCoroutineInterceptor})
            assertFalse(isolated.followRedirects)
            assertFalse(isolated.followSslRedirects)
            assertFalse(isolated.retryOnConnectionFailure)
            assertSame(base.dns,isolated.dns)
            assertSame(base.proxy,isolated.proxy)
            assertSame(base.connectionPool,isolated.connectionPool)
            assertSame(base.dispatcher,isolated.dispatcher)
            assertSame(base.sslSocketFactory,isolated.sslSocketFactory)
            assertSame(base.hostnameVerifier,isolated.hostnameVerifier)
            val cfg=h.container("a","first-bucket").toConfig()
            val url=h.server.url("/first-bucket/private/$objectName")
            val request=Request.Builder().url(url).head()
            S3Signer.sign(request,cfg,"HEAD",url,S3Signer.sha256Hex(ByteArray(0)))
            isolated.newCall(request.build()).execute().use{ assertEquals(404,it.code) }
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
        }
    }

    @Test fun privateSignedHeadAndPutNeverForwardRedirectsToAnotherLoopbackEndpoint()=runBlocking {
        Harness().use { h -> Harness().use { other ->
            val a=h.container("a","first-bucket")
            val b=h.container("b","second-bucket")
            setTargets(a,b)
            for(status in listOf(301,307,308)) {
                for(method in listOf("HEAD","PUT")) {
                    h.clearRecords()
                    h.action={request->
                        if(request.method==method) MockResponse().setResponseCode(status)
                            .setHeader("Location",other.server.url("/capture").toString())
                        else null
                    }
                    failWith("redirect refused"){S3CloudStorageBackend(scope).upload(objectName,data)}
                    val expected=if(method=="HEAD")listOf("HEAD" to "/first-bucket/private/$objectName")
                        else listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName")
                    assertEquals(expected,h.paths())
                    assertEquals("No forwarded signed request or private byte",0,other.server.requestCount)
                    assertTrue(other.objects.isEmpty())
                    assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
                }
            }
            h.clearRecords();h.action=null
            S3CloudStorageBackend(scope).upload(objectName,data)
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName"),h.paths())
            assertArrayEquals(data,h.objects["/first-bucket/private/$objectName"])
            assertEquals(0,other.server.requestCount)
        } }
    }

    @Test fun changedSelectionOrCredentialsDuringRealRequestStopsAndCannotOverwriteNewChoice()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","first-bucket")
            val b=h.container("b","second-bucket")
            setTargets(a,b)
            h.action={request->
                if(request.method=="HEAD") S3ContainerManager.selectContainer(scope,b.id)
                null
            }
            failWith("changed"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
            assertEquals(b.id,S3ContainerManager.selectedContainerId(scope))
            h.clearRecords()
            setTargets(a,b)
            h.action={request->
                if(request.method=="HEAD") S3ContainerManager.updateContainer(a.copy(secretKey="new-fixture-secret"))
                null
            }
            failWith("changed"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
            assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
            h.clearRecords()
            setTargets(a,b)
            h.action={request->
                if(request.method=="PUT") S3ContainerManager.selectContainer(scope,b.id)
                null
            }
            failWith("changed"){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName","PUT" to "/first-bucket/private/$objectName"),h.paths())
            // Remote may already have accepted these genuine bytes; don't claim rollback.
            assertArrayEquals(data,h.objects["/first-bucket/private/$objectName"])
            assertEquals(b.id,S3ContainerManager.selectedContainerId(scope))
            assertEquals(0L,S3ContainerManager.container(a.id)!!.usedBytes)
        }
    }

    @Test fun cancellingActualInFlightHeadNeverQueuesPutOrFallback()=runBlocking {
        Harness().use { h ->
            val a=h.container("a","first-bucket")
            val b=h.container("b","second-bucket")
            setTargets(a,b)
            val arrived=CountDownLatch(1)
            h.action={request->
                if(request.method=="HEAD") {
                    arrived.countDown()
                    MockResponse().setResponseCode(404).setHeadersDelay(2,TimeUnit.SECONDS)
                } else null
            }
            val job=async(Dispatchers.IO){S3CloudStorageBackend(scope).upload(objectName,data)}
            assertTrue(withContext(Dispatchers.IO){arrived.await(8,TimeUnit.SECONDS)})
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            assertEquals(listOf("HEAD" to "/first-bucket/private/$objectName"),h.paths())
            assertTrue(h.objects.isEmpty())
            assertEquals(a.id,S3ContainerManager.selectedContainerId(scope))
        }
    }
}
