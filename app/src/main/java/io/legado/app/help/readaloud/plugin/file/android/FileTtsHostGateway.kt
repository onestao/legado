package io.legado.app.help.readaloud.plugin.file.android

import android.content.Context
import io.legado.app.help.readaloud.plugin.file.DefaultFileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.FilePluginHttpTransport
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FilePluginSource
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsEngineProvider
import io.legado.app.help.readaloud.plugin.file.FileTtsManagedPluginLimits
import io.legado.app.help.readaloud.plugin.file.FileTtsPackageLoader
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRepository
import io.legado.app.help.readaloud.plugin.file.FileTtsRenderLimits
import io.legado.app.help.readaloud.plugin.file.FileTtsSecretWriteExpectation
import io.legado.app.help.readaloud.plugin.file.FileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.freezeList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class FileTtsSecretHealthStatus {
    NO_SECRETS_CONFIGURED,
    HEALTHY,
    KEY_UNAVAILABLE,
    KEY_INVALIDATED,
    SLOT_MISSING,
    CIPHERTEXT_CORRUPTED
}

data class FileTtsSecretHealthReport(
    val pluginId: FilePluginId,
    val status: FileTtsSecretHealthStatus,
    val requiresKeyReset: Boolean,
    val keyResetToken: FileTtsKeyResetToken?,
    val message: String
)

internal class DevGatewayComponents(
    val changeSignalFactory: FileTtsDevChangeSignalFactory,
    val scheduler: FileTtsTaskScheduler,
    val scanConfig: FileTtsDevScanConfig
)

/**
 * Single shared gateway implementation reused by both [FileTtsManualHostGateway] (normal
 * `IMPORTED`-only mode with zero dev-watcher instantiation or side effects) and
 * [FileTtsHostGateway] (full mode composing the foreground dev directory watcher).
 */
internal class FileTtsGatewayCore private constructor(
    val layout: FileTtsStorageLayout,
    private val writerGate: FileTtsWriterGate,
    private val fencedStorage: FencedFileTtsStoragePort,
    private val repository: FileTtsPluginRepository,
    private val secretStore: EncryptedFileTtsSecretStore,
    val manualImporter: FileTtsManualImporter,
    val devWatcher: FileTtsDevDirectoryWatcher?,
    private val scheduler: FileTtsTaskScheduler?,
    private val changeSignalFactory: FileTtsDevChangeSignalFactory?,
    private val allowedSource: FilePluginSource?,
    private val isMainThread: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val closeDrainTimeoutMs: Long
) : Closeable {

    private val closed = AtomicBoolean(false)

    // ---- Read-only queries (lock-free, safe after open) ----

    fun listPluginStates(): List<FileTtsPluginRecordState> {
        val all = repository.listPluginStates()
        val scope = allowedSource ?: return all
        return freezeList(all.filter { it.pluginId.source == scope })
    }

    fun getPluginState(pluginId: FilePluginId): FileTtsPluginRecordState? {
        if (!isAllowedSource(pluginId)) return null
        return repository.getPluginState(pluginId)
    }

    fun getProvider(pluginId: FilePluginId): FileTtsEngineProvider? {
        if (!isAllowedSource(pluginId)) return null
        return repository.getProvider(pluginId)
    }

    fun getProviderByEngineCode(engineCode: String): FileTtsEngineProvider? {
        val provider = repository.getProviderByEngineCode(engineCode) ?: return null
        val scope = allowedSource
        if (scope != null && provider.currentSnapshot().pluginId.source != scope) {
            return null
        }
        return provider
    }

    fun currentCacheIdentity(pluginId: FilePluginId): FileTtsCacheIdentity? {
        if (!isAllowedSource(pluginId)) return null
        return repository.currentCacheIdentity(pluginId)
    }

    fun recentDiagnostics(): List<String> = repository.recentDiagnostics()

    fun lastRecoveryEvents(): List<String> = repository.lastRecoveryEvents()

    fun secretSlotCount(): Int {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "读取凭据槽计数")
        return secretStore.listSlotRefs().size
    }

    fun isClosed(): Boolean = closed.get() || writerGate.isClosed()

    fun isFullyClosed(): Boolean = closed.get() && writerGate.isLeaseReleased()

    fun awaitClosed(timeoutMs: Long): Boolean = writerGate.awaitLeaseReleased(timeoutMs)

    // ---- Guarded repository mutations ----

    fun updateNonSecretConfig(
        pluginId: FilePluginId,
        values: Map<String, String>
    ): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "更新插件普通配置")
        requireAllowedSource(pluginId, "更新插件普通配置")
        return writerGate.withWriteGuard("更新插件普通配置") {
            repository.updateNonSecretConfig(pluginId, values)
        }
    }

    fun replaceSecrets(
        expectation: FileTtsSecretWriteExpectation,
        secrets: Map<String, String>
    ): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "整批保存插件凭据")
        requireAllowedSource(expectation.pluginId, "整批保存插件凭据")
        return writerGate.withWriteGuard("整批保存插件凭据") {
            repository.replaceSecrets(expectation, secrets)
        }
    }

    fun clearSecrets(expectation: FileTtsSecretWriteExpectation): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "清空插件凭据")
        requireAllowedSource(expectation.pluginId, "清空插件凭据")
        return writerGate.withWriteGuard("清空插件凭据") {
            repository.clearSecrets(expectation)
        }
    }

    fun rollback(pluginId: FilePluginId, expectedGeneration: Long): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "回滚文件插件")
        requireAllowedSource(pluginId, "回滚文件插件")
        return writerGate.withWriteGuard("回滚文件插件") {
            val watcher = devWatcher
            val previousCache = if (watcher != null) repository.currentCacheIdentity(pluginId) else null
            val updated = repository.rollback(pluginId, expectedGeneration)
            watcher?.onPluginRolledBack(pluginId, updated, previousCache)
            updated
        }
    }

    fun disable(pluginId: FilePluginId, reason: String = "用户已禁用"): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "禁用文件插件")
        requireAllowedSource(pluginId, "禁用文件插件")
        return writerGate.withWriteGuard("禁用文件插件") {
            val updated = repository.disable(pluginId, reason)
            devWatcher?.onPluginMutatedExternally(pluginId)
            updated
        }
    }

    fun enable(pluginId: FilePluginId): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "启用文件插件")
        requireAllowedSource(pluginId, "启用文件插件")
        return writerGate.withWriteGuard("启用文件插件") {
            val updated = repository.enable(pluginId)
            devWatcher?.onPluginMutatedExternally(pluginId)
            updated
        }
    }

    fun remove(pluginId: FilePluginId): Boolean {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "移除文件插件")
        requireAllowedSource(pluginId, "移除文件插件")
        return writerGate.withWriteGuard("移除文件插件") {
            val removed = repository.remove(pluginId)
            if (removed) {
                devWatcher?.onPluginMutatedExternally(pluginId)
            }
            removed
        }
    }

    fun diagnoseSecretHealth(pluginId: FilePluginId): FileTtsSecretHealthReport {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "检查插件凭据状态")
        requireAllowedSource(pluginId, "检查插件凭据状态")
        val (_, slotRef) = repository.inspectCurrentSecretSlot(pluginId)
            ?: return FileTtsSecretHealthReport(
                pluginId = pluginId,
                status = FileTtsSecretHealthStatus.NO_SECRETS_CONFIGURED,
                requiresKeyReset = false,
                keyResetToken = null,
                message = "未找到插件记录"
            )
        if (slotRef.isNullOrBlank()) {
            return FileTtsSecretHealthReport(
                pluginId = pluginId,
                status = FileTtsSecretHealthStatus.NO_SECRETS_CONFIGURED,
                requiresKeyReset = false,
                keyResetToken = null,
                message = "未配置凭据"
            )
        }
        val keyGenBefore = secretStore.currentKeyGeneration()
        return try {
            secretStore.readSlot(slotRef)
            FileTtsSecretHealthReport(
                pluginId = pluginId,
                status = FileTtsSecretHealthStatus.HEALTHY,
                requiresKeyReset = false,
                keyResetToken = null,
                message = "凭据可读"
            )
        } catch (e: FileTtsAdapterException) {
            when (e.errorCode) {
                FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED ->
                    FileTtsSecretHealthReport(
                        pluginId = pluginId,
                        status = FileTtsSecretHealthStatus.KEY_INVALIDATED,
                        requiresKeyReset = true,
                        keyResetToken = FileTtsKeyResetToken(keyGenBefore),
                        message = "共享凭据密钥已永久失效，需重置密钥并重新配置凭据"
                    )
                FileTtsAdapterErrorCode.SECRET_SLOT_MISSING ->
                    FileTtsSecretHealthReport(
                        pluginId = pluginId,
                        status = FileTtsSecretHealthStatus.SLOT_MISSING,
                        requiresKeyReset = false,
                        keyResetToken = null,
                        message = "凭据槽缺失，需重新配置凭据"
                    )
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED ->
                    FileTtsSecretHealthReport(
                        pluginId = pluginId,
                        status = FileTtsSecretHealthStatus.CIPHERTEXT_CORRUPTED,
                        requiresKeyReset = false,
                        keyResetToken = null,
                        message = "凭据密文损坏，需重新配置凭据"
                    )
                else ->
                    FileTtsSecretHealthReport(
                        pluginId = pluginId,
                        status = FileTtsSecretHealthStatus.KEY_UNAVAILABLE,
                        requiresKeyReset = false,
                        keyResetToken = null,
                        message = "凭据密钥暂不可用"
                    )
            }
        } catch (_: Throwable) {
            FileTtsSecretHealthReport(
                pluginId = pluginId,
                status = FileTtsSecretHealthStatus.KEY_UNAVAILABLE,
                requiresKeyReset = false,
                keyResetToken = null,
                message = "凭据读取暂时失败"
            )
        }
    }

    fun resetInvalidatedSecretKey(resetToken: FileTtsKeyResetToken) {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "重置失效凭据密钥")
        writerGate.withWriteGuard("重置失效凭据密钥") {
            secretStore.resetInvalidatedKey(resetToken)
        }
    }

    suspend fun beginManualImportAsync(
        docRef: FileTtsDocumentRef?,
        expectedPluginId: FilePluginId? = null,
        replaceToken: String? = null
    ): FileTtsManualImportSession = withContext(ioDispatcher) {
        manualImporter.beginImport(docRef, expectedPluginId = expectedPluginId, replaceToken = replaceToken)
    }

    suspend fun confirmManualImportAsync(
        token: String,
        allowReauthorization: Boolean = false
    ): FileTtsPluginRecordState = withContext(ioDispatcher) {
        manualImporter.confirmImport(token, allowReauthorization = allowReauthorization)
    }

    suspend fun refreshDevAsync(pluginId: FilePluginId? = null) = withContext(ioDispatcher) {
        devWatcher?.refreshNow(pluginId)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Acquire close cleanup ticket BEFORE markClosing()/beginClose() so the root writer lease
        // stays held until staging discard and optional dev watcher teardown complete.
        val closeTicket = writerGate.acquireCloseCleanupTicket()
        writerGate.setBeforeLeaseReleaseHook {
            // Defer repository.close() until closeTicket and all in-flight writers exit so
            // applyImport's finally block still deletes its staging copy before lease release.
            runCatching { repository.close() }
        }
        writerGate.markClosing()
        val watcherCleanup = devWatcher?.let { runCatching { it.beginCloseForGateway() }.getOrNull() }
        val importerCleanup = runCatching { manualImporter.beginCloseForGateway() }.getOrNull()
        for (state in repository.listPluginStates()) {
            runCatching { repository.getProvider(state.pluginId)?.release() }
        }
        runCatching { secretStore.close() }
        changeSignalFactory?.let { runCatching { it.shutdown() } }
        scheduler?.let { runCatching { it.shutdown() } }
        val onMain = isMainThread()
        CLOSE_CLEANUP_EXECUTOR.execute {
            try {
                closeTicket.useForCleanup {
                    if (importerCleanup != null) {
                        runCatching { importerCleanup.run() }
                    }
                    if (watcherCleanup != null) {
                        runCatching { watcherCleanup.run() }
                    }
                    // Delete any owned staging .pkg written by an in-flight preflight before close
                    // registered it in pendingSessions. Never scans disk or runs on main thread.
                    runCatching { fencedStorage.deleteTrackedStagingFiles() }
                }
            } finally {
                closeTicket.release()
            }
        }
        writerGate.beginClose(
            drainTimeoutMs = if (onMain) 0L else closeDrainTimeoutMs,
            isMainThread = onMain
        )
    }

    private fun isAllowedSource(pluginId: FilePluginId): Boolean {
        val scope = allowedSource ?: return true
        return pluginId.source == scope
    }

    private fun requireAllowedSource(pluginId: FilePluginId, operation: String) {
        if (!isAllowedSource(pluginId)) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE,
                "普通文件模式仅支持 IMPORTED 来源插件，拒绝$operation"
            )
        }
    }

    private fun ensureOpen() {
        if (closed.get() || writerGate.isClosed()) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件网关已关闭")
        }
    }

    companion object {
        const val DEFAULT_CLOSE_DRAIN_TIMEOUT_MS = 2_000L
        private val closeSeq = AtomicInteger(0)
        private val CLOSE_CLEANUP_EXECUTOR = ThreadPoolExecutor(
            4,
            4,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { runnable ->
            Thread(runnable, "file-tts-gateway-close-${closeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        fun openCore(
            baseRootDir: File,
            transport: FilePluginHttpTransport,
            keyProvider: FileTtsSecretKeyProvider,
            documentAccess: FileTtsDocumentAccess,
            devConfig: DevGatewayComponents?,
            clock: FileTtsClock,
            isMainThread: () -> Boolean,
            loader: FileTtsPackageLoader,
            renderLimits: FileTtsRenderLimits,
            limits: FileTtsManagedPluginLimits,
            secretLimits: FileTtsSecretStoreLimits,
            storage: FileTtsStoragePort,
            preflightTtlMs: Long = FileTtsManualImporter.DEFAULT_PREFLIGHT_TTL_MS,
            ioDispatcher: CoroutineDispatcher,
            closeDrainTimeoutMs: Long
        ): FileTtsGatewayCore {
            FileTtsSanitizer.requireOffMainThread(isMainThread, "打开文件插件网关")
            val layout = FileTtsStorageLayout(baseRootDir)
            // Acquire single-writer lease BEFORE touching repository, secrets, or optional dev-bindings dirs.
            val lease = FileTtsRootWriterLease.acquire(layout.baseRootDir)
            val gate = FileTtsWriterGate(lease)
            val fencedStorage = FencedFileTtsStoragePort(storage, gate, stagingDir = File(layout.repoDir, "staging"))
            try {
                val secretStore = EncryptedFileTtsSecretStore(
                    secretsDir = layout.secretsDir,
                    keyProvider = keyProvider,
                    storage = fencedStorage,
                    limits = secretLimits,
                    isMainThread = isMainThread,
                    writerGate = gate
                )
                val repository = FileTtsPluginRepository(
                    rootDir = layout.repoDir,
                    transport = transport,
                    secretStore = secretStore,
                    loader = loader,
                    renderLimits = renderLimits,
                    limits = limits,
                    storage = fencedStorage
                )
                val manualImporter = FileTtsManualImporter(
                    repository = repository,
                    documentAccess = documentAccess,
                    clock = clock,
                    isMainThread = isMainThread,
                    preflightTtlMs = preflightTtlMs,
                    writerGate = gate
                )
                val devWatcher = if (devConfig != null) {
                    val bindingStore = FileTtsDevBindingStore(
                        bindingsDir = layout.devBindingsDir,
                        storage = fencedStorage
                    )
                    FileTtsDevDirectoryWatcher(
                        repository = repository,
                        bindingStore = bindingStore,
                        documentAccess = documentAccess,
                        changeSignalFactory = devConfig.changeSignalFactory,
                        clock = clock,
                        scheduler = devConfig.scheduler,
                        isMainThread = isMainThread,
                        scanConfig = devConfig.scanConfig,
                        writerGate = gate
                    )
                } else {
                    null
                }
                return FileTtsGatewayCore(
                    layout = layout,
                    writerGate = gate,
                    fencedStorage = fencedStorage,
                    repository = repository,
                    secretStore = secretStore,
                    manualImporter = manualImporter,
                    devWatcher = devWatcher,
                    scheduler = devConfig?.scheduler,
                    changeSignalFactory = devConfig?.changeSignalFactory,
                    allowedSource = if (devConfig == null) FilePluginSource.IMPORTED else null,
                    isMainThread = isMainThread,
                    ioDispatcher = ioDispatcher,
                    closeDrainTimeoutMs = closeDrainTimeoutMs
                )
            } catch (t: Throwable) {
                devConfig?.changeSignalFactory?.let { runCatching { it.shutdown() } }
                devConfig?.scheduler?.let { runCatching { it.shutdown() } }
                gate.beginClose(drainTimeoutMs = 0L, isMainThread = true)
                throw t
            }
        }
    }
}

/**
 * Isolated normal-mode host gateway exposing ONLY [FilePluginSource.IMPORTED] manual import,
 * configuration, credential, rollback, and lifecycle capabilities.
 *
 * Guarantees zero dev-mode coupling: never creates [FileTtsDevBindingStore] or
 * [FileTtsDevDirectoryWatcher], never touches `dev-bindings/`, never invokes directory listing,
 * observation, permission acquisition/revocation, or dev events, and leaves any pre-existing
 * `DEV` repository records and bindings untouched.
 */
class FileTtsManualHostGateway private constructor(
    private val core: FileTtsGatewayCore
) : Closeable {

    val layout: FileTtsStorageLayout
        get() = core.layout

    val manualImporter: FileTtsManualImporter
        get() = core.manualImporter

    fun listPluginStates(): List<FileTtsPluginRecordState> = core.listPluginStates()

    fun getPluginState(pluginId: FilePluginId): FileTtsPluginRecordState? = core.getPluginState(pluginId)

    fun getProvider(pluginId: FilePluginId): FileTtsEngineProvider? = core.getProvider(pluginId)

    fun getProviderByEngineCode(engineCode: String): FileTtsEngineProvider? =
        core.getProviderByEngineCode(engineCode)

    fun currentCacheIdentity(pluginId: FilePluginId): FileTtsCacheIdentity? =
        core.currentCacheIdentity(pluginId)

    fun recentDiagnostics(): List<String> = core.recentDiagnostics()

    fun lastRecoveryEvents(): List<String> = core.lastRecoveryEvents()

    fun secretSlotCount(): Int = core.secretSlotCount()

    fun isClosed(): Boolean = core.isClosed()

    fun isFullyClosed(): Boolean = core.isFullyClosed()

    fun awaitClosed(timeoutMs: Long): Boolean = core.awaitClosed(timeoutMs)

    fun updateNonSecretConfig(
        pluginId: FilePluginId,
        values: Map<String, String>
    ): FileTtsPluginRecordState = core.updateNonSecretConfig(pluginId, values)

    fun replaceSecrets(
        expectation: FileTtsSecretWriteExpectation,
        secrets: Map<String, String>
    ): FileTtsPluginRecordState = core.replaceSecrets(expectation, secrets)

    fun clearSecrets(expectation: FileTtsSecretWriteExpectation): FileTtsPluginRecordState =
        core.clearSecrets(expectation)

    fun rollback(pluginId: FilePluginId, expectedGeneration: Long): FileTtsPluginRecordState =
        core.rollback(pluginId, expectedGeneration)

    fun disable(pluginId: FilePluginId, reason: String = "用户已禁用"): FileTtsPluginRecordState =
        core.disable(pluginId, reason)

    fun enable(pluginId: FilePluginId): FileTtsPluginRecordState = core.enable(pluginId)

    fun remove(pluginId: FilePluginId): Boolean = core.remove(pluginId)

    fun diagnoseSecretHealth(pluginId: FilePluginId): FileTtsSecretHealthReport =
        core.diagnoseSecretHealth(pluginId)

    fun resetInvalidatedSecretKey(resetToken: FileTtsKeyResetToken) =
        core.resetInvalidatedSecretKey(resetToken)

    suspend fun beginManualImportAsync(
        docRef: FileTtsDocumentRef?,
        expectedPluginId: FilePluginId? = null,
        replaceToken: String? = null
    ): FileTtsManualImportSession =
        core.beginManualImportAsync(docRef, expectedPluginId = expectedPluginId, replaceToken = replaceToken)

    suspend fun confirmManualImportAsync(
        token: String,
        allowReauthorization: Boolean = false
    ): FileTtsPluginRecordState =
        core.confirmManualImportAsync(token, allowReauthorization = allowReauthorization)

    override fun close() = core.close()

    companion object {
        const val DEFAULT_CLOSE_DRAIN_TIMEOUT_MS = FileTtsGatewayCore.DEFAULT_CLOSE_DRAIN_TIMEOUT_MS

        fun openAndroid(
            context: Context,
            transport: FilePluginHttpTransport,
            loader: FileTtsPackageLoader = FileTtsPackageLoader(),
            renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
            limits: FileTtsManagedPluginLimits = FileTtsManagedPluginLimits(),
            secretLimits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            closeDrainTimeoutMs: Long = DEFAULT_CLOSE_DRAIN_TIMEOUT_MS
        ): FileTtsManualHostGateway {
            val appContext = context.applicationContext
            val rootDir = File(appContext.noBackupFilesDir, FileTtsStorageLayout.DEFAULT_NO_BACKUP_SUBDIR)
            return FileTtsManualHostGateway(
                FileTtsGatewayCore.openCore(
                    baseRootDir = rootDir,
                    transport = transport,
                    keyProvider = AndroidKeystoreSecretKeyProvider(),
                    documentAccess = AndroidSafDocumentAccess(appContext),
                    devConfig = null,
                    clock = SystemFileTtsClock(),
                    isMainThread = AndroidMainThreadChecker::isMainThread,
                    loader = loader,
                    renderLimits = renderLimits,
                    limits = limits,
                    secretLimits = secretLimits,
                    storage = DefaultFileTtsStoragePort(),
                    ioDispatcher = ioDispatcher,
                    closeDrainTimeoutMs = closeDrainTimeoutMs
                )
            )
        }

        fun openForTest(
            baseRootDir: File,
            transport: FilePluginHttpTransport,
            keyProvider: FileTtsSecretKeyProvider,
            documentAccess: FileTtsDocumentAccess,
            clock: FileTtsClock = SystemFileTtsClock(),
            isMainThread: () -> Boolean = { false },
            loader: FileTtsPackageLoader = FileTtsPackageLoader(),
            renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
            limits: FileTtsManagedPluginLimits = FileTtsManagedPluginLimits(),
            secretLimits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
            storage: FileTtsStoragePort = DefaultFileTtsStoragePort(),
            preflightTtlMs: Long = FileTtsManualImporter.DEFAULT_PREFLIGHT_TTL_MS,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            closeDrainTimeoutMs: Long = DEFAULT_CLOSE_DRAIN_TIMEOUT_MS
        ): FileTtsManualHostGateway = FileTtsManualHostGateway(
            FileTtsGatewayCore.openCore(
                baseRootDir = baseRootDir,
                transport = transport,
                keyProvider = keyProvider,
                documentAccess = documentAccess,
                devConfig = null,
                clock = clock,
                isMainThread = isMainThread,
                loader = loader,
                renderLimits = renderLimits,
                limits = limits,
                secretLimits = secretLimits,
                storage = storage,
                preflightTtlMs = preflightTtlMs,
                ioDispatcher = ioDispatcher,
                closeDrainTimeoutMs = closeDrainTimeoutMs
            )
        )
    }
}

/**
 * Explicit host gateway entry point composing G3A repository, encrypted secret store,
 * manual SAF importer, and foreground-only dev directory watcher under a single root writer lease.
 *
 * Encapsulates mutable repository and secret store so callers cannot bypass the close fence,
 * authorization-bound batch secret writes, or dev watcher rollback/lifecycle synchronization.
 */
class FileTtsHostGateway private constructor(
    private val core: FileTtsGatewayCore
) : Closeable {

    val layout: FileTtsStorageLayout
        get() = core.layout

    val manualImporter: FileTtsManualImporter
        get() = core.manualImporter

    val devWatcher: FileTtsDevDirectoryWatcher
        get() = checkNotNull(core.devWatcher) { "FileTtsHostGateway requires devWatcher" }

    // ---- Read-only queries (lock-free, safe after open) ----

    fun listPluginStates(): List<FileTtsPluginRecordState> = core.listPluginStates()

    fun getPluginState(pluginId: FilePluginId): FileTtsPluginRecordState? = core.getPluginState(pluginId)

    fun getProvider(pluginId: FilePluginId): FileTtsEngineProvider? = core.getProvider(pluginId)

    fun getProviderByEngineCode(engineCode: String): FileTtsEngineProvider? =
        core.getProviderByEngineCode(engineCode)

    fun currentCacheIdentity(pluginId: FilePluginId): FileTtsCacheIdentity? =
        core.currentCacheIdentity(pluginId)

    fun recentDiagnostics(): List<String> = core.recentDiagnostics()

    fun lastRecoveryEvents(): List<String> = core.lastRecoveryEvents()

    fun secretSlotCount(): Int = core.secretSlotCount()

    fun isClosed(): Boolean = core.isClosed()

    fun isFullyClosed(): Boolean = core.isFullyClosed()

    fun awaitClosed(timeoutMs: Long): Boolean = core.awaitClosed(timeoutMs)

    // ---- Guarded repository mutations ----

    fun updateNonSecretConfig(
        pluginId: FilePluginId,
        values: Map<String, String>
    ): FileTtsPluginRecordState = core.updateNonSecretConfig(pluginId, values)

    /**
     * Atomically replaces the complete credential map for a plugin bound to [expectation].
     * Never clears the old slot before preparing and committing the replacement slot.
     */
    fun replaceSecrets(
        expectation: FileTtsSecretWriteExpectation,
        secrets: Map<String, String>
    ): FileTtsPluginRecordState = core.replaceSecrets(expectation, secrets)

    /**
     * Explicitly clears all secrets for a plugin bound to [expectation].
     */
    fun clearSecrets(expectation: FileTtsSecretWriteExpectation): FileTtsPluginRecordState =
        core.clearSecrets(expectation)

    fun rollback(pluginId: FilePluginId, expectedGeneration: Long): FileTtsPluginRecordState =
        core.rollback(pluginId, expectedGeneration)

    fun disable(pluginId: FilePluginId, reason: String = "用户已禁用"): FileTtsPluginRecordState =
        core.disable(pluginId, reason)

    fun enable(pluginId: FilePluginId): FileTtsPluginRecordState = core.enable(pluginId)

    fun remove(pluginId: FilePluginId): Boolean = core.remove(pluginId)

    /**
     * Checks ONLY the plugin's currently referenced encrypted credential slot.
     * Never scans the secrets directory, never creates a key, never deletes slots, and never
     * infers permanent shared-key invalidation from transient errors or single-slot corruption.
     */
    fun diagnoseSecretHealth(pluginId: FilePluginId): FileTtsSecretHealthReport =
        core.diagnoseSecretHealth(pluginId)

    /**
     * Explicit serialized recovery step for a confirmed permanently invalidated shared Keystore key.
     * Rejects stale tokens and refuses to destroy a currently healthy shared key.
     */
    fun resetInvalidatedSecretKey(resetToken: FileTtsKeyResetToken) =
        core.resetInvalidatedSecretKey(resetToken)

    suspend fun beginManualImportAsync(
        docRef: FileTtsDocumentRef?,
        expectedPluginId: FilePluginId? = null,
        replaceToken: String? = null
    ): FileTtsManualImportSession =
        core.beginManualImportAsync(docRef, expectedPluginId = expectedPluginId, replaceToken = replaceToken)

    suspend fun confirmManualImportAsync(
        token: String,
        allowReauthorization: Boolean = false
    ): FileTtsPluginRecordState =
        core.confirmManualImportAsync(token, allowReauthorization = allowReauthorization)

    suspend fun refreshDevAsync(pluginId: FilePluginId? = null) = core.refreshDevAsync(pluginId)

    /**
     * Permanently fences new writes, invalidates in-flight scans, shuts down observers/schedulers,
     * and releases the root writer lease ONLY once all in-flight writes have exited.
     *
     * Safe to invoke from any thread (including main thread and listener callbacks).
     */
    override fun close() = core.close()

    companion object {
        const val DEFAULT_CLOSE_DRAIN_TIMEOUT_MS = FileTtsGatewayCore.DEFAULT_CLOSE_DRAIN_TIMEOUT_MS

        fun openAndroid(
            context: Context,
            transport: FilePluginHttpTransport,
            loader: FileTtsPackageLoader = FileTtsPackageLoader(),
            renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
            limits: FileTtsManagedPluginLimits = FileTtsManagedPluginLimits(),
            secretLimits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
            scanConfig: FileTtsDevScanConfig = FileTtsDevScanConfig(),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            closeDrainTimeoutMs: Long = DEFAULT_CLOSE_DRAIN_TIMEOUT_MS
        ): FileTtsHostGateway {
            val appContext = context.applicationContext
            val rootDir = File(appContext.noBackupFilesDir, FileTtsStorageLayout.DEFAULT_NO_BACKUP_SUBDIR)
            return FileTtsHostGateway(
                FileTtsGatewayCore.openCore(
                    baseRootDir = rootDir,
                    transport = transport,
                    keyProvider = AndroidKeystoreSecretKeyProvider(),
                    documentAccess = AndroidSafDocumentAccess(appContext),
                    devConfig = DevGatewayComponents(
                        changeSignalFactory = AndroidSafChangeSignalFactory(appContext),
                        scheduler = DefaultFileTtsTaskScheduler(),
                        scanConfig = scanConfig
                    ),
                    clock = SystemFileTtsClock(),
                    isMainThread = AndroidMainThreadChecker::isMainThread,
                    loader = loader,
                    renderLimits = renderLimits,
                    limits = limits,
                    secretLimits = secretLimits,
                    storage = DefaultFileTtsStoragePort(),
                    ioDispatcher = ioDispatcher,
                    closeDrainTimeoutMs = closeDrainTimeoutMs
                )
            )
        }

        fun openForTest(
            baseRootDir: File,
            transport: FilePluginHttpTransport,
            keyProvider: FileTtsSecretKeyProvider,
            documentAccess: FileTtsDocumentAccess,
            changeSignalFactory: FileTtsDevChangeSignalFactory,
            clock: FileTtsClock = SystemFileTtsClock(),
            scheduler: FileTtsTaskScheduler = DefaultFileTtsTaskScheduler(),
            isMainThread: () -> Boolean = { false },
            loader: FileTtsPackageLoader = FileTtsPackageLoader(),
            renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
            limits: FileTtsManagedPluginLimits = FileTtsManagedPluginLimits(),
            secretLimits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
            scanConfig: FileTtsDevScanConfig = FileTtsDevScanConfig(),
            storage: FileTtsStoragePort = DefaultFileTtsStoragePort(),
            preflightTtlMs: Long = FileTtsManualImporter.DEFAULT_PREFLIGHT_TTL_MS,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            closeDrainTimeoutMs: Long = DEFAULT_CLOSE_DRAIN_TIMEOUT_MS
        ): FileTtsHostGateway = FileTtsHostGateway(
            FileTtsGatewayCore.openCore(
                baseRootDir = baseRootDir,
                transport = transport,
                keyProvider = keyProvider,
                documentAccess = documentAccess,
                devConfig = DevGatewayComponents(
                    changeSignalFactory = changeSignalFactory,
                    scheduler = scheduler,
                    scanConfig = scanConfig
                ),
                clock = clock,
                isMainThread = isMainThread,
                loader = loader,
                renderLimits = renderLimits,
                limits = limits,
                secretLimits = secretLimits,
                storage = storage,
                preflightTtlMs = preflightTtlMs,
                ioDispatcher = ioDispatcher,
                closeDrainTimeoutMs = closeDrainTimeoutMs
            )
        )
    }
}
