package io.legado.app.help.readaloud.plugin.file.android

import io.legado.app.help.readaloud.plugin.file.FileEngineId
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FilePluginSource
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsOrigin
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginException
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordStatus
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRepository
import io.legado.app.help.readaloud.plugin.file.FileTtsPreflightKind
import io.legado.app.help.readaloud.plugin.file.FileTtsPreflightReport
import io.legado.app.help.readaloud.plugin.file.FileTtsReauthReason
import io.legado.app.help.readaloud.plugin.file.freezeSet
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground scan timing and safety bounds for [FileTtsDevDirectoryWatcher].
 *
 * Defaults:
 * - Debounce after a SAF `ContentObserver` hint: 300 ms
 * - Bounded periodic foreground check: 3,000 ms
 * - Expected detection-to-apply latency: ~300–600 ms when notified; <= ~3.5 s when unnotified.
 */
class FileTtsDevScanConfig(
    val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    val periodicCheckIntervalMs: Long = DEFAULT_PERIODIC_CHECK_INTERVAL_MS,
    val maxChildrenScanned: Int = DEFAULT_MAX_CHILDREN_SCANNED,
    val previewTtlMs: Long = DEFAULT_PREVIEW_TTL_MS
) {
    init {
        require(debounceMs >= 0L) { "debounceMs must be non-negative" }
        require(periodicCheckIntervalMs >= 100L) { "periodicCheckIntervalMs must be >= 100ms" }
        require(maxChildrenScanned in 1..1024) { "maxChildrenScanned must be in 1..1024" }
        require(previewTtlMs > 0L) { "previewTtlMs must be positive" }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 300L
        const val DEFAULT_PERIODIC_CHECK_INTERVAL_MS = 3_000L
        const val DEFAULT_MAX_CHILDREN_SCANNED = 128
        const val DEFAULT_PREVIEW_TTL_MS = 5 * 60 * 1000L
    }
}

enum class FileTtsDevEventType {
    BINDING_CREATED,
    BINDING_UPDATED,
    AUTO_RELOADED,
    NO_CHANGE,
    REAUTH_REQUIRED,
    MANUAL_CONFIRMATION_REQUIRED,
    INVALID_CANDIDATE_KEPT_PREVIOUS,
    READ_ERROR_KEPT_PREVIOUS,
    SOURCE_MISSING_KEPT_PREVIOUS,
    DOCUMENT_IDENTITY_CHANGED,
    PERMISSION_REVOKED,
    PAUSED_AFTER_ROLLBACK,
    PAUSED_PERSISTENCE_FAILED,
    PAUSED_STATE_MISMATCH,
    RESUMED_TRACKING,
    UNBOUND
}

/**
 * Sanitized event emitted to G4. Contains zero credentials, zero manifest bodies, and zero raw URIs.
 */
class FileTtsDevEvent(
    val eventType: FileTtsDevEventType,
    val bindingId: String?,
    val pluginId: FilePluginId?,
    val engineId: FileEngineId?,
    val previousCacheIdentity: FileTtsCacheIdentity?,
    val currentCacheIdentity: FileTtsCacheIdentity?,
    val displayName: String?,
    val version: String?,
    val preflightKind: FileTtsPreflightKind?,
    reauthReasons: Set<FileTtsReauthReason> = emptySet(),
    removedSpeakers: Set<String> = emptySet(),
    addedSpeakers: Set<String> = emptySet(),
    removedConfigKeys: Set<String> = emptySet(),
    addedConfigKeys: Set<String> = emptySet(),
    val pendingConfirmationToken: String? = null,
    val message: String,
    val timestampMs: Long
) {
    val reauthReasons: Set<FileTtsReauthReason> = freezeSet(reauthReasons)
    val removedSpeakers: Set<String> = freezeSet(removedSpeakers)
    val addedSpeakers: Set<String> = freezeSet(addedSpeakers)
    val removedConfigKeys: Set<String> = freezeSet(removedConfigKeys)
    val addedConfigKeys: Set<String> = freezeSet(addedConfigKeys)

    override fun toString(): String =
        "FileTtsDevEvent(type=$eventType, pluginId=$pluginId, version=$version, " +
            "prev=${previousCacheIdentity?.generation}, curr=${currentCacheIdentity?.generation}, msg=$message)"
}

data class DevDirectoryCandidate(
    val documentId: String,
    val displayName: String,
    val lastModifiedMs: Long?,
    val reportedSizeBytes: Long?
) {
    override fun toString(): String =
        "DevDirectoryCandidate(idHash=${FileTtsSanitizer.hashOpaqueRef(documentId)}, name=$displayName, size=$reportedSizeBytes)"
}

data class DevBindPreview(
    val previewToken: String,
    val treeRef: FileTtsTreeRef,
    val documentId: String,
    val displayName: String,
    val preflightReport: FileTtsPreflightReport,
    val permissionGrant: FileTtsDirectoryPermissionGrant,
    val isRebind: Boolean
) {
    override fun toString(): String =
        "DevBindPreview(name=$displayName, kind=${preflightReport.kind}, pluginId=${preflightReport.pluginId}, mode=${permissionGrant.mode}, rebind=$isRebind)"
}

class DevPendingConfirmationSummary(
    val token: String,
    val bindingId: String,
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val displayName: String,
    val kind: FileTtsPreflightKind,
    val version: String,
    val targetOrigin: FileTtsOrigin,
    allowedTargetOrigins: Set<FileTtsOrigin>,
    secretKeys: Set<String>,
    reauthReasons: Set<FileTtsReauthReason>,
    removedSpeakers: Set<String>,
    addedSpeakers: Set<String>,
    removedConfigKeys: Set<String>,
    addedConfigKeys: Set<String>,
    val currentCacheIdentity: FileTtsCacheIdentity?,
    val requiresExplicitReauth: Boolean,
    val expiresAtMs: Long
) {
    val allowedTargetOrigins: Set<FileTtsOrigin> = freezeSet(allowedTargetOrigins)
    val secretKeys: Set<String> = freezeSet(secretKeys)
    val reauthReasons: Set<FileTtsReauthReason> = freezeSet(reauthReasons)
    val removedSpeakers: Set<String> = freezeSet(removedSpeakers)
    val addedSpeakers: Set<String> = freezeSet(addedSpeakers)
    val removedConfigKeys: Set<String> = freezeSet(removedConfigKeys)
    val addedConfigKeys: Set<String> = freezeSet(addedConfigKeys)

    override fun toString(): String =
        "DevPendingConfirmationSummary(pluginId=$pluginId, kind=$kind, version=$version, target=$targetOrigin, reauth=$requiresExplicitReauth, expiresAtMs=$expiresAtMs)"
}

/**
 * Foreground-only dev directory watcher and explicit binder for `DEV` file TTS plugins.
 *
 * Locking discipline:
 * - `stateLock`: STRICTLY in-memory only (microseconds). Never performs disk I/O, SAF calls,
 *   observer registration, or `discardPreflight`.
 * - `bindingPersistLock`: serializes all `bindingStore.saveSnapshot` writes (always outside `stateLock`).
 * - `treeGrantLockFor(treeUri)`: serializes `acquireDirectoryPermission` and `releaseDirectoryPermission`
 *   per directory URI (always outside `stateLock`, never on main thread).
 */
class FileTtsDevDirectoryWatcher internal constructor(
    private val repository: FileTtsPluginRepository,
    private val bindingStore: FileTtsDevBindingStore,
    private val documentAccess: FileTtsDocumentAccess,
    private val changeSignalFactory: FileTtsDevChangeSignalFactory,
    private val clock: FileTtsClock = SystemFileTtsClock(),
    private val scheduler: FileTtsTaskScheduler = DefaultFileTtsTaskScheduler(),
    private val isMainThread: () -> Boolean = { false },
    val scanConfig: FileTtsDevScanConfig = FileTtsDevScanConfig(),
    private val writerGate: FileTtsWriterGate? = null
) {
    constructor(
        repository: FileTtsPluginRepository,
        bindingStore: FileTtsDevBindingStore,
        documentAccess: FileTtsDocumentAccess,
        changeSignalFactory: FileTtsDevChangeSignalFactory,
        clock: FileTtsClock = SystemFileTtsClock(),
        scheduler: FileTtsTaskScheduler = DefaultFileTtsTaskScheduler(),
        isMainThread: () -> Boolean = { false },
        scanConfig: FileTtsDevScanConfig = FileTtsDevScanConfig()
    ) : this(
        repository,
        bindingStore,
        documentAccess,
        changeSignalFactory,
        clock,
        scheduler,
        isMainThread,
        scanConfig,
        writerGate = null
    )

    private val stateLock = Any()
    private val bindingPersistLock = Any()
    private val observerSyncLock = Any()
    private val diagnosticsLock = Any()
    private val treeGrantLocks = ConcurrentHashMap<String, Any>()

    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val bindingStoreReady = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)
    private val invalidationEpoch = AtomicLong(0L)
    private val streamSeq = AtomicLong(0L)
    private val scanFlightSeq = AtomicLong(0L)

    // In-memory state guarded solely by short stateLock.
    private val bindings = LinkedHashMap<FilePluginId, DevPluginBinding>()
    private val persistedBindingTrees = HashMap<FilePluginId, String>()
    private val persistedOwnedTrees = LinkedHashSet<String>()
    private val transientOwnedTrees = LinkedHashSet<String>()
    private val pendingPreviews = LinkedHashMap<String, TrackedPreview>()
    private val pendingConfirmations = LinkedHashMap<FilePluginId, PendingDevConfirmation>()
    private val activePendingConfirmations = HashMap<FilePluginId, ActivePendingConfirmation>()
    private val activeObservers = LinkedHashMap<String, FileTtsDevChangeSignal>()
    private val pendingDebounces = LinkedHashMap<String, FileTtsCancellable>()
    private val inFlightTreeAcquisitions = HashMap<String, Int>()
    private val inFlightTreeConfirmations = HashMap<String, Int>()
    private val activeStreams = LinkedHashMap<Long, AbortableInputStream>()
    private val activeCancellations = LinkedHashMap<Long, TrackedCancellation>()

    // Lock-free mirror for preCommitGuard inside repository.applyImport.
    private val liveBindingsRef = AtomicReference<Map<FilePluginId, DevPluginBinding>>(emptyMap())

    private val bindingDiagnostics = ArrayList<String>()
    private val coordinators = ConcurrentHashMap<FilePluginId, BindingCoordinator>()
    private val inFlightSafPermits = Semaphore(MAX_CONCURRENT_SAF_OPS)
    private val listeners = CopyOnWriteArrayList<(FileTtsDevEvent) -> Unit>()

    @Volatile private var periodicTask: FileTtsCancellable? = null

    init {
        reconcileInternal(isStartup = true)
    }

    fun isRunning(): Boolean = running.get()

    fun isBindingStoreReady(): Boolean = bindingStoreReady.get()

    /**
     * Returns bounded, desensitized diagnostics for binding persistence failures and pauses
     * even when late UI events were suppressed after `stop()` / `close()`.
     */
    fun recentBindingDiagnostics(): List<String> = synchronized(diagnosticsLock) {
        bindingDiagnostics.toList()
    }

    fun addEventListener(listener: (FileTtsDevEvent) -> Unit) {
        listeners.add(listener)
    }

    fun removeEventListener(listener: (FileTtsDevEvent) -> Unit) {
        listeners.remove(listener)
    }

    fun listBindings(): List<DevPluginBinding> = synchronized(stateLock) {
        bindings.values.toList()
    }

    fun getBinding(pluginId: FilePluginId): DevPluginBinding? = synchronized(stateLock) {
        bindings[pluginId]
    }

    fun getPendingConfirmation(pluginId: FilePluginId): DevPendingConfirmationSummary? {
        sweepExpiredPendingAsyncIfMain()
        val pending = synchronized(stateLock) { pendingConfirmations[pluginId] } ?: return null
        val report = pending.report
        return DevPendingConfirmationSummary(
            token = report.token,
            bindingId = pending.bindingId,
            pluginId = report.pluginId,
            engineId = report.engineId,
            displayName = pending.displayName,
            kind = report.kind,
            version = report.version,
            targetOrigin = report.securityGrant.target,
            allowedTargetOrigins = report.securityGrant.allowedTargetOrigins,
            secretKeys = report.securityGrant.secretKeys,
            reauthReasons = report.reauthReasons,
            removedSpeakers = report.removedSpeakers,
            addedSpeakers = report.addedSpeakers,
            removedConfigKeys = report.removedConfigKeys,
            addedConfigKeys = report.addedConfigKeys,
            currentCacheIdentity = repository.currentCacheIdentity(pluginId),
            requiresExplicitReauth = report.requiresExplicitReauth,
            expiresAtMs = pending.expiresAtMs
        )
    }

    fun cancelPendingDevUpdate(pluginId: FilePluginId, token: String? = null): Boolean {
        val removed = synchronized(stateLock) {
            val current = pendingConfirmations[pluginId] ?: return@synchronized null
            if (token != null && current.report.token != token.trim()) return@synchronized null
            pendingConfirmations.remove(pluginId)
        } ?: return false
        discardTokenAsyncIfMain(removed.report.token)
        return true
    }

    fun reloadBindings(): Boolean {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "重新加载开发绑定配置")
        return withWriteFence("重新加载开发绑定配置") {
            reconcileInternal(isStartup = false)
            val ready = bindingStoreReady.get()
            if (ready && running.get()) {
                syncObserversAndPeriodicTask()
            }
            ready
        }
    }

    fun listBindableCandidates(treeRef: FileTtsTreeRef): List<DevDirectoryCandidate> {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "枚举开发目录候选文件")
        val listing = documentAccess.listDirectChildren(treeRef, scanConfig.maxChildrenScanned)
        val candidates = ArrayList<DevDirectoryCandidate>()
        for (child in listing.children) {
            if (child.isDirectory) continue
            val safeName = FileTtsSanitizer.sanitizeDisplayNameOrNull(child.displayName) ?: continue
            if (FileTtsSanitizer.isEditorTempOrHiddenFile(safeName)) continue
            val lower = safeName.lowercase()
            if (!lower.endsWith(".json") && !lower.endsWith(".ltp")) continue
            candidates.add(
                DevDirectoryCandidate(
                    documentId = child.documentId,
                    displayName = safeName,
                    lastModifiedMs = child.lastModifiedMs,
                    reportedSizeBytes = child.reportedSizeBytes
                )
            )
        }
        return candidates
    }

    fun previewBind(
        treeRef: FileTtsTreeRef,
        documentId: String,
        persistablePermissionRequested: Boolean = true,
        expectedPluginId: FilePluginId? = null,
        expectedEngineId: FileEngineId? = null,
        allowRebindForPluginId: FilePluginId? = null
    ): DevBindPreview {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "预检开发目录绑定文件")
        ensureBindingStoreReady()
        sweepExpiredPendingAsyncIfMain()

        return withWriteFence("预检开发目录绑定文件") {
            if (!inFlightSafPermits.tryAcquire()) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "并发目录读取过多，请稍后重试",
                    retryable = true
                )
            }
            val cleanupReservation = FileTtsCancelDispatcher.tryReserveOperation()
            if (cleanupReservation == null) {
                inFlightSafPermits.release()
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "清理队列繁忙，请稍后重试",
                    retryable = true
                )
            }
            val myInvalidation = invalidationEpoch.get()
            val treeKey = treeRef.rawTreeUri
            var acquiredGrant: FileTtsDirectoryPermissionGrant? = null
            var acquisitionRefHeld = false
            var previewRegistered = false
            val reg = registerReadCancellationOrNull(myInvalidation, cleanupReservation)
            if (reg == null) {
                cleanupReservation.releaseUnused()
                inFlightSafPermits.release()
                throw FileTtsAdapterException(
                    if (closed.get() || writerGate?.isClosed() == true) {
                        FileTtsAdapterErrorCode.CLOSED
                    } else {
                        FileTtsAdapterErrorCode.CANCELLED
                    },
                    if (closed.get() || writerGate?.isClosed() == true) {
                        "开发目录监听器已关闭"
                    } else {
                        "绑定预览期间监听会话已停止"
                    }
                )
            }
            val (flightId, readCancellation) = reg

            // Serialize grant acquisition against concurrent release on the same tree URI.
            try {
                try {
                    synchronized(treeGrantLockFor(treeKey)) {
                        synchronized(stateLock) {
                            incrementTreeRefLocked(inFlightTreeAcquisitions, treeKey)
                            acquisitionRefHeld = true
                        }
                        val acquired = documentAccess.acquireDirectoryPermission(treeRef, persistablePermissionRequested)
                        acquiredGrant = acquired
                        if (acquired.ownsPersistableGrant && acquired.mode == DevPermissionMode.PERSISTABLE) {
                            synchronized(stateLock) {
                                if (treeKey !in persistedOwnedTrees) {
                                    transientOwnedTrees.add(treeKey)
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    throw normalizePreviewException(t, myInvalidation, readCancellation, "获取目录读取权限失败")
                }

                // Validate direct-child identity and reject directories, hidden files, and temp files.
                val listing = try {
                    documentAccess.listDirectChildren(treeRef, scanConfig.maxChildrenScanned, readCancellation)
                } catch (t: Throwable) {
                    throw normalizePreviewException(t, myInvalidation, readCancellation, "枚举绑定目录失败")
                }
                val targetChild = listing.children.firstOrNull { it.documentId == documentId }
                    ?: throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.INVALID_CANDIDATE,
                        "所选文档不是目标目录的直接子文档"
                    )
                if (targetChild.isDirectory) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.INVALID_CANDIDATE,
                        "不能绑定子目录作为插件文件"
                    )
                }
                val candidateName = FileTtsSanitizer.sanitizeDisplayNameOrNull(targetChild.displayName)
                    ?: throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.INVALID_CANDIDATE,
                        "所选文档名称非法"
                    )
                if (FileTtsSanitizer.isEditorTempOrHiddenFile(candidateName)) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.INVALID_CANDIDATE,
                        "不能绑定隐藏文件或编辑器临时文件"
                    )
                }
                FileTtsSanitizer.sanitizeDisplayName(candidateName)

                val opened = try {
                    documentAccess.openChildDocument(treeRef, documentId, readCancellation)
                } catch (t: Throwable) {
                    throw normalizePreviewException(t, myInvalidation, readCancellation, "打开绑定文档失败")
                }
                val trackedStream = registerAbortableStreamOrClose(
                    delegate = opened.inputStream,
                    myInvalidation = myInvalidation,
                    readCancellation = readCancellation,
                    reservation = cleanupReservation
                ) ?: throw FileTtsAdapterException(
                    if (closed.get() || writerGate?.isClosed() == true) {
                        FileTtsAdapterErrorCode.CLOSED
                    } else {
                        FileTtsAdapterErrorCode.CANCELLED
                    },
                    if (closed.get() || writerGate?.isClosed() == true) {
                        "开发目录监听器已关闭"
                    } else {
                        "绑定预览期间监听会话已停止"
                    }
                )
                val safeName: String
                val report: FileTtsPreflightReport
                try {
                    safeName = FileTtsSanitizer.sanitizeDisplayName(opened.displayName)
                    if (FileTtsSanitizer.isEditorTempOrHiddenFile(safeName)) {
                        throw FileTtsAdapterException(
                            FileTtsAdapterErrorCode.INVALID_CANDIDATE,
                            "不能绑定隐藏文件或编辑器临时文件"
                        )
                    }
                    report = repository.preflightImport(
                        source = FilePluginSource.DEV,
                        fileName = safeName,
                        input = trackedStream,
                        expectedPluginId = expectedPluginId,
                        expectedEngineId = expectedEngineId
                    )
                } catch (t: Throwable) {
                    throw normalizePreviewException(t, myInvalidation, readCancellation, "开发插件预检失败")
                } finally {
                    closeAndUnregisterStream(trackedStream)
                }

                if (closed.get() || writerGate?.isClosed() == true || invalidationEpoch.get() != myInvalidation) {
                    if (report.canApply) {
                        discardTokenSafe(report.token)
                    }
                    val isClosed = closed.get() || writerGate?.isClosed() == true
                    throw FileTtsAdapterException(
                        if (isClosed) FileTtsAdapterErrorCode.CLOSED else FileTtsAdapterErrorCode.CANCELLED,
                        if (isClosed) "开发目录监听器已关闭" else "绑定预览期间监听会话已停止"
                    )
                }

                val isRebind = allowRebindForPluginId != null && allowRebindForPluginId == report.pluginId
                val existingState = repository.getPluginState(report.pluginId)
                val isSameContentBindable =
                    report.kind == FileTtsPreflightKind.NO_OP_SAME_CONTENT &&
                        existingState != null &&
                        existingState.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED

                val grant = acquiredGrant!!
                val preview = DevBindPreview(
                    previewToken = report.token,
                    treeRef = treeRef,
                    documentId = documentId,
                    displayName = safeName,
                    preflightReport = report,
                    permissionGrant = grant,
                    isRebind = isRebind
                )

                val canRegister = report.canApply || isSameContentBindable
                val superseded = ArrayList<TrackedPreview>()
                var cancelledUnderLock = false
                var closedUnderLock = false
                synchronized(stateLock) {
                    if (closed.get() || writerGate?.isClosed() == true) {
                        closedUnderLock = true
                    } else if (invalidationEpoch.get() != myInvalidation) {
                        cancelledUnderLock = true
                    } else {
                        val iter = pendingPreviews.entries.iterator()
                        while (iter.hasNext()) {
                            val entry = iter.next()
                            if (entry.value.preview.preflightReport.pluginId == report.pluginId) {
                                superseded.add(entry.value)
                                iter.remove()
                            }
                        }
                        if (canRegister) {
                            pendingPreviews[report.token] = TrackedPreview(
                                preview = preview,
                                expiresAtMs = clock.nowMs() + scanConfig.previewTtlMs,
                                isSameContentNoOp = isSameContentBindable,
                                expectedAuthInstanceId = existingState?.authInstanceId,
                                expectedGeneration = existingState?.generation,
                                expectedContentSha256 = existingState?.contentSha256,
                                expectedPackageSha256 = existingState?.packageSha256,
                                expectedConfigRevision = existingState?.configRevision
                            )
                            previewRegistered = true
                        }
                    }
                }
                if (closedUnderLock || cancelledUnderLock) {
                    if (report.canApply) {
                        discardTokenAsyncIfMain(report.token)
                    }
                    throw FileTtsAdapterException(
                        if (closedUnderLock) FileTtsAdapterErrorCode.CLOSED else FileTtsAdapterErrorCode.CANCELLED,
                        if (closedUnderLock) "开发目录监听器已关闭" else "绑定预览期间监听会话已停止"
                    )
                }
                for (old in superseded) {
                    if (old.preview.preflightReport.canApply) {
                        discardTokenSafe(old.preview.preflightReport.token)
                    }
                    if (old.preview.treeRef != treeRef) {
                        maybeReleaseTreeGrantIfUnused(old.preview.treeRef.rawTreeUri, allowDuringClose = true)
                    }
                }
                preview
            } finally {
                unregisterReadCancellation(flightId)
                cleanupReservation.releaseUnused()
                if (acquisitionRefHeld) {
                    synchronized(stateLock) {
                        decrementTreeRefLocked(inFlightTreeAcquisitions, treeKey)
                    }
                }
                if (!previewRegistered && acquiredGrant != null) {
                    maybeReleaseTreeGrantIfUnused(treeKey, allowDuringClose = true)
                }
                inFlightSafPermits.release()
            }
        }
    }

    /**
     * Cancels a preview immediately. Acquires a root-lease cleanup ticket BEFORE removing the
     * preview reference so a concurrent gateway close cannot release the writer lease before
     * exclusive directory revocation finishes.
     */
    fun cancelPreview(previewToken: String): Boolean {
        val gate = writerGate
        val ticket = gate?.acquireCleanupTicketIfOpen()
        if (gate != null && ticket == null) {
            // Gateway is closing; closeTicket owns discarding pendingPreviews and releasing grants.
            return false
        }
        val removed = synchronized(stateLock) { pendingPreviews.remove(previewToken.trim()) }
        if (removed == null) {
            ticket?.release()
            return false
        }
        val tokenToDiscard = if (removed.preview.preflightReport.canApply) {
            removed.preview.preflightReport.token
        } else {
            null
        }
        val treeUri = removed.preview.treeRef.rawTreeUri
        val cleanup = Runnable {
            try {
                if (ticket != null) {
                    ticket.useForCleanup {
                        if (tokenToDiscard != null) {
                            discardTokenSafe(tokenToDiscard)
                        }
                        maybeReleaseTreeGrantIfUnused(treeUri, allowDuringClose = true)
                    }
                } else {
                    if (tokenToDiscard != null) {
                        discardTokenSafe(tokenToDiscard)
                    }
                    maybeReleaseTreeGrantIfUnused(treeUri, allowDuringClose = true)
                }
            } finally {
                ticket?.release()
            }
        }
        if (isMainThread()) {
            try {
                CLEANUP_EXECUTOR.execute(cleanup)
            } catch (_: Throwable) {
                ticket?.release()
            }
        } else {
            cleanup.run()
        }
        return true
    }

    fun confirmBind(
        previewToken: String,
        autoReloadEnabled: Boolean,
        allowReauthorization: Boolean = false
    ): DevPluginBinding {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "确认开发目录绑定")
        ensureBindingStoreReady()
        sweepExpiredPendingAsyncIfMain()

        return withWriteFence("确认开发目录绑定") {
            val trimmed = previewToken.trim()
            val tracked = synchronized(stateLock) { pendingPreviews[trimmed] }
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                    "绑定预检不存在或已失效"
                )
            if (clock.nowMs() >= tracked.expiresAtMs) {
                cancelPreview(trimmed)
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                    "绑定预检已过期，请重新选择文件"
                )
            }
            val preview = tracked.preview
            val report = preview.preflightReport

            val permResult = documentAccess.checkDirectoryReadPermission(
                preview.treeRef,
                preview.permissionGrant.mode
            )
            if (permResult == DirectoryPermissionCheckResult.REVOKED) {
                cancelPreview(trimmed)
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PERMISSION_REVOKED,
                    "绑定目录读取权限已失效，请重新选择目录"
                )
            }
            if (permResult == DirectoryPermissionCheckResult.TRANSIENT_ERROR) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "暂时无法校验目录权限，请稍后重试",
                    retryable = true
                )
            }

            val existingBinding = synchronized(stateLock) { bindings[report.pluginId] }
            if (existingBinding != null && !preview.isRebind &&
                (existingBinding.treeUri != preview.treeRef.rawTreeUri || existingBinding.documentId != preview.documentId)
            ) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.DOCUMENT_IDENTITY_CHANGED,
                    "该插件已绑定其他开发文件，禁止直接抢占绑定，请使用重新绑定流程"
                )
            }

            val coord = coordinatorFor(report.pluginId)
            val myInvalidation = invalidationEpoch.get()
            val treeKey = preview.treeRef.rawTreeUri
            val repoState: FileTtsPluginRecordState
            var repoCommitted = false
            var confirmRefHeld = false
            var treeToReleaseOnError: String? = null
            var oldTreeToReleaseAfterRebind: String? = null
            val preCommitGuard: () -> Unit = {
                if (closed.get() || writerGate?.isClosed() == true) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "开发目录监听器已关闭")
                }
                if (invalidationEpoch.get() != myInvalidation) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "提交前监听会话已停止，已取消绑定")
                }
            }
            val stored = try {
                synchronized(coord.applyLock) {
                    synchronized(stateLock) {
                        if (pendingPreviews[trimmed] == null) {
                            throw FileTtsAdapterException(
                                FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                                "绑定预检已失效或已被使用"
                            )
                        }
                        // Transfer tree reference atomically from pendingPreviews to inFlightTreeConfirmations
                        // so a concurrent unbind on the same tree cannot revoke the grant mid-confirmation.
                        pendingPreviews.remove(trimmed)
                        incrementTreeRefLocked(inFlightTreeConfirmations, treeKey)
                        confirmRefHeld = true
                    }

                    repoState = if (tracked.isSameContentNoOp) {
                        try {
                            preCommitGuard()
                        } catch (t: Throwable) {
                            treeToReleaseOnError = treeKey
                            throw t
                        }
                        val live = repository.getPluginState(report.pluginId)
                        if (live == null ||
                            live.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED ||
                            live.authInstanceId != tracked.expectedAuthInstanceId ||
                            live.generation != tracked.expectedGeneration ||
                            live.contentSha256 != tracked.expectedContentSha256 ||
                            live.packageSha256 != tracked.expectedPackageSha256 ||
                            live.configRevision != tracked.expectedConfigRevision
                        ) {
                            treeToReleaseOnError = treeKey
                            throw FileTtsAdapterException(
                                FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                                "插件状态已变更，请重新选择并预检文件"
                            )
                        }
                        live
                    } else {
                        val confirmation = try {
                            report.createConfirmation(allowReauthorization = allowReauthorization)
                        } catch (t: Throwable) {
                            discardTokenSafe(report.token)
                            treeToReleaseOnError = treeKey
                            throw t
                        }
                        try {
                            repository.applyImport(confirmation, preCommitGuard).also { repoCommitted = true }
                        } catch (t: Throwable) {
                            discardTokenSafe(report.token)
                            treeToReleaseOnError = treeKey
                            throw t
                        }
                    }

                    coord.bindingEpoch.incrementAndGet()
                    discardPendingConfirmation(repoState.pluginId)

                    var capturedOldTreeUri: String? = null
                    val outcome = commitBindingMutation { currentBindings, currentOwned ->
                        val prevBinding = currentBindings[repoState.pluginId]
                        capturedOldTreeUri = prevBinding?.treeUri
                        val bindingId = prevBinding?.bindingId ?: existingBinding?.bindingId ?: "bind-${UUID.randomUUID()}"
                        val ownsTree = synchronized(stateLock) {
                            preview.permissionGrant.mode == DevPermissionMode.PERSISTABLE &&
                                (treeKey in currentOwned || treeKey in transientOwnedTrees)
                        }
                        val newBinding = DevPluginBinding(
                            bindingId = bindingId,
                            treeUri = treeKey,
                            documentId = preview.documentId,
                            displayName = preview.displayName,
                            pluginId = repoState.pluginId,
                            engineId = repoState.engineId,
                            authInstanceId = repoState.authInstanceId,
                            autoReloadEnabled = autoReloadEnabled,
                            appliedVersion = repoState.version,
                            appliedGeneration = repoState.generation,
                            appliedContentSha256 = repoState.contentSha256,
                            appliedPackageSha256 = repoState.packageSha256,
                            permissionMode = preview.permissionGrant.mode,
                            ownsPersistableGrant = ownsTree,
                            pausedReason = null,
                            rollbackSuppressedPackageSha256 = null
                        )
                        val pausedBinding = newBinding.copy(
                            autoReloadEnabled = false,
                            pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                        )
                        val nextMap = LinkedHashMap(currentBindings).apply { put(newBinding.pluginId, newBinding) }
                        val failMap = LinkedHashMap(currentBindings).apply { put(newBinding.pluginId, pausedBinding) }
                        val nextOwned = LinkedHashSet(currentOwned)
                        if (ownsTree) {
                            nextOwned.add(newBinding.treeUri)
                        }
                        BindingMutationPlan.Persist(
                            nextBindings = nextMap,
                            nextOwnedTrees = nextOwned,
                            onFailureBindings = failMap,
                            clearTransientOwnedTrees = setOf(newBinding.treeUri),
                            result = newBinding to pausedBinding
                        )
                    }

                    val (committedBinding, pausedBinding) = outcome.result
                    val resultBinding = if (outcome.persisted) committedBinding else pausedBinding
                    val oldTreeUri = capturedOldTreeUri
                    if (oldTreeUri != null && oldTreeUri != resultBinding.treeUri && outcome.persisted) {
                        oldTreeToReleaseAfterRebind = oldTreeUri
                    }
                    if (!outcome.persisted) {
                        recordBindingDiagnostic(
                            if (repoCommitted) {
                                "确认绑定持久化失败（插件已提交至仓库，plugin=${resultBinding.pluginId.pluginId}），已暂停自动重载"
                            } else {
                                "确认绑定持久化失败（plugin=${resultBinding.pluginId.pluginId}），已暂停自动重载"
                            }
                        )
                        if (!closed.get() && invalidationEpoch.get() == myInvalidation) {
                            emitEvent(
                                FileTtsDevEvent(
                                    eventType = FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED,
                                    bindingId = resultBinding.bindingId,
                                    pluginId = resultBinding.pluginId,
                                    engineId = resultBinding.engineId,
                                    previousCacheIdentity = null,
                                    currentCacheIdentity = repoState.cacheIdentity,
                                    displayName = resultBinding.displayName,
                                    version = resultBinding.appliedVersion,
                                    preflightKind = report.kind,
                                    message = if (repoCommitted) {
                                        "插件已提交至仓库，但绑定持久化失败，已暂停自动重载"
                                    } else {
                                        "开发绑定持久化失败，已暂停自动重载"
                                    },
                                    timestampMs = clock.nowMs()
                                )
                            )
                        }
                        throw FileTtsBindingPersistenceException(
                            committedPluginState = if (repoCommitted) repoState else null,
                            message = if (repoCommitted) {
                                "插件已提交至仓库，但开发绑定持久化失败，已暂停自动重载"
                            } else {
                                "开发绑定持久化失败，已暂停自动重载"
                            }
                        )
                    }
                    resultBinding
                }
            } finally {
                if (confirmRefHeld) {
                    synchronized(stateLock) {
                        decrementTreeRefLocked(inFlightTreeConfirmations, treeKey)
                    }
                }
                treeToReleaseOnError?.let { maybeReleaseTreeGrantIfUnused(it, allowDuringClose = true) }
            }

            // Release old tree grant strictly outside coord.applyLock to preserve lock order.
            oldTreeToReleaseAfterRebind?.let { maybeReleaseTreeGrantIfUnused(it, allowDuringClose = true) }

            if (running.get()) {
                syncObserversAndPeriodicTask()
            }
            if (!closed.get() && invalidationEpoch.get() == myInvalidation) {
                emitEvent(
                    FileTtsDevEvent(
                        eventType = if (existingBinding == null) {
                            FileTtsDevEventType.BINDING_CREATED
                        } else {
                            FileTtsDevEventType.BINDING_UPDATED
                        },
                        bindingId = stored.bindingId,
                        pluginId = stored.pluginId,
                        engineId = stored.engineId,
                        previousCacheIdentity = null,
                        currentCacheIdentity = repoState.cacheIdentity,
                        displayName = stored.displayName,
                        version = stored.appliedVersion,
                        preflightKind = report.kind,
                        message = if (stored.autoReloadEnabled) {
                            "已建立开发绑定并启用自动重载"
                        } else {
                            "已建立开发绑定（自动重载关闭）"
                        },
                        timestampMs = clock.nowMs()
                    )
                )
            }
            stored
        }
    }

    /**
     * Starts foreground watching immediately without blocking the main thread.
     * Observer registration and catch-up scan always execute off the main thread.
     */
    fun start() {
        ensureOpen()
        if (!running.compareAndSet(false, true)) return
        val mySession = sessionEpoch.incrementAndGet()
        val myInvalidation = invalidationEpoch.get()
        scheduler.submit {
            if (running.get() && !closed.get() &&
                sessionEpoch.get() == mySession &&
                invalidationEpoch.get() == myInvalidation
            ) {
                syncObserversAndPeriodicTask()
                scanEligibleBindings(
                    isManualRefresh = false,
                    targetPluginId = null,
                    capturedSessionEpoch = mySession,
                    capturedInvalidationEpoch = myInvalidation
                )
            }
        }
    }

    /**
     * Immediately flips session state off, invalidates ALL in-flight auto AND manual scans,
     * marks active streams/queries cancelled, and never waits on `bindingPersistLock` or
     * `treeGrantLocks`. Blocking cleanup holds a root-lease cleanup ticket on BOTH main and
     * background threads until exclusive permission revocation completes.
     */
    fun stop() {
        val gate = writerGate
        val ticket = gate?.acquireCleanupTicketIfOpen()
        val ownsPreviewDiscard = gate == null || ticket != null

        val observersToClose: List<FileTtsDevChangeSignal>
        val debouncesToCancel: List<FileTtsCancellable>
        val periodicToCancel: FileTtsCancellable?
        val previewsToDiscard: List<TrackedPreview>
        val confirmsToDiscard: List<PendingDevConfirmation>
        val cancellationsToFire: List<TrackedCancellation>
        val streamsToClose: List<AbortableInputStream>

        synchronized(stateLock) {
            running.set(false)
            sessionEpoch.incrementAndGet()
            invalidationEpoch.incrementAndGet()

            observersToClose = activeObservers.values.toList()
            activeObservers.clear()
            debouncesToCancel = pendingDebounces.values.toList()
            pendingDebounces.clear()
            periodicToCancel = periodicTask
            periodicTask = null
            if (ownsPreviewDiscard) {
                previewsToDiscard = pendingPreviews.values.toList()
                pendingPreviews.clear()
                confirmsToDiscard = pendingConfirmations.values.toList()
                pendingConfirmations.clear()
            } else {
                // Gateway close has already started; leave previews/confirmations to closeTicket.
                previewsToDiscard = emptyList()
                confirmsToDiscard = emptyList()
            }
            for (active in activePendingConfirmations.values) {
                active.invalidatedByStop.set(true)
                active.invalidated.set(true)
            }
            cancellationsToFire = activeCancellations.values.toList()
            activeCancellations.clear()
            streamsToClose = activeStreams.values.toList()
            activeStreams.clear()
            for (stream in streamsToClose) {
                stream.markAborted()
            }
        }

        dispatchTeardown(
            observersToClose = observersToClose,
            debouncesToCancel = debouncesToCancel,
            periodicToCancel = periodicToCancel,
            cancellationsToFire = cancellationsToFire,
            streamsToClose = streamsToClose,
            previewsToDiscard = previewsToDiscard,
            confirmsToDiscard = confirmsToDiscard,
            extraCandidateTrees = emptySet(),
            ticket = ticket,
            runCleanupInlineWhenOffMain = true
        )
    }

    internal fun beginCloseForGateway(): Runnable? {
        if (!closed.compareAndSet(false, true)) return null
        val observersToClose: List<FileTtsDevChangeSignal>
        val debouncesToCancel: List<FileTtsCancellable>
        val periodicToCancel: FileTtsCancellable?
        val previewsToDiscard: List<TrackedPreview>
        val confirmsToDiscard: List<PendingDevConfirmation>
        val cancellationsToFire: List<TrackedCancellation>
        val streamsToClose: List<AbortableInputStream>
        val orphanedOwnedTrees: Set<String>

        synchronized(stateLock) {
            running.set(false)
            sessionEpoch.incrementAndGet()
            invalidationEpoch.incrementAndGet()

            observersToClose = activeObservers.values.toList()
            activeObservers.clear()
            debouncesToCancel = pendingDebounces.values.toList()
            pendingDebounces.clear()
            periodicToCancel = periodicTask
            periodicTask = null
            previewsToDiscard = pendingPreviews.values.toList()
            pendingPreviews.clear()
            confirmsToDiscard = pendingConfirmations.values.toList()
            pendingConfirmations.clear()
            for (active in activePendingConfirmations.values) {
                active.invalidatedByStop.set(true)
                active.invalidated.set(true)
            }
            cancellationsToFire = activeCancellations.values.toList()
            activeCancellations.clear()
            streamsToClose = activeStreams.values.toList()
            activeStreams.clear()
            for (stream in streamsToClose) {
                stream.markAborted()
            }
            // Only durably persisted bindings survive reopen; in-memory failed placeholders must
            // NOT prevent releasing exclusive grants on close.
            val durableBoundTrees = persistedBindingTrees.values.toHashSet()
            orphanedOwnedTrees = LinkedHashSet<String>().apply {
                for (tree in persistedOwnedTrees) {
                    if (tree !in durableBoundTrees) add(tree)
                }
                for (tree in transientOwnedTrees) {
                    if (tree !in durableBoundTrees) add(tree)
                }
            }
        }

        for (tracked in cancellationsToFire) {
            tracked.reservation.dispatchCancel(tracked.cancellation)
        }
        periodicToCancel?.cancel()
        for (c in debouncesToCancel) c.cancel()
        if (isMainThread()) {
            for (stream in streamsToClose) {
                stream.reservation.dispatchStreamClose { runCatching { stream.closeNow() } }
            }
        } else {
            for (stream in streamsToClose) {
                runCatching { stream.closeNow() }
                stream.reservation.onStreamClosedOnCallerThread()
            }
        }

        val candidateTrees = LinkedHashSet<String>().apply {
            for (tracked in previewsToDiscard) {
                add(tracked.preview.treeRef.rawTreeUri)
            }
            addAll(orphanedOwnedTrees)
        }
        return Runnable {
            for (obs in observersToClose) {
                runCatching { obs.close() }
            }
            for (tracked in previewsToDiscard) {
                if (tracked.preview.preflightReport.canApply) {
                    discardTokenSafe(tracked.preview.preflightReport.token)
                }
            }
            for (pending in confirmsToDiscard) {
                discardTokenSafe(pending.report.token)
            }
            for (treeUri in candidateTrees) {
                maybeReleaseTreeGrantIfUnused(treeUri, allowDuringClose = true, forClose = true)
            }
        }
    }

    private fun dispatchTeardown(
        observersToClose: List<FileTtsDevChangeSignal>,
        debouncesToCancel: List<FileTtsCancellable>,
        periodicToCancel: FileTtsCancellable?,
        cancellationsToFire: List<TrackedCancellation>,
        streamsToClose: List<AbortableInputStream>,
        previewsToDiscard: List<TrackedPreview>,
        confirmsToDiscard: List<PendingDevConfirmation>,
        extraCandidateTrees: Set<String>,
        ticket: FileTtsWriterGate.CleanupTicket?,
        runCleanupInlineWhenOffMain: Boolean
    ) {
        for (tracked in cancellationsToFire) {
            tracked.reservation.dispatchCancel(tracked.cancellation)
        }
        periodicToCancel?.cancel()
        for (c in debouncesToCancel) c.cancel()

        val hasWork = observersToClose.isNotEmpty() ||
            previewsToDiscard.isNotEmpty() ||
            confirmsToDiscard.isNotEmpty() ||
            extraCandidateTrees.isNotEmpty()

        val cleanupBody: () -> Unit = {
            for (obs in observersToClose) {
                runCatching { obs.close() }
            }
            for (tracked in previewsToDiscard) {
                if (tracked.preview.preflightReport.canApply) {
                    discardTokenSafe(tracked.preview.preflightReport.token)
                }
            }
            for (pending in confirmsToDiscard) {
                discardTokenSafe(pending.report.token)
            }
            val candidateTrees = LinkedHashSet<String>(extraCandidateTrees)
            for (tracked in previewsToDiscard) {
                candidateTrees.add(tracked.preview.treeRef.rawTreeUri)
            }
            for (treeUri in candidateTrees) {
                maybeReleaseTreeGrantIfUnused(treeUri, allowDuringClose = true, forClose = true)
            }
        }

        if (isMainThread()) {
            for (stream in streamsToClose) {
                stream.reservation.dispatchStreamClose { runCatching { stream.closeNow() } }
            }
            if (!hasWork) {
                ticket?.release()
                return
            }
            try {
                CLEANUP_EXECUTOR.execute {
                    try {
                        if (ticket != null) {
                            ticket.useForCleanup(cleanupBody)
                        } else {
                            cleanupBody()
                        }
                    } finally {
                        ticket?.release()
                    }
                }
            } catch (_: Throwable) {
                ticket?.release()
            }
            return
        }

        for (stream in streamsToClose) {
            runCatching { stream.closeNow() }
            stream.reservation.onStreamClosedOnCallerThread()
        }
        if (!hasWork) {
            ticket?.release()
            return
        }
        if (runCleanupInlineWhenOffMain) {
            try {
                if (ticket != null) {
                    ticket.useForCleanup(cleanupBody)
                } else {
                    cleanupBody()
                }
            } finally {
                ticket?.release()
            }
        } else {
            ticket?.release()
        }
    }

    fun refreshNow(pluginId: FilePluginId? = null) {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "手动刷新开发目录")
        val mySession = sessionEpoch.get()
        val myInvalidation = invalidationEpoch.get()
        scanEligibleBindings(
            isManualRefresh = true,
            targetPluginId = pluginId,
            capturedSessionEpoch = mySession,
            capturedInvalidationEpoch = myInvalidation
        )
    }

    fun setAutoReloadEnabled(pluginId: FilePluginId, enabled: Boolean): DevPluginBinding {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "更新开发绑定自动重载开关")
        ensureBindingStoreReady()
        return withWriteFence("更新开发绑定自动重载开关") {
            coordinatorFor(pluginId).bindingEpoch.incrementAndGet()
            if (!enabled) {
                discardPendingConfirmation(pluginId)
            }
            val outcome = commitBindingMutation { currentBindings, currentOwned ->
                val cur = currentBindings[pluginId]
                    ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                val next = cur.copy(autoReloadEnabled = enabled)
                val pausedFallback = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                val nextMap = LinkedHashMap(currentBindings).apply { put(pluginId, next) }
                val failMap = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) }
                BindingMutationPlan.Persist(
                    nextBindings = nextMap,
                    nextOwnedTrees = currentOwned,
                    onFailureBindings = failMap,
                    result = next to pausedFallback
                )
            }
            val pair = outcome.result
            if (outcome.aborted || pair == null) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                    "未找到开发绑定或已解除绑定"
                )
            }
            val updated = if (outcome.persisted) pair.first else pair.second
            if (running.get()) {
                syncObserversAndPeriodicTask()
            }
            if (!outcome.persisted) {
                recordBindingDiagnostic("更新自动重载开关持久化失败（plugin=${pluginId.pluginId}），已保守暂停自动重载")
                if (!closed.get()) {
                    emitSimpleEvent(updated, FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED, "更新自动重载开关持久化失败，已暂停自动重载")
                }
                throw FileTtsBindingPersistenceException(null, "更新自动重载开关持久化失败，已保守暂停")
            }
            updated
        }
    }

    fun confirmPendingDevUpdate(
        pluginId: FilePluginId,
        token: String,
        allowReauthorization: Boolean = false
    ): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "确认开发目录更新")
        ensureBindingStoreReady()
        sweepExpiredPendingAsyncIfMain()

        return withWriteFence("确认开发目录更新") {
            val trimmedToken = token.trim()
            val coord = coordinatorFor(pluginId)
            synchronized(coord.applyLock) {
                val myInvalidation = invalidationEpoch.get()
                val pending = synchronized(stateLock) {
                    val current = pendingConfirmations[pluginId]
                    if (current == null || current.report.token != trimmedToken) {
                        throw FileTtsAdapterException(
                            FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                            "待确认更新已失效、已撤回或被新版本取代"
                        )
                    }
                    current
                }
                if (clock.nowMs() >= pending.expiresAtMs) {
                    discardPendingConfirmation(pluginId)
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                        "待确认更新已过期，请重新扫描"
                    )
                }
                val liveBinding = synchronized(stateLock) { bindings[pluginId] }
                if (liveBinding == null ||
                    !matchesBindingIdentity(liveBinding, pending.snapshotBinding) ||
                    liveBinding.pausedReason != null ||
                    coord.bindingEpoch.get() != pending.createdBindingEpoch
                ) {
                    discardPendingConfirmation(pluginId)
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                        "绑定状态已变更或已暂停，旧确认已撤销"
                    )
                }

                val permResult = documentAccess.checkDirectoryReadPermission(
                    FileTtsTreeRef(liveBinding.treeUri),
                    liveBinding.permissionMode
                )
                if (permResult == DirectoryPermissionCheckResult.REVOKED) {
                    discardPendingConfirmation(pluginId)
                    pauseBindingIfMatching(
                        liveBinding,
                        pending.createdBindingEpoch,
                        DevBindingPauseReason.PERMISSION_LOST,
                        FileTtsDevEventType.PERMISSION_REVOKED,
                        "目录读取权限已失效，旧确认已撤销",
                        scanContext = null
                    )
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.PERMISSION_REVOKED,
                        "目录读取权限已失效，旧确认已撤销"
                    )
                }
                if (permResult == DirectoryPermissionCheckResult.TRANSIENT_ERROR) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                        "暂时无法核验目录权限，请稍后重试",
                        retryable = true
                    )
                }

                val liveRepo = repository.getPluginState(pluginId)
                if (liveRepo == null ||
                    liveRepo.status != FileTtsPluginRecordStatus.ACTIVE ||
                    liveRepo.manuallyDisabled ||
                    liveRepo.authInstanceId != pending.snapshotBinding.authInstanceId ||
                    liveRepo.generation != pending.snapshotBinding.appliedGeneration
                ) {
                    discardPendingConfirmation(pluginId)
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                        "仓库插件状态已变更，旧确认已撤销"
                    )
                }

                val confirmation = pending.report.createConfirmation(allowReauthorization = allowReauthorization)
                val activeConfirm = ActivePendingConfirmation(pending, myInvalidation)
                var invalidError: FileTtsAdapterException? = null
                synchronized(stateLock) {
                    if (closed.get() || writerGate?.isClosed() == true) {
                        invalidError = FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "开发目录监听器已关闭")
                    } else if (invalidationEpoch.get() != myInvalidation) {
                        invalidError = FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "监听会话已停止，已取消确认")
                    } else if (pendingConfirmations[pluginId]?.report?.token != trimmedToken) {
                        invalidError = FileTtsAdapterException(
                            FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                            "待确认更新已失效、已撤回或被新版本取代"
                        )
                    } else {
                        pendingConfirmations.remove(pluginId)
                        activePendingConfirmations[pluginId] = activeConfirm
                    }
                }
                invalidError?.let { throw it }

                val prevCache = repository.currentCacheIdentity(pluginId)
                val newState = try {
                    repository.applyImport(confirmation) {
                        if (closed.get() || writerGate?.isClosed() == true) {
                            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "开发目录监听器已关闭")
                        }
                        if (invalidationEpoch.get() != myInvalidation || activeConfirm.invalidatedByStop.get()) {
                            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "提交前监听会话已停止，已取消确认")
                        }
                        if (activeConfirm.invalidated.get()) {
                            throw FileTtsAdapterException(
                                FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                                "提交前待确认更新已撤回或被新候选取代"
                            )
                        }
                        val current = liveBindingsRef.get()[pluginId]
                        if (current == null ||
                            !matchesBindingIdentity(current, pending.snapshotBinding) ||
                            current.pausedReason != null ||
                            coord.bindingEpoch.get() != pending.createdBindingEpoch
                        ) {
                            throw FileTtsAdapterException(
                                FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                                "提交前绑定状态已变更，已取消旧确认"
                            )
                        }
                    }
                } catch (t: Throwable) {
                    discardTokenSafe(pending.report.token)
                    throw t
                } finally {
                    synchronized(stateLock) {
                        activePendingConfirmations.remove(pluginId, activeConfirm)
                    }
                }
                coord.bindingEpoch.incrementAndGet()
                // Clear any leftover pending candidate generated against the pre-commit binding epoch.
                val leftoverOldToken = synchronized(stateLock) {
                    val cur = pendingConfirmations[pluginId]
                    if (cur != null && cur.createdBindingEpoch == pending.createdBindingEpoch) {
                        pendingConfirmations.remove(pluginId)?.report?.token
                    } else {
                        null
                    }
                }
                if (leftoverOldToken != null) {
                    discardTokenAsyncIfMain(leftoverOldToken)
                }
                val outcome = commitBindingMutation { currentBindings, currentOwned ->
                    val existing = currentBindings[pluginId]
                        ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                    val next = existing.copy(
                        authInstanceId = newState.authInstanceId,
                        appliedVersion = newState.version,
                        appliedGeneration = newState.generation,
                        appliedContentSha256 = newState.contentSha256,
                        appliedPackageSha256 = newState.packageSha256,
                        pausedReason = null,
                        rollbackSuppressedPackageSha256 = null
                    )
                    val pausedFallback = next.copy(
                        autoReloadEnabled = false,
                        pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                    )
                    BindingMutationPlan.Persist(
                        nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, next) },
                        nextOwnedTrees = currentOwned,
                        onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) },
                        result = next to pausedFallback
                    )
                }
                val pair = outcome.result
                if (!outcome.aborted && pair != null) {
                    val stored = if (outcome.persisted) pair.first else pair.second
                    if (!outcome.persisted) {
                        recordBindingDiagnostic("确认开发更新后绑定持久化失败（plugin=${pluginId.pluginId}），已暂停自动重载")
                    }
                    val sessionLive = !closed.get() &&
                        invalidationEpoch.get() == myInvalidation &&
                        !activeConfirm.invalidatedByStop.get()
                    if (sessionLive) {
                        emitEvent(
                            FileTtsDevEvent(
                                eventType = if (outcome.persisted) {
                                    FileTtsDevEventType.BINDING_UPDATED
                                } else {
                                    FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED
                                },
                                bindingId = stored.bindingId,
                                pluginId = pluginId,
                                engineId = stored.engineId,
                                previousCacheIdentity = prevCache,
                                currentCacheIdentity = newState.cacheIdentity,
                                displayName = stored.displayName,
                                version = newState.version,
                                preflightKind = pending.report.kind,
                                message = if (outcome.persisted) {
                                    if (allowReauthorization) "已完成重新授权并更新开发绑定" else "已确认应用开发更新"
                                } else {
                                    "插件已提交至仓库，但绑定持久化失败，已暂停自动重载"
                                },
                                timestampMs = clock.nowMs()
                            )
                        )
                    }
                    if (!outcome.persisted) {
                        throw FileTtsBindingPersistenceException(
                            committedPluginState = newState,
                            message = "插件已提交至仓库，但开发绑定持久化失败，已暂停自动重载"
                        )
                    }
                }
                if (running.get()) {
                    syncObserversAndPeriodicTask()
                }
                newState
            }
        }
    }

    fun resumeTracking(pluginId: FilePluginId): DevPluginBinding {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "恢复开发目录跟踪")
        ensureBindingStoreReady()
        return withWriteFence("恢复开发目录跟踪") {
            val repoState = repository.getPluginState(pluginId)
                ?: throw FileTtsAdapterException(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT, "插件不存在，无法恢复跟踪")
            if (repoState.status != FileTtsPluginRecordStatus.ACTIVE || repoState.manuallyDisabled) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.ROLLED_BACK_HOLD,
                    "插件未处于启用状态，无法恢复自动跟踪"
                )
            }
            val coord = coordinatorFor(pluginId)
            coord.bindingEpoch.incrementAndGet()
            discardPendingConfirmation(pluginId)
            val outcome = commitBindingMutation { currentBindings, currentOwned ->
                val cur = currentBindings[pluginId]
                    ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                val next = cur.copy(
                    authInstanceId = repoState.authInstanceId,
                    appliedVersion = repoState.version,
                    appliedGeneration = repoState.generation,
                    appliedContentSha256 = repoState.contentSha256,
                    appliedPackageSha256 = repoState.packageSha256,
                    pausedReason = null,
                    rollbackSuppressedPackageSha256 = null
                )
                val pausedFallback = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                BindingMutationPlan.Persist(
                    nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, next) },
                    nextOwnedTrees = currentOwned,
                    onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) },
                    result = next to pausedFallback
                )
            }
            val pair = outcome.result
            if (outcome.aborted || pair == null) {
                throw FileTtsAdapterException(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT, "未找到开发绑定")
            }
            val updated = if (outcome.persisted) pair.first else pair.second
            if (!outcome.persisted) {
                recordBindingDiagnostic("恢复跟踪持久化失败（plugin=${pluginId.pluginId}），已保持保守暂停")
            }
            if (running.get()) {
                syncObserversAndPeriodicTask()
            }
            if (!closed.get()) {
                emitEvent(
                    FileTtsDevEvent(
                        eventType = if (outcome.persisted) {
                            FileTtsDevEventType.RESUMED_TRACKING
                        } else {
                            FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED
                        },
                        bindingId = updated.bindingId,
                        pluginId = updated.pluginId,
                        engineId = updated.engineId,
                        previousCacheIdentity = null,
                        currentCacheIdentity = repoState.cacheIdentity,
                        displayName = updated.displayName,
                        version = repoState.version,
                        preflightKind = null,
                        message = if (outcome.persisted) "已恢复开发目录自动跟踪" else "恢复跟踪持久化失败，已保持暂停",
                        timestampMs = clock.nowMs()
                    )
                )
            }
            if (!outcome.persisted) {
                throw FileTtsBindingPersistenceException(null, "恢复跟踪持久化失败，已保持暂停")
            }
            updated
        }
    }

    /**
     * Removes one binding strictly AFTER persisting the updated snapshot.
     * Serializes grant release under `treeGrantLockFor(treeUri)` so a concurrent bind on the same
     * tree can never acquire an authorization right before a stale release revokes it.
     */
    fun unbind(pluginId: FilePluginId): Boolean {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "解除开发目录绑定")
        ensureBindingStoreReady()
        return withWriteFence("解除开发目录绑定") {
            val coord = coordinatorFor(pluginId)
            var removed: DevPluginBinding? = null
            var shouldReleaseGrant = false
            while (true) {
                val targetTreeUri = synchronized(stateLock) { bindings[pluginId]?.treeUri } ?: return@withWriteFence false
                var retryForTreeChange = false
                synchronized(treeGrantLockFor(targetTreeUri)) {
                    synchronized(coord.applyLock) {
                        var releaseTreeUri: String? = null
                        val outcome = commitBindingMutation { currentBindings, currentOwned ->
                            val existing = currentBindings[pluginId]
                                ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                            if (existing.treeUri != targetTreeUri) {
                                retryForTreeChange = true
                                return@commitBindingMutation BindingMutationPlan.Abort(null)
                            }
                            val nextMap = LinkedHashMap(currentBindings).apply { remove(pluginId) }
                            val nextOwned = LinkedHashSet(currentOwned)
                            val stillReferenced = synchronized(stateLock) {
                                isTreeReferencedLocked(existing.treeUri, nextMap)
                            }
                            val isOwned = synchronized(stateLock) {
                                existing.treeUri in nextOwned || existing.treeUri in transientOwnedTrees
                            }
                            val releaseThis = !stillReferenced && isOwned
                            if (releaseThis) {
                                nextOwned.remove(existing.treeUri)
                                releaseTreeUri = existing.treeUri
                            }
                            val failMap = LinkedHashMap(currentBindings).apply {
                                put(pluginId, existing.copy(pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED))
                            }
                            BindingMutationPlan.Persist(
                                nextBindings = nextMap,
                                nextOwnedTrees = nextOwned,
                                onFailureBindings = failMap,
                                clearTransientOwnedTrees = if (releaseThis) setOf(existing.treeUri) else emptySet(),
                                result = existing to releaseThis
                            )
                        }
                        if (retryForTreeChange) return@synchronized
                        val pair = outcome.result
                        if (outcome.aborted || pair == null) {
                            return@withWriteFence false
                        }
                        val (existing, releaseThis) = pair
                        if (!outcome.persisted) {
                            recordBindingDiagnostic("解除绑定持久化失败（plugin=${pluginId.pluginId}），已保留原绑定并暂停自动重载")
                            if (!closed.get()) {
                                emitSimpleEvent(
                                    existing,
                                    FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED,
                                    "解除绑定持久化失败，已保留原绑定并暂停自动重载"
                                )
                            }
                            throw FileTtsBindingPersistenceException(
                                null,
                                "解除开发绑定持久化失败，原绑定与授权均已保留，请重试"
                            )
                        }
                        coord.bindingEpoch.incrementAndGet()
                        removed = existing
                        shouldReleaseGrant = releaseThis && releaseTreeUri != null
                        if (shouldReleaseGrant) {
                            runCatching { documentAccess.releaseDirectoryPermission(FileTtsTreeRef(existing.treeUri)) }
                        }
                    }
                }
                if (!retryForTreeChange) break
            }

            val done = removed ?: return@withWriteFence false
            discardPendingConfirmation(pluginId)
            if (running.get()) {
                syncObserversAndPeriodicTask()
            }
            emitEvent(
                FileTtsDevEvent(
                    eventType = FileTtsDevEventType.UNBOUND,
                    bindingId = done.bindingId,
                    pluginId = done.pluginId,
                    engineId = done.engineId,
                    previousCacheIdentity = null,
                    currentCacheIdentity = repository.currentCacheIdentity(pluginId),
                    displayName = done.displayName,
                    version = done.appliedVersion,
                    preflightKind = null,
                    message = "已解除开发目录绑定",
                    timestampMs = clock.nowMs()
                )
            )
            true
        }
    }

    internal fun onPluginRolledBack(
        pluginId: FilePluginId,
        newState: FileTtsPluginRecordState,
        previousCacheIdentity: FileTtsCacheIdentity?
    ) {
        coordinatorFor(pluginId).bindingEpoch.incrementAndGet()
        discardPendingConfirmation(pluginId)
        val outcome: BindingCommitOutcome<Pair<DevPluginBinding, DevPluginBinding>?>
        if (bindingStoreReady.get()) {
            outcome = commitBindingMutation { currentBindings, currentOwned ->
                val cur = currentBindings[pluginId]
                    ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                val next = cur.copy(
                    appliedVersion = newState.version,
                    appliedGeneration = newState.generation,
                    appliedContentSha256 = newState.contentSha256,
                    appliedPackageSha256 = newState.packageSha256,
                    pausedReason = DevBindingPauseReason.ROLLED_BACK_HOLD,
                    rollbackSuppressedPackageSha256 = cur.appliedPackageSha256
                )
                val pausedFallback = next.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                BindingMutationPlan.Persist(
                    nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, next) },
                    nextOwnedTrees = currentOwned,
                    onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) },
                    result = next to pausedFallback
                )
            }
        } else {
            val pair = synchronized(stateLock) {
                val cur = bindings[pluginId] ?: return@synchronized null
                val next = cur.copy(
                    appliedVersion = newState.version,
                    appliedGeneration = newState.generation,
                    appliedContentSha256 = newState.contentSha256,
                    appliedPackageSha256 = newState.packageSha256,
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED,
                    rollbackSuppressedPackageSha256 = cur.appliedPackageSha256
                )
                bindings[pluginId] = next
                publishLiveBindingsLocked()
                next to next
            }
            outcome = BindingCommitOutcome(persisted = false, aborted = pair == null, result = pair)
        }
        val pair = outcome.result ?: return
        val finalBinding = if (outcome.persisted) pair.first else pair.second
        if (!outcome.persisted) {
            recordBindingDiagnostic("回滚暂停状态持久化失败（plugin=${pluginId.pluginId}），已在内存保守暂停")
        }
        if (!closed.get()) {
            emitEvent(
                FileTtsDevEvent(
                    eventType = if (outcome.persisted) {
                        FileTtsDevEventType.PAUSED_AFTER_ROLLBACK
                    } else {
                        FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED
                    },
                    bindingId = finalBinding.bindingId,
                    pluginId = finalBinding.pluginId,
                    engineId = finalBinding.engineId,
                    previousCacheIdentity = previousCacheIdentity,
                    currentCacheIdentity = newState.cacheIdentity,
                    displayName = finalBinding.displayName,
                    version = newState.version,
                    preflightKind = null,
                    message = if (outcome.persisted) {
                        "插件已回滚，已暂停自动重载，需明确恢复跟踪"
                    } else {
                        "插件已回滚，但暂停状态持久化失败，已在内存暂停自动重载"
                    },
                    timestampMs = clock.nowMs()
                )
            )
        }
    }

    internal fun onPluginMutatedExternally(pluginId: FilePluginId) {
        coordinatorFor(pluginId).bindingEpoch.incrementAndGet()
        discardPendingConfirmation(pluginId)
        val repoState = repository.getPluginState(pluginId)
        val nextReason = when {
            repoState == null || repoState.status != FileTtsPluginRecordStatus.ACTIVE || repoState.manuallyDisabled ->
                DevBindingPauseReason.PLUGIN_DISABLED_OR_REMOVED
            else ->
                DevBindingPauseReason.REPO_STATE_MISMATCH
        }
        if (bindingStoreReady.get()) {
            val outcome = commitBindingMutation { currentBindings, currentOwned ->
                val cur = currentBindings[pluginId]
                    ?: return@commitBindingMutation BindingMutationPlan.Abort(Unit)
                if (cur.pausedReason == nextReason) {
                    return@commitBindingMutation BindingMutationPlan.NoOp(Unit)
                }
                val next = cur.copy(pausedReason = nextReason)
                val pausedFallback = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                BindingMutationPlan.Persist(
                    nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, next) },
                    nextOwnedTrees = currentOwned,
                    onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) },
                    result = Unit
                )
            }
            if (!outcome.persisted && !outcome.aborted) {
                recordBindingDiagnostic("外部变更暂停状态持久化失败（plugin=${pluginId.pluginId}），已在内存保守暂停")
            }
        } else {
            synchronized(stateLock) {
                val cur = bindings[pluginId] ?: return@synchronized
                if (cur.pausedReason == nextReason) return@synchronized
                bindings[pluginId] = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                publishLiveBindingsLocked()
            }
            recordBindingDiagnostic("外部变更暂停状态未能持久化（绑定存储未就绪，plugin=${pluginId.pluginId}）")
        }
    }

    internal fun onTreeSignalForTest(treeRef: FileTtsTreeRef) {
        onTreeChangedHint(treeRef.rawTreeUri)
    }

    private fun reconcileInternal(isStartup: Boolean) {
        // On live reload only, probe currently active TEMPORARY bindings OUTSIDE bindingPersistLock.
        // Startup reconciliation never assumes a new process still holds temporary URI permissions.
        val verifiedLiveTempBindings = if (isStartup) {
            emptySet()
        } else {
            val candidates = synchronized(stateLock) {
                bindings.values.filter {
                    it.permissionMode == DevPermissionMode.TEMPORARY && it.pausedReason == null
                }
            }
            val verified = HashSet<TempBindingKey>()
            val checkedTrees = HashMap<String, Boolean>()
            for (b in candidates) {
                val granted = checkedTrees.getOrPut(b.treeUri) {
                    documentAccess.checkDirectoryReadPermission(
                        FileTtsTreeRef(b.treeUri),
                        DevPermissionMode.TEMPORARY
                    ) == DirectoryPermissionCheckResult.GRANTED
                }
                if (granted) {
                    verified.add(TempBindingKey.from(b))
                }
            }
            verified
        }

        val orphanedCandidates: List<String> = synchronized(bindingPersistLock) {
            val snapshot = try {
                bindingStore.loadSnapshot()
            } catch (_: Throwable) {
                bindingStoreReady.set(false)
                recordBindingDiagnostic("加载开发绑定快照失败，已禁止覆盖写入")
                return
            }
            bindingStoreReady.set(true)
            var dirty = false
            val reconciled = LinkedHashMap<FilePluginId, DevPluginBinding>(snapshot.bindings.size)
            for (binding in snapshot.bindings) {
                var next = binding
                if (next.permissionMode == DevPermissionMode.TEMPORARY) {
                    val stillGrantedLive = !isStartup &&
                        next.pausedReason == null &&
                        TempBindingKey.from(next) in verifiedLiveTempBindings
                    if (!stillGrantedLive) {
                        if (isStartup || next.pausedReason == null) {
                            next = next.copy(pausedReason = DevBindingPauseReason.PERMISSION_LOST)
                        }
                    } else {
                        next = reconcileAgainstRepository(next)
                    }
                } else {
                    next = reconcileAgainstRepository(next)
                }
                if (next != binding) dirty = true
                reconciled[next.pluginId] = next
            }
            var persistOk = true
            if (dirty) {
                persistOk = try {
                    bindingStore.saveSnapshot(DevBindingsSnapshot(reconciled.values.toList(), snapshot.frozenOwnedTrees))
                    true
                } catch (_: Throwable) {
                    recordBindingDiagnostic("启动对账写回开发绑定快照失败，已在内存保守暂停")
                    false
                }
            }
            synchronized(stateLock) {
                bindings.clear()
                persistedBindingTrees.clear()
                if (persistOk) {
                    bindings.putAll(reconciled)
                    for ((id, b) in reconciled) {
                        persistedBindingTrees[id] = b.treeUri
                    }
                } else {
                    for ((id, b) in reconciled) {
                        bindings[id] = b.copy(
                            autoReloadEnabled = false,
                            pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                        )
                    }
                    for (b in snapshot.bindings) {
                        persistedBindingTrees[b.pluginId] = b.treeUri
                    }
                }
                persistedOwnedTrees.clear()
                persistedOwnedTrees.addAll(snapshot.frozenOwnedTrees)
                publishLiveBindingsLocked()
                // Collect unreferenced persisted exclusive trees strictly outside bindingPersistLock
                // so treeGrantLockFor -> bindingPersistLock lock order is preserved during revocation.
                if (persistOk) {
                    snapshot.frozenOwnedTrees.filter { !isTreeReferencedLocked(it, reconciled) }
                } else {
                    emptyList()
                }
            }
        }
        for (treeUri in orphanedCandidates) {
            maybeReleaseTreeGrantIfUnused(treeUri, allowDuringClose = false)
        }
    }

    private fun reconcileAgainstRepository(binding: DevPluginBinding): DevPluginBinding {
        val repoState = repository.getPluginState(binding.pluginId)
        return when {
            repoState == null || repoState.status != FileTtsPluginRecordStatus.ACTIVE || repoState.manuallyDisabled ->
                binding.copy(pausedReason = DevBindingPauseReason.PLUGIN_DISABLED_OR_REMOVED)
            repoState.engineId != binding.engineId ||
                repoState.authInstanceId != binding.authInstanceId ||
                repoState.generation != binding.appliedGeneration ||
                repoState.packageSha256 != binding.appliedPackageSha256 -> {
                if (binding.pausedReason != DevBindingPauseReason.ROLLED_BACK_HOLD) {
                    binding.copy(pausedReason = DevBindingPauseReason.REPO_STATE_MISMATCH)
                } else {
                    binding
                }
            }
            else -> binding
        }
    }

    private fun syncObserversAndPeriodicTask() {
        val myInvalidation = invalidationEpoch.get()
        val desiredTrees: Set<String>
        val observersToClose = ArrayList<FileTtsDevChangeSignal>()
        val debouncesToCancel = ArrayList<FileTtsCancellable>()
        val toOpen = ArrayList<String>()

        synchronized(observerSyncLock) {
            synchronized(stateLock) {
                if (!running.get() || closed.get() || invalidationEpoch.get() != myInvalidation) return
                desiredTrees = bindings.values
                    .filter { it.autoReloadEnabled && it.pausedReason == null }
                    .mapTo(LinkedHashSet()) { it.treeUri }

                val obsIter = activeObservers.entries.iterator()
                while (obsIter.hasNext()) {
                    val entry = obsIter.next()
                    if (entry.key !in desiredTrees) {
                        observersToClose.add(entry.value)
                        obsIter.remove()
                    }
                }
                val debIter = pendingDebounces.entries.iterator()
                while (debIter.hasNext()) {
                    val entry = debIter.next()
                    if (entry.key !in desiredTrees) {
                        debouncesToCancel.add(entry.value)
                        debIter.remove()
                    }
                }
                for (treeUri in desiredTrees) {
                    if (!activeObservers.containsKey(treeUri)) {
                        toOpen.add(treeUri)
                    }
                }
            }
            for (c in debouncesToCancel) c.cancel()
            for (obs in observersToClose) runCatching { obs.close() }

            // Register new observers strictly outside stateLock.
            for (treeUri in toOpen) {
                if (!running.get() || closed.get() || invalidationEpoch.get() != myInvalidation) break
                val observer = runCatching {
                    changeSignalFactory.observeTree(FileTtsTreeRef(treeUri)) {
                        onTreeChangedHint(treeUri)
                    }
                }.getOrNull() ?: continue
                var closeImmediately = false
                synchronized(stateLock) {
                    if (!running.get() || closed.get() || invalidationEpoch.get() != myInvalidation ||
                        activeObservers.containsKey(treeUri)
                    ) {
                        closeImmediately = true
                    } else {
                        activeObservers[treeUri] = observer
                    }
                }
                if (closeImmediately) {
                    runCatching { observer.close() }
                }
            }
        }

        if (desiredTrees.isNotEmpty() && running.get() && !closed.get() && invalidationEpoch.get() == myInvalidation) {
            ensurePeriodicScheduled()
        } else {
            val prev = synchronized(stateLock) {
                periodicTask.also { periodicTask = null }
            }
            prev?.cancel()
        }
    }

    private fun ensurePeriodicScheduled() {
        synchronized(stateLock) {
            if (periodicTask != null || !running.get() || closed.get()) return
            val mySession = sessionEpoch.get()
            val myInvalidation = invalidationEpoch.get()
            periodicTask = scheduler.schedule(scanConfig.periodicCheckIntervalMs) {
                if (!running.get() || closed.get() ||
                    sessionEpoch.get() != mySession ||
                    invalidationEpoch.get() != myInvalidation
                ) return@schedule
                try {
                    scanEligibleBindings(
                        isManualRefresh = false,
                        targetPluginId = null,
                        capturedSessionEpoch = mySession,
                        capturedInvalidationEpoch = myInvalidation
                    )
                } finally {
                    synchronized(stateLock) {
                        periodicTask = null
                    }
                    if (running.get() && !closed.get() &&
                        sessionEpoch.get() == mySession &&
                        invalidationEpoch.get() == myInvalidation
                    ) {
                        val hasActive = synchronized(stateLock) {
                            bindings.values.any { it.autoReloadEnabled && it.pausedReason == null }
                        }
                        if (hasActive) {
                            ensurePeriodicScheduled()
                        }
                    }
                }
            }
        }
    }

    private fun onTreeChangedHint(treeUri: String) {
        if (!running.get() || closed.get()) return
        val mySession = sessionEpoch.get()
        val myInvalidation = invalidationEpoch.get()
        val prevCancel = synchronized(stateLock) {
            val old = pendingDebounces.remove(treeUri)
            val scheduled = scheduler.schedule(scanConfig.debounceMs) {
                synchronized(stateLock) {
                    pendingDebounces.remove(treeUri)
                }
                if (!running.get() || closed.get() ||
                    sessionEpoch.get() != mySession ||
                    invalidationEpoch.get() != myInvalidation
                ) return@schedule
                scanEligibleBindings(
                    isManualRefresh = false,
                    targetPluginId = null,
                    capturedSessionEpoch = mySession,
                    capturedInvalidationEpoch = myInvalidation,
                    treeFilter = treeUri
                )
            }
            pendingDebounces[treeUri] = scheduled
            old
        }
        prevCancel?.cancel()
    }

    private fun scanEligibleBindings(
        isManualRefresh: Boolean,
        targetPluginId: FilePluginId?,
        capturedSessionEpoch: Long,
        capturedInvalidationEpoch: Long,
        treeFilter: String? = null
    ) {
        // Freeze BOTH the full binding identity AND its bindingEpoch inside ONE short lock snapshot!
        val targets = synchronized(stateLock) {
            bindings.values
                .filter { b ->
                    (targetPluginId == null || b.pluginId == targetPluginId) &&
                        (treeFilter == null || b.treeUri == treeFilter) &&
                        b.autoReloadEnabled &&
                        b.pausedReason == null
                }
                .map { b ->
                    CapturedBatchTarget(
                        binding = b,
                        capturedBindingEpoch = coordinatorFor(b.pluginId).bindingEpoch.get()
                    )
                }
        }
        for (target in targets) {
            scanSingleBinding(
                target = target,
                isManualRefresh = isManualRefresh,
                mySessionEpoch = capturedSessionEpoch,
                myInvalidationEpoch = capturedInvalidationEpoch
            )
        }
    }

    private fun scanSingleBinding(
        target: CapturedBatchTarget,
        isManualRefresh: Boolean,
        mySessionEpoch: Long,
        myInvalidationEpoch: Long
    ) {
        val initialBinding = target.binding
        val capturedBindingEpoch = target.capturedBindingEpoch
        val pluginId = initialBinding.pluginId
        val coord = coordinatorFor(pluginId)

        // Verify the captured binding is STILL current AND reserve capacity BEFORE incrementing scanSeq!
        // A throttled or rejected refresh must never invalidate already-accepted in-flight scans.
        if (!isBindingStillIdentical(pluginId, initialBinding, capturedBindingEpoch) ||
            isSessionInvalidated(mySessionEpoch, myInvalidationEpoch, isManualRefresh)
        ) {
            return
        }

        if (!inFlightSafPermits.tryAcquire()) {
            if (isManualRefresh) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "开发目录扫描繁忙，请稍后重试",
                    retryable = true
                )
            }
            return
        }
        val cleanupReservation = FileTtsCancelDispatcher.tryReserveOperation()
        if (cleanupReservation == null) {
            inFlightSafPermits.release()
            if (isManualRefresh) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "清理队列繁忙，请稍后重试",
                    retryable = true
                )
            }
            return
        }
        val reg = registerReadCancellationOrNull(myInvalidationEpoch, cleanupReservation)
        if (reg == null) {
            cleanupReservation.releaseUnused()
            inFlightSafPermits.release()
            return
        }
        val (flightId, readCancellation) = reg
        if (!isBindingStillIdentical(pluginId, initialBinding, capturedBindingEpoch) ||
            isSessionInvalidated(mySessionEpoch, myInvalidationEpoch, isManualRefresh)
        ) {
            unregisterReadCancellation(flightId)
            cleanupReservation.releaseUnused()
            inFlightSafPermits.release()
            return
        }
        val myScanSeq = coord.scanSeq.incrementAndGet()

        // Re-check immediately in case binding changed concurrently during increment.
        if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
            unregisterReadCancellation(flightId)
            cleanupReservation.releaseUnused()
            inFlightSafPermits.release()
            return
        }
        val scanContext = ScanContext(
            sessionEpoch = mySessionEpoch,
            invalidationEpoch = myInvalidationEpoch,
            scanSeq = myScanSeq,
            isManualRefresh = isManualRefresh
        )
        try {
            val treeRef = FileTtsTreeRef(initialBinding.treeUri)
            when (documentAccess.checkDirectoryReadPermission(treeRef, initialBinding.permissionMode)) {
                DirectoryPermissionCheckResult.GRANTED -> Unit
                DirectoryPermissionCheckResult.TRANSIENT_ERROR -> {
                    if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                        emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "暂时无法校验目录权限，已保留当前版本")
                    }
                    return
                }
                DirectoryPermissionCheckResult.REVOKED -> {
                    if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                        discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                        pauseBindingIfMatching(
                            initialBinding,
                            capturedBindingEpoch,
                            DevBindingPauseReason.PERMISSION_LOST,
                            FileTtsDevEventType.PERMISSION_REVOKED,
                            "目录读取权限已失效，请重新选择目录",
                            scanContext
                        )
                    }
                    return
                }
            }

            if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                return
            }

            val repoState = repository.getPluginState(pluginId)
            if (repoState == null || repoState.status != FileTtsPluginRecordStatus.ACTIVE || repoState.manuallyDisabled) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    pauseBindingIfMatching(
                        initialBinding,
                        capturedBindingEpoch,
                        DevBindingPauseReason.PLUGIN_DISABLED_OR_REMOVED,
                        FileTtsDevEventType.PAUSED_STATE_MISMATCH,
                        "插件已禁用或移除，已暂停自动重载",
                        scanContext
                    )
                }
                return
            }
            if (repoState.engineId != initialBinding.engineId ||
                repoState.authInstanceId != initialBinding.authInstanceId ||
                repoState.generation != initialBinding.appliedGeneration ||
                repoState.packageSha256 != initialBinding.appliedPackageSha256
            ) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    pauseBindingIfMatching(
                        initialBinding,
                        capturedBindingEpoch,
                        DevBindingPauseReason.REPO_STATE_MISMATCH,
                        FileTtsDevEventType.PAUSED_STATE_MISMATCH,
                        "仓库状态与绑定不一致，已暂停自动重载",
                        scanContext
                    )
                }
                return
            }

            val listing = try {
                documentAccess.listDirectChildren(treeRef, scanConfig.maxChildrenScanned, readCancellation)
            } catch (e: FileTtsAdapterException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    if (e.errorCode == FileTtsAdapterErrorCode.PERMISSION_DENIED) {
                        discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                        pauseBindingIfMatching(
                            initialBinding,
                            capturedBindingEpoch,
                            DevBindingPauseReason.PERMISSION_LOST,
                            FileTtsDevEventType.PERMISSION_REVOKED,
                            "无权读取绑定目录，已暂停自动重载",
                            scanContext
                        )
                    } else if (e.errorCode != FileTtsAdapterErrorCode.CANCELLED) {
                        emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "枚举绑定目录失败，已保留当前版本")
                    }
                }
                return
            } catch (_: SecurityException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    pauseBindingIfMatching(
                        initialBinding,
                        capturedBindingEpoch,
                        DevBindingPauseReason.PERMISSION_LOST,
                        FileTtsDevEventType.PERMISSION_REVOKED,
                        "无权读取绑定目录，已暂停自动重载",
                        scanContext
                    )
                }
                return
            } catch (_: Throwable) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "枚举绑定目录失败，已保留当前版本")
                }
                return
            }

            if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                return
            }

            val exactChild = listing.children.firstOrNull { !it.isDirectory && it.documentId == initialBinding.documentId }
            if (exactChild == null) {
                discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                val sameNameOther = listing.children.firstOrNull { child ->
                    if (child.isDirectory) return@firstOrNull false
                    val safeName = FileTtsSanitizer.sanitizeDisplayNameOrNull(child.displayName) ?: return@firstOrNull false
                    !FileTtsSanitizer.isEditorTempOrHiddenFile(safeName) && safeName == initialBinding.displayName
                }
                if (sameNameOther != null) {
                    pauseBindingIfMatching(
                        initialBinding,
                        capturedBindingEpoch,
                        DevBindingPauseReason.DOCUMENT_IDENTITY_CHANGED,
                        FileTtsDevEventType.DOCUMENT_IDENTITY_CHANGED,
                        "原绑定文档已被替换，禁止自动接管同名文件，请重新绑定",
                        scanContext
                    )
                } else if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.SOURCE_MISSING_KEPT_PREVIOUS, "绑定文档暂不存在，已保留当前版本")
                }
                return
            }

            val safeChildName = FileTtsSanitizer.sanitizeDisplayNameOrNull(exactChild.displayName)
            if (safeChildName == null || FileTtsSanitizer.isEditorTempOrHiddenFile(safeChildName)) {
                discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "绑定文档名称异常或为临时文件，已保留当前版本")
                }
                return
            }
            if (exactChild.reportedSizeBytes == 0L) {
                discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "检测到空文件（可能正在保存），已保留当前版本")
                }
                return
            }

            val report: FileTtsPreflightReport
            try {
                val opened = documentAccess.openChildDocument(treeRef, exactChild.documentId, readCancellation)
                val trackedStream = registerAbortableStreamOrClose(
                    delegate = opened.inputStream,
                    myInvalidation = myInvalidationEpoch,
                    readCancellation = readCancellation,
                    reservation = cleanupReservation,
                    staleCheck = {
                        isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)
                    }
                ) ?: return
                try {
                    val safeName = FileTtsSanitizer.sanitizeDisplayName(opened.displayName)
                    if (FileTtsSanitizer.isEditorTempOrHiddenFile(safeName)) {
                        throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_CANDIDATE, "临时文件")
                    }
                    if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                        return
                    }
                    report = repository.preflightImport(
                        source = FilePluginSource.DEV,
                        fileName = safeName,
                        input = trackedStream,
                        expectedPluginId = initialBinding.pluginId,
                        expectedEngineId = initialBinding.engineId
                    )
                } finally {
                    closeAndUnregisterStream(trackedStream)
                }
            } catch (e: FileTtsAdapterException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    if (e.errorCode == FileTtsAdapterErrorCode.PERMISSION_DENIED) {
                        discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                        pauseBindingIfMatching(
                            initialBinding,
                            capturedBindingEpoch,
                            DevBindingPauseReason.PERMISSION_LOST,
                            FileTtsDevEventType.PERMISSION_REVOKED,
                            "读取绑定文档权限已失效",
                            scanContext
                        )
                    } else if (e.errorCode == FileTtsAdapterErrorCode.INVALID_CANDIDATE) {
                        discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                        emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "开发文件无效，已保留当前版本")
                    } else if (e.errorCode != FileTtsAdapterErrorCode.CANCELLED && e.errorCode != FileTtsAdapterErrorCode.CLOSED) {
                        emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "读取绑定文档失败，已保留当前版本")
                    }
                }
                return
            } catch (_: SecurityException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    pauseBindingIfMatching(
                        initialBinding,
                        capturedBindingEpoch,
                        DevBindingPauseReason.PERMISSION_LOST,
                        FileTtsDevEventType.PERMISSION_REVOKED,
                        "读取绑定文档权限已失效",
                        scanContext
                    )
                }
                return
            } catch (_: IOException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "读取绑定文档流失败，已保留当前版本")
                }
                return
            } catch (_: FileTtsPluginException) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "开发文件校验失败或尚未写完，已保留当前版本")
                }
                return
            } catch (_: Throwable) {
                if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS, "读取开发文件发生未知错误，已保留当前版本")
                }
                return
            }

            if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                if (report.canApply) {
                    discardTokenSafe(report.token)
                }
                return
            }

            if (report.kind == FileTtsPreflightKind.NO_OP_SAME_CONTENT) {
                discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                if (isManualRefresh && !isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    emitSimpleEvent(initialBinding, FileTtsDevEventType.NO_CHANGE, "内容摘要无变化")
                }
                return
            }

            val isAutoEligible =
                (report.kind == FileTtsPreflightKind.COMPATIBLE_UPDATE ||
                    report.kind == FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE) &&
                    !report.requiresExplicitReauth &&
                    report.reauthReasons.isEmpty() &&
                    report.removedSpeakers.isEmpty() &&
                    report.removedConfigKeys.isEmpty() &&
                    report.samePluginIdOtherSources.isEmpty()

            if (!isAutoEligible) {
                val tokenForUi: String? = if (report.canApply) {
                    val now = clock.nowMs()
                    var replacedOldToken: String? = null
                    val keptOrNew = synchronized(stateLock) {
                        if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                            null
                        } else {
                            val active = activePendingConfirmations[pluginId]
                            val existing = pendingConfirmations[pluginId]
                            if (active != null &&
                                active.pending.matchesCandidate(report, initialBinding, capturedBindingEpoch)
                            ) {
                                // Rescan observed the exact same candidate currently being confirmed:
                                // do NOT invalidate it and do NOT leave a duplicate pending entry behind.
                                active.pending to true
                            } else if (existing != null &&
                                now < existing.expiresAtMs &&
                                existing.matchesCandidate(report, initialBinding, capturedBindingEpoch)
                            ) {
                                existing to true
                            } else {
                                if (active != null) {
                                    // A different candidate superseded the in-flight confirmation before commit.
                                    active.invalidated.set(true)
                                }
                                val fresh = PendingDevConfirmation(
                                    report = report,
                                    bindingId = initialBinding.bindingId,
                                    snapshotBinding = initialBinding,
                                    displayName = initialBinding.displayName,
                                    createdBindingEpoch = capturedBindingEpoch,
                                    expiresAtMs = now + scanConfig.previewTtlMs
                                )
                                val prev = pendingConfirmations.put(pluginId, fresh)
                                if (prev != null && prev.report.token != report.token) {
                                    replacedOldToken = prev.report.token
                                }
                                fresh to false
                            }
                        }
                    }
                    if (keptOrNew == null) {
                        discardTokenSafe(report.token)
                        return
                    }
                    val (activePending, reusedExisting) = keptOrNew
                    if (reusedExisting) {
                        discardTokenSafe(report.token)
                    } else if (replacedOldToken != null) {
                        discardTokenSafe(replacedOldToken)
                    }
                    activePending.report.token
                } else {
                    discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)
                    null
                }
                if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                    return
                }
                val eventType = if (report.requiresExplicitReauth || report.reauthReasons.isNotEmpty()) {
                    FileTtsDevEventType.REAUTH_REQUIRED
                } else {
                    FileTtsDevEventType.MANUAL_CONFIRMATION_REQUIRED
                }
                emitEvent(
                    FileTtsDevEvent(
                        eventType = eventType,
                        bindingId = initialBinding.bindingId,
                        pluginId = initialBinding.pluginId,
                        engineId = initialBinding.engineId,
                        previousCacheIdentity = repository.currentCacheIdentity(pluginId),
                        currentCacheIdentity = null,
                        displayName = initialBinding.displayName,
                        version = report.version,
                        preflightKind = report.kind,
                        reauthReasons = report.reauthReasons,
                        removedSpeakers = report.removedSpeakers,
                        addedSpeakers = report.addedSpeakers,
                        removedConfigKeys = report.removedConfigKeys,
                        addedConfigKeys = report.addedConfigKeys,
                        pendingConfirmationToken = tokenForUi,
                        message = if (eventType == FileTtsDevEventType.REAUTH_REQUIRED) {
                            "检测到需要重新授权的变更，已保留旧版等待人工确认"
                        } else {
                            "检测到需要人工确认的变更，已保留旧版"
                        },
                        timestampMs = clock.nowMs()
                    )
                )
                return
            }

            discardPendingConfirmationIfMatching(initialBinding, capturedBindingEpoch, scanContext)

            val gate = writerGate
            val applyAction = {
                synchronized(coord.applyLock) {
                    if (isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                        discardTokenSafe(report.token)
                        return@synchronized
                    }

                    val previousCacheId = repository.currentCacheIdentity(pluginId)
                    val preCommitGuard: () -> Unit = {
                        // Lock-free validation immediately before blob write AND inside commitLock before single commit point.
                        if (isScanStaleLockFree(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                            throw FileTtsAdapterException(
                                FileTtsAdapterErrorCode.CANCELLED,
                                "提交前会话或绑定已失效，已取消应用"
                            )
                        }
                    }

                    val newState = try {
                        repository.applyImport(report.createConfirmation(allowReauthorization = false), preCommitGuard)
                    } catch (e: FileTtsAdapterException) {
                        discardTokenSafe(report.token)
                        if (e.errorCode != FileTtsAdapterErrorCode.CANCELLED && e.errorCode != FileTtsAdapterErrorCode.CLOSED &&
                            !isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)
                        ) {
                            emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "应用开发更新被拒绝，已保留当前版本")
                        }
                        return@synchronized
                    } catch (_: Throwable) {
                        discardTokenSafe(report.token)
                        if (!isScanStale(coord, initialBinding, mySessionEpoch, myInvalidationEpoch, capturedBindingEpoch, myScanSeq, isManualRefresh)) {
                            emitSimpleEvent(initialBinding, FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS, "应用开发更新被拒绝，已保留当前版本")
                        }
                        return@synchronized
                    }

                    // Irreversible repository commit succeeded: ALWAYS align binding state with repo!
                    val outcome = commitBindingMutation { currentBindings, currentOwned ->
                        val cur = currentBindings[pluginId]
                            ?: return@commitBindingMutation BindingMutationPlan.Abort(Unit)
                        if (!matchesBindingIdentity(cur, initialBinding)) {
                            return@commitBindingMutation BindingMutationPlan.Abort(Unit)
                        }
                        val updated = cur.copy(
                            appliedVersion = newState.version,
                            appliedGeneration = newState.generation,
                            appliedContentSha256 = newState.contentSha256,
                            appliedPackageSha256 = newState.packageSha256,
                            rollbackSuppressedPackageSha256 = null
                        )
                        val pausedFallback = updated.copy(
                            autoReloadEnabled = false,
                            pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                        )
                        BindingMutationPlan.Persist(
                            nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, updated) },
                            nextOwnedTrees = currentOwned,
                            onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, pausedFallback) },
                            result = Unit
                        )
                    }

                    val sessionLive = !isSessionInvalidated(mySessionEpoch, myInvalidationEpoch, isManualRefresh) && !closed.get()
                    if (outcome.aborted) {
                        recordBindingDiagnostic(
                            "自动重载已提交至仓库（plugin=${pluginId.pluginId}, gen=${newState.generation}），" +
                                "但绑定已变更或移除，未覆盖最新绑定"
                        )
                        return@synchronized
                    }
                    if (!outcome.persisted) {
                        recordBindingDiagnostic(
                            "自动重载已提交至仓库（plugin=${pluginId.pluginId}, gen=${newState.generation}），" +
                                "但绑定持久化失败，已保守暂停自动重载"
                        )
                        // Suppress late UI event if stop() / close() occurred after irreversible commit started.
                        if (sessionLive) {
                            emitEvent(
                                FileTtsDevEvent(
                                    eventType = FileTtsDevEventType.PAUSED_PERSISTENCE_FAILED,
                                    bindingId = initialBinding.bindingId,
                                    pluginId = pluginId,
                                    engineId = initialBinding.engineId,
                                    previousCacheIdentity = previousCacheId,
                                    currentCacheIdentity = newState.cacheIdentity,
                                    displayName = initialBinding.displayName,
                                    version = newState.version,
                                    preflightKind = report.kind,
                                    addedSpeakers = report.addedSpeakers,
                                    addedConfigKeys = report.addedConfigKeys,
                                    message = "更新已提交至仓库，但绑定持久化失败，已暂停自动重载",
                                    timestampMs = clock.nowMs()
                                )
                            )
                        }
                        return@synchronized
                    }

                    // Suppress late UI event if stop() occurred after irreversible commit started.
                    if (sessionLive) {
                        emitEvent(
                            FileTtsDevEvent(
                                eventType = FileTtsDevEventType.AUTO_RELOADED,
                                bindingId = initialBinding.bindingId,
                                pluginId = pluginId,
                                engineId = initialBinding.engineId,
                                previousCacheIdentity = previousCacheId,
                                currentCacheIdentity = newState.cacheIdentity,
                                displayName = initialBinding.displayName,
                                version = newState.version,
                                preflightKind = report.kind,
                                addedSpeakers = report.addedSpeakers,
                                addedConfigKeys = report.addedConfigKeys,
                                message = "已自动重载兼容更新",
                                timestampMs = clock.nowMs()
                            )
                        )
                    }
                }
            }
            try {
                if (gate != null) {
                    gate.withWriteGuard("自动重载开发插件") { applyAction() }
                } else {
                    applyAction()
                }
            } catch (_: FileTtsAdapterException) {
                discardTokenSafe(report.token)
            }
        } finally {
            unregisterReadCancellation(flightId)
            cleanupReservation.releaseUnused()
            inFlightSafPermits.release()
        }
    }

    private fun isSessionInvalidated(
        mySessionEpoch: Long,
        myInvalidationEpoch: Long,
        isManualRefresh: Boolean
    ): Boolean {
        if (closed.get()) return true
        if (invalidationEpoch.get() != myInvalidationEpoch) return true
        if (!isManualRefresh && (!running.get() || sessionEpoch.get() != mySessionEpoch)) return true
        return false
    }

    private fun isBindingStillIdentical(
        pluginId: FilePluginId,
        expected: DevPluginBinding,
        expectedEpoch: Long
    ): Boolean {
        val coord = coordinatorFor(pluginId)
        if (coord.bindingEpoch.get() != expectedEpoch) return false
        val live = liveBindingsRef.get()[pluginId] ?: return false
        return matchesBindingIdentity(live, expected) && live.autoReloadEnabled && live.pausedReason == null
    }

    private fun matchesBindingIdentity(live: DevPluginBinding, expected: DevPluginBinding): Boolean =
        live.bindingId == expected.bindingId &&
            live.treeUri == expected.treeUri &&
            live.documentId == expected.documentId &&
            live.displayName == expected.displayName &&
            live.pluginId == expected.pluginId &&
            live.engineId == expected.engineId &&
            live.authInstanceId == expected.authInstanceId &&
            live.appliedGeneration == expected.appliedGeneration &&
            live.appliedPackageSha256 == expected.appliedPackageSha256 &&
            live.permissionMode == expected.permissionMode

    private fun isScanStale(
        coord: BindingCoordinator,
        expectedBinding: DevPluginBinding,
        mySessionEpoch: Long,
        myInvalidationEpoch: Long,
        capturedBindingEpoch: Long,
        myScanSeq: Long,
        isManualRefresh: Boolean
    ): Boolean = isScanStaleLockFree(
        coord,
        expectedBinding,
        mySessionEpoch,
        myInvalidationEpoch,
        capturedBindingEpoch,
        myScanSeq,
        isManualRefresh
    )

    private fun isScanStaleLockFree(
        coord: BindingCoordinator,
        expectedBinding: DevPluginBinding,
        mySessionEpoch: Long,
        myInvalidationEpoch: Long,
        capturedBindingEpoch: Long,
        myScanSeq: Long,
        isManualRefresh: Boolean
    ): Boolean {
        if (isSessionInvalidated(mySessionEpoch, myInvalidationEpoch, isManualRefresh)) return true
        if (coord.bindingEpoch.get() != capturedBindingEpoch) return true
        if (coord.scanSeq.get() != myScanSeq) return true
        val live = liveBindingsRef.get()[expectedBinding.pluginId] ?: return true
        return !matchesBindingIdentity(live, expectedBinding) || !live.autoReloadEnabled || live.pausedReason != null
    }

    private fun pauseBindingIfMatching(
        expectedBinding: DevPluginBinding,
        capturedBindingEpoch: Long,
        reason: DevBindingPauseReason,
        eventType: FileTtsDevEventType,
        message: String,
        scanContext: ScanContext?
    ) {
        val pluginId = expectedBinding.pluginId
        val coord = coordinatorFor(pluginId)

        fun isStillValidForPause(cur: DevPluginBinding): Boolean {
            if (closed.get()) return false
            if (coord.bindingEpoch.get() != capturedBindingEpoch) return false
            if (!matchesBindingIdentity(cur, expectedBinding)) return false
            if (scanContext != null) {
                if (isSessionInvalidated(scanContext.sessionEpoch, scanContext.invalidationEpoch, scanContext.isManualRefresh)) {
                    return false
                }
                if (coord.scanSeq.get() != scanContext.scanSeq) return false
                if (!cur.autoReloadEnabled || cur.pausedReason != null) return false
            }
            return true
        }

        val outcome: BindingCommitOutcome<DevPluginBinding?>
        if (bindingStoreReady.get()) {
            outcome = commitBindingMutation { currentBindings, currentOwned ->
                val cur = currentBindings[pluginId]
                    ?: return@commitBindingMutation BindingMutationPlan.Abort(null)
                if (!isStillValidForPause(cur)) {
                    return@commitBindingMutation BindingMutationPlan.Abort(null)
                }
                val paused = cur.copy(pausedReason = reason)
                val failFallback = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                BindingMutationPlan.Persist(
                    nextBindings = LinkedHashMap(currentBindings).apply { put(pluginId, paused) },
                    nextOwnedTrees = currentOwned,
                    onFailureBindings = LinkedHashMap(currentBindings).apply { put(pluginId, failFallback) },
                    result = paused
                )
            }
        } else {
            val paused = synchronized(stateLock) {
                val cur = bindings[pluginId] ?: return@synchronized null
                if (!isStillValidForPause(cur)) {
                    return@synchronized null
                }
                val failFallback = cur.copy(
                    autoReloadEnabled = false,
                    pausedReason = DevBindingPauseReason.BINDING_PERSISTENCE_FAILED
                )
                bindings[pluginId] = failFallback
                publishLiveBindingsLocked()
                failFallback
            }
            outcome = BindingCommitOutcome(persisted = false, aborted = paused == null, result = paused)
        }
        val paused = outcome.result ?: return
        if (outcome.aborted) return
        if (!outcome.persisted) {
            recordBindingDiagnostic(
                "暂停开发绑定持久化失败（plugin=${pluginId.pluginId}, reason=$reason），已在内存保守暂停"
            )
        } else {
            recordBindingDiagnostic("开发绑定已暂停（plugin=${pluginId.pluginId}, reason=$reason）")
        }
        val sessionLive = if (scanContext != null) {
            !isSessionInvalidated(scanContext.sessionEpoch, scanContext.invalidationEpoch, scanContext.isManualRefresh) &&
                coord.bindingEpoch.get() == capturedBindingEpoch &&
                coord.scanSeq.get() == scanContext.scanSeq &&
                !closed.get()
        } else {
            !closed.get()
        }
        if (sessionLive) {
            emitSimpleEvent(paused, eventType, message)
            if (running.get()) {
                syncObserversAndPeriodicTask()
            }
        }
    }

    private fun discardPendingConfirmationIfMatching(
        expectedBinding: DevPluginBinding,
        capturedBindingEpoch: Long,
        scanContext: ScanContext
    ) {
        val coord = coordinatorFor(expectedBinding.pluginId)
        val old = synchronized(stateLock) {
            if (isSessionInvalidated(scanContext.sessionEpoch, scanContext.invalidationEpoch, scanContext.isManualRefresh) ||
                coord.bindingEpoch.get() != capturedBindingEpoch ||
                coord.scanSeq.get() != scanContext.scanSeq
            ) {
                return@synchronized null
            }
            val active = activePendingConfirmations[expectedBinding.pluginId]
            if (active != null &&
                active.pending.createdBindingEpoch == capturedBindingEpoch &&
                matchesBindingIdentity(active.pending.snapshotBinding, expectedBinding)
            ) {
                active.invalidated.set(true)
            }
            val current = pendingConfirmations[expectedBinding.pluginId] ?: return@synchronized null
            if (current.createdBindingEpoch == capturedBindingEpoch &&
                matchesBindingIdentity(current.snapshotBinding, expectedBinding)
            ) {
                pendingConfirmations.remove(expectedBinding.pluginId)
            } else {
                null
            }
        } ?: return
        discardTokenAsyncIfMain(old.report.token)
    }

    private fun discardPendingConfirmation(pluginId: FilePluginId) {
        val old = synchronized(stateLock) {
            activePendingConfirmations[pluginId]?.invalidated?.set(true)
            pendingConfirmations.remove(pluginId)
        } ?: return
        discardTokenAsyncIfMain(old.report.token)
    }

    private fun sweepExpiredPendingAsyncIfMain() {
        val gate = writerGate
        val ticket = gate?.acquireCleanupTicketIfOpen()
        if (gate != null && ticket == null) {
            return
        }
        val now = clock.nowMs()
        val expiredConfirms = ArrayList<PendingDevConfirmation>()
        val expiredPreviews = ArrayList<TrackedPreview>()
        synchronized(stateLock) {
            val cIter = pendingConfirmations.entries.iterator()
            while (cIter.hasNext()) {
                val entry = cIter.next()
                if (now >= entry.value.expiresAtMs) {
                    expiredConfirms.add(entry.value)
                    cIter.remove()
                }
            }
            val pIter = pendingPreviews.entries.iterator()
            while (pIter.hasNext()) {
                val entry = pIter.next()
                if (now >= entry.value.expiresAtMs) {
                    expiredPreviews.add(entry.value)
                    pIter.remove()
                }
            }
        }
        if (expiredConfirms.isEmpty() && expiredPreviews.isEmpty()) {
            ticket?.release()
            return
        }
        val task = Runnable {
            try {
                val body: () -> Unit = {
                    for (c in expiredConfirms) discardTokenSafe(c.report.token)
                    for (p in expiredPreviews) {
                        if (p.preview.preflightReport.canApply) {
                            discardTokenSafe(p.preview.preflightReport.token)
                        }
                        maybeReleaseTreeGrantIfUnused(p.preview.treeRef.rawTreeUri, allowDuringClose = true)
                    }
                }
                if (ticket != null) {
                    ticket.useForCleanup(body)
                } else {
                    body()
                }
            } finally {
                ticket?.release()
            }
        }
        if (isMainThread()) {
            try {
                CLEANUP_EXECUTOR.execute(task)
            } catch (_: Throwable) {
                ticket?.release()
            }
        } else {
            task.run()
        }
    }

    /**
     * Releases an exclusively owned tree grant ONLY while holding [treeGrantLockFor], ensuring
     * a concurrent `previewBind` / `confirmBind` on the same directory cannot overlap and lose its grant.
     */
    private fun maybeReleaseTreeGrantIfUnused(
        treeUri: String,
        allowDuringClose: Boolean = false,
        forClose: Boolean = false
    ) {
        synchronized(treeGrantLockFor(treeUri)) {
            val isPersisted: Boolean
            val isTransient: Boolean
            val stillInUse: Boolean
            synchronized(stateLock) {
                isPersisted = treeUri in persistedOwnedTrees
                isTransient = treeUri in transientOwnedTrees
                stillInUse = if (forClose) {
                    isTreeReferencedForCloseLocked(treeUri)
                } else {
                    isTreeReferencedLocked(treeUri)
                }
                if (!isPersisted && !isTransient) return
                if (stillInUse) return
            }
            val shouldRelease = if (isPersisted) {
                if (!bindingStoreReady.get() || (!allowDuringClose && closed.get())) {
                    false
                } else {
                    val outcome = commitBindingMutation { currentBindings, currentOwned ->
                        val stillRef = synchronized(stateLock) {
                            if (forClose) {
                                isTreeReferencedForCloseLocked(treeUri)
                            } else {
                                isTreeReferencedLocked(treeUri, currentBindings)
                            }
                        }
                        if (stillRef || treeUri !in currentOwned) {
                            return@commitBindingMutation BindingMutationPlan.Abort(false)
                        }
                        val nextOwned = LinkedHashSet(currentOwned).apply { remove(treeUri) }
                        BindingMutationPlan.Persist(
                            nextBindings = currentBindings,
                            nextOwnedTrees = nextOwned,
                            onFailureBindings = null,
                            clearTransientOwnedTrees = setOf(treeUri),
                            result = true
                        )
                    }
                    if (!outcome.aborted && !outcome.persisted) {
                        recordBindingDiagnostic("释放独占目录授权前持久化移除归属记录失败，已保留授权待下次重开重试")
                    }
                    outcome.persisted && outcome.result
                }
            } else {
                synchronized(stateLock) {
                    val refHeld = if (forClose) isTreeReferencedForCloseLocked(treeUri) else isTreeReferencedLocked(treeUri)
                    if (refHeld || treeUri !in transientOwnedTrees) {
                        false
                    } else {
                        transientOwnedTrees.remove(treeUri)
                        true
                    }
                }
            }
            if (shouldRelease) {
                runCatching { documentAccess.releaseDirectoryPermission(FileTtsTreeRef(treeUri)) }
            }
        }
    }

    /**
     * Atomically reads the latest `(bindings, persistedOwnedTrees)`, plans the mutation, saves the
     * snapshot to disk, and publishes the resulting `(bindings, persistedOwnedTrees)` and
     * `liveBindingsRef` ALL under `bindingPersistLock` BEFORE any subsequent mutation can read state.
     * Never holds `stateLock` across disk I/O.
     */
    private fun <R> commitBindingMutation(
        planner: (Map<FilePluginId, DevPluginBinding>, Set<String>) -> BindingMutationPlan<R>
    ): BindingCommitOutcome<R> = synchronized(bindingPersistLock) {
        val (snapshotBindings, snapshotOwned) = synchronized(stateLock) {
            LinkedHashMap(bindings) to LinkedHashSet(persistedOwnedTrees)
        }
        when (val plan = planner(snapshotBindings, snapshotOwned)) {
            is BindingMutationPlan.Abort ->
                BindingCommitOutcome(persisted = false, aborted = true, result = plan.result)
            is BindingMutationPlan.NoOp ->
                BindingCommitOutcome(persisted = true, aborted = false, result = plan.result)
            is BindingMutationPlan.Persist -> {
                // Promote transient exclusive ownership for any binding being persisted so recovery
                // retries (e.g. resumeTracking/setAutoReloadEnabled after initial write failure)
                // persist BOTH binding and ownership together.
                val promotedOwned = synchronized(stateLock) {
                    val extra = LinkedHashSet<String>()
                    for (b in plan.nextBindings.values) {
                        if (b.ownsPersistableGrant &&
                            b.permissionMode == DevPermissionMode.PERSISTABLE &&
                            b.treeUri in transientOwnedTrees
                        ) {
                            extra.add(b.treeUri)
                        }
                    }
                    extra
                }
                val effectiveOwnedTrees = if (promotedOwned.isEmpty()) {
                    plan.nextOwnedTrees
                } else {
                    LinkedHashSet(plan.nextOwnedTrees).apply { addAll(promotedOwned) }
                }
                val ok = try {
                    bindingStore.saveSnapshot(
                        DevBindingsSnapshot(plan.nextBindings.values.toList(), effectiveOwnedTrees)
                    )
                    true
                } catch (_: Throwable) {
                    false
                }
                if (ok) {
                    synchronized(stateLock) {
                        bindings.clear()
                        bindings.putAll(plan.nextBindings)
                        persistedBindingTrees.clear()
                        for ((id, b) in plan.nextBindings) {
                            persistedBindingTrees[id] = b.treeUri
                        }
                        persistedOwnedTrees.clear()
                        persistedOwnedTrees.addAll(effectiveOwnedTrees)
                        for (treeUri in plan.clearTransientOwnedTrees) {
                            transientOwnedTrees.remove(treeUri)
                        }
                        for (treeUri in promotedOwned) {
                            transientOwnedTrees.remove(treeUri)
                        }
                        publishLiveBindingsLocked()
                    }
                } else {
                    plan.onFailureBindings?.let { failMap ->
                        synchronized(stateLock) {
                            bindings.clear()
                            bindings.putAll(failMap)
                            publishLiveBindingsLocked()
                        }
                    }
                }
                BindingCommitOutcome(persisted = ok, aborted = false, result = plan.result)
            }
        }
    }

    private fun incrementTreeRefLocked(map: HashMap<String, Int>, treeUri: String) {
        map[treeUri] = (map[treeUri] ?: 0) + 1
    }

    private fun decrementTreeRefLocked(map: HashMap<String, Int>, treeUri: String) {
        val next = (map[treeUri] ?: 0) - 1
        if (next <= 0) {
            map.remove(treeUri)
        } else {
            map[treeUri] = next
        }
    }

    private fun isTreeReferencedLocked(
        treeUri: String,
        candidateBindings: Map<FilePluginId, DevPluginBinding> = bindings
    ): Boolean =
        (inFlightTreeAcquisitions[treeUri] ?: 0) > 0 ||
            (inFlightTreeConfirmations[treeUri] ?: 0) > 0 ||
            candidateBindings.values.any { it.treeUri == treeUri } ||
            pendingPreviews.values.any { it.preview.treeRef.rawTreeUri == treeUri }

    private fun isTreeReferencedForCloseLocked(treeUri: String): Boolean =
        (inFlightTreeAcquisitions[treeUri] ?: 0) > 0 ||
            (inFlightTreeConfirmations[treeUri] ?: 0) > 0 ||
            persistedBindingTrees.values.any { it == treeUri } ||
            pendingPreviews.values.any { it.preview.treeRef.rawTreeUri == treeUri }

    private fun recordBindingDiagnostic(message: String) {
        val safe = FileTtsSanitizer.redactSensitive(message)
        if (safe.isEmpty()) return
        synchronized(diagnosticsLock) {
            if (bindingDiagnostics.size >= MAX_BINDING_DIAGNOSTICS) {
                bindingDiagnostics.removeAt(0)
            }
            bindingDiagnostics.add(safe)
        }
    }

    private sealed interface BindingMutationPlan<out R> {
        data class Abort<out R>(val result: R) : BindingMutationPlan<R>
        data class NoOp<out R>(val result: R) : BindingMutationPlan<R>
        data class Persist<out R>(
            val nextBindings: Map<FilePluginId, DevPluginBinding>,
            val nextOwnedTrees: Set<String>,
            val onFailureBindings: Map<FilePluginId, DevPluginBinding>?,
            val clearTransientOwnedTrees: Set<String> = emptySet(),
            val result: R
        ) : BindingMutationPlan<R>
    }

    private data class BindingCommitOutcome<out R>(
        val persisted: Boolean,
        val aborted: Boolean,
        val result: R
    )

    private fun publishLiveBindingsLocked() {
        liveBindingsRef.set(bindings.toMap())
    }

    private fun normalizePreviewException(
        t: Throwable,
        myInvalidation: Long,
        readCancellation: FileTtsReadCancellation,
        fallbackMessage: String
    ): RuntimeException {
        if (closed.get() || writerGate?.isClosed() == true) {
            return FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "开发目录监听器已关闭")
        }
        if (invalidationEpoch.get() != myInvalidation || readCancellation.isCancelled()) {
            return FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "绑定预览已取消")
        }
        return when (t) {
            is FileTtsAdapterException -> t
            is FileTtsPluginException -> FileTtsSanitizer.sanitizePluginException(t, fallbackMessage)
            is SecurityException -> FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "无权读取绑定目录或文档"
            )
            is IOException -> FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                fallbackMessage,
                retryable = true
            )
            else -> FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                fallbackMessage,
                retryable = true
            )
        }
    }

    private fun registerReadCancellationOrNull(
        myInvalidation: Long,
        reservation: BoundedCancelDispatcher.OperationCleanupReservation
    ): Pair<Long, FileTtsReadCancellation>? {
        val id = scanFlightSeq.incrementAndGet()
        val cancellation = FileTtsReadCancellation()
        return synchronized(stateLock) {
            if (closed.get() || invalidationEpoch.get() != myInvalidation) {
                null
            } else {
                activeCancellations[id] = TrackedCancellation(cancellation, reservation)
                id to cancellation
            }
        }
    }

    private fun unregisterReadCancellation(flightId: Long) {
        synchronized(stateLock) {
            activeCancellations.remove(flightId)
        }
    }

    private fun registerAbortableStreamOrClose(
        delegate: InputStream,
        myInvalidation: Long,
        readCancellation: FileTtsReadCancellation,
        reservation: BoundedCancelDispatcher.OperationCleanupReservation,
        staleCheck: () -> Boolean = { false }
    ): AbortableInputStream? {
        val id = streamSeq.incrementAndGet()
        val wrapped = AbortableInputStream(
            id = id,
            delegate = delegate,
            reservation = reservation,
            isClosed = { closed.get() || writerGate?.isClosed() == true }
        )
        val registered = synchronized(stateLock) {
            if (closed.get() ||
                invalidationEpoch.get() != myInvalidation ||
                readCancellation.isCancelled() ||
                staleCheck()
            ) {
                false
            } else {
                activeStreams[id] = wrapped
                true
            }
        }
        if (!registered) {
            runCatching { delegate.close() }
            return null
        }
        return wrapped
    }

    private fun closeAndUnregisterStream(stream: AbortableInputStream) {
        synchronized(stateLock) {
            activeStreams.remove(stream.id)
        }
        runCatching { stream.closeNow() }
        stream.reservation.onStreamClosedOnCallerThread()
    }

    private fun discardTokenSafe(token: String) {
        runCatching { repository.discardPreflight(token) }
    }

    private fun discardTokenAsyncIfMain(token: String) {
        if (isMainThread()) {
            val gate = writerGate
            val ticket = gate?.acquireCleanupTicketIfOpen()
            if (gate != null && ticket == null) {
                return
            }
            try {
                CLEANUP_EXECUTOR.execute {
                    try {
                        if (ticket != null) {
                            ticket.useForCleanup { discardTokenSafe(token) }
                        } else {
                            discardTokenSafe(token)
                        }
                    } finally {
                        ticket?.release()
                    }
                }
            } catch (_: Throwable) {
                ticket?.release()
            }
        } else {
            discardTokenSafe(token)
        }
    }

    private fun treeGrantLockFor(treeUri: String): Any =
        treeGrantLocks.computeIfAbsent(treeUri) { Any() }

    private fun ensureBindingStoreReady() {
        if (!bindingStoreReady.get()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定配置加载失败，已禁止覆盖写入；请先重试 reloadBindings()"
            )
        }
    }

    private inline fun <T> withWriteFence(operation: String, block: () -> T): T {
        ensureOpen()
        val gate = writerGate
        return if (gate != null) {
            gate.withWriteGuard(operation) {
                ensureOpen()
                block()
            }
        } else {
            block()
        }
    }

    private fun emitSimpleEvent(binding: DevPluginBinding, type: FileTtsDevEventType, message: String) {
        emitEvent(
            FileTtsDevEvent(
                eventType = type,
                bindingId = binding.bindingId,
                pluginId = binding.pluginId,
                engineId = binding.engineId,
                previousCacheIdentity = repository.currentCacheIdentity(binding.pluginId),
                currentCacheIdentity = null,
                displayName = binding.displayName,
                version = binding.appliedVersion,
                preflightKind = null,
                message = message,
                timestampMs = clock.nowMs()
            )
        )
    }

    private fun emitEvent(event: FileTtsDevEvent) {
        for (listener in listeners) {
            runCatching { listener(event) }
        }
    }

    private fun coordinatorFor(pluginId: FilePluginId): BindingCoordinator =
        coordinators.computeIfAbsent(pluginId) { BindingCoordinator() }

    private fun ensureOpen() {
        if (closed.get()) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "开发目录监听器已关闭")
        }
    }

    fun close() {
        val gate = writerGate
        val ticket = gate?.acquireCleanupTicketIfOpen()
        if (gate != null && ticket == null) {
            // Gateway close has already started and owns teardown under closeTicket.
            return
        }
        val cleanup = beginCloseForGateway()
        if (cleanup == null) {
            ticket?.release()
            return
        }
        if (isMainThread()) {
            try {
                CLEANUP_EXECUTOR.execute {
                    try {
                        if (ticket != null) {
                            ticket.useForCleanup { cleanup.run() }
                        } else {
                            cleanup.run()
                        }
                    } finally {
                        ticket?.release()
                    }
                }
            } catch (_: Throwable) {
                ticket?.release()
            }
        } else {
            try {
                if (ticket != null) {
                    ticket.useForCleanup { cleanup.run() }
                } else {
                    cleanup.run()
                }
            } finally {
                ticket?.release()
            }
        }
    }

    private class ActivePendingConfirmation(
        val pending: PendingDevConfirmation,
        val capturedInvalidationEpoch: Long,
        val invalidated: AtomicBoolean = AtomicBoolean(false),
        val invalidatedByStop: AtomicBoolean = AtomicBoolean(false)
    )

    private data class TempBindingKey(
        val bindingId: String,
        val treeUri: String,
        val documentId: String,
        val permissionMode: DevPermissionMode
    ) {
        companion object {
            fun from(b: DevPluginBinding): TempBindingKey =
                TempBindingKey(b.bindingId, b.treeUri, b.documentId, b.permissionMode)
        }
    }

    private data class TrackedCancellation(
        val cancellation: FileTtsReadCancellation,
        val reservation: BoundedCancelDispatcher.OperationCleanupReservation
    )

    private data class ScanContext(
        val sessionEpoch: Long,
        val invalidationEpoch: Long,
        val scanSeq: Long,
        val isManualRefresh: Boolean
    )

    private data class CapturedBatchTarget(
        val binding: DevPluginBinding,
        val capturedBindingEpoch: Long
    )

    private class AbortableInputStream(
        val id: Long,
        private val delegate: InputStream,
        val reservation: BoundedCancelDispatcher.OperationCleanupReservation,
        private val isClosed: () -> Boolean
    ) : InputStream() {
        private val aborted = AtomicBoolean(false)
        private val closedFlag = AtomicBoolean(false)

        fun markAborted() {
            aborted.set(true)
        }

        fun closeNow() {
            aborted.set(true)
            if (closedFlag.compareAndSet(false, true)) {
                runCatching { delegate.close() }
            }
        }

        private fun checkAborted() {
            if (aborted.get()) {
                val closing = isClosed()
                throw FileTtsAdapterException(
                    if (closing) FileTtsAdapterErrorCode.CLOSED else FileTtsAdapterErrorCode.CANCELLED,
                    if (closing) "开发目录监听器已关闭，已中止读取" else "读取操作已随监听停止取消"
                )
            }
        }

        override fun read(): Int {
            checkAborted()
            val v = try {
                delegate.read()
            } catch (t: Throwable) {
                checkAborted()
                throw t
            }
            checkAborted()
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkAborted()
            val n = try {
                delegate.read(b, off, len)
            } catch (t: Throwable) {
                checkAborted()
                throw t
            }
            checkAborted()
            return n
        }

        override fun close() {
            closeNow()
        }
    }

    private class BindingCoordinator {
        val applyLock = Any()
        val scanSeq = AtomicLong(0L)
        val bindingEpoch = AtomicLong(0L)
    }

    private data class TrackedPreview(
        val preview: DevBindPreview,
        val expiresAtMs: Long,
        val isSameContentNoOp: Boolean,
        val expectedAuthInstanceId: String?,
        val expectedGeneration: Long?,
        val expectedContentSha256: String?,
        val expectedPackageSha256: String?,
        val expectedConfigRevision: Long?
    )

    private class PendingDevConfirmation(
        val report: FileTtsPreflightReport,
        val bindingId: String,
        val snapshotBinding: DevPluginBinding,
        val displayName: String,
        val createdBindingEpoch: Long,
        val expiresAtMs: Long
    ) {
        fun matchesCandidate(
            incoming: FileTtsPreflightReport,
            binding: DevPluginBinding,
            currentBindingEpoch: Long
        ): Boolean =
            bindingId == binding.bindingId &&
                snapshotBinding.treeUri == binding.treeUri &&
                snapshotBinding.documentId == binding.documentId &&
                snapshotBinding.authInstanceId == binding.authInstanceId &&
                snapshotBinding.appliedGeneration == binding.appliedGeneration &&
                createdBindingEpoch == currentBindingEpoch &&
                report.packageSha256 == incoming.packageSha256 &&
                report.contentSha256 == incoming.contentSha256 &&
                report.kind == incoming.kind &&
                report.reauthReasons == incoming.reauthReasons &&
                report.removedSpeakers == incoming.removedSpeakers &&
                report.removedConfigKeys == incoming.removedConfigKeys
    }

    companion object {
        private const val MAX_BINDING_DIAGNOSTICS = 64
        const val MAX_CONCURRENT_SAF_OPS = 8
        private val cleanupSeq = java.util.concurrent.atomic.AtomicInteger(0)
        private val CLEANUP_EXECUTOR = ThreadPoolExecutor(
            4,
            4,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { runnable ->
            Thread(runnable, "file-tts-dev-cleanup-${cleanupSeq.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
