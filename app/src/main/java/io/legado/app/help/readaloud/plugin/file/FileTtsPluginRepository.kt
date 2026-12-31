package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsConfigInputType
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Restart-recoverable repository for manually imported declarative `legado.tts/v1` file plugins.
 *
 * Concurrency & lock hierarchy:
 * - Reads (`getProvider`, `getProviderByEngineCode`, `listPluginStates`, `getPluginState`,
 *   `currentCacheIdentity`) read an immutable [RepositorySnapshot] via [AtomicReference] with ZERO
 *   locks and never block on writers performing disk I/O or index commits.
 * - Writers follow strict lock order:
 *     `perPluginLock(pluginId)` -> `commitLock` -> leaf locks (`provider.stateLock`, `quotaLock`,
 *     `stagingLock`, `diagnosticsLock`).
 * - Long I/O (external streams, validation, staging, blob writes, secret slot preparation) executes
 *   strictly outside `commitLock`.
 */
class FileTtsPluginRepository @JvmOverloads constructor(
    private val rootDir: File,
    private val transport: FilePluginHttpTransport,
    private val secretStore: FileTtsSecretStore,
    private val loader: FileTtsPackageLoader = FileTtsPackageLoader(),
    private val renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
    private val limits: FileTtsManagedPluginLimits = FileTtsManagedPluginLimits(),
    private val storage: FileTtsStoragePort = DefaultFileTtsStoragePort()
) {
    private val store = FileTtsPluginStore(rootDir, loader, storage)
    private val commitLock = Any()
    private val stagingLock = Any()
    private val quotaLock = Any()
    private val diagnosticsLock = Any()
    private val perPluginLocks = ConcurrentHashMap<FilePluginId, Any>()

    private val publishedRef = AtomicReference(RepositorySnapshot.EMPTY)
    private val pendingPreflights = LinkedHashMap<String, PendingPreflight>()
    private val pendingCleanupTasks = ConcurrentHashMap.newKeySet<PendingCleanupTask>()
    private val pendingCleanupSlots = ConcurrentHashMap.newKeySet<String>()
    private val recoveryEvents = ArrayList<String>()
    private val diagnostics = ArrayList<String>()
    private var reservedBytes = 0L

    @Volatile private var closed = false
    @Volatile private var primarySyncPending = false
    @Volatile private var mirrorSyncPending = false
    @Volatile private var ledgerSyncPending = false

    init {
        recoverFromDisk()
    }

    /**
     * Permanently fences all further writes and deferred disk cleanups on this repository instance
     * and releases all live providers. Safe to call multiple times.
     */
    fun close() {
        closed = true
        val toRelease = publishedRef.get().providers.values.toList()
        for (provider in toRelease) {
            runCatching { provider.release() }
        }
        synchronized(stagingLock) {
            pendingPreflights.clear()
        }
    }

    internal fun inspectCurrentSecretSlot(pluginId: FilePluginId): Pair<FileTtsPluginRecordState, String?>? {
        val rec = publishedRef.get().records[pluginId] ?: return null
        return toRecordState(rec) to rec.secretSlotRef
    }

    private fun ensureOpenForWrite() {
        if (closed) {
            throw FileTtsPluginException("文件插件仓库已关闭，拒绝写入")
        }
    }

    fun lastRecoveryEvents(): List<String> = synchronized(diagnosticsLock) {
        freezeList(recoveryEvents)
    }

    fun recentDiagnostics(): List<String> = synchronized(diagnosticsLock) {
        freezeList(diagnostics)
    }

    fun retryPendingCleanup() {
        if (closed) return
        val tasks = pendingCleanupTasks.toList()
        for (task in tasks) {
            when (task) {
                is PendingCleanupTask.StagingFile -> {
                    try {
                        storage.deleteIfExists(task.file)
                        pendingCleanupTasks.remove(task)
                    } catch (_: Throwable) {
                        // Keep queued for next retry.
                    }
                }
                is PendingCleanupTask.PluginBlobFile -> {
                    synchronized(perPluginLock(task.pluginId)) {
                        val rec = publishedRef.get().records[task.pluginId]
                        val curName = rec?.current?.let { store.blobFile(task.pluginId, it.packageSha256, it.containerKind).name }
                        val prevName = rec?.previous?.let { store.blobFile(task.pluginId, it.packageSha256, it.containerKind).name }
                        if (task.file.name == curName || task.file.name == prevName) {
                            pendingCleanupTasks.remove(task)
                        } else {
                            try {
                                storage.deleteIfExists(task.file)
                                pendingCleanupTasks.remove(task)
                            } catch (_: Throwable) {
                                // Keep queued for next retry.
                            }
                        }
                    }
                }
                is PendingCleanupTask.RemovedPluginDir -> {
                    synchronized(perPluginLock(task.pluginId)) {
                        val liveRec = publishedRef.get().records[task.pluginId]
                        if (liveRec == null) {
                            try {
                                store.deletePluginBlobDir(task.pluginId)
                                pendingCleanupTasks.remove(task)
                            } catch (_: Throwable) {
                                // Keep queued for next retry.
                            }
                        } else {
                            // Plugin was reinstalled under the same identity; discard directory deletion
                            // and rescan to prune only truly unreferenced old orphan blobs.
                            pendingCleanupTasks.remove(task)
                            bestEffortPrunePluginBlobs(
                                task.pluginId,
                                liveRec.current,
                                liveRec.previous,
                                "重装后清理旧孤儿包"
                            )
                        }
                    }
                }
                is PendingCleanupTask.PrunePluginBlobs -> {
                    synchronized(perPluginLock(task.pluginId)) {
                        val liveRec = publishedRef.get().records[task.pluginId]
                        if (liveRec == null) {
                            try {
                                store.deletePluginBlobDir(task.pluginId)
                                pendingCleanupTasks.remove(task)
                            } catch (_: Throwable) {
                                // Keep queued for next retry.
                            }
                        } else {
                            try {
                                store.prunePluginBlobs(task.pluginId, liveRec.current, liveRec.previous) { file, err ->
                                    recordCleanupBlobFailure(task.pluginId, "重试清理旧包副本失败：${file.name}", file, err)
                                }
                                pendingCleanupTasks.remove(task)
                            } catch (_: Throwable) {
                                // Listing/scan failed; keep PrunePluginBlobs queued for next retry.
                            }
                        }
                    }
                }
            }
        }
        retryUnreferencedSlots()
    }

    private fun retryLockSafeCleanup() {
        if (closed) return
        val tasks = pendingCleanupTasks.toList()
        for (task in tasks) {
            if (task is PendingCleanupTask.StagingFile) {
                try {
                    storage.deleteIfExists(task.file)
                    pendingCleanupTasks.remove(task)
                } catch (_: Throwable) {
                    // Keep queued.
                }
            }
        }
        retryUnreferencedSlots()
    }

    private fun retryUnreferencedSlots() {
        val slots = pendingCleanupSlots.toList()
        val referenced = referencedSecretSlots()
        for (slot in slots) {
            if (slot in referenced) {
                pendingCleanupSlots.remove(slot)
                continue
            }
            try {
                secretStore.deleteSlot(slot)
                pendingCleanupSlots.remove(slot)
            } catch (_: Throwable) {
                // Keep queued for next retry.
            }
        }
    }

    fun listPluginStates(): List<FileTtsPluginRecordState> =
        freezeList(publishedRef.get().records.values.map(::toRecordState))

    fun getPluginState(pluginId: FilePluginId): FileTtsPluginRecordState? =
        publishedRef.get().records[pluginId]?.let(::toRecordState)

    fun getProvider(pluginId: FilePluginId): FileTtsEngineProvider? =
        publishedRef.get().providers[pluginId]

    fun getProviderByEngineCode(engineCode: String): FileTtsEngineProvider? {
        val snap = publishedRef.get()
        val pluginId = snap.pluginIdByEngineCode[engineCode.trim()] ?: return null
        return snap.providers[pluginId]
    }

    fun currentCacheIdentity(pluginId: FilePluginId): FileTtsCacheIdentity? {
        val snap = publishedRef.get()
        val provider = snap.providers[pluginId]
        if (provider != null) {
            return provider.currentCacheIdentity()
        }
        val rec = snap.records[pluginId] ?: return null
        return FileTtsCacheIdentity(
            pluginId = rec.pluginId,
            engineId = rec.engineId,
            contentSha256 = rec.current.contentSha256,
            generation = rec.current.generation,
            configRevision = rec.configRevision
        )
    }

    /**
     * Reads [input] ONCE within container limits, validates completely in memory, writes a private
     * immutable staging copy under quota reservation, and returns a frozen preflight report.
     *
     * Never calls [transport], never registers/mutates live providers, and never writes indexes.
     */
    fun preflightImport(
        source: FilePluginSource,
        fileName: String,
        input: InputStream,
        expectedPluginId: FilePluginId? = null,
        expectedEngineId: FileEngineId? = null
    ): FileTtsPreflightReport {
        ensureOpenForWrite()
        retryPendingCleanup()
        val pkgWithBytes = loader.loadFromStreamWithRawBytes(source, fileName, input)
        val loaded = pkgWithBytes.loaded
        val rawBytes = pkgWithBytes.rawBytesCopy()
        val packageSha = pkgWithBytes.packageSha256
        val incomingGrant = FileTtsSecurityGrant.fromManifest(loaded.manifest)

        val snap = publishedRef.get()
        val existing = snap.records[loaded.pluginId]
        val existingIdentitySeq = snap.identityMutationSeq[loaded.pluginId] ?: 0L
        val sameIdOtherSources = snap.records.values
            .filter { it.pluginId.pluginId == loaded.pluginId.pluginId && it.pluginId.source != source }
            .mapTo(LinkedHashSet()) { it.pluginId.source }

        val existingFieldTypes = existing?.configFieldTypes ?: existing?.currentManifest?.let(::extractFieldTypes)
        val reauthReasons = if (existing != null) {
            computeReauthReasons(existing.securityGrant, existingFieldTypes, existing.retiredConfigKeys, loaded.manifest)
        } else {
            emptySet()
        }

        val existingManifest = existing?.currentManifest
        val removedSpeakers = if (existingManifest != null) {
            existingManifest.speakers.mapTo(LinkedHashSet()) { it.id } -
                loaded.manifest.speakers.mapTo(LinkedHashSet()) { it.id }
        } else {
            emptySet()
        }
        val addedSpeakers = if (existingManifest != null) {
            loaded.manifest.speakers.mapTo(LinkedHashSet()) { it.id } -
                existingManifest.speakers.mapTo(LinkedHashSet()) { it.id }
        } else {
            loaded.manifest.speakers.mapTo(LinkedHashSet()) { it.id }
        }
        val oldKeys = existingFieldTypes?.keys ?: emptySet()
        val nextKeys = loaded.manifest.configFields.mapTo(LinkedHashSet()) { it.key }
        val removedConfigKeys = if (existing != null && existingFieldTypes != null) oldKeys - nextKeys else emptySet()
        val addedConfigKeys = nextKeys - oldKeys

        val sameDigest = existing != null &&
            existing.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED &&
            existing.current.packageSha256 == packageSha &&
            existing.current.contentSha256 == loaded.contentSha256
        val existingBlobIntact = sameDigest &&
            store.isBlobIntact(loaded.pluginId, packageSha, loaded.containerKind, expectedSize = rawBytes.size)

        val kind = when {
            expectedPluginId != null && loaded.pluginId != expectedPluginId ->
                FileTtsPreflightKind.PLUGIN_ID_MISMATCH
            expectedEngineId != null && loaded.engineId != expectedEngineId ->
                FileTtsPreflightKind.ENGINE_ID_MISMATCH
            existing != null && loaded.engineId != existing.engineId ->
                FileTtsPreflightKind.ENGINE_ID_MISMATCH
            existing == null && sameIdOtherSources.isNotEmpty() ->
                FileTtsPreflightKind.CROSS_SOURCE_SAME_PLUGIN_ID
            existing == null ->
                FileTtsPreflightKind.FIRST_INSTALL
            existingBlobIntact ->
                FileTtsPreflightKind.NO_OP_SAME_CONTENT
            reauthReasons.isNotEmpty() ->
                FileTtsPreflightKind.REAUTH_REQUIRED
            loaded.manifest.version == existing.current.version &&
                loaded.contentSha256 != existing.current.contentSha256 ->
                FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE
            else ->
                FileTtsPreflightKind.COMPATIBLE_UPDATE
        }

        val requiresExplicitReauth = kind == FileTtsPreflightKind.REAUTH_REQUIRED
        val canApply = kind != FileTtsPreflightKind.PLUGIN_ID_MISMATCH &&
            kind != FileTtsPreflightKind.ENGINE_ID_MISMATCH &&
            kind != FileTtsPreflightKind.NO_OP_SAME_CONTENT

        val token = UUID.randomUUID().toString()
        val report = FileTtsPreflightReport(
            token = token,
            kind = kind,
            source = source,
            pluginId = loaded.pluginId,
            engineId = loaded.engineId,
            containerKind = loaded.containerKind,
            fileName = fileName,
            version = loaded.manifest.version,
            packageSha256 = packageSha,
            contentSha256 = loaded.contentSha256,
            expectedGeneration = existing?.current?.generation ?: 0L,
            currentVersion = existing?.current?.version,
            currentContentSha256 = existing?.current?.contentSha256,
            securityGrant = incomingGrant,
            reauthReasons = reauthReasons,
            removedSpeakers = removedSpeakers,
            addedSpeakers = addedSpeakers,
            removedConfigKeys = removedConfigKeys,
            addedConfigKeys = addedConfigKeys,
            samePluginIdOtherSources = sameIdOtherSources,
            hasExistingPlugin = existing != null,
            requiresExplicitReauth = requiresExplicitReauth,
            canApply = canApply,
            expectedIdentitySeq = existingIdentitySeq,
            expectedStatus = existing?.status
        )

        if (!canApply) {
            return report
        }

        // Reserve staging quota (count + staging bytes) and total disk quota (including temp peak).
        val stagingFile: File
        val reservedStaging: Boolean
        synchronized(stagingLock) {
            val currentStagingCount = pendingPreflights.size
            val currentStagingBytes = pendingPreflights.values.sumOf { it.rawSize.toLong() }
            if (currentStagingCount + 1 > limits.maxStagingEntries) {
                throw FileTtsPluginException("暂存预检数量达到上限 (${limits.maxStagingEntries})")
            }
            if (currentStagingBytes + rawBytes.size.toLong() > limits.maxStagingBytes) {
                throw FileTtsPluginException("暂存预检总容量超过上限 (${limits.maxStagingBytes} bytes)")
            }
            pendingPreflights[token] = PendingPreflight(
                token = token,
                report = report,
                loaded = loaded,
                stagingFile = store.stagingFile(token),
                rawSize = rawBytes.size,
                packageSha256 = packageSha,
                ready = false
            )
            reservedStaging = true
        }

        val reservation = try {
            reserveQuota(rawBytes.size.toLong() * 2L)
        } catch (t: Throwable) {
            if (reservedStaging) {
                synchronized(stagingLock) { pendingPreflights.remove(token) }
            }
            throw t
        }
        try {
            stagingFile = store.writeStaging(token, rawBytes, packageSha)
            synchronized(stagingLock) {
                pendingPreflights[token] = PendingPreflight(
                    token = token,
                    report = report,
                    loaded = loaded,
                    stagingFile = stagingFile,
                    rawSize = rawBytes.size,
                    packageSha256 = packageSha,
                    ready = true
                )
            }
        } catch (t: Throwable) {
            synchronized(stagingLock) { pendingPreflights.remove(token) }
            bestEffortDeleteStaging("清理失败预检暂存文件", store.stagingFile(token))
            throw t
        } finally {
            releaseQuota(reservation)
        }
        return report
    }

    fun discardPreflight(token: String): Boolean {
        val pending = synchronized(stagingLock) {
            val entry = pendingPreflights[token]
            if (entry == null || !entry.ready) return false
            pendingPreflights.remove(token)
        } ?: return false
        bestEffortDeleteStaging("丢弃预检暂存文件", pending.stagingFile)
        return true
    }

    /**
     * Applies a single-use [FileTtsImportConfirmation] backed by the private staging copy.
     *
     * Guarantees:
     * - Verifies token, all confirmation bindings, `expectedGeneration`, `expectedIdentitySeq`,
     *   and `expectedStatus` to prevent stale/ABA installs.
     * - Writes & verifies blob outside `commitLock`.
     * - On re-authorization, allocates a brand-new `authInstanceId` and `secretSlotRef = null`
     *   (never deletes/touches old slot before commit, never reuses old credentials).
     * - Post-commit cleanup failures never convert a committed apply into a thrown error.
     */
    fun applyImport(confirmation: FileTtsImportConfirmation): FileTtsPluginRecordState =
        applyImport(confirmation, preCommitGuard = null)

    /**
     * Applies [confirmation] with an optional [preCommitGuard] invoked before any irreversible
     * write: after reading/verifying staging bytes (before blob write), inside `commitLock` before
     * quota reservation, and again after `store.ensureCommittedStateProtectedBeforeWrite()`
     * strictly before `store.commitArtifacts(artifacts)` enters the durable ledger commit.
     */
    fun applyImport(
        confirmation: FileTtsImportConfirmation,
        preCommitGuard: (() -> Unit)?
    ): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        val pending = synchronized(stagingLock) {
            val entry = pendingPreflights[confirmation.token]
            if (entry == null || !entry.ready) {
                throw FileTtsPluginException("预检令牌不存在、已失效或已被使用")
            }
            pendingPreflights.remove(confirmation.token)
                ?: throw FileTtsPluginException("预检令牌不存在、已失效或已被使用")
        }

        val pluginId = pending.report.pluginId
        val pluginLock = perPluginLock(pluginId)
        var newlyWrittenBlob: File? = null
        var blobCommitted = false

        try {
            verifyConfirmationBindings(pending.report, confirmation)
            if (!pending.report.canApply) {
                throw FileTtsPluginException("预检结果 '${pending.report.kind}' 不允许应用导入")
            }
            val isReauth = pending.report.requiresExplicitReauth
            if (isReauth && !confirmation.allowReauthorization) {
                throw FileTtsPluginException("此次导入需要明确重新授权")
            }

            synchronized(pluginLock) {
                val maxBytes = store.maxBytesForKind(pending.loaded.containerKind)
                val rawBytes = storage.readBytes(pending.stagingFile, maxBytes)
                val actualSha = FileTtsIdentity.sha256Hex(rawBytes)
                if (actualSha != pending.packageSha256) {
                    throw FileTtsPluginException("暂存包校验失败：SHA-256 不匹配")
                }
                preCommitGuard?.invoke()

                val preSnap = publishedRef.get()
                val preExisting = preSnap.records[pluginId]
                if (preExisting == null && preSnap.records.size >= limits.maxPlugins) {
                    throw FileTtsPluginException("已安装文件插件数量达到上限 (${limits.maxPlugins})")
                }

                val targetBlob = store.blobFile(pluginId, pending.packageSha256, pending.loaded.containerKind)
                val existedBefore = targetBlob.exists()
                val existingLen = if (targetBlob.isFile) targetBlob.length() else 0L
                val needsBlobWrite = !store.isBlobIntact(
                    pluginId,
                    pending.packageSha256,
                    pending.loaded.containerKind,
                    expectedSize = rawBytes.size
                )
                val blobReservation = if (needsBlobWrite) {
                    val growth = maxOf(0L, rawBytes.size.toLong() - existingLen)
                    reserveQuota(rawBytes.size.toLong() + growth)
                } else {
                    0L
                }
                try {
                    if (needsBlobWrite) {
                        val written = store.writeAndVerifyBlob(
                            pluginId = pluginId,
                            packageSha256 = pending.packageSha256,
                            containerKind = pending.loaded.containerKind,
                            rawBytes = rawBytes
                        )
                        if (!existedBefore && preExisting?.current?.packageSha256 != pending.packageSha256) {
                            newlyWrittenBlob = written
                        }
                    }
                } finally {
                    releaseQuota(blobReservation)
                }

                val resultState: FileTtsPluginRecordState
                val keepCurrent: PersistedVersionEntry
                val keepPrevious: PersistedVersionEntry?
                val oldAuthToCancel: String?
                val oldSlotToRetire: String?
                val oldProviderForRetire: FileTtsEngineProvider?

                synchronized(commitLock) {
                    val curSnap = publishedRef.get()
                    val existing = curSnap.records[pluginId]
                    val currentGen = existing?.current?.generation ?: 0L
                    val currentSeq = curSnap.identityMutationSeq[pluginId] ?: 0L
                    val currentStatus = existing?.status

                    if (currentGen != confirmation.expectedGeneration ||
                        currentSeq != confirmation.expectedIdentitySeq ||
                        currentStatus != confirmation.expectedStatus
                    ) {
                        throw FileTtsPluginException(
                            "插件 '$pluginId' 状态或代次已变更（预期 gen=${confirmation.expectedGeneration}, seq=${confirmation.expectedIdentitySeq}, status=${confirmation.expectedStatus}），旧确认已拒绝"
                        )
                    }
                    if (existing != null && existing.engineId != pending.loaded.engineId) {
                        throw FileTtsPluginException(
                            "导入包引擎 ID '${pending.loaded.engineId}' 与现有 '${existing.engineId}' 不一致"
                        )
                    }
                    val existingFieldTypes = existing?.configFieldTypes ?: existing?.currentManifest?.let(::extractFieldTypes)
                    if (existing != null) {
                        val liveReauthReasons = computeReauthReasons(
                            existing.securityGrant,
                            existingFieldTypes,
                            existing.retiredConfigKeys,
                            pending.loaded.manifest
                        )
                        if (liveReauthReasons.isNotEmpty() && !confirmation.allowReauthorization) {
                            throw FileTtsPluginException("导入包变更了授权范围或配置契约，必须重新授权")
                        }
                    } else if (curSnap.records.size >= limits.maxPlugins) {
                        throw FileTtsPluginException("已安装文件插件数量达到上限 (${limits.maxPlugins})")
                    }

                    val nextEpoch = curSnap.commitEpoch + 1L
                    val nextGlobalGen = curSnap.globalGeneration + 1L
                    val nextGlobalIdSeq = curSnap.globalIdentityMutationSeq + 1L
                    val nextGlobalCfg = if (existing == null || isReauth) {
                        curSnap.globalConfigRevision + 1L
                    } else {
                        val pruned = existing.nonSecretConfig.keys.any { k ->
                            pending.loaded.manifest.configFields.none { it.key == k && it.type != TtsConfigInputType.SECRET }
                        }
                        if (pruned) curSnap.globalConfigRevision + 1L else curSnap.globalConfigRevision
                    }

                    val newVersionEntry = PersistedVersionEntry(
                        containerKind = pending.loaded.containerKind,
                        packageSha256 = pending.packageSha256,
                        contentSha256 = pending.loaded.contentSha256,
                        version = pending.loaded.manifest.version,
                        generation = nextGlobalGen
                    )
                    val incomingGrant = FileTtsSecurityGrant.fromManifest(pending.loaded.manifest)
                    val incomingFieldTypes = extractFieldTypes(pending.loaded.manifest)

                    val newRecord = if (existing == null) {
                        ManagedPluginRecord(
                            pluginId = pluginId,
                            engineId = pending.loaded.engineId,
                            status = FileTtsPluginRecordStatus.ACTIVE,
                            disabledReason = null,
                            current = newVersionEntry,
                            previous = null,
                            securityGrant = incomingGrant,
                            retiredConfigKeys = emptySet(),
                            nonSecretConfig = emptyMap(),
                            configRevision = nextGlobalCfg,
                            authInstanceId = newAuthInstanceId(),
                            secretSlotRef = null,
                            configFieldTypes = incomingFieldTypes,
                            currentManifest = pending.loaded.manifest,
                            manuallyDisabled = false,
                            manualDisableReason = null
                        )
                    } else if (isReauth) {
                        val oldKeys = existingFieldTypes?.keys.orEmpty()
                        val newFieldsByKey = pending.loaded.manifest.configFields.associateBy { it.key }
                        val removedNow = oldKeys - newFieldsByKey.keys
                        val nextRetired = (existing.retiredConfigKeys + removedNow) - newFieldsByKey.keys
                        val retainedNonSecret = LinkedHashMap<String, String>()
                        for ((k, v) in existing.nonSecretConfig) {
                            val nextSpec = newFieldsByKey[k] ?: continue
                            if (nextSpec.type == TtsConfigInputType.SECRET) continue
                            val oldType = existingFieldTypes?.get(k)
                            if (oldType != null && oldType == nextSpec.type) {
                                retainedNonSecret[k] = v
                            }
                        }
                        val keepManualDisable = existing.manuallyDisabled || existing.status == FileTtsPluginRecordStatus.DISABLED
                        val manualReason = existing.manualDisableReason ?: if (keepManualDisable) existing.disabledReason ?: "用户已禁用" else null
                        val nextStatus = if (keepManualDisable) FileTtsPluginRecordStatus.DISABLED else FileTtsPluginRecordStatus.ACTIVE
                        val nextReason = if (keepManualDisable) manualReason else null
                        ManagedPluginRecord(
                            pluginId = pluginId,
                            engineId = existing.engineId,
                            status = nextStatus,
                            disabledReason = nextReason,
                            current = newVersionEntry,
                            previous = null, // Never retain old-grant history across reauthorization
                            securityGrant = incomingGrant,
                            retiredConfigKeys = nextRetired,
                            nonSecretConfig = retainedNonSecret,
                            configRevision = nextGlobalCfg,
                            authInstanceId = newAuthInstanceId(),
                            secretSlotRef = null, // Brand-new empty slot; old credentials never carry over
                            configFieldTypes = incomingFieldTypes,
                            currentManifest = pending.loaded.manifest,
                            manuallyDisabled = keepManualDisable,
                            manualDisableReason = manualReason
                        )
                    } else {
                        val oldKeys = existingFieldTypes?.keys.orEmpty()
                        val newFieldsByKey = pending.loaded.manifest.configFields.associateBy { it.key }
                        val removedNow = oldKeys - newFieldsByKey.keys
                        val nextRetired = existing.retiredConfigKeys + removedNow
                        val retainedNonSecret = LinkedHashMap<String, String>()
                        for ((k, v) in existing.nonSecretConfig) {
                            val nextSpec = newFieldsByKey[k] ?: continue
                            if (nextSpec.type == TtsConfigInputType.SECRET) continue
                            if (k in nextRetired) continue
                            retainedNonSecret[k] = v
                        }
                        val keepManualDisable = existing.manuallyDisabled || existing.status == FileTtsPluginRecordStatus.DISABLED
                        val manualReason = existing.manualDisableReason ?: if (keepManualDisable) existing.disabledReason ?: "用户已禁用" else null
                        val nextStatus = if (keepManualDisable) {
                            FileTtsPluginRecordStatus.DISABLED
                        } else if (existing.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                            FileTtsPluginRecordStatus.ACTIVE
                        } else {
                            existing.status
                        }
                        val nextReason = if (nextStatus == FileTtsPluginRecordStatus.ACTIVE) null else manualReason ?: existing.disabledReason
                        val isSamePackageRepair =
                            existing.current.packageSha256 == pending.packageSha256 &&
                                existing.current.contentSha256 == pending.loaded.contentSha256
                        val nextPrevious = when {
                            isSamePackageRepair ->
                                existing.previous?.takeIf { it.packageSha256 != newVersionEntry.packageSha256 }
                            existing.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED &&
                                existing.currentManifest != null -> existing.current
                            else -> null
                        }
                        val nextCfgRev = if (retainedNonSecret.size != existing.nonSecretConfig.size) {
                            nextGlobalCfg
                        } else {
                            existing.configRevision
                        }
                        ManagedPluginRecord(
                            pluginId = pluginId,
                            engineId = existing.engineId,
                            status = nextStatus,
                            disabledReason = nextReason,
                            current = newVersionEntry,
                            previous = nextPrevious,
                            securityGrant = existing.securityGrant,
                            retiredConfigKeys = nextRetired,
                            nonSecretConfig = retainedNonSecret,
                            configRevision = nextCfgRev,
                            authInstanceId = existing.authInstanceId,
                            secretSlotRef = existing.secretSlotRef,
                            configFieldTypes = incomingFieldTypes,
                            currentManifest = pending.loaded.manifest,
                            manuallyDisabled = keepManualDisable,
                            manualDisableReason = manualReason
                        )
                    }

                    val nextSeqMap = LinkedHashMap(curSnap.identityMutationSeq).apply {
                        put(pluginId, nextGlobalIdSeq)
                    }
                    val nextRecords = LinkedHashMap(curSnap.records).apply {
                        put(pluginId, newRecord)
                    }
                    val candidateIndex = PersistedIndex(
                        commitEpoch = nextEpoch,
                        globalGeneration = nextGlobalGen,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = nextGlobalIdSeq,
                        identityMutationSeq = nextSeqMap,
                        plugins = nextRecords.values.map(::toPersistedEntry)
                    )
                    val artifacts = store.serializeCommitArtifacts(candidateIndex)
                    preCommitGuard?.invoke()
                    commitWithQuota(artifacts, preCommitGuard)
                    blobCommitted = true

                    val snapshot = FileTtsPluginSnapshot.fromPackage(
                        pkg = pending.loaded,
                        revision = newRecord.current.generation,
                        generation = newRecord.current.generation,
                        configRevision = newRecord.configRevision
                    )
                    val existingProvider = curSnap.providers[pluginId]
                    val nextProviders = LinkedHashMap(curSnap.providers)
                    val nextEngineMap = LinkedHashMap(curSnap.pluginIdByEngineCode)
                    if (existingProvider == null) {
                        val created = FileTtsEngineProvider(
                            initialSnapshot = snapshot,
                            transport = transport,
                            renderLimits = renderLimits,
                            secretStore = secretStore,
                            managedMode = true
                        )
                        created.applyCommittedState(
                            nextSnapshot = snapshot,
                            nextGrant = newRecord.securityGrant,
                            nextNonSecretConfig = newRecord.nonSecretConfig,
                            nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                            disabled = newRecord.status != FileTtsPluginRecordStatus.ACTIVE,
                            disabledReason = newRecord.disabledReason,
                            authInstanceId = newRecord.authInstanceId,
                            secretSlotRef = newRecord.secretSlotRef
                        )
                        nextProviders[pluginId] = created
                        nextEngineMap[newRecord.engineId.canonicalEngineCode] = pluginId
                        oldAuthToCancel = null
                        oldSlotToRetire = null
                        oldProviderForRetire = null
                    } else {
                        existingProvider.applyCommittedState(
                            nextSnapshot = snapshot,
                            nextGrant = newRecord.securityGrant,
                            nextNonSecretConfig = newRecord.nonSecretConfig,
                            nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                            disabled = newRecord.status != FileTtsPluginRecordStatus.ACTIVE,
                            disabledReason = newRecord.disabledReason,
                            authInstanceId = newRecord.authInstanceId,
                            secretSlotRef = newRecord.secretSlotRef
                        )
                        oldAuthToCancel = if (isReauth && existing != null) existing.authInstanceId else null
                        oldSlotToRetire = if (isReauth && existing != null) existing.secretSlotRef else null
                        oldProviderForRetire = existingProvider
                    }

                    publishedRef.set(
                        RepositorySnapshot(
                            commitEpoch = nextEpoch,
                            globalGeneration = nextGlobalGen,
                            globalConfigRevision = nextGlobalCfg,
                            globalIdentityMutationSeq = nextGlobalIdSeq,
                            identityMutationSeq = freezeMap(nextSeqMap),
                            records = freezeMap(nextRecords),
                            providers = freezeMap(nextProviders),
                            pluginIdByEngineCode = freezeMap(nextEngineMap)
                        )
                    )
                    keepCurrent = newRecord.current
                    keepPrevious = newRecord.previous
                    resultState = toRecordState(newRecord)
                }

                // Post-commit actions strictly outside commitLock; failures never fail the committed import.
                if (oldAuthToCancel != null) {
                    oldProviderForRetire?.cancelAttemptsForAuthInstance(oldAuthToCancel)
                        ?: publishedRef.get().providers[pluginId]?.cancelAttemptsForAuthInstance(oldAuthToCancel)
                }
                if (oldSlotToRetire != null) {
                    retireSlotSafely(oldProviderForRetire, oldSlotToRetire)
                }
                bestEffortPrunePluginBlobs(pluginId, keepCurrent, keepPrevious, "导入后清理旧包副本")
                return resultState
            }
        } finally {
            bestEffortDeleteStaging("清理预检暂存文件", pending.stagingFile)
            val orphanBlob = newlyWrittenBlob
            if (!blobCommitted && orphanBlob != null) {
                synchronized(pluginLock) {
                    val rec = publishedRef.get().records[pluginId]
                    val targetName = orphanBlob.name
                    val curName = rec?.current?.let { store.blobFile(pluginId, it.packageSha256, it.containerKind).name }
                    val prevName = rec?.previous?.let { store.blobFile(pluginId, it.packageSha256, it.containerKind).name }
                    if (targetName != curName && targetName != prevName) {
                        bestEffortDeleteBlob(pluginId, "清理未提交包副本", orphanBlob)
                    }
                }
            }
        }
    }

    /**
     * Rolls back [pluginId] to its persisted `previous` version under the exact same security grant
     * and retired config key invariants, retiring any config keys removed relative to the current
     * active version and allocating a strictly higher monotonic generation.
     */
    fun rollback(pluginId: FilePluginId, expectedGeneration: Long): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        synchronized(perPluginLock(pluginId)) {
            val preSnap = publishedRef.get()
            val preRec = preSnap.records[pluginId]
                ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
            if (preRec.current.generation != expectedGeneration) {
                throw FileTtsPluginException(
                    "插件 '$pluginId' 代次已变更（当前 ${preRec.current.generation}，预期 $expectedGeneration），回滚已拒绝"
                )
            }
            val expectedPrev = preRec.previous
                ?: throw FileTtsPluginException("插件 '$pluginId' 没有可回滚的上一版本")

            // Re-verify previous blob completely OUTSIDE commitLock.
            val prevPkg = store.readAndVerifyBlobPackage(pluginId, preRec.engineId, expectedPrev)
            verifyPackageCompatibleWithGrantAndRetired(prevPkg.loaded.manifest, preRec.securityGrant, preRec.retiredConfigKeys)

            val keepCurrent: PersistedVersionEntry
            val resultState: FileTtsPluginRecordState

            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("插件 '$pluginId' 已被移除")
                if (rec.current.generation != expectedGeneration || rec.previous != expectedPrev) {
                    throw FileTtsPluginException("插件 '$pluginId' 状态已并发变更，回滚已拒绝")
                }

                val prevFieldTypes = rec.configFieldTypes ?: rec.currentManifest?.let(::extractFieldTypes)
                val targetFieldTypes = extractFieldTypes(prevPkg.loaded.manifest)
                val removedOnRollback = prevFieldTypes?.keys.orEmpty() - targetFieldTypes.keys
                val nextRetired = rec.retiredConfigKeys + removedOnRollback

                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalGen = curSnap.globalGeneration + 1L
                val nextGlobalIdSeq = curSnap.globalIdentityMutationSeq + 1L

                val declaredNonSecret = prevPkg.loaded.manifest.configFields
                    .filter { it.type != TtsConfigInputType.SECRET }
                    .mapTo(HashSet()) { it.key }
                val retainedNonSecret = LinkedHashMap<String, String>()
                for ((k, v) in rec.nonSecretConfig) {
                    if (k in declaredNonSecret && k !in nextRetired) {
                        retainedNonSecret[k] = v
                    }
                }
                val configChanged = retainedNonSecret.size != rec.nonSecretConfig.size
                val nextGlobalCfg = if (configChanged) curSnap.globalConfigRevision + 1L else curSnap.globalConfigRevision
                val nextCfgRev = if (configChanged) nextGlobalCfg else rec.configRevision

                val promoted = expectedPrev.copy(generation = nextGlobalGen)
                val newRecord = ManagedPluginRecord(
                    pluginId = pluginId,
                    engineId = rec.engineId,
                    status = rec.status,
                    disabledReason = rec.disabledReason,
                    current = promoted,
                    previous = null,
                    securityGrant = rec.securityGrant,
                    retiredConfigKeys = nextRetired,
                    nonSecretConfig = retainedNonSecret,
                    configRevision = nextCfgRev,
                    authInstanceId = rec.authInstanceId,
                    secretSlotRef = rec.secretSlotRef,
                    configFieldTypes = targetFieldTypes,
                    currentManifest = prevPkg.loaded.manifest,
                    manuallyDisabled = rec.manuallyDisabled,
                    manualDisableReason = rec.manualDisableReason
                )

                val nextSeqMap = LinkedHashMap(curSnap.identityMutationSeq).apply { put(pluginId, nextGlobalIdSeq) }
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = nextGlobalGen,
                    globalConfigRevision = nextGlobalCfg,
                    globalIdentityMutationSeq = nextGlobalIdSeq,
                    identityMutationSeq = nextSeqMap,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                val snapshot = FileTtsPluginSnapshot.fromPackage(
                    pkg = prevPkg.loaded,
                    revision = promoted.generation,
                    generation = promoted.generation,
                    configRevision = newRecord.configRevision
                )
                val nextProviders = LinkedHashMap(curSnap.providers)
                val nextEngineMap = LinkedHashMap(curSnap.pluginIdByEngineCode)
                val existingProvider = curSnap.providers[pluginId]
                if (existingProvider == null) {
                    val created = FileTtsEngineProvider(snapshot, transport, renderLimits, secretStore, managedMode = true)
                    created.applyCommittedState(
                        nextSnapshot = snapshot,
                        nextGrant = newRecord.securityGrant,
                        nextNonSecretConfig = newRecord.nonSecretConfig,
                        nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                        disabled = newRecord.status != FileTtsPluginRecordStatus.ACTIVE,
                        disabledReason = newRecord.disabledReason,
                        authInstanceId = newRecord.authInstanceId,
                        secretSlotRef = newRecord.secretSlotRef
                    )
                    nextProviders[pluginId] = created
                    nextEngineMap[newRecord.engineId.canonicalEngineCode] = pluginId
                } else {
                    existingProvider.applyCommittedState(
                        nextSnapshot = snapshot,
                        nextGrant = newRecord.securityGrant,
                        nextNonSecretConfig = newRecord.nonSecretConfig,
                        nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                        disabled = newRecord.status != FileTtsPluginRecordStatus.ACTIVE,
                        disabledReason = newRecord.disabledReason,
                        authInstanceId = newRecord.authInstanceId,
                        secretSlotRef = newRecord.secretSlotRef
                    )
                }

                publishedRef.set(
                    RepositorySnapshot(
                        commitEpoch = nextEpoch,
                        globalGeneration = nextGlobalGen,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = nextGlobalIdSeq,
                        identityMutationSeq = freezeMap(nextSeqMap),
                        records = freezeMap(nextRecords),
                        providers = freezeMap(nextProviders),
                        pluginIdByEngineCode = freezeMap(nextEngineMap)
                    )
                )
                keepCurrent = promoted
                resultState = toRecordState(newRecord)
            }

            bestEffortPrunePluginBlobs(pluginId, keepCurrent, null, "回滚后清理旧包副本")
            return resultState
        }
    }

    /**
     * Disables [pluginId], persists the disabled state via the single commit point, and cancels
     * ONLY this plugin's active synthesis attempts. Other plugins are unaffected.
     */
    fun disable(pluginId: FilePluginId, reason: String = "用户已禁用"): FileTtsPluginRecordState {
        ensureOpenForWrite()
        val safeReason = reason.trim().ifEmpty { "用户已禁用" }
        synchronized(perPluginLock(pluginId)) {
            val providerToCancel: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
                if (rec.status == FileTtsPluginRecordStatus.DISABLED && rec.manuallyDisabled && rec.disabledReason == safeReason) {
                    return toRecordState(rec)
                }
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalIdSeq = curSnap.globalIdentityMutationSeq + 1L
                val newRecord = rec.copy(
                    status = if (rec.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                        FileTtsPluginRecordStatus.CORRUPTED_DISABLED
                    } else {
                        FileTtsPluginRecordStatus.DISABLED
                    },
                    disabledReason = safeReason,
                    manuallyDisabled = true,
                    manualDisableReason = safeReason
                )
                val nextSeqMap = LinkedHashMap(curSnap.identityMutationSeq).apply { put(pluginId, nextGlobalIdSeq) }
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = curSnap.globalGeneration,
                    globalConfigRevision = curSnap.globalConfigRevision,
                    globalIdentityMutationSeq = nextGlobalIdSeq,
                    identityMutationSeq = nextSeqMap,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                publishedRef.set(
                    curSnap.copy(
                        commitEpoch = nextEpoch,
                        globalIdentityMutationSeq = nextGlobalIdSeq,
                        identityMutationSeq = freezeMap(nextSeqMap),
                        records = freezeMap(nextRecords)
                    )
                )
                providerToCancel = curSnap.providers[pluginId]
                resultState = toRecordState(newRecord)
            }
            providerToCancel?.setDisabled(true, safeReason)
            return resultState
        }
    }

    /**
     * Re-verifies [pluginId]'s current blob, identity, security grant, and retired config keys
     * before re-enabling it.
     */
    fun enable(pluginId: FilePluginId): FileTtsPluginRecordState {
        ensureOpenForWrite()
        synchronized(perPluginLock(pluginId)) {
            val preRec = publishedRef.get().records[pluginId]
                ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
            val verifiedPkg = store.readAndVerifyBlobPackage(pluginId, preRec.engineId, preRec.current)
            verifyPackageCompatibleWithGrantAndRetired(
                verifiedPkg.loaded.manifest,
                preRec.securityGrant,
                preRec.retiredConfigKeys
            )

            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("插件 '$pluginId' 已被移除")
                if (rec.current.generation != preRec.current.generation) {
                    throw FileTtsPluginException("插件 '$pluginId' 代次已并发变更，启用已取消")
                }
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalIdSeq = curSnap.globalIdentityMutationSeq + 1L
                val newRecord = rec.copy(
                    status = FileTtsPluginRecordStatus.ACTIVE,
                    disabledReason = null,
                    configFieldTypes = extractFieldTypes(verifiedPkg.loaded.manifest),
                    currentManifest = verifiedPkg.loaded.manifest,
                    manuallyDisabled = false,
                    manualDisableReason = null
                )
                val nextSeqMap = LinkedHashMap(curSnap.identityMutationSeq).apply { put(pluginId, nextGlobalIdSeq) }
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = curSnap.globalGeneration,
                    globalConfigRevision = curSnap.globalConfigRevision,
                    globalIdentityMutationSeq = nextGlobalIdSeq,
                    identityMutationSeq = nextSeqMap,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                val snapshot = FileTtsPluginSnapshot.fromPackage(
                    pkg = verifiedPkg.loaded,
                    revision = newRecord.current.generation,
                    generation = newRecord.current.generation,
                    configRevision = newRecord.configRevision
                )
                val nextProviders = LinkedHashMap(curSnap.providers)
                val nextEngineMap = LinkedHashMap(curSnap.pluginIdByEngineCode)
                val provider = curSnap.providers[pluginId]
                if (provider == null) {
                    val created = FileTtsEngineProvider(snapshot, transport, renderLimits, secretStore, managedMode = true)
                    created.applyCommittedState(
                        nextSnapshot = snapshot,
                        nextGrant = newRecord.securityGrant,
                        nextNonSecretConfig = newRecord.nonSecretConfig,
                        nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                        disabled = false,
                        disabledReason = null,
                        authInstanceId = newRecord.authInstanceId,
                        secretSlotRef = newRecord.secretSlotRef
                    )
                    nextProviders[pluginId] = created
                    nextEngineMap[newRecord.engineId.canonicalEngineCode] = pluginId
                } else {
                    provider.applyCommittedState(
                        nextSnapshot = snapshot,
                        nextGrant = newRecord.securityGrant,
                        nextNonSecretConfig = newRecord.nonSecretConfig,
                        nextRetiredConfigKeys = newRecord.retiredConfigKeys,
                        disabled = false,
                        disabledReason = null,
                        authInstanceId = newRecord.authInstanceId,
                        secretSlotRef = newRecord.secretSlotRef
                    )
                }

                publishedRef.set(
                    RepositorySnapshot(
                        commitEpoch = nextEpoch,
                        globalGeneration = curSnap.globalGeneration,
                        globalConfigRevision = curSnap.globalConfigRevision,
                        globalIdentityMutationSeq = nextGlobalIdSeq,
                        identityMutationSeq = freezeMap(nextSeqMap),
                        records = freezeMap(nextRecords),
                        providers = freezeMap(nextProviders),
                        pluginIdByEngineCode = freezeMap(nextEngineMap)
                    )
                )
                return toRecordState(newRecord)
            }
        }
    }

    /**
     * Permanently removes [pluginId], bumps monotonic high-water marks (including per-identity
     * mutation sequence so stale first-install tokens can never apply), commits before detaching
     * memory/provider, and performs best-effort deferred slot and blob cleanup.
     */
    fun remove(pluginId: FilePluginId): Boolean {
        ensureOpenForWrite()
        synchronized(perPluginLock(pluginId)) {
            val removedProvider: FileTtsEngineProvider?
            val slotToRetire: String?
            val removedSeq: Long
            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val existing = curSnap.records[pluginId] ?: return false
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalGen = curSnap.globalGeneration + 1L
                val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                val nextGlobalIdSeq = curSnap.globalIdentityMutationSeq + 1L

                val nextSeqMap = LinkedHashMap(curSnap.identityMutationSeq).apply { put(pluginId, nextGlobalIdSeq) }
                val nextRecords = LinkedHashMap(curSnap.records).apply { remove(pluginId) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = nextGlobalGen,
                    globalConfigRevision = nextGlobalCfg,
                    globalIdentityMutationSeq = nextGlobalIdSeq,
                    identityMutationSeq = nextSeqMap,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitUncheckedForRemoval(artifacts)

                val nextProviders = LinkedHashMap(curSnap.providers)
                removedProvider = nextProviders.remove(pluginId)
                val nextEngineMap = LinkedHashMap(curSnap.pluginIdByEngineCode).apply {
                    remove(existing.engineId.canonicalEngineCode)
                }
                publishedRef.set(
                    RepositorySnapshot(
                        commitEpoch = nextEpoch,
                        globalGeneration = nextGlobalGen,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = nextGlobalIdSeq,
                        identityMutationSeq = freezeMap(nextSeqMap),
                        records = freezeMap(nextRecords),
                        providers = freezeMap(nextProviders),
                        pluginIdByEngineCode = freezeMap(nextEngineMap)
                    )
                )
                slotToRetire = existing.secretSlotRef
                removedSeq = nextGlobalIdSeq
            }

            removedProvider?.release()
            if (slotToRetire != null) {
                retireSlotSafely(removedProvider, slotToRetire)
            }
            try {
                store.deletePluginBlobDir(pluginId)
            } catch (t: Throwable) {
                pendingCleanupTasks.add(PendingCleanupTask.RemovedPluginDir(pluginId, removedSeq))
                recordDiagnostic("移除插件后清理包目录失败：'$pluginId'（${t.javaClass.simpleName}），已加入重试队列")
            }
            return true
        }
    }

    /**
     * Updates non-secret configuration values for [pluginId], strictly rejecting unknown, retired,
     * and `SECRET` keys. Enforces unified disk quota BEFORE committing.
     */
    fun updateNonSecretConfig(
        pluginId: FilePluginId,
        values: Map<String, String>
    ): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        synchronized(perPluginLock(pluginId)) {
            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
                val manifest = rec.currentManifest
                    ?: throw FileTtsPluginException("插件 '$pluginId' 当前不可用，无法更新配置")
                if (rec.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                    throw FileTtsPluginException("插件 '$pluginId' 已损坏禁用，无法更新配置")
                }
                val fieldsByKey = manifest.configFields.associateBy { it.key }
                val nextConfig = LinkedHashMap(rec.nonSecretConfig)
                for ((k, v) in values) {
                    if (k in rec.retiredConfigKeys) {
                        throw FileTtsPluginException("配置键 '$k' 已退役，拒绝写入")
                    }
                    val spec = fieldsByKey[k]
                        ?: throw FileTtsPluginException("未声明的配置键 '$k'，拒绝写入")
                    if (spec.type == TtsConfigInputType.SECRET) {
                        throw FileTtsPluginException("凭据键 '$k' 必须通过凭据接口写入，禁止写入普通配置")
                    }
                    if (v.isEmpty()) {
                        nextConfig.remove(k)
                    } else {
                        nextConfig[k] = v
                    }
                }
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                val newRecord = rec.copy(nonSecretConfig = nextConfig, configRevision = nextGlobalCfg)
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = curSnap.globalGeneration,
                    globalConfigRevision = nextGlobalCfg,
                    globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                    identityMutationSeq = curSnap.identityMutationSeq,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                curSnap.providers[pluginId]?.updateCommittedNonSecretConfig(nextConfig, nextGlobalCfg)
                publishedRef.set(
                    curSnap.copy(
                        commitEpoch = nextEpoch,
                        globalConfigRevision = nextGlobalCfg,
                        records = freezeMap(nextRecords)
                    )
                )
                return toRecordState(newRecord)
            }
        }
    }

    /**
     * Writes a declared `SECRET` value into a BRAND-NEW immutable secret slot, commits the index
     * switching `secretSlotRef` + bumped `configRevision`, and then schedules deferred retirement
     * of the previous slot once all in-flight attempts pinning it finish.
     */
    fun putSecret(pluginId: FilePluginId, key: String, value: String): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        val trimmedKey = key.trim()
        if (value.isBlank()) {
            throw FileTtsPluginException("凭据配置值不能为空白")
        }
        synchronized(perPluginLock(pluginId)) {
            val preRec = publishedRef.get().records[pluginId]
                ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
            val preManifest = preRec.currentManifest
                ?: throw FileTtsPluginException("插件 '$pluginId' 当前不可用，无法写入凭据")
            if (preRec.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                throw FileTtsPluginException("插件 '$pluginId' 已损坏禁用，无法写入凭据")
            }
            val spec = preManifest.configFields.firstOrNull { it.key == trimmedKey }
                ?: throw FileTtsPluginException("未声明的凭据键 '$trimmedKey'")
            if (spec.type != TtsConfigInputType.SECRET) {
                throw FileTtsPluginException("配置键 '$trimmedKey' 不是 SECRET 类型，禁止写入凭据存储")
            }

            // Prepare immutable new slot strictly OUTSIDE commitLock.
            val existingSecrets = if (preRec.secretSlotRef != null) {
                secretStore.readSlot(preRec.secretSlotRef)
            } else {
                emptyMap()
            }
            val nextSecrets = LinkedHashMap(existingSecrets).apply { put(trimmedKey, value) }
            val newSlotRef = newSecretSlotRef(preRec.authInstanceId)
            secretStore.writeSlot(newSlotRef, nextSecrets)

            var committed = false
            val oldSlotToRetire: String?
            val provider: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            try {
                synchronized(commitLock) {
                    val curSnap = publishedRef.get()
                    val rec = curSnap.records[pluginId]
                        ?: throw FileTtsPluginException("插件 '$pluginId' 已被移除")
                    if (rec.authInstanceId != preRec.authInstanceId || rec.secretSlotRef != preRec.secretSlotRef) {
                        throw FileTtsPluginException("插件 '$pluginId' 凭据或授权状态已并发变更，请重试")
                    }
                    val nextEpoch = curSnap.commitEpoch + 1L
                    val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                    val newRecord = rec.copy(secretSlotRef = newSlotRef, configRevision = nextGlobalCfg)
                    val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                    val candidateIndex = PersistedIndex(
                        commitEpoch = nextEpoch,
                        globalGeneration = curSnap.globalGeneration,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                        identityMutationSeq = curSnap.identityMutationSeq,
                        plugins = nextRecords.values.map(::toPersistedEntry)
                    )
                    val artifacts = store.serializeCommitArtifacts(candidateIndex)
                    commitWithQuota(artifacts)
                    committed = true

                    oldSlotToRetire = rec.secretSlotRef
                    provider = curSnap.providers[pluginId]
                    provider?.updateCommittedSecretSlot(newSlotRef, nextGlobalCfg)
                    publishedRef.set(
                        curSnap.copy(
                            commitEpoch = nextEpoch,
                            globalConfigRevision = nextGlobalCfg,
                            records = freezeMap(nextRecords)
                        )
                    )
                    resultState = toRecordState(newRecord)
                }
            } finally {
                if (!committed) {
                    bestEffortDeleteSlot("清理未提交凭据槽", newSlotRef)
                }
            }
            if (oldSlotToRetire != null) {
                retireSlotSafely(provider, oldSlotToRetire)
            }
            return resultState
        }
    }

    fun removeSecret(pluginId: FilePluginId, key: String): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        val trimmedKey = key.trim()
        synchronized(perPluginLock(pluginId)) {
            val preRec = publishedRef.get().records[pluginId]
                ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
            if (trimmedKey !in preRec.securityGrant.secretKeys) {
                throw FileTtsPluginException("配置键 '$trimmedKey' 不是已授权的凭据键")
            }
            val oldSlot = preRec.secretSlotRef
            val nextSecrets = if (oldSlot != null) {
                LinkedHashMap(secretStore.readSlot(oldSlot)).apply { remove(trimmedKey) }
            } else {
                emptyMap()
            }
            val newSlotRef = if (nextSecrets.isEmpty()) {
                null
            } else {
                newSecretSlotRef(preRec.authInstanceId).also { secretStore.writeSlot(it, nextSecrets) }
            }

            var committed = false
            val provider: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            try {
                synchronized(commitLock) {
                    val curSnap = publishedRef.get()
                    val rec = curSnap.records[pluginId]
                        ?: throw FileTtsPluginException("插件 '$pluginId' 已被移除")
                    if (rec.authInstanceId != preRec.authInstanceId || rec.secretSlotRef != oldSlot) {
                        throw FileTtsPluginException("插件 '$pluginId' 凭据或授权状态已并发变更，请重试")
                    }
                    val nextEpoch = curSnap.commitEpoch + 1L
                    val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                    val newRecord = rec.copy(secretSlotRef = newSlotRef, configRevision = nextGlobalCfg)
                    val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                    val candidateIndex = PersistedIndex(
                        commitEpoch = nextEpoch,
                        globalGeneration = curSnap.globalGeneration,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                        identityMutationSeq = curSnap.identityMutationSeq,
                        plugins = nextRecords.values.map(::toPersistedEntry)
                    )
                    val artifacts = store.serializeCommitArtifacts(candidateIndex)
                    commitWithQuota(artifacts)
                    committed = true

                    provider = curSnap.providers[pluginId]
                    provider?.updateCommittedSecretSlot(newSlotRef, nextGlobalCfg)
                    publishedRef.set(
                        curSnap.copy(
                            commitEpoch = nextEpoch,
                            globalConfigRevision = nextGlobalCfg,
                            records = freezeMap(nextRecords)
                        )
                    )
                    resultState = toRecordState(newRecord)
                }
            } finally {
                if (!committed && newSlotRef != null) {
                    bestEffortDeleteSlot("清理未提交凭据槽", newSlotRef)
                }
            }
            if (oldSlot != null) {
                retireSlotSafely(provider, oldSlot)
            }
            return resultState
        }
    }

    /**
     * Atomically replaces the complete secret map for a plugin bound to [expectation].
     *
     * Snapshots and validates the entire input before acquiring locks or creating a new slot.
     * Never reads or decrypts the existing slot (so corrupted/missing slots can be reconfigured).
     * Writes exactly one new immutable slot and switches `secretSlotRef` in a single index commit.
     */
    fun replaceSecrets(
        expectation: FileTtsSecretWriteExpectation,
        secrets: Map<String, String>
    ): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        // Snapshot the caller's map strictly before locking or touching storage.
        val snapshotEntries = LinkedHashMap<String, String>()
        for ((rawKey, rawValue) in secrets) {
            val trimmedKey = rawKey.trim()
            if (trimmedKey.isEmpty()) {
                throw FileTtsPluginException("凭据配置键不能为空")
            }
            if (rawValue.isBlank()) {
                throw FileTtsPluginException("凭据配置值不能为空白")
            }
            snapshotEntries[trimmedKey] = rawValue
        }
        if (snapshotEntries.isEmpty()) {
            throw FileTtsPluginException("整批替换凭据时映射不能为空；如需清空请使用清空凭据操作")
        }
        val frozenSecrets = freezeMap(snapshotEntries)

        val pluginId = expectation.pluginId
        synchronized(perPluginLock(pluginId)) {
            ensureOpenForWrite()
            val preRec = publishedRef.get().records[pluginId]
                ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
            val preManifest = preRec.currentManifest
                ?: throw FileTtsPluginException("插件 '$pluginId' 当前不可用，无法写入凭据")
            if (preRec.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                throw FileTtsPluginException("插件 '$pluginId' 已损坏禁用，无法写入凭据")
            }
            verifySecretWriteExpectation(preRec, expectation)

            val declaredFields = preManifest.configFields.associateBy { it.key }
            for (k in frozenSecrets.keys) {
                if (k in preRec.retiredConfigKeys) {
                    throw FileTtsPluginException("配置键 '$k' 已退役，拒绝写入凭据")
                }
                val spec = declaredFields[k]
                    ?: throw FileTtsPluginException("未声明的凭据键 '$k'")
                if (spec.type != TtsConfigInputType.SECRET) {
                    throw FileTtsPluginException("配置键 '$k' 不是 SECRET 类型，禁止写入凭据存储")
                }
            }

            // Prepare ONE new immutable slot strictly outside commitLock without reading old slot.
            val newSlotRef = newSecretSlotRef(preRec.authInstanceId)
            secretStore.writeSlot(newSlotRef, frozenSecrets)

            var committed = false
            val oldSlotToRetire: String?
            val provider: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            try {
                synchronized(commitLock) {
                    ensureOpenForWrite()
                    val curSnap = publishedRef.get()
                    val rec = curSnap.records[pluginId]
                        ?: throw FileTtsPluginException("插件 '$pluginId' 已被移除")
                    if (rec.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                        throw FileTtsPluginException("插件 '$pluginId' 已损坏禁用，无法写入凭据")
                    }
                    verifySecretWriteExpectation(rec, expectation)
                    if (rec.secretSlotRef != preRec.secretSlotRef) {
                        throw FileTtsPluginException("插件 '$pluginId' 凭据状态已并发变更，请重试")
                    }
                    val nextEpoch = curSnap.commitEpoch + 1L
                    val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                    val newRecord = rec.copy(secretSlotRef = newSlotRef, configRevision = nextGlobalCfg)
                    val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                    val candidateIndex = PersistedIndex(
                        commitEpoch = nextEpoch,
                        globalGeneration = curSnap.globalGeneration,
                        globalConfigRevision = nextGlobalCfg,
                        globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                        identityMutationSeq = curSnap.identityMutationSeq,
                        plugins = nextRecords.values.map(::toPersistedEntry)
                    )
                    val artifacts = store.serializeCommitArtifacts(candidateIndex)
                    commitWithQuota(artifacts)
                    committed = true

                    oldSlotToRetire = rec.secretSlotRef
                    provider = curSnap.providers[pluginId]
                    provider?.updateCommittedSecretSlot(newSlotRef, nextGlobalCfg)
                    publishedRef.set(
                        curSnap.copy(
                            commitEpoch = nextEpoch,
                            globalConfigRevision = nextGlobalCfg,
                            records = freezeMap(nextRecords)
                        )
                    )
                    resultState = toRecordState(newRecord)
                }
            } finally {
                if (!committed) {
                    bestEffortDeleteSlot("清理未提交凭据槽", newSlotRef)
                }
            }
            if (oldSlotToRetire != null) {
                retireSlotSafely(provider, oldSlotToRetire)
            }
            return resultState
        }
    }

    /**
     * Clears the plugin's secret slot only if the plugin still matches [expectation].
     */
    fun clearSecrets(expectation: FileTtsSecretWriteExpectation): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        val pluginId = expectation.pluginId
        synchronized(perPluginLock(pluginId)) {
            ensureOpenForWrite()
            val oldSlot: String?
            val provider: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            synchronized(commitLock) {
                ensureOpenForWrite()
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
                verifySecretWriteExpectation(rec, expectation)
                oldSlot = rec.secretSlotRef
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                val newRecord = rec.copy(secretSlotRef = null, configRevision = nextGlobalCfg)
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = curSnap.globalGeneration,
                    globalConfigRevision = nextGlobalCfg,
                    globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                    identityMutationSeq = curSnap.identityMutationSeq,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                provider = curSnap.providers[pluginId]
                provider?.updateCommittedSecretSlot(null, nextGlobalCfg)
                publishedRef.set(
                    curSnap.copy(
                        commitEpoch = nextEpoch,
                        globalConfigRevision = nextGlobalCfg,
                        records = freezeMap(nextRecords)
                    )
                )
                resultState = toRecordState(newRecord)
            }
            if (oldSlot != null) {
                retireSlotSafely(provider, oldSlot)
            }
            return resultState
        }
    }

    private fun verifySecretWriteExpectation(
        rec: ManagedPluginRecord,
        expectation: FileTtsSecretWriteExpectation
    ) {
        if (rec.authInstanceId != expectation.authInstanceId ||
            rec.current.generation != expectation.expectedGeneration ||
            rec.configRevision != expectation.expectedConfigRevision
        ) {
            throw FileTtsPluginException(
                "插件 '${rec.pluginId}' 授权实例或版本已变更，已拒绝过期凭据提交"
            )
        }
    }

    fun clearSecrets(pluginId: FilePluginId): FileTtsPluginRecordState {
        ensureOpenForWrite()
        retryPendingCleanup()
        synchronized(perPluginLock(pluginId)) {
            val oldSlot: String?
            val provider: FileTtsEngineProvider?
            val resultState: FileTtsPluginRecordState
            synchronized(commitLock) {
                val curSnap = publishedRef.get()
                val rec = curSnap.records[pluginId]
                    ?: throw FileTtsPluginException("未找到文件插件：'$pluginId'")
                oldSlot = rec.secretSlotRef
                val nextEpoch = curSnap.commitEpoch + 1L
                val nextGlobalCfg = curSnap.globalConfigRevision + 1L
                val newRecord = rec.copy(secretSlotRef = null, configRevision = nextGlobalCfg)
                val nextRecords = LinkedHashMap(curSnap.records).apply { put(pluginId, newRecord) }
                val candidateIndex = PersistedIndex(
                    commitEpoch = nextEpoch,
                    globalGeneration = curSnap.globalGeneration,
                    globalConfigRevision = nextGlobalCfg,
                    globalIdentityMutationSeq = curSnap.globalIdentityMutationSeq,
                    identityMutationSeq = curSnap.identityMutationSeq,
                    plugins = nextRecords.values.map(::toPersistedEntry)
                )
                val artifacts = store.serializeCommitArtifacts(candidateIndex)
                commitWithQuota(artifacts)

                provider = curSnap.providers[pluginId]
                provider?.updateCommittedSecretSlot(null, nextGlobalCfg)
                publishedRef.set(
                    curSnap.copy(
                        commitEpoch = nextEpoch,
                        globalConfigRevision = nextGlobalCfg,
                        records = freezeMap(nextRecords)
                    )
                )
                resultState = toRecordState(newRecord)
            }
            if (oldSlot != null) {
                retireSlotSafely(provider, oldSlot)
            }
            return resultState
        }
    }

    private fun recoverFromDisk() {
        store.ensureBaseDirs()
        store.cleanupRootTempAndStaging()
        val loadedState = store.loadAndVerifyCommittedState()

        var workingEpoch = loadedState.index.commitEpoch
        var workingGlobalGen = loadedState.index.globalGeneration
        var workingGlobalCfg = loadedState.index.globalConfigRevision
        val workingGlobalIdSeq = loadedState.index.globalIdentityMutationSeq
        val workingIdentitySeq = LinkedHashMap(loadedState.index.identityMutationSeq)

        var indexDirty = loadedState.requiresIsolationCommit
        val events = ArrayList<String>(loadedState.recoveryMessages)

        val recoveredRecords = LinkedHashMap<FilePluginId, ManagedPluginRecord>()
        val recoveredProviders = LinkedHashMap<FilePluginId, FileTtsEngineProvider>()
        val recoveredEngineMap = LinkedHashMap<String, FilePluginId>()
        val persistedAfterRecovery = ArrayList<PersistedPluginEntry>(loadedState.index.plugins.size)

        for (entry in loadedState.index.plugins) {
            if (entry.status == FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                val rec = ManagedPluginRecord(
                    pluginId = entry.pluginId,
                    engineId = entry.engineId,
                    status = FileTtsPluginRecordStatus.CORRUPTED_DISABLED,
                    disabledReason = entry.disabledReason ?: "已损坏禁用",
                    current = entry.current,
                    previous = null,
                    securityGrant = entry.securityGrant,
                    retiredConfigKeys = entry.retiredConfigKeys,
                    nonSecretConfig = entry.nonSecretConfig,
                    configRevision = entry.configRevision,
                    authInstanceId = entry.authInstanceId,
                    secretSlotRef = null,
                    configFieldTypes = entry.configFieldTypes,
                    currentManifest = null,
                    manuallyDisabled = entry.manuallyDisabled,
                    manualDisableReason = entry.manualDisableReason
                )
                recoveredRecords[entry.pluginId] = rec
                persistedAfterRecovery.add(toPersistedEntry(rec))
                continue
            }

            val currentOutcome = readAndVerifyBlobClassified(
                entry.pluginId,
                entry.engineId,
                entry.current,
                entry.securityGrant,
                entry.retiredConfigKeys
            )

            if (currentOutcome.pkg != null) {
                val pkg = currentOutcome.pkg
                var validPrevious: PersistedVersionEntry? = entry.previous
                if (validPrevious != null) {
                    val prevOutcome = readAndVerifyBlobClassified(
                        entry.pluginId,
                        entry.engineId,
                        validPrevious,
                        entry.securityGrant,
                        entry.retiredConfigKeys
                    )
                    if (prevOutcome.pkg == null) {
                        validPrevious = null
                        indexDirty = true
                        events.add("插件 '${entry.pluginId}' 的上一版本副本校验失败或与当前授权不兼容，已清除历史引用")
                    }
                }
                val filteredNonSecret = filterNonSecretConfig(entry.nonSecretConfig, pkg.loaded.manifest, entry.retiredConfigKeys)
                if (filteredNonSecret.size != entry.nonSecretConfig.size) {
                    indexDirty = true
                }
                val fieldTypes = extractFieldTypes(pkg.loaded.manifest)
                val keepManualDisable = entry.manuallyDisabled || entry.status == FileTtsPluginRecordStatus.DISABLED
                val manualReason = entry.manualDisableReason ?: if (keepManualDisable) entry.disabledReason ?: "用户已禁用" else null
                val finalStatus = if (keepManualDisable) FileTtsPluginRecordStatus.DISABLED else entry.status
                val finalReason = if (keepManualDisable) manualReason else entry.disabledReason
                val rec = ManagedPluginRecord(
                    pluginId = entry.pluginId,
                    engineId = entry.engineId,
                    status = finalStatus,
                    disabledReason = finalReason,
                    current = entry.current,
                    previous = validPrevious,
                    securityGrant = entry.securityGrant,
                    retiredConfigKeys = entry.retiredConfigKeys,
                    nonSecretConfig = filteredNonSecret,
                    configRevision = entry.configRevision,
                    authInstanceId = entry.authInstanceId,
                    secretSlotRef = entry.secretSlotRef,
                    configFieldTypes = fieldTypes,
                    currentManifest = pkg.loaded.manifest,
                    manuallyDisabled = keepManualDisable,
                    manualDisableReason = manualReason
                )
                recoveredRecords[entry.pluginId] = rec
                persistedAfterRecovery.add(toPersistedEntry(rec))

                val snapshot = FileTtsPluginSnapshot.fromPackage(
                    pkg = pkg.loaded,
                    revision = rec.current.generation,
                    generation = rec.current.generation,
                    configRevision = rec.configRevision
                )
                val provider = FileTtsEngineProvider(snapshot, transport, renderLimits, secretStore, managedMode = true)
                provider.applyCommittedState(
                    nextSnapshot = snapshot,
                    nextGrant = rec.securityGrant,
                    nextNonSecretConfig = rec.nonSecretConfig,
                    nextRetiredConfigKeys = rec.retiredConfigKeys,
                    disabled = rec.status != FileTtsPluginRecordStatus.ACTIVE,
                    disabledReason = rec.disabledReason,
                    authInstanceId = rec.authInstanceId,
                    secretSlotRef = rec.secretSlotRef
                )
                recoveredProviders[entry.pluginId] = provider
                recoveredEngineMap[entry.engineId.canonicalEngineCode] = entry.pluginId
                continue
            }

            val currentErr = currentOutcome.corruptionError?.message ?: "校验失败"
            val prevCandidate = entry.previous
            if (prevCandidate != null) {
                val prevOutcome = readAndVerifyBlobClassified(
                    entry.pluginId,
                    entry.engineId,
                    prevCandidate,
                    entry.securityGrant,
                    entry.retiredConfigKeys
                )
                if (prevOutcome.pkg != null) {
                    val prevPkg = prevOutcome.pkg
                    val promotedGen = ++workingGlobalGen
                    val promoted = prevCandidate.copy(generation = promotedGen)
                    val targetFieldTypes = extractFieldTypes(prevPkg.loaded.manifest)
                    val removedOnRecovery = entry.configFieldTypes?.keys.orEmpty() - targetFieldTypes.keys
                    val nextRetired = entry.retiredConfigKeys + removedOnRecovery
                    val filteredNonSecret = filterNonSecretConfig(entry.nonSecretConfig, prevPkg.loaded.manifest, nextRetired)
                    val keepManualDisable = entry.manuallyDisabled || entry.status == FileTtsPluginRecordStatus.DISABLED
                    val manualReason = entry.manualDisableReason ?: if (keepManualDisable) entry.disabledReason ?: "用户已禁用" else null
                    val finalStatus = if (keepManualDisable) FileTtsPluginRecordStatus.DISABLED else entry.status
                    val finalReason = if (keepManualDisable) manualReason else entry.disabledReason
                    val rec = ManagedPluginRecord(
                        pluginId = entry.pluginId,
                        engineId = entry.engineId,
                        status = finalStatus,
                        disabledReason = finalReason,
                        current = promoted,
                        previous = null,
                        securityGrant = entry.securityGrant,
                        retiredConfigKeys = nextRetired,
                        nonSecretConfig = filteredNonSecret,
                        configRevision = entry.configRevision,
                        authInstanceId = entry.authInstanceId,
                        secretSlotRef = entry.secretSlotRef,
                        configFieldTypes = targetFieldTypes,
                        currentManifest = prevPkg.loaded.manifest,
                        manuallyDisabled = keepManualDisable,
                        manualDisableReason = manualReason
                    )
                    recoveredRecords[entry.pluginId] = rec
                    persistedAfterRecovery.add(toPersistedEntry(rec))
                    indexDirty = true
                    events.add("插件 '${entry.pluginId}' 当前包损坏，已按同授权自动恢复至上一有效版本（新代次 $promotedGen）")

                    val snapshot = FileTtsPluginSnapshot.fromPackage(
                        pkg = prevPkg.loaded,
                        revision = promotedGen,
                        generation = promotedGen,
                        configRevision = rec.configRevision
                    )
                    val provider = FileTtsEngineProvider(snapshot, transport, renderLimits, secretStore, managedMode = true)
                    provider.applyCommittedState(
                        nextSnapshot = snapshot,
                        nextGrant = rec.securityGrant,
                        nextNonSecretConfig = rec.nonSecretConfig,
                        nextRetiredConfigKeys = rec.retiredConfigKeys,
                        disabled = rec.status != FileTtsPluginRecordStatus.ACTIVE,
                        disabledReason = rec.disabledReason,
                        authInstanceId = rec.authInstanceId,
                        secretSlotRef = rec.secretSlotRef
                    )
                    recoveredProviders[entry.pluginId] = provider
                    recoveredEngineMap[entry.engineId.canonicalEngineCode] = entry.pluginId
                    continue
                }
            }

            val reason = "核心包校验失败且无同授权有效上一版本：$currentErr"
            val keepManualDisable = entry.manuallyDisabled || entry.status == FileTtsPluginRecordStatus.DISABLED
            val manualReason = entry.manualDisableReason ?: if (keepManualDisable) entry.disabledReason ?: "用户已禁用" else null
            val rec = ManagedPluginRecord(
                pluginId = entry.pluginId,
                engineId = entry.engineId,
                status = FileTtsPluginRecordStatus.CORRUPTED_DISABLED,
                disabledReason = reason,
                current = entry.current,
                previous = null,
                securityGrant = entry.securityGrant,
                retiredConfigKeys = entry.retiredConfigKeys,
                nonSecretConfig = entry.nonSecretConfig,
                configRevision = entry.configRevision,
                authInstanceId = entry.authInstanceId,
                secretSlotRef = null,
                configFieldTypes = entry.configFieldTypes,
                currentManifest = null,
                manuallyDisabled = keepManualDisable,
                manualDisableReason = manualReason
            )
            recoveredRecords[entry.pluginId] = rec
            persistedAfterRecovery.add(toPersistedEntry(rec))
            indexDirty = true
            events.add("插件 '${entry.pluginId}' 已标记为 CORRUPTED_DISABLED：$reason")
        }

        var repairFailed = false
        if (indexDirty) {
            if (!loadedState.requiresIsolationCommit && loadedState.existed) {
                store.ensureCommittedStateProtectedBeforeWrite()
            }
            workingEpoch++
            val artifacts = store.serializeCommitArtifacts(
                PersistedIndex(
                    commitEpoch = workingEpoch,
                    globalGeneration = workingGlobalGen,
                    globalConfigRevision = workingGlobalCfg,
                    globalIdentityMutationSeq = workingGlobalIdSeq,
                    identityMutationSeq = workingIdentitySeq,
                    plugins = persistedAfterRecovery
                )
            )
            try {
                store.commitArtifacts(artifacts)
            } catch (delayed: PrimarySyncDelayedException) {
                primarySyncPending = true
                recordDiagnostic(delayed.message ?: "恢复后主索引同步延迟")
            }
        } else if (loadedState.needsPrimaryRepair || loadedState.needsMirrorRepair || loadedState.needsLedgerRepair) {
            val artifacts = store.serializeCommitArtifacts(
                PersistedIndex(
                    commitEpoch = workingEpoch,
                    globalGeneration = workingGlobalGen,
                    globalConfigRevision = workingGlobalCfg,
                    globalIdentityMutationSeq = workingGlobalIdSeq,
                    identityMutationSeq = workingIdentitySeq,
                    plugins = persistedAfterRecovery
                )
            )
            if (loadedState.needsPrimaryRepair) {
                runCatching { store.repairPrimaryOnly(artifacts) }.onFailure {
                    repairFailed = true
                    primarySyncPending = true
                    recordDiagnostic("修复主索引延迟：${it.javaClass.simpleName}")
                }
            }
            if (loadedState.needsMirrorRepair) {
                runCatching { store.repairMirrorOnly(artifacts) }.onFailure {
                    repairFailed = true
                    mirrorSyncPending = true
                    recordDiagnostic("修复备份索引延迟：${it.javaClass.simpleName}")
                }
            }
            if (loadedState.needsLedgerRepair) {
                runCatching { store.repairLedgerOnly(artifacts) }.onFailure {
                    repairFailed = true
                    ledgerSyncPending = true
                    recordDiagnostic("修复提交账本延迟：${it.javaClass.simpleName}")
                }
            }
        }

        if (!repairFailed) {
            store.pruneAllOrphanBlobs(
                plugins = persistedAfterRecovery,
                onError = { msg, err ->
                    recordDiagnostic("$msg（${err.javaClass.simpleName}）")
                },
                onPluginScanFailure = { pluginId, err ->
                    pendingCleanupTasks.add(PendingCleanupTask.PrunePluginBlobs(pluginId))
                    recordDiagnostic("启动遍历插件包目录失败（${err.javaClass.simpleName}），已加入重扫队列")
                }
            )
            gcOrphanSecretSlots(persistedAfterRecovery.mapNotNullTo(HashSet()) { it.secretSlotRef })
        }

        publishedRef.set(
            RepositorySnapshot(
                commitEpoch = workingEpoch,
                globalGeneration = workingGlobalGen,
                globalConfigRevision = workingGlobalCfg,
                globalIdentityMutationSeq = workingGlobalIdSeq,
                identityMutationSeq = freezeMap(workingIdentitySeq),
                records = freezeMap(recoveredRecords),
                providers = freezeMap(recoveredProviders),
                pluginIdByEngineCode = freezeMap(recoveredEngineMap)
            )
        )
        synchronized(diagnosticsLock) {
            recoveryEvents.clear()
            recoveryEvents.addAll(events)
        }
    }

    private fun commitWithQuota(
        artifacts: CommitArtifacts,
        preCommitGuard: (() -> Unit)? = null
    ) {
        val curIndexLen = if (store.indexFile.isFile) store.indexFile.length() else 0L
        val curMirrorLen = if (store.mirrorIndexFile.isFile) store.mirrorIndexFile.length() else 0L
        val curLedgerLen = if (store.ledgerFile.isFile) store.ledgerFile.length() else 0L
        val steadyGrowth =
            maxOf(0L, artifacts.indexBytes.size.toLong() - curIndexLen) +
                maxOf(0L, artifacts.indexBytes.size.toLong() - curMirrorLen) +
                maxOf(0L, artifacts.ledgerBytes.size.toLong() - curLedgerLen)
        val tempPeak = maxOf(artifacts.indexBytes.size.toLong(), artifacts.ledgerBytes.size.toLong())
        val reservation = reserveQuota(steadyGrowth + tempPeak)
        try {
            commitArtifactsHandlingDelayedPrimary(artifacts, preCommitGuard)
        } finally {
            releaseQuota(reservation)
        }
    }

    private fun commitUncheckedForRemoval(artifacts: CommitArtifacts) {
        commitArtifactsHandlingDelayedPrimary(artifacts)
    }

    private fun commitArtifactsHandlingDelayedPrimary(
        artifacts: CommitArtifacts,
        preCommitGuard: (() -> Unit)? = null
    ) {
        ensureOpenForWrite()
        preCommitGuard?.invoke()
        // Protect committed state (including missing/corrupt ledger quorum & primary sync) BEFORE overwriting mirror.
        store.ensureCommittedStateProtectedBeforeWrite()
        try {
            // Final decision point strictly before entering the irreversible ledger commit transaction.
            // Once store.commitArtifacts persists commit-ledger.json, the commit is durable.
            ensureOpenForWrite()
            preCommitGuard?.invoke()
            store.commitArtifacts(artifacts)
            primarySyncPending = false
            mirrorSyncPending = false
            ledgerSyncPending = false
        } catch (delayed: PrimarySyncDelayedException) {
            primarySyncPending = true
            recordDiagnostic(delayed.message ?: "提交账本已落盘，主索引同步延迟")
        }
    }

    private fun reserveQuota(additionalPeakBytes: Long): Long {
        if (additionalPeakBytes <= 0L) return 0L
        retryLockSafeCleanup()
        synchronized(quotaLock) {
            val currentDisk = store.computeTotalDiskBytes()
            if (currentDisk + reservedBytes + additionalPeakBytes > limits.maxTotalPersistedBytes) {
                throw FileTtsPluginException(
                    "插件总存储容量超过上限 (${limits.maxTotalPersistedBytes} bytes)"
                )
            }
            reservedBytes += additionalPeakBytes
            return additionalPeakBytes
        }
    }

    private fun releaseQuota(bytes: Long) {
        if (bytes <= 0L) return
        synchronized(quotaLock) {
            reservedBytes = (reservedBytes - bytes).coerceAtLeast(0L)
        }
    }

    private fun retireSlotSafely(provider: FileTtsEngineProvider?, slotRef: String) {
        val deleter: (String) -> Unit = { ref -> bestEffortDeleteSlot("回收旧凭据槽", ref) }
        if (provider != null) {
            provider.retireSecretSlot(slotRef, deleter)
        } else {
            deleter(slotRef)
        }
    }

    private fun bestEffortDeleteSlot(label: String, slotRef: String) {
        if (closed) return
        try {
            secretStore.deleteSlot(slotRef)
            pendingCleanupSlots.remove(slotRef)
        } catch (t: Throwable) {
            pendingCleanupSlots.add(slotRef)
            recordDiagnostic("$label 失败（${t.javaClass.simpleName}），已加入重试队列")
        }
    }

    private fun bestEffortDeleteStaging(label: String, file: File) {
        if (closed) return
        try {
            storage.deleteIfExists(file)
            pendingCleanupTasks.remove(PendingCleanupTask.StagingFile(file))
        } catch (t: Throwable) {
            pendingCleanupTasks.add(PendingCleanupTask.StagingFile(file))
            recordDiagnostic("$label 失败：${file.name}（${t.javaClass.simpleName}），已加入重试队列")
        }
    }

    private fun bestEffortDeleteBlob(pluginId: FilePluginId, label: String, file: File) {
        if (closed) return
        try {
            storage.deleteIfExists(file)
            pendingCleanupTasks.remove(PendingCleanupTask.PluginBlobFile(pluginId, file))
        } catch (t: Throwable) {
            pendingCleanupTasks.add(PendingCleanupTask.PluginBlobFile(pluginId, file))
            recordDiagnostic("$label 失败：${file.name}（${t.javaClass.simpleName}），已加入重试队列")
        }
    }

    private fun recordCleanupBlobFailure(pluginId: FilePluginId, label: String, file: File, err: Throwable) {
        pendingCleanupTasks.add(PendingCleanupTask.PluginBlobFile(pluginId, file))
        recordDiagnostic("$label（${err.javaClass.simpleName}），已加入重试队列")
    }

    private fun bestEffortPrunePluginBlobs(
        pluginId: FilePluginId,
        keepCurrent: PersistedVersionEntry?,
        keepPrevious: PersistedVersionEntry?,
        contextLabel: String
    ) {
        if (closed) return
        try {
            store.prunePluginBlobs(pluginId, keepCurrent, keepPrevious) { file, err ->
                recordCleanupBlobFailure(pluginId, "$contextLabel 失败：${file.name}", file, err)
            }
        } catch (t: Throwable) {
            pendingCleanupTasks.add(PendingCleanupTask.PrunePluginBlobs(pluginId))
            recordDiagnostic("$contextLabel 遍历目录失败（${t.javaClass.simpleName}），已加入重扫队列")
        }
    }

    private fun readAndVerifyBlobClassified(
        pluginId: FilePluginId,
        engineId: FileEngineId,
        entry: PersistedVersionEntry,
        grant: FileTtsSecurityGrant,
        retiredConfigKeys: Set<String>
    ): BlobVerifyOutcome {
        // Stage 1: storage read and byte/manifest verification.
        // Only BlobMissingException and ConfirmedCorruptionException prove missing/corrupt content;
        // any other exception (including plain FileTtsPluginException wrapping IOException) aborts safely.
        val pkg = try {
            store.readAndVerifyBlobPackage(pluginId, engineId, entry)
        } catch (e: BlobMissingException) {
            return BlobVerifyOutcome(pkg = null, corruptionError = e)
        } catch (e: ConfirmedCorruptionException) {
            return BlobVerifyOutcome(pkg = null, corruptionError = e)
        } catch (e: TransientReadException) {
            throw e
        } catch (t: Throwable) {
            throw TransientReadException("读取插件包暂时或未知失败，已保留磁盘与凭据", t)
        }

        // Stage 2: in-memory security grant and retired key contract verification.
        return try {
            verifyPackageCompatibleWithGrantAndRetired(pkg.loaded.manifest, grant, retiredConfigKeys)
            BlobVerifyOutcome(pkg = pkg, corruptionError = null)
        } catch (e: FileTtsPluginException) {
            BlobVerifyOutcome(pkg = null, corruptionError = e)
        }
    }

    private fun recordDiagnostic(message: String) {
        synchronized(diagnosticsLock) {
            if (diagnostics.size >= MAX_DIAGNOSTICS) {
                diagnostics.removeAt(0)
            }
            diagnostics.add(message)
        }
    }

    private fun gcOrphanSecretSlots(referencedSlots: Set<String>) {
        val allSlots = runCatching { secretStore.listSlotRefs() }.getOrElse {
            recordDiagnostic("枚举凭据槽失败（${it.javaClass.simpleName}）")
            return
        }
        for (slot in allSlots) {
            if (slot !in referencedSlots) {
                bestEffortDeleteSlot("启动回收孤儿凭据槽", slot)
            }
        }
    }

    private fun referencedSecretSlots(): Set<String> =
        publishedRef.get().records.values.mapNotNullTo(HashSet()) { it.secretSlotRef }

    private fun verifyPackageCompatibleWithGrantAndRetired(
        manifest: FileTtsPluginManifest,
        grant: FileTtsSecurityGrant,
        retiredConfigKeys: Set<String>
    ) {
        grant.verifyReloadCompatible(manifest)
        for (field in manifest.configFields) {
            if (field.key in retiredConfigKeys) {
                throw FileTtsPluginException("配置键 '${field.key}' 曾在历史版本中移除，禁止绕过")
            }
        }
    }

    private fun computeReauthReasons(
        existingGrant: FileTtsSecurityGrant,
        existingFieldTypes: Map<String, TtsConfigInputType>?,
        retiredConfigKeys: Set<String>,
        nextManifest: FileTtsPluginManifest
    ): Set<FileTtsReauthReason> {
        val reasons = LinkedHashSet<FileTtsReauthReason>()
        val nextAllowed = nextManifest.allowedTargets.mapTo(LinkedHashSet()) { it.targetOrigin }
        if ((nextAllowed - existingGrant.allowedTargetOrigins).isNotEmpty()) {
            reasons.add(FileTtsReauthReason.ALLOWED_TARGETS_EXPANDED)
        }
        if (nextManifest.request.targetOrigin != existingGrant.target) {
            reasons.add(FileTtsReauthReason.TARGET_ORIGIN_CHANGED)
        }
        val nextSecrets = nextManifest.configFields
            .filter { it.type == TtsConfigInputType.SECRET }
            .mapTo(LinkedHashSet()) { it.key }
        if (nextSecrets != existingGrant.secretKeys) {
            reasons.add(FileTtsReauthReason.SECRET_KEYS_CHANGED)
        } else {
            val nextGrant = FileTtsSecurityGrant.fromManifest(nextManifest)
            for (key in existingGrant.secretKeys) {
                if (existingGrant.secretHeaderBindings[key].orEmpty() != nextGrant.secretHeaderBindings[key].orEmpty()) {
                    reasons.add(FileTtsReauthReason.SECRET_HEADER_BINDING_CHANGED)
                    break
                }
            }
        }
        if (existingFieldTypes != null) {
            for (nextField in nextManifest.configFields) {
                val oldType = existingFieldTypes[nextField.key]
                if (oldType != null && oldType != nextField.type) {
                    reasons.add(FileTtsReauthReason.CONFIG_FIELD_TYPE_CHANGED)
                    break
                }
            }
        } else if (nextManifest.configFields.isNotEmpty()) {
            // Conservative fail-closed when persisted field-type contract is unavailable.
            reasons.add(FileTtsReauthReason.CONFIG_FIELD_TYPE_CHANGED)
        }
        for (field in nextManifest.configFields) {
            if (field.key in retiredConfigKeys) {
                reasons.add(FileTtsReauthReason.RETIRED_CONFIG_KEY_REINTRODUCED)
                break
            }
        }
        return reasons
    }

    private fun verifyConfirmationBindings(
        report: FileTtsPreflightReport,
        confirmation: FileTtsImportConfirmation
    ) {
        if (confirmation.token != report.token ||
            confirmation.source != report.source ||
            confirmation.pluginId != report.pluginId ||
            confirmation.engineId != report.engineId ||
            confirmation.packageSha256 != report.packageSha256 ||
            confirmation.contentSha256 != report.contentSha256 ||
            confirmation.targetOrigin != report.securityGrant.target ||
            confirmation.allowedTargetOrigins != report.securityGrant.allowedTargetOrigins ||
            confirmation.secretKeys != report.securityGrant.secretKeys ||
            confirmation.secretHeaderBindings != report.securityGrant.secretHeaderBindings ||
            confirmation.expectedGeneration != report.expectedGeneration ||
            confirmation.expectedIdentitySeq != report.expectedIdentitySeq ||
            confirmation.expectedStatus != report.expectedStatus
        ) {
            throw FileTtsPluginException("导入确认绑定信息与预检报告不一致，已拒绝应用")
        }
    }

    private fun extractFieldTypes(manifest: FileTtsPluginManifest): Map<String, TtsConfigInputType> {
        val map = LinkedHashMap<String, TtsConfigInputType>(manifest.configFields.size)
        for (field in manifest.configFields) {
            map[field.key] = field.type
        }
        return freezeMap(map)
    }

    private fun filterNonSecretConfig(
        saved: Map<String, String>,
        manifest: FileTtsPluginManifest,
        retiredConfigKeys: Set<String>
    ): Map<String, String> {
        val allowed = manifest.configFields
            .filter { it.type != TtsConfigInputType.SECRET }
            .mapTo(HashSet()) { it.key }
        val result = LinkedHashMap<String, String>()
        for ((k, v) in saved) {
            if (k in allowed && k !in retiredConfigKeys) {
                result[k] = v
            }
        }
        return result
    }

    private fun toPersistedEntry(rec: ManagedPluginRecord): PersistedPluginEntry =
        PersistedPluginEntry(
            pluginId = rec.pluginId,
            engineId = rec.engineId,
            status = rec.status,
            disabledReason = rec.disabledReason,
            current = rec.current,
            previous = rec.previous,
            securityGrant = rec.securityGrant,
            retiredConfigKeys = freezeSet(rec.retiredConfigKeys),
            nonSecretConfig = freezeMap(rec.nonSecretConfig),
            configRevision = rec.configRevision,
            authInstanceId = rec.authInstanceId,
            secretSlotRef = rec.secretSlotRef,
            configFieldTypes = rec.configFieldTypes,
            manuallyDisabled = rec.manuallyDisabled,
            manualDisableReason = rec.manualDisableReason
        )

    private fun toRecordState(rec: ManagedPluginRecord): FileTtsPluginRecordState =
        FileTtsPluginRecordState(
            pluginId = rec.pluginId,
            engineId = rec.engineId,
            status = rec.status,
            disabledReason = rec.disabledReason,
            containerKind = rec.current.containerKind,
            version = rec.current.version,
            contentSha256 = rec.current.contentSha256,
            packageSha256 = rec.current.packageSha256,
            generation = rec.current.generation,
            configRevision = rec.configRevision,
            hasPreviousVersion = rec.previous != null,
            previousVersion = rec.previous?.version,
            previousContentSha256 = rec.previous?.contentSha256,
            securityGrant = rec.securityGrant,
            retiredConfigKeys = rec.retiredConfigKeys,
            nonSecretConfigKeys = rec.nonSecretConfig.keys,
            speakerCodes = rec.currentManifest?.speakers?.map {
                FileSpeakerId(rec.engineId, it.id).canonicalSpeakerCode
            }.orEmpty(),
            authInstanceId = rec.authInstanceId,
            hasConfiguredSecrets = rec.secretSlotRef != null,
            manuallyDisabled = rec.manuallyDisabled
        )

    private fun perPluginLock(pluginId: FilePluginId): Any =
        perPluginLocks.computeIfAbsent(pluginId) { Any() }

    private fun newAuthInstanceId(): String = "auth-${UUID.randomUUID()}"

    private fun newSecretSlotRef(authInstanceId: String): String = "$authInstanceId/slot-${UUID.randomUUID()}"

    private data class RepositorySnapshot(
        val commitEpoch: Long,
        val globalGeneration: Long,
        val globalConfigRevision: Long,
        val globalIdentityMutationSeq: Long,
        val identityMutationSeq: Map<FilePluginId, Long>,
        val records: Map<FilePluginId, ManagedPluginRecord>,
        val providers: Map<FilePluginId, FileTtsEngineProvider>,
        val pluginIdByEngineCode: Map<String, FilePluginId>
    ) {
        companion object {
            val EMPTY = RepositorySnapshot(0L, 0L, 0L, 0L, emptyMap(), emptyMap(), emptyMap(), emptyMap())
        }
    }

    private sealed class PendingCleanupTask {
        data class StagingFile(val file: File) : PendingCleanupTask()
        data class PluginBlobFile(val pluginId: FilePluginId, val file: File) : PendingCleanupTask()
        data class RemovedPluginDir(val pluginId: FilePluginId, val removedAtIdentitySeq: Long) : PendingCleanupTask()
        data class PrunePluginBlobs(val pluginId: FilePluginId) : PendingCleanupTask()
    }

    private data class BlobVerifyOutcome(
        val pkg: LoadedPackageWithRawBytes?,
        val corruptionError: Throwable?
    )

    private data class ManagedPluginRecord(
        val pluginId: FilePluginId,
        val engineId: FileEngineId,
        val status: FileTtsPluginRecordStatus,
        val disabledReason: String?,
        val current: PersistedVersionEntry,
        val previous: PersistedVersionEntry?,
        val securityGrant: FileTtsSecurityGrant,
        val retiredConfigKeys: Set<String>,
        val nonSecretConfig: Map<String, String>,
        val configRevision: Long,
        val authInstanceId: String,
        val secretSlotRef: String?,
        val configFieldTypes: Map<String, TtsConfigInputType>?,
        val currentManifest: FileTtsPluginManifest?,
        val manuallyDisabled: Boolean = false,
        val manualDisableReason: String? = null
    )

    private class PendingPreflight(
        val token: String,
        val report: FileTtsPreflightReport,
        val loaded: LoadedManifestPackage,
        val stagingFile: File,
        val rawSize: Int,
        val packageSha256: String,
        val ready: Boolean
    )

    companion object {
        private const val MAX_DIAGNOSTICS = 64
    }
}
