package io.legado.app.ui.book.character.compose

import org.junit.Assert.*
import org.junit.Test

class KnowledgePresentationPolicyTest {
    @Test fun blockedSelectedRowCannotBeCountedForImport() {
        val rows = listOf(true to false, true to true, false to true)
        assertEquals(1, KnowledgePresentationPolicy.selectedCount(rows, false))
    }

    @Test fun atomicUndoShowsNonSelectableButVerifiedRows() {
        val rows = listOf(true to false, false to false, true to false)
        assertEquals(2, KnowledgePresentationPolicy.selectedCount(rows, true))
        assertFalse(KnowledgePresentationPolicy.canConfirm(false, false, 2))
    }

    @Test fun confirmationRemainsDisabledDuringWorkOrNoSelectedItems() {
        assertFalse(KnowledgePresentationPolicy.canConfirm(true, true, 2))
        assertFalse(KnowledgePresentationPolicy.canConfirm(false, true, 0))
        assertTrue(KnowledgePresentationPolicy.canConfirm(false, true, 2))
    }

    @Test fun hiddenSelectedCountDoesNotChangeGlobalSelection() {
        assertEquals(3, KnowledgePresentationPolicy.hiddenSelectedCount(5, 2))
        assertEquals(0, KnowledgePresentationPolicy.hiddenSelectedCount(2, 4))
    }

    @Test fun editingEitherFieldOrVoiceRequiresDiscardConfirmation() {
        assertFalse(KnowledgePresentationPolicy.hasDraftChanges(mapOf("name" to "林舟"),
            mapOf("name" to "林舟"), "voice-a", "voice-a"))
        assertTrue(KnowledgePresentationPolicy.hasDraftChanges(mapOf("name" to "林舟"),
            mapOf("name" to "林船"), "voice-a", "voice-a"))
        assertTrue(KnowledgePresentationPolicy.hasDraftChanges(emptyMap(), emptyMap(), "voice-a", "voice-b"))
    }

    @Test fun candidateSearchUsesNameAndSubtitleWithoutChangingMatchingRules() {
        assertTrue(KnowledgePresentationPolicy.nameMatches("Azure Xiaoxiao", "本地音色／XiaoxiaoNeural", " xiaoxiaoNEURAL "))
        assertFalse(KnowledgePresentationPolicy.nameMatches("Azure Xiaoxiao", "本地音色", "别人的声音"))
    }
}
