package io.legado.app.help.readaloud.speech

import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy as Policy
import io.legado.app.help.readaloud.speech.ReadAloudOfflineVoiceEvidence as Evidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudOfflineVoiceEvidenceTest {
    private val local = Evidence.SystemVoiceFacts("voice-local", "zh-CN", false, false)
    private val online = local.copy(name = "voice-network", networkRequired = true)
    private val base = Evidence.PluginVoiceFacts(
        engineCode = "engine-canonical",
        canonicalEngineCode = "engine-canonical",
        speakerEngineCode = "engine-canonical",
        speakerCode = "speaker-explicit",
        speakerLocaleTag = "zh-CN",
        trustedLoadedProvider = true,
        providerDeclaresOffline = true,
        engineDeclaresOfflinePack = true,
        currentPackValidated = true,
        speakerDeclaresOnline = false,
        allowed = true,
        cacheRevision = "fixture-revision"
    )

    @Test fun exactKnownOfflinePackAndSpeakerCandidate() {
        val candidate = Evidence.pluginCandidate(base)!!
        assertEquals(Policy.Capability.LOCAL_VERIFIED, candidate.capability)
        assertEquals(Policy.RouteIdentity("plugin", "engine-canonical", "speaker-explicit"), candidate.identity)
        val offline = Policy.start(Policy.Mode.LOCAL_ONLY, Policy.Connectivity.UNAVAILABLE)
        assertNotNull(Policy.admit(offline, candidate))
    }

    @Test fun malformedOrUnprovenPackMetadataNeverLocal() {
        for (facts in listOf(
            base.copy(engineCode = "ENGINE-CANONICAL"),
            base.copy(canonicalEngineCode = "engine-alias"),
            base.copy(speakerEngineCode = "other"),
            base.copy(speakerCode = ""),
            base.copy(speakerLocaleTag = "zh_CN"),
            base.copy(trustedLoadedProvider = false),
            base.copy(providerDeclaresOffline = false),
            base.copy(engineDeclaresOfflinePack = false),
            base.copy(currentPackValidated = false),
            base.copy(speakerDeclaresOnline = true),
            base.copy(allowed = false),
            base.copy(cacheRevision = "")
        )) assertNull(Evidence.pluginCandidate(facts))
        val fileCode = "file:imported:test/engine"
        assertNull(Evidence.pluginCandidate(base.copy(engineCode = fileCode,
            canonicalEngineCode = fileCode, speakerEngineCode = fileCode)))
    }

    @Test fun systemCandidateRejectsDefaultOrNotInstalledOrNetworkVoice() {
        assertNotNull(Evidence.systemCandidate("fixture.system", local, "rev", true))
        assertNull(Evidence.systemCandidate("", local, "rev", true))
        assertNull(Evidence.systemCandidate("fixture.system", local, "", true))
        assertNull(Evidence.systemCandidate("fixture.system", local, "rev", false))
        assertNull(Evidence.systemCandidate("fixture.system", online, "rev", true))
        assertNull(Evidence.systemCandidate("fixture.system", local.copy(notInstalled = true), "rev", true))
        assertNull(Evidence.systemCandidate("fixture.system", local.copy(localeTag = "und"), "rev", true))
    }

    @Test fun exactSystemSelectionRequiresSetAndReadback() {
        var chosen: Evidence.SystemVoiceFacts? = null
        assertTrue(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(online, local),
            { it }, { chosen = it; true }, { chosen }))
        assertEquals(local, chosen)
        assertFalse(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(local),
            { it }, { false }, { local }))
        assertFalse(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(local),
            { it }, { true }, { null }))
        assertFalse(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(local),
            { it }, { true }, { local.copy(networkRequired = true) }))
        assertFalse(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(local),
            { it }, { true }, { local.copy(localeTag = "en-US") }))
        assertFalse(Evidence.selectExactLocalVoice("voice-local", "zh-CN", listOf(local),
            { it }, { true }, { online }))
    }

    @Test fun invalidVoiceNeverCallsUnderlyingSetVoice() {
        var setCalls = 0
        fun attempt(name: String, locale: String, voices: List<Evidence.SystemVoiceFacts>): Boolean =
            Evidence.selectExactLocalVoice(name, locale, voices, { it }, { setCalls++; true }, { local })
        assertFalse(attempt("", "zh-CN", listOf(local)))
        assertFalse(attempt("voice-local", "zh_CN", listOf(local)))
        assertFalse(attempt("voice-local", "zh-TW", listOf(local)))
        assertFalse(attempt("voice-network", "zh-CN", listOf(online)))
        assertFalse(attempt("voice-local", "zh-CN", listOf(local.copy(notInstalled = true))))
        assertFalse(attempt("voice-local", "zh-CN", listOf(local, local.copy(networkRequired = true))))
        assertFalse(attempt("missing", "zh-CN", listOf(local)))
        assertEquals(0, setCalls)
    }

    @Test fun connectivityRequiresBothInternetAndAndroidValidation() {
        assertEquals(Policy.Connectivity.VALIDATED, Evidence.classifyConnectivity(true, true, true, true))
        assertEquals(Policy.Connectivity.UNAVAILABLE, Evidence.classifyConnectivity(true, true, true, false))
        assertEquals(Policy.Connectivity.UNAVAILABLE, Evidence.classifyConnectivity(true, true, false, true))
        assertEquals(Policy.Connectivity.UNKNOWN, Evidence.classifyConnectivity(true, false, false, false))
        assertEquals(Policy.Connectivity.UNAVAILABLE, Evidence.classifyConnectivity(false, false, false, false))
    }
}
