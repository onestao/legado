package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class ContentEditHeaderGateTest {
    @Test fun staleViewCannotClaimAndDoesNotConsumeAValidSave() {
        val gate = ContentEditHeaderGate()
        assertFalse(gate.claimSave(false))
        assertTrue(gate.isOpen)
        assertTrue(gate.claimSave(true))
        assertFalse(gate.isOpen)
        assertFalse(gate.claimSave(true))
    }

    @Test fun separateViewOwnersDoNotShareSaveAuthority() {
        val first = ContentEditHeaderGate()
        val second = ContentEditHeaderGate()
        assertTrue(first.claimSave(true))
        assertTrue(second.isOpen)
        assertTrue(second.claimSave(true))
    }

    @Test fun clipboardPayloadMatchesPriorNullableToolbarTitle() {
        assertEquals("Chapter 1\nline 1\nline 2", contentEditCopyAll("Chapter 1", StringBuilder("line 1\nline 2")))
        assertEquals("null\n正文", contentEditCopyAll(null, "正文"))
        assertEquals("\n", contentEditCopyAll("", ""))
        assertEquals("Title\nnull", contentEditCopyAll("Title", null))
    }
}
