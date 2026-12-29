package io.legado.app.ui.book.toc

import org.junit.Assert.*
import org.junit.Test

class TocSearchPublicationGateTest {
    private val input = TocSearchBookInput("book", 0, 2)
    private val chapters = TocSearchPage.Chapters
    private val bookmarks = TocSearchPage.Bookmarks

    @Test fun filteredThenClearRevokesBeforeNewLoadAndRejectsLateResult() {
        val gate = TocSearchPublicationGate()
        val book = gate.observeBook(input)
        val snapshot = Any()
        val filtered = gate.observeRequest(book, snapshot, "q", chapters)!!
        val old = gate.publish(filtered)!!
        assertTrue(gate.publicationMatches(old, input, snapshot, "q", chapters))
        gate.queryOrPageChanged()
        assertFalse(gate.publicationMatches(old, input, snapshot, "", chapters))
        val cleared = gate.observeRequest(book, snapshot, "", chapters)!!
        assertNull(gate.publish(filtered))
        val latest = gate.publish(cleared)!!
        assertTrue(gate.publicationMatches(latest, input, snapshot, "", chapters))
        assertFalse(gate.publicationMatches(old, input, snapshot, "", chapters))
    }

    @Test fun queryAbaBeforeRecompositionDoesNotReusePriorRequest() {
        val gate = TocSearchPublicationGate()
        val book = gate.observeBook(input)
        val snapshot = Any()
        val firstQ = gate.observeRequest(book, snapshot, "q", chapters)!!
        val shown = gate.publish(firstQ)!!
        gate.queryOrPageChanged() // q -> blank
        gate.queryOrPageChanged() // blank -> q (no observe between)
        assertFalse(gate.publicationMatches(shown, input, snapshot, "q", chapters))
        val nextQ = gate.observeRequest(book, snapshot, "q", chapters)!!
        assertNotSame(firstQ, nextQ)
        assertNull(gate.publish(firstQ))
        assertTrue(gate.publicationMatches(gate.publish(nextQ), input, snapshot, "q", chapters))
    }

    @Test fun requestQueryIsImmutableAndLateFilteredCannotBeatCurrentFull() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val snapshot = Any()
        val q = gate.observeRequest(ticket, snapshot, "search", chapters)!!
        gate.queryOrPageChanged()
        val full = gate.observeRequest(ticket, snapshot, "", chapters)!!
        assertEquals("search", q.query)
        assertEquals("", full.query)
        val shown = gate.publish(full)!!
        assertNull(gate.publish(q))
        assertTrue(gate.publicationMatches(shown, input, snapshot, "", chapters))
    }

    @Test fun tabAndExactSnapshotIdentityRejectCachedRowCallbacks() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val s1 = Any()
        val s2 = Any()
        val req = gate.observeRequest(ticket, s1, "", chapters)!!
        val pub = gate.publish(req)!!
        assertFalse(gate.publicationMatches(pub, input, s2, "", chapters))
        assertFalse(gate.publicationMatches(pub, input, s1, "", bookmarks))
        gate.queryOrPageChanged()
        val next = gate.observeRequest(ticket, s2, "", bookmarks)!!
        assertNull(gate.publish(req))
        assertTrue(gate.publicationMatches(gate.publish(next), input, s2, "", bookmarks))
    }

    @Test fun observedExternalAndLocalRefreshInvalidateBookAndPublication() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val s = Any()
        val req = gate.observeRequest(ticket, s, "", chapters)!!
        val pub = gate.publish(req)!!
        val external = input.copy(observedRefresh = 3)
        assertFalse(gate.bookMatches(ticket, external))
        assertFalse(gate.publicationMatches(pub, external, s, "", chapters))
        val next = gate.observeBook(external)
        assertNotSame(ticket, next)
        assertNull(gate.publish(req))
        gate.refresh() // local refresh synchronous
        assertFalse(gate.bookMatches(next, external))
        assertNotSame(next, gate.observeBook(external.copy(localRefresh = 1)))
    }

    @Test fun sameQueryValidVolumeToggleWorksAndNewestResultWins() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val s = Any()
        val req = gate.observeRequest(ticket, s, "", chapters)!!
        val pub = gate.publish(req)!!
        val update1 = gate.beginUpdate(pub)!!
        val update2 = gate.beginUpdate(pub)!!
        assertNull(gate.publishUpdate(update1))
        val latest = gate.publishUpdate(update2)!!
        assertFalse(gate.publicationMatches(pub, input, s, "", chapters))
        assertNull(gate.beginUpdate(pub))
        assertTrue(gate.publicationMatches(latest, input, s, "", chapters))
        assertNotNull(gate.beginUpdate(latest))
    }

    @Test fun lateVolumeToggleCannotPublishAfterSearchOrClear() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val s = Any()
        val full = gate.observeRequest(ticket, s, "", chapters)!!
        val pub = gate.publish(full)!!
        val oldToggle = gate.beginUpdate(pub)!!
        gate.queryOrPageChanged()
        val filtered = gate.observeRequest(ticket, s, "q", chapters)!!
        gate.publish(filtered)
        gate.queryOrPageChanged()
        val cleared = gate.observeRequest(ticket, s, "", chapters)!!
        val latest = gate.publish(cleared)!!
        assertNull(gate.publishUpdate(oldToggle))
        assertTrue(gate.publicationMatches(latest, input, s, "", chapters))
    }

    @Test fun currentFailureOrEmptyCanPublishTerminalAndRetrySafely() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val s = Any()
        val previous = gate.observeRequest(ticket, s, "old", bookmarks)!!
        val old = gate.publish(previous)!!
        gate.queryOrPageChanged()
        val latest = gate.observeRequest(ticket, s, "new", bookmarks)!!
        // A terminal failure/empty has current request identity, no old row receives it.
        val terminal = gate.publish(latest)!!
        assertTrue(gate.publicationMatches(terminal, input, s, "new", bookmarks))
        assertFalse(gate.publicationMatches(old, input, s, "new", bookmarks))
        assertNull(gate.publish(previous))
        gate.refresh()
        val retryInput = input.copy(localRefresh = 1)
        val retryBook = gate.observeBook(retryInput)
        val retrySnapshot = Any()
        val retry = gate.observeRequest(retryBook, retrySnapshot, "new", bookmarks)!!
        assertFalse(gate.publicationMatches(terminal, retryInput, retrySnapshot, "new", bookmarks))
        assertTrue(gate.publicationMatches(gate.publish(retry), retryInput, retrySnapshot, "new", bookmarks))
    }
    @Test fun tabOnlyReuseGetsNewPublicationWithoutReusingQueryAbaOrBookRefresh() {
        val gate = TocSearchPublicationGate()
        val ticket = gate.observeBook(input)
        val snapshot = Any()
        val first = gate.observeRequest(ticket, snapshot, "", chapters)!!
        val old = gate.publish(first)!!
        gate.queryOrPageChanged()
        val tab = gate.observeRequest(ticket, snapshot, "", bookmarks)!!
        gate.publish(tab)
        gate.queryOrPageChanged()
        val back = gate.observeRequest(ticket, snapshot, "", chapters)!!
        assertTrue(tocSearchCanReuseChapters(old, back, 3, 3))
        assertFalse(tocSearchCanReuseChapters(old, back, 3, 5)) // query ABA, not tab-only
        assertFalse(tocSearchCanReuseChapters(old, back, -1, 3)) // previous failure or replacement load revoked cache
        assertFalse(tocSearchCanReuseChapters(old, tab, 3, 3))
        assertFalse(gate.publicationMatches(old, input, snapshot, "", chapters))
        assertTrue(gate.publicationMatches(gate.publish(back), input, snapshot, "", chapters))
        val changed = gate.observeBook(input.copy(localRefresh = 1))
        val refreshed = gate.observeRequest(changed, Any(), "", chapters)!!
        assertFalse(tocSearchCanReuseChapters(old, refreshed, 3, 3))
    }
}
