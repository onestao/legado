package io.legado.app.help.readaloud.speech

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Local-only capability boundary. Collect evidence on the existing host
 * session's IO/Android TTS owner; this object neither opens TTS instances nor
 * starts synthesis, provider diagnostics, catalog downloads or socket probes.
 * A caller still owns availability, cancellation, the current policy epoch
 * and the atomic synthesis/cache publication gate.
 */
internal object ReadAloudOfflineVoiceEvidence {
    data class SystemVoiceFacts(
        val name: String,
        val localeTag: String,
        val networkRequired: Boolean,
        val notInstalled: Boolean
    ) {
        override fun toString(): String = "SystemVoiceFacts(REDACTED)"
    }

    /**
     * Pass these facts from the exact loaded, user-trusted APK provider and
     * its actual local pack/speaker, not group labels or engine aliases.
     * Neither a manifest declaration nor validatePack proves arbitrary APK
     * code has no sockets. Strict device tests require an audited fixture;
     * this app cannot sandbox third-party TTS engines' own networking.
     */
    data class PluginVoiceFacts(
        val engineCode: String,
        val canonicalEngineCode: String,
        val speakerEngineCode: String,
        val speakerCode: String,
        val speakerLocaleTag: String,
        val trustedLoadedProvider: Boolean,
        val providerDeclaresOffline: Boolean,
        val engineDeclaresOfflinePack: Boolean,
        val currentPackValidated: Boolean,
        val speakerDeclaresOnline: Boolean,
        val allowed: Boolean,
        val cacheRevision: String,
        val priority: Int = 0
    ) {
        override fun toString(): String = "PluginVoiceFacts(REDACTED)"
    }

    fun pluginCandidate(facts: PluginVoiceFacts): ReadAloudOfflinePolicy.Candidate? {
        if (facts.engineCode.isBlank() || facts.speakerCode.isBlank() ||
            facts.engineCode.startsWith("file:", ignoreCase = true) ||
            facts.engineCode != facts.canonicalEngineCode || facts.engineCode != facts.speakerEngineCode ||
            !facts.trustedLoadedProvider || !facts.providerDeclaresOffline ||
            !facts.engineDeclaresOfflinePack || !facts.currentPackValidated || facts.speakerDeclaresOnline ||
            !facts.allowed || facts.cacheRevision.isBlank()
        ) return null
        val locale = canonicalLocale(facts.speakerLocaleTag) ?: return null
        return ReadAloudOfflinePolicy.Candidate(
            ReadAloudOfflinePolicy.RouteIdentity("plugin", facts.engineCode, facts.speakerCode),
            ReadAloudOfflinePolicy.Capability.LOCAL_VERIFIED,
            facts.cacheRevision,
            locale,
            allowed = true,
            priority = facts.priority
        )
    }

    /**
     * Enumerating an engine's catalog alone is NOT a selection receipt. The
     * caller must use selectVerifiedSystemVoice again on the actual instance
     * just before synthesis. Android's public TTS API can verify the voice,
     * but does not disclose the actual binder's package after a fallback;
     * caller must bind/init an explicit installed engine and never claim
     * package identity or third-party zero networking from this check alone.
     */
    fun systemCandidate(
        explicitInstalledEnginePackage: String,
        facts: SystemVoiceFacts,
        cacheRevision: String,
        allowed: Boolean,
        priority: Int = 0
    ): ReadAloudOfflinePolicy.Candidate? {
        if (explicitInstalledEnginePackage.isBlank() || cacheRevision.isBlank() || !allowed ||
            !facts.localReady()
        ) return null
        return ReadAloudOfflinePolicy.Candidate(
            ReadAloudOfflinePolicy.RouteIdentity("system", explicitInstalledEnginePackage, facts.name),
            ReadAloudOfflinePolicy.Capability.LOCAL_VERIFIED,
            cacheRevision,
            canonicalLocale(facts.localeTag),
            allowed = true,
            priority = priority
        )
    }

    /** Read Android's validation state; no extra connectivity endpoint. */
    fun observeConnectivity(context: Context): ReadAloudOfflinePolicy.Connectivity {
        return runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching ReadAloudOfflinePolicy.Connectivity.UNKNOWN
            val network = manager.activeNetwork
                ?: return@runCatching ReadAloudOfflinePolicy.Connectivity.UNAVAILABLE
            val capabilities = manager.getNetworkCapabilities(network)
                ?: return@runCatching ReadAloudOfflinePolicy.Connectivity.UNKNOWN
            classifyConnectivity(
                activeNetworkPresent = true,
                capabilitiesKnown = true,
                internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            )
        }.getOrDefault(ReadAloudOfflinePolicy.Connectivity.UNKNOWN)
    }

    internal fun classifyConnectivity(
        activeNetworkPresent: Boolean,
        capabilitiesKnown: Boolean,
        internet: Boolean,
        validated: Boolean
    ): ReadAloudOfflinePolicy.Connectivity = when {
        !activeNetworkPresent -> ReadAloudOfflinePolicy.Connectivity.UNAVAILABLE
        !capabilitiesKnown -> ReadAloudOfflinePolicy.Connectivity.UNKNOWN
        internet && validated -> ReadAloudOfflinePolicy.Connectivity.VALIDATED
        else -> ReadAloudOfflinePolicy.Connectivity.UNAVAILABLE
    }

    /** Exact selected voice from the current initialized Android TTS object. */
    fun selectVerifiedSystemVoice(
        tts: TextToSpeech,
        expectedVoiceName: String,
        requiredLocaleTag: String
    ): Boolean = runCatching {
        selectExactLocalVoice(
            expectedVoiceName = expectedVoiceName,
            requiredLocaleTag = requiredLocaleTag,
            voices = tts.voices.orEmpty().toList(),
            facts = { it.offlineFacts() },
            select = { tts.setVoice(it) == TextToSpeech.SUCCESS },
            selected = { tts.voice }
        )
    }.getOrDefault(false)

    /** JVM-testable exact voice gate; selecting a network/default voice is never a fallback. */
    internal fun <V> selectExactLocalVoice(
        expectedVoiceName: String,
        requiredLocaleTag: String,
        voices: List<V>,
        facts: (V) -> SystemVoiceFacts,
        select: (V) -> Boolean,
        selected: () -> V?
    ): Boolean {
        val locale = canonicalLocale(requiredLocaleTag) ?: return false
        if (expectedVoiceName.isBlank()) return false
        // Conflicting names or metadata are not exact authoritative choices.
        val chosen = voices.filter { facts(it).name == expectedVoiceName }.singleOrNull() ?: return false
        val expected = facts(chosen)
        if (!expected.localReady() || canonicalLocale(expected.localeTag) != locale || !select(chosen)) {
            return false
        }
        val actual = selected()?.let(facts) ?: return false
        return actual.localReady() && actual.name == expectedVoiceName && canonicalLocale(actual.localeTag) == locale
    }

    private fun Voice.offlineFacts(): SystemVoiceFacts = SystemVoiceFacts(
        name = name,
        localeTag = locale.toLanguageTag(),
        networkRequired = isNetworkConnectionRequired,
        notInstalled = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in features.orEmpty()
    )

    private fun SystemVoiceFacts.localReady(): Boolean = name.isNotBlank() && !networkRequired &&
        !notInstalled && canonicalLocale(localeTag) != null

    private fun canonicalLocale(value: String): String? = runCatching {
        Locale.Builder().setLanguageTag(value).build()
    }.getOrNull()?.takeIf { it.language.isNotBlank() && it.language != "und" }?.toLanguageTag()
}
