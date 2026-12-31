package io.legado.app.lib.cloud

import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.VerifiedBackupPublication
import android.net.Uri
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.exception.NoStackTraceException
import io.legado.app.lib.webdav.Authorization
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.lib.webdav.WebDav
import io.legado.app.lib.webdav.WebDavException
import io.legado.app.model.remote.RemoteBookWebDav
import io.legado.app.utils.toastOnUi
import io.legado.app.help.http.syncHttpClient
import io.legado.app.help.storage.BackupArchivePolicy
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody
import okio.BufferedSink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.init.appCtx
import java.io.File
import kotlin.system.measureTimeMillis

private typealias WebDavConfig=DefaultWebDavAuthority.Snapshot

class WebDavCloudStorageBackend : CloudStorageBackend {

    private data class ConfiguredWebDav(
        val config: WebDavConfig,
        val authorization: Authorization,
        val rootReady: Boolean = false
    )

    private val defaultWebDavUrl = "https://dav.jianguoyun.com/dav/"
    private val configMutex = Mutex()
    @Volatile
    private var configuredWebDav: ConfiguredWebDav? = null
    val defaultBookWebDav: RemoteBookWebDav?
        get() = latestConfigOrNull()?.let{snapshot->
            // Constructing a default remote-book handle is a local operation.
            RemoteBookWebDav(snapshot.rootUrl+"books/",Authorization.fromDefault(snapshot),prepareRoot=false)
        }

    override val isOk:Boolean get()=latestConfigOrNull()!=null
    override val isJianGuoYun:Boolean get()=
        DefaultWebDavAuthority.currentRoot()?.toString()?.startsWith(defaultWebDavUrl,true)==true

    private fun latestConfigOrNull():WebDavConfig?=DefaultWebDavAuthority.current()

    /** Reading-progress-only session. Capture once; never use ensureConfigured,
     * because it can select a different account and initialize unrelated roots. */
    internal fun captureDefaultProgressTransport(authorityGuard: () -> Unit): DefaultProgressTransport {
        authorityGuard()
        val captured = latestConfigOrNull() ?: throw DefaultProgressRevokedException()
        if (!captured.root.isHttps) return UnsupportedWebDavProgressTransport
        val auth = Authorization.fromDefault(captured)
        fun verify() {
            authorityGuard()
            if (!captured.isCurrent()) throw DefaultProgressRevokedException()
        }
        verify()
        return WebDavDefaultProgressTransport(
            captured.root, auth.data, ::verify, captured::requireRequest,
            webDavDefaultProgressExecutor(),
        )
    }

    override suspend fun upConfig() {
        // Preference listeners must not trigger authentication, MKCOL or live
        // connection tests. Invalidate cached initialized authority only.
        val current=latestConfigOrNull()
        if(configuredWebDav?.config!=current)configuredWebDav=null
    }

    override suspend fun check() {
        val webDav=ensureConfigured(prepareRoot=false,checkAuth=false)
        checkAuthorization(webDav.config,webDav.authorization)
    }

    private suspend fun checkAuthorization(config:WebDavConfig,auth:Authorization){
        config.requireCurrent()
        if(!WebDav(config.rootUrl,auth).check()){
            if(DefaultWebDavAuthority.clearPasswordIfCurrent(config))
                appCtx.toastOnUi(R.string.webdav_application_authorization_error)
            throw WebDavException(appCtx.getString(R.string.webdav_application_authorization_error))
        }
        config.requireCurrent()
    }

    private suspend fun makeRootDirs(rootUrl: String, auth: Authorization) {
        val elapsed = measureTimeMillis {
            listOf("", "bookProgress/", "books/", "background/", "themes/", "navigationBars/", "topBars/", "coverCollections/", "bubbles/")
                .forEach {
                    kotlin.check(WebDav(rootUrl + it,auth).makeAsDir()){"WebDAV directory preparation failed"}
                    auth.defaultAuthority?.requireCurrent()
                }
        }
        AppLog.put("WebDAV目录初始化完成: ${elapsed}ms")
    }

    override suspend fun makeDir(path: String): Boolean {
        val webDav = ensureConfigured(prepareRoot = false)
        return WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).makeAsDir()
    }

    override suspend fun listFiles(path: String): List<CloudStorageFile> {
        val webDav = ensureConfigured(prepareRoot = false)
        var files = emptyList<CloudStorageFile>()
        val elapsed = measureTimeMillis {
            files = WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).listFiles().map {
                CloudStorageFile(
                    path = it.path,
                    displayName = it.displayName,
                    size = it.size,
                    lastModify = it.lastModify,
                    isDir = it.isDir
                )
            }
        }
        AppLog.put("WebDAV列出目录完成: path=$path, count=${files.size}, ${elapsed}ms")
        return files
    }

    /** Private restore listing pins the encoded href and configured origin. */
    internal suspend fun listPrivateBackupEntries(): List<CloudBackupEntry> =
        listPrivateBackupEntries(latestConfigOrNull() ?: throw NoStackTraceException("WebDAV not configured"))

    private suspend fun listPrivateBackupEntries(
        captured: WebDavConfig, offlineFixture:WebDavConfig?=null, onObservedCount: (Int) -> Unit = {}
    ): List<CloudBackupEntry> {
        val backendSetting = appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType, null)
        val root = captured.rootUrl.replace("davs://", "https://").replace("dav://", "http://").toHttpUrl()
        require(root.username.isEmpty() && root.password.isEmpty() && root.query == null &&
            root.fragment == null && root.encodedPath.endsWith('/')) { "WebDAV 备份地址无效" }
        val rootSegments = root.pathSegments.dropLast(1)
        require(rootSegments.none { it.contains('/') || it.contains('\\') }) { "WebDAV 备份目录无效" }
        val authorization = Authorization(captured.account, captured.password)
        fun verify() {
            offlineFixture?.let{
                require(it==captured)
                OfflinePrivateDavFixture.requireCurrent(it)
            }
            require(latestConfigOrNull() == captured &&
                backendSetting == appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType, null)) {
                "云备份目标已变化，请重新选择"
            }
        }
        val request = Request.Builder().url(root).header(authorization.name, authorization.data)
            .header("Depth", "1")
            .method("PROPFIND", """<propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/><getlastmodified/><getetag/></prop></propfind>"""
                .toRequestBody("application/xml".toMediaType())).build()
        val client = privateBackupS3Client(syncHttpClient)
        val listing = consumePrivateBackupResponse(client.newCall(request), ::verify) {
            checkPrivateBackupStatus(it, 207)
            it.readBoundedBackupListing()
        }
        val document = Jsoup.parse(listing, Parser.xmlParser())
        require(document.davElements("multistatus").size == 1) { "WebDAV 目录响应无效" }
        val result = mutableListOf<CloudBackupEntry>()
        val responses = document.davElements("response")
        onObservedCount(responses.size)
        for (item in responses) {
            val href = item.davElements("href").singleOrNull()?.wholeText()
                ?: throw NoStackTraceException("WebDAV 目录地址无效")
            val url = root.resolve(href) ?: throw NoStackTraceException("WebDAV 目录地址无效")
            require(url.scheme == root.scheme && url.host == root.host && url.port == root.port &&
                url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
                "WebDAV 目录返回外部地址"
            }
            if (url == root || url.encodedPath.trimEnd('/') == root.encodedPath.trimEnd('/')) continue
            val parts = url.pathSegments
            require(parts.take(rootSegments.size) == rootSegments) { "WebDAV 目录返回越界地址" }
            val child = parts.drop(rootSegments.size)
            if (child.size == 2 && child.last().isEmpty()) continue
            require(child.size == 1) { "WebDAV 目录返回非直接子项" }
            val relative = child.single()
            val purpose=backupPurposeForName(relative) ?: continue
            require(relative.isNotEmpty() && !relative.contains('/') && !relative.contains('\\') &&
                relative.none { it < ' ' || it == '\u007f' }) { "WebDAV 备份对象路径无效" }
            val properties = item.davElements("propstat").filter { stat ->
                stat.davElements("status").firstOrNull()?.text()?.split(' ')?.getOrNull(1) == "200"
            }.flatMap { it.davElements("prop") }
            if (properties.any { it.davElements("collection").isNotEmpty() }) continue
            val size = properties.asSequence().flatMap { it.davElements("getcontentlength").asSequence() }
                .firstOrNull()?.text()?.toLongOrNull()?.takeIf { it > 0 }
                ?: throw NoStackTraceException("WebDAV 备份对象大小无效")
            val eTag = properties.asSequence().flatMap { it.davElements("getetag").asSequence() }
                .firstOrNull()?.text()?.takeIf { it.isNotBlank() }
            val time = backupHttpTime(properties.asSequence().flatMap { it.davElements("getlastmodified").asSequence() }
                .firstOrNull()?.text()) ?: 0L
            verify()
            result += CloudBackupEntry(CloudStorageType.WEBDAV, null, url.encodedPath,
                relative, size, time, eTag, null, "WebDAV",purpose) { destination ->
                val context = currentCoroutineContext()
                fun guard() { context.ensureActive(); verify() }
                guard()
                val get = Request.Builder().url(url).header(authorization.name, authorization.data)
                    .header("Accept-Encoding", "identity").apply {
                        eTag?.takeUnless { it.startsWith("W/") }?.let { header("If-Match", it) }
                    }.get().build()
                consumePrivateBackupResponse(client.newCall(get), ::guard) {
                    copyPrivateBackupResponse(it, destination, size, eTag, time, null, ::guard)
                }
            }
            require(result.size <= 100_000) { "WebDAV 备份目录过大" }
        }
        require(result.map { it.objectPath }.distinct().size == result.size) { "WebDAV 备份目录有重复对象" }
        verify()
        return result
    }

    internal suspend fun scanPrivateBackupTarget(offlineFixture:DefaultWebDavAuthority.Snapshot?=null): CloudBackupTargetOutcome {
        val captured = latestConfigOrNull()
            ?: return CloudBackupTargetOutcome.Unverifiable("WebDAV",CloudBackupScanFailure.NOT_CONFIGURED)
        val backendSetting = appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType,null)
        fun guard() {
            offlineFixture?.let{
                require(it==captured)
                OfflinePrivateDavFixture.requireCurrent(it)
            }
            require(latestConfigOrNull() == captured &&
                backendSetting == appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType,null)) {
                "云备份目标已变化，请重新选择"
            }
        }
        var observedCount = 0
        val entries = try { guard();listPrivateBackupEntries(captured,offlineFixture) { observedCount = it } } catch(error:Exception) {
            currentCoroutineContext().ensureActive()
            guard()
            return CloudBackupTargetOutcome.Failed("WebDAV",backupScanFailure(error))
        }
        guard()
        // Existing Jianguoyun UI warns directories above its supported count.
        // A capped server may also return exactly the cap; do not assert latest.
        return if (captured.rootUrl.startsWith(defaultWebDavUrl,true) && observedCount >= 700)
            CloudBackupTargetOutcome.Unverifiable("WebDAV",CloudBackupScanFailure.POSSIBLY_TRUNCATED,entries)
        else CloudBackupTargetOutcome.Listed("WebDAV",entries)
    }

    private fun Element.davElements(localName: String): List<Element> =
        getAllElements().filter { element ->
            val tag = element.tagName()
            if (tag.substringAfter(':') != localName) false
            else {
                val prefix = tag.substringBefore(':', "")
                val attribute = if (prefix.isEmpty()) "xmlns" else "xmlns:$prefix"
                generateSequence(element) { it.parent() }
                    .firstOrNull { it.hasAttr(attribute) }?.attr(attribute) == "DAV:"
            }
        }

    private data class PrivateUploadConfig(
        val baseUrl: String,
        val directory: String,
        val account: String,
        val password: String,
        val backendSetting: String?,
        val authority:DefaultWebDavAuthority.Snapshot
    ) {
        override fun toString() = "PrivateWebDavUploadConfig"
    }

    /** Typed reads only: the ordinary getPrefString helper may rewrite an
     * invalid preference type, and ordinary checkAuthorization removes passwords. */
    private fun privateUploadConfig(): PrivateUploadConfig {
        val prefs = appCtx.defaultSharedPreferences.all
        return try {
            fun read(key:String,default:String?=null):String?=
                if(prefs.containsKey(key))prefs[key] as String else default
            val base = read(PreferKey.webDavUrl)?.trim().orEmpty().ifBlank { defaultWebDavUrl }
            val directory = read(PreferKey.webDavDir,"legado")?.trim().orEmpty()
            val account = read(PreferKey.webDavAccount)?.trim().orEmpty()
            val password = read(PreferKey.webDavPassword).orEmpty()
            require(account.isNotBlank() && password.isNotBlank()) { "WebDAV 备份未配置" }
            val authority=DefaultWebDavAuthority.current()?:throw NoStackTraceException("WebDAV 备份配置无效")
            require(authority.account==account&&authority.password==password&&
                appCtx.defaultSharedPreferences.all.let{live->
                    listOf(PreferKey.webDavUrl,PreferKey.webDavDir,PreferKey.webDavAccount,PreferKey.webDavPassword,
                        PreferKey.cloudStorageType).all{live[it]==prefs[it]}
                }){
                "云备份目标已变化，请重新选择"
            }
            PrivateUploadConfig(base,directory,account,password,read(PreferKey.cloudStorageType),authority)
        } catch (error: ClassCastException) {
            throw NoStackTraceException("WebDAV 备份配置无效")
        }
    }

    private fun privateUploadDirectory(raw: String): HttpUrl {
        val normalized = raw.replace("davs://","https://").replace("dav://","http://")
        val withSlash = if (normalized.endsWith('/')) normalized else "$normalized/"
        // HttpUrl normalizes dot segments; refuse a raw ambiguous address
        // rather than silently choosing a different directory.
        val rawSegments = withSlash.substringAfter("://","").substringAfter('/',"").split('/')
        require(rawSegments.none { segment ->
            val dot = segment.replace(Regex("%2e",RegexOption.IGNORE_CASE),".")
            dot == "." || dot == ".." || segment.contains('\\') ||
                Regex("%2f|%5c",RegexOption.IGNORE_CASE).containsMatchIn(segment)
        }) { "WebDAV 备份目录无效" }
        val url = runCatching { withSlash.toHttpUrl() }.getOrNull()
            ?: throw NoStackTraceException("WebDAV 备份地址无效")
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
            url.fragment == null && url.encodedPath.endsWith('/') &&
            url.pathSegments.dropLast(1).none { it.isEmpty() || it.contains('/') || it.contains('\\') ||
                it.any { character -> character < ' ' || character == '\u007f' } }) { "WebDAV 备份地址无效" }
        return url
    }

    private fun samePrivateOrigin(a: HttpUrl,b: HttpUrl) =
        a.scheme == b.scheme && a.host == b.host && a.port == b.port &&
            b.username.isEmpty() && b.password.isEmpty() && b.query == null && b.fragment == null

    private fun verifyPrivateCollection(url: HttpUrl, xml: String) {
        val document = Jsoup.parse(xml,Parser.xmlParser())
        require(document.davElements("multistatus").size == 1) { "WebDAV 目录响应无效" }
        val item = document.davElements("response").singleOrNull()
            ?: throw NoStackTraceException("WebDAV 目录响应无效")
        val href = item.davElements("href").singleOrNull()?.wholeText()
            ?: throw NoStackTraceException("WebDAV 目录地址无效")
        val actual = url.resolve(href) ?: throw NoStackTraceException("WebDAV 目录地址无效")
        require(samePrivateOrigin(url,actual) && actual.encodedPath.trimEnd('/') == url.encodedPath.trimEnd('/')) {
            "WebDAV 目录响应与备份目标不一致"
        }
        require(item.davElements("propstat").any { stat ->
            stat.davElements("status").firstOrNull()?.text()?.split(' ')?.getOrNull(1) == "200" &&
                stat.davElements("prop").any { prop ->
                    prop.davElements("resourcetype").any { it.davElements("collection").isNotEmpty() }
                }
        }) { "WebDAV 备份目录不是有效集合" }
    }

    /** Only the main backup upload uses this path, including an explicitly
     * selected fallback from S3. Ordinary DAV cache/assets/uploads stay intact. */
    internal suspend fun uploadPrivateMainBackup(
        fileName: String, file: File, expectedBackend: CloudStorageType,
        offlineFixture:DefaultWebDavAuthority.Snapshot?=null
    ): CloudBackupUploadReceipt.WebDavAcknowledged =
        uploadPrivateArchive(fileName,file,expectedBackend,null,offlineFixture)

    internal suspend fun uploadPrivateBasicBackup(
        fileName:String,file:File,expectedBackend:CloudStorageType,proof:VerifiedBackupPublication.Proof
    ):CloudBackupUploadReceipt.WebDavAcknowledged =
        uploadPrivateArchive(fileName,file,expectedBackend,proof)

    private suspend fun uploadPrivateArchive(
        fileName:String,file:File,expectedBackend:CloudStorageType,basicProof:VerifiedBackupPublication.Proof?,
        offlineFixture:DefaultWebDavAuthority.Snapshot?=null
    ):CloudBackupUploadReceipt.WebDavAcknowledged = withContext(IO) {
        require((if(basicProof==null) isBackupZipName(fileName) else isBasicBackupZipName(fileName)) &&
            fileName.none { it < ' ' || it == '\u007f' }) { "WebDAV 备份文件名无效" }
        if(basicProof!=null) require(file.isFile && file.length()==basicProof.bytes && basicProof.bytes>0) { "基础备份文件已变化" }
        val auto=currentCoroutineContext()[io.legado.app.help.storage.AutomaticBackupIntent]
        auto?.requireCurrent(appCtx)
        val captured = privateUploadConfig()
        auto?.requireCurrent(appCtx)
        fun note(point:OfflineDavTracePoint,first:Long?=null,second:Long?=null,error:Throwable?=null){
            offlineFixture?.let{runCatching{OfflinePrivateDavFixture.note(it,point,first,second,error)}}
        }
        offlineFixture?.let{
            require(it==captured.authority&&expectedBackend==CloudStorageType.WEBDAV&&basicProof==null)
            OfflinePrivateDavFixture.requireCurrent(it)
        }
        require(CloudStorageType.from(captured.backendSetting) == expectedBackend) { "云备份目标已变化，请重新选择" }
        val base = privateUploadDirectory(captured.baseUrl)
        val root = if (captured.directory.isEmpty()) base else
            privateUploadDirectory(base.toString()+captured.directory)
        require(root==captured.authority.root) { "云备份目标已变化，请重新选择" }
        val baseSegments = base.pathSegments.dropLast(1)
        val rootSegments = root.pathSegments.dropLast(1)
        require(samePrivateOrigin(base,root) && rootSegments.take(baseSegments.size)==baseSegments) {
            "WebDAV 备份目录超出已配置根目录"
        }
        val context = currentCoroutineContext()
        fun guard() {
            context.ensureActive()
            auto?.requireCurrent(appCtx)
            offlineFixture?.let{OfflinePrivateDavFixture.requireCurrent(it)}
            require(privateUploadConfig()==captured) { "云备份目标已变化，请重新选择" }
        }
        val auth = Authorization(captured.account,captured.password)
        val client = privateBackupS3Client(syncHttpClient)
        fun request(url: HttpUrl): Request.Builder {
            guard()
            require(samePrivateOrigin(base,url)) { "WebDAV 备份请求目标无效" }
            if(offlineFixture!=null)require(url==root||url==root.newBuilder().addPathSegment(fileName).build())
            return Request.Builder().url(url).header(auth.name,auth.data)
                .header("Accept-Encoding","identity")
        }
        suspend fun <T> consume(request:Request, block:(okhttp3.Response)->T):T = try {
            consumePrivateBackupResponse(client.newCall(request),::guard,block)
        } catch(error:Exception) {
            guard()
            throw error
        }
        suspend fun existsDirectory(url: HttpUrl): Boolean {
            val find = request(url).header("Depth","0").method("PROPFIND",
                """<propfind xmlns="DAV:"><prop><resourcetype/></prop></propfind>"""
                    .toRequestBody("application/xml".toMediaType())).build()
            return consume(find) { response ->
                when(response.code) {
                    404 -> false
                    207 -> {
                        note(OfflineDavTracePoint.ROOT_HTTP_STATUS,response.code.toLong(),response.body.contentLength())
                        val listing=response.readBoundedBackupListing(1024L*1024)
                        note(OfflineDavTracePoint.ROOT_BODY_READ,listing.length.toLong())
                        verifyPrivateCollection(url,listing)
                        note(OfflineDavTracePoint.ROOT_COLLECTION_ACCEPTED)
                        true
                    }
                    else -> throw PrivateBackupHttpException(response.code)
                }
            }
        }
        suspend fun createDirectory(url: HttpUrl) {
            consume(request(url).method("MKCOL",null).build()) {
                if(it.code!=201 && it.code!=405) throw PrivateBackupHttpException(it.code)
            }
            // 405 can mean it appeared concurrently; even 201 must resolve
            // to the exact configured collection before any private PUT.
            require(existsDirectory(url)) { "WebDAV 备份目录创建后无法确认" }
        }
        guard()
        val policy=BackupArchivePolicy()
        require(file.isFile && file.length() in 1..policy.maxArchiveBytes) { "WebDAV 备份文件大小无效" }
        val size=file.length()
        val modified=file.lastModified()
        if(offlineFixture!=null)note(OfflineDavTracePoint.FILE_READY,size,policy.reservedFreeBytes)
        // Authorization/actual collection probe first; no directory mutation
        // or private data upload if it fails or the local source cannot seal.
        note(OfflineDavTracePoint.ROOT_PROBE_BEGIN)
        val rootExists=try{existsDirectory(root)}
            catch(error:Exception){note(OfflineDavTracePoint.ROOT_PROBE_FAILED,error=error);throw error}
        note(OfflineDavTracePoint.ROOT_PROBE_END,if(rootExists)1L else 0L)
        require(file.isFile && file.length()==size && file.lastModified()==modified) { "WebDAV 备份文件已变化" }
        val stageDirectory=File(appCtx.cacheDir,"webdav-main-upload-stage")
        if(offlineFixture!=null)note(OfflineDavTracePoint.STAGE_PAYLOAD_BEGIN,size,appCtx.cacheDir.usableSpace)
        val prepared=try{S3PreparedPayload.fromStream(size,stageDirectory,
            policy.reservedFreeBytes,policy.maxArchiveBytes,::guard) { file.inputStream() }}
        catch(error:Exception){
            if(offlineFixture!=null)note(OfflineDavTracePoint.STAGE_PAYLOAD_FAILED,size,appCtx.cacheDir.usableSpace,error)
            throw error
        }
        prepared.use { payload ->
            if(offlineFixture!=null)note(OfflineDavTracePoint.STAGE_PAYLOAD_COMPLETE,payload.size,stageDirectory.usableSpace)
            require(file.isFile && file.length()==size && file.lastModified()==modified) { "WebDAV 备份文件已变化" }
            if(basicProof!=null) {
                require(payload.size==basicProof.bytes && payload.digest==basicProof.sha256) { "基础备份文件已变化" }
                payload.validateStagedFile { CompatibleProtectedBackupZip.openBasic(it) }
                guard()
            }
            if(!rootExists) {
                if(root==base) createDirectory(base)
                else {
                    if(!existsDirectory(base)) createDirectory(base)
                    var parent=base
                    for(segment in root.encodedPathSegments.dropLast(1).drop(baseSegments.size)) {
                        parent=parent.newBuilder().addEncodedPathSegment(segment).addPathSegment("").build()
                        require(parent.encodedPathSegments.dropLast(1)==
                            root.encodedPathSegments.dropLast(1).take(parent.encodedPathSegments.size-1)) { "WebDAV 备份目录超出已配置路径" }
                        if(!existsDirectory(parent)) createDirectory(parent)
                    }
                    require(parent==root) { "WebDAV 备份目录已变化" }
                }
            }
            val objectUrl=root.newBuilder().addPathSegment(fileName).build()
            if(basicProof!=null) consume(request(objectUrl).head().build()) {
                if(it.isSuccessful) throw NoStackTraceException("基础备份对象已存在，未覆盖")
                if(it.code!=404) throw PrivateBackupHttpException(it.code)
            }
            val body=object:RequestBody() {
                override fun contentType()=CloudStorageBackend.DEFAULT_CONTENT_TYPE.toMediaType()
                override fun contentLength()=payload.size
                override fun writeTo(sink:BufferedSink) {
                    note(OfflineDavTracePoint.PUT_BODY_BEGIN,payload.size)
                    try{payload.writeTo(sink.outputStream(),::guard)}
                    catch(error:Exception){note(OfflineDavTracePoint.PUT_BODY_FAILED,error=error);throw error}
                    note(OfflineDavTracePoint.PUT_BODY_COMPLETE,payload.size)
                }
            }
            note(OfflineDavTracePoint.PUT_PREPARE)
            val put=try{request(objectUrl).apply { if(basicProof!=null) header("If-None-Match","*") }.put(body).build()}
                catch(error:Exception){note(OfflineDavTracePoint.PUT_PREPARE_FAILED,error=error);throw error}
            note(OfflineDavTracePoint.PUT_BUILT)
            val receipt=try{consume(put) {
                note(OfflineDavTracePoint.PUT_HTTP_STATUS,it.code.toLong())
                if(it.code !in setOf(200,201,204)) throw PrivateBackupHttpException(it.code)
                CloudBackupUploadReceipt.WebDavAcknowledged(fileName,payload.size,payload.digest,it.code,it.header("ETag"),
                    if(basicProof==null) CloudBackupPurpose.FULL else CloudBackupPurpose.BASIC)
            }}catch(error:Exception){note(OfflineDavTracePoint.PUT_FAILED,error=error);throw error}
            guard()
            note(OfflineDavTracePoint.PUT_ACK,payload.size)
            receipt
        }
    }

    override suspend fun exists(path: String): Boolean {
        val webDav = ensureConfigured(prepareRoot = false)
        return WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).exists()
    }

    override suspend fun upload(path: String, localPath: String, contentType: String) {
        val webDav = ensureConfigured()
        WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).upload(localPath, contentType)
    }

    override suspend fun upload(path: String, file: File, contentType: String) {
        val webDav = ensureConfigured()
        WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).upload(file, contentType)
    }

    override suspend fun upload(path: String, byteArray: ByteArray, contentType: String) {
        val webDav = ensureConfigured()
        WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).upload(byteArray, contentType)
    }

    override suspend fun upload(path: String, uri: Uri, contentType: String) {
        val webDav = ensureConfigured()
        WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).upload(uri, contentType)
    }

    override suspend fun download(path: String): ByteArray {
        val webDav = ensureConfigured(prepareRoot = false)
        return WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).download()
    }

    override suspend fun downloadTo(path: String, file: File, replaceExisting: Boolean) {
        file.parentFile?.mkdirs()
        val webDav = ensureConfigured(prepareRoot = false)
        WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).downloadTo(file.absolutePath, replaceExisting)
    }

    override suspend fun delete(path: String): Boolean {
        val webDav = ensureConfigured(prepareRoot = false)
        return WebDav(resolve(webDav.config.rootUrl, path), webDav.authorization).delete()
    }

    private fun resolve(rootUrl: String, path: String): String {
        return rootUrl + path.trimStart('/')
    }

    private suspend fun ensureConfigured(
        prepareRoot:Boolean=true,
        checkAuth:Boolean=true
    ):ConfiguredWebDav {
        val current=latestConfigOrNull()?:throw NoStackTraceException("WebDAV not configured")
        configuredWebDav?.takeIf{it.config==current&&(!prepareRoot||it.rootReady)}?.let{return it}
        return configMutex.withLock{
            // Never adopt a different account mid-operation just because the
            // user edited settings while this coroutine waited for preparation.
            current.requireCurrent()
            configuredWebDav?.takeIf{it.config==current&&(!prepareRoot||it.rootReady)}?.let{return@withLock it}
            val auth=Authorization.fromDefault(current)
            if(checkAuth&&configuredWebDav?.config!=current)checkAuthorization(current,auth)
            val base=ConfiguredWebDav(current,auth,
                rootReady=configuredWebDav?.takeIf{it.config==current}?.rootReady==true)
            val configured=if(prepareRoot&&!base.rootReady){
                makeRootDirs(current.rootUrl,auth)
                current.requireCurrent()
                base.copy(rootReady=true)
            }else base
            current.requireCurrent()
            configuredWebDav=configured
            configured
        }
    }
}
