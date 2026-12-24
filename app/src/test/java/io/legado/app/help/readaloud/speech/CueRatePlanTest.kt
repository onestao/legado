package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.HttpTTS
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application
import android.content.Context
import io.legado.app.ui.book.read.config.VoiceSamplePlayer
import kotlinx.coroutines.runBlocking
import java.io.File
import org.robolectric.RuntimeEnvironment
import org.mozilla.javascript.Context as JsContext
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class CueRatePlanTest {
    @Test fun exactPercentSeparateFromLegacyAndEngineLimits() {
        assertEquals(100,GlobalSpeechRateScale.fromLegacy(5))
        assertEquals(500,GlobalSpeechRateScale.fromLegacy(45))
        assertEquals(0,GlobalSpeechRateScale.legacyRaw(25))
        assertEquals(5,GlobalSpeechRateScale.legacyRaw(105)-1)
        assertEquals(105,GlobalSpeechRateScale.step(100,1))
        assertEquals(95,GlobalSpeechRateScale.step(100,-1))
        assertEquals(50,GlobalSpeechRateScale.step(25,1))
        assertEquals(250,GlobalSpeechRateScale.restoredPercent(250))
        assertNull(GlobalSpeechRateScale.restoredPercent(501))
        assertEquals(25,GlobalSpeechRateScale.readStoredPercent(0,25))
        assertEquals(120,GlobalSpeechRateScale.readStoredPercent(7,25))
        assertEquals(500,GlobalSpeechRateScale.readStoredPercent(45,null))
        assertTrue(GlobalSpeechRateScale.clearPrecisionOnRestore(true,null))
        assertTrue(GlobalSpeechRateScale.clearPrecisionOnRestore(true,501))
        assertFalse(GlobalSpeechRateScale.clearPrecisionOnRestore(false,null))
        assertFalse(GlobalSpeechRateScale.clearPrecisionOnRestore(true,25))
        assertEquals(25,GlobalSpeechRateScale.restoredBackupPercent(0,25))
        assertNull(GlobalSpeechRateScale.restoredBackupPercent(7,25))
        assertEquals(105,GlobalSpeechRateScale.restoredBackupPercent(6,105))
        assertFalse(GlobalSpeechRateScale.advancedAllowed(null,25))
        assertFalse(GlobalSpeechRateScale.advancedAllowed(SpeechRoute(engineType="unknown"),25))
        assertTrue(GlobalSpeechRateScale.advancedAllowed(SpeechRoute(engineType=SpeechRoute.ENGINE_SYSTEM),25))
        assertTrue(GlobalSpeechRateScale.advancedAllowed(SpeechRoute(engineType=SpeechRoute.ENGINE_PLUGIN),35))
        assertFalse(GlobalSpeechRateScale.advancedAllowed(SpeechRoute(engineType=SpeechRoute.ENGINE_PLUGIN),400))
        val a=CueRatePlanner.pluginPlan(5,1f,1f,25)
        val b=CueRatePlanner.httpPlan(5,1f,HttpRateSupport.NATIVE_MULTIPLIER,25)
        assertEquals(.25f,a.pluginRate!!,.001f)
        assertEquals(5,b.speechRate)
        assertEquals(25,b.globalRatePercent)
        assertEquals(a.cacheToken,CueRatePlanner.pluginPlan(5,1f,1f,b.globalRatePercent).cacheToken)
        assertNotEquals(a.cacheToken,CueRatePlanner.pluginPlan(5,1f,1f,35).cacheToken)
        assertEquals(.35f,CueRatePlanner.systemPlan(5,1f,false,35).systemRate!!,.001f)
        assertNull(CueRatePlanner.systemPlan(10,1f,true,100).systemRate)
        assertEquals(11,CueRatePlanner.httpPlan(11,1f,HttpRateSupport.NATIVE_RAW,105).speechRate)
        assertEquals(20,CueRatePlanner.httpPlan(50,1f,HttpRateSupport.NATIVE_MULTIPLIER,500).speechRate)
        assertEquals(50,CueRatePlanner.httpPlan(50,1f,HttpRateSupport.LEGACY_UNKNOWN,500).speechRate)
        assertEquals(.55f,CueRatePlanner.httpPlan(6,1f,HttpRateSupport.NO_RATE,55).residual,.001f)
    }
    @Test fun aBARepeatedNativeRateDoesNotUsePlaybackCorrection() {
        val a = CueRatePlanner.pluginPlan(12, 0.9f, 0.8f)
        val b = CueRatePlanner.pluginPlan(12, 1.2f, 1.25f)
        assertEquals(0.864f, a.pluginRate!!, .001f)
        assertEquals(1.80f, b.pluginRate!!, .001f)
        assertEquals(1f, a.residual, .001f)
        assertEquals(1f, b.residual, .001f)
        assertNotEquals(a.cacheToken, b.cacheToken)
        assertEquals(a.cacheToken, CueRatePlanner.pluginPlan(12, .9f, .8f).cacheToken)
    }
    @Test fun httpRateModesRespectExplicitCapabilityAndLegacyContract() {
        val native = CueRatePlanner.httpPlan(12, .8f, HttpRateSupport.NATIVE_RAW)
        val legacy = CueRatePlanner.httpPlan(12, .8f, HttpRateSupport.LEGACY_UNKNOWN)
        val none = CueRatePlanner.httpPlan(12, .8f, HttpRateSupport.NO_RATE)
        assertEquals(10, native.speechRate)
        assertEquals(1f,native.residual,.001f)
        assertEquals(12,legacy.speechRate)
        assertEquals(.8f,legacy.residual,.001f)
        assertEquals(.96f,none.residual,.001f)
        assertNotEquals(native.cacheToken, legacy.cacheToken)
        assertEquals(20,CueRatePlanner.httpPlan(50,2f,HttpRateSupport.NATIVE_MULTIPLIER).speechRate)
    }
    @Test fun gatewayDeclarationMustMatchCompiledCurrentRule() {
        val profile = HttpTtsGatewayConfig(name="fixture",endpoint="https://fixture.invalid/v1",
            speedMode=HttpTtsSpeedMode.MULTIPLIER)
        val source = HttpTtsGatewayCompiler.compile(profile, 1)
        assertEquals(HttpRateSupport.NATIVE_MULTIPLIER,CueRatePlanner.httpSupport(source,profile))
        assertEquals(HttpRateSupport.LEGACY_UNKNOWN,CueRatePlanner.httpSupport(
            source.copy(url="@js: /* speakSpeed */ 'https://fixture.invalid'"),profile))
        val none = profile.copy(speedMode=HttpTtsSpeedMode.NONE)
        assertEquals(HttpRateSupport.NO_RATE,CueRatePlanner.httpSupport(
            HttpTtsGatewayCompiler.compile(none,1),none))
        val overridden = profile.copy(extraParams=listOf(GatewayKeyValue("speed","1.0")))
        assertEquals(HttpRateSupport.LEGACY_UNKNOWN,CueRatePlanner.httpSupport(
            HttpTtsGatewayCompiler.compile(overridden,1),overridden))
    }
    @Test fun actualPreviewFetcherUsesNativeRequestAndResidualWithoutDoubleRate() = runBlocking {
        TtsEngineMetadataStore.resetForTest()
        val profile = HttpTtsGatewayConfig(name="fixture", endpoint="https://fixture.invalid/v1")
        val native = HttpTtsGatewayCompiler.compile(profile, 51L)
        val legacy = HttpTTS(id=52L, name="legacy", url="https://fixture.invalid/raw")
        TtsEngineMetadataStore.setHttpGatewayProfileJson(native.id, profile.toJson())
        val a = SpeechRoute(engineType="http",engineValue=native.id.toString(),toneID="voice")
        val b = SpeechRoute(engineType="http",engineValue=legacy.id.toString(),toneID="voice")
        SpeechSpeedManager.setVoiceCorrection(a, .8f)
        SpeechSpeedManager.setVoiceCorrection(b, 1.25f)
        var requestedPercent = 120
        val requests = mutableListOf<Int>()
        val actualSpeeds = mutableListOf<Float>()
        VoiceSamplePlayer.configureForTest(
            httpFetcher = object: VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(httpTts: HttpTTS, route: SpeechRoute, speakText: String,
                    speakSpeed: Int, targetFile: File, maxBytes: Int) {
                    requests.add(speakSpeed)
                    if (httpTts.id == native.id) {
                        val js = JsContext.enter()
                        try {
                            js.optimizationLevel = -1
                            val input = "var speakText='fixture'; var speakSpeed=$speakSpeed; var currentToneID='voice';"
                            val result = JsContext.toString(js.evaluateString(js.initStandardObjects(),
                                input + httpTts.url.removePrefix("@js:"), "fixture", 1, null))
                            val body = JSONObject(JSONObject(result.substringAfter(",")).getString("body"))
                            assertEquals(speakSpeed/10.0,body.getDouble("speed"),.001)
                        } finally { JsContext.exit() }
                    }
                    targetFile.writeBytes(byteArrayOf(1,2,3))
                }
            },
            playbackBackend = object: VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(context: Context, file: File, playbackSpeed: Float,
                    onPlaying: () -> Unit) {
                    actualSpeeds.add(playbackSpeed)
                    onPlaying()
                }
            },
            httpSourceLookup = { if (it == native.id) native else legacy },
            speechRateProvider = { 12 }, speechRatePercentProvider = { requestedPercent }
        )
        try {
            val ctx = RuntimeEnvironment.getApplication()
            VoiceSamplePlayer.play(ctx,a)
            VoiceSamplePlayer.play(ctx,b)
            VoiceSamplePlayer.play(ctx,a)
            assertEquals(listOf(10,12,10), requests)
            assertEquals(listOf(1f,1.25f,1f), actualSpeeds)
            requestedPercent = 105
            VoiceSamplePlayer.play(ctx,a)
            VoiceSamplePlayer.play(ctx,b)
            requestedPercent = 120
            VoiceSamplePlayer.play(ctx,a)
            assertEquals(listOf(10,12,10,8,11,10),requests)
            assertEquals(listOf(1f,1.25f,1f,1f,1.25f,1f),actualSpeeds)
        } finally {
            VoiceSamplePlayer.resetForTest()
            TtsEngineMetadataStore.resetForTest()
        }
    }

    @Test fun fallbackThenSuccessfulPrimaryReopenRestoresRouteAndResidualTogether() {
        val a = SpeechRoute(engineType="plugin", engineValue="a")
        val b = SpeechRoute(engineType="http", engineValue="b")
        val pa = CueRatePlanner.pluginPlan(10,1f,.8f)
        val pb = CueRatePlanner.httpPlan(10,1.25f,HttpRateSupport.LEGACY_UNKNOWN)
        val tag = CueAttributionState(CuePlaybackAttribution(a,false,pa))
        tag.record(b,true,pb)
        assertEquals(CuePlaybackAttribution(b,true,pb),tag.current)
        tag.record(a,false,pa)
        assertEquals(CuePlaybackAttribution(a,false,pa),tag.current)
    }

    @Test fun systemFollowNeverInventsOsRate() {
        val native = CueRatePlanner.systemPlan(12,.8f,false)
        val follow = CueRatePlanner.systemPlan(10,.8f,true)
        assertEquals(.96f,native.systemRate!!,.001f)
        assertEquals(1f,native.residual,.001f)
        assertNull(follow.systemRate)
        assertEquals(.8f,follow.residual,.001f)
        assertNotEquals(native.cacheToken,follow.cacheToken)
    }
}
