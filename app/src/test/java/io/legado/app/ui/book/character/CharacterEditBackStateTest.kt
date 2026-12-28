package io.legado.app.ui.book.character

import io.legado.app.ui.book.character.compose.CharacterEditDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterEditBackStateTest {
    private val opening = CharacterEditDraft(name = "Fixture role", biography = "Original")
    private val quiet = CharacterEditBackState(
        CharacterEditPhase.READY, dirty = false, modal = false, imeVisible = false,
        windowReady = true, inTaskParent = true, nativePlatform = true
    )

    @Test fun onlyQuietReadyOrLoadFailureAllowsNativeParentExit() {
        assertTrue(quiet.allowsPlatformExit())
        assertEquals(CharacterEditBackAction.EXIT, quiet.terminalAction())
        assertTrue(quiet.copy(phase = CharacterEditPhase.LOAD_FAILED).allowsPlatformExit())
        for (blocked in listOf(
            quiet.copy(dirty = true),
            quiet.copy(modal = true),
            quiet.copy(imeVisible = true),
            quiet.copy(imeVisible = null),
            quiet.copy(windowReady = false),
            quiet.copy(inTaskParent = false),
            quiet.copy(nativePlatform = false),
            quiet.copy(phase = CharacterEditPhase.LOADING),
            quiet.copy(phase = CharacterEditPhase.SAVING)
        )) assertFalse(blocked.allowsPlatformExit())
    }

    @Test fun textVoiceDefaultAndManualLevelChangesAreDirtyEvenWithoutTextDifference() {
        assertFalse(characterEditDraftChanged(null, opening))
        assertFalse(characterEditDraftChanged(opening, opening.copy()))
        assertTrue(characterEditDraftChanged(opening, opening.copy(biography = "Changed")))
        assertTrue(characterEditDraftChanged(opening, opening.copy(speechRouteJson = "new route", voiceSelectionChanged = true)))
        // The explicit default choice changes persisted policy even when the raw route is blank.
        assertTrue(characterEditDraftChanged(opening, opening.copy(voiceSelectionChanged = true)))
        assertTrue(characterEditDraftChanged(opening, opening.copy(roleLevelSelected = true)))
        assertFalse(characterEditDraftChanged(opening, opening.copy(biography = "Changed").copy(biography = opening.biography)))
    }

    @Test fun imeAndModalAndInactiveOwnerWinBeforeDirtyDiscardOrTerminalExit() {
        val dirty = quiet.copy(dirty = true)
        assertEquals(CharacterEditBackAction.HIDE_IME, dirty.copy(imeVisible = true).terminalAction())
        assertEquals(CharacterEditBackAction.IGNORE, dirty.copy(imeVisible = null).terminalAction())
        assertEquals(CharacterEditBackAction.IGNORE, dirty.copy(modal = true, imeVisible = true).terminalAction())
        assertEquals(CharacterEditBackAction.IGNORE, dirty.copy(windowReady = false).terminalAction())
        assertEquals(CharacterEditBackAction.CONFIRM_DISCARD, dirty.terminalAction())
        // Older/eInk fallback still offers a safe exit and never silently drops a dirty draft.
        assertEquals(CharacterEditBackAction.CONFIRM_DISCARD, dirty.copy(nativePlatform = false, imeVisible = null).terminalAction())
        assertEquals(CharacterEditBackAction.EXIT, quiet.copy(nativePlatform = false, imeVisible = null).terminalAction())
    }

    @Test fun loadingMayCancelWithoutDraftButSavingNeverExitsOrDiscards() {
        val loading = quiet.copy(phase = CharacterEditPhase.LOADING)
        assertFalse(loading.allowsPlatformExit())
        assertEquals(CharacterEditBackAction.EXIT, loading.terminalAction())
        assertEquals(CharacterEditBackAction.EXIT, loading.copy(imeVisible = null).terminalAction())
        assertEquals(CharacterEditBackAction.WAIT, loading.copy(dirty = true).terminalAction())
        val saving = quiet.copy(phase = CharacterEditPhase.SAVING)
        assertEquals(CharacterEditBackAction.WAIT, saving.terminalAction())
        assertEquals(CharacterEditBackAction.WAIT, saving.copy(dirty = true).terminalAction())
        assertEquals(CharacterEditBackAction.WAIT, saving.copy(imeVisible = null).terminalAction())
        for (phase in listOf(CharacterEditPhase.LOADING, CharacterEditPhase.SAVING)) {
            assertEquals(CharacterEditBackAction.HIDE_IME, quiet.copy(phase = phase, imeVisible = true).terminalAction())
            assertFalse(characterEditMayDiscard(opening, opening.copy(name = "Changed"),
                opening.copy(name = "Changed"), phase))
        }
    }

    @Test fun onlyExactCurrentPromptCanDiscardAndCancellationLeavesDraftUntouched() {
        val changed = opening.copy(speechRouteJson = "new route", voiceSelectionChanged = true)
        assertTrue(characterEditMayDiscard(opening, changed, changed.copy(), CharacterEditPhase.READY))
        // Cancellation removes only the prompt; the actual draft remains dirty.
        assertFalse(characterEditMayDiscard(opening, changed, null, CharacterEditPhase.READY))
        assertTrue(characterEditDraftChanged(opening, changed))
        // A delayed confirmation cannot discard a later edit or a no-op draft.
        assertFalse(characterEditMayDiscard(opening, changed.copy(biography = "Later"),
            changed, CharacterEditPhase.READY))
        assertFalse(characterEditMayDiscard(opening, opening, opening, CharacterEditPhase.READY))
    }

    @Test fun mutationGateAllowsOnlyOneReadyUnpromptedLiveSaveAdmission() {
        assertTrue(characterEditAllowsMutation(CharacterEditPhase.READY, false, true))
        assertFalse(characterEditAllowsMutation(CharacterEditPhase.SAVING, false, true))
        assertFalse(characterEditAllowsMutation(CharacterEditPhase.LOADING, false, true))
        assertFalse(characterEditAllowsMutation(CharacterEditPhase.LOAD_FAILED, false, true))
        assertFalse(characterEditAllowsMutation(CharacterEditPhase.READY, true, true))
        assertFalse(characterEditAllowsMutation(CharacterEditPhase.READY, false, false))
    }

    @Test fun positiveRoleRequiresExactCallerUuidAndRejectsReusedNumericId() {
        val selected = "0123456789abcdef0123456789abcdef"
        val reused = "abcdef0123456789abcdef0123456789"
        val proof = CharacterEditEntryIdentity(42L, true, selected)
        assertTrue(proof.validRequest())
        assertTrue(proof.matches(42L, selected))
        assertFalse(proof.matches(42L, reused))
        assertFalse(proof.matches(43L, selected))
        assertFalse(proof.matches(null, null))
        assertFalse(CharacterEditEntryIdentity(42L, false, null).validRequest())
        assertFalse(CharacterEditEntryIdentity(42L, true, "").validRequest())
        assertFalse(CharacterEditEntryIdentity(42L, true, "invalid").validRequest())
        assertFalse(CharacterEditEntryIdentity(42L, false, selected).validRequest())
    }

    @Test fun newRoleRejectsAnyUnexpectedUuidExtraAndNegativeIds() {
        val selected = "0123456789abcdef0123456789abcdef"
        val fresh = CharacterEditEntryIdentity(0L, false, null)
        assertTrue(fresh.validRequest())
        assertTrue(fresh.matches(null, null))
        assertFalse(fresh.matches(42L, selected))
        assertFalse(CharacterEditEntryIdentity(0L, true, selected).validRequest())
        assertFalse(CharacterEditEntryIdentity(0L, true, "").validRequest())
        assertFalse(CharacterEditEntryIdentity(0L, true, null).validRequest())
        assertFalse(CharacterEditEntryIdentity(-1L, false, null).validRequest())
    }
}
