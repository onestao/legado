package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test

class ReaderRuleBackStateTest {
    private fun ReaderRuleBackState.quiet() = quiet(true, true, false, false)

    @Test fun onlyCurrentSettledFrameAndQuietModelCanRelease() {
        val state = ReaderRuleBackState()
        assertFalse(state.quiet())
        state.invalidateFrame(1)
        state.reportFrame(0, true)
        assertFalse(state.quiet())
        state.reportFrame(1, true)
        assertTrue(state.quiet())
        assertFalse(state.quiet(false, true, false, false)) // busy/loading/drag/write
        assertFalse(state.quiet(true, false, false, false))
        assertFalse(state.quiet(true, true, true, false))
        assertFalse(state.quiet(true, true, false, true))
        state.invalidateFrame(2)
        state.reportFrame(1, true)
        assertFalse(state.quiet())
        state.reportFrame(2, false)
        assertFalse(state.quiet())
        state.reportFrame(2, true)
        assertTrue(state.quiet())
    }

    @Test fun exactDialogAdmissionAndAsyncPreparationHandoffNeverReleaseEarly() {
        val state = ReaderRuleBackState()
        state.reportFrame(0, true)
        val preparation = Any()
        val first = Any()
        val second = Any()
        state.prepare(preparation)
        assertFalse(state.quiet())
        state.admitDialog(first)
        state.prepared(preparation)
        assertFalse(state.quiet())
        state.detachDialog(first) // no attach yet: cannot release pending admission
        assertFalse(state.quiet())
        state.attachDialog(first)
        state.admitDialog(second)
        state.detachDialog(first) // next modal pending
        assertFalse(state.quiet())
        state.attachDialog(second)
        state.detachDialog(first)
        assertFalse(state.quiet())
        state.detachDialog(second)
        assertTrue(state.quiet())
    }

    @Test fun searchIdentityAndExternalHandoffStayGuarded() {
        val state = ReaderRuleBackState()
        state.reportFrame(0, true)
        data class EqualToken(val key: String)
        val old = EqualToken("same")
        val new = EqualToken("same")
        state.searchFocus(old, true)
        state.searchFocus(new, true)
        state.searchFocus(old, false)
        assertFalse(state.quiet())
        state.searchFocus(new, false)
        assertTrue(state.quiet())
        state.externalStarted()
        assertFalse(state.quiet())
        val dialog = Any()
        state.admitDialog(dialog) // actual ActivityResult opened dialog
        state.externalCompleted()
        assertFalse(state.quiet())
        state.attachDialog(dialog)
        state.detachDialog(dialog)
        assertTrue(state.quiet())
    }

    @Test fun overlappingPreparationsAndCleanupAreIdentityScoped() {
        val state = ReaderRuleBackState()
        state.reportFrame(0, true)
        val one = Any()
        val two = Any()
        state.prepare(one)
        state.prepare(two)
        state.prepared(one)
        state.prepared(Any())
        assertFalse(state.quiet())
        state.prepared(two)
        assertTrue(state.quiet())
        state.clear()
        assertFalse(state.quiet())
    }
}
