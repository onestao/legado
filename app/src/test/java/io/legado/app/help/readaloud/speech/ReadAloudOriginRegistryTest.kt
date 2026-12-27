package io.legado.app.help.readaloud.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test
import org.junit.Assert.*

class ReadAloudOriginRegistryTest {
    private val position = ReadAloudStartPosition("fixture-book", 4, "fixture-chapter", 81)
    private var now = 1000L
    private var ids = AtomicInteger()
    private fun registry() = ReadAloudOriginRegistry({ now }) { "fixture-" + ids.incrementAndGet() }

    @Test fun exactTicketOnlyOnceAndForgedTicketCannotConsume() {
        val r = registry()
        val ticket = checkNotNull(r.issue(position))
        assertNull(r.consume("forged", position))
        val origin = checkNotNull(r.consume(ticket, position))
        assertEquals(position, origin.position)
        assertNotEquals(ticket, origin.id)
        assertNull(r.consume(ticket, position))
    }

    @Test fun exactTokenWithWrongBookChapterOrPositionBurnsTicket() {
        for (wrong in listOf(position.copy(bookUrl="other"), position.copy(chapterIndex=5),
                position.copy(chapterUrl="other"), position.copy(chapterPosition=82))) {
            val r = registry()
            val ticket = checkNotNull(r.issue(position))
            assertNull(r.consume(ticket, wrong))
            assertNull(r.consume(ticket, position))
        }
    }

    @Test fun elapsedExpiryBackwardClockAndProcessRestartFailClosed() {
        val r = registry()
        val old = checkNotNull(r.issue(position))
        now += 30_000
        assertNull(r.consume(old, position))
        val next = checkNotNull(r.issue(position))
        now--
        assertNull(r.consume(next, position))
        val ticket = checkNotNull(r.issue(position))
        assertNull(registry().consume(ticket, position))
    }

    @Test fun newerExplicitTicketSupersedesAndDiscardOrStopCannotReviveOld() {
        val r = registry()
        val old = checkNotNull(r.issue(position))
        val latest = checkNotNull(r.issue(position))
        assertNull(r.consume(old, position))
        r.discard(old)
        assertNotNull(r.consume(latest, position))
        val cancelled = checkNotNull(r.issue(position))
        r.discard(cancelled)
        assertNull(r.consume(cancelled, position))
        val stopped = checkNotNull(r.issue(position))
        r.invalidate()
        assertNull(r.consume(stopped, position))
        assertNull(r.issue(position.copy(chapterPosition=-1)))
    }

    @Test fun thirtyTwoConcurrentConsumesReturnExactlyOneOrigin() {
        val r = registry()
        val ticket = checkNotNull(r.issue(position))
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val results = (0 until 32).map { pool.submit<ReadAloudExplicitStartOrigin?> {
                start.await()
                r.consume(ticket, position)
            } }
            start.countDown()
            assertEquals(1, results.map { it.get(5, TimeUnit.SECONDS) }.count { it != null })
        } finally { pool.shutdownNow() }
    }

    @Test fun sameBookAutomaticSessionDoesNotMintAndUnattributedPositionOrBookSwitchClears() {
        val r = registry()
        val active = ActiveReadAloudOrigin()
        active.retainForBook(position.bookUrl)
        assertNull(active.ownerIdForBook(position.bookUrl) { true })
        val origin = checkNotNull(r.consume(r.issue(position), position))
        active.adopt(active.begin(position) { true }, origin, position) { true }
        repeat(5) {
            // Equivalent to the actual beginReadAloudSession same-book path,
            // including auto chapter, rate rebuild and retry session changes.
            active.retainForBook(position.bookUrl)
            assertEquals(origin.id, active.ownerIdForBook(position.bookUrl) { true })
        }
        assertNull(active.ownerIdForBook("other") { true })
        active.adopt(active.begin(position) { true }, null, position) { true }
        assertNull(active.ownerIdForBook(position.bookUrl) { true })
        active.adopt(active.begin(position) { true }, origin, position.copy(chapterPosition=82)) { true }
        assertNull(active.ownerIdForBook(position.bookUrl) { true })
        active.adopt(active.begin(position) { true }, origin, position) { true }
        active.retainForBook("other")
        active.retainForBook(position.bookUrl)
        assertNull(active.ownerIdForBook(position.bookUrl) { true })
        active.adopt(active.begin(position) { true }, origin, position) { true }
        active.revoke()
        assertNull(active.ownerIdForBook(position.bookUrl) { true })
        assertNull(ActiveReadAloudOrigin().ownerIdForBook(position.bookUrl) { true })
    }

    @Test fun stopBeforeAsyncCallbackRevokesConsumedAdmissionAndDoesNotBurnNewTicket() {
        val r = registry()
        val a = ActiveReadAloudOrigin()
        val first = r.issue(position)
        val admission = a.begin(position) { true }
        val origin = checkNotNull(a.consumeForAdmission(admission, { true }) { r.consume(first, position) })
        val newer = r.issue(position)
        a.revoke()
        a.adopt(admission, origin, position) { true }
        assertNull(a.ownerIdForBook(position.bookUrl) { true })
        assertNull(a.begin(position) { true })
        assertNull(a.consumeForAdmission(admission, { true }) { r.consume(newer, position) })
        assertNotNull(r.consume(newer, position))
    }

    @Test fun replacedInstanceCannotConsumeOrPublishAndSupersededCallbacksCannotEraseNewOrigin() {
        val r = registry()
        val old = ActiveReadAloudOrigin()
        val oldAdmission = old.begin(position) { true }
        val oldOrigin = checkNotNull(r.consume(r.issue(position), position))
        old.adopt(oldAdmission, oldOrigin, position) { true }
        assertNull(old.ownerIdForBook(position.bookUrl) { false })
        val newTicket = r.issue(position)
        assertNull(old.consumeForAdmission(oldAdmission, { false }) { r.consume(newTicket, position) })
        old.revoke()
        val next = ActiveReadAloudOrigin()
        val superseded = next.begin(position) { true }
        val exact = next.begin(position) { true }
        val origin = checkNotNull(next.consumeForAdmission(exact, { true }) { r.consume(newTicket, position) })
        next.adopt(exact, origin, position) { true }
        next.cancel(superseded)
        next.adopt(superseded, oldOrigin, position) { true }
        assertEquals(origin.id, next.ownerIdForBook(position.bookUrl) { true })
        old.adopt(oldAdmission, oldOrigin, position) { false }
        assertNull(old.ownerIdForBook(position.bookUrl) { false })
    }
}
