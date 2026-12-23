package io.legado.app.help.readaloud.speech

import android.app.Application
import android.net.Uri
import io.legado.app.data.entities.HttpTTS
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.javascript.Context
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class HttpTtsGatewayConfigTest {

    @Before
    fun setUp() {
        TtsEngineMetadataStore.resetForTest()
    }

    // Verify the generated rule's actual runtime output, not the spelling of
    // JSON escapes (Android JSONObject may escape forward slashes).
    private fun evaluateRule(rule: String, toneId: String): String {
        assertTrue(rule.startsWith("@js:"))
        val context = Context.enter()
        try {
            context.optimizationLevel = -1
            val scope = context.initStandardObjects()
            val inputs = "var speakText='测试 & 文本'; var speakSpeed=10; var currentToneID=" +
                JSONObject.quote(toneId) + ";\n"
            return Context.toString(context.evaluateString(scope, inputs + rule.removePrefix("@js:"), "gateway", 1, null))
        } finally {
            Context.exit()
        }
    }

    @Test
    fun roundTripsConfigJson() {
        val original = HttpTtsGatewayConfig(
            preset = HttpTtsGatewayPreset.POST_JSON,
            name = "本地语音",
            endpoint = "http://127.0.0.1:8080/api/tts",
            apiKey = "secret-key",
            model = "model-v1",
            textParam = "text",
            voiceParam = "speaker",
            speedParam = "rate",
            modelParam = "model",
            speedMode = HttpTtsSpeedMode.LEGADO_RAW,
            defaultVoice = "shiyu",
            voiceListUrl = "http://127.0.0.1:8080/api/voices",
            voiceListPath = "data.voices",
            voiceIdField = "code",
            voiceNameField = "label",
            voiceGroupField = "category",
            speakers = listOf(
                GatewaySpeakerEntry("shiyu", "诗雨", "女声"),
                GatewaySpeakerEntry("gunian", "顾念", "男声")
            ),
            extraParams = listOf(GatewayKeyValue("format", "wav")),
            extraHeaders = listOf(GatewayKeyValue("X-Test", "1")),
            synthesisThreadCount = 3
        )
        val decoded = HttpTtsGatewayConfig.fromJson(original.toJson())
        assertEquals(original, decoded)
    }

    @Test
    fun normalizesOpenAiSpeechAndVoiceUrls() {
        assertEquals(
            "https://api.openai.com/v1/audio/speech",
            HttpTtsGatewayCompiler.normalizeOpenAiSpeechUrl("https://api.openai.com/")
        )
        assertEquals(
            "https://api.openai.com/v1/audio/speech",
            HttpTtsGatewayCompiler.normalizeOpenAiSpeechUrl("https://api.openai.com/v1")
        )
        assertEquals(
            "https://example.com/custom/audio/speech",
            HttpTtsGatewayCompiler.normalizeOpenAiSpeechUrl("https://example.com/custom/audio/speech/")
        )
        val candidates = HttpTtsGatewayCompiler.openAiCandidateVoiceUrls("https://api.openai.com/v1")
        assertTrue("https://api.openai.com/v1/audio/voices" in candidates)
        assertTrue("https://api.openai.com/v1/voices" in candidates)
    }

    @Test
    fun compilesOpenAiGetAndPostSourcesWithValidCatalog() {
        val speakers = listOf(
            GatewaySpeakerEntry("v1", "音色一", "女声"),
            GatewaySpeakerEntry("v2", "音色二", "男声"),
            GatewaySpeakerEntry("v1", "重复", "其他")
        )
        val openAi = HttpTtsGatewayCompiler.compile(
            HttpTtsGatewayConfig(
                preset = HttpTtsGatewayPreset.OPENAI,
                name = "OpenAI TTS",
                endpoint = "https://api.openai.com/v1",
                apiKey = "sk-test",
                speakers = speakers
            )
        )
        val openAiRequest = evaluateRule(openAi.url, "v2").split(",", limit = 2)
        assertEquals("https://api.openai.com/v1/audio/speech", openAiRequest[0])
        val openAiOptions = JSONObject(openAiRequest[1])
        assertEquals("POST", openAiOptions.getString("method"))
        assertEquals("Bearer sk-test", openAiOptions.getJSONObject("headers").getString("Authorization"))
        val openAiBody = JSONObject(openAiOptions.getString("body"))
        assertEquals("测试 & 文本", openAiBody.getString("input"))
        assertEquals("v2", openAiBody.getString("voice"))
        assertEquals(setOf("v1", "v2"), HttpTTS.catalogIds(openAi.speakersJson, HttpTTS.Catalog.SPEAKERS))
        val groups = SpeechVoiceCatalogParser.parseSpeakerGroups(openAi.speakersJson)
        assertEquals(2, groups.size)

        val getSrc = HttpTtsGatewayCompiler.compile(
            HttpTtsGatewayConfig(
                preset = HttpTtsGatewayPreset.GET_QUERY,
                name = "本地 GET",
                endpoint = "http://127.0.0.1:61122/forward",
                textParam = "text",
                voiceParam = "voice",
                speedParam = "speed",
                speakers = listOf(GatewaySpeakerEntry("zhll_f2", "诗雨"))
            )
        )
        assertTrue(getSrc.url.startsWith("@js:"))
        assertTrue(getSrc.url.contains("encodeURIComponent"))
        assertTrue(!getSrc.url.contains(".endsWith("))
        val getRequest = Uri.parse(evaluateRule(getSrc.url, "zhll_f2"))
        assertEquals("/forward", getRequest.path)
        assertEquals("测试 & 文本", getRequest.getQueryParameter("text"))
        assertEquals("zhll_f2", getRequest.getQueryParameter("voice"))
        assertEquals(setOf("zhll_f2"), HttpTTS.catalogIds(getSrc.speakersJson, HttpTTS.Catalog.SPEAKERS))

        val postSrc = HttpTtsGatewayCompiler.compile(
            HttpTtsGatewayConfig(
                preset = HttpTtsGatewayPreset.POST_JSON,
                name = "自定义 POST",
                endpoint = "http://127.0.0.1:8080/tts",
                textParam = "input",
                voiceParam = "speaker",
                extraParams = listOf(GatewayKeyValue("streaming", "true"), GatewayKeyValue("sample_rate", "24000"))
            )
        )
        val postRequest = evaluateRule(postSrc.url, "speaker1").split(",", limit = 2)
        assertEquals("http://127.0.0.1:8080/tts", postRequest[0])
        val postOptions = JSONObject(postRequest[1])
        assertEquals("POST", postOptions.getString("method"))
        val postBody = JSONObject(postOptions.getString("body"))
        assertEquals("测试 & 文本", postBody.getString("input"))
        assertEquals("speaker1", postBody.getString("speaker"))
        assertEquals(true, postBody.get("streaming"))
        assertEquals(24000, postBody.getInt("sample_rate"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonHttpEndpoint() {
        HttpTtsGatewayCompiler.compile(
            HttpTtsGatewayConfig(name = "Bad", endpoint = "ftp://example.com/tts")
        )
    }

    @Test
    fun parsesVoicesFromMultipleJsonShapes() {
        val stringArr = HttpTtsGatewayVoiceFetcher.parseVoicesFromJson("""["alloy","nova","alloy"]""")
        assertEquals(listOf("alloy", "nova"), stringArr.map { it.id })

        val nested = HttpTtsGatewayVoiceFetcher.parseVoicesFromJson(
            """{"data":{"voices":[{"code":"s1","label":"诗雨","category":"女声"},{"code":"s2","label":"顾念","category":"男声"}]}}"""
        )
        assertEquals(2, nested.size)
        assertEquals("s1", nested[0].id)
        assertEquals("诗雨", nested[0].name)
        assertEquals("女声", nested[0].groupName)

        val dict = HttpTtsGatewayVoiceFetcher.parseVoicesFromJson(
            """{"voices":{"a":{"name":"甲","group":"默认"},"b":"乙"}}"""
        )
        assertEquals(2, dict.size)
        assertEquals("甲", dict[0].name)
        assertEquals("乙", dict[1].name)

        val mapped = HttpTtsGatewayVoiceFetcher.parseVoicesFromJson(
            jsonText = """{"meta":{"list":[{"vid":"x1","title":"测试音","tag":"旁白"}]}}""",
            listPath = "meta.list",
            idField = "vid",
            nameField = "title",
            groupField = "tag"
        )
        assertEquals(listOf(GatewaySpeakerEntry("x1", "测试音", "旁白")), mapped)
    }

    @Test
    fun parsesManualLinesAndIgnoresComments() {
        val parsed = HttpTtsGatewayVoiceFetcher.parseManualLines(
            """
            # 注释行
            
            shiyu=诗雨|女声
            gunian：顾念
            alias_only
            shiyu=重复忽略
            """.trimIndent()
        )
        assertEquals(
            listOf(
                GatewaySpeakerEntry("shiyu", "诗雨", "女声"),
                GatewaySpeakerEntry("gunian", "顾念", ""),
                GatewaySpeakerEntry("alias_only", "alias_only", "")
            ),
            parsed
        )
    }

    @Test
    fun metadataStorePersistsAndCleansGatewayProfile() {
        assertNull(TtsEngineMetadataStore.httpGatewayProfileJson(42L))
        TtsEngineMetadataStore.setHttpGatewayProfileJson(42L, """{"name":"Test"}""")
        assertNotNull(TtsEngineMetadataStore.httpGatewayProfileJson(42L))
        TtsEngineMetadataStore.onHttpTtsDeleted(listOf(42L))
        assertNull(TtsEngineMetadataStore.httpGatewayProfileJson(42L))
    }
}
