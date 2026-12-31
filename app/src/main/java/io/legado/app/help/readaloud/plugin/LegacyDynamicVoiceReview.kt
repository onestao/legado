package io.legado.app.help.readaloud.plugin

import com.google.gson.JsonParser
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.data.entities.TtsDynamicCatalogSource
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsVoiceStyle
import java.util.Locale

/** V2 has no old-account provenance. Explicit adoption of the currently observed source is necessary, but only exact
 * descriptor matches with supported local metadata are eligible. No descriptor fields are rewritten. */
internal object LegacyDynamicVoiceReview {
    /** This is a local source-marker comparison, not proof of the old account.
     * Revalidation can recreate evidence invalidated by config/restore only for
     * the same installed package, plugin, signing pin, version and installation.
     * An invalid marker is never itself re-used as verified presence. */
    enum class SourceDisposition { NEW, REUSE, REJECT }

    fun sourceDisposition(
        marker: TtsDynamicCatalogSource?,
        engineCode: String,
        ownerPackage: String,
        pluginId: String,
        certSha256: String,
        versionCode: Long,
        packageLastUpdate: Long
    ): SourceDisposition {
        if (engineCode.isBlank() || ownerPackage.isBlank() || pluginId.isBlank() || certSha256.isBlank())
            return SourceDisposition.REJECT
        if (marker == null) return SourceDisposition.NEW
        if (marker.engineCode != engineCode || marker.ownerPackage != ownerPackage ||
            marker.pluginId != pluginId || !marker.certSha256.equals(certSha256, ignoreCase = true) ||
            marker.versionCode != versionCode || marker.packageLastUpdate != packageLastUpdate ||
            !marker.sourceId.matches(Regex("[0-9a-f]{32}")))
            return SourceDisposition.REJECT
        return if (marker.valid) SourceDisposition.REUSE else SourceDisposition.NEW
    }

    /** One proposed incarnation; invalidated old evidence can never be reused. */
    fun sourceIdForReview(
        marker: TtsDynamicCatalogSource?,
        disposition: SourceDisposition,
        mint: () -> String
    ): String {
        return when (disposition) {
            SourceDisposition.REJECT -> throw IllegalArgumentException("历史音源归属不匹配")
            SourceDisposition.REUSE -> checkNotNull(marker).also { require(it.valid) }.sourceId
            SourceDisposition.NEW -> {
                require(marker == null || !marker.valid)
                mint().also { require(it.matches(Regex("[0-9a-f]{32}")) && it != marker?.sourceId) }
            }
        }
    }

    private fun strictStyles(raw: String): List<TtsVoiceStyle>? = runCatching {
        if (raw.isBlank()) return@runCatching emptyList()
        val array = JsonParser.parseString(raw).asJsonArray
        array.map {
            val o = it.asJsonObject
            require(o.keySet().all { key -> key in setOf("code", "name", "paramKey") })
            fun str(key: String): String = o.get(key).also {
                require(it != null && it.isJsonPrimitive && it.asJsonPrimitive.isString)
            }.asString
            val code = str("code")
            val name = str("name")
            val paramKey = if (o.has("paramKey")) str("paramKey") else "style"
            require(code.isNotBlank() && code == code.trim() && name.isNotBlank() &&
                paramKey.isNotBlank() && paramKey == paramKey.trim())
            TtsVoiceStyle(code, name, paramKey)
        }.also { require(it.map(TtsVoiceStyle::code).toSet().size == it.size) }
    }.getOrNull()
    fun compatible(row: TtsVoicePackSpeaker, receipt: TtsSpeakerDescriptor): Boolean =
        row.code.isNotBlank() && row.code == receipt.code && row.code == row.code.trim() &&
            row.code.none(Char::isISOControl) && row.name == receipt.name.ifBlank { receipt.code } &&
            row.param == receipt.param && row.locale == receipt.locale.ifBlank { "zh-CN" } &&
            row.sampleRate == receipt.sampleRate && row.sampleRate >= 8000 &&
            row.isOnline && receipt.isOnline &&
            row.extendUiJson.trim() in setOf("", "{}") &&
            strictStyles(row.stylesJson)?.let { it == receipt.styles } == true &&
            row.speed.isFinite() && row.speed > 0 && row.pitch.isFinite() && row.pitch > 0 &&
            row.volume.isFinite() && row.volume >= 0
    fun styleAllowed(row: TtsVoicePackSpeaker, style: String): Boolean =
        style.isBlank() || strictStyles(row.stylesJson)?.any { it.code == style } == true

    fun selectionAllowed(availableIds: Set<String>, selectedIds: Set<String>, acknowledgedCurrentSource: Boolean): Boolean =
        acknowledgedCurrentSource && selectedIds.isNotEmpty() && availableIds.containsAll(selectedIds)

    /** Generation/owner checks happen in manager's Room writer fence. This private receipt
     * store is only a one-shot, exact-screen, bounded-time admission primitive. */
    class Receipts<T : Any>(private val clock: () -> Long, private val ttlMs: Long = 120_000) {
        class Owner internal constructor() {
            internal var active = true
        }
        class Ticket internal constructor(internal val owner: Owner, internal val key: String,
            internal val expires: Long) { override fun toString() = "LegacyReviewTicket(REDACTED)" }
        private class Entry<T>(val ticket: Ticket, var payload: T? = null)
        private val latest = mutableMapOf<String, Entry<T>>()
        fun owner() = Owner()
        @Synchronized fun begin(owner: Owner, code: String): Ticket {
            require(owner.active)
            val key = code.lowercase(Locale.ROOT)
            return Ticket(owner, key, clock() + ttlMs).also { latest[key] = Entry(it) }
        }
        @Synchronized fun publish(ticket: Ticket, payload: T): Boolean {
            val entry = latest[ticket.key] ?: return false
            if (entry.ticket !== ticket || !ticket.owner.active || clock() >= ticket.expires || entry.payload != null) return false
            entry.payload = payload
            return true
        }
        @Synchronized fun consume(owner: Owner, ticket: Ticket): T? {
            val entry = latest[ticket.key] ?: return null
            if (entry.ticket !== ticket || ticket.owner !== owner) return null
            latest.remove(ticket.key)
            return entry.payload.takeIf { owner.active && clock() < ticket.expires }
        }
        @Synchronized fun cancel(owner: Owner, ticket: Ticket) {
            if (ticket.owner === owner && latest[ticket.key]?.ticket === ticket) latest.remove(ticket.key)
        }
        @Synchronized fun invalidate(code: String) { latest.remove(code.lowercase(Locale.ROOT)) }
        @Synchronized fun revoke(owner: Owner) {
            owner.active = false
            latest.entries.removeAll { it.value.ticket.owner === owner }
        }
    }
}
