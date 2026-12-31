package io.legado.app.ui.book.changecover

import org.junit.Assert.assertEquals
import org.junit.Test

class CoverSearchHeaderActionTest {
    @Test fun knownActualStatesReplaceEveryPreviousState() {
        for (previous in CoverSearchHeaderAction.entries) {
            assertEquals(CoverSearchHeaderAction.Stop, coverSearchHeaderAction(1, previous))
            assertEquals(CoverSearchHeaderAction.Refresh, coverSearchHeaderAction(0, previous))
            assertEquals(CoverSearchHeaderAction.Resume, coverSearchHeaderAction(2, previous))
        }
    }

    @Test fun nullAndUnknownStateKeepThePreviousActualAction() {
        for (previous in CoverSearchHeaderAction.entries) {
            assertEquals(previous, coverSearchHeaderAction(null, previous))
            assertEquals(previous, coverSearchHeaderAction(-1, previous))
            assertEquals(previous, coverSearchHeaderAction(3, previous))
        }
    }

    @Test fun preObserverStateRemainsInitialUntilKnownUpdate() {
        assertEquals(CoverSearchHeaderAction.Initial,
            coverSearchHeaderAction(null, CoverSearchHeaderAction.Initial))
        assertEquals(CoverSearchHeaderAction.Refresh,
            coverSearchHeaderAction(0, CoverSearchHeaderAction.Initial))
    }
}
