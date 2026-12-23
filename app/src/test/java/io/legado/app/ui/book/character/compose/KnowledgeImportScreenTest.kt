package io.legado.app.ui.book.character.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeImportScreenTest {
    @Test fun defaultsRequireExplicitChoices() {
        val state = KnowledgeImportUiState()
        assertEquals(KnowledgeUiStage.SOURCE, state.stage)
        assertEquals(KnowledgeRelationScope.READ, state.relationScope)
        assertEquals(KnowledgeCastingPolicy.PRESERVE, state.castingPolicy)
        assertFalse(state.allowWeb)
        assertFalse(state.allowReuse)
        assertFalse(state.canConfirm)
        assertFalse(state.cancellable)
    }

    @Test fun statusAndNameSearchAllowsLocalVoiceNamesButNotInternalId() {
        val role = KnowledgeUiRow("private-internal-id", "主角", "青年男声",
            status = KnowledgeRowStatus.REVIEW,
            alternatives = listOf(KnowledgeUiAlternative("hidden-engine-id", "晨光", match = KnowledgeVoiceMatch.SIMILAR)))
        val conflict = KnowledgeUiRow("other-id", "配角", "青年女声", status = KnowledgeRowStatus.CONFLICT)
        assertEquals(listOf(role), filterKnowledgeRows(listOf(role, conflict), "晨光", KnowledgeRowStatus.REVIEW))
        assertEquals(listOf(conflict), filterKnowledgeRows(listOf(role, conflict), "青年", KnowledgeRowStatus.CONFLICT))
        assertTrue(filterKnowledgeRows(listOf(role, conflict), "private-internal-id", null).isEmpty())
    }

    @Test fun filteredBulkSelectionDoesNotIncludeBlockedChanges() {
        val eligible = KnowledgeUiRow("one", "甲", status = KnowledgeRowStatus.NEW)
        val blocked = KnowledgeUiRow("two", "乙", status = KnowledgeRowStatus.CONFLICT, selectable = false)
        val duplicate = eligible.copy(title = "甲另名")
        assertEquals(listOf("one"), selectableKnowledgeIds(listOf(eligible, blocked, duplicate)))
        assertTrue(selectableKnowledgeIds(listOf(blocked)).isEmpty())
    }
}
