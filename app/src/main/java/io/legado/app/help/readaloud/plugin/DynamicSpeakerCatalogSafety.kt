package io.legado.app.help.readaloud.plugin

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import java.util.Collections
import java.util.Locale

/**
 * Plan an additive dynamic catalog update without converting provider absence into
 * a user suppression policy. Legacy fetchSpeakers() returns an unqualified List:
 * its result MUST be UNKNOWN_OR_PARTIAL, never COMPLETE.
 *
 * The host must persist established/missing independently of manual speaker policies,
 * read both under the catalog writer + Room/admission fence, and make absence
 * suppress actual playback/admission (including unresolved default). A complete
 * empty catalog is explicit and must never fall back to descriptor speakers.
 */
internal object DynamicSpeakerCatalogSafety {
    enum class Coverage { UNKNOWN_OR_PARTIAL, COMPLETE }

    /** Host-generated durable UUID (no account/config/URL text). Rotate on any
     * change that alters catalog ownership, including account/resource/provider
     * incarnation. Persist with per-code trusted ownership; never reconstruct
     * provenance from an engine code or today's provider alone. */
    data class SourceIncarnation(val id: String) {
        init { require(id.matches(Regex("[0-9a-f]{32}"))) }
        override fun toString() = "CatalogSource(REDACTED)"
    }

    /** Exact stored engine spelling, never a provider alias or the requested template. */
    data class Scope(
        val engineCode: String,
        val ownerPackage: String,
        val activation: Any,
        val source: SourceIncarnation,
        val configRevision: Long,
        val resourceRevision: Long,
        val catalogRevision: Long
    ) {
        init {
            require(engineCode.isNotBlank() && engineCode == engineCode.trim())
            require(ownerPackage.isNotBlank() && configRevision >= 0 && resourceRevision >= 0 && catalogRevision >= 0)
        }
        // Never print activation, configurations, credentials or provider payloads.
        override fun toString() = "CatalogRefreshScope(REDACTED)"
        internal fun sameAs(other: Scope) =
            engineCode == other.engineCode && ownerPackage == other.ownerPackage &&
                activation === other.activation && source == other.source && configRevision == other.configRevision &&
                resourceRevision == other.resourceRevision && catalogRevision == other.catalogRevision
    }

    /**
     * Application-owned one-shot refresh leases. Lock scope is only local work,
     * never fetch/network/SDK. Host must acquire the shared catalog writer fence
     * BEFORE begin/consume, compare an authoritative live Scope inside it,
     * recompute the plan from CURRENT rows, then atomically publish rows+presence.
     * All invalidating writers must advance opaque generations; a wall clock or
     * raw config hash alone is not an ABA-safe revision.
     */
    class Leases {
        class Lease internal constructor(internal val scope: Scope)
        private val latest = mutableMapOf<String, Lease>()
        private fun key(scope: Scope) = scope.engineCode.lowercase(Locale.ROOT)

        @Synchronized
        fun begin(scope: Scope): Lease = Lease(scope).also { latest[key(scope)] = it }

        @Synchronized
        fun cancel(lease: Lease): Boolean {
            val key = key(lease.scope)
            if (latest[key] !== lease) return false
            latest.remove(key)
            return true
        }

        /** Consume at most once, even if commit throws. A stale lease cannot remove a newer one. */
        @Synchronized
        fun <T : Any> consume(lease: Lease, current: Scope, commit: () -> T): T? {
            val key = key(lease.scope)
            if (latest[key] !== lease) return null
            latest.remove(key)
            if (!lease.scope.sameAs(current)) return null
            return commit()
        }
    }

    data class Baseline(
        val rows: List<TtsVoicePackSpeaker>,
        val providerMissing: Set<String>,
        val established: Boolean,
        /** Null means legacy rows have no trustworthy source provenance. */
        val source: SourceIncarnation?,
        /** Exact codes proven to belong to this durable source, NOT all engine rows. */
        val verifiedCodes: Set<String>,
        /** Effective built-in rows from the exact same instance only, first refresh only. */
        val initialBuiltIns: List<TtsVoicePackSpeaker> = emptyList()
    ) { override fun toString() = "CatalogBaseline(REDACTED)" }

    data class Plan(
        /** Upsert only changed/new rows. Never delete old rows or REPLACE the parent engine. */
        val upserts: List<TtsVoicePackSpeaker>,
        val providerMissing: Set<String>,
        val established: Boolean,
        val source: SourceIncarnation?,
        val verifiedCodes: Set<String>,
        val changed: Boolean
    ) { override fun toString() = "CatalogPlan(rows=${upserts.size},missing=${providerMissing.size},changed=$changed)" }

    fun plan(
        engineCode: String,
        source: SourceIncarnation,
        current: Baseline,
        fetched: List<TtsSpeakerDescriptor>,
        coverage: Coverage,
        /** Exact previously verified codes actually covered by this authoritative complete receipt. */
        completeCoveredCodes: Set<String>,
        /** IDs owned by other instances, obtained under the same Room writer fence. */
        foreignRowIds: Set<String>,
        /** Existing unresolved bindings; do not silently resurrect them as a new active row. */
        protectedUnresolvedCodes: Set<String>
    ): Plan {
        require(engineCode.isNotBlank() && engineCode == engineCode.trim())
        fun validCode(code: String) = code.isNotBlank() && code == code.trim() && code.none(Char::isISOControl)
        fun checkedRows(rows: List<TtsVoicePackSpeaker>): Map<String, TtsVoicePackSpeaker> {
            require(rows.all { it.engineCode == engineCode && validCode(it.code) && it.id.isNotBlank() }) {
                "音色目录的实例或标识不一致"
            }
            require(rows.map { it.code }.toSet().size == rows.size && rows.map { it.id }.toSet().size == rows.size) {
                "已有音色标识冲突"
            }
            return rows.associateBy { it.code }
        }
        require(current.source == null || current.source == source) { "音源归属已变化，需明确核对旧目录" }
        if (current.source == null) {
            require(!current.established && current.verifiedCodes.isEmpty() && current.providerMissing.isEmpty() &&
                current.initialBuiltIns.isEmpty()) { "旧目录缺少可信归属，需核对后刷新" }
        }
        val persisted = checkedRows(current.rows)
        require(current.initialBuiltIns.isEmpty() || (!current.established && persisted.isEmpty()))
        val builtIns = if (current.established) emptyMap() else checkedRows(current.initialBuiltIns)
        // Caller supplies only independently proven effective built-ins, never
        // an alias or a stale stored row. Do not conflate a stored code with a
        // built-in of the same spelling.
        require(builtIns.keys.none { it in persisted } && current.verifiedCodes.containsAll(builtIns.keys))
        val known = LinkedHashMap(builtIns).apply { putAll(persisted) }
        require(known.values.map { it.id }.toSet().size == known.size)
        require(known.values.none { it.id in foreignRowIds })
        require(known.keys.containsAll(current.verifiedCodes))
        require(current.verifiedCodes.containsAll(current.providerMissing))
        require(current.verifiedCodes.containsAll(completeCoveredCodes))
        require(coverage == Coverage.COMPLETE || completeCoveredCodes.isEmpty())
        require(protectedUnresolvedCodes.all(::validCode) && protectedUnresolvedCodes.none { it in known })
        val receipt = fetched.map { it.copy(tags = it.tags.toList(), styles = it.styles.toList()) }
        require(receipt.all { validCode(it.code) &&
            it.defaultSpeed.isFinite() && it.defaultSpeed > 0f &&
            it.defaultPitch.isFinite() && it.defaultPitch > 0f &&
            it.defaultVolume.isFinite() && it.defaultVolume >= 0f }) { "插件返回无效音色标识或默认参数" }
        require(receipt.map { it.code }.toSet().size == receipt.size) { "插件返回重复音色标识" }
        require(receipt.none { it.code in known && it.code !in current.verifiedCodes }) { "已有音色缺少本来源可信归属，需核对后刷新" }
        require(receipt.none { it.code in protectedUnresolvedCodes }) { "音色存在未解决的旧绑定，需明确重新绑定后刷新" }

        // A legacy empty/unqualified result is not evidence of an empty catalog.
        if (receipt.isEmpty() && coverage == Coverage.UNKNOWN_OR_PARTIAL) {
            return Plan(emptyList(), freeze(current.providerMissing), current.established, current.source, freeze(current.verifiedCodes), false)
        }

        val rows = LinkedHashMap(known)
        var sort = (known.values.maxOfOrNull { it.sortOrder } ?: -1).toLong()
        val usedIds = known.values.mapTo(HashSet()) { it.id }
        for (speaker in receipt) {
            val previous = known[speaker.code]
            val id = previous?.id ?: "$engineCode:${speaker.code}"
            if (previous == null) {
                require(id !in foreignRowIds && usedIds.add(id)) { "音色行标识跨实例冲突" }
                sort++
                require(sort <= Int.MAX_VALUE) { "音色排序超出范围" }
            }
            rows[speaker.code] = TtsVoicePackSpeaker(
                id = id, engineCode = engineCode, code = speaker.code,
                name = speaker.name.ifBlank { speaker.code }, desc = speaker.description,
                groupName = speaker.groupName.ifBlank { if (speaker.isOnline) "在线" else "离线" },
                gender = speaker.gender, locale = speaker.locale.ifBlank { "zh-CN" },
                sampleRate = speaker.sampleRate.coerceAtLeast(8000),
                // No provenance for old customization: conservatively preserve it.
                speed = previous?.speed ?: speaker.defaultSpeed,
                pitch = previous?.pitch ?: speaker.defaultPitch,
                volume = previous?.volume ?: speaker.defaultVolume,
                param = speaker.param, extendUiJson = previous?.extendUiJson.orEmpty(),
                stylesJson = styles(speaker),
                avatarPath = previous?.avatarPath?.ifBlank { speaker.avatarPath } ?: speaker.avatarPath,
                isOnline = speaker.isOnline, tagsJson = tags(speaker),
                sortOrder = previous?.sortOrder ?: sort.toInt()
            )
        }
        val seen = receipt.mapTo(HashSet()) { it.code }
        val verified = current.verifiedCodes + seen
        val missing = when (coverage) {
            Coverage.UNKNOWN_OR_PARTIAL -> current.providerMissing - seen
            Coverage.COMPLETE -> (current.providerMissing - seen) + (completeCoveredCodes - seen)
        }
        val upserts = rows.values.filter { persisted[it.code] != it }
        return Plan(
            Collections.unmodifiableList(upserts.toList()),
            freeze(missing),
            established = true,
            source = source,
            verifiedCodes = freeze(verified),
            changed = upserts.isNotEmpty() || missing != current.providerMissing || !current.established ||
                current.source != source || verified != current.verifiedCodes
        )
    }

    /** NOCASE history detection never authorizes an alias. Exact proof requires a unique stored spelling. */
    fun exactSourceCode(requested: String, matchingCodes: List<String>): Boolean =
        matchingCodes.singleOrNull() == requested

    /** Only real explicit, unique voices are projected; no invented engine default.
     * null evidence means static source, empty means dynamic source with no proved voices. */
    fun <T> selectableVoices(rows: List<T>, code: (T) -> String, explicit: (T) -> Boolean,
                             verified: Set<String>? = null, suppressed: Set<String> = emptySet()): List<T> =
        rows.filter {
            val id = code(it)
            explicit(it) && id.isNotBlank() && id == id.trim() && id.none(Char::isISOControl) &&
                (verified == null || id in verified)
        }.groupBy(code).values.mapNotNull { it.singleOrNull() }.filter { code(it) !in suppressed }

    private fun freeze(set: Set<String>): Set<String> = Collections.unmodifiableSet(LinkedHashSet(set))

    // Same Gson shape as TtsVoicePackRepository.encodeStylesJson and existing manager tags.
    private fun styles(speaker: TtsSpeakerDescriptor) = JsonArray().apply {
        speaker.styles.forEach { style ->
            add(JsonObject().apply {
                addProperty("code", style.code)
                addProperty("name", style.name)
                addProperty("paramKey", style.paramKey)
            })
        }
    }.toString()

    private fun tags(speaker: TtsSpeakerDescriptor) = JsonArray().apply {
        speaker.tags.forEach(::add)
    }.toString()
}
