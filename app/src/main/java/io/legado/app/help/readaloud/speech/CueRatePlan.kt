package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import java.security.MessageDigest
import kotlin.math.roundToInt

internal enum class HttpRateSupport { NATIVE_MULTIPLIER, NATIVE_RAW, NO_RATE, LEGACY_UNKNOWN }

/** Immutable per-cue synthesis and playback decision. Native rates are never applied again. */
internal data class CueRatePlan(
    val speechRate: Int,
    val pluginRate: Float? = null,
    val systemRate: Float? = null,
    val residual: Float = 1f,
    val mode: String,
    val globalRate: Int = speechRate,
    val followingSystem: Boolean = false,
    val globalRatePercent: Int = globalRate * 10
) {
    // Include residual because a distinct cue can have the same quantized native value.
    val cacheToken: String get() = "rate3:$mode:$speechRate:$pluginRate:$systemRate:$residual"
}

/** One volatile object keeps actual route, fallback indication and rate decision coherent on reopen. */
internal data class CuePlaybackAttribution(
    val route: SpeechRoute?,
    val isFallback: Boolean,
    val ratePlan: CueRatePlan
)

internal class CueAttributionState(initial: CuePlaybackAttribution) {
    @Volatile var current: CuePlaybackAttribution = initial
        private set
    fun record(route: SpeechRoute?, fallback: Boolean, plan: CueRatePlan) {
        current = CuePlaybackAttribution(route, fallback, plan)
    }
}

internal object CueRatePlanner {
    // Exact bundled Next percent-rate rule+library fingerprint. Baidu/Ali's raw units
    // are not proven multiplicative, so retain their legacy correction behavior.
    private val nativeRules = setOf(
        "a5e956be056bf253581acf030c5d8d6a34eb7eea930edbd8c4f115b9dfec57c3"
    )

    fun httpSupport(source: HttpTTS,
                    profile: HttpTtsGatewayConfig? = HttpTtsGatewayConfig.fromJson(
                        TtsEngineMetadataStore.httpGatewayProfileJson(source.id))): HttpRateSupport {
        if (profile != null && source.jsLib.isNullOrBlank() && source.loginCheckJs.isNullOrBlank() && runCatching {
                HttpTtsGatewayCompiler.compile(profile, source.id).url == source.url
            }.getOrDefault(false)) {
            val rateKey = if (profile.preset == HttpTtsGatewayPreset.OPENAI) "speed" else profile.speedParam.trim()
            // Extra fields can overwrite a generated speed field; do not claim native support.
            if (rateKey.isBlank() || profile.speedMode == HttpTtsSpeedMode.NONE)
                return HttpRateSupport.NO_RATE
            if (profile.extraParams.any { it.key.trim() == rateKey }) return HttpRateSupport.LEGACY_UNKNOWN
            if (profile.preset == HttpTtsGatewayPreset.GET_QUERY) {
                val query = runCatching { java.net.URI(profile.endpoint).rawQuery.orEmpty() }
                    .getOrElse { return HttpRateSupport.LEGACY_UNKNOWN }
                if (query.split('&').any { part ->
                        runCatching { java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8") == rateKey }
                            .getOrDefault(true)
                    }) return HttpRateSupport.LEGACY_UNKNOWN
            }
            return if (profile.speedMode == HttpTtsSpeedMode.MULTIPLIER)
                HttpRateSupport.NATIVE_MULTIPLIER else HttpRateSupport.NATIVE_RAW
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((source.url + "\u0001" + source.jsLib.orEmpty()).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return if (digest in nativeRules) HttpRateSupport.NATIVE_RAW else HttpRateSupport.LEGACY_UNKNOWN
    }

    fun httpPlan(globalRate: Int, correction: Float, support: HttpRateSupport,
                 globalRatePercent: Int = globalRate * 10): CueRatePlan {
        val percent = GlobalSpeechRateScale.normalize(globalRatePercent)
        val global = GlobalSpeechRateScale.httpTenths(percent)
        val requestTenths = (percent / 10f).coerceIn(5f,50f)
        val c = SpeechSpeedManager.normalizeMultiplier(correction)
        return when (support) {
            HttpRateSupport.NATIVE_MULTIPLIER ->
                CueRatePlan((requestTenths * c).roundToInt().coerceIn(5, 20), mode = "http-multiplier", globalRate = global)
            HttpRateSupport.NATIVE_RAW ->
                CueRatePlan((requestTenths * c).roundToInt().coerceIn(5, 50), mode = "http-native", globalRate = global)
            // Explicitly no rate is sent; the global and relative correction are playback-only.
            HttpRateSupport.NO_RATE -> CueRatePlan(global,
                residual = (percent / 100f * c).coerceIn(0.5f, 2f), mode = "http-no-rate")
            // Existing user scripts may already consume globalRate. Preserve their prior behavior;
            // only correction is media-side, and no unsupported request parameter is invented.
            HttpRateSupport.LEGACY_UNKNOWN -> CueRatePlan(global, residual = c, mode = "http-legacy")
        }.copy(globalRatePercent = percent)
    }

    fun pluginPlan(globalRate: Int, baseSpeed: Float, correction: Float,
                   globalRatePercent: Int = globalRate * 10): CueRatePlan {
        val percent = GlobalSpeechRateScale.normalize(globalRatePercent)
        val global = GlobalSpeechRateScale.httpTenths(percent)
        val c = SpeechSpeedManager.normalizeMultiplier(correction)
        val base = baseSpeed.takeIf(Float::isFinite) ?: 1f
        // Preserve existing base rate clamp order in prepareSynthesis.
        return CueRatePlan(global, pluginRate = ((percent / 100f).coerceIn(0.25f, 3f) * base * c)
            .coerceIn(0.25f, 3f), mode = "plugin-native", globalRatePercent = percent)
    }

    fun systemPlan(globalRate: Int, correction: Float, followSystem: Boolean,
                   globalRatePercent: Int = globalRate * 10): CueRatePlan =
        if (followSystem) CueRatePlan(globalRate, residual = SpeechSpeedManager.normalizeMultiplier(correction),
            mode = "system-follow-playback", followingSystem = true, globalRatePercent = globalRatePercent)
        else CueRatePlan(globalRate, systemRate = (GlobalSpeechRateScale.normalize(globalRatePercent) / 100f *
            SpeechSpeedManager.normalizeMultiplier(correction)).coerceIn(0.25f, 4f), mode = "system-native",
            globalRatePercent = globalRatePercent)

    fun resolve(route: SpeechRoute?, source: HttpTTS?, globalRate: Int, followSystem: Boolean,
                pluginBaseOverride: Float? = null, globalRatePercent: Int = globalRate * 10): CueRatePlan {
        val correction = SpeechSpeedManager.resolve(route).effectiveMultiplier
        return when (route?.engineType) {
            SpeechRoute.ENGINE_PLUGIN -> pluginPlan(globalRate,
                pluginBaseOverride ?: TtsPluginManager.synthesisBaseSpeed(route), correction, globalRatePercent)
            SpeechRoute.ENGINE_HTTP -> source?.let { httpPlan(globalRate, correction, httpSupport(it), globalRatePercent) }
                ?: httpPlan(globalRate, correction, HttpRateSupport.LEGACY_UNKNOWN, globalRatePercent)
            else -> systemPlan(globalRate, correction, followSystem, globalRatePercent)
        }.copy(followingSystem = followSystem)
    }
}
