package io.legado.app.help.readaloud.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiTtsYamlParserTest {

    @Test
    fun parsesEnginesYamlWithAndWithoutType() {
        val withType = """
            !!org.nobody.multitts.tts.engine.EngineConfig
            engines:
            - code: huoshan
              name: 火山翻译
              note: ''
              type: inner
        """.trimIndent()
        val parsed1 = MultiTtsYamlParser.parseRootMap(withType)
        @Suppress("UNCHECKED_CAST")
        val engines1 = parsed1["engines"] as List<Map<String, Any?>>
        assertEquals(1, engines1.size)
        assertEquals("huoshan", engines1[0]["code"])
        assertEquals("火山翻译", engines1[0]["name"])
        assertEquals("inner", engines1[0]["type"])

        val withoutType = """
            !!org.nobody.multitts.tts.engine.EngineConfig
            engines:
            - code: xfpeiyin
              name: 讯飞配音
              note: null
        """.trimIndent()
        val parsed2 = MultiTtsYamlParser.parseRootMap(withoutType)
        @Suppress("UNCHECKED_CAST")
        val engines2 = parsed2["engines"] as List<Map<String, Any?>>
        assertEquals("xfpeiyin", engines2[0]["code"])
        assertNull(engines2[0]["type"])
        assertNull(engines2[0]["note"])
    }

    @Test
    fun parsesSpeakersWithBlockExtendUi() {
        val yaml = """
            xfpeiyin:
            - !!org.nobody.multitts.tts.speaker.Speaker
              avatar: haiyanglaoshi.png
              code: haiyanglaoshi
              desc: 稳重磁性、教育培训
              extendUI: null
              gender: 1
              locale: zh-CN
              name: 海洋老师
              note: null
              param: '559766770'
              pitch: 1.0
              sampleRate: 24000
              speed: 1.01
              type: 1
              volume: 1.0
            - !!org.nobody.multitts.tts.speaker.Speaker
              avatar: xinya.png
              code: xinya
              desc: 成熟知性、新闻资讯
              extendUI: |-
                [
                  {
                    "candidate": {
                      "533347185": "品质",
                      "130258": "标准"
                    },
                    "code": "style",
                    "name": "风格",
                    "value": "533347185"
                  }
                ]
              gender: 0
              locale: zh-CN
              name: 欣雅
              type: 0
              sampleRate: 16000
        """.trimIndent()

        val root = MultiTtsYamlParser.parseRootMap(yaml)
        @Suppress("UNCHECKED_CAST")
        val speakers = root["xfpeiyin"] as List<Map<String, Any?>>
        assertEquals(2, speakers.size)

        assertEquals("haiyanglaoshi", speakers[0]["code"])
        assertEquals("559766770", speakers[0]["param"])
        assertEquals(1L, speakers[0]["gender"])
        assertEquals(1.01, speakers[0]["speed"])
        assertNull(speakers[0]["extendUI"])

        assertEquals("xinya", speakers[1]["code"])
        assertEquals(0L, speakers[1]["gender"])
        assertEquals(0L, speakers[1]["type"])
        val extendUi = speakers[1]["extendUI"] as String
        assertTrue(extendUi.contains("533347185"))
        val styles = MultiTtsYamlParser.parseExtendUiStyles(extendUi)
        assertEquals(2, styles.size)
        assertEquals("style", styles[0].paramKey)
        assertEquals("533347185", styles[0].code)
        assertEquals(setOf("533347185", "130258"), styles.map { it.code }.toSet())

        val defaults = MultiTtsYamlParser.parseExtendUiDefaults(extendUi)
        assertEquals(mapOf("style" to "533347185"), defaults)
        val encoded = MultiTtsYamlParser.encodeExtendDefaultsJson(defaults)
        assertEquals(defaults, MultiTtsYamlParser.parseExtendDefaultsJson(encoded))
    }
}
