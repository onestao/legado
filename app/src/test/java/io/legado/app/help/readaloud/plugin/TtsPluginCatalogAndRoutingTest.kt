package io.legado.app.help.readaloud.plugin

import android.app.Application
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsEngineDescriptor
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class TtsPluginCatalogAndRoutingTest {

    @Test
    fun speechRouteRoundTripsPluginType() {
        val route = SpeechRoute(
            engineType = SpeechRoute.ENGINE_PLUGIN,
            engineValue = "demo_engine",
            speakerName = "晓明",
            toneID = "xiaoming",
            emotionName = "开心",
            emotionTag = "happy",
            source = SpeechRoute.SOURCE_MANUAL
        )
        val parsed = SpeechRoute.fromTtsEngineValue(route.toJson())
        assertEquals(SpeechRoute.ENGINE_PLUGIN, parsed.engineType)
        assertEquals("demo_engine", parsed.engineValue)
        assertEquals("xiaoming", parsed.toneID)
        assertEquals("happy", parsed.emotionTag)
    }

    @Test
    fun pluginGroupsReportMissingPluginWarningAndStyles() {
        val engine = TtsVoicePackEngine(engineCode = "demo_pack", name = "示例语音包", isOffline = false)
        val speaker = TtsVoicePackSpeaker(
            id = "demo_pack:v1",
            engineCode = "demo_pack",
            code = "v1",
            name = "语音一",
            stylesJson = """[{"code":"warm","name":"温暖","paramKey":"style"}]"""
        )

        val unloaded = SpeechVoiceCatalogRepository.pluginGroups(
            engines = listOf(engine),
            speakers = listOf(speaker),
            providers = emptyList()
        )
        assertEquals(1, unloaded.size)
        assertTrue(unloaded[0].warning.isNotBlank())
        assertEquals(1, unloaded[0].emotions.size)
        assertEquals("warm", unloaded[0].emotions[0].emotionTag)

        val fakeProvider = object : TtsEngineProvider {
            override val descriptor = TtsEngineDescriptor(
                engineCode = "demo_pack",
                displayName = "示例插件",
                mode = TtsEngineMode.ONLINE
            )

            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData {
                return TtsAudioData.Pcm16Mono(24000, ByteArray(0))
            }
        }
        val loaded = SpeechVoiceCatalogRepository.pluginGroups(
            engines = listOf(engine),
            speakers = listOf(speaker),
            providers = listOf(fakeProvider)
        )
        assertEquals("", loaded[0].warning)
        assertEquals(SpeechRoute.ENGINE_PLUGIN, loaded[0].engineType)
    }

    @Test
    fun pluginRouteIdentityIgnoresDisplayRename() {
        val a = ReadAloudSpeakerGroupItem(
            engineType = SpeechRoute.ENGINE_PLUGIN,
            engineValue = "demo_pack",
            toneID = "v1",
            speakerName = "旧名"
        )
        val b = a.copy(speakerName = "新名")
        assertEquals(SpeechVoiceGroupRepository.itemKey(a), SpeechVoiceGroupRepository.itemKey(b))
    }
}
