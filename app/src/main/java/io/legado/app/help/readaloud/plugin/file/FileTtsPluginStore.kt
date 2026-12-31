package io.legado.app.help.readaloud.plugin.file

import com.google.gson.stream.JsonWriter
import io.legado.tts.plugin.api.TtsConfigInputType
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringWriter
import java.util.Locale

internal data class PersistedVersionEntry(
    val containerKind: PackageContainerKind,
    val packageSha256: String,
    val contentSha256: String,
    val version: String,
    val generation: Long
)

internal data class PersistedPluginEntry(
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
    val manuallyDisabled: Boolean = false,
    val manualDisableReason: String? = null
)

internal data class PersistedIndex(
    val commitEpoch: Long,
    val globalGeneration: Long,
    val globalConfigRevision: Long,
    val globalIdentityMutationSeq: Long,
    val identityMutationSeq: Map<FilePluginId, Long>,
    val plugins: List<PersistedPluginEntry>
)

internal data class PersistedLedgerPluginSummary(
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val status: FileTtsPluginRecordStatus,
    val disabledReason: String?,
    val current: PersistedVersionEntry,
    val configRevision: Long,
    val authInstanceId: String,
    val secretSlotRef: String?,
    val securityGrant: FileTtsSecurityGrant,
    val manuallyDisabled: Boolean = false,
    val manualDisableReason: String? = null
)

internal data class PersistedCommitLedger(
    val commitEpoch: Long,
    val indexPayloadSha256: String,
    val highWaterGeneration: Long,
    val highWaterConfigRevision: Long,
    val highWaterIdentityMutationSeq: Long,
    val identityMutationSeq: Map<FilePluginId, Long>,
    val plugins: List<PersistedLedgerPluginSummary>
)

internal data class CommitArtifacts(
    val indexBytes: ByteArray,
    val indexFileSha256: String,
    val ledgerBytes: ByteArray,
    val ledgerFileSha256: String,
    val indexPayloadSha256: String
)

internal data class LoadedCommittedState(
    val index: PersistedIndex,
    val existed: Boolean,
    val needsPrimaryRepair: Boolean,
    val needsMirrorRepair: Boolean,
    val needsLedgerRepair: Boolean,
    val requiresIsolationCommit: Boolean,
    val recoveryMessages: List<String>
)

/**
 * Low-level on-disk layout and integrity-checked JSON envelope serializer for managed file plugins.
 *
 * Directory layout under `rootDir`:
 * - `index.json` (primary replica)
 * - `index.mirror.json` (redundant replica prepared before commit)
 * - `commit-ledger.json` (single commit point binding epoch, index payload SHA-256, status, and high-water marks)
 * - `staging/<token>.pkg`
 * - `blobs/<sha256(pluginId.canonicalKey).take(32)>/<packageSha256>.<json|ltp>`
 */
internal class FileTtsPluginStore(
    val rootDir: File,
    private val loader: FileTtsPackageLoader,
    private val storage: FileTtsStoragePort
) {
    val indexFile: File = File(rootDir, INDEX_FILE_NAME)
    val mirrorIndexFile: File = File(rootDir, INDEX_MIRROR_FILE_NAME)
    val ledgerFile: File = File(rootDir, COMMIT_LEDGER_FILE_NAME)
    val stagingDir: File = File(rootDir, STAGING_DIR_NAME)
    val blobsDir: File = File(rootDir, BLOBS_DIR_NAME)

    fun ensureBaseDirs() {
        storage.ensureDir(rootDir)
        storage.ensureDir(stagingDir)
        storage.ensureDir(blobsDir)
    }

    fun stagingFile(token: String): File = File(stagingDir, "$token.pkg")

    fun pluginBlobDirName(pluginId: FilePluginId): String =
        FileTtsIdentity.sha256Hex(pluginId.canonicalKey.toByteArray(Charsets.UTF_8)).take(32)

    fun pluginBlobDir(pluginId: FilePluginId): File = File(blobsDir, pluginBlobDirName(pluginId))

    fun blobFile(pluginId: FilePluginId, packageSha256: String, containerKind: PackageContainerKind): File {
        val ext = if (containerKind == PackageContainerKind.SINGLE_JSON) "json" else "ltp"
        return File(pluginBlobDir(pluginId), "$packageSha256.$ext")
    }

    fun maxBytesForKind(containerKind: PackageContainerKind): Int =
        if (containerKind == PackageContainerKind.SINGLE_JSON) {
            FileTtsPackageLoader.DEFAULT_MAX_JSON_BYTES
        } else {
            FileTtsPackageLoader.DEFAULT_MAX_ARCHIVE_BYTES
        }

    fun writeStaging(token: String, rawBytes: ByteArray, packageSha256: String): File {
        storage.ensureDir(stagingDir)
        val target = stagingFile(token)
        storage.writeAtomic(target, rawBytes, packageSha256)
        return target
    }

    /**
     * Strictly verifies whether a blob exists on disk, fits size limits, matches [expectedSize]
     * (when provided), and matches [packageSha256].
     *
     * Returns `false` only on confirmed missing/corrupt content; propagates [TransientReadException]
     * and arbitrary read errors so callers never treat temporary I/O failures as corruption.
     */
    fun isBlobIntact(
        pluginId: FilePluginId,
        packageSha256: String,
        containerKind: PackageContainerKind,
        expectedSize: Int? = null
    ): Boolean {
        val target = blobFile(pluginId, packageSha256, containerKind)
        if (!target.exists() || !target.isFile) {
            return false
        }
        if (expectedSize != null && target.length() != expectedSize.toLong()) {
            return false
        }
        val bytes = try {
            storage.readBytes(target, maxBytesForKind(containerKind))
        } catch (_: BlobMissingException) {
            return false
        } catch (_: ConfirmedCorruptionException) {
            return false
        } catch (e: TransientReadException) {
            throw e
        } catch (t: Throwable) {
            throw TransientReadException("读取插件包副本 '${target.name}' 暂时失败", t)
        }
        if (expectedSize != null && bytes.size != expectedSize) {
            return false
        }
        return FileTtsIdentity.sha256Hex(bytes) == packageSha256
    }

    fun writeAndVerifyBlob(
        pluginId: FilePluginId,
        packageSha256: String,
        containerKind: PackageContainerKind,
        rawBytes: ByteArray
    ): File {
        val dir = pluginBlobDir(pluginId)
        storage.ensureDir(dir)
        val target = blobFile(pluginId, packageSha256, containerKind)
        if (isBlobIntact(pluginId, packageSha256, containerKind, expectedSize = rawBytes.size)) {
            return target
        }
        storage.writeAtomic(target, rawBytes, packageSha256)
        return target
    }

    fun readAndVerifyBlobPackage(
        pluginId: FilePluginId,
        expectedEngineId: FileEngineId,
        entry: PersistedVersionEntry
    ): LoadedPackageWithRawBytes {
        val file = blobFile(pluginId, entry.packageSha256, entry.containerKind)
        val maxBytes = maxBytesForKind(entry.containerKind)
        // Strictly separate storage read errors from in-memory content/authorization checks.
        val rawBytes = try {
            storage.readBytes(file, maxBytes)
        } catch (e: BlobMissingException) {
            throw e
        } catch (e: ConfirmedCorruptionException) {
            throw e
        } catch (e: TransientReadException) {
            throw e
        } catch (t: Throwable) {
            throw TransientReadException("读取插件包 '${file.name}' 暂时失败", t)
        }
        val actualPkgSha = FileTtsIdentity.sha256Hex(rawBytes)
        if (actualPkgSha != entry.packageSha256) {
            throw ConfirmedCorruptionException("插件包副本 SHA-256 校验失败：'${file.name}'")
        }
        val syntheticName = if (entry.containerKind == PackageContainerKind.SINGLE_JSON) {
            FileTtsPackageLoader.ROOT_MANIFEST_NAME
        } else {
            "plugin.ltp"
        }
        val loaded = try {
            ByteArrayInputStream(rawBytes).use { input ->
                loader.loadFromStreamWithRawBytes(pluginId.source, syntheticName, input)
            }
        } catch (e: FileTtsPluginException) {
            throw ConfirmedCorruptionException("插件包副本解析校验失败：'${file.name}'", e)
        }
        if (loaded.packageSha256 != entry.packageSha256) {
            throw ConfirmedCorruptionException("插件包加载摘要与索引不一致：'$pluginId'")
        }
        if (loaded.loaded.containerKind != entry.containerKind) {
            throw ConfirmedCorruptionException("插件包容器类型与索引不一致：'$pluginId'")
        }
        if (loaded.loaded.pluginId != pluginId) {
            throw ConfirmedCorruptionException("插件包 pluginId 与索引不一致：'$pluginId'")
        }
        if (loaded.loaded.engineId != expectedEngineId) {
            throw ConfirmedCorruptionException("插件包 engineId 与索引不一致：'$expectedEngineId'")
        }
        if (loaded.loaded.contentSha256 != entry.contentSha256) {
            throw ConfirmedCorruptionException("插件包内容摘要与索引不一致：'$pluginId'")
        }
        if (loaded.loaded.manifest.version != entry.version) {
            throw ConfirmedCorruptionException("插件包版本号与索引不一致：'$pluginId'")
        }
        return loaded
    }

    private fun isEmptyZeroBaseline(index: PersistedIndex): Boolean =
        index.commitEpoch == 0L &&
            index.globalGeneration == 0L &&
            index.globalConfigRevision == 0L &&
            index.globalIdentityMutationSeq == 0L &&
            index.identityMutationSeq.isEmpty() &&
            index.plugins.isEmpty()

    private fun writeEmptyZeroBaselineAndVerify() {
        val emptyArtifacts = serializeCommitArtifacts(EMPTY_ZERO_BASELINE)
        storage.writeAtomic(indexFile, emptyArtifacts.indexBytes, emptyArtifacts.indexFileSha256)
        storage.writeAtomic(mirrorIndexFile, emptyArtifacts.indexBytes, emptyArtifacts.indexFileSha256)
        storage.writeAtomic(ledgerFile, emptyArtifacts.ledgerBytes, emptyArtifacts.ledgerFileSha256)
        val verified = readLedgerOutcome(ledgerFile)
        if (verified !is ReadFileOutcome.Present ||
            verified.value.commitEpoch != 0L ||
            verified.value.plugins.isNotEmpty() ||
            verified.value.indexPayloadSha256 != emptyArtifacts.indexPayloadSha256
        ) {
            throw TransientReadException("空基线提交账本校验未通过，拒绝开始首次用户提交")
        }
    }

    /**
     * Protects committed state BEFORE any subsequent write overwrites `index.mirror.json`:
     * - Brand-new empty directory (or interrupted epoch-0 empty baseline initialization):
     *   persists and verifies an empty epoch-0 baseline via `writeAtomic` before allowing the
     *   first real user commit. Never treats arbitrary non-empty/contradictory orphans as empty.
     * - Missing or corrupt ledger with identical valid primary & mirror: rebuilds and re-verifies
     *   `commit-ledger.json` before returning; throws on any failure without touching replicas.
     * - Present valid ledger: verifies `index.json` matches it, repairing from ledger-verified
     *   `index.mirror.json` if needed; throws on failure so the sole committed mirror stays intact.
     */
    fun ensureCommittedStateProtectedBeforeWrite() {
        val ledgerOutcome = readLedgerOutcome(ledgerFile)
        val primaryOutcome = readIndexOutcome(indexFile)
        val mirrorOutcome = readIndexOutcome(mirrorIndexFile)

        when (ledgerOutcome) {
            is ReadFileOutcome.Missing -> {
                if (primaryOutcome is ReadFileOutcome.TransientFailure) {
                    throw TransientReadException("主索引暂时不可读且提交账本缺失，拒绝覆盖已有副本", primaryOutcome.error)
                }
                if (mirrorOutcome is ReadFileOutcome.TransientFailure) {
                    throw TransientReadException("备份索引暂时不可读且提交账本缺失，拒绝覆盖已有副本", mirrorOutcome.error)
                }
                val primary = (primaryOutcome as? ReadFileOutcome.Present)?.value
                val mirror = (mirrorOutcome as? ReadFileOutcome.Present)?.value
                val isUnfinishedEmptyInit =
                    (primaryOutcome is ReadFileOutcome.Missing && mirrorOutcome is ReadFileOutcome.Missing) ||
                        (primary != null && isEmptyZeroBaseline(primary.index) && mirrorOutcome is ReadFileOutcome.Missing) ||
                        (primaryOutcome is ReadFileOutcome.Missing && mirror != null && isEmptyZeroBaseline(mirror.index))
                if (isUnfinishedEmptyInit) {
                    writeEmptyZeroBaselineAndVerify()
                    return
                }
                if (primary != null && mirror != null &&
                    primary.index.commitEpoch == mirror.index.commitEpoch &&
                    primary.payloadSha256 == mirror.payloadSha256
                ) {
                    val rebuilt = serializeCommitArtifacts(primary.index)
                    repairLedgerOnly(rebuilt)
                    val verified = readLedgerOutcome(ledgerFile)
                    if (verified !is ReadFileOutcome.Present || !matchesLedger(primary, verified.value)) {
                        throw TransientReadException("提交账本重建后校验未通过，拒绝覆盖一致双副本")
                    }
                    return
                }
                throw ConfirmedCorruptionException("提交账本缺失且主备索引不一致，拒绝覆盖已有状态")
            }
            is ReadFileOutcome.TransientFailure -> {
                throw TransientReadException("提交账本暂时不可读，拒绝写入", ledgerOutcome.error)
            }
            is ReadFileOutcome.Corrupt -> {
                if (primaryOutcome is ReadFileOutcome.TransientFailure) {
                    throw TransientReadException("主索引暂时不可读且提交账本损坏，拒绝覆盖已有副本", primaryOutcome.error)
                }
                if (mirrorOutcome is ReadFileOutcome.TransientFailure) {
                    throw TransientReadException("备份索引暂时不可读且提交账本损坏，拒绝覆盖已有副本", mirrorOutcome.error)
                }
                val primary = (primaryOutcome as? ReadFileOutcome.Present)?.value
                val mirror = (mirrorOutcome as? ReadFileOutcome.Present)?.value
                if (primary != null && mirror != null &&
                    primary.index.commitEpoch == mirror.index.commitEpoch &&
                    primary.payloadSha256 == mirror.payloadSha256
                ) {
                    val rebuilt = serializeCommitArtifacts(primary.index)
                    repairLedgerOnly(rebuilt)
                    val verified = readLedgerOutcome(ledgerFile)
                    if (verified !is ReadFileOutcome.Present || !matchesLedger(primary, verified.value)) {
                        throw TransientReadException("提交账本重建后校验未通过，拒绝覆盖一致双副本")
                    }
                    return
                }
                throw ConfirmedCorruptionException("提交账本已损坏且主备索引不一致，拒绝覆盖已提交副本", ledgerOutcome.error)
            }
            is ReadFileOutcome.Present -> {
                val ledger = ledgerOutcome.value
                if (primaryOutcome is ReadFileOutcome.Present && matchesLedger(primaryOutcome.value, ledger)) {
                    return
                }
                val mirrorBytes = try {
                    storage.readBytes(mirrorIndexFile, MAX_INDEX_BYTES)
                } catch (t: Throwable) {
                    throw TransientReadException("主索引未同步且无法读取已提交镜像副本，拒绝覆盖唯一已提交副本", t)
                }
                val parsedMirror = try {
                    parseIndexBytes(mirrorBytes, mirrorIndexFile.name)
                } catch (e: FileTtsPluginException) {
                    throw ConfirmedCorruptionException("主备索引与已提交账本不一致，拒绝覆盖唯一已提交副本", e)
                }
                if (!matchesLedger(parsedMirror, ledger)) {
                    throw ConfirmedCorruptionException("主备索引均与已提交账本不一致，拒绝覆盖唯一已提交副本")
                }
                storage.writeAtomic(indexFile, mirrorBytes, FileTtsIdentity.sha256Hex(mirrorBytes))
            }
        }
    }

    fun loadAndVerifyCommittedState(): LoadedCommittedState {
        val ledgerOutcome = readLedgerOutcome(ledgerFile)
        val primaryOutcome = readIndexOutcome(indexFile)
        val mirrorOutcome = readIndexOutcome(mirrorIndexFile)

        if (ledgerOutcome is ReadFileOutcome.Missing &&
            primaryOutcome is ReadFileOutcome.Missing &&
            mirrorOutcome is ReadFileOutcome.Missing
        ) {
            return LoadedCommittedState(
                index = PersistedIndex(0L, 0L, 0L, 0L, emptyMap(), emptyList()),
                existed = false,
                needsPrimaryRepair = false,
                needsMirrorRepair = false,
                needsLedgerRepair = false,
                requiresIsolationCommit = false,
                recoveryMessages = emptyList()
            )
        }

        if (ledgerOutcome is ReadFileOutcome.TransientFailure) {
            throw TransientReadException("提交账本暂时不可读，已中止打开并保留现有状态", ledgerOutcome.error)
        }

        if (ledgerOutcome is ReadFileOutcome.Present) {
            val ledger = ledgerOutcome.value
            val primaryOk = primaryOutcome is ReadFileOutcome.Present && matchesLedger(primaryOutcome.value, ledger)
            val mirrorOk = mirrorOutcome is ReadFileOutcome.Present && matchesLedger(mirrorOutcome.value, ledger)
            if (primaryOk) {
                val repairMirror = mirrorOutcome !is ReadFileOutcome.TransientFailure && !mirrorOk
                return LoadedCommittedState(
                    index = primaryOutcome.value.index,
                    existed = true,
                    needsPrimaryRepair = false,
                    needsMirrorRepair = repairMirror,
                    needsLedgerRepair = false,
                    requiresIsolationCommit = false,
                    recoveryMessages = if (repairMirror) listOf("备份索引缺失或过期，已按主索引与提交账本重建") else emptyList()
                )
            }
            if (mirrorOk) {
                if (primaryOutcome is ReadFileOutcome.TransientFailure) {
                    throw TransientReadException("主索引暂时不可读，已中止打开并保留现有状态", primaryOutcome.error)
                }
                return LoadedCommittedState(
                    index = mirrorOutcome.value.index,
                    existed = true,
                    needsPrimaryRepair = true,
                    needsMirrorRepair = false,
                    needsLedgerRepair = false,
                    requiresIsolationCommit = false,
                    recoveryMessages = listOf("主索引损坏或过期，已按提交账本从 index.mirror.json 精确恢复 epoch=${ledger.commitEpoch}")
                )
            }
            if (primaryOutcome is ReadFileOutcome.TransientFailure) {
                throw TransientReadException("主索引暂时不可读，已中止打开并保留现有状态", primaryOutcome.error)
            }
            if (mirrorOutcome is ReadFileOutcome.TransientFailure) {
                throw TransientReadException("备份索引暂时不可读，已中止打开并保留现有状态", mirrorOutcome.error)
            }
            val isolatedPlugins = ledger.plugins.map { summary ->
                PersistedPluginEntry(
                    pluginId = summary.pluginId,
                    engineId = summary.engineId,
                    status = FileTtsPluginRecordStatus.CORRUPTED_DISABLED,
                    disabledReason = "主备索引均与提交账本不匹配，已安全隔离禁用",
                    current = summary.current,
                    previous = null,
                    securityGrant = summary.securityGrant,
                    retiredConfigKeys = emptySet(),
                    nonSecretConfig = emptyMap(),
                    configRevision = summary.configRevision,
                    authInstanceId = summary.authInstanceId,
                    secretSlotRef = null,
                    configFieldTypes = null,
                    manuallyDisabled = summary.manuallyDisabled,
                    manualDisableReason = summary.manualDisableReason
                )
            }
            val isolatedIndex = PersistedIndex(
                commitEpoch = ledger.commitEpoch + 1L,
                globalGeneration = ledger.highWaterGeneration,
                globalConfigRevision = ledger.highWaterConfigRevision,
                globalIdentityMutationSeq = ledger.highWaterIdentityMutationSeq,
                identityMutationSeq = ledger.identityMutationSeq,
                plugins = isolatedPlugins
            )
            return LoadedCommittedState(
                index = isolatedIndex,
                existed = true,
                needsPrimaryRepair = true,
                needsMirrorRepair = true,
                needsLedgerRepair = true,
                requiresIsolationCommit = true,
                recoveryMessages = listOf("主备索引与提交账本不一致，已保留高水位并隔离全部插件为 CORRUPTED_DISABLED")
            )
        }

        // Ledger missing or corrupt: refuse to judge if either replica suffered a transient read fault.
        if (primaryOutcome is ReadFileOutcome.TransientFailure) {
            throw TransientReadException("主索引暂时不可读且提交账本缺失或损坏，已中止打开", primaryOutcome.error)
        }
        if (mirrorOutcome is ReadFileOutcome.TransientFailure) {
            throw TransientReadException("备份索引暂时不可读且提交账本缺失或损坏，已中止打开", mirrorOutcome.error)
        }

        val parsedPrimary = (primaryOutcome as? ReadFileOutcome.Present)?.value
        val parsedMirror = (mirrorOutcome as? ReadFileOutcome.Present)?.value

        if (ledgerOutcome is ReadFileOutcome.Missing && (
                (parsedPrimary != null && isEmptyZeroBaseline(parsedPrimary.index) && mirrorOutcome is ReadFileOutcome.Missing) ||
                    (primaryOutcome is ReadFileOutcome.Missing && parsedMirror != null && isEmptyZeroBaseline(parsedMirror.index))
                )
        ) {
            return LoadedCommittedState(
                index = EMPTY_ZERO_BASELINE,
                existed = true,
                needsPrimaryRepair = primaryOutcome is ReadFileOutcome.Missing,
                needsMirrorRepair = mirrorOutcome is ReadFileOutcome.Missing,
                needsLedgerRepair = true,
                requiresIsolationCommit = false,
                recoveryMessages = listOf("检测到未完成的空基线初始化，已恢复空状态")
            )
        }

        if (parsedPrimary != null && parsedMirror != null &&
            parsedPrimary.index.commitEpoch == parsedMirror.index.commitEpoch &&
            parsedPrimary.payloadSha256 == parsedMirror.payloadSha256
        ) {
            return LoadedCommittedState(
                index = parsedPrimary.index,
                existed = true,
                needsPrimaryRepair = false,
                needsMirrorRepair = false,
                needsLedgerRepair = true,
                requiresIsolationCommit = false,
                recoveryMessages = listOf("提交账本缺失或损坏，主备索引一致（epoch=${parsedPrimary.index.commitEpoch}），已重建提交账本")
            )
        }

        val readable = listOfNotNull(parsedPrimary, parsedMirror)
        if (readable.isNotEmpty()) {
            val highest = readable.maxBy { it.index.commitEpoch }
            val maxEpoch = readable.maxOf { it.index.commitEpoch }
            val maxGen = readable.maxOf { it.index.globalGeneration }
            val maxCfg = readable.maxOf { it.index.globalConfigRevision }
            val maxIdSeq = readable.maxOf { it.index.globalIdentityMutationSeq }
            val mergedSeq = LinkedHashMap<FilePluginId, Long>()
            for (rep in readable) {
                for ((pid, seq) in rep.index.identityMutationSeq) {
                    mergedSeq[pid] = maxOf(mergedSeq[pid] ?: 0L, seq)
                }
            }
            val isolatedPlugins = highest.index.plugins.map { entry ->
                entry.copy(
                    status = FileTtsPluginRecordStatus.CORRUPTED_DISABLED,
                    disabledReason = "提交账本与另一索引副本受损或不一致，无法确认最新授权/禁用状态，已安全禁用",
                    previous = null,
                    secretSlotRef = null,
                    manuallyDisabled = true,
                    manualDisableReason = entry.manualDisableReason ?: "恢复期间无法确认原启用意愿，需显式启用"
                )
            }
            return LoadedCommittedState(
                index = PersistedIndex(
                    commitEpoch = maxEpoch + 1L,
                    globalGeneration = maxGen,
                    globalConfigRevision = maxCfg,
                    globalIdentityMutationSeq = maxIdSeq,
                    identityMutationSeq = mergedSeq,
                    plugins = isolatedPlugins
                ),
                existed = true,
                needsPrimaryRepair = true,
                needsMirrorRepair = true,
                needsLedgerRepair = true,
                requiresIsolationCommit = true,
                recoveryMessages = listOf("提交账本损坏且无主备一致仲裁，已保留最高水位并安全隔离全部插件为 CORRUPTED_DISABLED")
            )
        }

        throw ConfirmedCorruptionException("主索引、备份索引与提交账本均已损坏，拒绝启动")
    }

    fun serializeCommitArtifacts(index: PersistedIndex): CommitArtifacts {
        val indexPayloadJson = serializeIndexPayloadCanonical(index)
        val indexPayloadSha = FileTtsIdentity.sha256Hex(indexPayloadJson.toByteArray(Charsets.UTF_8))
        val indexEnvelope = serializeEnvelope(INDEX_FORMAT_VERSION, indexPayloadSha, indexPayloadJson)
        val indexBytes = indexEnvelope.toByteArray(Charsets.UTF_8)
        if (indexBytes.size > MAX_INDEX_BYTES) {
            throw FileTtsPluginException("索引文件大小 (${indexBytes.size} bytes) 超过上限 ($MAX_INDEX_BYTES bytes)")
        }

        val ledger = PersistedCommitLedger(
            commitEpoch = index.commitEpoch,
            indexPayloadSha256 = indexPayloadSha,
            highWaterGeneration = index.globalGeneration,
            highWaterConfigRevision = index.globalConfigRevision,
            highWaterIdentityMutationSeq = index.globalIdentityMutationSeq,
            identityMutationSeq = index.identityMutationSeq,
            plugins = index.plugins.map { entry ->
                PersistedLedgerPluginSummary(
                    pluginId = entry.pluginId,
                    engineId = entry.engineId,
                    status = entry.status,
                    disabledReason = entry.disabledReason,
                    current = entry.current,
                    configRevision = entry.configRevision,
                    authInstanceId = entry.authInstanceId,
                    secretSlotRef = entry.secretSlotRef,
                    securityGrant = entry.securityGrant,
                    manuallyDisabled = entry.manuallyDisabled,
                    manualDisableReason = entry.manualDisableReason
                )
            }
        )
        val ledgerPayloadJson = serializeLedgerPayloadCanonical(ledger)
        val ledgerPayloadSha = FileTtsIdentity.sha256Hex(ledgerPayloadJson.toByteArray(Charsets.UTF_8))
        val ledgerEnvelope = serializeEnvelope(LEDGER_FORMAT_VERSION, ledgerPayloadSha, ledgerPayloadJson)
        val ledgerBytes = ledgerEnvelope.toByteArray(Charsets.UTF_8)
        if (ledgerBytes.size > MAX_INDEX_BYTES) {
            throw FileTtsPluginException("提交账本大小 (${ledgerBytes.size} bytes) 超过上限 ($MAX_INDEX_BYTES bytes)")
        }

        return CommitArtifacts(
            indexBytes = indexBytes,
            indexFileSha256 = FileTtsIdentity.sha256Hex(indexBytes),
            ledgerBytes = ledgerBytes,
            ledgerFileSha256 = FileTtsIdentity.sha256Hex(ledgerBytes),
            indexPayloadSha256 = indexPayloadSha
        )
    }

    fun commitArtifacts(artifacts: CommitArtifacts) {
        storage.commitIndexAtomic(
            indexFile = indexFile,
            mirrorFile = mirrorIndexFile,
            ledgerFile = ledgerFile,
            indexBytes = artifacts.indexBytes,
            indexSha256 = artifacts.indexFileSha256,
            ledgerBytes = artifacts.ledgerBytes,
            ledgerSha256 = artifacts.ledgerFileSha256
        )
    }

    fun repairPrimaryOnly(artifacts: CommitArtifacts) {
        storage.writeAtomic(indexFile, artifacts.indexBytes, artifacts.indexFileSha256)
    }

    fun repairMirrorOnly(artifacts: CommitArtifacts) {
        storage.writeAtomic(mirrorIndexFile, artifacts.indexBytes, artifacts.indexFileSha256)
    }

    fun repairLedgerOnly(artifacts: CommitArtifacts) {
        storage.writeAtomic(ledgerFile, artifacts.ledgerBytes, artifacts.ledgerFileSha256)
    }

    fun cleanupRootTempAndStaging() {
        for (file in storage.listFiles(rootDir)) {
            if (file.isFile && file.name.endsWith(".tmp")) {
                runCatching { storage.deleteIfExists(file) }
            }
        }
        for (file in storage.listFiles(stagingDir)) {
            if (file.isFile) {
                runCatching { storage.deleteIfExists(file) }
            } else if (file.isDirectory) {
                runCatching { storage.deleteDirRecursively(file) }
            }
        }
    }

    fun prunePluginBlobs(
        pluginId: FilePluginId,
        keepCurrent: PersistedVersionEntry?,
        keepPrevious: PersistedVersionEntry?,
        onFailure: ((File, Throwable) -> Unit)? = null
    ) {
        val dir = pluginBlobDir(pluginId)
        if (!dir.exists()) return
        val keepNames = HashSet<String>()
        if (keepCurrent != null) {
            keepNames.add(blobFile(pluginId, keepCurrent.packageSha256, keepCurrent.containerKind).name)
        }
        if (keepPrevious != null) {
            keepNames.add(blobFile(pluginId, keepPrevious.packageSha256, keepPrevious.containerKind).name)
        }
        for (child in storage.listFiles(dir)) {
            if (child.isFile) {
                if (child.name !in keepNames) {
                    try {
                        storage.deleteIfExists(child)
                    } catch (t: Throwable) {
                        onFailure?.invoke(child, t)
                    }
                }
            } else {
                try {
                    storage.deleteDirRecursively(child)
                } catch (t: Throwable) {
                    onFailure?.invoke(child, t)
                }
            }
        }
        if (keepNames.isEmpty()) {
            runCatching {
                if (storage.listFiles(dir).isEmpty()) {
                    storage.deleteDirRecursively(dir)
                }
            }
        }
    }

    fun pruneAllOrphanBlobs(
        plugins: Collection<PersistedPluginEntry>,
        onError: ((String, Throwable) -> Unit)? = null,
        onPluginScanFailure: ((FilePluginId, Throwable) -> Unit)? = null
    ) {
        val topEntries = try {
            storage.listFiles(blobsDir)
        } catch (t: Throwable) {
            onError?.invoke("启动遍历包根目录失败", t)
            return
        }
        val validDirs = plugins.associateBy { pluginBlobDirName(it.pluginId) }
        for (entry in topEntries) {
            if (!entry.isDirectory) {
                runCatching { storage.deleteIfExists(entry) }
                continue
            }
            val plugin = validDirs[entry.name]
            if (plugin == null) {
                runCatching { storage.deleteDirRecursively(entry) }
                    .onFailure { onError?.invoke("清理孤儿包目录失败", it) }
            } else {
                try {
                    prunePluginBlobs(plugin.pluginId, plugin.current, plugin.previous) { file, err ->
                        onError?.invoke("清理旧包副本失败：${file.name}", err)
                    }
                } catch (t: Throwable) {
                    if (onPluginScanFailure != null) {
                        onPluginScanFailure.invoke(plugin.pluginId, t)
                    } else {
                        onError?.invoke("遍历插件包目录失败", t)
                    }
                }
            }
        }
    }

    fun deletePluginBlobDir(pluginId: FilePluginId) {
        storage.deleteDirRecursively(pluginBlobDir(pluginId))
    }

    fun computeTotalDiskBytes(): Long = computeDirBytes(rootDir)

    private fun computeDirBytes(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var total = 0L
        for (child in storage.listFiles(dir)) {
            total += if (child.isDirectory) computeDirBytes(child) else child.length()
        }
        return total
    }

    private fun matchesLedger(parsed: ParsedIndexEnvelope, ledger: PersistedCommitLedger): Boolean =
        parsed.index.commitEpoch == ledger.commitEpoch && parsed.payloadSha256 == ledger.indexPayloadSha256

    private fun readIndexOutcome(file: File): ReadFileOutcome<ParsedIndexEnvelope> {
        val rawBytes = try {
            storage.readBytes(file, MAX_INDEX_BYTES)
        } catch (e: BlobMissingException) {
            return ReadFileOutcome.Missing
        } catch (e: ConfirmedCorruptionException) {
            return ReadFileOutcome.Corrupt(e)
        } catch (t: Throwable) {
            return ReadFileOutcome.TransientFailure(t)
        }
        return try {
            ReadFileOutcome.Present(parseIndexBytes(rawBytes, file.name))
        } catch (e: FileTtsPluginException) {
            ReadFileOutcome.Corrupt(e)
        }
    }

    private fun readLedgerOutcome(file: File): ReadFileOutcome<PersistedCommitLedger> {
        val rawBytes = try {
            storage.readBytes(file, MAX_INDEX_BYTES)
        } catch (e: BlobMissingException) {
            return ReadFileOutcome.Missing
        } catch (e: ConfirmedCorruptionException) {
            return ReadFileOutcome.Corrupt(e)
        } catch (t: Throwable) {
            return ReadFileOutcome.TransientFailure(t)
        }
        return try {
            ReadFileOutcome.Present(parseLedgerBytes(rawBytes, file.name))
        } catch (e: FileTtsPluginException) {
            ReadFileOutcome.Corrupt(e)
        }
    }

    private fun parseIndexBytes(rawBytes: ByteArray, fileName: String): ParsedIndexEnvelope {
        val (version, expectedSha, payloadObj) = parseEnvelopeBytes(rawBytes, fileName)
        if (version != INDEX_FORMAT_VERSION.toLong()) {
            throw ConfirmedCorruptionException("不支持的索引格式版本：$version")
        }
        val canonicalPayload = canonicalizeJson(payloadObj)
        val actualSha = FileTtsIdentity.sha256Hex(canonicalPayload.toByteArray(Charsets.UTF_8))
        if (actualSha != expectedSha) {
            throw ConfirmedCorruptionException("索引文件 '$fileName' 完整性校验失败（SHA-256 不匹配）")
        }
        return ParsedIndexEnvelope(parseIndexPayload(payloadObj), actualSha)
    }

    private fun parseLedgerBytes(rawBytes: ByteArray, fileName: String): PersistedCommitLedger {
        val (version, expectedSha, payloadObj) = parseEnvelopeBytes(rawBytes, fileName)
        if (version != LEDGER_FORMAT_VERSION.toLong()) {
            throw ConfirmedCorruptionException("不支持的提交账本版本：$version")
        }
        val canonicalPayload = canonicalizeJson(payloadObj)
        val actualSha = FileTtsIdentity.sha256Hex(canonicalPayload.toByteArray(Charsets.UTF_8))
        if (actualSha != expectedSha) {
            throw ConfirmedCorruptionException("提交账本 '$fileName' 完整性校验失败（SHA-256 不匹配）")
        }
        return parseLedgerPayload(payloadObj)
    }

    private fun parseEnvelopeBytes(rawBytes: ByteArray, fileName: String): EnvelopeParts {
        if (rawBytes.isEmpty()) {
            throw ConfirmedCorruptionException("文件 '$fileName' 为空")
        }
        val root = StrictJsonParser.parse(rawBytes.toString(Charsets.UTF_8)) as? StrictJsonValue.ObjectValue
            ?: throw ConfirmedCorruptionException("文件 '$fileName' 根节点必须为对象")
        if (root.entries.keys != ENVELOPE_KEYS) {
            throw ConfirmedCorruptionException("文件 '$fileName' 信封字段非法")
        }
        val version = requireLong(root.entries["v"], "v")
        val sha = requireString(root.entries["s"], "s")
        if (!SHA256_REGEX.matches(sha)) {
            throw ConfirmedCorruptionException("文件 '$fileName' SHA-256 格式非法")
        }
        val payload = root.entries["p"] as? StrictJsonValue.ObjectValue
            ?: throw ConfirmedCorruptionException("文件 '$fileName' payload 必须为对象")
        return EnvelopeParts(version, sha, payload)
    }

    private fun parseIndexPayload(obj: StrictJsonValue.ObjectValue): PersistedIndex {
        val expectedKeys = setOf("ep", "gg", "gc", "gi", "im", "pl")
        if (obj.entries.keys != expectedKeys) {
            throw FileTtsPluginException("索引 payload 字段非法")
        }
        val epoch = requireLong(obj.entries["ep"], "ep")
        val globalGen = requireLong(obj.entries["gg"], "gg")
        val globalCfg = requireLong(obj.entries["gc"], "gc")
        val globalIdSeq = requireLong(obj.entries["gi"], "gi")
        if (epoch < 0L || globalGen < 0L || globalCfg < 0L || globalIdSeq < 0L) {
            throw FileTtsPluginException("索引高水位不能为负")
        }
        val identitySeq = parseIdentitySeqMap(obj.entries["im"], globalIdSeq)
        val items = (obj.entries["pl"] as? StrictJsonValue.ArrayValue)?.items
            ?: throw FileTtsPluginException("索引 pl 必须为数组")

        val seenPlugins = HashSet<FilePluginId>()
        val seenEngines = HashSet<String>()
        val parsed = ArrayList<PersistedPluginEntry>(items.size)
        for (item in items) {
            val entryObj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("索引插件条目必须为对象")
            val entry = parsePluginEntry(entryObj, globalGen, globalCfg)
            if (!seenPlugins.add(entry.pluginId)) {
                throw FileTtsPluginException("索引存在重复 pluginId：'${entry.pluginId}'")
            }
            if (!seenEngines.add(entry.engineId.canonicalEngineCode)) {
                throw FileTtsPluginException("索引存在重复 engineId：'${entry.engineId}'")
            }
            parsed.add(entry)
        }
        return PersistedIndex(epoch, globalGen, globalCfg, globalIdSeq, identitySeq, parsed)
    }

    private fun parseLedgerPayload(obj: StrictJsonValue.ObjectValue): PersistedCommitLedger {
        val expectedKeys = setOf("ep", "ix", "hg", "hc", "hi", "im", "pl")
        if (obj.entries.keys != expectedKeys) {
            throw FileTtsPluginException("提交账本 payload 字段非法")
        }
        val epoch = requireLong(obj.entries["ep"], "ep")
        val indexSha = requireString(obj.entries["ix"], "ix")
        if (!SHA256_REGEX.matches(indexSha)) {
            throw FileTtsPluginException("提交账本 ix SHA-256 格式非法")
        }
        val hg = requireLong(obj.entries["hg"], "hg")
        val hc = requireLong(obj.entries["hc"], "hc")
        val hi = requireLong(obj.entries["hi"], "hi")
        if (epoch < 0L || hg < 0L || hc < 0L || hi < 0L) {
            throw FileTtsPluginException("提交账本高水位不能为负")
        }
        val identitySeq = parseIdentitySeqMap(obj.entries["im"], hi)
        val items = (obj.entries["pl"] as? StrictJsonValue.ArrayValue)?.items
            ?: throw FileTtsPluginException("提交账本 pl 必须为数组")

        val seenPlugins = HashSet<FilePluginId>()
        val seenEngines = HashSet<String>()
        val summaries = ArrayList<PersistedLedgerPluginSummary>(items.size)
        for (item in items) {
            val o = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("提交账本条目必须为对象")
            val pluginId = parsePluginIdString(requireString(o.entries["id"], "id"))
            val engineId = FileEngineId(pluginId, requireString(o.entries["e"], "e"))
            if (!seenPlugins.add(pluginId)) {
                throw FileTtsPluginException("提交账本存在重复 pluginId：'$pluginId'")
            }
            if (!seenEngines.add(engineId.canonicalEngineCode)) {
                throw FileTtsPluginException("提交账本存在重复 engineId：'$engineId'")
            }
            val status = parseStatus(requireString(o.entries["st"], "st"))
            val disabledReason = requireNullableString(o.entries["dr"], "dr")
            val current = parseVersionEntry(
                o.entries["cu"] as? StrictJsonValue.ObjectValue
                    ?: throw FileTtsPluginException("提交账本 cu 必须为对象"),
                hg,
                "cu"
            )
            val cfgRev = requireLong(o.entries["cr"], "cr")
            if (cfgRev < 0L || cfgRev > hc) {
                throw FileTtsPluginException("提交账本 cr 越界：$cfgRev")
            }
            val authId = requireString(o.entries["a"], "a")
            val slotRef = requireNullableString(o.entries["sr"], "sr")
            val grant = parseSecurityGrant(
                o.entries["sg"] as? StrictJsonValue.ObjectValue
                    ?: throw FileTtsPluginException("提交账本 sg 必须为对象")
            )
            val manuallyDisabled = requireBoolean(o.entries["md"], "md")
            val manualDisableReason = requireNullableString(o.entries["mr"], "mr")
            summaries.add(
                PersistedLedgerPluginSummary(
                    pluginId,
                    engineId,
                    status,
                    disabledReason,
                    current,
                    cfgRev,
                    authId,
                    slotRef,
                    grant,
                    manuallyDisabled,
                    manualDisableReason
                )
            )
        }
        return PersistedCommitLedger(epoch, indexSha, hg, hc, hi, identitySeq, summaries)
    }

    private fun parsePluginEntry(
        obj: StrictJsonValue.ObjectValue,
        globalGen: Long,
        globalCfg: Long
    ): PersistedPluginEntry {
        val pluginId = parsePluginIdString(requireString(obj.entries["id"], "id"))
        val engineId = FileEngineId(pluginId, requireString(obj.entries["e"], "e"))
        val status = parseStatus(requireString(obj.entries["st"], "st"))
        val disabledReason = requireNullableString(obj.entries["dr"], "dr")
        val current = parseVersionEntry(
            obj.entries["cu"] as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("索引 cu 字段必须为对象"),
            globalGen,
            "cu"
        )
        val previous = when (val v = obj.entries["pr"]) {
            null, is StrictJsonValue.NullValue -> null
            is StrictJsonValue.ObjectValue -> parseVersionEntry(v, globalGen, "pr")
            else -> throw FileTtsPluginException("索引 pr 字段类型非法")
        }
        val grant = parseSecurityGrant(
            obj.entries["sg"] as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("索引 sg 字段必须为对象")
        )
        val retiredArr = (obj.entries["rk"] as? StrictJsonValue.ArrayValue)?.items
            ?: throw FileTtsPluginException("索引 rk 必须为数组")
        val retiredKeys = LinkedHashSet<String>()
        for (k in retiredArr) {
            retiredKeys.add(requireString(k, "rk[]"))
        }
        val cfgObj = obj.entries["ns"] as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("索引 ns 必须为对象")
        val nonSecretConfig = LinkedHashMap<String, String>()
        for ((k, v) in cfgObj.entries) {
            if (k in grant.secretKeys) {
                throw FileTtsPluginException("索引 ns 非法包含凭据键：'$k'")
            }
            nonSecretConfig[k] = requireString(v, "ns.$k")
        }
        val configRev = requireLong(obj.entries["cr"], "cr")
        if (configRev < 0L || configRev > globalCfg) {
            throw FileTtsPluginException("索引 cr 越界：$configRev")
        }
        val authId = requireString(obj.entries["a"], "a")
        val slotRef = requireNullableString(obj.entries["sr"], "sr")
        val fieldTypes = when (val ft = obj.entries["ft"]) {
            null, is StrictJsonValue.NullValue -> null
            is StrictJsonValue.ObjectValue -> {
                val map = LinkedHashMap<String, TtsConfigInputType>(ft.entries.size)
                for ((k, v) in ft.entries) {
                    val tName = requireString(v, "ft.$k")
                    val type = runCatching { TtsConfigInputType.valueOf(tName) }.getOrNull()
                        ?: throw FileTtsPluginException("索引 ft.$k 非法类型：'$tName'")
                    map[k] = type
                }
                map
            }
            else -> throw FileTtsPluginException("索引 ft 字段类型非法")
        }
        val manuallyDisabled = requireBoolean(obj.entries["md"], "md")
        val manualDisableReason = requireNullableString(obj.entries["mr"], "mr")
        return PersistedPluginEntry(
            pluginId = pluginId,
            engineId = engineId,
            status = status,
            disabledReason = disabledReason,
            current = current,
            previous = previous,
            securityGrant = grant,
            retiredConfigKeys = retiredKeys,
            nonSecretConfig = nonSecretConfig,
            configRevision = configRev,
            authInstanceId = authId,
            secretSlotRef = slotRef,
            configFieldTypes = fieldTypes,
            manuallyDisabled = manuallyDisabled,
            manualDisableReason = manualDisableReason
        )
    }

    private fun parseVersionEntry(
        obj: StrictJsonValue.ObjectValue,
        globalGen: Long,
        label: String
    ): PersistedVersionEntry {
        val kindRaw = requireString(obj.entries["k"], "$label.k")
        val kind = runCatching { PackageContainerKind.valueOf(kindRaw) }.getOrNull()
            ?: throw FileTtsPluginException("索引 $label.k 非法：'$kindRaw'")
        val packageSha = requireString(obj.entries["ps"], "$label.ps")
        val contentSha = requireString(obj.entries["cs"], "$label.cs")
        if (!SHA256_REGEX.matches(packageSha) || !SHA256_REGEX.matches(contentSha)) {
            throw FileTtsPluginException("索引 $label SHA-256 格式非法")
        }
        val version = requireString(obj.entries["ver"], "$label.ver")
        if (version.isBlank()) {
            throw FileTtsPluginException("索引 $label.ver 不能为空")
        }
        val gen = requireLong(obj.entries["g"], "$label.g")
        if (gen <= 0L || gen > globalGen) {
            throw FileTtsPluginException("索引 $label.g 越界：$gen")
        }
        return PersistedVersionEntry(kind, packageSha, contentSha, version, gen)
    }

    private fun parseSecurityGrant(obj: StrictJsonValue.ObjectValue): FileTtsSecurityGrant {
        val target = parseOrigin(
            obj.entries["t"] as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("索引 sg.t 必须为对象"),
            "sg.t"
        )
        val allowedArr = (obj.entries["a"] as? StrictJsonValue.ArrayValue)?.items
            ?: throw FileTtsPluginException("索引 sg.a 必须为数组")
        val allowed = LinkedHashSet<FileTtsOrigin>()
        for (item in allowedArr) {
            allowed.add(parseOrigin(item as? StrictJsonValue.ObjectValue ?: throw FileTtsPluginException("sg.a[] 必须为对象"), "sg.a[]"))
        }
        val secretArr = (obj.entries["sk"] as? StrictJsonValue.ArrayValue)?.items
            ?: throw FileTtsPluginException("索引 sg.sk 必须为数组")
        val secretKeys = LinkedHashSet<String>()
        for (item in secretArr) {
            secretKeys.add(requireString(item, "sg.sk[]"))
        }
        val bindingsObj = obj.entries["sb"] as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("索引 sg.sb 必须为对象")
        val bindings = LinkedHashMap<String, Set<String>>()
        for ((k, v) in bindingsObj.entries) {
            val list = (v as? StrictJsonValue.ArrayValue)?.items
                ?: throw FileTtsPluginException("索引 sg.sb.$k 必须为数组")
            val headers = LinkedHashSet<String>()
            for (h in list) {
                headers.add(requireString(h, "sg.sb.$k[]").lowercase(Locale.ROOT))
            }
            bindings[k] = headers
        }
        return FileTtsSecurityGrant.fromPersisted(allowed, target, secretKeys, bindings)
    }

    private fun parseOrigin(obj: StrictJsonValue.ObjectValue, label: String): FileTtsOrigin {
        val scheme = requireString(obj.entries["s"], "$label.s").lowercase(Locale.ROOT)
        val host = requireString(obj.entries["h"], "$label.h").lowercase(Locale.ROOT)
        val port = requireLong(obj.entries["p"], "$label.p")
        if (scheme != "https" || host.isBlank() || port !in 1L..65535L) {
            throw FileTtsPluginException("索引 $label origin 非法")
        }
        return FileTtsOrigin(scheme, host, port.toInt())
    }

    private fun parseIdentitySeqMap(value: StrictJsonValue?, globalIdSeq: Long): Map<FilePluginId, Long> {
        val obj = value as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("索引 im 必须为对象")
        val map = LinkedHashMap<FilePluginId, Long>(obj.entries.size)
        for ((rawKey, v) in obj.entries) {
            val pid = parsePluginIdString(rawKey)
            val seq = requireLong(v, "im.$rawKey")
            if (seq < 0L || seq > globalIdSeq) {
                throw FileTtsPluginException("索引 im.$rawKey 越界：$seq")
            }
            map[pid] = seq
        }
        return map
    }

    private fun parsePluginIdString(raw: String): FilePluginId {
        if (!raw.startsWith("file:")) {
            throw FileTtsPluginException("非法 pluginId 引用：'$raw'")
        }
        val rest = raw.removePrefix("file:")
        val colon = rest.indexOf(':')
        if (colon <= 0 || colon >= rest.lastIndex) {
            throw FileTtsPluginException("非法 pluginId 引用：'$raw'")
        }
        val source = FilePluginSource.fromCode(rest.substring(0, colon))
            ?: throw FileTtsPluginException("未知 source：'$raw'")
        return FilePluginId(source, rest.substring(colon + 1))
    }

    private fun parseStatus(raw: String): FileTtsPluginRecordStatus =
        runCatching { FileTtsPluginRecordStatus.valueOf(raw) }.getOrNull()
            ?: throw FileTtsPluginException("未知 status：'$raw'")

    private fun requireString(value: StrictJsonValue?, field: String): String =
        (value as? StrictJsonValue.StringValue)?.value
            ?: throw FileTtsPluginException("字段 '$field' 必须为字符串")

    private fun requireNullableString(value: StrictJsonValue?, field: String): String? = when (value) {
        null, is StrictJsonValue.NullValue -> null
        is StrictJsonValue.StringValue -> value.value
        else -> throw FileTtsPluginException("字段 '$field' 必须为字符串或 null")
    }

    private fun requireLong(value: StrictJsonValue?, field: String): Long {
        val raw = (value as? StrictJsonValue.NumberValue)?.raw
            ?: throw FileTtsPluginException("字段 '$field' 必须为整数")
        return raw.toLongOrNull()
            ?: throw FileTtsPluginException("字段 '$field' 不是合法整数：$raw")
    }

    private fun requireBoolean(value: StrictJsonValue?, field: String): Boolean =
        (value as? StrictJsonValue.BooleanValue)?.value
            ?: throw FileTtsPluginException("字段 '$field' 必须为布尔值")

    private fun serializeIndexPayloadCanonical(index: PersistedIndex): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("ep").value(index.commitEpoch)
            w.name("gc").value(index.globalConfigRevision)
            w.name("gg").value(index.globalGeneration)
            w.name("gi").value(index.globalIdentityMutationSeq)
            w.name("im")
            writeIdentitySeqMap(w, index.identityMutationSeq)
            w.name("pl")
            w.beginArray()
            for (plugin in index.plugins.sortedBy { it.pluginId.canonicalKey }) {
                w.beginObject()
                w.name("a").value(plugin.authInstanceId)
                w.name("cr").value(plugin.configRevision)
                w.name("cu")
                writeVersionEntry(w, plugin.current)
                w.name("dr")
                if (plugin.disabledReason == null) w.nullValue() else w.value(plugin.disabledReason)
                w.name("e").value(plugin.engineId.localId)
                w.name("ft")
                val ft = plugin.configFieldTypes
                if (ft == null) {
                    w.nullValue()
                } else {
                    w.beginObject()
                    for (k in ft.keys.sorted()) {
                        w.name(k).value(ft.getValue(k).name)
                    }
                    w.endObject()
                }
                w.name("id").value(plugin.pluginId.canonicalKey)
                w.name("md").value(plugin.manuallyDisabled)
                w.name("mr")
                if (plugin.manualDisableReason == null) w.nullValue() else w.value(plugin.manualDisableReason)
                w.name("ns")
                w.beginObject()
                for (k in plugin.nonSecretConfig.keys.sorted()) {
                    if (k in plugin.securityGrant.secretKeys) {
                        throw FileTtsPluginException("拒绝将凭据键 '$k' 写入索引")
                    }
                    w.name(k).value(plugin.nonSecretConfig[k])
                }
                w.endObject()
                w.name("pr")
                if (plugin.previous == null) w.nullValue() else writeVersionEntry(w, plugin.previous)
                w.name("rk")
                w.beginArray()
                for (k in plugin.retiredConfigKeys.sorted()) {
                    w.value(k)
                }
                w.endArray()
                w.name("sg")
                writeSecurityGrant(w, plugin.securityGrant)
                w.name("sr")
                if (plugin.secretSlotRef == null) w.nullValue() else w.value(plugin.secretSlotRef)
                w.name("st").value(plugin.status.name)
                w.endObject()
            }
            w.endArray()
            w.endObject()
        }
        return sw.toString()
    }

    private fun serializeLedgerPayloadCanonical(ledger: PersistedCommitLedger): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("ep").value(ledger.commitEpoch)
            w.name("hc").value(ledger.highWaterConfigRevision)
            w.name("hg").value(ledger.highWaterGeneration)
            w.name("hi").value(ledger.highWaterIdentityMutationSeq)
            w.name("im")
            writeIdentitySeqMap(w, ledger.identityMutationSeq)
            w.name("ix").value(ledger.indexPayloadSha256)
            w.name("pl")
            w.beginArray()
            for (plugin in ledger.plugins.sortedBy { it.pluginId.canonicalKey }) {
                w.beginObject()
                w.name("a").value(plugin.authInstanceId)
                w.name("cr").value(plugin.configRevision)
                w.name("cu")
                writeVersionEntry(w, plugin.current)
                w.name("dr")
                if (plugin.disabledReason == null) w.nullValue() else w.value(plugin.disabledReason)
                w.name("e").value(plugin.engineId.localId)
                w.name("id").value(plugin.pluginId.canonicalKey)
                w.name("md").value(plugin.manuallyDisabled)
                w.name("mr")
                if (plugin.manualDisableReason == null) w.nullValue() else w.value(plugin.manualDisableReason)
                w.name("sg")
                writeSecurityGrant(w, plugin.securityGrant)
                w.name("sr")
                if (plugin.secretSlotRef == null) w.nullValue() else w.value(plugin.secretSlotRef)
                w.name("st").value(plugin.status.name)
                w.endObject()
            }
            w.endArray()
            w.endObject()
        }
        return sw.toString()
    }

    private fun writeIdentitySeqMap(w: JsonWriter, map: Map<FilePluginId, Long>) {
        w.beginObject()
        for (pid in map.keys.sortedBy { it.canonicalKey }) {
            w.name(pid.canonicalKey).value(map.getValue(pid))
        }
        w.endObject()
    }

    private fun writeVersionEntry(w: JsonWriter, entry: PersistedVersionEntry) {
        w.beginObject()
        w.name("cs").value(entry.contentSha256)
        w.name("g").value(entry.generation)
        w.name("k").value(entry.containerKind.name)
        w.name("ps").value(entry.packageSha256)
        w.name("ver").value(entry.version)
        w.endObject()
    }

    private fun writeSecurityGrant(w: JsonWriter, grant: FileTtsSecurityGrant) {
        w.beginObject()
        w.name("a")
        w.beginArray()
        val sortedOrigins = grant.allowedTargetOrigins.sortedWith(
            compareBy<FileTtsOrigin> { it.scheme }.thenBy { it.canonicalHost }.thenBy { it.effectivePort }
        )
        for (origin in sortedOrigins) {
            writeOrigin(w, origin)
        }
        w.endArray()
        w.name("sb")
        w.beginObject()
        for (k in grant.secretKeys.sorted()) {
            w.name(k)
            w.beginArray()
            for (h in grant.secretHeaderBindings[k].orEmpty().sorted()) {
                w.value(h)
            }
            w.endArray()
        }
        w.endObject()
        w.name("sk")
        w.beginArray()
        for (k in grant.secretKeys.sorted()) {
            w.value(k)
        }
        w.endArray()
        w.name("t")
        writeOrigin(w, grant.target)
        w.endObject()
    }

    private fun writeOrigin(w: JsonWriter, origin: FileTtsOrigin) {
        w.beginObject()
        w.name("h").value(origin.canonicalHost)
        w.name("p").value(origin.effectivePort.toLong())
        w.name("s").value(origin.scheme)
        w.endObject()
    }

    private fun serializeEnvelope(version: Int, payloadSha256: String, canonicalPayloadJson: String): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("p")
            w.jsonValue(canonicalPayloadJson)
            w.name("s").value(payloadSha256)
            w.name("v").value(version.toLong())
            w.endObject()
        }
        return sw.toString()
    }

    private fun canonicalizeJson(value: StrictJsonValue): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            writeCanonicalValue(w, value)
        }
        return sw.toString()
    }

    private fun writeCanonicalValue(w: JsonWriter, value: StrictJsonValue) {
        when (value) {
            is StrictJsonValue.ObjectValue -> {
                w.beginObject()
                for (k in value.entries.keys.sorted()) {
                    w.name(k)
                    writeCanonicalValue(w, value.entries.getValue(k))
                }
                w.endObject()
            }
            is StrictJsonValue.ArrayValue -> {
                w.beginArray()
                for (item in value.items) {
                    writeCanonicalValue(w, item)
                }
                w.endArray()
            }
            is StrictJsonValue.StringValue -> w.value(value.value)
            is StrictJsonValue.NumberValue -> {
                val asLong = value.raw.toLongOrNull()
                if (asLong != null) {
                    w.value(asLong)
                } else {
                    w.jsonValue(value.raw)
                }
            }
            is StrictJsonValue.BooleanValue -> w.value(value.value)
            StrictJsonValue.NullValue -> w.nullValue()
        }
    }

    private sealed class ReadFileOutcome<out T> {
        data class Present<T>(val value: T) : ReadFileOutcome<T>()
        data object Missing : ReadFileOutcome<Nothing>()
        data class Corrupt(val error: Throwable) : ReadFileOutcome<Nothing>()
        data class TransientFailure(val error: Throwable) : ReadFileOutcome<Nothing>()
    }

    private data class EnvelopeParts(
        val version: Long,
        val payloadSha256: String,
        val payload: StrictJsonValue.ObjectValue
    )

    private data class ParsedIndexEnvelope(
        val index: PersistedIndex,
        val payloadSha256: String
    )

    companion object {
        const val INDEX_FORMAT_VERSION = 2
        const val LEDGER_FORMAT_VERSION = 1
        const val MAX_INDEX_BYTES = 4 * 1024 * 1024
        const val INDEX_FILE_NAME = "index.json"
        const val INDEX_MIRROR_FILE_NAME = "index.mirror.json"
        const val COMMIT_LEDGER_FILE_NAME = "commit-ledger.json"
        private const val STAGING_DIR_NAME = "staging"
        private const val BLOBS_DIR_NAME = "blobs"
        private val ENVELOPE_KEYS = setOf("v", "s", "p")
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val EMPTY_ZERO_BASELINE = PersistedIndex(0L, 0L, 0L, 0L, emptyMap(), emptyList())
    }
}
