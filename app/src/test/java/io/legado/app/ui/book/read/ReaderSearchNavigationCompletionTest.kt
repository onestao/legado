package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

/** Chapter completion can be delivered independently of the request that
 * initiated its model load. This is selection ownership, not lens admission. */
class ReaderSearchNavigationCompletionTest {
    @Test fun rapidSameDestinationKeepsLatestUnstartedTicket() {
        val s=ReaderSearchNavigationState<String,Any>()
        val older=s.begin("chapter4")
        val back=s.begin("chapter2")
        val latest=s.begin("chapter4")
        assertFalse(s.claimJump(older))
        assertFalse(s.claimJump(back))
        assertSame(latest,s.pendingRequest())
        assertTrue(s.claimJump(latest))
        assertNull(s.pendingRequest())
        assertFalse(s.claimJump(latest))
        val selection=Any()
        assertTrue(s.commit(latest,selection))
        assertSame(selection,s.committed)
    }

    @Test fun newRequestAndRealExitRevokeClaimedAndUnclaimedCompletions() {
        val s=ReaderSearchNavigationState<String,Any>()
        val first=s.begin("first")
        assertTrue(s.claimJump(first))
        val second=s.begin("second")
        assertFalse(s.commit(first,Any()))
        assertSame(second,s.pendingRequest())
        s.revoke()
        assertNull(s.pendingRequest())
        assertFalse(s.claimJump(second))
        assertFalse(s.commit(second,Any()))
        val new=s.begin("second")
        assertSame(new,s.pendingRequest())
        assertTrue(s.claimJump(new))
    }
}
