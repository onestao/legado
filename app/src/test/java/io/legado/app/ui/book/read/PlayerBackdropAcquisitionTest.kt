package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class PlayerBackdropAcquisitionTest {
    @Test fun onlyActualNewGenerationMayRevealAndMissImmediatelyResets() {
        val initial = PlayerBackdropAcquisition()
        assertEquals(1f, initial.maskAlpha(true,0),0f)
        assertEquals(1f, initial.maskAlpha(false,0),0f)
        val first = initial.observed(true)
        assertEquals(1,first.generation)
        assertEquals(1f, first.maskAlpha(true,0),0f)
        assertEquals(1f, first.maskAlpha(false,1),0f)
        // Verified current draw is visible immediately, no artificial opaque frame.
        assertEquals(0f, first.maskAlpha(true,1),0f)
        assertSame(first,first.observed(true))
        val loss = first.observed(false)
        assertEquals(1f, loss.maskAlpha(true,1),0f)
        assertSame(loss,loss.observed(false))
        val retry = loss.observed(true)
        assertEquals(2,retry.generation)
        assertEquals(1f,retry.maskAlpha(true,1),0f)
        assertEquals(1f,retry.maskAlpha(false,2),0f)
        assertEquals(0f,retry.maskAlpha(true,2),0f)
    }
}
