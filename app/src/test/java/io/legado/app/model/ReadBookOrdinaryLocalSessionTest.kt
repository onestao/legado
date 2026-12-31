package io.legado.app.model

import io.legado.app.data.dao.BookDao
import io.legado.app.data.dao.BookProgressDurableSnapshot
import io.legado.app.data.dao.BookProgressLocalPosition
import io.legado.app.data.dao.BookProgressOrdinaryReceipt
import io.legado.app.data.dao.OrdinaryProgressIdentity
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

/** Actual runtime bridge + actual ordinary actor, explicit fake DAO seam. */
class ReadBookOrdinaryLocalSessionTest {
    private val identity = OrdinaryProgressIdentity("book:A", "source", "", "toc", "A", "")
    private fun snapshot() = BookProgressDurableSnapshot(
        rowId = 1, bookUrl = identity.bookUrl, origin = identity.origin, originName = "",
        name = identity.name, author = "", tocUrl = identity.tocUrl, latestChapterTitle = null,
        latestChapterTime = 1, totalChapterNum = 100, durChapterTitle = "old",
        durChapterIndex = 20, durChapterPos = 5, durChapterTime = 50, durVolumeIndex = 0,
        chapterInVolumeIndex = 0, syncTime = 99, databaseNonce = "a".repeat(32), revision = 3
    )
    private fun pos(index: Int) = BookProgressLocalPosition("raw", index, 2, 60)
    private fun dao(write: (BookProgressDurableSnapshot, BookProgressLocalPosition, Int) -> BookProgressOrdinaryReceipt?) =
        Proxy.newProxyInstance(BookDao::class.java.classLoader, arrayOf(BookDao::class.java)) { _, method, args ->
            if (method.name != "commitOrdinaryLocalProgress") error("Unexpected fake DAO call")
            write(args[0] as BookProgressDurableSnapshot, args[1] as BookProgressLocalPosition, args[2] as Int)
        } as BookDao
    private fun receipt(s: BookProgressDurableSnapshot, p: BookProgressLocalPosition, n: Int) =
        BookProgressOrdinaryReceipt(s, p, n, s.copy(
            durChapterTitle = p.title, durChapterIndex = p.chapterIndex,
            durChapterPos = p.chapterPos, durChapterTime = p.chapterTime, revision = s.revision + 1
        ))

    @Test fun sameObjectAndUrlReopenRetiresOldEventsAndNeverReusesInitialProof() {
        val owner = ReadBookOrdinaryLocalSession()
        val book = Any()
        val first = checkNotNull(owner.replace(book, identity))
        assertTrue(owner.attachDurable(first, snapshot()))
        val old = checkNotNull(owner.capture(first, pos(12), 0))
        val next = checkNotNull(owner.replace(book, identity))
        assertNotSame(first, next)
        assertNull(owner.reserve(old, "old late title"))
        assertFalse(owner.attachDurable(first, snapshot()))
        assertSame(next, owner.epoch(book, identity))
    }

    @Test fun eventMustPrecedeTitleWorkAndOnlyLatestCanReserve() {
        val owner = ReadBookOrdinaryLocalSession()
        val epoch = checkNotNull(owner.replace(Any(), identity))
        assertTrue(owner.attachDurable(epoch, snapshot()))
        val old = checkNotNull(owner.capture(epoch, pos(21), 0))
        val latest = checkNotNull(owner.capture(epoch, pos(12), 0))
        assertFalse(owner.isLatest(old))
        assertNull(owner.reserve(old, "old title"))
        val reservation = checkNotNull(owner.reserve(latest, "mapped fresh title"))
        assertNull(owner.reserve(latest, "replay"))
        assertTrue(owner.commit(reservation, dao { s, p, c ->
            assertEquals(12, p.chapterIndex)
            assertEquals("mapped fresh title", p.title)
            assertEquals(99L, s.syncTime)
            receipt(s, p, c)
        }) { error("durable must not call legacy") })
    }

    @Test fun actualNewEventCanChainPriorReceiptButCannotForgeProjection() {
        val owner = ReadBookOrdinaryLocalSession()
        val epoch = checkNotNull(owner.replace(Any(), identity))
        assertTrue(owner.attachDurable(epoch, snapshot()))
        val a = checkNotNull(owner.reserve(checkNotNull(owner.capture(epoch, pos(21), 0)), "A"))
        val b = checkNotNull(owner.capture(epoch, pos(12), 0))
        assertFalse(owner.commit(a, dao(::receipt)) { error("not legacy") }) // valid write but stale projection
        val next = checkNotNull(owner.reserve(b, "B"))
        assertTrue(owner.commit(next, dao { s, p, c ->
            assertEquals(21, s.durChapterIndex)
            assertEquals(4L, s.revision)
            assertEquals(99L, s.syncTime)
            receipt(s, p, c)
        }) { error("not legacy") })
    }

    @Test fun unprovedRuntimeExplicitLocalOnlyCannotAttachDurableAfterEvent() {
        val owner = ReadBookOrdinaryLocalSession()
        val epoch = checkNotNull(owner.replace(Any(), identity))
        val a = checkNotNull(owner.capture(epoch, pos(12), 0))
        assertFalse(owner.attachDurable(epoch, snapshot()))
        val r = checkNotNull(owner.reserve(a, "raw"))
        var writes = 0
        assertTrue(owner.commit(r, dao { _, _, _ -> error("no proof") }) { writes++; true })
        assertEquals(1, writes)
        assertNull(owner.reserve(a, "replay"))
        assertFalse(owner.attachDurable(epoch, snapshot())) // completed legacy activity is not pre-event proof
    }

    @Test fun conflictCannotDowngradeAndIntentionalChangeRetiresExactRuntime() {
        val owner = ReadBookOrdinaryLocalSession()
        val epoch = checkNotNull(owner.replace(Any(), identity))
        assertTrue(owner.attachDurable(epoch, snapshot()))
        val a = checkNotNull(owner.reserve(checkNotNull(owner.capture(epoch, pos(12), 0)), "raw"))
        assertFalse(owner.commit(a, dao { _, _, _ -> null }) { error("no conflict fallback") })
        val b = checkNotNull(owner.capture(epoch, pos(13), 0))
        assertNull(owner.reserve(b, "raw"))
        val renewed = checkNotNull(owner.renewAfterIntentionalChange(epoch))
        assertNull(owner.renewAfterIntentionalChange(epoch))
        assertFalse(owner.isCurrent(epoch))
        assertTrue(owner.isCurrent(renewed))
        assertNull(owner.reserve(b, "stale"))
    }

    @Test fun staleReservedLegacyCannotWriteAcrossOpenAndSettingEpochInvalidated() {
        val owner = ReadBookOrdinaryLocalSession()
        val first = checkNotNull(owner.replace(Any(), identity))
        val r = checkNotNull(owner.reserve(checkNotNull(owner.capture(first, pos(12), 0)), "A"))
        val next = checkNotNull(owner.replace(Any(), identity.copy(bookUrl = "book:B")))
        assertFalse(owner.commit(r, dao { _, _, _ -> error("no actual") }) { error("stale legacy") })
        assertFalse(owner.isCurrent(first))
        assertTrue(owner.isCurrent(next))
        assertNull(owner.renewAfterIntentionalChange(first))
    }
}
