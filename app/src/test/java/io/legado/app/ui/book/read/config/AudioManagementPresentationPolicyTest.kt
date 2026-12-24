package io.legado.app.ui.book.read.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioManagementPresentationPolicyTest {
    @Test fun idlePagesCanBeSwiped() {
        assertTrue(AudioManagementPresentationPolicy.canSwipe())
    }

    @Test fun busyImportOrPluginChangeCannotBeSwipedAway() {
        assertFalse(AudioManagementPresentationPolicy.canSwipe(busy = true))
    }

    @Test fun batchSelectionCannotBeDiscardedByAccidentalSwipe() {
        assertFalse(AudioManagementPresentationPolicy.canSwipe(batchSelection = true))
    }

    @Test fun routeEntranceAndBackUseOppositeDirections() {
        assertEquals(1f, AudioManagementPresentationPolicy.entryDirection(0, 1, false), 0f)
        assertEquals(1f, AudioManagementPresentationPolicy.entryDirection(2, 3, false), 0f)
        assertEquals(-1f, AudioManagementPresentationPolicy.entryDirection(3, 2, false), 0f)
        assertEquals(-1f, AudioManagementPresentationPolicy.entryDirection(2, 1, false), 0f)
    }

    @Test fun initialPageAndReducedMotionHaveNoEntranceTranslation() {
        assertEquals(0f, AudioManagementPresentationPolicy.entryDirection(1, 1, false), 0f)
        assertEquals(0f, AudioManagementPresentationPolicy.entryDirection(1, 2, true), 0f)
    }
}
