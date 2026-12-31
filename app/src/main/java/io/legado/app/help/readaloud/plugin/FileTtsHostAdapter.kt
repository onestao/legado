package io.legado.app.help.readaloud.plugin

import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.plugin.file.FileEngineId
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FilePluginSource
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsEngineProvider
import io.legado.app.help.readaloud.plugin.file.FileTtsIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordStatus
import io.legado.app.help.readaloud.plugin.file.OkHttpFilePluginHttpTransport
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsKeyResetToken
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualImportSession
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsRichConfigField
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The file namespace is reserved before legacy APK aliases or Room records. */
internal object FileTtsHostIdentity {
    fun reserved(raw: String): Boolean = raw.trimStart().startsWith("file:", ignoreCase = true)

    fun imported(raw: String): FileEngineId? =
        FileTtsIdentity.parseEngineCode(raw)?.takeIf {
            it.plugin.source == FilePluginSource.IMPORTED && it.canonicalEngineCode == raw
        }

    fun exactSpeaker(engineCode: String, tone: String): Boolean {
        val engine = imported(engineCode) ?: return false
        val speaker = FileTtsIdentity.parseSpeakerCode(tone) ?: return false
        return speaker.engine == engine && speaker.canonicalSpeakerCode == tone
    }
}

internal data class HostSynthesisReceipt(
    val bytes: ByteArray,
    val fileIdentity: FileTtsCacheIdentity?,
    val filePublicationEpoch: Long? = null
)

/**
 * One application-owned IMPORTED gateway. No caller receives its close/write capability.
 * Catalog readers use an immutable published view; Keystore and storage are IO-only.
 * The writer lock protects registry mutation, attempt admission and final publication,
 * never network synthesis or external SAF reads.
 */
internal open class FileTtsHostRegistry(
    private val openGateway: () -> FileTtsManualHostGateway,
    private val onCatalog: (Boolean) -> Unit
) {
    internal data class Entry(
        val record: FileTtsPluginRecordState,
        val provider: FileTtsEngineProvider?,
        val speakers: List<TtsSpeakerDescriptor>,
        val configFields: List<TtsRichConfigField>,
        val ready: Boolean,
        val warning: String?,
        val epoch: Long
    )

    private val writer = ReentrantLock()
    private val imports = ReentrantLock()
    @Volatile private var published: Map<String, Entry> = emptyMap()
    private var gateway: FileTtsManualHostGateway? = null // writer only
    private var nextEpoch = 0L // writer only
    private val attempts = mutableMapOf<FilePluginId, MutableMap<TtsCancellationSignal, Int>>() // writer only
    private data class Pending(
        val owner: Any, val active: () -> Boolean, val session: FileTtsManualImportSession,
        val priorEpoch: Long?
    )
    private var pending: Pending? = null // imports only

    suspend fun ensureReady() = withContext(Dispatchers.IO) {
        val changed = writer.withLock {
            if (gateway != null) false
            else {
                val opened = openGateway()
                gateway = opened
                try {
                    refreshLocked(opened, null)
                } catch (failure: Throwable) {
                    gateway = null
                    published = emptyMap()
                    opened.close()
                    throw failure
                }
                true
            }
        }
        if (changed) onCatalog(false)
    }

    /** Positive initialization receipt, even for a recovered empty catalog.
     * Read on an IO/test owner: the writer may be finishing a storage mutation.
     * Does not attach a gateway, refresh the catalog, or access provider data.
     */
    internal data class InitializationSnapshot(val initialized: Boolean, val publishedCount: Int)

    internal fun initializationSnapshot(): InitializationSnapshot = writer.withLock {
        InitializationSnapshot(gateway != null, published.size)
    }

    private fun requireGateway() = checkNotNull(gateway) { "文件插件管理尚未就绪" }

    private fun refreshLocked(gw: FileTtsManualHostGateway, changed: FilePluginId?) {
        val old = published
        published = gw.listPluginStates().mapNotNull { record ->
            val code = record.engineId.canonicalEngineCode
            if (FileTtsHostIdentity.imported(code)?.plugin != record.pluginId) return@mapNotNull null
            val provider = gw.getProviderByEngineCode(code)
                ?.takeIf { it.currentCacheIdentity() == record.cacheIdentity }
            val snapshot = provider?.currentSnapshot()
            val enabled = record.status == FileTtsPluginRecordStatus.ACTIVE && !record.manuallyDisabled &&
                provider != null && !provider.isDisabled()
            val health = if (enabled) runCatching {
                provider!!.checkHealth(emptyMap(), null, TtsCancellationSignal())
            }.getOrNull() else null
            val ready = health?.ok == true
            val warning = when {
                record.manuallyDisabled || record.status == FileTtsPluginRecordStatus.DISABLED -> "已在文件插件管理中停用"
                !enabled -> "文件插件不可用"
                !ready -> "文件插件配置或凭据未就绪"
                else -> null
            }
            val previous = old[code]
            if (previous?.ready == true && !ready) {
                attempts[record.pluginId]?.keys?.toList()?.forEach { it.cancel() }
            }
            val unchanged = changed != record.pluginId &&
                previous != null && sameRecord(previous.record, record) && previous.ready == ready
            val entry = if (unchanged) previous!! else Entry(
                record, provider, snapshot?.builtInSpeakers.orEmpty(), snapshot?.richConfigFields.orEmpty(),
                ready, warning, ++nextEpoch
            )
            code to entry
        }.toMap()
    }

    internal fun sameRecord(a: FileTtsPluginRecordState, b: FileTtsPluginRecordState): Boolean =
        a.pluginId == b.pluginId && a.engineId == b.engineId && a.cacheIdentity == b.cacheIdentity &&
            a.authInstanceId == b.authInstanceId && a.packageSha256 == b.packageSha256 &&
            a.status == b.status && a.manuallyDisabled == b.manuallyDisabled

    internal fun entry(engineCode: String): Entry? =
        FileTtsHostIdentity.imported(engineCode)?.let { published[engineCode] }

    fun listPluginStates(): List<FileTtsPluginRecordState> = published.values.map { it.record }

    fun providers(includeDisabled: Boolean): List<FileTtsEngineProvider> =
        published.values.mapNotNull { if (includeDisabled || it.ready) it.provider else null }

    fun provider(engineCode: String, includeDisabled: Boolean): FileTtsEngineProvider? =
        entry(engineCode)?.let { if (includeDisabled || it.ready) it.provider else null }

    fun warning(engineCode: String): String? {
        val current = entry(engineCode) ?: return "文件插件尚未安装或就绪"
        return current.warning
    }

    fun catalogEntries(): List<Entry> = published.values.toList()

    fun containsSpeaker(engineCode: String, tone: String): Boolean =
        FileTtsHostIdentity.exactSpeaker(engineCode, tone) &&
            entry(engineCode)?.speakers?.count { it.code == tone } == 1

    fun cacheIdentity(engineCode: String): FileTtsCacheIdentity? =
        entry(engineCode)?.takeIf { it.ready }?.record?.cacheIdentity

    fun publicationEpoch(engineCode: String): Long? = entry(engineCode)?.takeIf { it.ready }?.epoch

    fun isCurrent(engineCode: String, identity: FileTtsCacheIdentity, epoch: Long?): Boolean =
        entry(engineCode)?.let {
            it.ready && it.record.cacheIdentity == identity && (epoch == null || it.epoch == epoch)
        } == true

    /** Nonblocking on an in-progress mutation (including callers on the main thread). */
    fun <T> publishIfCurrent(engineCode: String, identity: FileTtsCacheIdentity, epoch: Long?, publish: () -> T): T? {
        if (!writer.tryLock()) return null
        return try {
            if (!isCurrent(engineCode, identity, epoch)) null else publish()
        } finally {
            writer.unlock()
        }
    }

    /**
     * Register the signal under the same lock as mutation; mutation cancels matching
     * admitted signals BEFORE replacing the provider snapshot. The actual provider
     * pins its immutable snapshot itself; receipt comparison is still mandatory.
     */
    fun <T> withAttempt(
        entry: Entry,
        signal: TtsCancellationSignal,
        synthesize: () -> T
    ): T {
        val id = entry.record.pluginId
        writer.withLock {
            if (!isCurrent(entry.record.engineId.canonicalEngineCode, entry.record.cacheIdentity, entry.epoch)) {
                throw TtsPluginCancelledException("文件插件已变更")
            }
            signal.throwIfCancelled()
            val active = attempts.getOrPut(id) { linkedMapOf() }
            active[signal] = (active[signal] ?: 0) + 1
        }
        return try {
            signal.throwIfCancelled()
            val result = synthesize()
            signal.throwIfCancelled()
            if (!isCurrent(entry.record.engineId.canonicalEngineCode, entry.record.cacheIdentity, entry.epoch)) {
                throw TtsPluginCancelledException("文件插件已变更")
            }
            result
        } finally {
            writer.withLock {
                attempts[id]?.let {
                    val count = it[signal] ?: 0
                    if (count <= 1) it.remove(signal) else it[signal] = count - 1
                    if (it.isEmpty()) attempts.remove(id)
                }
            }
        }
    }

    private fun notifyCatalog() = onCatalog(true)

    private inline fun <T> mutateLocked(
        gw: FileTtsManualHostGateway, id: FilePluginId?, block: () -> T
    ): T {
        require(id == null || id.source == FilePluginSource.IMPORTED)
        // Hide the affected admission immediately; unaffected plugins remain usable.
        published = if (id == null) emptyMap() else published.filterValues { it.record.pluginId != id }
        val affected = if (id == null) attempts.values.flatMap { it.keys } else attempts[id].orEmpty().keys.toList()
        affected.forEach { it.cancel() }
        try {
            return block()
        } finally {
            try {
                refreshLocked(gw, id)
            } catch (_: Throwable) {
                published = emptyMap() // do not republish stale credential or identity data
            }
        }
    }

    private fun checkOwner(active: () -> Boolean) {
        check(active()) { "文件插件管理窗口已关闭" }
    }

    // Distinct import lock covers external SAF work and one pending token ownership.
    private fun clearRevokedPending(gw: FileTtsManualHostGateway) {
        pending?.takeIf { !it.active() || System.currentTimeMillis() >= it.session.expiresAtMs }?.let {
            gw.manualImporter.cancelImport(it.session.token)
            pending = null
        }
    }

    suspend fun managementList(active: () -> Boolean): List<Pair<FileTtsPluginRecordState, Set<String>>> {
        ensureReady()
        return withContext(Dispatchers.IO) {
            var changed = false
            val result = writer.withLock {
                checkOwner(active)
                val prior = published
                refreshLocked(requireGateway(), null)
                changed = prior != published
                published.values.map { e ->
                    val keys = e.configFields.filter { it.type != TtsConfigInputType.SECRET }.map { it.key }.toSet()
                    e.record to (keys + e.record.nonSecretConfigKeys - e.record.retiredConfigKeys - e.record.securityGrant.secretKeys)
                }
            }
            if (changed) notifyCatalog()
            result
        }
    }

    suspend fun refreshReadiness(engineCode: String): String? {
        ensureReady()
        return withContext(Dispatchers.IO) {
            var changed = false
            val result = writer.withLock {
                val before = published
                refreshLocked(requireGateway(), null)
                changed = before != published
                warning(engineCode)
            }
            if (changed) notifyCatalog()
            result
        }
    }

    suspend fun beginManualImport(
        owner: Any, active: () -> Boolean, docRef: FileTtsDocumentRef?, expectedPluginId: FilePluginId? = null
    ): FileTtsManualImportSession {
        ensureReady()
        return withContext(NonCancellable + Dispatchers.IO) {
            imports.withLock {
                val gw = writer.withLock { requireGateway() }
                checkOwner(active)
                require(expectedPluginId == null || expectedPluginId.source == FilePluginSource.IMPORTED)
                clearRevokedPending(gw)
                check(pending == null) { "请先完成当前文件预检" }
                val session = gw.manualImporter.beginImport(docRef, expectedPluginId)
                if (!active()) {
                    gw.manualImporter.cancelImport(session.token)
                    throw IllegalStateException("文件插件管理窗口已关闭")
                }
                val priorEpoch = writer.withLock { entry(session.report.engineId.canonicalEngineCode)?.epoch }
                pending = Pending(owner, active, session, priorEpoch)
                session
            }
        }
    }

    suspend fun confirmManualImport(owner: Any, active: () -> Boolean, token: String, allowReauthorization: Boolean): FileTtsPluginRecordState =
        withContext(NonCancellable + Dispatchers.IO) {
            imports.withLock {
                val p = pending
                check(p != null && p.owner === owner && p.session.token == token) { "预检令牌已失效" }
                var changed = false
                try {
                    writer.withLock {
                        checkOwner(active)
                        val gw = requireGateway()
                        val report = p.session.report
                        require(report.canApply && (!report.requiresExplicitReauth || allowReauthorization))
                        check(System.currentTimeMillis() < p.session.expiresAtMs) { "预检已过期" }
                        val actual = gw.getPluginState(report.pluginId)
                        check((actual?.generation ?: 0L) == report.expectedGeneration &&
                            actual?.contentSha256 == report.currentContentSha256 &&
                            actual?.status == report.expectedStatus &&
                            entry(report.engineId.canonicalEngineCode)?.epoch == p.priorEpoch) { "文件插件已变更，请重新预检" }
                        changed = true
                        mutateLocked(gw, report.pluginId) {
                            gw.manualImporter.confirmImport(token, allowReauthorization)
                        }
                    }
                } finally {
                    runCatching { writer.withLock { requireGateway() }.manualImporter.cancelImport(token) }
                    pending = null
                    if (changed) notifyCatalog()
                }
            }
        }

    suspend fun cancelManualImport(owner: Any, token: String): Boolean =
        withContext(NonCancellable + Dispatchers.IO) {
            imports.withLock {
                val p = pending
                if (p == null || p.owner !== owner || p.session.token != token) false
                else {
                    try { writer.withLock { requireGateway() }.manualImporter.cancelImport(token) }
                    finally { pending = null }
                }
            }
        }

    internal enum class Mutation { ENABLE, DISABLE, DELETE, ROLLBACK, REPLACE_CONFIG, REPLACE_SECRETS, CLEAR_SECRETS }

    suspend fun mutate(
        active: () -> Boolean, expected: FileTtsPluginRecordState, operation: Mutation,
        values: Map<String, String> = emptyMap()
    ) = withContext(NonCancellable + Dispatchers.IO) {
        var changed = false
        try {
            writer.withLock {
                checkOwner(active)
                val gw = requireGateway()
                val cached = entry(expected.engineId.canonicalEngineCode)?.record
                val latest = gw.getPluginState(expected.pluginId)
                // Object identity is also needed: disable/enable may return the same
                // cache identity and status again (ABA). A stale UI row never owns it.
                check(cached === expected && latest != null && sameRecord(latest, expected)) { "插件状态已变更，请刷新" }
                changed = true
                mutateLocked(gw, expected.pluginId) {
                    when (operation) {
                        Mutation.ENABLE -> gw.enable(expected.pluginId)
                        Mutation.DISABLE -> gw.disable(expected.pluginId)
                        Mutation.DELETE -> gw.remove(expected.pluginId)
                        Mutation.ROLLBACK -> gw.rollback(expected.pluginId, expected.generation)
                        Mutation.REPLACE_CONFIG -> gw.updateNonSecretConfig(expected.pluginId, values.toMap())
                        Mutation.REPLACE_SECRETS -> gw.replaceSecrets(expected.toSecretWriteExpectation(), values.toMap())
                        Mutation.CLEAR_SECRETS -> gw.clearSecrets(expected.toSecretWriteExpectation())
                    }
                }
            }
        } finally {
            if (changed) notifyCatalog()
        }
        Unit
    }

    suspend fun diagnoseSecretHealth(active: () -> Boolean, expected: FileTtsPluginRecordState) =
        withContext(Dispatchers.IO) {
            writer.withLock {
                checkOwner(active)
                check(entry(expected.engineId.canonicalEngineCode)?.record === expected)
                requireGateway().diagnoseSecretHealth(expected.pluginId)
            }
        }

    suspend fun resetInvalidatedSecretKey(active: () -> Boolean, token: FileTtsKeyResetToken) =
        withContext(NonCancellable + Dispatchers.IO) {
            var changed = false
            try {
                writer.withLock {
                    checkOwner(active)
                    val gw = requireGateway()
                    changed = true
                    mutateLocked(gw, null) { gw.resetInvalidatedSecretKey(token) }
                }
            } finally { if (changed) notifyCatalog() }
        }
}

/** Production singleton. Its gateway is never closed by a dialog, caller or test. */
internal object FileTtsHostAdapter : FileTtsHostRegistry(
    openGateway = { FileTtsManualHostGateway.openAndroid(appCtx, OkHttpFilePluginHttpTransport()) },
    onCatalog = { mutated ->
        TtsPluginManager.bumpCatalogVersion()
        // Startup recovery only publishes the catalog. Actual mutations invalidate effective queues.
        if (mutated) ReadAloudConfigChangeNotifier.notifyAvailability()
    }
)
