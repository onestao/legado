package io.legado.app.ui.book

import org.junit.Assert.*
import org.junit.Test

class BookSecondaryUiPolicyTest {
    @Test fun compactAndAccessibilityWidthsStackReadAndShelfActions() {
        assertTrue(BookSecondaryUiPolicy.shouldStackActions(279f, 1f))
        assertTrue(BookSecondaryUiPolicy.shouldStackActions(500f, 1.35f))
        assertFalse(BookSecondaryUiPolicy.shouldStackActions(320f, 1f))
    }

    @Test fun currentChapterRevealsContainingVolumeEvenIfOrderIsReversed() {
        assertEquals(50, BookSecondaryUiPolicy.enclosingVolume(listOf(100, 50, 1), 67))
        assertEquals(50, BookSecondaryUiPolicy.enclosingVolume(listOf(1, 50, 100), 50))
        assertNull(BookSecondaryUiPolicy.enclosingVolume(listOf(10, 100), 2))
    }

    @Test fun callbacksFromStoppedOrReplacedSearchCannotPublishResults() {
        val accepted = mutableListOf<String>()
        assertTrue(BookSecondaryUiPolicy.appendAcceptedResults(4, 4, accepted, listOf("valid")))
        assertFalse(BookSecondaryUiPolicy.appendAcceptedResults(3, 4, accepted, listOf("stale")))
        assertFalse(BookSecondaryUiPolicy.appendAcceptedResults(4, 5, accepted, listOf("after stop")))
        assertEquals(listOf("valid"), accepted)
        assertEquals(1, accepted.size)
        accepted.clear() // new query clears previously published data on the main thread
        assertFalse(BookSecondaryUiPolicy.appendAcceptedResults(4, 6, accepted, listOf("old")))
        assertTrue(BookSecondaryUiPolicy.appendAcceptedResults(6, 6, accepted, listOf("new1", "new2")))
        assertEquals(listOf("new1", "new2"), accepted)
    }
}
