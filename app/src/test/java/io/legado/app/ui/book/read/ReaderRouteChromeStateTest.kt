package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class ReaderRouteChromeStateTest {
    @Test fun closeCompletionBelongsToOneRouteCommand() {
        val state=ReaderRouteChromeState()
        assertEquals(ReaderRouteChromePhase.HIDDEN,state.snapshot.phase)
        state.open()
        val old=state.beginClose()
        state.open()
        assertFalse(state.finishClose(old))
        val newer=state.beginClose()
        assertTrue(state.finishClose(newer))
        assertFalse(state.finishClose(newer))
        assertEquals(ReaderRouteChromePhase.HIDDEN,state.snapshot.phase)
    }
    @Test fun detachRevokesOutstandingCloseWithoutClosingNewRoute() {
        val state=ReaderRouteChromeState()
        state.open()
        val old=state.beginClose()
        state.detach()
        state.open()
        assertFalse(state.finishClose(old))
        assertEquals(ReaderRouteChromePhase.VISIBLE,state.snapshot.phase)
    }
}
