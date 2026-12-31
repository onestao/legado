package io.legado.app.ui.book.searchContent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchInputMountLeaseTest {
    @Test fun oldBranchCannotRestoreFocusAfterNewMount() {
        val lease = SearchInputMountLease()
        val old = lease.advance()
        assertTrue(lease.canRestore(old))
        val current = lease.advance()
        assertFalse(lease.canRestore(old))
        assertTrue(lease.canRestore(current))
    }

    @Test fun querySubmissionCancelsQueuedFocusButLaterMountGetsNewOwner() {
        val lease = SearchInputMountLease()
        val old = lease.advance()
        lease.cancelFocus()
        assertFalse(lease.canRestore(old))
        val new = lease.advance()
        assertFalse(lease.canRestore(old))
        assertTrue(lease.canRestore(new))
    }
}
