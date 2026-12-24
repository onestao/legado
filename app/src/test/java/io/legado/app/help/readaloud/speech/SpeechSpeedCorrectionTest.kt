package io.legado.app.help.readaloud.speech

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SpeechSpeedCorrectionTest {

    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage

    @Before
    fun setUp() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        TtsEngineMetadataStore.resetForTest(storage)
    }

    @Test
    fun acceptance8ExactPrecedenceWithoutDoubleMultiplying() {
        val routeA = SpeechRoute(SpeechRoute.ENGINE_HTTP, "42", speakerName = "甲", toneID = "toneA")
        val routeB = SpeechRoute(SpeechRoute.ENGINE_HTTP, "42", speakerName = "乙", toneID = "toneB")
        val globalFactor = 1.20f
        val baseSpeed = 1.00f

        SpeechSpeedManager.setEngineCorrection(routeA, 0.80f)
        SpeechSpeedManager.setVoiceCorrection(routeB, 1.10f)

        val effA1 = SpeechSpeedManager.computeCombinedMultiplier(
            globalFactor, baseSpeed, SpeechSpeedManager.resolve(routeA)
        )
        val effB = SpeechSpeedManager.computeCombinedMultiplier(
            globalFactor, baseSpeed, SpeechSpeedManager.resolve(routeB)
        )
        val effA2 = SpeechSpeedManager.computeCombinedMultiplier(
            globalFactor, baseSpeed, SpeechSpeedManager.resolve(routeA)
        )

        assertEquals(0.96f, effA1, 0.001f)
        assertEquals(1.32f, effB, 0.001f)
        assertEquals(0.96f, effA2, 0.001f)
        assertEquals(SpeedCorrectionSource.ENGINE_DEFAULT, SpeechSpeedManager.resolve(routeA).source)
        assertEquals(SpeedCorrectionSource.VOICE_OVERRIDE, SpeechSpeedManager.resolve(routeB).source)

        // Restore B to inherit engine default -> 0.80x -> combined 0.96x.
        SpeechSpeedManager.clearVoiceCorrection(routeB)
        val resBAfter = SpeechSpeedManager.resolve(routeB)
        assertEquals(SpeedCorrectionSource.ENGINE_DEFAULT, resBAfter.source)
        assertEquals(0.96f, SpeechSpeedManager.computeCombinedMultiplier(globalFactor, baseSpeed, resBAfter), 0.001f)
    }

    @Test
    fun stableKeysIsolateEnginesEvenWithSameToneIdAndIgnoreRenames() {
        val http1 = SpeechRoute(SpeechRoute.ENGINE_HTTP, "10", speakerName = "旧名", toneID = "shared")
        val http1Renamed = SpeechRoute(SpeechRoute.ENGINE_HTTP, "10", speakerName = "新名", toneID = "shared")
        val http2 = SpeechRoute(SpeechRoute.ENGINE_HTTP, "20", speakerName = "旧名", toneID = "shared")
        val plugin1 = SpeechRoute(SpeechRoute.ENGINE_PLUGIN, "eng", speakerName = "音色", toneID = "shared")
        val plugin2 = SpeechRoute(SpeechRoute.ENGINE_PLUGIN, "eng", speakerName = "音色", toneID = "shared")

        SpeechSpeedManager.setVoiceCorrection(http1, 1.40f)
        assertEquals(1.40f, SpeechSpeedManager.resolve(http1Renamed).effectiveMultiplier, 0.001f)
        assertEquals(1.00f, SpeechSpeedManager.resolve(http2).effectiveMultiplier, 0.001f)

        val keyP1 = SpeechSpeedManager.engineKeyFor(plugin1) { "pkg.one" to "ENG" }
        val keyP2 = SpeechSpeedManager.engineKeyFor(plugin2) { "pkg.two" to "ENG" }
        assertNotEquals(keyP1, keyP2)

        val sysDefault = SpeechRoute(SpeechRoute.ENGINE_SYSTEM, "", speakerName = "系统默认")
        val sysGoogle = SpeechRoute(SpeechRoute.ENGINE_SYSTEM, """{"title":"Google","value":"com.google.android.tts"}""", speakerName = "Google")
        assertEquals(SpeechSpeedManager.SYSTEM_DEFAULT_KEY, SpeechSpeedManager.engineKeyFor(sysDefault))
        assertEquals("system:com.google.android.tts", SpeechSpeedManager.engineKeyFor(sysGoogle))
    }

    @Test
    fun directSystemTtsWithFollowSystemReturnsNullInsteadOfFakingValue() {
        val sysRoute = SpeechRoute(SpeechRoute.ENGINE_SYSTEM, "")
        SpeechSpeedManager.setEngineCorrection(sysRoute, 1.50f)
        assertNull(SpeechSpeedManager.resolveDirectSystemTtsRate(followSystem = true, globalTtsSpeechRate = 5, route = sysRoute))
        // global 7 => (7+5)/10 = 1.2x; * 1.5x = 1.8x
        assertEquals(
            1.80f,
            SpeechSpeedManager.resolveDirectSystemTtsRate(followSystem = false, globalTtsSpeechRate = 7, route = sysRoute)!!,
            0.001f
        )
    }
}
