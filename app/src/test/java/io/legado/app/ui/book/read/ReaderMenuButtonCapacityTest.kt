package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderMenuButtonCapacityTest {
    @Test fun sameNormalWidthThresholdsAndCap() {
        assertEquals(1, readerMenuButtonsPerPage(63f,1f))
        assertEquals(1, readerMenuButtonsPerPage(127f,1f))
        assertEquals(2, readerMenuButtonsPerPage(128f,1f))
        assertEquals(3, readerMenuButtonsPerPage(255f,1f))
        assertEquals(4, readerMenuButtonsPerPage(256f,1f))
        assertEquals(4, readerMenuButtonsPerPage(Float.POSITIVE_INFINITY,1f))
    }

    @Test fun largeFontSwitchRetainsExactBoundary() {
        assertEquals(4, readerMenuButtonsPerPage(256f,1.3f))
        assertEquals(2, readerMenuButtonsPerPage(256f,1.31f))
        assertEquals(3, readerMenuButtonsPerPage(351f,1.31f))
        assertEquals(4, readerMenuButtonsPerPage(352f,1.31f))
    }
}
