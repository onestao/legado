package io.legado.app.lib.cloud

import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.VerifiedBackupPublication
import android.net.Uri
import android.content.SharedPreferences
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.utils.defaultSharedPreferences
import splitties.init.appCtx
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.syncHttpClient as okHttpClient
import io.legado.app.help.http.dns.withoutCronet
import io.legado.app.help.http.text
import io.legado.app.utils.inputStream
import io.legado.app.help.storage.BackupArchivePolicy
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.Call
import okhttp3.Callback
import kotlin.coroutines.resumeWithException
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.MediaType
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.FileOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Only the private backup write client needs this narrowly stricter routing
 * policy. Existing TLS/DNS/proxy/dispatcher/pool are inherited unchanged. Cronet
 * redirect handling reads global client flags and may retry via OkHttp, so it
 * cannot enforce this per-request destination boundary.
 */
internal fun privateBackupS3Client(base: OkHttpClient): OkHttpClient =
    base.newBuilder().withoutCronet().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()

class S3CloudStorageBackend(
    private val scope: S3ContainerScope = S3ContainerScope.DEFAULT,
    private val fixedContainerId: String? = null
) : CloudStorageBackend {

    private val uploadMutex = Mutex()
    // Inherit transport security and connection infrastructure. A signed private
    // backup must never follow a redirect (including 307/308 with a body) or
    // invisibly resend after a connection failure/config change.
    private val privateBackupClient by lazy {
        privateBackupS3Client(okHttpClient)
    }

    /** Captured DEFAULT-only progress transport, not used by ordinary APIs. */
    internal fun defaultProgressTransport(captured: S3Container, authorityGuard: () -> Unit): DefaultProgressTransport {
        require(scope == S3ContainerScope.DEFAULT && (fixedContainerId == null || fixedContainerId == captured.id))
        require(captured.enabled)
        captured.requireValid()
        val config = captured.toConfig()
        fun verify() {
            authorityGuard()
            if (!CloudTargetPolicy.sameRoute(captured, S3ContainerManager.fixedContainerForOperation(captured.id)))
                throw DefaultProgressRevokedException()
        }
        verify()
        if (CloudTargetPolicy.target(config)?.scheme != "https") return unsupportedDefaultProgressTransport()
        // Default platform TLS/hostname verification; do not inherit the legacy
        // shared unsafe TLS client, cookies, Cronet, or application interceptors.
        return createS3DefaultProgressTransport(OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build(),
            config, ::verify, { !captured.hasCapacityLimit && !captured.isFull })
    }

    // Resolve once per operation; an old backend instance may outlive a user's
    // config change. A fixed ID never resolves to an implicit scope selection.
    private class Route(val container: S3Container, val fixedId: String?)

    private fun resolveContainer(fixedId: String?): S3Container? =
        if (fixedId != null) S3ContainerManager.fixedContainerForOperation(fixedId)
        else S3ContainerManager.selectedContainer(scope)

    private fun route(fixedId: String? = fixedContainerId): Route {
        val container = resolveContainer(fixedId)
            ?: throw NoStackTraceException(if (fixedId != null) "Requested S3 container not found" else "S3 not configured")
        if (!container.enabled) throw NoStackTraceException("Requested S3 container disabled")
        container.requireValid()
        return Route(container, fixedId)
    }

    private fun verifyRoute(route: Route) {
        if (!CloudTargetPolicy.sameRoute(route.container, resolveContainer(route.fixedId)))
            throw NoStackTraceException("S3 storage configuration or selection changed; operation stopped")
    }

    override val isOk: Boolean
        get() = runCatching { route(); true }.getOrDefault(false)

    override suspend fun upConfig() {
        // No missing fixed ID may cause a default/legacy configuration write.
        if (fixedContainerId != null) route()
        else resolveContainer(null)
    }

    override suspend fun check() {
        val target = route()
        val context = currentCoroutineContext()
        context.ensureActive()
        verifyRoute(target)
        request("GET", "", target.container.toConfig(), listBucket = true).use { checkResult(it) }
        context.ensureActive()
        verifyRoute(target)
    }

    override suspend fun makeDir(path: String): Boolean {
        if (fixedContainerId != null) route()
        return true
    }

    override suspend fun listFiles(path: String): List<CloudStorageFile> =
        listFilesForRoute(route(), path)

    override suspend fun exists(path: String): Boolean {
        val target = route()
        val context = currentCoroutineContext()
        context.ensureActive()
        verifyRoute(target)
        val found = try {
            request("HEAD", path, target.container.toConfig()).use {
                when {
                    it.isSuccessful -> true
                    it.code == 404 -> false
                    // Keep the ordinary legacy existence probe's convention;
                    // an explicitly fixed or private backup route cannot turn
                    // permission failures into an apparently absent object.
                    target.fixedId == null && scope != S3ContainerScope.MAIN_BACKUP -> false
                    else -> { checkResult(it); false }
                }
            }
        } catch (error: Exception) {
            context.ensureActive()
            verifyRoute(target)
            if (target.fixedId != null || scope == S3ContainerScope.MAIN_BACKUP) throw error
            false
        }
        context.ensureActive()
        verifyRoute(target)
        return found
    }

    override suspend fun upload(path: String, localPath: String, contentType: String) {
        upload(path, File(localPath), contentType)
    }

    private val uploadPolicy = BackupArchivePolicy()
    private fun uploadStageDirectory() = File(appCtx.cacheDir,"s3-upload-stage")
    private fun uploadMaxBytes() =
        if (scope == S3ContainerScope.MAIN_BACKUP) uploadPolicy.maxArchiveBytes else Long.MAX_VALUE

    override suspend fun upload(path: String, file: File, contentType: String) {
        uploadFile(path,file,contentType) { _,_,_ -> Unit }
    }

    /** The receipt is returned only by this exact MAIN backup entry. Generic
     * storage uploads still have the existing Unit API. */
    internal suspend fun uploadMainBackup(
        path:String,file:File,contentType:String=CloudStorageBackend.DEFAULT_CONTENT_TYPE
    ): CloudBackupUploadReceipt.S3Acknowledged {
        require(scope==S3ContainerScope.MAIN_BACKUP && isBackupZipName(path) &&
            path.none { it < ' ' || it == '\u007f' }) { "S3 备份文件名无效" }
        require(file.isFile && file.length()>0) { "S3 备份文件大小无效" }
        return uploadFile(path,file,contentType,expectedBackend=CloudStorageType.S3) { container,payload,response ->
            CloudBackupUploadReceipt.S3Acknowledged(path,container.id,
                safeBackupStorageLabel(container.name,container.bucket,container.id),payload.size,payload.digest,
                response.code,response.header("ETag"),checkNotNull(CloudTargetPolicy.target(container.toConfig())))
        }
    }

    internal suspend fun uploadBasicBackup(
        path:String,file:File,proof:VerifiedBackupPublication.Proof
    ):CloudBackupUploadReceipt.S3Acknowledged {
        require(scope==S3ContainerScope.MAIN_BACKUP && isBasicBackupZipName(path)) { "S3 基础备份文件名无效" }
        require(file.isFile && file.length()==proof.bytes && proof.bytes>0) { "基础备份文件已变化" }
        return uploadFile(path,file,CloudStorageBackend.DEFAULT_CONTENT_TYPE,expectedBackend=CloudStorageType.S3,
            basicProof=proof) { container,payload,response ->
            CloudBackupUploadReceipt.S3Acknowledged(path,container.id,
                safeBackupStorageLabel(container.name,container.bucket,container.id),payload.size,payload.digest,
                response.code,response.header("ETag"),checkNotNull(CloudTargetPolicy.target(container.toConfig())),
                CloudBackupPurpose.BASIC)
        }
    }

    private suspend fun <T> uploadFile(
        path:String,file:File,contentType:String,expectedBackend:CloudStorageType?=null,
        basicProof:VerifiedBackupPublication.Proof?=null,
        acknowledged:(S3Container,S3PreparedPayload,Response)->T
    ):T = withContext(IO) {
        if (!file.isFile) throw NoStackTraceException("file not found")
        val size = file.length()
        val modified = file.lastModified()
        guardedUpload(path, size,expectedBackend,basic=basicProof!=null) { container, guard ->
            require(file.isFile && file.length() == size && file.lastModified() == modified) { "S3 upload source changed" }
            S3PreparedPayload.fromStream(size, uploadStageDirectory(), uploadPolicy.reservedFreeBytes,
                uploadMaxBytes(), guard) { file.inputStream() }.use { payload ->
                require(file.length() == size && file.lastModified() == modified) { "S3 upload source changed" }
                if(basicProof!=null) {
                    require(payload.size==basicProof.bytes && payload.digest==basicProof.sha256) { "基础备份文件已变化" }
                    payload.validateStagedFile { CompatibleProtectedBackupZip.openBasic(it) }
                    guard()
                }
                requestGuarded("PUT",path,container.toConfig(),payload,contentType.toMediaType(),
                    ifAbsent=basicProof!=null,guard=guard)
                    .use { response ->
                        if(basicProof!=null && response.code !in setOf(200,201,204))
                            throw PrivateBackupHttpException(response.code)
                        checkResult(response,scope==S3ContainerScope.MAIN_BACKUP)
                        acknowledged(container,payload,response)
                    }
            }
        }
    }

    override suspend fun upload(path: String, byteArray: ByteArray, contentType: String) {
        withContext(IO) {
            guardedUpload(path, byteArray.size.toLong()) { container, guard ->
                S3PreparedPayload.fromBytes(byteArray,uploadStageDirectory(),uploadPolicy.reservedFreeBytes,
                    uploadMaxBytes(),guard).use { payload ->
                    requestGuarded("PUT",path,container.toConfig(),payload,contentType.toMediaType(),guard=guard)
                        .use { checkResult(it, scope == S3ContainerScope.MAIN_BACKUP) }
                }
            }
        }
    }

    override suspend fun upload(path: String, uri: Uri, contentType: String) {
        withContext(IO) {
            val size = runCatching {
                appCtx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it >= 0 }
                ?: throw NoStackTraceException("S3 upload size unknown")
            guardedUpload(path, size) { container, guard ->
                S3PreparedPayload.fromStream(size,uploadStageDirectory(),uploadPolicy.reservedFreeBytes,
                    uploadMaxBytes(),guard) { uri.inputStream(appCtx).getOrThrow() }.use { payload ->
                    requestGuarded("PUT",path,container.toConfig(),payload,contentType.toMediaType(),guard=guard)
                        .use { checkResult(it, scope == S3ContainerScope.MAIN_BACKUP) }
                }
            }
        }
    }

    override suspend fun download(path: String): ByteArray = downloadForRoute(route(), path)

    override suspend fun downloadTo(path: String, file: File, replaceExisting: Boolean) =
        downloadForRoute(route(), path, file, replaceExisting)

    override suspend fun delete(path: String): Boolean {
        val target=route()
        val context=currentCoroutineContext()
        context.ensureActive(); verifyRoute(target)
        val oldSize=remoteObjectSize(target.container,path)
        context.ensureActive(); verifyRoute(target)
        val success=request("DELETE",path,target.container.toConfig()).use {
            checkResult(it);it.isSuccessful
        }
        context.ensureActive(); verifyRoute(target)
        if(success && oldSize>0) S3ContainerManager.finishUploadIfCurrent(
            guard={ context.ensureActive();verifyRoute(target) },full=emptyList(),
            uploaded=target.container,delta=-oldSize)
        return success
    }

    suspend fun refreshUsage(containerId: String): S3Container {
        val target=route(containerId)
        val context=currentCoroutineContext()
        val usedBytes=listAllObjects(target.container) { context.ensureActive();verifyRoute(target) }.sumOf { it.size }
        context.ensureActive();verifyRoute(target)
        S3ContainerManager.finishUploadIfCurrent(
            guard={ context.ensureActive();verifyRoute(target) },full=emptyList(),
            uploaded=target.container,absoluteUsage=usedBytes)
        return S3ContainerManager.fixedContainerForOperation(containerId) ?: target.container.copy(usedBytes=usedBytes)
    }

    suspend fun listFiles(containerId: String, path: String): List<CloudStorageFile> =
        listFilesForRoute(route(containerId),path)

    suspend fun download(containerId: String, path: String): ByteArray =
        downloadForRoute(route(containerId),path)

    suspend fun downloadTo(containerId: String, path: String, file: File, replaceExisting: Boolean = true) =
        downloadForRoute(route(containerId),path,file,replaceExisting)

    fun withScope(scope: S3ContainerScope): S3CloudStorageBackend =
        S3CloudStorageBackend(scope,fixedContainerId)

    /** A private backup list never probes a shared root or follows an endpoint
     * redirect. Each returned entry owns this exact fixed route and relative key. */
    internal suspend fun listPrivateBackupEntries(containerId: String, expectedContainer: S3Container? = null): List<CloudBackupEntry> {
        val target = route(containerId)
        require(expectedContainer == null || CloudTargetPolicy.sameRoute(target.container,expectedContainer)) {
            "云备份目标已变化，请重新选择"
        }
        val cfg = target.container.toConfig()
        val protected = try { LibraryContainerManager.privateBackupProtection() }
            catch (error: Exception) { throw PrivateBackupUnverifiableTarget() }
        val physical = CloudTargetPolicy.target(cfg) ?: throw PrivateBackupUnverifiableTarget()
        if (protected.any { CloudTargetPolicy.overlaps(physical, it) }) throw PrivateBackupProtectedTarget()
        val label = safeBackupStorageLabel(target.container.name, target.container.bucket,target.container.id)
        val backendSetting = appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType, null)
        fun verify() {
            verifyRoute(target)
            require(backendSetting == appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType, null) &&
                protected == LibraryContainerManager.privateBackupProtection()) { "云备份目标已变化，请重新选择" }
        }
        val result = mutableListOf<CloudBackupEntry>()
        val prefix = cfg.normalizedPrefix
        val tokens = mutableSetOf<String>()
        var token: String? = null
        do {
            val before = token
            val request = signedRequest("GET", "", cfg, listBucket = true, urlBlock = {
                addQueryParameter("list-type", "2")
                addQueryParameter("prefix", prefix)
                addQueryParameter("delimiter", "/")
                before?.let { addQueryParameter("continuation-token", it) }
            })
            val parsed = consumePrivateBackupResponse(privateBackupClient.newCall(request), ::verify) {
                checkPrivateBackupStatus(it, 200)
                val xml = it.readBoundedBackupListing()
                val doc = Jsoup.parse(xml, Parser.xmlParser())
                require(doc.getElementsByTag("ListBucketResult").size == 1) { "云备份目录响应无效" }
                val files = doc.getElementsByTag("Contents").map { item ->
                    val key = item.getElementsByTag("Key").singleOrNull()?.wholeText()
                        ?: throw NoStackTraceException("云备份目录缺少对象路径")
                    val relative = key.removePrefix(prefix)
                    val size = item.getElementsByTag("Size").singleOrNull()?.text()?.toLongOrNull()
                        ?: throw NoStackTraceException("云备份目录缺少对象大小")
                    val modified = item.getElementsByTag("LastModified").firstOrNull()?.text()
                        ?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() }
                        ?: 0L
                    CloudStorageFile(key, relative, size, modified, false,
                        item.getElementsByTag("ETag").firstOrNull()?.wholeText()?.takeIf { it.isNotBlank() })
                }
                val page = ListObjectsResult(files,
                    doc.getElementsByTag("NextContinuationToken").firstOrNull()?.wholeText())
                val truncated = doc.getElementsByTag("IsTruncated").firstOrNull()?.text()
                require(truncated == "true" || truncated == "false") { "云备份目录分页无效" }
                require((truncated == "true") == !page.nextToken.isNullOrBlank()) { "云备份目录分页不完整" }
                page
            }
            for (file in parsed.files.filterNot { it.isDir }) {
                require(file.path.startsWith(prefix)) { "云备份目录返回越界对象" }
                val relative = file.path.removePrefix(prefix)
                val purpose = backupPurposeForName(relative) ?: continue
                require(CloudTargetPolicy.safeRelativeKey(relative) && relative.sizeSafeKey()) { "云备份对象路径无效" }
                require(file.size > 0) { "云备份对象大小无效" }
                result += CloudBackupEntry(CloudStorageType.S3, containerId, relative, relative,
                    file.size, file.lastModify, file.eTag, null, label, purpose) { destination ->
                    val context = currentCoroutineContext()
                    fun guard() { context.ensureActive(); verify() }
                    guard()
                    val get = signedRequest("GET", relative, cfg).newBuilder()
                        .header("Accept-Encoding", "identity").apply {
                            file.eTag?.let { header("If-Match", it) }
                        }.build()
                    consumePrivateBackupResponse(privateBackupClient.newCall(get), ::guard) {
                        copyPrivateBackupResponse(it, destination, file.size, file.eTag, file.lastModify, null, ::guard)
                    }
                }
                require(result.size <= 100_000) { "云备份目录过大" }
            }
            token = parsed.nextToken
            require(token == null || tokens.add(token)) { "云备份目录分页重复" }
            require(tokens.size <= 10_000) { "云备份目录分页过多" }
        } while (!token.isNullOrBlank())
        require(result.map { it.objectPath }.distinct().size == result.size) { "云备份目录有重复对象" }
        verify()
        return result
    }

    internal suspend fun scanPrivateBackupTarget(container: S3Container): CloudBackupTargetOutcome {
        val label = safeBackupStorageLabel(container.name,container.bucket,container.id)
        if (!CloudTargetPolicy.sameRoute(container, S3ContainerManager.fixedContainerForOperation(container.id)))
            throw NoStackTraceException("云备份目标已变化，请重新选择")
        if (runCatching { container.requireValid() }.isFailure ||
            CloudTargetPolicy.target(container.toConfig()) == null)
            return CloudBackupTargetOutcome.Unverifiable(label,CloudBackupScanFailure.NOT_CONFIGURED)
        return try {
            CloudBackupTargetOutcome.Listed(label,listPrivateBackupEntries(container.id,container))
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!CloudTargetPolicy.sameRoute(container,S3ContainerManager.fixedContainerForOperation(container.id)))
                throw NoStackTraceException("云备份目标已变化，请重新选择")
            when(error) {
                is PrivateBackupProtectedTarget -> CloudBackupTargetOutcome.Protected(label)
                is PrivateBackupUnverifiableTarget -> CloudBackupTargetOutcome.Unverifiable(label,CloudBackupScanFailure.INVALID_RESPONSE)
                else -> CloudBackupTargetOutcome.Failed(label,backupScanFailure(error))
            }
        }
    }

    private fun String.sizeSafeKey() = isNotEmpty() && !contains('\\') && !contains('/') &&
        none { it < ' ' || it == '\u007f' }

    private suspend fun listFilesForRoute(target:Route,path:String):List<CloudStorageFile> {
        val context=currentCoroutineContext()
        return listFiles(target.container,path) { context.ensureActive();verifyRoute(target) }
    }

    private suspend fun downloadForRoute(target:Route,path:String):ByteArray = withContext(IO) {
        currentCoroutineContext().ensureActive();verifyRoute(target)
        val value=request("GET",path,target.container.toConfig()).use { checkResult(it);it.body.bytes() }
        currentCoroutineContext().ensureActive();verifyRoute(target)
        value
    }

    // C1 retains ownership of bounded/atomic staging. This change only pins
    // the existing read to one exact route and cannot undo an in-flight GET.
    private suspend fun downloadForRoute(target:Route,path:String,file:File,replaceExisting:Boolean) = withContext(IO) {
        currentCoroutineContext().ensureActive();verifyRoute(target)
        if(file.exists() && !replaceExisting) return@withContext
        file.parentFile?.mkdirs()
        request("GET",path,target.container.toConfig()).use { response ->
            checkResult(response)
            FileOutputStream(file).use { output -> response.body.byteStream().copyTo(output) }
        }
        currentCoroutineContext().ensureActive();verifyRoute(target)
    }

    private fun protection():Set<CloudTargetPolicy.Target> =
        if(scope==S3ContainerScope.MAIN_BACKUP) LibraryContainerManager.privateBackupProtection()
        else emptySet()

    private fun privateAllowed(container:S3Container, protected:Set<CloudTargetPolicy.Target>):Boolean {
        if(scope!=S3ContainerScope.MAIN_BACKUP) return true
        val target=CloudTargetPolicy.target(container.toConfig()) ?: return false
        return protected.none { CloudTargetPolicy.overlaps(target,it) }
    }

    private fun privacyError():NoStackTraceException = NoStackTraceException(
        "Cannot verify private backup target or it overlaps a configured shared-library location; private backup not sent there")

    private suspend fun <T> guardedUpload(
        path:String,newSize:Long,expectedBackend:CloudStorageType?=null,basic:Boolean=false,
        upload:suspend (S3Container,()->Unit)->T
    ):T = uploadMutex.withLock {
            val context=currentCoroutineContext()
            context.ensureActive()
            val auto=if(scope==S3ContainerScope.MAIN_BACKUP)
                context[io.legado.app.help.storage.AutomaticBackupIntent] else null
            auto?.requireCurrent(appCtx)
            if(scope==S3ContainerScope.MAIN_BACKUP && path.startsWith("basic-backup-",ignoreCase=true))
                require(basic && isBasicBackupZipName(path)) { "基础备份需要独立验证" }
            val expectedSetting=expectedBackend?.let {
                appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType,null).also { current ->
                    require(CloudStorageType.from(current)==it) { "云备份目标已变化，请重新选择" }
                }
            }
            val selected=route()
            val capturedAutoSwitch=selected.fixedId==null && AppConfig.autoSwitchS3Container
            val autoSwitch=capturedAutoSwitch && !basic
            val backendSetting=appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType,null)
            require(expectedBackend==null || expectedSetting==backendSetting &&
                CloudStorageType.from(backendSetting)==expectedBackend) {
                "云备份目标已变化，请重新选择"
            }
            val protected=protection()
            if(scope==S3ContainerScope.MAIN_BACKUP && !CloudTargetPolicy.safeRelativeKey(path))
                throw privacyError()
            if(!privateAllowed(selected.container,protected)) throw privacyError()
            val candidates=if(autoSwitch) {
                val configured=S3ContainerManager.listContainers().filter {
                    it.enabled && runCatching { it.requireValid() }.isSuccess
                }
                val index=configured.indexOfFirst { it.id==selected.container.id }
                if(index<0 || !CloudTargetPolicy.sameRoute(configured[index],selected.container))
                    throw NoStackTraceException("S3 storage selection changed; operation stopped")
                configured.drop(index)+configured.take(index)
            } else listOf(selected.container)

            // Capture the exact route/config objects once. Only usage counters can
            // change between checks. Do not read a replacement target after failure.
            fun guard(candidate:S3Container?=null) {
                context.ensureActive()
                auto?.requireCurrent(appCtx)
                verifyRoute(selected)
                if(selected.fixedId==null && capturedAutoSwitch!=AppConfig.autoSwitchS3Container ||
                    backendSetting!=appCtx.defaultSharedPreferences.getString(PreferKey.cloudStorageType,null))
                    throw NoStackTraceException("S3 storage configuration or selection changed; operation stopped")
                if(scope==S3ContainerScope.MAIN_BACKUP && protected!=protection())
                    throw NoStackTraceException("Shared-library storage configuration changed; private backup stopped")
                if(candidate!=null && !CloudTargetPolicy.sameRoute(candidate,
                        S3ContainerManager.fixedContainerForOperation(candidate.id)))
                    throw NoStackTraceException("S3 storage configuration or selection changed; operation stopped")
            }

            val full=mutableListOf<S3Container>()
            var protectedCandidate=false
            for(candidate in candidates) {
                guard(candidate)
                if(!privateAllowed(candidate,protected)) {
                    // Existing authorized capacity fallback may go to a different,
                    // safe configured ordinary target, but never to this one.
                    protectedCandidate=true
                    continue
                }
                val oldSize=requestGuarded("HEAD",path,candidate.toConfig(),null) { guard(candidate) }
                    .use {
                        if(basic) {
                            if(it.isSuccessful) throw NoStackTraceException("基础备份对象已存在，未覆盖")
                            if(it.code!=404) throw PrivateBackupHttpException(it.code)
                            0L
                        } else readObjectSize(it, requireKnown = candidate.hasCapacityLimit,
                            privateGuard = scope == S3ContainerScope.MAIN_BACKUP)
                    }
                guard(candidate)
                val actual=S3ContainerManager.fixedContainerForOperation(candidate.id)
                    ?: throw NoStackTraceException("S3 storage configuration or selection changed; operation stopped")
                val delta=newSize-oldSize
                if(!actual.canFit(delta)) {
                    full.add(candidate)
                    continue
                }
                // HTTP 401/403/429, ambiguous service error, failed HEAD/PUT
                // and network/cancellation propagate. Only a proven capacity
                // failure above is an eligible continuation to another target.
                val acknowledged=upload(candidate) { guard(candidate) }
                guard(candidate)
                S3ContainerManager.finishUploadIfCurrent(
                    guard={ guard(candidate) },
                    full=full,
                    uploaded=candidate,
                    delta=delta,
                    switchedScope=scope.takeIf { autoSwitch && candidate.id!=selected.container.id },
                    afterAccounting={auto?.recordS3Accounting(appCtx)}
                )
                return@withLock acknowledged
            }
            if(protectedCandidate) throw privacyError()
            // Preserve the known capacity status; no selector change without a
            // successful, eligible upload. An error elsewhere isn't capacity.
            S3ContainerManager.finishUploadIfCurrent(guard={guard()},full=full)
            throw S3CapacityFullException(scope=scope)
    }

    private fun listFiles(container: S3Container, path: String, guard: () -> Unit): List<CloudStorageFile> {
        val cfg = container.toConfig()
        val prefix = cfg.remoteKey(path).ensureTrailingSlashIfNeeded(path)
        val result = mutableListOf<CloudStorageFile>()
        var token: String? = null
        do {
            guard()
            val response = request("GET", "", cfg, listBucket = true) {
                addQueryParameter("list-type", "2")
                addQueryParameter("prefix", prefix)
                addQueryParameter("delimiter", "/")
                token?.let { addQueryParameter("continuation-token", it) }
            }
            val body = response.use {
                checkResult(it)
                it.body.text()
            }
            guard()
            val parsed = parseListObjects(body, prefix)
            result += parsed.files
            token = parsed.nextToken
        } while (!token.isNullOrBlank())
        return result
    }

    private fun listAllObjects(container: S3Container, guard: () -> Unit): List<CloudStorageFile> {
        val cfg = container.toConfig()
        val prefix = cfg.normalizedPrefix
        val result = mutableListOf<CloudStorageFile>()
        var token: String? = null
        do {
            guard()
            val response = request("GET", "", cfg, listBucket = true) {
                addQueryParameter("list-type", "2")
                addQueryParameter("prefix", prefix)
                token?.let { addQueryParameter("continuation-token", it) }
            }
            val body = response.use {
                checkResult(it)
                it.body.text()
            }
            guard()
            val parsed = parseListObjects(body, prefix)
            result += parsed.files.filterNot { it.isDir }
            token = parsed.nextToken
        } while (!token.isNullOrBlank())
        return result
    }

    private fun remoteObjectSize(container:S3Container,path:String):Long =
        request("HEAD",path,container.toConfig()).use { readObjectSize(it, requireKnown = false) }

    private fun readObjectSize(response:Response, requireKnown:Boolean, privateGuard:Boolean=false):Long = when {
        response.isSuccessful -> response.header("Content-Length")?.toLongOrNull()?.takeIf { it>=0 }
            ?: if (requireKnown) throw NoStackTraceException("S3 object size unavailable; capacity cannot be verified") else 0L
        response.code==404 -> 0L
        else -> { checkResult(response,privateGuard);0L }
    }

    private val routeKeys=setOf(PreferKey.s3Containers,PreferKey.s3ContainerSelections,
        PreferKey.autoSwitchS3Container,PreferKey.libraryS3Containers,PreferKey.cloudStorageType,
        PreferKey.s3Endpoint,PreferKey.s3Region,PreferKey.s3Bucket,PreferKey.s3Prefix,
        PreferKey.s3AccessKey,PreferKey.s3SecretKey,PreferKey.s3SessionToken,PreferKey.s3PathStyle)

    /** The signed HEAD/PUT call is cancelled if its actual captured routing
     * config changes. Recheck before enqueue and after response to cover listener
     * delivery races. Cancellation cannot undo bytes already accepted remotely.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun requestGuarded(
        method:String,path:String,cfg:S3Config,payload:S3PreparedPayload?,
        contentType:MediaType?=null,ifAbsent:Boolean=false,guard:()->Unit
    ):Response {
        guard()
        val client = if (scope == S3ContainerScope.MAIN_BACKUP) privateBackupClient else okHttpClient
        val call=client.newCall(signedRequest(method,path,cfg,payload=payload,contentType=contentType,guard=guard,ifAbsent=ifAbsent))
        val prefs=appCtx.defaultSharedPreferences
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
            if((key==null || key in routeKeys) && runCatching { guard() }.isFailure) call.cancel()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            guard()
            val response=suspendCancellableCoroutine<Response> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object:Callback {
                    override fun onFailure(call:Call,e:IOException) {
                        if(continuation.isActive) continuation.resumeWithException(e)
                    }
                    override fun onResponse(call:Call,response:Response) {
                        if(!continuation.isActive) response.close()
                        else continuation.resume(response) { _,value,_ -> value.close() }
                    }
                })
            }
            try { guard();return response } catch(e:Throwable) { response.close();throw e }
        } catch(e:Throwable) {
            guard()
            throw e
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    private fun request(
        method: String,
        path: String,
        cfg: S3Config,
        listBucket: Boolean = false,
        urlBlock: (HttpUrl.Builder.() -> Unit)? = null
    ): Response = okHttpClient.newCall(signedRequest(method,path,cfg,listBucket,urlBlock=urlBlock)).execute()

    private fun signedRequest(
        method:String,
        path:String,
        cfg:S3Config,
        listBucket:Boolean=false,
        payload:S3PreparedPayload?=null,
        contentType:MediaType?=null,
        guard:()->Unit={},
        ifAbsent:Boolean=false,
        urlBlock:(HttpUrl.Builder.()->Unit)?=null
    ):Request {
        val url = buildUrl(cfg, path, listBucket, urlBlock)
        val requestBuilder = Request.Builder().url(url)
        when (method) {
            "GET" -> requestBuilder.get()
            "HEAD" -> requestBuilder.head()
            "DELETE" -> requestBuilder.delete()
            "PUT" -> S3Signer.signPrepared(requestBuilder,cfg,url,checkNotNull(payload),contentType,guard,ifAbsent)
            else -> error("Unsupported S3 method")
        }
        if (method != "PUT") S3Signer.sign(requestBuilder,cfg,method,url,S3Signer.sha256Hex(ByteArray(0)))
        return requestBuilder.build()
    }

    private fun buildUrl(
        cfg: S3Config,
        path: String,
        listBucket: Boolean,
        urlBlock: (HttpUrl.Builder.() -> Unit)?
    ): HttpUrl {
        val base = cfg.normalizedEndpoint.toHttpUrl()
        val builder = if (cfg.usePathStyle) {
            base.newBuilder().addPathSegment(cfg.normalizedBucket)
        } else {
            base.newBuilder().host("${cfg.normalizedBucket}.${base.host}")
        }
        if (!listBucket) {
            cfg.remoteKey(path).split('/').filter { it.isNotEmpty() }.forEach(builder::addPathSegment)
        }
        urlBlock?.invoke(builder)
        return builder.build()
    }

    private fun S3Config.remoteKey(path: String): String {
        return normalizedPrefix + path.trimStart('/')
    }

    private fun String.ensureTrailingSlashIfNeeded(path: String): String {
        return if (path.isBlank() || path.endsWith("/")) this else "$this/"
    }

    private fun parseListObjects(xml: String, prefix: String): ListObjectsResult {
        val document = Jsoup.parse(xml, Parser.xmlParser())
        val files = document.getElementsByTag("Contents").mapNotNull { element ->
            val key = element.getElementsByTag("Key").firstOrNull()?.text() ?: return@mapNotNull null
            if (key == prefix) return@mapNotNull null
            val displayName = key.removePrefix(prefix).trimEnd('/').substringAfterLast("/")
            if (displayName.isBlank()) return@mapNotNull null
            val size = element.getElementsByTag("Size").firstOrNull()?.text()?.toLongOrNull() ?: 0
            val lastModify = element.getElementsByTag("LastModified").firstOrNull()?.text()
                ?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() }
                ?: 0
            CloudStorageFile(
                path = key,
                displayName = displayName,
                size = size,
                lastModify = lastModify,
                isDir = false
            )
        }
        val commonPrefixes = document.getElementsByTag("CommonPrefixes").mapNotNull { element ->
            val key = element.getElementsByTag("Prefix").firstOrNull()?.text() ?: return@mapNotNull null
            val displayName = key.removePrefix(prefix).trimEnd('/').substringAfterLast("/")
            if (displayName.isBlank()) return@mapNotNull null
            CloudStorageFile(path = key, displayName = displayName, isDir = true)
        }
        val nextToken = document.getElementsByTag("NextContinuationToken").firstOrNull()?.text()
        return ListObjectsResult(commonPrefixes + files, nextToken)
    }

    private fun checkResult(response: Response, privateGuard: Boolean = false) {
        if (response.isSuccessful) return
        // Private write errors may echo signed URLs or credentials. Keep the
        // actual HTTP failure category/status but don't read/log its raw body.
        val body = if (privateGuard) "" else runCatching { response.body.string() }.getOrDefault("")
        val message = when {
            privateGuard && response.code in 300..399 ->
                "S3 endpoint redirect refused; check the configured endpoint, bucket or region"
            response.code == 301 || response.code == 400 -> "S3 endpoint, bucket or region error"
            response.code == 403 -> "S3 authorization or signature error"
            response.code == 404 -> "S3 object not found"
            privateGuard -> "S3 request failed"
            else -> response.message.ifBlank { "S3 request failed" }
        }
        throw NoStackTraceException("$message (${response.code})${body.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()}")
    }

    private data class ListObjectsResult(
        val files: List<CloudStorageFile>,
        val nextToken: String?
    )
}
