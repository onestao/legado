package io.legado.app.help.readaloud.speech

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class FileTtsRouteIdentityTest {
    private val code = "file:imported:example.http.tts/main"

    @Test fun canonicalFileRouteRoundTripsWithoutLowercasingSpeaker() {
        val route = SpeechRoute(
            engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = code,
            speakerName = "测试旁白", toneID = "$code#Narrator_A", source = SpeechRoute.SOURCE_MANUAL
        )
        assertEquals(route, SpeechRoute.fromJson(route.toJson()))
        assertEquals(route, SpeechRoute.fromTtsEngineValue(route.toJson()))
    }

    @Test fun bareAndMalformedFileIdentifiersNeverBecomeAndroidDefault() {
        for (raw in listOf(code, code.uppercase(), " $code", "file:malformed", "file:dev:example.http.tts/main")) {
            val route = SpeechRoute.fromTtsEngineValue(raw)
            assertEquals(SpeechRoute.ENGINE_PLUGIN, route.engineType)
            assertEquals(raw, route.engineValue)
            assertTrue(route.toneID.isBlank())
        }
        assertEquals(SpeechRoute.ENGINE_HTTP, SpeechRoute.fromTtsEngineValue("123").engineType)
        assertEquals(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.fromTtsEngineValue(null).engineType)
    }

    @Test fun mismatchedTypeWithReservedEngineMustSelectExplicitSpeakerAgain() {
        val wrong = SpeechRoute(SpeechRoute.ENGINE_SYSTEM, code, toneID = "$code#Narrator_A")
        val parsed = SpeechRoute.fromJson(wrong.toJson())
        assertEquals(SpeechRoute.ENGINE_PLUGIN, parsed.engineType)
        assertEquals(code, parsed.engineValue)
        assertTrue(parsed.toneID.isBlank())
    }
}
