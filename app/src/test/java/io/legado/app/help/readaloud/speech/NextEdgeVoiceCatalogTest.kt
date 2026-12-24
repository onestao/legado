package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.HttpTTS
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextEdgeVoiceCatalogTest {
    private fun bundled(): HttpTTS {
        val path = listOf("src/main/assets/defaultData/httpTTS.json", "app/src/main/assets/defaultData/httpTTS.json")
            .map(::File).first { it.isFile }
        return HttpTTS.fromJsonArray(path.readText()).getOrThrow().single { it.id == 1768175007437L }
    }

    @Test
    fun bundledLoginTableSupplies39LocalVoiceOptions() {
        val groups = NextEdgeVoiceCatalog.groups(bundled())
        assertEquals(39, groups.flatMap { it.items }.map { it.toneID }.distinct().size)
        assertTrue(groups.any { it.groupId == "zh-TW" && it.items.size == 3 })
        assertTrue(groups.flatMap { it.items }.any { it.toneID == "zh-CN-XiaoxiaoNeural" })
    }

    @Test
    fun perRequestVoiceAndStyleDoNotModifySavedSourceOrDefaultCalls() {
        val source = bundled()
        val original = source.jsLib
        val rule = "apiurl(speakText,speakSpeed);"
        assertNull(NextEdgeVoiceCatalog.adapt(source, rule, null, null))
        val first = NextEdgeVoiceCatalog.adapt(source, rule, "zh-CN-XiaoxiaoNeural", null)
        val second = NextEdgeVoiceCatalog.adapt(source, rule, "zh-CN-XiaoyiNeural", "chat")
        assertNotNull(first)
        assertEquals(first, second)
        assertTrue(first!!.body.contains("currentToneID, currentEmotionTag"))
        assertTrue(first.library.contains("selectedTone || fyrM[fyr]"))
        assertEquals(original, source.jsLib)
        assertTrue(runCatching { NextEdgeVoiceCatalog.adapt(source, rule, "bad-id", null) }.isFailure)
        assertNull(NextEdgeVoiceCatalog.adapt(source.copy(url = "https://example.invalid/tts"), rule, "zh-CN-XiaoxiaoNeural", null))
    }
}
