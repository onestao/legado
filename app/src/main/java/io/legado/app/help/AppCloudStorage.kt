package io.legado.app.help

import android.net.Uri
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookProgress
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.AutomaticBackupIntent
import io.legado.app.help.storage.BackupConfigurationOwner
import io.legado.app.lib.cloud.DefaultProgressCapture
import io.legado.app.lib.cloud.DefaultProgressFailure
import io.legado.app.lib.cloud.DefaultProgressRevokedException
import io.legado.app.lib.cloud.DefaultProgressSession
import io.legado.app.lib.cloud.isDefaultProgressPath
import io.legado.app.help.storage.VerifiedBackupPublication
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.lib.cloud.CloudBackupPurpose
import io.legado.app.help.storage.Restore
import io.legado.app.lib.cloud.CloudStorageBackend
import io.legado.app.lib.cloud.CloudStorageFile
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.S3BackupIndexItem
import io.legado.app.lib.cloud.CloudBackupEntry
import io.legado.app.lib.cloud.CloudBackupUploadReceipt
import io.legado.app.lib.cloud.CloudBackupListing
import io.legado.app.lib.cloud.CloudBackupTargetOutcome
import io.legado.app.lib.cloud.CloudBackupScanFailure
import io.legado.app.lib.cloud.safeBackupStorageLabel
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.lib.cloud.CloudTargetPolicy
import io.legado.app.lib.cloud.uniqueBackupEntry
import io.legado.app.lib.cloud.S3CloudStorageBackend
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.lib.cloud.S3ContainerScope
import io.legado.app.lib.cloud.WebDavCloudStorageBackend
import io.legado.app.lib.webdav.ObjectNotFoundException
import io.legado.app.model.remote.RemoteBookWebDav
import io.legado.app.utils.AlphanumComparator
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.lib.cloud.OfflinePrivateDavFixture
import io.legado.app.utils.UrlUtil
import io.legado.app.utils.externalFiles
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getFile
import io.legado.app.utils.getPrefString
import io.legado.app.utils.isJson
import io.legado.app.utils.normalizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import splitties.init.appCtx
import java.io.File

object AppCloudStorage {

    private const val BOOK_PROGRESS_DIR = "bookProgress/"
    private const val EXPORTS_DIR = "books/"
    private const val BG_DIR = "background/"
    private const val THEMES_DIR = "themes/"
    private const val NAVIGATION_BARS_DIR = "navigationBars/"
    private const val TOP_BARS_DIR = "topBars/"
    private const val COVER_COLLECTIONS_DIR = "coverCollections/"
    private const val BUBBLES_DIR = "bubbles/"

    private val webDavBackend = WebDavCloudStorageBackend()
    private val s3Backend = S3CloudStorageBackend()
    private var backend: CloudStorageBackend = webDavBackend
    val type: CloudStorageType
        get() = CloudStorageType.from(appCtx.getPrefString(PreferKey.cloudStorageType))

    val isOk: Boolean
        get() = selectBackend().isOk

    val isJianGuoYun: Boolean
        get() = selectBackend().isJianGuoYun

    val defaultBookWebDav: RemoteBookWebDav?
        get() = webDavBackend.defaultBookWebDav

    private fun selectBackend(): CloudStorageBackend {
        backend = when (type) {
            CloudStorageType.WEBDAV -> webDavBackend
            CloudStorageType.S3 -> s3Backend
        }
        return backend
    }

    suspend fun upConfig() {
        if (type == CloudStorageType.S3) S3ContainerManager.containers()
        selectBackend().upConfig()
    }

    /** Partial results belong to explicit selection only; never infer global
     * uniqueness or latest from an unreachable/protected/unverifiable target. */
    suspend fun scanBackupEntries(): CloudBackupListing {
        currentCoroutineContext().ensureActive()
        val capturedType = type
        val prefs = appCtx.defaultSharedPreferences
        val backendSetting = prefs.getString(PreferKey.cloudStorageType,null)
        val online=NetworkUtils.isAvailable()
        val requiresFixture=!online||OfflinePrivateDavFixture.isActive()
        val offlineFixture=if(requiresFixture)OfflinePrivateDavFixture.current(capturedType)else null
        if (requiresFixture&&offlineFixture==null) return CloudBackupListing(capturedType,listOf(
            CloudBackupTargetOutcome.Failed(capturedType.name,CloudBackupScanFailure.NETWORK)))
        val outcomes = when (capturedType) {
            CloudStorageType.WEBDAV -> listOf(webDavBackend.scanPrivateBackupTarget(offlineFixture))
            CloudStorageType.S3 -> {
                val containers = S3ContainerManager.listContainers().filter { it.enabled }
                val capturedSelection = S3ContainerManager.selectedContainerId(S3ContainerScope.MAIN_BACKUP)
                val protection = runCatching { LibraryContainerManager.privateBackupProtection() }
                val capturedLibraryRaw = runCatching { prefs.getString(PreferKey.libraryS3Containers,null) }
                fun guard() {
                    val currentLibraryRaw = runCatching { prefs.getString(PreferKey.libraryS3Containers,null) }
                    val current = S3ContainerManager.listContainers().filter { it.enabled }
                    require(type == capturedType && backendSetting == prefs.getString(PreferKey.cloudStorageType,null) &&
                        capturedSelection == S3ContainerManager.selectedContainerId(S3ContainerScope.MAIN_BACKUP) &&
                        capturedLibraryRaw.isSuccess == currentLibraryRaw.isSuccess &&
                        capturedLibraryRaw.getOrNull() == currentLibraryRaw.getOrNull() &&
                        containers.size == current.size && containers.all { old ->
                            CloudTargetPolicy.sameRoute(old,current.singleOrNull { it.id == old.id })
                        }) { "云备份目标已变化，请重新选择" }
                }
                val result = if (containers.isEmpty()) listOf(CloudBackupTargetOutcome.Unverifiable("S3",CloudBackupScanFailure.NOT_CONFIGURED))
                else if (protection.isFailure) containers.map {
                    CloudBackupTargetOutcome.Unverifiable(safeBackupStorageLabel(it.name,it.bucket,it.id),CloudBackupScanFailure.INVALID_RESPONSE)
                } else containers.map { container ->
                    currentCoroutineContext().ensureActive()
                    guard()
                    S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP,container.id)
                        .scanPrivateBackupTarget(container).also { guard() }
                }
                guard()
                result
            }
        }
        currentCoroutineContext().ensureActive()
        require(type == capturedType && backendSetting == prefs.getString(PreferKey.cloudStorageType,null)) { "云备份目标已变化，请重新选择" }
        return CloudBackupListing(capturedType,outcomes)
    }

    suspend fun getBackupEntries(): List<CloudBackupEntry> =
        scanBackupEntries().requireComplete().sortedWith { a,b -> AlphanumComparator.compare(b.displayName,a.displayName) }

    suspend fun getBackupNames(): ArrayList<String> =
        ArrayList(getBackupEntries().map { it.displayName })

    internal suspend fun prepareRestore(name: String): Restore.PreparedRestore {
        val entry = uniqueBackupEntry(getBackupEntries(), name)
            ?: throw NoStackTraceException("云备份未找到，请重新选择")
        return prepareRestore(entry)
    }

    /** Exact selected entry, one download to the caller-owned unused path.
     * Basic content is verified before handing off to its dedicated decoder. */
    internal suspend fun fetchSelectedBackup(entry:CloudBackupEntry,destination:File) {
        require(type==entry.backend) { "云备份目标已变化，请重新选择" }
        require(!destination.exists()) { "云备份临时文件已存在" }
        entry.fetch(destination)
        try {
            currentCoroutineContext().ensureActive()
            require(type==entry.backend) { "云备份目标已变化，请重新选择" }
            if(entry.purpose==CloudBackupPurpose.BASIC) CompatibleProtectedBackupZip.openBasic(destination)
            else require(CompatibleProtectedBackupZip.detect(destination)!=CompatibleProtectedBackupZip.Format.BasicOnly) {
                "基础备份不能作为完整备份恢复"
            }
            currentCoroutineContext().ensureActive()
        } catch(error:Throwable) {
            // fetch succeeded and published only this fresh owner path.
            destination.delete()
            throw error
        }
    }

    internal suspend fun fetchRestore(entry:CloudBackupEntry):Restore.FetchedArchive =
        Restore.fetchArchive(appCtx,true) { target -> fetchSelectedBackup(entry,target) }

    internal suspend fun prepareRestore(entry: CloudBackupEntry): Restore.PreparedRestore {
        require(entry.purpose==CloudBackupPurpose.FULL) { "基础备份需要显式基础设置恢复" }
        return Restore.prepareArchive(appCtx,true) { target -> fetchSelectedBackup(entry,target) }
    }

    /** Legacy noninteractive callers can restore only already verified data. */
    suspend fun restore(name:String) {
        val value=prepareRestore(name)
        try { Restore.commitPrepared(value,emptySet()) } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){Restore.discardPrepared(value)} }
    }

    suspend fun hasBackup(name: String): Boolean =
        uniqueBackupEntry(getBackupEntries(), name) != null

    suspend fun lastBackup(): Result<CloudStorageFile?> = try {
        Result.success(scanBackupEntries().uniqueLatest()?.let {
            CloudStorageFile(it.objectPath, it.displayName, it.size, it.lastModify, false, it.eTag, it)
        })
    } catch(error:Exception) {
        currentCoroutineContext().ensureActive()
        Result.failure(error)
    }

    suspend fun backup(fileName: String): CloudBackupUploadReceipt {
        val auto=currentCoroutineContext()[AutomaticBackupIntent]
        auto?.requireCurrent(appCtx)
        val expected = auto?.backend ?: type
        val online=NetworkUtils.isAvailable()
        val requiresFixture=!online||OfflinePrivateDavFixture.isActive()
        val offlineFixture=if(requiresFixture)OfflinePrivateDavFixture.current(expected)else null
        if(requiresFixture&&offlineFixture==null)throw NoStackTraceException("Network unavailable")
        val zip = File(Backup.zipFilePath)
        return when(expected) {
            CloudStorageType.WEBDAV -> webDavBackend.uploadPrivateMainBackup(fileName,zip,expected,offlineFixture)
            CloudStorageType.S3 -> {
                require(type==expected) { "云备份目标已变化，请重新选择" }
                S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP).uploadMainBackup(fileName,zip)
            }
        }
    }

    suspend fun backupToWebDav(fileName: String): CloudBackupUploadReceipt.WebDavAcknowledged {
        ensureNetwork()
        return webDavBackend.uploadPrivateMainBackup(fileName,File(Backup.zipFilePath),type)
    }

    /** Called only by the real Basic backup owner after explicit choice.
     * No full failure automatically invokes this path. */
    internal suspend fun backupBasic(fileName:String,proof:VerifiedBackupPublication.Proof):CloudBackupUploadReceipt {
        ensureNetwork()
        val auto=currentCoroutineContext()[AutomaticBackupIntent]
        auto?.requireCurrent(appCtx)
        val expected=auto?.backend ?: type
        val zip=File(Backup.zipFilePath)
        return when(expected) {
            CloudStorageType.WEBDAV -> webDavBackend.uploadPrivateBasicBackup(fileName,zip,expected,proof)
            CloudStorageType.S3 -> {
                require(type==expected) { "云备份目标已变化，请重新选择" }
                S3CloudStorageBackend(S3ContainerScope.MAIN_BACKUP).uploadBasicBackup(fileName,zip,proof)
            }
        }
    }

    internal suspend fun backupBasicToWebDav(
        fileName:String,proof:VerifiedBackupPublication.Proof
    ):CloudBackupUploadReceipt.WebDavAcknowledged {
        ensureNetwork()
        return webDavBackend.uploadPrivateBasicBackup(fileName,File(Backup.zipFilePath),type,proof)
    }

    fun listContainers(): List<S3Container> = S3ContainerManager.listContainers()

    fun saveContainers(containers: List<S3Container>) = S3ContainerManager.saveContainers(containers)

    fun addContainer(container: S3Container): S3Container = S3ContainerManager.addContainer(container)

    fun updateContainer(container: S3Container) = S3ContainerManager.updateContainer(container)

    fun deleteContainer(id: String) = S3ContainerManager.deleteContainer(id)

    suspend fun refreshUsage(containerId: String): S3Container = s3Backend.refreshUsage(containerId)

    fun selectContainer(scope: S3ContainerScope, id: String?) = S3ContainerManager.selectContainer(scope, id)

    fun selectContainer(scope: String, id: String?) = selectContainer(S3ContainerScope.from(scope), id)

    fun selectedContainer(scope: S3ContainerScope = S3ContainerScope.DEFAULT): S3Container? =
        S3ContainerManager.selectedContainer(scope)

    fun selectedContainer(scope: String): S3Container? = selectedContainer(S3ContainerScope.from(scope))

    fun containerDisplayLabel(container: S3Container?): String = S3ContainerManager.displayLabel(container)

    fun containerDisplayLabel(containerId: String?): String = containerDisplayLabel(S3ContainerManager.container(containerId))

    fun cacheStorageKey():String = io.legado.app.lib.cloud.CacheCloudSession.mirrorKeyOrUnavailable()

    internal fun captureCacheSession():io.legado.app.lib.cloud.CacheCloudSession =
        io.legado.app.lib.cloud.CacheCloudSession.capture()

    suspend fun listThemePackages(isNightTheme: Boolean, containerId: String? = null, scope: String? = null): List<CloudStorageFile> {
        return listZipFiles(getThemeTypePath(isNightTheme), scopedBackend(S3ContainerScope.THEME, containerId, scope))
    }

    suspend fun uploadThemePackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        uploadZip(getThemeTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.THEME, containerId, scope))
    }

    suspend fun downloadThemePackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        downloadZip(getThemeTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.THEME, containerId, scope))
    }

    suspend fun deleteThemePackage(isNightTheme: Boolean, remoteDirName: String, containerId: String? = null, scope: String? = null) {
        deleteZip(getThemeTypePath(isNightTheme), remoteDirName, scopedBackend(S3ContainerScope.THEME, containerId, scope))
    }

    suspend fun listNavigationBarPackages(isNightTheme: Boolean, containerId: String? = null, scope: String? = null): List<CloudStorageFile> {
        return listZipFiles(getNavigationBarTypePath(isNightTheme), scopedBackend(S3ContainerScope.NAVIGATION_BAR, containerId, scope))
    }

    suspend fun uploadNavigationBarPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        uploadZip(getNavigationBarTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.NAVIGATION_BAR, containerId, scope))
    }

    suspend fun downloadNavigationBarPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        downloadZip(getNavigationBarTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.NAVIGATION_BAR, containerId, scope))
    }

    suspend fun deleteNavigationBarPackage(isNightTheme: Boolean, remoteDirName: String, containerId: String? = null, scope: String? = null) {
        deleteZip(getNavigationBarTypePath(isNightTheme), remoteDirName, scopedBackend(S3ContainerScope.NAVIGATION_BAR, containerId, scope))
    }

    suspend fun listTopBarPackages(isNightTheme: Boolean, containerId: String? = null, scope: String? = null): List<CloudStorageFile> {
        return listZipFiles(getTopBarTypePath(isNightTheme), scopedBackend(S3ContainerScope.TOP_BAR, containerId, scope))
    }

    suspend fun uploadTopBarPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        uploadZip(getTopBarTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.TOP_BAR, containerId, scope))
    }

    suspend fun downloadTopBarPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        downloadZip(getTopBarTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.TOP_BAR, containerId, scope))
    }

    suspend fun deleteTopBarPackage(isNightTheme: Boolean, remoteDirName: String, containerId: String? = null, scope: String? = null) {
        deleteZip(getTopBarTypePath(isNightTheme), remoteDirName, scopedBackend(S3ContainerScope.TOP_BAR, containerId, scope))
    }

    suspend fun listCoverCollectionPackages(isNightTheme: Boolean, containerId: String? = null, scope: String? = null): List<CloudStorageFile> {
        return listZipFiles(getCoverCollectionTypePath(isNightTheme), scopedBackend(S3ContainerScope.COVER_COLLECTION, containerId, scope), emptyOnError = true)
    }

    suspend fun uploadCoverCollectionPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        uploadZip(getCoverCollectionTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.COVER_COLLECTION, containerId, scope))
    }

    suspend fun downloadCoverCollectionPackage(isNightTheme: Boolean, remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        downloadZip(getCoverCollectionTypePath(isNightTheme), remoteDirName, zipFile, scopedBackend(S3ContainerScope.COVER_COLLECTION, containerId, scope))
    }

    suspend fun deleteCoverCollectionPackage(isNightTheme: Boolean, remoteDirName: String, containerId: String? = null, scope: String? = null) {
        deleteZip(getCoverCollectionTypePath(isNightTheme), remoteDirName, scopedBackend(S3ContainerScope.COVER_COLLECTION, containerId, scope))
    }

    suspend fun listBubblePackages(containerId: String? = null, scope: String? = null): List<CloudStorageFile> {
        return listZipFiles(BUBBLES_DIR, scopedBackend(S3ContainerScope.BUBBLE, containerId, scope), emptyOnError = true)
    }

    suspend fun uploadBubblePackage(remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        uploadZip(BUBBLES_DIR, remoteDirName, zipFile, scopedBackend(S3ContainerScope.BUBBLE, containerId, scope))
    }

    suspend fun downloadBubblePackage(remoteDirName: String, zipFile: File, containerId: String? = null, scope: String? = null) {
        downloadZip(BUBBLES_DIR, remoteDirName, zipFile, scopedBackend(S3ContainerScope.BUBBLE, containerId, scope))
    }

    suspend fun deleteBubblePackage(remoteDirName: String, containerId: String? = null, scope: String? = null) {
        deleteZip(BUBBLES_DIR, remoteDirName, scopedBackend(S3ContainerScope.BUBBLE, containerId, scope))
    }
    suspend fun upBgs(files: Array<File>) {
        val target = storage(S3ContainerScope.DEFAULT)
        if (!NetworkUtils.isAvailable() || !target.isOk) return
        val remoteNames = runCatching { target.listFiles(BG_DIR).map { it.displayName }.toSet() }.getOrDefault(emptySet())
        files.forEach {
            if (!remoteNames.contains(it.name) && it.exists()) {
                target.upload(BG_DIR + it.name, it)
            }
        }
    }

    suspend fun downBgs(names: Collection<String>): Map<String, File> {
        val fileNames = names
            .mapNotNull { File(it).name.takeIf { name -> name.isNotBlank() } }
            .distinct()
        if (fileNames.isEmpty()) return emptyMap()
        val target = storage(S3ContainerScope.DEFAULT)
        if (!NetworkUtils.isAvailable() || !target.isOk) return emptyMap()
        val bgDir = appCtx.externalFiles.getFile("bg").apply { mkdirs() }
        val restored = linkedMapOf<String, File>()
        fileNames.forEach { fileName ->
            val localFile = bgDir.getFile(fileName)
            if (localFile.exists()) {
                restored[fileName] = localFile
                return@forEach
            }
            runCatching {
                target.downloadTo(BG_DIR + fileName, localFile, true)
                if (localFile.exists()) {
                    restored[fileName] = localFile
                }
            }.onFailure {
                localFile.delete()
                io.legado.app.constant.AppLog.put("恢复背景图片失败 $fileName\n${it.localizedMessage}", it)
            }
        }
        return restored
    }

    suspend fun export(byteArray: ByteArray, fileName: String) {
        val target = storage(S3ContainerScope.DEFAULT)
        if (!NetworkUtils.isAvailable() || !target.isOk) return
        target.upload(EXPORTS_DIR + fileName, byteArray, "text/plain")
    }

    suspend fun export(uri: Uri, fileName: String) {
        val target = storage(S3ContainerScope.DEFAULT)
        if (!NetworkUtils.isAvailable() || !target.isOk) return
        target.upload(EXPORTS_DIR + fileName, uri, "text/plain")
    }

    /** Unused scoped factory for the later owner/CAS integration. Never
     * invokes the legacy mutable backend or sends a request during capture.
     * Conditional capability must be proven by the integrating caller. */
    internal fun captureDefaultProgressSession(
        name: String, author: String, ownerGuard: () -> Unit,
        conditionalWritesVerified: Boolean = false
    ): DefaultProgressCapture {
        val path = getProgressPath(name, author)
        if (!isDefaultProgressPath(path)) return DefaultProgressCapture.Failure(DefaultProgressFailure.INVALID)
        try {
            ownerGuard()
            val prefs = appCtx.defaultSharedPreferences
            val keys = listOf(PreferKey.cloudStorageType, PreferKey.syncBookProgress, PreferKey.syncBookProgressPlus,
                PreferKey.s3Containers, PreferKey.s3ContainerSelections, PreferKey.s3Endpoint, PreferKey.s3Region,
                PreferKey.s3Bucket, PreferKey.s3Prefix, PreferKey.s3AccessKey, PreferKey.s3SecretKey,
                PreferKey.s3SessionToken, PreferKey.s3PathStyle, PreferKey.libraryS3Containers,
                PreferKey.libraryS3ContainerSelections, PreferKey.webDavUrl, PreferKey.webDavDir,
                PreferKey.webDavAccount, PreferKey.webDavPassword)
            class Captured(
                val generation: Long, val raw: List<Any?>, val kind: CloudStorageType,
                val s3: S3Container?, val protection: Set<CloudTargetPolicy.Target>?
            )
            val captured = BackupConfigurationOwner.withLock {
                val values = prefs.all
                val backendRaw = values[PreferKey.cloudStorageType]
                val kind = if (backendRaw == null) CloudStorageType.WEBDAV else CloudStorageType.entries
                    .singleOrNull { it.name.equals(backendRaw as? String, ignoreCase = true) }
                    ?: return@withLock null
                val enabled = values[PreferKey.syncBookProgress]
                if (enabled != null && enabled != true) return@withLock null
                val plus = values[PreferKey.syncBookProgressPlus]
                if (plus != null && plus !is Boolean) return@withLock null
                val s3 = if (kind == CloudStorageType.S3)
                    S3ContainerManager.captureDefaultProgressContainer() ?: return@withLock null else null
                val protection = if (s3 != null) LibraryContainerManager.privateBackupProtection() else null
                if (s3 != null) {
                    val target = CloudTargetPolicy.target(s3.toConfig()) ?: return@withLock null
                    if (target.scheme != "https" || protection!!.any {
                        CloudTargetPolicy.overlaps(target.copy(prefix = target.prefix + "bookProgress"), it)
                    }) return@withLock null
                }
                Captured(BackupConfigurationOwner.currentProgressGeneration(), keys.map { values[it] }, kind, s3, protection)
            } ?: return DefaultProgressCapture.Failure(DefaultProgressFailure.UNSUPPORTED)
            fun verify() {
                try { ownerGuard() } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { throw DefaultProgressRevokedException() }
                val current = try { BackupConfigurationOwner.withLock {
                    val values = prefs.all
                    BackupConfigurationOwner.currentProgressGeneration() == captured.generation &&
                        captured.raw == keys.map { values[it] } &&
                        (captured.s3 == null ||
                            CloudTargetPolicy.sameRoute(captured.s3, S3ContainerManager.captureDefaultProgressContainer()) &&
                            captured.protection == LibraryContainerManager.privateBackupProtection())
                } } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { throw DefaultProgressRevokedException() }
                if (!current) throw DefaultProgressRevokedException()
            }
            verify()
            val transport = if (captured.kind == CloudStorageType.S3)
                s3Backend.defaultProgressTransport(checkNotNull(captured.s3), ::verify)
            else webDavBackend.captureDefaultProgressTransport(::verify)
            verify()
            return DefaultProgressCapture.Captured(
                DefaultProgressSession(path, name, author, transport, ::verify, conditionalWritesVerified)
            )
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return DefaultProgressCapture.Failure(DefaultProgressFailure.REVOKED) }
    }

    suspend fun uploadBookProgress(book: Book, toast: Boolean = false, onSuccess: (() -> Unit)? = null) {
        if (!AppConfig.syncBookProgress || !NetworkUtils.isAvailable() || !selectBackend().isOk) return
        try {
            val bookProgress = BookProgress(book)
            val json = GSON.toJson(bookProgress)
            storage(S3ContainerScope.DEFAULT).upload(getProgressPath(book.name, book.author), json.toByteArray(), "application/json")
            book.syncTime = System.currentTimeMillis()
            onSuccess?.invoke()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            io.legado.app.constant.AppLog.put("上传进度失败\n${e.localizedMessage}", e, toast)
        }
    }

    suspend fun uploadBookProgress(bookProgress: BookProgress, onSuccess: (() -> Unit)? = null) {
        if (!AppConfig.syncBookProgress || !NetworkUtils.isAvailable() || !selectBackend().isOk) return
        val json = GSON.toJson(bookProgress)
        storage(S3ContainerScope.DEFAULT).upload(getProgressPath(bookProgress.name, bookProgress.author), json.toByteArray(), "application/json")
        onSuccess?.invoke()
    }

    suspend fun getBookProgress(book: Book): BookProgress? {
        val path = getProgressPath(book.name, book.author)
        kotlin.runCatching {
            val byteArray = storage(S3ContainerScope.DEFAULT).download(path)
            val json = String(byteArray)
            if (json.isJson()) {
                return GSON.fromJsonObject<BookProgress>(json).getOrNull()
            }
        }.onFailure {
            currentCoroutineContext().ensureActive()
            io.legado.app.constant.AppLog.put("获取书籍进度失败\n${it.localizedMessage}", it)
        }
        return null
    }

    suspend fun downloadAllBookProgress() {
        if (!NetworkUtils.isAvailable() || !selectBackend().isOk) return
        val files = storage(S3ContainerScope.DEFAULT).listFiles(BOOK_PROGRESS_DIR)
        val map = files.associateBy { it.displayName }
        appDb.bookDao.all.forEach { book ->
            val file = map[getProgressFileName(book.name, book.author)] ?: return@forEach
            if (file.lastModify <= book.syncTime) return@forEach
            getBookProgress(book)?.let { progress ->
                if (progress.durChapterIndex > book.durChapterIndex ||
                    (progress.durChapterIndex == book.durChapterIndex && progress.durChapterPos > book.durChapterPos)
                ) {
                    book.durChapterIndex = progress.durChapterIndex
                    book.durChapterPos = progress.durChapterPos
                    book.durChapterTitle = progress.durChapterTitle
                    book.durChapterTime = progress.durChapterTime
                    book.syncTime = System.currentTimeMillis()
                    appDb.bookDao.update(book)
                }
            }
        }
    }

    private suspend fun listZipFiles(
        path: String,
        backend: CloudStorageBackend,
        emptyOnError: Boolean = false
    ): List<CloudStorageFile> {
        if (!NetworkUtils.isAvailable()) {
            if (emptyOnError) return emptyList()
            throw NoStackTraceException("Network unavailable")
        }
        val files = runCatching {
            backend.listFiles(path)
        }.getOrElse {
            if (it is ObjectNotFoundException) {
                emptyList()
            } else {
                throw it
            }
        }
        return files.filter { !it.isDir && it.displayName.endsWith(".zip", ignoreCase = true) }
    }

    private suspend fun uploadZip(path: String, remoteDirName: String, zipFile: File, backend: CloudStorageBackend) {
        ensureNetwork()
        val fileName = "${remoteDirName.trimEnd('/').removeSuffix(".zip")}.zip"
        backend.makeDir(path)
        backend.upload(path + fileName, zipFile)
    }

    private suspend fun downloadZip(path: String, remoteDirName: String, zipFile: File, backend: CloudStorageBackend) {
        ensureNetwork()
        val fileName = "${remoteDirName.trimEnd('/').removeSuffix(".zip")}.zip"
        backend.downloadTo(path + fileName, zipFile, true)
    }

    private suspend fun deleteZip(path: String, remoteDirName: String, backend: CloudStorageBackend) {
        ensureNetwork()
        val fileName = "${remoteDirName.trimEnd('/').removeSuffix(".zip")}.zip"
        backend.delete(path + fileName)
    }

    private fun storage(scope: S3ContainerScope): CloudStorageBackend {
        return if (type == CloudStorageType.S3) {
            S3CloudStorageBackend(scope)
        } else {
            selectBackend()
        }
    }

    private fun scopedBackend(defaultScope: S3ContainerScope, containerId: String?, scope: String?): CloudStorageBackend {
        if (type != CloudStorageType.S3) return selectBackend()
        val targetScope = scope?.let { S3ContainerScope.from(it) } ?: defaultScope
        return S3CloudStorageBackend(targetScope, containerId)
    }

    private suspend fun backupFiles(): List<CloudStorageFile> {
        return if (type == CloudStorageType.S3) {
            scanBackupFiles()
        } else {
            storage(S3ContainerScope.MAIN_BACKUP).listFiles("")
                .filter { it.displayName.startsWith("backup") }
        }
    }

    private suspend fun findBackupLocation(fileName: String): S3BackupIndexItem? {
        return scanBackupIndexItems().firstOrNull { it.fileName == fileName }
    }

    private suspend fun scanBackupFiles(): List<CloudStorageFile> {
        return scanBackupIndexItems().map {
            CloudStorageFile(it.fileName, it.fileName, it.size, it.time, false)
        }
    }

    private suspend fun scanBackupIndexItems(): List<S3BackupIndexItem> {
        if (type != CloudStorageType.S3) return emptyList()
        return S3ContainerManager.listContainers().filter { it.enabled }.flatMap { container ->
            runCatching {
                s3Backend.listFiles(container.id, "")
                    .filter { it.displayName.startsWith("backup") }
                    .map { file ->
                        S3BackupIndexItem(file.displayName, file.lastModify, file.size, container.id)
                    }
            }.getOrDefault(emptyList())
        }
    }
    private fun getThemeTypePath(isNightTheme: Boolean): String = THEMES_DIR + if (isNightTheme) "night/" else "day/"
    private fun getNavigationBarTypePath(isNightTheme: Boolean): String = NAVIGATION_BARS_DIR + if (isNightTheme) "night/" else "day/"
    private fun getTopBarTypePath(isNightTheme: Boolean): String = TOP_BARS_DIR + if (isNightTheme) "night/" else "day/"
    private fun getCoverCollectionTypePath(isNightTheme: Boolean): String = COVER_COLLECTIONS_DIR + if (isNightTheme) "night/" else "day/"

    private fun getProgressPath(name: String, author: String): String = BOOK_PROGRESS_DIR + getProgressFileName(name, author)

    private fun getProgressFileName(name: String, author: String): String {
        return UrlUtil.replaceReservedChar("${name}_${author}".normalizeFileName()) + ".json"
    }

    private fun ensureNetwork() {
        if (!NetworkUtils.isAvailable()) throw NoStackTraceException("Network unavailable")
    }
}

