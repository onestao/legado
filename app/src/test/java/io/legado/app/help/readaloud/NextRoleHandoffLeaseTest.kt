package io.legado.app.help.readaloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class NextRoleHandoffLeaseTest {
    private val owner=NextChapterReadAloudOwner("synthetic-book",0,1,4L)
    private val current=Any()
    private val target=Any()
    private val source=NextRoleLivePosition(owner.bookUrl,0,4L,7L,true,current,target)
    private val entered=source.copy(index=1,current=target,adjacent=null)
    private fun lease():NextRoleHandoffLease=NextRoleHandoffLease(owner,7L).also{
        assertTrue(it.attachTarget(target,source))
    }

    @Test fun exactNaturalEntryTransfersOriginalDispatchedJobAcrossTransition() {
        val work=lease()
        assertTrue(work.permitsSource(source))
        assertTrue(work.markDispatch(source))
        assertTrue(work.beginNaturalHandoff(source))
        assertFalse(work.atSource)
        // Actual ReadBook assignment order may expose this very short gap.
        val moving=source.copy(index=1)
        assertTrue(work.permitsAnalysis(moving))
        assertTrue(work.permitsAnalysis(entered))
        assertTrue(work.canEnter(entered))
        assertTrue(work.enter(entered,5L,8L))
        val actual=entered.copy(session=5L,mutation=8L)
        assertTrue(work.permitsAnalysis(actual))
        assertTrue(work.dispatched)
        assertFalse(work.enter(entered,6L,9L))
        assertFalse(work.permitsAnalysis(source))
        assertFalse(work.permitsAnalysis(actual.copy(current=Any())))
        assertFalse(work.permitsAnalysis(actual.copy(book="other")))
        assertFalse(work.permitsAnalysis(actual.copy(session=6L)))
        assertFalse(work.permitsAnalysis(actual.copy(playing=false)))
    }

    @Test fun unreadyWrongOwnerOrReplacementCannotBeHandedOff() {
        val empty=NextRoleHandoffLease(owner,7L)
        assertFalse(empty.beginNaturalHandoff(source))
        assertFalse(empty.markDispatch(source))
        assertFalse(empty.attachTarget(target,source.copy(adjacent=Any())))
        assertTrue(empty.attachTarget(target,source))
        assertFalse(empty.beginNaturalHandoff(source.copy(mutation=8L)))
        assertFalse(empty.beginNaturalHandoff(source.copy(playing=false)))
        assertTrue(empty.beginNaturalHandoff(source))
        assertFalse(empty.canEnter(entered.copy(current=Any())))
        assertFalse(empty.canEnter(entered.copy(index=2)))
        assertFalse(empty.canEnter(entered.copy(session=5L)))
        assertFalse(empty.permitsAnalysis(entered.copy(index=2)))
    }

    @Test fun cancellationBeforeDispatchCanRearmOnceButAfterDispatchNeverDoes() {
        val unpaid=lease()
        unpaid.invalidate()
        assertFalse(unpaid.markDispatch(source))
        assertFalse(unpaid.dispatched)
        assertTrue(canRearmNextRole(false,true,unpaid.dispatched,false,true))
        assertFalse(canRearmNextRole(true,true,false,false,true))
        assertFalse(canRearmNextRole(false,false,false,false,true))
        assertFalse(canRearmNextRole(false,true,false,false,false))
        assertFalse(canRearmNextRole(false,true,false,true,true))
        val paid=lease()
        assertTrue(paid.markDispatch(source))
        paid.invalidate()
        assertTrue(paid.dispatched)
        assertFalse(paid.markDispatch(source))
        assertFalse(canRearmNextRole(false,true,paid.dispatched,false,true))
        assertTrue(owner.sameAdjacent(owner.copy(session=88L)))
        assertFalse(owner.sameAdjacent(owner.copy(targetIndex=2)))
    }

    @Test fun originalDeferredCompletionAndDeadlineNeverStartSecondWork()=runBlocking {
        val completion=CompletableDeferred<String?>()
        val work=lease()
        assertTrue(work.markDispatch(source))
        assertTrue(work.beginNaturalHandoff(source))
        assertTrue(work.enter(entered,5L,8L))
        val waiting=async{ awaitNextRoleWithinDeadline(completion,{null},10_000L,{0L}) }
        yield()
        assertFalse(waiting.isCompleted)
        completion.complete("same original candidate")
        assertEquals("same original candidate",waiting.await())
        assertTrue(work.permitsAnalysis(entered.copy(session=5L,mutation=8L)))

        val unfinished=CompletableDeferred<String?>()
        assertNull(awaitNextRoleWithinDeadline(unfinished,{null},20L,{20L}))
        assertNull(awaitNextRoleWithinDeadline(unfinished,{null},5L,{0L}))
        assertFalse("Waiting timeout never retries or cancels the original work",unfinished.isCancelled)
        assertFalse(unfinished.isCompleted)
        unfinished.complete(null)
        assertNull(awaitNextRoleWithinDeadline(unfinished,{null},100L,{0L}))
        assertEquals("ready existing result",awaitNextRoleWithinDeadline(unfinished,{"ready existing result"},1L,{2L}))
    }

    @Test fun invalidationDuringEntryPreventsLateCompletionFromActing() {
        val work=lease()
        assertTrue(work.markDispatch(source))
        assertTrue(work.beginNaturalHandoff(source))
        assertTrue(work.enter(entered,5L,8L))
        val actual=entered.copy(session=5L,mutation=8L)
        assertTrue(work.permitsAnalysis(actual))
        work.invalidate()
        assertFalse(work.permitsAnalysis(actual))
        assertFalse(work.markDispatch(actual))
        assertTrue(work.dispatched)
    }
}
