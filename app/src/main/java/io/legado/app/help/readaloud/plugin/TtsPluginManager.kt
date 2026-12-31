package io.legado.app.help.readaloud.plugin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dalvik.system.PathClassLoader
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsDynamicCatalogSource
import io.legado.app.data.entities.TtsDynamicCatalogPresence
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.exception.NoStackTraceException
import io.legado.app.constant.EventBus
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsEngineProvider
import io.legado.app.help.readaloud.plugin.file.FileTtsSynthesisResult
import io.legado.app.help.readaloud.speech.KnownPluginEngine
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.ReadAloud
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.help.storage.RestoreMappedReferences
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsAudioStreamSink
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsConfigurableProvider
import io.legado.tts.plugin.api.TtsCustomConfigActivityProvider
import io.legado.tts.plugin.api.TtsDiagnosticProvider
import io.legado.tts.plugin.api.TtsDynamicSpeakerProvider
import io.legado.tts.plugin.api.TtsEngineHealth
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsHttpBridge
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsPluginContract
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsPluginFactory
import io.legado.tts.plugin.api.TtsPluginHost
import io.legado.tts.plugin.api.TtsRichConfigField
import io.legado.tts.plugin.api.TtsRichConfigProvider
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsStreamingEngineProvider
import io.legado.tts.plugin.api.TtsSynthesisRequest
import io.legado.tts.plugin.api.TtsVoicePackImporter
import io.legado.tts.plugin.api.TtsVoiceStyle
import io.legado.tts.plugin.api.TtsWebSocketBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Discovers, verifies, loads (in-process via PathClassLoader), and invokes companion TTS plugin APKs.
 */
object TtsPluginManager {

    const val SCOPE_READ_ALOUD = "read_aloud"
    const val SCOPE_SAMPLE = "sample"
    const val SCOPE_AI_CHAT = "ai_chat"
    const val SCOPE_DIAGNOSTIC = "diagnostic"

    private const val MAX_RETRY_ATTEMPTS = 3
    private val RETRY_DELAYS_MS = longArrayOf(500L, 1_200L)
    private const val MAX_STREAM_PCM_BYTES = 32 * 1024 * 1024

    private val lock = Any()
    private val pluginIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val builtInImporters: List<TtsVoicePackImporter> = listOf(MultiTtsPackImporter())
    private val loadedPlugins = LinkedHashMap<String, LoadedPlugin>()
    private val providerMap = LinkedHashMap<String, TtsEngineProvider>()
    private val providerOwnerMap = LinkedHashMap<String, String>()
    private val providerOwnerPackageMap = LinkedHashMap<String, String>()
    private val activeSyntheses = ConcurrentHashMap<String, ActiveSynthesis>()
    // Serialize admission of new exact speaker synthesis with local removal's
    // final reference check. No provider calls or synthesis preparation under
    // this lock; removal reads local references inside its existing Room gate.
    private val speakerPolicyCommitLock = Any()
    private val dynamicPublicationLock = Any()
    @Volatile private var dynamicProviderEpoch: Any = Any()
    private val dynamicRefreshLeases = DynamicSpeakerCatalogSafety.Leases()
    private val legacyReceipts = LegacyDynamicVoiceReview.Receipts<LegacyReceipt>(
        android.os.SystemClock::elapsedRealtime)
    internal class LegacyReviewOwner internal constructor(internal val owner: LegacyDynamicVoiceReview.Receipts.Owner)
    internal data class LegacyVoiceCandidate(val rowId: String, val code: String, val name: String)
    internal class LegacyVoiceReview internal constructor(
        internal val ticket: LegacyDynamicVoiceReview.Receipts.Ticket,
        val currentSource: String, val candidates: List<LegacyVoiceCandidate>, val skipped: Int
    ) {
        val expiresAtElapsedMs: Long get() = ticket.expires
        override fun toString() = "LegacyVoiceReview(REDACTED)"
    }
    private class LegacyCapture(
        val owner: DynamicOwner, val engine: TtsVoicePackEngine, val before: TtsDynamicCatalogSource?,
        val source: DynamicSpeakerCatalogSafety.SourceIncarnation, val generation: Long,
        val policyVersion: Long, val rows: List<TtsVoicePackSpeaker>,
        val ticket: LegacyDynamicVoiceReview.Receipts.Ticket
    )
    private class LegacyMatch(val row: TtsVoicePackSpeaker, val descriptor: TtsSpeakerDescriptor)
    private class LegacyReceipt(val capture: LegacyCapture, val matches: Map<String, LegacyMatch>)
    internal fun newLegacyReviewOwner() = LegacyReviewOwner(legacyReceipts.owner())
    internal fun revokeLegacyReview(owner: LegacyReviewOwner) = synchronized(dynamicPublicationLock) {
        legacyReceipts.revoke(owner.owner)
    }
    internal fun cancelLegacyReview(owner: LegacyReviewOwner, review: LegacyVoiceReview) = synchronized(dynamicPublicationLock) {
        legacyReceipts.cancel(owner.owner, review.ticket)
    }
    private fun legacyCaptureCurrent(capture: LegacyCapture): Boolean {
        val dao = appDb.ttsPluginDao
        val code = capture.engine.engineCode
        val installed = _pluginsFlow.value.singleOrNull { it.packageName == capture.owner.pkg } ?: return false
        return installed.factoryClass == capture.owner.factoryClass && installed.status == TtsPluginStatus.LOADED &&
            installed.versionCode == capture.owner.version &&
            installed.certSha256.equals(capture.owner.cert, true) &&
            dao.matchingDynamicEngineRows(code).singleOrNull() == capture.engine &&
            dao.matchingDynamicSources(code).let { it.size <= 1 && it.singleOrNull() == capture.before } &&
            ownerCurrent(capture.owner) && ownerMatchesEngine(code, capture.owner, capture.engine) &&
            dynamicNoPack(code, capture.engine) && dao.dynamicGeneration() == capture.generation &&
            TtsEngineMetadataStore.version.value == capture.policyVersion
    }
    /** Review one real returned catalog, not one network request per row. Never publishes a tone. */
    internal suspend fun beginLegacyVoiceReview(owner: LegacyReviewOwner, engineCode: String): LegacyVoiceReview {
        require(!isFileEngineCode(engineCode))
        val resolved = resolveLoadedEngine(engineCode) ?: throw TtsPluginException("未找到可用插件")
        val provider = resolved.provider as? TtsDynamicSpeakerProvider
            ?: throw TtsPluginException("当前插件不支持动态核对")
        val stamp = dynamicOwner(engineCode, resolved)
            ?: throw TtsPluginException("当前音源无法安全核对")
        val capture = appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                val dao = appDb.ttsPluginDao
                val engine = dao.matchingDynamicEngineRows(engineCode).singleOrNull()
                    ?.takeIf { it.engineCode == engineCode }
                    ?: throw TtsPluginException("音源实例不唯一")
                // No guessed importer ID. Adoption of current source never proves an old account.
                require(engine.sourcePluginId == stamp.pluginId || engine.sourcePluginId == stamp.pkg) {
                    "历史音源归属不明确，不能核对旧绑定"
                }
                val sources = dao.matchingDynamicSources(engineCode)
                val oldSource = sources.singleOrNull()
                require(sources.size <= 1) { "历史音源实例不唯一" }
                val sourceDisposition = LegacyDynamicVoiceReview.sourceDisposition(oldSource, engineCode,
                    stamp.pkg, stamp.pluginId, stamp.cert, stamp.version, stamp.updated)
                require(sourceDisposition != LegacyDynamicVoiceReview.SourceDisposition.REJECT) {
                    "旧来源的插件身份已变化，请明确重新绑定音色"
                }
                require(ownerCurrent(stamp) && ownerMatchesEngine(engineCode, stamp, engine) &&
                    dynamicNoPack(engineCode, engine)) { "当前音源不可核对" }
                val view = catalogViewUnderFence(engineCode, stamp)
                val allRows = dao.speakersByEngine(engineCode)
                require(allRows.all { it.engineCode == engineCode } &&
                    allRows.map { it.code.lowercase(java.util.Locale.ROOT) }.toSet().size == allRows.size) {
                    "历史音色标识不唯一"
                }
                val rows = allRows.filter { view.status(it.code) == DynamicVoiceStatus.UNKNOWN }
                require(rows.isNotEmpty()) { "没有待核对的历史音色" }
                val source = DynamicSpeakerCatalogSafety.SourceIncarnation(
                    LegacyDynamicVoiceReview.sourceIdForReview(oldSource, sourceDisposition) {
                        UUID.randomUUID().toString().replace("-", "")
                    }
                )
                LegacyCapture(stamp, engine, oldSource, source, checkNotNull(dao.dynamicGeneration()),
                    TtsEngineMetadataStore.version.value, rows, legacyReceipts.begin(owner.owner, engineCode))
            }
        })
        var published = false
        try {
            val fields = effectiveProviderConfigFields(resolved.provider)
            val stored = capture.engine.configJson.trim().ifEmpty { "{}" }
            val storedObject = runCatching { JsonParser.parseString(stored).asJsonObject }.getOrNull()
                ?: throw TtsPluginException("历史配置无法核对")
            require(fields.map { it.key }.toSet().size == fields.size &&
                storedObject.entrySet().all { (key, value) -> key in fields.map { it.key } &&
                    value.isJsonPrimitive && value.asJsonPrimitive.isString }) { "历史配置包含未知字段，不能核对" }
            val config = fields.associate { it.key to it.defaultValue } + parseConfigJson(stored)
            require(fields.none { it.required && (!storedObject.has(it.key) || config[it.key]?.trim().isNullOrEmpty()) }) {
                "引擎缺少明确保存的必填配置"
            }
            require(dynamicProviderEpoch === stamp.epoch && appDb.ttsPluginDao.dynamicGeneration() == capture.generation)
            val signal = TtsCancellationSignal()
            val fetched = withTimeout(20_000L) {
                coroutineScope {
                    val completed = AtomicBoolean(false)
                    val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { if (!completed.get()) signal.cancel() }
                    }
                    try { withContext(Dispatchers.IO) { provider.fetchSpeakers(config, null, signal) } }
                    finally { completed.set(true); cancellation.cancel() }
                }
            }.map { it.copy(tags = it.tags.toList(), styles = it.styles.toList()) }
            currentCoroutineContext().ensureActive()
            require(fetched.all { it.code.isNotBlank() && it.code == it.code.trim() && it.code.none(Char::isISOControl) } &&
                fetched.map { it.code.lowercase(java.util.Locale.ROOT) }.toSet().size == fetched.size) {
                "当前音色标识不唯一"
            }
            val byCode = fetched.associateBy { it.code }
            val matches = capture.rows.mapNotNull { row ->
                byCode[row.code]?.takeIf { LegacyDynamicVoiceReview.compatible(row, it) }?.let { row.id to LegacyMatch(row, it) }
            }.toMap()
            require(matches.isNotEmpty()) { "当前返回没有可安全核对的历史音色；原目录已保留" }
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                appDb.runInTransaction(Callable {
                    synchronized(dynamicPublicationLock) {
                        require(legacyCaptureCurrent(capture) && legacyReceipts.publish(capture.ticket, LegacyReceipt(capture, matches))) {
                            "核对已过期或音源已变更"
                        }
                        published = true
                        LegacyVoiceReview(capture.ticket, "${capture.engine.name.ifBlank { engineCode }} · ${capture.engine.engineCode} · ${stamp.pkg} · 版本 ${stamp.version}",
                            java.util.Collections.unmodifiableList(matches.values.map { LegacyVoiceCandidate(it.row.id, it.row.code, it.row.name) }),
                            capture.rows.size - matches.size)
                    }
                })
            }
        } finally {
            if (!published) synchronized(dynamicPublicationLock) { legacyReceipts.cancel(owner.owner, capture.ticket) }
        }
    }
    /** No provider call/refetch; all selected identities must match the same one-shot receipt. */
    internal fun confirmLegacyVoiceReview(owner: LegacyReviewOwner, review: LegacyVoiceReview,
        selectedRowIds: Set<String>, acknowledgedCurrentSource: Boolean): Int {
        val selected = selectedRowIds.toSet()
        val count = appDb.runInTransaction(Callable {
            withSpeakerPolicyCommit { synchronized(dynamicPublicationLock) {
                val receipt = legacyReceipts.consume(owner.owner, review.ticket)
                    ?: throw TtsPluginException("核对已过期或已取消，请重新核对")
                require(LegacyDynamicVoiceReview.selectionAllowed(receipt.matches.keys, selected, acknowledgedCurrentSource)) {
                    "请明确确认采用当前来源中的所选音色"
                }
                val capture = receipt.capture
                require(legacyCaptureCurrent(capture)) { "音源或历史音色已变化，请重新核对" }
                val dao = appDb.ttsPluginDao
                val code = capture.engine.engineCode
                val view = catalogViewUnderFence(code, capture.owner)
                val matches = selected.map { checkNotNull(receipt.matches[it]) }
                require(matches.all {
                    dao.matchingDynamicSpeakerRows(code, it.row.code).singleOrNull() == it.row &&
                        view.status(it.row.code) == DynamicVoiceStatus.UNKNOWN &&
                        LegacyDynamicVoiceReview.compatible(it.row, it.descriptor)
                }) { "历史音色已变化，请重新核对" }
                val existing = dao.dynamicPresence(code).filter {
                    it.sourceId == capture.source.id && (it.speakerCode in view.verified || it.speakerCode in view.missing)
                }
                val stamp = capture.owner
                dao.upsertDynamicSource(TtsDynamicCatalogSource(code, capture.source.id, stamp.pkg, stamp.pluginId,
                    stamp.cert, stamp.version, stamp.updated, true, true))
                dao.clearDynamicPresence(code)
                dao.insertDynamicPresence(existing + matches.map {
                    TtsDynamicCatalogPresence(code, it.row.code, capture.source.id, it.row.id, false)
                })
                check(dao.advanceDynamicGeneration() == 1)
                matches.size
            } }
        })
        bumpCatalogVersion()
        // Catalog evidence changes availability for later admissions without
        // rebuilding the currently playing speech plan.
        ReadAloudConfigChangeNotifier.notify(EventBus.READ_ALOUD_CONFIG_SCOPE_SPEAKER_CATALOG)
        return count
    }

    private data class DynamicOwner(val epoch: Any, val pkg: String, val pluginId: String,
        val canonical: String, val cert: String, val version: Long, val updated: Long, val factoryClass: String)
    internal enum class DynamicVoiceStatus { VERIFIED, UNKNOWN, MISSING }
    internal data class DynamicCatalogView(val verified: Set<String>, val missing: Set<String>, val sourceId: String?) {
        fun status(code: String) = when {
            code in missing -> DynamicVoiceStatus.MISSING
            code in verified -> DynamicVoiceStatus.VERIFIED
            else -> DynamicVoiceStatus.UNKNOWN
        }
    }
    private fun dynamicOwner(engineCode: String, resolved: ResolvedPluginEngine): DynamicOwner? {
        if (resolved.provider !is TtsDynamicSpeakerProvider) return null
        if (resolved.provider.descriptor.mode != TtsEngineMode.ONLINE ||
            resolved.provider is TtsCustomConfigActivityProvider) return null
        return synchronized(lock) {
            val loaded = loadedPlugins[resolved.ownerPackage] ?: return@synchronized null
            if (loaded.providers.none { it === resolved.provider } ||
                loadedPlugins.values.flatMap { it.providers }.count {
                    it.descriptor.engineCode.equals(resolved.canonicalEngineCode, true)
                } != 1 || loadedPlugins.values.count { it.pluginId == loaded.pluginId } != 1) return@synchronized null
            if (_pluginsFlow.value.firstOrNull { it.packageName == loaded.packageName }
                    ?.configActivityClass?.isNotBlank() == true) return@synchronized null
            DynamicOwner(dynamicProviderEpoch, loaded.packageName, loaded.pluginId,
                resolved.canonicalEngineCode, loaded.certSha256, loaded.versionCode, loaded.installedUpdatedAt, loaded.factoryClass)
        }
    }
    // Local package and host-owned configuration proof, not attestation of arbitrary APK internals.
    private fun ownerCurrent(owner: DynamicOwner): Boolean {
        if (dynamicProviderEpoch !== owner.epoch) return false
        val trust = appDb.ttsPluginDao.getTrust(owner.pkg) ?: return false
        if (!trust.enabled || !trust.pinnedCertSha256.equals(owner.cert, true)) return false
        val pkg = runCatching { getPackageInfoWithSignatures(appCtx.packageManager, owner.pkg) }.getOrNull() ?: return false
        val version = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode
            else @Suppress("DEPRECATION") pkg.versionCode.toLong()
        return version == owner.version && pkg.lastUpdateTime == owner.updated &&
            computeCertSha256(pkg).equals(owner.cert, true) &&
            !TtsEngineMetadataStore.isPluginEngineDisabled(owner.pkg, owner.canonical)
    }
    private fun ownerMatchesEngine(code: String, owner: DynamicOwner, engine: TtsVoicePackEngine?): Boolean {
        if (engine == null) return code == owner.canonical
        if (engine.engineCode != code || engine.isOffline) return false
        // saveEngineConfig records the default path even for an online instance.
        // Accept that exact unused path, never an actual pack or an arbitrary alias/path.
        if (engine.packPath.isNotBlank() &&
            (File(engine.packPath).absolutePath != File(File(appCtx.filesDir, "tts_packs"), MultiTtsPackImporter.sanitizeEngineCode(code)).absolutePath ||
                File(engine.packPath).exists())) return false
        if (code == owner.canonical) return engine.sourcePluginId.isBlank() ||
            engine.sourcePluginId == owner.pluginId || engine.sourcePluginId == owner.pkg
        return engine.engineType == ENGINE_TYPE_PLUGIN_INSTANCE && engine.sourcePluginId == owner.pluginId
    }
    private fun sourceMatches(source: TtsDynamicCatalogSource?, owner: DynamicOwner): Boolean =
        source?.valid == true && source.ownerPackage == owner.pkg && source.pluginId == owner.pluginId &&
            source.certSha256.equals(owner.cert, true) && source.versionCode == owner.version &&
            source.packageLastUpdate == owner.updated
    private fun currentDynamicSource(code: String, owner: DynamicOwner?): TtsDynamicCatalogSource? {
        val dao = appDb.ttsPluginDao
        val engines = dao.matchingDynamicEngineRows(code)
        val engine = engines.singleOrNull() ?: return null
        val sources = dao.matchingDynamicSources(code)
        if (owner == null || !DynamicSpeakerCatalogSafety.exactSourceCode(code, sources.map { it.engineCode }) ||
            !ownerCurrent(owner) || !ownerMatchesEngine(code, owner, engine) ||
            !dynamicNoPack(code, engine)) return null
        return sources.single().takeIf { sourceMatches(it, owner) }
    }
    private fun dynamicNoPack(code: String, engine: TtsVoicePackEngine?): Boolean =
        engine?.packPath?.takeIf { it.isNotBlank() }?.let { !File(it).exists() } != false &&
            !File(File(appCtx.filesDir, "tts_packs"), MultiTtsPackImporter.sanitizeEngineCode(code)).exists()
    private fun exactDynamicSource(code: String, tone: String, owner: DynamicOwner?): TtsDynamicCatalogSource? {
        if (tone.isBlank()) return null
        val dao = appDb.ttsPluginDao
        val source = currentDynamicSource(code, owner) ?: return null
        val row = dao.matchingDynamicSpeakerRows(code, tone).singleOrNull()?.takeIf { it.engineCode == code } ?: return null
        val presence = dao.dynamicPresence(code, tone)
        return source.takeIf { presence != null && presence.sourceId == source.sourceId && presence.rowId == row.id && !presence.missing }
    }
    private fun catalogViewUnderFence(code: String, owner: DynamicOwner?): DynamicCatalogView {
        val dao = appDb.ttsPluginDao
        val unknown = DynamicCatalogView(emptySet(), emptySet(), null)
        val source = currentDynamicSource(code, owner) ?: return unknown
        val rows = dao.speakersByEngine(code)
        val byCode = rows.groupBy { it.code }
        val presence = dao.dynamicPresence(code).filter {
            it.sourceId == source.sourceId && byCode[it.speakerCode]?.singleOrNull()?.let { row ->
                row.engineCode == code && row.id == it.rowId
            } == true
        }
        return DynamicCatalogView(presence.filterNot { it.missing }.mapTo(hashSetOf()) { it.speakerCode },
            presence.filter { it.missing }.mapTo(hashSetOf()) { it.speakerCode }, source.sourceId)
    }
    internal fun dynamicCatalogView(code: String): DynamicCatalogView? {
        if (isFileEngineCode(code)) return null
        val resolved = resolveLoadedEngine(code)
        val owner = resolved?.let { dynamicOwner(code, it) }
        return appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                if (resolved?.provider !is TtsDynamicSpeakerProvider && appDb.ttsPluginDao.matchingDynamicSources(code).isEmpty()) null
                else catalogViewUnderFence(code, owner)
            }
        })
    }
    internal fun isDynamicCatalog(code: String): Boolean = !isFileEngineCode(code) &&
        (resolveLoadedEngine(code)?.provider is TtsDynamicSpeakerProvider || appDb.ttsPluginDao.matchingDynamicSources(code).isNotEmpty())
    private data class DynamicToneProof(val status: DynamicVoiceStatus, val sourceId: String?)
    private fun dynamicToneProof(code: String, tone: String): DynamicToneProof? {
        if (isFileEngineCode(code)) return null
        val resolved = resolveLoadedEngine(code)
        val owner = resolved?.let { dynamicOwner(code, it) }
        return appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                val dao = appDb.ttsPluginDao
                if (resolved?.provider !is TtsDynamicSpeakerProvider && dao.matchingDynamicSources(code).isEmpty()) return@synchronized null
                val source = currentDynamicSource(code, owner)
                val row = dao.matchingDynamicSpeakerRows(code, tone).singleOrNull()?.takeIf { it.engineCode == code }
                val presence = dao.dynamicPresence(code, tone)
                if (tone.isBlank() || source == null || row == null || presence == null ||
                    presence.sourceId != source.sourceId || presence.rowId != row.id)
                    DynamicToneProof(DynamicVoiceStatus.UNKNOWN, null)
                else DynamicToneProof(if (presence.missing) DynamicVoiceStatus.MISSING else DynamicVoiceStatus.VERIFIED, source.sourceId)
            }
        })
    }
    internal fun dynamicToneStatus(code: String, tone: String): DynamicVoiceStatus? = dynamicToneProof(code, tone)?.status
    internal fun dynamicStyleAllowed(code: String, tone: String, style: String): Boolean =
        style.isBlank() || appDb.ttsPluginDao.matchingDynamicSpeakerRows(code, tone).singleOrNull()
            ?.takeIf { it.engineCode == code }?.let { LegacyDynamicVoiceReview.styleAllowed(it, style) } == true
    private data class DynamicAdmission(val owner: DynamicOwner, val code: String, val tone: String,
        val sourceId: String, val generation: Long)
    private fun requireDynamicAdmission(admission: DynamicAdmission?) {
        if (admission == null) return
        val valid = appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                appDb.ttsPluginDao.dynamicGeneration() == admission.generation &&
                    exactDynamicSource(admission.code, admission.tone, admission.owner)?.sourceId == admission.sourceId
            }
        })
        if (!valid) throw TtsPluginCancelledException("动态音色来源已变更，请重新选择")
    }

    internal fun <T> withSpeakerPolicyCommit(block: () -> T): T =
        synchronized(speakerPolicyCommitLock, block)

    private fun ensureSpeakerPolicyAllows(route: SpeechRoute, scope: String) {
        if (TtsEngineMetadataStore.pluginSpeakerPlaybackSuppression(
                route.engineValue, route.toneID, explicitSample = scope == SCOPE_SAMPLE
            ) != null
        ) {
            throw NoStackTraceException(
                if (route.toneID.isBlank()) "默认音色不明确，请选择具体可用发音人"
                else "该发音人已停用或从本机目录移除"
            )
        }
    }

    private fun admitSpeakerSynthesis(
        requestId: String,
        route: SpeechRoute,
        scope: String,
        provider: TtsEngineProvider,
        signal: TtsCancellationSignal,
        preparedSpeakerCode: String,
        dynamicAdmission: DynamicAdmission?
    ) {
        fun register() = withSpeakerPolicyCommit {
            requireDynamicAdmission(dynamicAdmission)
            ensureSpeakerPolicyAllows(route, scope)
            activeSyntheses[requestId] = ActiveSynthesis(scope, route.engineValue.lowercase(), provider, signal, preparedSpeakerCode)
        }
        if (dynamicAdmission == null) register()
        else appDb.runInTransaction(Callable { register() })
    }

    private val _pluginsFlow = MutableStateFlow<List<InstalledTtsPluginInfo>>(emptyList())
    val pluginsFlow: StateFlow<List<InstalledTtsPluginInfo>> = _pluginsFlow.asStateFlow()

    private val _catalogVersion = MutableStateFlow(0L)
    val catalogVersion: StateFlow<Long> = _catalogVersion.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var packageReceiverRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart?.trim().orEmpty()
            if (pkg.isEmpty()) return
            pluginIoScope.launch {
                val tracked = synchronized(lock) {
                    pkg in loadedPlugins || _pluginsFlow.value.any { it.packageName == pkg }
                } || runCatching {
                    appDb.ttsPluginDao.getTrust(pkg) != null
                }.getOrDefault(false)
                val resolvesPlugin = runCatching {
                    discoverInstalledPlugins(context).any { it.packageName == pkg }
                }.getOrDefault(false)
                if (tracked || resolvesPlugin) {
                    runCatching { refreshPlugins(notifyReadAloud = true) }
                        .onFailure { AppLog.put("监听插件变更刷新失败: ${it.localizedMessage}", it) }
                }
            }
        }
    }

    fun initialize() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            initialized = true
        }
        registerPackageReceiver()
        pluginIoScope.launch {
            // Open the single IMPORTED gateway on IO; no Android Activity owns it.
            runCatching { FileTtsHostAdapter.ensureReady() }
                .onFailure { AppLog.put("文件 TTS 插件初始化失败") }
        }
        runCatching { refreshPlugins() }
            .onFailure { AppLog.put("TTS 插件初始化失败: ${it.localizedMessage}", it) }
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val context = runCatching { appCtx }.getOrNull() ?: return
        synchronized(lock) {
            if (packageReceiverRegistered) return
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REPLACED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addAction(Intent.ACTION_PACKAGE_CHANGED)
                    addDataScheme("package")
                }
                ContextCompat.registerReceiver(
                    context,
                    packageReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                packageReceiverRegistered = true
            }.onFailure {
                AppLog.putDebug("注册 TTS 插件包变更监听失败: ${it.localizedMessage}", it)
            }
        }
    }

    fun bumpCatalogVersion() {
        _catalogVersion.update { it + 1L }
    }

    /** Read-only installed identity evidence for restore; never loads plugin code. */
    internal fun installedTrustIdentities(context: Context = appCtx): Map<String, String> =
        discoverInstalledPlugins(context).filter { it.apiVersion == TtsPluginContract.API_VERSION && it.certSha256.isNotBlank() }
            .associate { it.packageName to it.certSha256.lowercase() }

    /**
     * Restore can revoke existing authorization, never load a factory or notify
     * playback. Explicit user/normal lifecycle refresh still owns discovery/load.
     */
    internal fun reconcileRestoredTrust(installedIdentities: Map<String,String>) {
        val trust = appDb.ttsPluginDao.allTrust().associateBy { it.packageName }
        // Re-read the PackageManager before keeping a provider live: package
        // replacement could occur between the original proof and DB commit.
        val currentIdentities = runCatching { installedTrustIdentities() }.getOrDefault(emptyMap())
        synchronized(lock) {
            val invalid = loadedPlugins.values.filter { loaded ->
                val local = trust[loaded.packageName]
                local?.enabled != true ||
                    !local.pinnedCertSha256.equals(loaded.certSha256,ignoreCase=true) ||
                    installedIdentities[loaded.packageName]?.equals(loaded.certSha256,ignoreCase=true) != true ||
                    currentIdentities[loaded.packageName]?.equals(loaded.certSha256,ignoreCase=true) != true
            }.map { it.packageName }
            invalid.forEach(::unloadPluginLocked)
            // Preserve already-valid loaded providers and do not claim an unloaded
            // plugin has been loaded. Disabled/mismatched entries lose live codes.
            _pluginsFlow.value = _pluginsFlow.value.map { old ->
                val local = trust[old.packageName]
                when {
                    local?.enabled != true -> old.copy(enabled=false,
                        pinnedCertSha256=local?.pinnedCertSha256.orEmpty(),
                        status=TtsPluginStatus.DISABLED,loadedEngineCodes=emptyList())
                    old.packageName in invalid -> old.copy(
                        enabled=true,pinnedCertSha256=local.pinnedCertSha256,
                        status=TtsPluginStatus.CERT_MISMATCH,loadedEngineCodes=emptyList())
                    else -> old
                }
            }
        }
        bumpCatalogVersion()
    }

    fun refreshPlugins(notifyReadAloud: Boolean = false): List<InstalledTtsPluginInfo> {
        val context = runCatching { appCtx }.getOrNull() ?: return emptyList()
        val discovered = discoverInstalledPlugins(context)
        val trustByPkg = runCatching { appDb.ttsPluginDao.allTrust() }
            .getOrDefault(emptyList())
            .associateBy { it.packageName }

        val updatedInfos = ArrayList<InstalledTtsPluginInfo>(discovered.size)
        synchronized(lock) {
            val discoveredPkgs = discovered.map { it.packageName }.toSet()
            val toUnload = loadedPlugins.keys.filter { pkg ->
                pkg !in discoveredPkgs || trustByPkg[pkg]?.enabled != true
            }
            toUnload.forEach(::unloadPluginLocked)

            for (raw in discovered) {
                val trust = trustByPkg[raw.packageName]
                val enabled = trust?.enabled == true
                val pinnedCert = trust?.pinnedCertSha256.orEmpty()

                val info = when {
                    raw.apiVersion != TtsPluginContract.API_VERSION -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = enabled,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.API_INCOMPATIBLE,
                            errorMessage = "插件 API v${raw.apiVersion} 与宿主 API v${TtsPluginContract.API_VERSION} 不兼容"
                        )
                    }
                    !enabled -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = false,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.DISABLED
                        )
                    }
                    pinnedCert.isBlank() || !pinnedCert.equals(raw.certSha256, ignoreCase = true) -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = true,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.CERT_MISMATCH,
                            errorMessage = "插件签名证书已变化，请重新确认信任"
                        )
                    }
                    else -> {
                        val existing = loadedPlugins[raw.packageName]
                        if (existing != null &&
                            existing.versionCode == raw.versionCode &&
                            runCatching { getPackageInfoWithSignatures(context.packageManager, raw.packageName).lastUpdateTime }
                                .getOrNull() == existing.installedUpdatedAt &&
                            existing.certSha256.equals(raw.certSha256, ignoreCase = true)
                        ) {
                            raw.copy(
                                enabled = true,
                                pinnedCertSha256 = pinnedCert,
                                status = TtsPluginStatus.LOADED,
                                loadedEngineCodes = existing.engineCodes
                            )
                        } else {
                            unloadPluginLocked(raw.packageName)
                            loadPluginLocked(context, raw, pinnedCert)
                        }
                    }
                }
                updatedInfos.add(info)
            }
        }
        _pluginsFlow.value = updatedInfos
        bumpCatalogVersion()
        if (notifyReadAloud) {
            runCatching { ReadAloud.refreshReadAloudClass() }
            runCatching { ReadAloudConfigChangeNotifier.notifyEngine() }
        }
        return updatedInfos
    }

    fun reloadPlugin(packageName: String): InstalledTtsPluginInfo? {
        val codesToCancel = synchronized(lock) {
            val loaded = loadedPlugins[packageName]
            val codes = loaded?.engineCodes.orEmpty()
            unloadPluginLocked(packageName)
            codes
        }
        codesToCancel.forEach(::cancelEngine)
        return refreshPlugins(notifyReadAloud = true).firstOrNull { it.packageName == packageName }
    }

    fun setPluginEnabled(packageName: String, enabled: Boolean): InstalledTtsPluginInfo? {
        val context = runCatching { appCtx }.getOrNull() ?: return null
        val discovered = discoverInstalledPlugins(context).firstOrNull { it.packageName == packageName }
            ?: return null
        if (!enabled) {
            val codes = synchronized(lock) { loadedPlugins[packageName]?.engineCodes.orEmpty() }
            codes.forEach(::cancelEngine)
        }
        val trust = TtsPluginTrust(
            packageName = packageName,
            enabled = enabled,
            pinnedCertSha256 = if (enabled) discovered.certSha256 else "",
            displayName = discovered.displayName,
            versionCode = discovered.versionCode,
            updatedAt = System.currentTimeMillis()
        )
        appDb.ttsPluginDao.upsertTrust(trust)
        return refreshPlugins(notifyReadAloud = true).firstOrNull { it.packageName == packageName }
    }

    data class ResolvedPluginEngine(
        val ownerPackage: String,
        val canonicalEngineCode: String,
        val provider: TtsEngineProvider
    )

    data class ResolvedCustomConfigActivity(
        val packageName: String,
        val activityClass: String,
        val actionLabel: String,
        val description: String
    )

    fun resolveCustomConfigActivity(engineCode: String): ResolvedCustomConfigActivity? {
        val resolved = resolveLoadedEngine(engineCode) ?: return null
        val ownerPkg = resolved.ownerPackage
        val provider = resolved.provider
        val pluginInfo = _pluginsFlow.value.firstOrNull { it.packageName == ownerPkg }
        val rawEntry = if (provider is TtsCustomConfigActivityProvider) {
            runCatching { provider.customConfigEntry(engineCode) }.getOrNull()
        } else {
            null
        }
        val rawClass = rawEntry?.activityClass?.trim().orEmpty()
            .ifBlank { pluginInfo?.configActivityClass?.trim().orEmpty() }
        if (rawClass.isEmpty()) return null
        val fullClass = if (rawClass.startsWith(".")) "$ownerPkg$rawClass" else rawClass
        val label = rawEntry?.actionLabel?.trim().orEmpty().ifBlank { "高级管理" }
        val description = rawEntry?.description?.trim().orEmpty()
        return ResolvedCustomConfigActivity(
            packageName = ownerPkg,
            activityClass = fullClass,
            actionLabel = label,
            description = description
        )
    }

    fun buildCustomConfigIntent(engineCode: String, engineName: String): Intent? {
        val target = resolveCustomConfigActivity(engineCode) ?: return null
        val currentConfigJson = encodeConfigJson(getEngineConfig(engineCode))
        return Intent(TtsPluginContract.ACTION_TTS_PLUGIN_CONFIG).apply {
            setClassName(target.packageName, target.activityClass)
            putExtra(TtsPluginContract.EXTRA_ENGINE_CODE, engineCode)
            putExtra(TtsPluginContract.EXTRA_ENGINE_NAME, engineName)
            putExtra(TtsPluginContract.EXTRA_ENGINE_CONFIG_JSON, currentConfigJson)
        }
    }

    internal fun mergeCustomConfigJson(
        current: Map<String, String>,
        resultJson: String
    ): Map<String, String>? {
        val raw = resultJson.trim()
        if (raw.isEmpty()) return null
        val root = runCatching { JsonParser.parseString(raw) }.getOrNull() ?: return null
        if (!root.isJsonObject) return null
        val merged = LinkedHashMap<String, String>(current)
        for ((k, v) in root.asJsonObject.entrySet()) {
            when {
                v == null || v.isJsonNull -> merged.remove(k)
                v.isJsonPrimitive -> merged[k] = v.asString
                else -> merged[k] = v.toString()
            }
        }
        return merged
    }

    fun applyCustomConfigResult(engineCode: String, resultJson: String): Boolean {
        if (isFileEngineCode(engineCode)) return false
        val merged = mergeCustomConfigJson(getEngineConfig(engineCode), resultJson) ?: return false
        saveEngineConfig(engineCode, merged)
        return true
    }

    // File IDs are never represented as APK package identities.
    fun isFileEngineCode(engineCode: String): Boolean = FileTtsHostIdentity.reserved(engineCode)

    internal fun fileCacheIdentity(engineCode: String): FileTtsCacheIdentity? =
        FileTtsHostAdapter.cacheIdentity(engineCode)

    internal fun filePublicationEpoch(engineCode: String): Long? =
        FileTtsHostAdapter.publicationEpoch(engineCode)

    /** Atomic pair capture for a new playback/preload request; never compose separate generations. */
    internal fun fileAdmissionIdentity(engineCode: String): Pair<FileTtsCacheIdentity, Long>? =
        FileTtsHostAdapter.entry(engineCode)?.takeIf { it.ready }?.let { it.record.cacheIdentity to it.epoch }

    internal fun isFileCacheIdentityCurrent(
        engineCode: String, identity: FileTtsCacheIdentity, publicationEpoch: Long? = null
    ): Boolean = FileTtsHostAdapter.isCurrent(engineCode, identity, publicationEpoch)

    internal fun <T> withFileCacheIdentityCurrent(
        engineCode: String, identity: FileTtsCacheIdentity, publicationEpoch: Long? = null, publish: () -> T
    ): T? = FileTtsHostAdapter.publishIfCurrent(engineCode, identity, publicationEpoch, publish)

    fun resolveLoadedEngine(engineCode: String): ResolvedPluginEngine? {
        if (engineCode.isBlank() || isFileEngineCode(engineCode)) return null
        val key = engineCode.lowercase()
        synchronized(lock) {
            val direct = providerMap[key]
            val owner = providerOwnerPackageMap[key]
            if (direct != null && owner != null) {
                return ResolvedPluginEngine(
                    ownerPackage = owner,
                    canonicalEngineCode = direct.descriptor.engineCode.trim().ifBlank { engineCode.trim() },
                    provider = direct
                )
            }
            // 两阶段跨插件匹配：专用引擎 Provider（含独立离线扩展插件）优先于主插件兜底路由，
            // 彻底消除插件安装/加载顺序对 engineCode 别名解析的影响。
            var fallbackRouterMatch: ResolvedPluginEngine? = null
            for ((pkg, loaded) in loadedPlugins) {
                for (provider in loaded.providers) {
                    val canonical = provider.descriptor.engineCode.trim()
                    if (isFileEngineCode(canonical)) continue
                    val matched = canonical.equals(engineCode, ignoreCase = true) ||
                        provider.supportsEngine(engineCode)
                    if (!matched) continue
                    val resolved = ResolvedPluginEngine(
                        ownerPackage = pkg,
                        canonicalEngineCode = canonical.ifBlank { engineCode.trim() },
                        provider = provider
                    )
                    if (canonical.equals("multitts_router", ignoreCase = true)) {
                        if (fallbackRouterMatch == null) fallbackRouterMatch = resolved
                    } else {
                        return resolved
                    }
                }
            }
            return fallbackRouterMatch
        }
    }

    fun resolveEngineIdentity(engineCode: String): Pair<String, String>? {
        if (isFileEngineCode(engineCode)) return FileTtsHostIdentity.imported(engineCode)
            ?.let { it.plugin.canonicalKey to it.canonicalEngineCode }
        val raw = engineCode.trim()
        if (raw.isEmpty()) return null
        resolveLoadedEngine(raw)?.let { return it.ownerPackage to it.canonicalEngineCode }
        TtsEngineMetadataStore.findKnownOwnerForEngine(raw)?.let { return it }
        return runCatching {
            appDb.ttsPluginDao.getEngine(raw)?.let { engine ->
                engine.sourcePluginId.ifBlank { "unknown" } to engine.engineCode.ifBlank { raw }
            }
        }.getOrNull()
    }

    fun isSubEngineDisabled(packageName: String, engineCode: String): Boolean {
        if (isFileEngineCode(engineCode)) return isEngineManuallyDisabled(engineCode)
        val canonical = synchronized(lock) {
            val loaded = loadedPlugins[packageName]
            loaded?.providers?.firstOrNull {
                it.descriptor.engineCode.equals(engineCode, ignoreCase = true) ||
                    it.supportsEngine(engineCode)
            }?.descriptor?.engineCode?.trim()
        } ?: TtsEngineMetadataStore.knownPluginEngines(packageName)
            .firstOrNull { it.engineCode.equals(engineCode, ignoreCase = true) }?.engineCode
            ?: engineCode.trim()
        return TtsEngineMetadataStore.isPluginEngineDisabled(packageName, canonical)
    }

    fun isEngineManuallyDisabled(engineCode: String): Boolean {
        if (engineCode.isBlank()) return false
        if (isFileEngineCode(engineCode)) return FileTtsHostAdapter.entry(engineCode)?.record?.manuallyDisabled == true
        val resolved = resolveLoadedEngine(engineCode)
        if (resolved != null) {
            return TtsEngineMetadataStore.isPluginEngineDisabled(
                resolved.ownerPackage,
                resolved.canonicalEngineCode
            )
        }
        val known = TtsEngineMetadataStore.findKnownOwnerForEngine(engineCode) ?: return false
        return TtsEngineMetadataStore.isPluginEngineDisabled(known.first, known.second)
    }

    fun setSubEngineEnabled(packageName: String, engineCode: String, enabled: Boolean) {
        require(!isFileEngineCode(engineCode)) { "请在文件插件管理中操作" }
        val (canonical, targetProvider) = synchronized(lock) {
            val loaded = loadedPlugins[packageName]
            val match = loaded?.providers?.firstOrNull {
                it.descriptor.engineCode.equals(engineCode, ignoreCase = true) ||
                    it.supportsEngine(engineCode)
            }
            val code = match?.descriptor?.engineCode?.trim()
                ?: TtsEngineMetadataStore.knownPluginEngines(packageName)
                    .firstOrNull { it.engineCode.equals(engineCode, ignoreCase = true) }?.engineCode
                ?: engineCode.trim()
            code to match
        }
        synchronized(dynamicPublicationLock) {
            dynamicProviderEpoch = Any()
            TtsEngineMetadataStore.setPluginEngineDisabled(
                ownerPackage = packageName,
                canonicalEngineCode = canonical,
                disabled = !enabled
            )
        }
        if (!enabled) {
            cancelEngineOrProvider(canonical, targetProvider)
        }
        bumpCatalogVersion()
        runCatching { ReadAloud.refreshReadAloudClass() }
        runCatching { ReadAloudConfigChangeNotifier.notifyAvailability() }
    }

    fun findProvider(engineCode: String, includeDisabled: Boolean = false): TtsEngineProvider? {
        if (isFileEngineCode(engineCode)) return FileTtsHostAdapter.provider(engineCode, includeDisabled)
        val resolved = resolveLoadedEngine(engineCode) ?: return null
        if (!includeDisabled &&
            TtsEngineMetadataStore.isPluginEngineDisabled(
                resolved.ownerPackage,
                resolved.canonicalEngineCode
            )
        ) {
            return null
        }
        return resolved.provider
    }

    fun getProviderOwnerPackage(engineCode: String): String? {
        if (isFileEngineCode(engineCode)) return null
        return resolveLoadedEngine(engineCode)?.ownerPackage
            ?: TtsEngineMetadataStore.findKnownOwnerForEngine(engineCode)?.first
    }

    fun allProviders(includeDisabled: Boolean = false): List<TtsEngineProvider> {
        val apk = synchronized(lock) {
            if (includeDisabled) providerMap.values.filterNot { isFileEngineCode(it.descriptor.engineCode) }
            else providerMap.entries.mapNotNull { (key, provider) ->
                if (isFileEngineCode(provider.descriptor.engineCode)) return@mapNotNull null
                val owner = providerOwnerPackageMap[key] ?: return@mapNotNull provider
                val canonical = provider.descriptor.engineCode.trim().ifBlank { key }
                if (TtsEngineMetadataStore.isPluginEngineDisabled(owner, canonical)) {
                    null
                } else {
                    provider
                }
            }
        }
        return apk + FileTtsHostAdapter.providers(includeDisabled)
    }

    fun safeAllProviders(includeDisabled: Boolean = false): List<TtsEngineProvider> {
        return runCatching { allProviders(includeDisabled) }.getOrDefault(emptyList())
    }

    fun allImporters(): List<TtsVoicePackImporter> {
        synchronized(lock) {
            val pluginImporters = loadedPlugins.values.flatMap { it.importers }
            return pluginImporters + builtInImporters
        }
    }

    fun maxConcurrency(engineCode: String): Int {
        return findProvider(engineCode, includeDisabled = true)?.descriptor?.maxConcurrency?.coerceIn(1, 8) ?: 1
    }

    fun effectiveConfigFields(engineCode: String): List<TtsRichConfigField> {
        // Generic APK config editor must not read/write managed file plugin config.
        if (isFileEngineCode(engineCode)) return emptyList()
        val provider = findProvider(engineCode, includeDisabled = true) ?: return emptyList()
        return effectiveProviderConfigFields(provider)
    }
    private fun effectiveProviderConfigFields(provider: TtsEngineProvider): List<TtsRichConfigField> {
        if (provider is TtsRichConfigProvider) {
            val rich = runCatching { provider.richConfigFields() }.getOrDefault(emptyList())
            if (rich.isNotEmpty()) return rich
        }
        return provider.descriptor.configFields.map { field ->
            TtsRichConfigField(
                key = field.key,
                label = field.label,
                type = if (field.secret) TtsConfigInputType.SECRET else TtsConfigInputType.TEXT,
                hint = field.hint,
                defaultValue = field.defaultValue,
                required = field.required
            )
        }
    }

    fun missingRequiredConfigFields(
        engineCode: String,
        configOverride: Map<String, String>? = null
    ): List<TtsRichConfigField> {
        val fields = effectiveConfigFields(engineCode)
        if (fields.isEmpty()) return emptyList()
        val values = configOverride ?: getEngineConfig(engineCode)
        return fields.filter { field ->
            field.required && values[field.key]?.trim().isNullOrEmpty()
        }
    }

    fun isPackValid(engineCode: String): Boolean {
        if (isFileEngineCode(engineCode)) return FileTtsHostAdapter.cacheIdentity(engineCode) != null
        val provider = findProvider(engineCode, includeDisabled = true) ?: return false
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val packDir = resolvePackDir(engineCode, engine)
        val requiresPack = engine?.isOffline == true || provider.descriptor.mode == TtsEngineMode.OFFLINE
        if (packDir == null) return !requiresPack
        return runCatching { provider.validatePack(packDir) }.getOrDefault(false)
    }

    /** The provider's supportsEngine is a dispatch rule, not evidence an instance/pack was restored. */
    internal fun playbackResourceFailure(engineCode: String): String? {
        if (isFileEngineCode(engineCode)) return FileTtsHostAdapter.warning(engineCode)
        val resolved = resolveLoadedEngine(engineCode)
            ?: return "对应插件未安装或未启用"
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }
            .getOrElse { return "无法读取本机插件引擎配置" }
        return resourceFailure(engineCode, resolved, engine)
    }

    private fun resourceFailure(
        engineCode: String, resolved: ResolvedPluginEngine, engine: TtsVoicePackEngine?
    ): String? = PluginRouteResources.failure(
        engineCode, resolved.canonicalEngineCode, engine,
        resolvePackDir(engineCode, engine),
        resolved.provider.descriptor.mode == TtsEngineMode.OFFLINE,
        resolved.provider::validatePack
    )


    fun getEngineConfig(engineCode: String): Map<String, String> {
        if (isFileEngineCode(engineCode)) return emptyMap()
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val stored = parseConfigJson(engine?.configJson)
        val defaults = effectiveConfigFields(engineCode)
            .associate { it.key to it.defaultValue }
        return defaults + stored
    }

    internal const val ENGINE_TYPE_PLUGIN_INSTANCE = "plugin_instance"

    internal fun instancePrefixFor(provider: TtsEngineProvider): String? {
        val canonical = provider.descriptor.engineCode.trim().lowercase()
        if (isFileEngineCode(canonical)) return null
        if (canonical.isEmpty() || canonical == "multitts_router") return null
        val candidates = buildList {
            add("${canonical}_")
            if (canonical.startsWith("cloud_")) {
                val short = canonical.removePrefix("cloud_").trim()
                if (short.isNotEmpty()) add("${short}_")
            }
        }
        return candidates.firstOrNull { prefix ->
            runCatching { provider.supportsEngine("${prefix}probe") }.getOrDefault(false)
        }
    }

    internal fun nextInstanceCode(
        provider: TtsEngineProvider,
        existingCodes: Set<String>,
        suffixSupplier: () -> String = { UUID.randomUUID().toString().replace("-", "").take(8) }
    ): String? {
        val prefix = instancePrefixFor(provider) ?: return null
        val existingLower = existingCodes.map { it.lowercase() }.toSet()
        repeat(16) {
            val suffix = suffixSupplier().trim().lowercase().filter { it.isLetterOrDigit() }
            if (suffix.isNotEmpty()) {
                val candidate = "$prefix$suffix"
                if (candidate.lowercase() !in existingLower &&
                    runCatching { provider.supportsEngine(candidate) }.getOrDefault(false)
                ) {
                    return candidate
                }
            }
        }
        return null
    }

    fun supportsCustomInstances(engineCode: String): Boolean {
        val provider = findProvider(engineCode, includeDisabled = true) ?: return false
        return instancePrefixFor(provider) != null
    }

    fun createEngineInstance(
        templateEngineCode: String,
        displayName: String,
        initialConfig: Map<String, String>
    ): TtsVoicePackEngine {
        val provider = findProvider(templateEngineCode, includeDisabled = true)
            ?: throw IllegalStateException("未找到可用的插件引擎：$templateEngineCode")
        val existingCodes = appDb.ttsPluginDao.allEngines().map { it.engineCode }.toSet()
        val newCode = nextInstanceCode(provider, existingCodes)
            ?: throw IllegalStateException("该引擎不支持创建多实例：$templateEngineCode")
        val cleanName = displayName.trim().ifBlank { provider.descriptor.displayName.ifBlank { newCode } }
        val entity = TtsVoicePackEngine(
            engineCode = newCode,
            name = cleanName,
            engineType = ENGINE_TYPE_PLUGIN_INSTANCE,
            packPath = "",
            isOffline = provider.descriptor.mode == TtsEngineMode.OFFLINE,
            configJson = encodeConfigJson(initialConfig),
            sourcePluginId = providerOwnerId(templateEngineCode),
            updatedAt = System.currentTimeMillis()
        )
        appDb.ttsPluginDao.upsertEngine(entity)
        bumpCatalogVersion()
        runCatching { ReadAloud.refreshReadAloudClass() }
        runCatching { ReadAloudConfigChangeNotifier.notifyEngine() }
        return entity
    }

    fun renameEngineInstance(engineCode: String, newName: String) {
        require(!isFileEngineCode(engineCode)) { "请在文件插件管理中操作" }
        val cleanName = newName.trim()
        require(cleanName.isNotEmpty()) { "实例名称不能为空" }
        appDb.ttsPluginDao.updateEngineName(engineCode, cleanName, System.currentTimeMillis())
        bumpCatalogVersion()
        runCatching { ReadAloud.refreshReadAloudClass() }
        runCatching { ReadAloudConfigChangeNotifier.notifyEngine() }
    }

    private fun encodeConfigJson(config: Map<String, String>): String {
        return JsonObject().apply {
            config.forEach { (k, v) -> addProperty(k, v) }
        }.toString()
    }

    fun saveEngineConfig(engineCode: String, config: Map<String, String>) {
        require(!isFileEngineCode(engineCode)) { "请在文件插件管理中操作" }
        val json = encodeConfigJson(config)
        val existing = appDb.ttsPluginDao.getEngine(engineCode)
        val targetCode = existing?.engineCode ?: engineCode
        if (existing != null) {
            appDb.ttsPluginDao.updateEngineConfig(targetCode, json, System.currentTimeMillis())
        } else {
            val provider = findProvider(engineCode, includeDisabled = true)
            appDb.ttsPluginDao.upsertEngine(
                TtsVoicePackEngine(
                    engineCode = targetCode,
                    name = provider?.descriptor?.displayName.orEmpty().ifBlank { targetCode },
                    engineType = "plugin",
                    packPath = TtsVoicePackRepository.enginePackDir(targetCode).absolutePath,
                    isOffline = provider?.descriptor?.mode == TtsEngineMode.OFFLINE,
                    configJson = json,
                    sourcePluginId = providerOwnerId(targetCode),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val provider = findProvider(targetCode, includeDisabled = true)
        if (provider is TtsConfigurableProvider) {
            runCatching { provider.onConfigChanged(getEngineConfig(targetCode)) }
                .onFailure { AppLog.put("通知插件配置变更失败 ($targetCode): ${it.localizedMessage}", it) }
        }
        bumpCatalogVersion()
        runCatching { ReadAloud.refreshReadAloudClass() }
        runCatching { ReadAloudConfigChangeNotifier.notifyEngine() }
    }

    suspend fun checkEngineHealth(
        engineCode: String,
        configOverride: Map<String, String>? = null
    ): TtsEngineHealth {
        if (isFileEngineCode(engineCode)) {
            if (!configOverride.isNullOrEmpty()) return TtsEngineHealth(false, "托管文件插件不允许外部配置覆盖")
            val detail = FileTtsHostAdapter.refreshReadiness(engineCode)
            return TtsEngineHealth(detail == null, detail ?: "文件插件就绪")
        }
        val provider = findProvider(engineCode, includeDisabled = true)
            ?: return TtsEngineHealth(ok = false, message = "未找到可用的 TTS 插件引擎：$engineCode")
        val missing = missingRequiredConfigFields(engineCode, configOverride)
        if (missing.isNotEmpty()) {
            return TtsEngineHealth(
                ok = false,
                message = "缺少必填配置：${missing.joinToString("、") { it.label }}"
            )
        }
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val packDir = resolvePackDir(engineCode, engine)
        val requiresPack = engine?.isOffline == true || provider.descriptor.mode == TtsEngineMode.OFFLINE
        if (requiresPack && packDir == null) {
            return TtsEngineHealth(ok = false, message = "离线引擎尚未导入对应语音包")
        }
        if (packDir != null) {
            val valid = runCatching { provider.validatePack(packDir) }.getOrDefault(false)
            if (!valid) {
                return TtsEngineHealth(ok = false, message = "语音包目录校验未通过：${packDir.name}")
            }
        }
        if (provider !is TtsDiagnosticProvider) {
            val speakerCount = runCatching { appDb.ttsPluginDao.speakersByEngine(engineCode).size }
                .getOrDefault(0)
                .takeIf { it > 0 }
                ?: runCatching { provider.builtInSpeakers().size }.getOrDefault(0)
            val modeLabel = when (provider.descriptor.mode) {
                TtsEngineMode.ONLINE -> "在线"
                TtsEngineMode.OFFLINE -> "离线"
                TtsEngineMode.HYBRID -> "混合"
            }
            return TtsEngineHealth(
                ok = true,
                message = "就绪（$modeLabel · 并发 x${provider.descriptor.maxConcurrency.coerceIn(1, 8)} · $speakerCount 个发言人）"
            )
        }
        val config = configOverride ?: getEngineConfig(engineCode)
        val signal = TtsCancellationSignal()
        val requestId = "diag-${UUID.randomUUID()}"
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        activeSyntheses[requestId] = ActiveSynthesis(SCOPE_DIAGNOSTIC, engineCode.lowercase(), provider, signal)
        return try {
            withTimeout(15_000L) {
                withContext(Dispatchers.IO) {
                    val startMs = System.currentTimeMillis()
                    val result = provider.checkHealth(config, packDir, signal)
                    val elapsed = if (result.latencyMs >= 0L) result.latencyMs else (System.currentTimeMillis() - startMs)
                    result.copy(latencyMs = elapsed)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            TtsEngineHealth(ok = false, message = t.message ?: t.javaClass.simpleName)
        } finally {
            activeSyntheses.remove(requestId)
            handle?.dispose()
        }
    }

    data class DynamicRefreshResult(val received: Int, val accepted: Int, val skipped: Int, val changed: Boolean)
    suspend fun refreshDynamicSpeakers(engineCode: String): DynamicRefreshResult {
        require(!isFileEngineCode(engineCode)) { "文件插件使用清单中的固定音色" }
        val resolved = resolveLoadedEngine(engineCode) ?: throw TtsPluginException("未找到可用的插件")
        val provider = resolved.provider as? TtsDynamicSpeakerProvider
            ?: throw TtsPluginException("该引擎不支持动态刷新音色列表")
        val owner = dynamicOwner(engineCode, resolved)
            ?: throw TtsPluginException("此引擎的动态音色来源尚无法安全核对")
        val pending = appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                val dao = appDb.ttsPluginDao
                val engines = dao.matchingDynamicEngineRows(engineCode)
                val sources = dao.matchingDynamicSources(engineCode)
                require(engines.isEmpty() || DynamicSpeakerCatalogSafety.exactSourceCode(engineCode, engines.map { it.engineCode }))
                require(sources.isEmpty() || DynamicSpeakerCatalogSafety.exactSourceCode(engineCode, sources.map { it.engineCode }))
                val engine = engines.singleOrNull()
                require(ownerCurrent(owner) && ownerMatchesEngine(engineCode, owner, engine) &&
                    dynamicNoPack(engineCode, engine)) { "音源归属或配置不可核对" }
                val generation = checkNotNull(dao.dynamicGeneration())
                val old = dao.dynamicSource(engineCode)?.takeIf { sourceMatches(it, owner) }
                val source = DynamicSpeakerCatalogSafety.SourceIncarnation(old?.sourceId
                    ?: UUID.randomUUID().toString().replace("-", ""))
                val scope = DynamicSpeakerCatalogSafety.Scope(engineCode, owner.pkg, owner.epoch, source,
                    generation, generation, generation)
                legacyReceipts.invalidate(engineCode)
                Triple(dynamicRefreshLeases.begin(scope), scope, engine)
            }
        })
        val (lease, scope, startingEngine) = pending
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause -> if (cause != null) signal.cancel() }
        try {
            val fields = effectiveProviderConfigFields(resolved.provider)
            val config = fields.associate { it.key to it.defaultValue } + parseConfigJson(startingEngine?.configJson)
            if (fields.any { it.required && config[it.key]?.trim().isNullOrEmpty() })
                throw TtsPluginException("引擎缺少必填配置")
            require(dynamicProviderEpoch === owner.epoch &&
                appDb.ttsPluginDao.dynamicGeneration() == scope.catalogRevision) { "插件在刷新期间变更" }
            val fetched = withTimeout(20_000L) {
                coroutineScope {
                    val completed = AtomicBoolean(false)
                    val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { if (!completed.get()) signal.cancel() }
                    }
                    try { withContext(Dispatchers.IO) { provider.fetchSpeakers(config, null, signal) } }
                    finally { completed.set(true); cancellation.cancel() }
                }
            }.map { it.copy(tags = it.tags.toList(), styles = it.styles.toList()) }
            currentCoroutineContext().ensureActive()
            require(fetched.all { it.code.isNotBlank() && it.code == it.code.trim() && it.code.none(Char::isISOControl) &&
                it.defaultSpeed.isFinite() && it.defaultSpeed > 0 && it.defaultPitch.isFinite() && it.defaultPitch > 0 &&
                it.defaultVolume.isFinite() && it.defaultVolume >= 0 } &&
                fetched.map { it.code }.toSet().size == fetched.size) { "插件返回无效或重复音色" }
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val result = appDb.runInTransaction(Callable {
                    withSpeakerPolicyCommit { synchronized(dynamicPublicationLock) {
                        val dao = appDb.ttsPluginDao
                        require(dao.matchingDynamicEngineRows(engineCode).let { it.isEmpty() ||
                            DynamicSpeakerCatalogSafety.exactSourceCode(engineCode, it.map { row -> row.engineCode }) } &&
                            dao.matchingDynamicSources(engineCode).let { it.isEmpty() ||
                            DynamicSpeakerCatalogSafety.exactSourceCode(engineCode, it.map { row -> row.engineCode }) } &&
                            ownerCurrent(owner) && ownerMatchesEngine(engineCode, owner, dao.getEngine(engineCode)) &&
                            dao.getEngine(engineCode) == startingEngine && dynamicNoPack(engineCode, startingEngine) &&
                            dao.dynamicGeneration() == scope.catalogRevision) { "刷新期间音源变更，已保留历史目录" }
                        dynamicRefreshLeases.consume(lease, scope) {
                            val rows = dao.speakersByEngine(engineCode)
                            val current = catalogViewUnderFence(engineCode, owner)
                            val oldSource = dao.dynamicSource(engineCode)?.takeIf { sourceMatches(it, owner) }
                            val known = rows.associateBy { it.code }
                            val verified = current.verified + current.missing
                            val preferences = appCtx.defaultSharedPreferences.all
                            val existingRefs = RestoreMappedReferences.localPluginReference(appDb, engineCode, preferences) ||
                                TtsVoicePackRepository.pluginEngineReferences(engineCode).hasReferences
                            val newCandidates = fetched.filter { it.code !in known }
                            require(!existingRefs || newCandidates.size <= 512) { "有未核对旧绑定，请先缩小音色范围" }
                            val protected = if (!existingRefs) emptySet() else newCandidates.filter {
                                RestoreMappedReferences.localPluginReference(appDb, engineCode, preferences, it.code) ||
                                    TtsVoicePackRepository.pluginEngineReferences(engineCode, it.code).hasReferences
                            }.mapTo(hashSetOf()) { it.code }
                            val accepted = fetched.filter { (it.code !in known || it.code in verified) && it.code !in protected }
                            val plan = DynamicSpeakerCatalogSafety.plan(engineCode, scope.source,
                                DynamicSpeakerCatalogSafety.Baseline(rows, current.missing,
                                    oldSource?.established == true,
                                    oldSource?.let { DynamicSpeakerCatalogSafety.SourceIncarnation(it.sourceId) }, verified),
                                accepted, DynamicSpeakerCatalogSafety.Coverage.UNKNOWN_OR_PARTIAL,
                                emptySet(), dao.allSpeakers().filter { it.engineCode != engineCode }.mapTo(hashSetOf()) { it.id }, protected)
                            if (plan.changed) {
                                if (startingEngine == null) dao.insertRestoredEngine(TtsVoicePackEngine(
                                    engineCode = engineCode, name = engineCode, engineType = "plugin",
                                    note = "", packPath = "", isOffline = false, configJson = "{}",
                                    sourcePluginId = owner.pluginId, updatedAt = System.currentTimeMillis()))
                                plan.upserts.forEach {
                                    if (it.code in known) dao.updateSpeaker(it) else dao.insertDynamicSpeaker(it)
                                }
                                dao.upsertDynamicSource(TtsDynamicCatalogSource(engineCode, scope.source.id,
                                    owner.pkg, owner.pluginId, owner.cert, owner.version, owner.updated, true, true))
                                val finalRows = known + plan.upserts.associateBy { it.code }
                                dao.clearDynamicPresence(engineCode)
                                dao.insertDynamicPresence(plan.verifiedCodes.map {
                                    TtsDynamicCatalogPresence(engineCode, it, scope.source.id, checkNotNull(finalRows[it]).id,
                                        it in plan.providerMissing)
                                })
                                check(dao.advanceDynamicGeneration() == 1)
                            }
                            DynamicRefreshResult(fetched.size, accepted.size, fetched.size - accepted.size, plan.changed)
                        } ?: throw TtsPluginException("已有更新的刷新请求，已保留历史目录")
                    } }
                })
                if (result.changed) { bumpCatalogVersion(); ReadAloudConfigChangeNotifier.notifySpeech() }
                result
            }
        } finally {
            dynamicRefreshLeases.cancel(lease)
            handle?.dispose()
        }
    }

    fun cacheFingerprint(engineCode: String, speakerCode: String): String {
        if (isFileEngineCode(engineCode)) {
            val identity = fileCacheIdentity(engineCode) ?: return "file-unavailable"
            if (!FileTtsHostAdapter.containsSpeaker(engineCode, speakerCode)) return "file-unavailable"
            return identity.cacheKeyPrefix
        }
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val speaker = runCatching {
            if (speakerCode.isNotBlank()) appDb.ttsPluginDao.getSpeaker(engineCode, speakerCode) else null
        }.getOrNull()
        val ownerPkg = getProviderOwnerPackage(engineCode).orEmpty()
        val pluginVersion = _pluginsFlow.value.firstOrNull { it.packageName == ownerPkg }?.versionCode ?: 0L
        val dynamic = dynamicToneProof(engineCode, speakerCode)
        if (dynamic != null && dynamic.status != DynamicVoiceStatus.VERIFIED) return "dynamic-unverified"
        val raw = buildString {
            dynamic?.sourceId?.let { append(it).append('|') }
            append(ownerPkg).append(':').append(pluginVersion)
            append('|').append(engine?.configJson.orEmpty())
            append('|').append(engine?.updatedAt ?: 0L)
            if (speaker != null) {
                append('|').append(speaker.speed)
                append(':').append(speaker.pitch)
                append(':').append(speaker.volume)
                append(':').append(speaker.param)
                append(':').append(speaker.extendUiJson)
            }
        }
        return MD5Utils.md5Encode16(raw)
    }

    fun clearPluginCache(engineCode: String? = null, context: Context = appCtx): Long {
        val root = File(context.cacheDir, "tts_plugin_cache")
        if (!root.exists()) return 0L
        val targets = if (engineCode.isNullOrBlank()) {
            listOf(root)
        } else {
            val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
            listOf(File(root, safe))
        }
        var freed = 0L
        targets.forEach { target ->
            if (target.exists()) {
                freed += directorySize(target)
                runCatching { target.deleteRecursively() }
            }
        }
        if (engineCode.isNullOrBlank()) {
            runCatching { root.mkdirs() }
        }
        return freed
    }

    fun synthesizeToBytes(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null,
        scope: String = SCOPE_READ_ALOUD,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeProviderAttempt: (() -> Unit)? = null
    ): ByteArray = synthesizeToBytesWithReceipt(
        route, text, speechRate, externalCancellation, scope, speedOverride, pitchOverride,
        volumeOverride, resolvedSpeed, maxAttempts,
        beforeProviderAttempt = beforeProviderAttempt
    ).bytes

    internal fun synthesizeToBytesWithReceipt(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null,
        scope: String = SCOPE_READ_ALOUD,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        expectedFileIdentity: FileTtsCacheIdentity? = null,
        expectedFilePublicationEpoch: Long? = null,
        beforeProviderAttempt: (() -> Unit)? = null
    ): HostSynthesisReceipt {
        require(maxAttempts in 1..MAX_RETRY_ATTEMPTS)
        fun requireExpected() {
            if (expectedFileIdentity != null &&
                !isFileCacheIdentityCurrent(route.engineValue, expectedFileIdentity, expectedFilePublicationEpoch)) {
                throw CancellationException("文件插件已变更")
            }
        }
        requireExpected()
        val prepared = try {
            prepareSynthesis(route, text, speechRate, speedOverride, pitchOverride, volumeOverride, resolvedSpeed, scope)
        } catch (failure: Exception) {
            requireExpected()
            throw failure
        }
        val fileEntry = prepared.fileEntry
        if (expectedFileIdentity != null && (fileEntry?.record?.cacheIdentity != expectedFileIdentity ||
            (expectedFilePublicationEpoch != null && fileEntry?.epoch != expectedFilePublicationEpoch))) {
            throw CancellationException("文件插件已变更")
        }
        val signal = externalCancellation ?: TtsCancellationSignal()
        val requestId = prepared.request.requestId
        val provider = prepared.provider
        signal.setOnCancelListener { runCatching { provider.cancel(requestId) } }
        admitSpeakerSynthesis(requestId, route, scope, provider, signal, prepared.request.speakerCode, prepared.dynamicAdmission)
        return try {
            val fileResult = fileEntry?.let { entry ->
                FileTtsHostAdapter.withAttempt(entry, signal) {
                    executeFileWithRetry(provider as FileTtsEngineProvider, prepared.request, signal, entry, maxAttempts, beforeProviderAttempt)
                }
            }
            val audio = fileResult?.audio ?: executeWithRetry(provider, prepared.request, signal, maxAttempts,
                beforeAttempt = { requireDynamicAdmission(prepared.dynamicAdmission) },
                beforeProviderAttempt = beforeProviderAttempt)
            signal.throwIfCancelled()
            val bytes = when (audio) {
                is TtsAudioData.Encoded -> audio.bytes
                is TtsAudioData.Pcm16Mono -> WavHeaderWriter.wrapPcm16MonoAsWav(audio.bytes, audio.sampleRate)
            }
            if (fileEntry != null && !isFileCacheIdentityCurrent(
                    route.engineValue, fileEntry.record.cacheIdentity, fileEntry.epoch)) {
                throw TtsPluginCancelledException("文件插件已变更")
            }
            HostSynthesisReceipt(bytes, fileResult?.cacheIdentity, fileEntry?.epoch)
        } catch (e: TtsPluginCancelledException) {
            throw CancellationException(e.message ?: "TTS plugin synthesis cancelled", e)
        } finally {
            activeSyntheses.remove(requestId)
        }
    }

    fun synthesizeToFile(
        targetFile: File,
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null,
        scope: String = SCOPE_READ_ALOUD,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeProviderAttempt: (() -> Unit)? = null
    ): Boolean {
        val receipt = synthesizeToBytesWithReceipt(
            route = route,
            text = text,
            speechRate = speechRate,
            externalCancellation = externalCancellation,
            scope = scope,
            speedOverride = speedOverride,
            pitchOverride = pitchOverride,
            volumeOverride = volumeOverride,
            resolvedSpeed = resolvedSpeed,
            maxAttempts = maxAttempts,
            beforeProviderAttempt = beforeProviderAttempt
        )
        val bytes = receipt.bytes
        if (bytes.isEmpty()) return false
        val parent = targetFile.parentFile?.apply { mkdirs() }
        val tempFile = File(parent, ".${targetFile.name}.${UUID.randomUUID()}.tmp")
        return try {
            tempFile.writeBytes(bytes)
            if (receipt.fileIdentity != null) {
                withFileCacheIdentityCurrent(route.engineValue, receipt.fileIdentity, receipt.filePublicationEpoch) {
                    // Never write directly into a managed file final path on failed atomic rename.
                    tempFile.renameTo(targetFile)
                } ?: throw CancellationException("文件插件已变更")
            } else {
                if (!tempFile.renameTo(targetFile)) {
                    targetFile.writeBytes(bytes)
                    tempFile.delete()
                }
                targetFile.exists() && targetFile.length() > 0L
            }
        } finally {
            tempFile.delete()
        }
    }

    fun synthesizeToStream(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null,
        scope: String = SCOPE_READ_ALOUD,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeProviderAttempt: (() -> Unit)? = null
    ): InputStream {
        require(maxAttempts in 1..MAX_RETRY_ATTEMPTS)
        if (isFileEngineCode(route.engineValue)) {
            val receipt = synthesizeToBytesWithReceipt(route, text, speechRate, externalCancellation, scope,
                resolvedSpeed = resolvedSpeed, maxAttempts = maxAttempts, beforeProviderAttempt = beforeProviderAttempt)
            val identity = requireNotNull(receipt.fileIdentity)
            return withFileCacheIdentityCurrent(route.engineValue, identity, receipt.filePublicationEpoch) {
                ByteArrayInputStream(receipt.bytes)
            } ?: throw CancellationException("文件插件已变更")
        }
        val prepared = prepareSynthesis(route, text, speechRate, null, null, null, resolvedSpeed, scope)
        val provider = prepared.provider
        if (provider !is TtsStreamingEngineProvider) {
            val bytes = synthesizeToBytes(route, text, speechRate, externalCancellation, scope,
                resolvedSpeed = resolvedSpeed, maxAttempts = maxAttempts, beforeProviderAttempt = beforeProviderAttempt)
            return ByteArrayInputStream(bytes)
        }
        val signal = externalCancellation ?: TtsCancellationSignal()
        val requestId = prepared.request.requestId
        signal.setOnCancelListener { runCatching { provider.cancel(requestId) } }
        val stream = StreamingAudioInputStream(signal)
        admitSpeakerSynthesis(requestId, route, scope, provider, signal, prepared.request.speakerCode, prepared.dynamicAdmission)
        pluginIoScope.launch {
            val isRawPcm = AtomicBoolean(false)
            val pcmRate = intArrayOf(prepared.request.sampleRate.coerceAtLeast(8000))
            val pcmHeaderSent = AtomicBoolean(false)
            val pcmBytesWritten = AtomicLong(0L)
            val sink = object : TtsAudioStreamSink {
                override fun onAudioHeader(mimeType: String, sampleRate: Int, isRawPcm16Mono: Boolean) {
                    isRawPcm.set(isRawPcm16Mono)
                    if (sampleRate > 0) pcmRate[0] = sampleRate
                }

                override fun onAudioChunk(bytes: ByteArray, offset: Int, length: Int) {
                    signal.throwIfCancelled()
                    if (length <= 0) return
                    if (isRawPcm.get()) {
                        if (pcmBytesWritten.addAndGet(length.toLong()) > MAX_STREAM_PCM_BYTES) {
                            throw TtsPluginException("流式 PCM 音频超过 32 MiB 上限")
                        }
                        if (pcmHeaderSent.compareAndSet(false, true)) {
                            stream.push(WavHeaderWriter.createStreamingPcm16MonoHeader(pcmRate[0]))
                        }
                    }
                    stream.push(bytes, offset, length)
                }

                override fun onComplete() {
                    stream.complete()
                }
            }
            try {
                requireDynamicAdmission(prepared.dynamicAdmission)
                signal.throwIfCancelled()
                beforeProviderAttempt?.invoke()
                provider.synthesizeStream(prepared.request, sink, signal)
                stream.complete()
            } catch (t: Throwable) {
                stream.fail(t)
            } finally {
                activeSyntheses.remove(requestId)
            }
        }
        return stream
    }

    suspend fun synthesizeToFileSuspend(
        targetFile: File,
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        scope: String = SCOPE_READ_ALOUD,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeProviderAttempt: (() -> Unit)? = null
    ): Boolean {
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        return try {
            withContext(Dispatchers.IO) {
                synthesizeToFile(
                    targetFile = targetFile,
                    route = route,
                    text = text,
                    speechRate = speechRate,
                    externalCancellation = signal,
                    scope = scope,
                    speedOverride = speedOverride,
                    pitchOverride = pitchOverride,
                    volumeOverride = volumeOverride,
                    resolvedSpeed = resolvedSpeed,
                    maxAttempts = maxAttempts,
                    beforeProviderAttempt = beforeProviderAttempt
                )
            }
        } finally {
            handle?.dispose()
        }
    }

    suspend fun synthesizeToStreamSuspend(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        scope: String = SCOPE_READ_ALOUD,
        resolvedSpeed: Float? = null,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeProviderAttempt: (() -> Unit)? = null
    ): InputStream {
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        return try {
            withContext(Dispatchers.IO) {
                synthesizeToStream(
                    route = route,
                    text = text,
                    speechRate = speechRate,
                    externalCancellation = signal,
                    scope = scope,
                    resolvedSpeed = resolvedSpeed,
                    maxAttempts = maxAttempts,
                    beforeProviderAttempt = beforeProviderAttempt
                )
            }
        } finally {
            handle?.dispose()
        }
    }

    fun cancelAll() {
        cancelMatching { true }
    }

    fun cancelScope(scope: String) {
        cancelMatching { it.scope == scope }
    }

    internal fun hasActiveReadAloudSynthesis(engineCode: String): Boolean =
        activeSyntheses.values.any { it.scope == SCOPE_READ_ALOUD && it.engineCodeLower == engineCode.lowercase() }

    internal fun hasActivePluginSpeakerSynthesis(engineCode: String, speakerCode: String): Boolean =
        activeSyntheses.values.any {
            it.engineCodeLower == engineCode.lowercase() &&
                (it.speakerCode.isBlank() || it.speakerCode == speakerCode)
        }

    internal fun cancelExactEngine(engineCode: String) {
        cancelMatching { it.engineCodeLower == engineCode.lowercase() }
    }

    fun cancelEngine(engineCode: String) {
        val key = engineCode.lowercase()
        val resolvedProvider = resolveLoadedEngine(engineCode)?.provider
        cancelMatching {
            it.engineCodeLower == key || (resolvedProvider != null && it.provider === resolvedProvider)
        }
    }

    private fun cancelEngineOrProvider(engineCode: String, provider: TtsEngineProvider?) {
        val key = engineCode.lowercase()
        cancelMatching {
            it.engineCodeLower == key || (provider != null && it.provider === provider)
        }
    }

    private fun cancelMatching(predicate: (ActiveSynthesis) -> Boolean) {
        val entries = activeSyntheses.entries.toList()
        entries.forEach { (requestId, active) ->
            if (predicate(active)) {
                active.signal.cancel()
                runCatching { active.provider.cancel(requestId) }
            }
        }
    }

    private fun executeWithRetry(
        provider: TtsEngineProvider,
        request: TtsSynthesisRequest,
        signal: TtsCancellationSignal,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        beforeAttempt: () -> Unit = {},
        beforeProviderAttempt: (() -> Unit)? = null
    ): TtsAudioData {
        var attempt = 0
        while (true) {
            signal.throwIfCancelled()
            beforeAttempt()
            signal.throwIfCancelled()
            // SDK dispatch may have sent a request; this callback is NOT wire/cost evidence.
            // A caller veto (exception) escapes before any dispatch or host retry.
            beforeProviderAttempt?.invoke()
            try {
                return provider.synthesize(request, signal).also { beforeAttempt() }
            } catch (cancelled: TtsPluginCancelledException) {
                throw cancelled
            } catch (e: LinkageError) {
                throw TtsPluginException(
                    "插件原生库或接口链接失败：${e.message ?: e.javaClass.simpleName}",
                    e,
                    retryable = false
                )
            } catch (e: TtsPluginException) {
                attempt++
                if (!e.retryable || signal.isCancelled || attempt >= maxAttempts) {
                    throw e
                }
                val delayMs = RETRY_DELAYS_MS.getOrElse(attempt - 1) { RETRY_DELAYS_MS.last() }
                sleepInterruptibly(delayMs, signal)
            }
        }
    }

    private fun executeFileWithRetry(
        provider: FileTtsEngineProvider,
        request: TtsSynthesisRequest,
        signal: TtsCancellationSignal,
        entry: FileTtsHostRegistry.Entry,
        maxAttempts: Int,
        beforeProviderAttempt: (() -> Unit)? = null
    ): FileTtsSynthesisResult {
        var attempt = 0
        while (true) {
            signal.throwIfCancelled()
            if (!isFileCacheIdentityCurrent(request.engineCode, entry.record.cacheIdentity, entry.epoch)) {
                throw TtsPluginCancelledException("文件插件已变更")
            }
            signal.throwIfCancelled()
            beforeProviderAttempt?.invoke()
            try {
                val receipt = provider.synthesizeWithMetadata(request, signal)
                signal.throwIfCancelled()
                if (receipt.cacheIdentity != entry.record.cacheIdentity ||
                    !isFileCacheIdentityCurrent(request.engineCode, receipt.cacheIdentity, entry.epoch)) {
                    throw TtsPluginCancelledException("文件插件已变更")
                }
                return receipt
            } catch (cancelled: TtsPluginCancelledException) {
                throw cancelled
            } catch (e: TtsPluginException) {
                attempt++
                if (!e.retryable || signal.isCancelled || attempt >= maxAttempts) throw e
                sleepInterruptibly(RETRY_DELAYS_MS.getOrElse(attempt - 1) { RETRY_DELAYS_MS.last() }, signal)
            }
        }
    }

    private fun sleepInterruptibly(delayMs: Long, signal: TtsCancellationSignal) {
        var remaining = delayMs
        while (remaining > 0L) {
            signal.throwIfCancelled()
            val step = minOf(remaining, 50L)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw TtsPluginCancelledException()
            }
            remaining -= step
        }
    }

    internal fun synthesisBaseSpeed(route: SpeechRoute): Float {
        if (isFileEngineCode(route.engineValue)) return FileTtsHostAdapter.entry(route.engineValue)
            ?.speakers?.firstOrNull { it.code == route.toneID }?.defaultSpeed ?: 1f
        if (route.toneID.isBlank()) return 1f
        val stored = appDb.ttsPluginDao.getSpeaker(route.engineValue, route.toneID)
        return stored?.speed ?: runCatching {
            findProvider(route.engineValue)?.builtInSpeakers()?.firstOrNull { it.code == route.toneID }?.defaultSpeed
        }.getOrNull() ?: 1f
    }

    private fun prepareSynthesis(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        speedOverride: Float?,
        pitchOverride: Float?,
        volumeOverride: Float?,
        resolvedSpeed: Float?,
        scope: String
    ): PreparedSynthesis {
        val engineCode = route.engineValue
        // Explicit user audition may test a disabled voice; normal playback, AI
        // and other synthesis must respect the local policy. Removed voices first
        // need restoration. Already-started streams/cues are not cancelled.
        ensureSpeakerPolicyAllows(route, scope)
        if (isFileEngineCode(engineCode)) {
            require(route.engineType == SpeechRoute.ENGINE_PLUGIN) { "文件插件需要明确的插件音色路由" }
            val entry = FileTtsHostAdapter.entry(engineCode)?.takeIf { it.ready }
                ?: throw NoStackTraceException("文件插件不可用或未完成配置")
            val provider = checkNotNull(entry.provider)
            val speaker = entry.speakers.singleOrNull { it.code == route.toneID }
                ?.takeIf { FileTtsHostIdentity.exactSpeaker(engineCode, route.toneID) }
                ?: throw NoStackTraceException("请选用当前文件插件的具体音色")
            val request = TtsSynthesisRequest(
                requestId = UUID.randomUUID().toString(), engineCode = engineCode,
                speakerCode = speaker.code, speakerName = speaker.name, speakerParam = speaker.param,
                emotionTag = route.emotionTag, emotionName = route.emotionName,
                extendParams = buildExtendParams(null, speaker, route),
                text = text,
                speed = resolvedSpeed?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3.0f)
                    ?: ((speechRate / 10f).coerceIn(0.25f, 3.0f) * (speedOverride ?: speaker.defaultSpeed)).coerceIn(0.25f, 3.0f),
                pitch = (pitchOverride ?: speaker.defaultPitch).coerceIn(0.25f, 3.0f),
                volume = (volumeOverride ?: speaker.defaultVolume).coerceIn(0.1f, 3.0f),
                sampleRate = speaker.sampleRate, locale = speaker.locale,
                packDir = null, engineConfig = emptyMap()
            )
            return PreparedSynthesis(provider, request, entry)
        }
        val resolved = resolveLoadedEngine(engineCode)
            ?: throw NoStackTraceException("未找到可用的 TTS 插件引擎：$engineCode（请检查插件是否已安装并启用）")
        if (TtsEngineMetadataStore.isPluginEngineDisabled(
                resolved.ownerPackage,
                resolved.canonicalEngineCode
            )
        ) {
            throw NoStackTraceException("插件引擎已停用：$engineCode")
        }
        val provider = resolved.provider
        val engineEntity = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }
            .getOrElse { throw NoStackTraceException("无法读取本机插件引擎配置：$engineCode") }
        resourceFailure(engineCode, resolved, engineEntity)?.let { detail ->
            throw NoStackTraceException(detail)
        }
        val missing = missingRequiredConfigFields(engineCode)
        if (missing.isNotEmpty()) throw NoStackTraceException("引擎缺少必填配置：$engineCode")
        val dynamicOwner = dynamicOwner(engineCode, resolved)
        val dynamicAdmission = appDb.runInTransaction(Callable {
            synchronized(dynamicPublicationLock) {
                if (provider !is TtsDynamicSpeakerProvider && appDb.ttsPluginDao.matchingDynamicSources(engineCode).isEmpty()) null
                else {
                    val source = exactDynamicSource(engineCode, route.toneID, dynamicOwner)
                    if (source == null || dynamicOwner == null)
                        throw NoStackTraceException("动态音色来源未核对，请选择已核对音色")
                    DynamicAdmission(dynamicOwner, engineCode, route.toneID, source.sourceId,
                        checkNotNull(appDb.ttsPluginDao.dynamicGeneration()))
                }
            }
        })
        val speakerEntity = runCatching {
            if (route.toneID.isNotBlank()) appDb.ttsPluginDao.getSpeaker(engineCode, route.toneID) else null
        }.getOrNull()
        if (dynamicAdmission != null && (speakerEntity == null ||
            !LegacyDynamicVoiceReview.styleAllowed(speakerEntity, route.emotionTag))) {
            throw NoStackTraceException("动态音色不支持此风格")
        }
        val builtInSpeaker = if (dynamicAdmission == null && speakerEntity == null && route.toneID.isNotBlank()) {
            runCatching { provider.builtInSpeakers().firstOrNull { it.code == route.toneID } }.getOrNull()
        } else {
            null
        }
        val packDir = if (dynamicAdmission != null) null else resolvePackDir(engineCode, engineEntity)
        val speakerSpeed = speedOverride ?: speakerEntity?.speed ?: builtInSpeaker?.defaultSpeed ?: 1.0f
        val rateFactor = (speechRate / 10f).coerceIn(0.25f, 3.0f)
        val extendParams = buildExtendParams(speakerEntity, builtInSpeaker, route)
        val request = TtsSynthesisRequest(
            requestId = UUID.randomUUID().toString(),
            engineCode = engineCode,
            speakerCode = route.toneID.ifBlank { speakerEntity?.code.orEmpty() },
            speakerName = route.speakerName.ifBlank { speakerEntity?.name.orEmpty() },
            speakerParam = speakerEntity?.param ?: builtInSpeaker?.param.orEmpty(),
            emotionTag = route.emotionTag,
            emotionName = route.emotionName,
            extendParams = extendParams,
            text = text,
            speed = resolvedSpeed?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3.0f)
                ?: (rateFactor * speakerSpeed).coerceIn(0.25f, 3.0f),
            pitch = (pitchOverride ?: speakerEntity?.pitch ?: builtInSpeaker?.defaultPitch ?: 1.0f)
                .coerceIn(0.25f, 3.0f),
            volume = (volumeOverride ?: speakerEntity?.volume ?: builtInSpeaker?.defaultVolume ?: 1.0f)
                .coerceIn(0.1f, 3.0f),
            sampleRate = speakerEntity?.sampleRate ?: builtInSpeaker?.sampleRate ?: 24000,
            locale = speakerEntity?.locale ?: builtInSpeaker?.locale ?: "zh-CN",
            packDir = packDir,
            engineConfig = getEngineConfig(engineCode)
        )
        requireDynamicAdmission(dynamicAdmission)
        return PreparedSynthesis(provider, request, dynamicAdmission = dynamicAdmission)
    }

    private fun resolvePackDir(engineCode: String, engineEntity: TtsVoicePackEngine?): File? {
        val fromDb = engineEntity?.packPath
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.isDirectory }
        if (fromDb != null) return fromDb
        return runCatching {
            TtsVoicePackRepository.enginePackDir(engineCode).takeIf { it.exists() && it.isDirectory }
        }.getOrNull()
    }

    private fun providerOwnerId(engineCode: String): String {
        synchronized(lock) {
            return providerOwnerMap[engineCode.lowercase()].orEmpty()
        }
    }

    private fun loadPluginLocked(
        hostContext: Context,
        raw: InstalledTtsPluginInfo,
        pinnedCert: String
    ): InstalledTtsPluginInfo {
        return try {
            val pm = hostContext.packageManager
            val installedBefore = getPackageInfoWithSignatures(pm, raw.packageName)
            val appInfo = pm.getApplicationInfo(raw.packageName, 0)
            val pluginContext = hostContext.createPackageContext(
                raw.packageName,
                Context.CONTEXT_IGNORE_SECURITY
            )
            // Parent MUST be TtsPluginFactory's ClassLoader so API classes are identical across boundary.
            val classLoader = PathClassLoader(
                appInfo.sourceDir,
                appInfo.nativeLibraryDir,
                TtsPluginFactory::class.java.classLoader
            )
            val clazz = classLoader.loadClass(raw.factoryClass)
            val instance = clazz.getDeclaredConstructor().newInstance()
            val factory = instance as? TtsPluginFactory
                ?: throw IllegalStateException("入口类未实现 TtsPluginFactory: ${raw.factoryClass}")
            if (factory.apiVersion != TtsPluginContract.API_VERSION) {
                return raw.copy(
                    enabled = true,
                    pinnedCertSha256 = pinnedCert,
                    status = TtsPluginStatus.API_INCOMPATIBLE,
                    errorMessage = "入口类 API v${factory.apiVersion} 与宿主 API v${TtsPluginContract.API_VERSION} 不兼容"
                )
            }

            val hostBridge = TtsPluginHostImpl(hostContext, pluginContext)
            val providers = factory.createProviders(hostBridge)
            val importers = factory.createPackImporters(hostBridge)
            require(getPackageInfoWithSignatures(pm, raw.packageName).lastUpdateTime == installedBefore.lastUpdateTime) {
                "插件在加载期间变更"
            }
            synchronized(dynamicPublicationLock) { dynamicProviderEpoch = Any() }
            val loadedCodes = ArrayList<String>(providers.size)
            providers.forEach { provider ->
                val code = provider.descriptor.engineCode.trim()
                if (code.isNotEmpty() && !isFileEngineCode(code)) {
                    val key = code.lowercase()
                    providerMap[key] = provider
                    providerOwnerMap[key] = factory.pluginId
                    providerOwnerPackageMap[key] = raw.packageName
                    loadedCodes.add(code)
                }
            }
            loadedPlugins[raw.packageName] = LoadedPlugin(
                packageName = raw.packageName,
                pluginId = factory.pluginId,
                versionCode = raw.versionCode,
                certSha256 = raw.certSha256,
                installedUpdatedAt = installedBefore.lastUpdateTime,
                factoryClass = raw.factoryClass,
                providers = providers,
                importers = importers,
                engineCodes = loadedCodes
            )
            TtsEngineMetadataStore.recordKnownPluginEngines(
                ownerPackage = raw.packageName,
                engines = providers.mapNotNull { provider ->
                    val code = provider.descriptor.engineCode.trim()
                    if (code.isEmpty() || isFileEngineCode(code)) return@mapNotNull null
                    KnownPluginEngine(
                        engineCode = code,
                        displayName = provider.descriptor.displayName.ifBlank { code },
                        mode = when (provider.descriptor.mode) {
                            TtsEngineMode.OFFLINE -> "offline"
                            TtsEngineMode.HYBRID -> "hybrid"
                            else -> "online"
                        },
                        maxConcurrency = provider.descriptor.maxConcurrency.coerceIn(1, 8)
                    )
                }
            )
            raw.copy(
                enabled = true,
                pinnedCertSha256 = pinnedCert,
                status = TtsPluginStatus.LOADED,
                loadedEngineCodes = loadedCodes
            )
        } catch (t: Throwable) {
            AppLog.put("加载 TTS 插件失败 (${raw.packageName}): ${t.localizedMessage}", t)
            raw.copy(
                enabled = true,
                pinnedCertSha256 = pinnedCert,
                status = TtsPluginStatus.LOAD_ERROR,
                errorMessage = t.message ?: t.javaClass.simpleName
            )
        }
    }

    private fun unloadPluginLocked(packageName: String) {
        val loaded = loadedPlugins[packageName] ?: return
        synchronized(dynamicPublicationLock) { dynamicProviderEpoch = Any() }
        loadedPlugins.remove(packageName)
        loaded.engineCodes.forEach { code ->
            val key = code.lowercase()
            if (providerOwnerMap[key] == loaded.pluginId && providerOwnerPackageMap[key] == loaded.packageName) {
                providerMap.remove(key)
                providerOwnerMap.remove(key)
                providerOwnerPackageMap.remove(key)
                // Restore another still-loaded plugin that registered the same engine code, if any.
                val replacement = loadedPlugins.values.lastOrNull { other ->
                    other.providers.any { it.descriptor.engineCode.equals(code, ignoreCase = true) }
                }
                if (replacement != null) {
                    val repProvider = replacement.providers.lastOrNull {
                        it.descriptor.engineCode.equals(code, ignoreCase = true)
                    }
                    if (repProvider != null) {
                        providerMap[key] = repProvider
                        providerOwnerMap[key] = replacement.pluginId
                        providerOwnerPackageMap[key] = replacement.packageName
                    }
                }
            }
        }
        loaded.providers.forEach { provider ->
            runCatching { provider.release() }
        }
    }

    private fun discoverInstalledPlugins(context: Context): List<InstalledTtsPluginInfo> {
        val pm = context.packageManager
        val intent = Intent(TtsPluginContract.ACTION_TTS_PLUGIN)
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
        }
        val seen = HashSet<String>()
        val results = ArrayList<InstalledTtsPluginInfo>()
        for (ri in resolveInfos) {
            val serviceInfo = ri.serviceInfo ?: continue
            val pkg = serviceInfo.packageName ?: continue
            if (!seen.add(pkg)) continue
            val pkgInfo = runCatching {
                getPackageInfoWithSignatures(pm, pkg)
            }.getOrNull() ?: continue
            val appMeta = pkgInfo.applicationInfo?.metaData
            val svcMeta = serviceInfo.metaData
            val rawFactoryClass = svcMeta?.getString(TtsPluginContract.META_FACTORY_CLASS)
                ?: appMeta?.getString(TtsPluginContract.META_FACTORY_CLASS)
                ?: continue
            val factoryClass = if (rawFactoryClass.startsWith(".")) "$pkg$rawFactoryClass" else rawFactoryClass
            val apiVersion = svcMeta?.getInt(TtsPluginContract.META_API_VERSION, -1)
                ?.takeIf { it > 0 }
                ?: appMeta?.getInt(TtsPluginContract.META_API_VERSION, -1)
                ?: -1
            val displayName = svcMeta?.getString(TtsPluginContract.META_DISPLAY_NAME)
                ?: appMeta?.getString(TtsPluginContract.META_DISPLAY_NAME)
                ?: pkgInfo.applicationInfo?.loadLabel(pm)?.toString()
                ?: pkg
            val description = svcMeta?.getString(TtsPluginContract.META_DESCRIPTION)
                ?: appMeta?.getString(TtsPluginContract.META_DESCRIPTION)
                ?: ""
            val rawConfigActivity = svcMeta?.getString(TtsPluginContract.META_CONFIG_ACTIVITY)
                ?: appMeta?.getString(TtsPluginContract.META_CONFIG_ACTIVITY)
                ?: ""
            val configActivityClass = if (rawConfigActivity.startsWith(".")) {
                "$pkg$rawConfigActivity"
            } else {
                rawConfigActivity.trim()
            }
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val certSha256 = computeCertSha256(pkgInfo)
            results.add(
                InstalledTtsPluginInfo(
                    packageName = pkg,
                    displayName = displayName,
                    description = description,
                    versionName = pkgInfo.versionName.orEmpty(),
                    versionCode = versionCode,
                    apiVersion = apiVersion,
                    factoryClass = factoryClass,
                    certSha256 = certSha256,
                    enabled = false,
                    pinnedCertSha256 = "",
                    status = TtsPluginStatus.DISABLED,
                    configActivityClass = configActivityClass
                )
            )
        }
        return results
    }

    private fun getPackageInfoWithSignatures(pm: PackageManager, packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(
                    (PackageManager.GET_META_DATA or PackageManager.GET_SIGNING_CERTIFICATES).toLong()
                )
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_META_DATA or PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_META_DATA or PackageManager.GET_SIGNATURES)
        }
    }

    private fun computeCertSha256(pkgInfo: PackageInfo): String {
        val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return ""
            val signers = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            signers?.firstOrNull()?.toByteArray() ?: return ""
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.firstOrNull()?.toByteArray() ?: return ""
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildExtendParams(
        speakerEntity: TtsVoicePackSpeaker?,
        builtInSpeaker: TtsSpeakerDescriptor?,
        route: SpeechRoute
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        merged.putAll(MultiTtsYamlParser.parseExtendDefaultsJson(speakerEntity?.extendUiJson))
        val speakerOnline = speakerEntity?.isOnline ?: builtInSpeaker?.isOnline
        if (speakerOnline != null) {
            merged["_speaker_is_online"] = speakerOnline.toString()
        }
        if (route.emotionTag.isNotBlank()) {
            val paramKey = when {
                speakerEntity != null -> parseStylesJson(speakerEntity.stylesJson)
                    .firstOrNull { it.code == route.emotionTag }?.paramKey
                builtInSpeaker != null -> builtInSpeaker.styles
                    .firstOrNull { it.code == route.emotionTag }?.paramKey
                else -> null
            } ?: "style"
            merged[paramKey] = route.emotionTag
        }
        return merged
    }

    internal fun parseStylesJson(stylesJson: String?): List<TtsVoiceStyle> {
        val raw = stylesJson?.trim().orEmpty()
        if (raw.isEmpty() || raw == "[]") return emptyList()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyList()
            buildList {
                for (elem in root.asJsonArray) {
                    if (!elem.isJsonObject) continue
                    val obj = elem.asJsonObject
                    val code = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    val paramKey = obj.get("paramKey")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                        .ifBlank { "style" }
                    if (code.isNotEmpty() && name.isNotEmpty()) {
                        add(TtsVoiceStyle(code = code, name = name, paramKey = paramKey))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseConfigJson(json: String?): Map<String, String> {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "{}") return emptyMap()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonObject) return emptyMap()
            val map = LinkedHashMap<String, String>()
            for ((k, v) in root.asJsonObject.entrySet()) {
                if (v != null && v.isJsonPrimitive) {
                    map[k] = v.asString
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun directorySize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.listFiles().orEmpty().forEach { child ->
            total += directorySize(child)
        }
        return total
    }

    private data class PreparedSynthesis(
        val provider: TtsEngineProvider,
        val request: TtsSynthesisRequest,
        val fileEntry: FileTtsHostRegistry.Entry? = null,
        val dynamicAdmission: DynamicAdmission? = null
    )

    private class ActiveSynthesis(
        val scope: String,
        val engineCodeLower: String,
        val provider: TtsEngineProvider,
        val signal: TtsCancellationSignal,
        val speakerCode: String = ""
    )

    private class TtsPluginHostImpl(
        override val hostContext: Context,
        override val pluginContext: Context
    ) : TtsPluginHost {
        override val apiVersion: Int = TtsPluginContract.API_VERSION
        override val apiMinorVersion: Int = TtsPluginContract.API_MINOR_VERSION
        override val capabilities: Set<String> = setOf(
            TtsPluginContract.CAP_WEBSOCKET,
            TtsPluginContract.CAP_HTTP_DETAILED,
            TtsPluginContract.CAP_STREAMING,
            TtsPluginContract.CAP_DIAGNOSTICS,
            TtsPluginContract.CAP_DYNAMIC_SPEAKERS,
            TtsPluginContract.CAP_RICH_CONFIG,
            TtsPluginContract.CAP_CONFIG_LISTENER,
            TtsPluginContract.CAP_CONFIG_ACTIVITY
        )
        override val httpBridge: TtsHttpBridge = OkHttpTtsHttpBridge()
        override val webSocketBridge: TtsWebSocketBridge = OkHttpTtsWebSocketBridge()

        override fun getEngineDataDir(engineCode: String): File {
            val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
            return File(hostContext.filesDir, "tts_plugin_data/$safe").apply { mkdirs() }
        }

        override fun getEngineCacheDir(engineCode: String): File {
            val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
            return File(hostContext.cacheDir, "tts_plugin_cache/$safe").apply { mkdirs() }
        }

        override fun getPackDir(engineCode: String): File? {
            if (isFileEngineCode(engineCode)) return null
            val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
            return resolvePackDir(engineCode, engine)
        }

        override fun getEngineConfig(engineCode: String): Map<String, String> {
            return TtsPluginManager.getEngineConfig(engineCode)
        }

        override fun log(level: Int, tag: String, message: String, throwable: Throwable?) {
            if (level >= Log.ERROR) {
                AppLog.put("[$tag] $message", throwable)
            } else {
                AppLog.putDebug("[$tag] $message", throwable)
            }
        }
    }

    private class LoadedPlugin(
        val packageName: String,
        val pluginId: String,
        val versionCode: Long,
        val certSha256: String,
        val installedUpdatedAt: Long,
        val factoryClass: String,
        val providers: List<TtsEngineProvider>,
        val importers: List<TtsVoicePackImporter>,
        val engineCodes: List<String>
    )
}
