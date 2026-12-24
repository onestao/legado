package io.legado.app.ui.book.read
import org.junit.Assert.*
import org.junit.Test

class ReaderPresentationEpochTest {
    @Test fun reopenedMenuInvalidatesPendingClose() {
        val gate = ReaderPresentationEpoch()
        val first = gate.advance(); val close = gate.advance()
        assertFalse(gate.isCurrent(first))
        val reopened = gate.advance()
        assertFalse(gate.consume(close))
        assertTrue(gate.isCurrent(reopened))
    }
    @Test fun closeCompletionConsumedExactlyOnce() {
        val gate = ReaderPresentationEpoch(); val close = gate.advance()
        assertTrue(gate.consume(close)); assertFalse(gate.consume(close))
    }
    @Test fun playerHideOrCollapseInvalidatesDelayedOpenFrame() {
        val gate = ReaderPresentationEpoch(); val opening = gate.advance(); val collapse = gate.advance()
        assertFalse(gate.isCurrent(opening)); assertTrue(gate.isCurrent(collapse))
    }
    @Test fun activeBusinessCompletionBlocksReopen() {
        assertFalse(mayReopenReaderMenu(true,true))
        assertTrue(mayReopenReaderMenu(true,false))
        assertTrue(mayReopenReaderMenu(false,false))
        assertTrue(mayReopenReaderMenu(false,true))
    }
    @Test fun gatedBusinessCallbackIsNotInvalidatedByReopen() {
        val gate = ReaderPresentationEpoch(); val token = gate.advance()
        if (mayReopenReaderMenu(true,true)) gate.advance()
        assertTrue(gate.consume(token)); assertFalse(gate.consume(token))
    }
}
