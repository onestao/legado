package io.legado.app.ui.book.character

import org.junit.Assert.*
import org.junit.Test

class CharacterRoleBackStateTest {
    @Test fun overlappingCastingDeleteAndMigrationReleaseOnlyLastOwner() {
        val transitions = mutableListOf<Boolean>()
        val state = CharacterRoleBackState { transitions += it }
        val migration = state.begin(CharacterRoleBackReason.IDENTITY_MIGRATION)
        val cast = state.begin(CharacterRoleBackReason.CASTING)
        val delete = state.begin(CharacterRoleBackReason.DELETE)
        assertTrue(state.guarded)
        assertEquals(listOf(true), transitions)
        state.end(cast)
        state.end(migration)
        assertTrue(state.guarded)
        state.end(cast)
        assertTrue(state.guarded)
        state.end(delete)
        assertFalse(state.guarded)
        assertEquals(listOf(true, false), transitions)
    }

    @Test fun quickPickerToVisibleToSpeechWriteNeverReleasesEarly() {
        val transitions = mutableListOf<Boolean>()
        val state = CharacterRoleBackState { transitions += it }
        val quick = state.begin(CharacterRoleBackReason.QUICK_PICKER_PENDING)
        val dialog = state.begin(CharacterRoleBackReason.PICKER_VISIBLE)
        state.end(quick)
        val write = state.begin(CharacterRoleBackReason.SPEECH_WRITE)
        state.end(dialog)
        assertTrue(state.guarded)
        assertEquals(listOf(true), transitions)
        state.end(write)
        assertFalse(state.guarded)
        assertEquals(listOf(true, false), transitions)
    }

    @Test fun foreignAndDisposedEditorLeasesCannotReleaseNewOwner() {
        val transitions = mutableListOf<Boolean>()
        val state = CharacterRoleBackState { transitions += it }
        val other = CharacterRoleBackState()
        val first = state.begin(CharacterRoleBackReason.RELATION_EDITOR)
        val successor = state.begin(CharacterRoleBackReason.RELATION_EDITOR)
        val write = state.begin(CharacterRoleBackReason.RELATION_WRITE)
        val foreign = other.begin(CharacterRoleBackReason.RELATION_EDITOR)
        state.end(foreign)
        state.end(first)
        state.end(first)
        state.end(successor)
        assertTrue(state.guarded)
        state.end(write)
        assertFalse(state.guarded)
        assertEquals(listOf(true, false), transitions)
        assertTrue(other.guarded)
        other.end(foreign)
        assertFalse(other.guarded)
    }
}
