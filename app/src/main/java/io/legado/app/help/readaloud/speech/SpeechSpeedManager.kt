package io.legado.app.help.readaloud.speech

import io.legado.app.help.readaloud.plugin.TtsPluginManager
import org.json.JSONObject
import java.util.Locale
import kotlin.math.round

enum class SpeedCorrectionSource {
    VOICE_OVERRIDE,
    ENGINE_DEFAULT,
    INHERITED_NONE
}

data class SpeechSpeedResolution(
    val engineKey: String,
    val voiceKey: String?,
    val voiceOverride: Float?,
    val engineOverride: Float?,
    val effectiveMultiplier: Float,
    val source: SpeedCorrectionSource
)

/**
 * Per-engine and per-voice relative speech speed correction manager (Req 8).
 * Precedence (never multiplied): voice override -> engine default -> 1.00x.
 */
object SpeechSpeedManager {

    const val MIN_CORRECTION = 0.50f
    const val MAX_CORRECTION = 2.00f
    const val STEP = 0.05f
    const val DEFAULT_CORRECTION = 1.00f
    const val SYSTEM_DEFAULT_KEY = "system:__default__"

    fun normalizeMultiplier(raw: Float): Float {
        if (!raw.isFinite()) return DEFAULT_CORRECTION
        val clamped = raw.coerceIn(MIN_CORRECTION, MAX_CORRECTION)
        return (round(clamped / STEP) * STEP).coerceIn(MIN_CORRECTION, MAX_CORRECTION)
    }

    fun formatMultiplier(value: Float): String {
        return String.format(Locale.US, "%.2f×", value)
    }

    fun engineKeyFor(
        route: SpeechRoute?,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ): String {
        if (route == null) return SYSTEM_DEFAULT_KEY
        return when (route.engineType) {
            SpeechRoute.ENGINE_HTTP -> {
                val id = route.engineValue.trim()
                if (id.isNotEmpty()) "http:$id" else SYSTEM_DEFAULT_KEY
            }
            SpeechRoute.ENGINE_PLUGIN -> {
                val rawCode = route.engineValue.trim()
                if (TtsPluginManager.isFileEngineCode(route.engineValue)) {
                    val exact = io.legado.app.help.readaloud.plugin.FileTtsHostIdentity.imported(route.engineValue)
                    return if (exact == null) "plugin:file-invalid"
                    else "plugin:${exact.plugin.canonicalKey}:${exact.canonicalEngineCode}"
                }
                if (rawCode.isEmpty()) return SYSTEM_DEFAULT_KEY
                val resolved = runCatching { pluginIdentityResolver(rawCode) }.getOrNull()
                val owner = resolved?.first?.trim()?.ifBlank { "unknown" } ?: "unknown"
                val canonical = resolved?.second?.trim()?.ifBlank { rawCode } ?: rawCode
                "plugin:${owner.lowercase()}:${canonical.lowercase()}"
            }
            else -> {
                val pkg = extractSystemEnginePackage(route.engineValue)
                if (pkg.isBlank()) SYSTEM_DEFAULT_KEY else "system:$pkg"
            }
        }
    }

    fun voiceKeyFor(route: SpeechRoute?, engineKey: String): String? {
        if (route != null && TtsPluginManager.isFileEngineCode(route.engineValue)) {
            if (!io.legado.app.help.readaloud.plugin.FileTtsHostIdentity.exactSpeaker(route.engineValue, route.toneID)) return null
            return "$engineKey#tone:${route.toneID}"
        }
        val tone = route?.toneID?.trim().orEmpty()
        return if (tone.isNotEmpty()) "$engineKey#tone:$tone" else null
    }

    fun resolve(
        route: SpeechRoute?,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ): SpeechSpeedResolution {
        val engineKey = engineKeyFor(route, pluginIdentityResolver)
        val voiceKey = voiceKeyFor(route, engineKey)
        val voiceOverride = voiceKey?.let(TtsEngineMetadataStore::speedCorrection)
        val engineOverride = TtsEngineMetadataStore.speedCorrection(engineKey)
        return when {
            voiceOverride != null -> SpeechSpeedResolution(
                engineKey = engineKey,
                voiceKey = voiceKey,
                voiceOverride = voiceOverride,
                engineOverride = engineOverride,
                effectiveMultiplier = voiceOverride,
                source = SpeedCorrectionSource.VOICE_OVERRIDE
            )
            engineOverride != null -> SpeechSpeedResolution(
                engineKey = engineKey,
                voiceKey = voiceKey,
                voiceOverride = null,
                engineOverride = engineOverride,
                effectiveMultiplier = engineOverride,
                source = SpeedCorrectionSource.ENGINE_DEFAULT
            )
            else -> SpeechSpeedResolution(
                engineKey = engineKey,
                voiceKey = voiceKey,
                voiceOverride = null,
                engineOverride = null,
                effectiveMultiplier = DEFAULT_CORRECTION,
                source = SpeedCorrectionSource.INHERITED_NONE
            )
        }
    }

    fun setEngineCorrection(
        route: SpeechRoute?,
        multiplier: Float,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ) {
        val engineKey = engineKeyFor(route, pluginIdentityResolver)
        TtsEngineMetadataStore.setSpeedCorrection(engineKey, normalizeMultiplier(multiplier))
    }

    fun clearEngineCorrection(
        route: SpeechRoute?,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ) {
        val engineKey = engineKeyFor(route, pluginIdentityResolver)
        TtsEngineMetadataStore.removeSpeedCorrection(engineKey)
    }

    fun setVoiceCorrection(
        route: SpeechRoute?,
        multiplier: Float,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ) {
        val engineKey = engineKeyFor(route, pluginIdentityResolver)
        val voiceKey = voiceKeyFor(route, engineKey) ?: return
        TtsEngineMetadataStore.setSpeedCorrection(voiceKey, normalizeMultiplier(multiplier))
    }

    fun clearVoiceCorrection(
        route: SpeechRoute?,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity
    ) {
        val engineKey = engineKeyFor(route, pluginIdentityResolver)
        val voiceKey = voiceKeyFor(route, engineKey) ?: return
        TtsEngineMetadataStore.removeSpeedCorrection(voiceKey)
    }

    fun computeCombinedMultiplier(
        globalRateFactor: Float,
        baseSpeed: Float,
        resolution: SpeechSpeedResolution
    ): Float {
        return globalRateFactor * baseSpeed * resolution.effectiveMultiplier
    }

    /**
     * Direct Android TextToSpeech rate. Returns null when following system rate because
     * host cannot reliably multiply a relative offset on top of the OS speech rate setting.
     */
    fun resolveDirectSystemTtsRate(
        followSystem: Boolean,
        globalTtsSpeechRate: Int,
        route: SpeechRoute?,
        pluginIdentityResolver: (String) -> Pair<String, String>? = TtsPluginManager::resolveEngineIdentity,
        globalRatePercent: Int = (globalTtsSpeechRate + 5) * 10
    ): Float? {
        if (followSystem) return null
        val globalFactor = GlobalSpeechRateScale.normalize(globalRatePercent) / 100f
        val correction = resolve(route, pluginIdentityResolver).effectiveMultiplier
        return (globalFactor * correction).coerceIn(0.25f, 4.0f)
    }

    private fun extractSystemEnginePackage(engineValue: String?): String {
        val raw = engineValue?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        if (raw.startsWith("{")) {
            return runCatching {
                JSONObject(raw).optString("value").trim()
            }.getOrDefault("")
        }
        return raw
    }
}
