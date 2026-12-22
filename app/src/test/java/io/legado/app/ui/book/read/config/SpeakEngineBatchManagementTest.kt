package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakEngineBatchManagementTest {
    @Test
    fun searchFindsEngineAndPublicVoiceLabelsButNotLoginUrl() {
        val group = SpeechVoiceEngineGroup(
            key = "http:56",
            title = "Next Edge",
            subtitle = "",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "56",
            options = listOf(
                SpeechVoiceOption("voice-a", "http", "56", "Next Edge", "晓晓", "cmn-Xiao", groupName = "中文")
            ),
            loginUrl = "https://example.invalid?key=sensitive"
        )
        assertTrue(group.matchesEngineSearch("  eDgE  "))
        assertTrue(group.matchesEngineSearch("晓晓"))
        assertTrue(group.matchesEngineSearch("中文"))
        assertTrue(group.matchesEngineSearch("CMN-XIAO"))
        assertFalse(group.matchesEngineSearch("sensitive"))
    }

    @Test
    fun deletePreflightRequiresEverySelectedSourceToRemainUnchangedAndUnreferenced() {
        val first = HttpTTS(id = 10, name = "第一项")
        val second = HttpTTS(id = 20, name = "第二项")
        val selection = listOf(first, second)
        val rows = selection.associateBy { it.id }
        requireUnreferencedHttpTtsBatch(selection, setOf(99L), rows::get)
        assertTrue(runCatching {
            requireUnreferencedHttpTtsBatch(selection, setOf(20L), rows::get)
        }.exceptionOrNull()?.message.orEmpty().contains("未删除任何音源"))
        assertTrue(runCatching {
            requireUnreferencedHttpTtsBatch(selection, emptySet()) {
                if (it == second.id) second.copy(name = "确认后改名") else rows[it]
            }
        }.exceptionOrNull()?.message.orEmpty().contains("已变更"))
    }
}
