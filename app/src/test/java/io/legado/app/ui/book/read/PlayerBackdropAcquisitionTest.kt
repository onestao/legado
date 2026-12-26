package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class PlayerBackdropAcquisitionTest {
    @Test fun onlyActualNewGenerationMayRevealAndMissImmediatelyResets() {
        val initial = PlayerBackdropAcquisition()
        assertEquals(1f, initial.maskAlpha(-1,0f),0f)
        val first = initial.observed(true)
        assertEquals(1,first.generation)
        assertEquals(1f, first.maskAlpha(0,0f),0f)
        assertEquals(.5f, first.maskAlpha(1,.5f),0f)
        assertEquals(0f, first.maskAlpha(1,0f),0f)
        assertSame(first,first.observed(true))
        val loss = first.observed(false)
        assertEquals(1f, loss.maskAlpha(1,0f),0f)
        assertSame(loss,loss.observed(false))
        val retry = loss.observed(true)
        assertEquals(2,retry.generation)
        assertEquals(1f,retry.maskAlpha(1,0f),0f)
        assertEquals(.25f,retry.maskAlpha(2,.25f),0f)
        assertEquals(1f,retry.maskAlpha(2,Float.NaN),0f)
    }
}
