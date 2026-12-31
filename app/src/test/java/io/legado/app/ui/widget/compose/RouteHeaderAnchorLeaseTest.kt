package io.legado.app.ui.widget.compose

import org.junit.Assert.*
import org.junit.Test

class RouteHeaderAnchorLeaseTest {
    @Test fun laterInvocationInvalidatesEarlierWithoutReactivatingIt() {
        val lease = RouteHeaderAnchorLease()
        val first = lease.issue()
        assertTrue(lease.isCurrent(first))
        val second = lease.issue()
        assertFalse(lease.isCurrent(first))
        assertTrue(lease.isCurrent(second))
        lease.revoke()
        assertFalse(lease.isCurrent(first))
        assertFalse(lease.isCurrent(second))
        assertTrue(lease.isCurrent(lease.issue()))
    }

    @Test fun independentHeaderOwnersDoNotShareLease() {
        val first = RouteHeaderAnchorLease()
        val second = RouteHeaderAnchorLease()
        val a = first.issue()
        val b = second.issue()
        assertFalse(first.isCurrent(b))
        assertFalse(second.isCurrent(a))
        first.revoke()
        assertTrue(second.isCurrent(b))
    }
}
