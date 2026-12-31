package io.legado.app.data.dao

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual production actor and owner, fake DAO receipt seam only. */
class BookProgressLocalWriterTest {
    private fun snapshot(url: String = "fixture:A") = BookProgressDurableSnapshot(
        rowId = 1, bookUrl = url, origin = "source", originName = "", name = "fixture",
        author = "", tocUrl = "toc", latestChapterTitle = null, latestChapterTime = 1,
        totalChapterNum = 100, durChapterTitle = "old", durChapterIndex = 20,
        durChapterPos = 5, durChapterTime = 50, durVolumeIndex = 0,
        chapterInVolumeIndex = 0, syncTime = 99, databaseNonce = "a".repeat(32), revision = 3,
    )
    private fun identity(s: BookProgressDurableSnapshot) = OrdinaryProgressIdentity(
        s.bookUrl, s.origin, s.originName, s.tocUrl, s.name, s.author
    )
    private fun pos(index: Int, offset: Int = 1) = BookProgressLocalPosition("title", index, offset, 70)
    private fun dao(write: (BookProgressDurableSnapshot, BookProgressLocalPosition, Int) -> BookProgressOrdinaryReceipt?) =
        Proxy.newProxyInstance(BookDao::class.java.classLoader, arrayOf(BookDao::class.java)) { _, method, args ->
            if (method.name != "commitOrdinaryLocalProgress") error("Unexpected fake method")
            write(args[0] as BookProgressDurableSnapshot, args[1] as BookProgressLocalPosition, args[2] as Int)
        } as BookDao
    private fun receipt(s: BookProgressDurableSnapshot, p: BookProgressLocalPosition, count: Int) =
        BookProgressOrdinaryReceipt(s, p, count, s.copy(
            durChapterTitle = p.title, durChapterIndex = p.chapterIndex,
            durChapterPos = p.chapterPos, durChapterTime = p.chapterTime, revision = s.revision + 1))
    private class Fixture(val owner: BookProgressLocalOwner, val writer: BookProgressLocalWriter,
                          val runtime: BookProgressLocalWriter.Runtime, val snapshot: BookProgressDurableSnapshot)
    private fun setup(): Fixture {
        val s = snapshot()
        val o = BookProgressLocalOwner()
        val w = BookProgressLocalWriter(o)
        return Fixture(o, w, checkNotNull(w.attach(o.open(s.bookUrl), identity(s), s)), s)
    }
    private fun grant(f: Fixture): BookProgressLocalWriter.CloudGrant {
        val c = checkNotNull(f.writer.beginCloudCapture(f.runtime))
        return checkNotNull(f.writer.finishCloudCapture(c, f.owner.capture(f.runtime.scope, c.expected)))
    }
    private fun apply(s: BookProgressDurableSnapshot, p: BookProgressLocalPosition): BookProgressLocalMutation.Apply =
        BookProgressLocalMutation.Apply(p, 100, BookProgressPullIntent.USER_CONFIRMED_REPLACE,
            BookProgressTargetChapterProof(
                BookProgressTargetChapter(s.bookUrl, p.chapterIndex, "chapter", "raw", "",
                    false, false, false, null, null, null, null, null, null, null,
                    s.origin, s.tocUrl, s.databaseNonce, s.revision),
                checkNotNull(p.title), BookProgressPositionKind.TEXT_OFFSET, 100))

    @Test fun coalescedRewindChainsOnlyActualPostimageNoRemoteClock() {
        val f = setup()
        f.writer.captureLocal(f.runtime, pos(21))
        val newest = f.writer.captureLocal(f.runtime, pos(12)) as BookProgressLocalWriter.Capture.Queued
        assertNull(f.writer.beginCloudCapture(f.runtime))
        var calls = 0
        val d = dao { s, p, c ->
            calls++
            assertEquals(if (calls == 1) f.snapshot.revision else f.snapshot.revision + 1, s.revision)
            assertEquals(if (calls == 1) 12 else 101, p.chapterIndex)
            receipt(s, p, c)
        }
        val first = f.writer.drainLatest(f.runtime, d) as BookProgressLocalWriter.Drain.Committed
        assertSame(newest.intent, first.intent)
        assertEquals(99L, first.receipt.after.syncTime)
        // Legitimate local simulated index does not mint a remote chapter proof.
        f.writer.captureLocal(f.runtime, pos(101))
        assertTrue(f.writer.drainLatest(f.runtime, d) is BookProgressLocalWriter.Drain.Committed)
        assertNull(f.writer.beginCloudCapture(f.runtime)) // remote snapshot invalid
        assertEquals(2, calls)
        assertEquals(BookProgressLocalWriter.Drain.NothingQueued, f.writer.drainLatest(f.runtime, d))
    }

    @Test fun staleExternalCompareAndInvalidReceiptHoldNeverRecaptureOrDowngrade() {
        for (invalidReceipt in listOf(false, true)) {
            val f = setup()
            f.writer.captureLocal(f.runtime, pos(12))
            val d = dao { s, p, c ->
                if (invalidReceipt) receipt(s, p, c).let { it.copy(after = it.after.copy(syncTime = 100)) }
                else null
            }
            assertEquals(BookProgressLocalWriter.Drain.Held, f.writer.drainLatest(f.runtime, d))
            assertEquals(BookProgressLocalWriter.Mode.HOLD, f.writer.mode(f.runtime))
            assertEquals(BookProgressLocalWriter.Capture.Rejected, f.writer.captureLocal(f.runtime, pos(21)))
            assertNull(f.writer.beginCloudCapture(f.runtime))
        }
    }

    @Test fun sameUrlReopenAndForeignScopeRejectOldQueuedIntent() {
        val f = setup()
        f.writer.captureLocal(f.runtime, pos(12))
        f.writer.detach(f.runtime)
        assertNull(f.writer.attach(f.runtime.scope, identity(f.snapshot), f.snapshot))
        val fresh = checkNotNull(f.writer.attach(f.owner.open(f.snapshot.bookUrl), identity(f.snapshot), f.snapshot))
        assertEquals(BookProgressLocalWriter.Drain.Stale, f.writer.drainLatest(f.runtime, dao { _, _, _ -> error("stale") }))
        assertEquals(BookProgressLocalWriter.Capture.Rejected, f.writer.captureLocal(f.runtime, pos(13)))
        assertEquals(BookProgressLocalWriter.Drain.NothingQueued, f.writer.drainLatest(fresh, dao { _, _, _ -> error("none") }))
    }

    @Test fun explicitAllocatorUnavailableNoDurableGrantOrQueuedFakeReceipt() {
        val s = snapshot()
        val owner = BookProgressLocalOwner()
        val w = BookProgressLocalWriter(owner)
        val local = checkNotNull(w.attach(owner.open(s.bookUrl), identity(s), null, allocatorUnavailable = true))
        assertEquals(BookProgressLocalWriter.Mode.LOCAL_ONLY_REQUIRED, w.mode(local))
        assertEquals(BookProgressLocalWriter.Capture.LocalOnlyRequired, w.captureLocal(local, pos(12)))
        assertEquals(BookProgressLocalWriter.Drain.LocalOnlyRequired, w.drainLatest(local, dao { _, _, _ -> error("no durable proof") }))
        assertNull(w.beginCloudCapture(local))
        val unknown = checkNotNull(w.attach(owner.open(s.bookUrl), identity(s), null))
        assertEquals(BookProgressLocalWriter.Mode.HOLD, w.mode(unknown))
        assertNull(w.beginCloudCapture(unknown))
    }

    @Test fun captureInFlightInvalidatedBeforeCloudGrantAndNoStaleReopen() {
        val f = setup()
        val capture = checkNotNull(f.writer.beginCloudCapture(f.runtime))
        val lease = f.owner.capture(f.runtime.scope, capture.expected)
        f.writer.captureLocal(f.runtime, pos(12))
        assertNull(f.writer.finishCloudCapture(capture, lease))
        assertNull(f.writer.beginCloudCapture(f.runtime))
        assertTrue(f.writer.drainLatest(f.runtime, dao(::receipt)) is BookProgressLocalWriter.Drain.Committed)
        val newGrant = grant(f)
        assertEquals(12, newGrant.lease.expected.durChapterIndex)
        assertTrue(f.writer.isCloudGrantCurrent(newGrant))
        f.writer.captureLocal(f.runtime, pos(13))
        assertFalse(f.writer.isCloudGrantCurrent(newGrant))
        assertNull(f.writer.reserveCloud(newGrant, BookProgressLocalMutation.Ack(100)))
    }

    @Test fun newLocalEventDuringReservedCloudChainsActualPostimageNoRenderAdopt() {
        val f = setup()
        val grant = grant(f)
        val change = apply(f.snapshot, pos(22))
        assertTrue(f.writer.isCloudGrantCurrent(grant))
        val r = checkNotNull(f.writer.reserveCloud(grant, change))
        assertFalse(f.writer.isCloudGrantCurrent(grant))
        f.writer.captureLocal(f.runtime, pos(12))
        assertEquals(BookProgressLocalWriter.Drain.Busy, f.writer.drainLatest(f.runtime, dao { _, _, _ -> error("reserved") }))
        val post = f.snapshot.copy(durChapterIndex = 22, durChapterTitle = "title",
            durChapterPos = 1, durChapterTime = 70, syncTime = 100, revision = 4)
        assertNull(f.writer.finishCloud(r, BookProgressLocalWriter.CloudCompletion.Committed(post)))
        assertNull(f.writer.reserveCloud(grant, change))
        val committed = f.writer.drainLatest(f.runtime, dao { before, p, c ->
            assertEquals(post, before)
            receipt(before, p, c)
        }) as BookProgressLocalWriter.Drain.Committed
        assertEquals(12, committed.receipt.after.durChapterIndex)
        assertEquals(100L, committed.receipt.after.syncTime)
    }

    @Test fun exactCurrentCloudRenderAdoptionRevokedEvenByInvalidNewLocalEvent() {
        val f = setup()
        val g = grant(f)
        val r = checkNotNull(f.writer.reserveCloud(g, apply(f.snapshot, pos(22))))
        val post = f.snapshot.copy(durChapterIndex = 22, durChapterTitle = "title",
            durChapterPos = 1, durChapterTime = 70, syncTime = 100, revision = 4)
        val a = checkNotNull(f.writer.finishCloud(r, BookProgressLocalWriter.CloudCompletion.Committed(post)))
        assertTrue(f.writer.canAdoptCloud(a))
        assertEquals(BookProgressLocalWriter.Capture.Rejected, f.writer.captureLocal(f.runtime, pos(22, -1)))
        assertFalse(f.writer.canAdoptCloud(a))
        assertNull(f.writer.beginCloudCapture(f.runtime))
    }

    @Test fun invalidEventDuringReservationBlocksAdoptionAndUnknownResultHolds() {
        val f = setup()
        val r = checkNotNull(f.writer.reserveCloud(grant(f), apply(f.snapshot, pos(22))))
        f.writer.captureLocal(f.runtime, pos(22, -1))
        val post = f.snapshot.copy(durChapterIndex = 22, durChapterTitle = "title",
            durChapterPos = 1, durChapterTime = 70, syncTime = 100, revision = 4)
        assertNull(f.writer.finishCloud(r, BookProgressLocalWriter.CloudCompletion.Committed(post)))
        assertNull(f.writer.beginCloudCapture(f.runtime))
        f.writer.captureLocal(f.runtime, pos(12))
        assertTrue(f.writer.drainLatest(f.runtime, dao(::receipt)) is BookProgressLocalWriter.Drain.Committed)
        val next = checkNotNull(f.writer.reserveCloud(grant(f), BookProgressLocalMutation.Ack(101)))
        assertNull(f.writer.finishCloud(next, BookProgressLocalWriter.CloudCompletion.Indeterminate))
        assertEquals(BookProgressLocalWriter.Mode.HOLD, f.writer.mode(f.runtime))
    }

    @Test fun realThreadsCaptureWhileDaoBlockedThenChainReceiptWithoutHoldingMonitor() {
        val f = setup()
        f.writer.captureLocal(f.runtime, pos(21))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit(Callable {
                f.writer.drainLatest(f.runtime, dao { s, p, c ->
                    entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                    receipt(s, p, c)
                })
            })
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val newEvent = executor.submit(Callable { f.writer.captureLocal(f.runtime, pos(12)) })
            assertTrue(newEvent.get(2, TimeUnit.SECONDS) is BookProgressLocalWriter.Capture.Queued)
            assertTrue(f.writer.hasQueued(f.runtime))
            assertNull(f.writer.beginCloudCapture(f.runtime))
            release.countDown()
            val committed = first.get(10, TimeUnit.SECONDS) as BookProgressLocalWriter.Drain.Committed
            val next = f.writer.drainLatest(f.runtime, dao { s, p, c ->
                assertEquals(committed.receipt.after, s)
                receipt(s, p, c)
            }) as BookProgressLocalWriter.Drain.Committed
            assertEquals(12, next.receipt.after.durChapterIndex)
        } finally { release.countDown(); executor.shutdownNow() }
    }

    @Test fun detachedInFlightCannotAdoptIntoReopenedSameUrl() {
        val f = setup()
        f.writer.captureLocal(f.runtime, pos(21))
        val d = dao { s, p, c ->
            f.writer.detach(f.runtime)
            checkNotNull(f.writer.attach(f.owner.open(s.bookUrl), identity(s), s))
            receipt(s, p, c)
        }
        assertEquals(BookProgressLocalWriter.Drain.Stale, f.writer.drainLatest(f.runtime, d))
        assertNull(f.writer.beginCloudCapture(f.runtime))
    }
}
