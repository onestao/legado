package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import org.junit.Assert.*
import org.junit.Test

class PluginSpeakerManagementItemsTest {
    @Test fun preservesExactCaseSensitiveIdsAndVanishedSuppressionWithoutPlayableDescriptor() {
        fun voice(code: String) = TtsVoicePackSpeaker("id:$code", "arbitrary-service", code, "Voice $code")
        val upper = voice("A")
        val lower = voice("a")
        val removed = voice("removed")
        val result = pluginSpeakerManagementItems(
            listOf(upper, lower, removed, upper),
            mapOf(
                "A" to PluginSpeakerStatus.DISABLED,
                "removed" to PluginSpeakerStatus.REMOVED,
                "unknown" to PluginSpeakerStatus.REMOVED,
                "vanished-disabled" to PluginSpeakerStatus.DISABLED,
                "never-suppressed" to PluginSpeakerStatus.ENABLED
            )
        )
        assertEquals(listOf("A", "a", "removed", "unknown", "vanished-disabled"), result.map { it.code })
        assertEquals(listOf(PluginSpeakerStatus.DISABLED, PluginSpeakerStatus.ENABLED,
            PluginSpeakerStatus.REMOVED, PluginSpeakerStatus.REMOVED, PluginSpeakerStatus.DISABLED), result.map { it.status })
        assertSame(upper, result[0].speaker)
        assertSame(lower, result[1].speaker)
        assertSame(removed, result[2].speaker)
        assertNull(result[3].speaker)
        assertNull(result[4].speaker)
        assertEquals("unknown", result[3].name)
    }
}
