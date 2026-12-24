package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.TtsCustomConfigEntry
import io.legado.tts.plugin.api.TtsPluginContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPluginCustomConfigContractTest {

    @Test
    fun apiVersionIsV2WithCustomConfigCapability() {
        assertEquals(2, TtsPluginContract.API_VERSION)
        assertEquals(0, TtsPluginContract.API_MINOR_VERSION)
        assertEquals("config_activity", TtsPluginContract.CAP_CONFIG_ACTIVITY)
        assertEquals("io.legado.tts.plugin.ACTION_TTS_PLUGIN_CONFIG", TtsPluginContract.ACTION_TTS_PLUGIN_CONFIG)
        assertEquals("io.legado.tts.plugin.CONFIG_ACTIVITY", TtsPluginContract.META_CONFIG_ACTIVITY)
        val entry = TtsCustomConfigEntry(activityClass = ".CustomConfigActivity")
        assertEquals("高级配置", entry.actionLabel)
        assertTrue(entry.description.isEmpty())
    }

    @Test
    fun mergeCustomConfigJsonUpdatesAndRemovesNullKeys() {
        val current = mapOf(
            "cookies" to "old=1",
            "requestIntervalMs" to "1000",
            "obsolete" to "remove-me"
        )
        val merged = TtsPluginManager.mergeCustomConfigJson(
            current = current,
            resultJson = """{"cookies":"new=2","roundDelayMs":5000,"obsolete":null}"""
        )
        assertEquals(
            mapOf(
                "cookies" to "new=2",
                "requestIntervalMs" to "1000",
                "roundDelayMs" to "5000"
            ),
            merged
        )
    }

    @Test
    fun mergeCustomConfigJsonFailsClosedOnInvalidInput() {
        val current = mapOf("a" to "1")
        assertNull(TtsPluginManager.mergeCustomConfigJson(current, ""))
        assertNull(TtsPluginManager.mergeCustomConfigJson(current, "[]"))
        assertNull(TtsPluginManager.mergeCustomConfigJson(current, "{not-json"))
    }
}
