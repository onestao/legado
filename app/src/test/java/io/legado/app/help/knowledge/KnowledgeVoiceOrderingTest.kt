package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test

class KnowledgeVoiceOrderingTest {
    private data class Candidate(
        val id: Int,
        val saved: Boolean = false,
        val chosen: Boolean = false,
        val selected: Boolean = false
    )

    @Test fun savedAndPreviewAdaptationsPrecedeUnknownWithoutReorderingTies() {
        val source = listOf(
            Candidate(0), Candidate(1, chosen = true, selected = true),
            Candidate(2, saved = true), Candidate(3),
            Candidate(4, saved = true, chosen = true), Candidate(5, chosen = true)
        )
        val sorted = KnowledgeVoiceWorkflow.adaptationOrder(source) {
            KnowledgeVoiceWorkflow.adaptationPriority(it.saved, it.chosen)
        }
        assertEquals(listOf(2, 4, 1, 5, 0, 3), sorted.map { it.id })
        assertEquals(source.associateBy { it.id }, sorted.associateBy { it.id })
    }

    @Test fun staleDisabledAndMissingLocalRoutesAreNotSavedAdaptations() {
        val identity = KnowledgeVoiceHint(engine = "edge", voiceId = "1", mode = "online")
        val voice = KnowledgeLocalVoice("route", identity)
        assertTrue(KnowledgeVoiceWorkflow.savedAssociationUsable(voice, identity))
        assertFalse(KnowledgeVoiceWorkflow.savedAssociationUsable(null, identity))
        assertFalse(KnowledgeVoiceWorkflow.savedAssociationUsable(voice.copy(available = false), identity))
        assertFalse(KnowledgeVoiceWorkflow.savedAssociationUsable(voice.copy(hint = identity.copy(voiceId = "2")), identity))
    }

    @Test fun sameNamesDoNotProvePriorAdaptationAcrossSources() {
        val original = KnowledgeVoiceHint(engine = "edge", voiceId = "1", displayName = "音色一")
        assertTrue(KnowledgeVoiceWorkflow.sameExternal(original, original, false))
        assertFalse(KnowledgeVoiceWorkflow.sameExternal(original, original.copy(voiceId = "2"), true))
        assertFalse(KnowledgeVoiceWorkflow.sameExternal(original, original.copy(engine = "vivo"), true))
        assertFalse(KnowledgeVoiceWorkflow.sameExternal(original, original.copy(modelVersion = "v2"), true))
        val nameOnly = KnowledgeVoiceHint(displayName = "音色一")
        assertTrue(KnowledgeVoiceWorkflow.sameExternal(nameOnly, nameOnly, true))
        assertFalse(KnowledgeVoiceWorkflow.sameExternal(nameOnly, nameOnly, false))
        assertFalse(KnowledgeVoiceWorkflow.sameExternal(KnowledgeVoiceHint(), KnowledgeVoiceHint(), true))
    }
}
