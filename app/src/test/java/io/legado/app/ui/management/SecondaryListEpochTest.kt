package io.legado.app.ui.management

import org.junit.Assert.*
import org.junit.Test

class SecondaryListEpochTest {
    @Test fun previousFiltersCannotPublishAfterRoundTrip() {
        val epochs = SecondaryListEpoch()
        val first = epochs.begin()
        val second = epochs.begin()
        val third = epochs.begin()
        assertFalse(epochs.accepts(first))
        assertFalse(epochs.accepts(second))
        assertTrue(epochs.accepts(third))
    }

    @Test fun galleryCannotSelectOldDisplayWhileNewRequestIsPending() {
        val epochs = SecondaryListEpoch()
        assertFalse(epochs.accepts(0))
        val displayed = epochs.begin()
        assertTrue(epochs.accepts(displayed))
        val pending = epochs.begin()
        assertFalse(epochs.accepts(displayed))
        assertTrue(epochs.accepts(pending))
    }
}
