package io.legado.app.data.dao

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class BookProgressLocalCasTest {
    private fun tuple(url: String = "fixture:A") = BookProgressDurableSnapshot(
        rowId = 1L, bookUrl = url, origin = "fixture-source", originName = "",
        name = "Fixture", author = "", tocUrl = "fixture-toc",
        latestChapterTitle = null, latestChapterTime = 1L, totalChapterNum = 100,
        durChapterTitle = "old", durChapterIndex = 20, durChapterPos = 4,
        durChapterTime = 50L, durVolumeIndex = 0, chapterInVolumeIndex = 0,
        syncTime = 99L, databaseNonce = "a".repeat(32), revision = 3L,
    )
    private fun pull(index: Int, pos: Int, intent: BookProgressPullIntent,
                     clock: Long = 100L, readTime: Long = 60L) =
        BookProgressLocalMutation.Apply(BookProgressLocalPosition("chapter", index, pos, readTime),
            clock, intent, BookProgressTargetChapterProof(
                BookProgressTargetChapter("fixture:A", index, "fixture:chapter", "raw chapter", "",
                    false, false, false, null, null, null, null, null, null, null,
                    "fixture-source", "fixture-toc", "a".repeat(32), 3L),
                "chapter", BookProgressPositionKind.TEXT_OFFSET, 100))


    private fun dao(write: () -> Int): BookDao = Proxy.newProxyInstance(
        BookDao::class.java.classLoader, arrayOf(BookDao::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "applyBookProgressIfCurrent", "ackBookProgressIfCurrent" -> write()
            else -> error("Unexpected fake DAO method ${method.name}")
        }
    } as BookDao

    @Test fun autoAllowsOnlyForwardPositionWhileManualCanExplicitlyRewind() {
        val t = tuple()
        assertTrue(permitsLocalProgressMutation(t, pull(21, 0, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertTrue(permitsLocalProgressMutation(t, pull(20, 5, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertFalse(permitsLocalProgressMutation(t, pull(20, 4, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertFalse(permitsLocalProgressMutation(t, pull(19, 100, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertFalse(permitsLocalProgressMutation(t, pull(20, 3, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertTrue(permitsLocalProgressMutation(t, pull(12, 0, BookProgressPullIntent.USER_CONFIRMED_REPLACE,
            readTime = 10L)))
    }

    @Test fun exactTargetProofRequiredWithRangeTitleSourceAndDurableVersion() {
        val t = tuple()
        val good = pull(21, 100, BookProgressPullIntent.AUTOMATIC_ADVANCE)
        val proof = good.targetProof
        val c = proof.chapter
        assertTrue(permitsLocalProgressMutation(t, good))
        for (changed in listOf(c.copy(bookUrl = "fixture:B"), c.copy(chapterIndex = 22),
            c.copy(origin = "other"), c.copy(tocUrl = "other"), c.copy(revision = 4L),
            c.copy(databaseNonce = "b".repeat(32)), c.copy(isVolume = true),
            c.copy(rawUrl = ""), c.copy(rawTitle = ""), c.copy(start = 5L, end = 4L))) {
            assertFalse(permitsLocalProgressMutation(t, good.copy(targetProof = proof.copy(chapter = changed))))
        }
        assertFalse(permitsLocalProgressMutation(t, good.copy(targetProof = proof.copy(maxPositionInclusive = 99))))
        assertFalse(permitsLocalProgressMutation(t, good.copy(targetProof = proof.copy(validatedProgressTitle = "not mapped"))))
        assertFalse(permitsLocalProgressMutation(t, good.copy(position = good.position.copy(title = null))))
        assertTrue(permitsLocalProgressMutation(t, good.copy(targetProof =
            proof.copy(positionKind = BookProgressPositionKind.MANGA_PAGE_INDEX))))
    }

    @Test fun oldAnomalousRowsAndInvalidPayloadsFailClosed() {
        val t = tuple()
        val ack = BookProgressLocalMutation.Ack(100L)
        listOf(t.copy(databaseNonce = "bad"), t.copy(revision = -1L), t.copy(rowId = 0L), t.copy(bookUrl = ""), t.copy(origin = ""),
            t.copy(name = " "), t.copy(latestChapterTime = -1L), t.copy(totalChapterNum = -1),
            t.copy(durChapterIndex = 100), t.copy(durChapterPos = -1), t.copy(durChapterTime = -1L),
            t.copy(durVolumeIndex = -1), t.copy(chapterInVolumeIndex = -1), t.copy(syncTime = -1L)
        ).forEach { assertFalse(permitsLocalProgressMutation(it, ack)) }
        assertFalse(permitsLocalProgressMutation(t, pull(-1, 0, BookProgressPullIntent.USER_CONFIRMED_REPLACE)))
        assertFalse(permitsLocalProgressMutation(t, pull(100, 0, BookProgressPullIntent.USER_CONFIRMED_REPLACE)))
        assertFalse(permitsLocalProgressMutation(t, pull(21, -1, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
        assertFalse(permitsLocalProgressMutation(t, pull(21, 0, BookProgressPullIntent.AUTOMATIC_ADVANCE, readTime = -1)))
        assertFalse(permitsLocalProgressMutation(t.copy(totalChapterNum = 0),
            pull(21, 0, BookProgressPullIntent.AUTOMATIC_ADVANCE)))
    }

    @Test fun ackClockCannotRegressAndPolicyDoesNotForgeFutureClock() {
        val t = tuple()
        assertFalse(permitsLocalProgressMutation(t, BookProgressLocalMutation.Ack(98L)))
        assertFalse(permitsLocalProgressMutation(t, BookProgressLocalMutation.Ack(0L)))
        assertTrue(permitsLocalProgressMutation(t, BookProgressLocalMutation.Ack(99L)))
        assertTrue(permitsLocalProgressMutation(t, BookProgressLocalMutation.Ack(100L)))
        assertFalse(permitsLocalProgressMutation(t, pull(21, 0, BookProgressPullIntent.AUTOMATIC_ADVANCE, 98L)))
    }

    @Test fun sameUrlReopenAndOtherOwnerCannotReuseOldGrant() {
        val owner = BookProgressLocalOwner()
        val firstScope = owner.open("fixture:A")
        val first = checkNotNull(owner.capture(firstScope, tuple()))
        val secondScope = owner.open("fixture:A")
        val second = checkNotNull(owner.capture(secondScope, tuple()))
        assertFalse(owner.isCurrent(first))
        assertTrue(owner.isCurrent(second))
        owner.revoke(firstScope)
        assertTrue(owner.isCurrent(second))
        assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,
            owner.commitLocalProgress(first, BookProgressLocalMutation.Ack(100L), dao { error("stale must not write") }))
        val other = BookProgressLocalOwner()
        other.open("fixture:A")
        assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,
            other.commitLocalProgress(second, BookProgressLocalMutation.Ack(100L), dao { error("foreign owner must not write") }))
        assertTrue(owner.isCurrent(second))
        owner.revoke(secondScope)
        assertFalse(owner.isCurrent(second))
    }

    @Test fun newerRequestAndFailedCaptureSupersedeOnlyTheExactActiveScope() {
        val owner = BookProgressLocalOwner()
        val scope = owner.open("fixture:A")
        val first = checkNotNull(owner.capture(scope, tuple()))
        val next = checkNotNull(owner.capture(scope, tuple()))
        assertFalse(owner.isCurrent(first))
        assertTrue(owner.isCurrent(next))
        assertNull(owner.capture(scope, tuple("fixture:B")))
        assertFalse(owner.isCurrent(next))
        val otherScope = owner.open("fixture:B")
        val other = checkNotNull(owner.capture(otherScope, tuple("fixture:B")))
        assertNull(owner.capture(scope, tuple()))
        assertTrue(owner.isCurrent(other))
    }

    @Test fun exactLocalAffectedCountAndOneShotAdmission() {
        val owner = BookProgressLocalOwner()
        val scope = owner.open("fixture:A")
        val valid = checkNotNull(owner.capture(scope, tuple()))
        var writes = 0
        val writer = dao { writes++; 1 }
        assertEquals(BookProgressPublicationAdmission.LOCAL_APPLIED,
            owner.commitLocalProgress(valid, BookProgressLocalMutation.Ack(100L), writer))
        assertEquals(1, writes)
        assertFalse(owner.isCurrent(valid))
        assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,
            owner.commitLocalProgress(valid, BookProgressLocalMutation.Ack(101L), writer))
        val invalid = checkNotNull(owner.capture(scope, tuple()))
        assertEquals(BookProgressPublicationAdmission.INVALID_POSITION_OR_CLOCK,
            owner.commitLocalProgress(invalid, BookProgressLocalMutation.Ack(1L), writer))
        assertEquals(1, writes)
        assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,
            owner.commitLocalProgress(invalid, BookProgressLocalMutation.Ack(100L), writer))
    }

    @Test fun conflictUnavailableAndImpossibleCountNeverReportLocalApplied() {
        val owner = BookProgressLocalOwner()
        val scope = owner.open("fixture:A")
        fun lease() = checkNotNull(owner.capture(scope, tuple()))
        val mutation = BookProgressLocalMutation.Ack(100L)
        assertEquals(BookProgressPublicationAdmission.STALE_DURABLE_SNAPSHOT,
            owner.commitLocalProgress(lease(), mutation, dao { 0 }))
        assertEquals(BookProgressPublicationAdmission.LOCAL_STORE_UNAVAILABLE,
            owner.commitLocalProgress(lease(), mutation, dao { 2 }))
        assertEquals(BookProgressPublicationAdmission.LOCAL_STORE_UNAVAILABLE,
            owner.commitLocalProgress(lease(), mutation, dao { throw IllegalStateException("test") }))
    }
}
