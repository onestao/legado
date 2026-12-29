package io.legado.app.ui.rss.article

import org.junit.Assert.*
import org.junit.Test

class RssOwnerLeaseTest {
    private class FakeIo {
        var reads = 0
        var writes = 0
        var publications = 0
        fun read(owner: RssOwnerLease) { if (owner.admit()) reads++ }
        fun write(owner: RssOwnerLease) { if (owner.admit()) writes++ }
        fun publish(owner: RssOwnerLease) { if (owner.valid()) publications++ }
    }

    @Test fun abaRouteCannotUseNewRoute() {
        val a = RssOwnerLease()
        val delayed = a.child().child().child()
        val fake = FakeIo()
        a.revoke()
        val b = RssOwnerLease()
        b.revoke()
        val secondA = RssOwnerLease()
        fake.read(delayed); fake.write(delayed); fake.publish(delayed)
        assertEquals(0, fake.reads + fake.writes + fake.publications)
        fake.read(secondA); fake.write(secondA); fake.publish(secondA)
        assertEquals(3, fake.reads + fake.writes + fake.publications)
    }

    @Test fun viewRecreationRejectsOldRunnableAndCallback() {
        val route = RssOwnerLease()
        val first = route.child()
        val oldOp = first.child()
        first.revoke()
        val second = route.child()
        assertFalse(oldOp.admit())
        assertFalse(first.valid())
        assertTrue(second.valid())
    }

    @Test fun refreshSupersedesOldPageOperationButNotView() {
        val view = RssOwnerLease()
        val first = view.child()
        val fake = FakeIo()
        fake.read(first)
        first.revoke()
        val second = view.child()
        fake.write(first)
        fake.publish(first)
        fake.write(second)
        assertEquals(1, fake.reads)
        assertEquals(1, fake.writes)
        assertEquals(0, fake.publications)
        assertTrue(view.valid())
    }

    @Test fun ancestorRevocationBlocksEveryRemainingAdmission() {
        val host = RssOwnerLease()
        val modal = host.child()
        val confirm = modal.child()
        val other = host.child()
        host.revoke()
        assertFalse(confirm.consume())
        assertFalse(other.admit())
        assertFalse(host.child().valid())
    }

    @Test fun confirmationIsOneUseAndSiblingIsIndependent() {
        val modal = RssOwnerLease()
        val previous = modal.child()
        previous.revoke()
        val next = modal.child()
        assertFalse(previous.consume())
        assertTrue(next.consume())
        assertFalse(next.consume())
        assertTrue(modal.valid())
    }

    @Test fun explicitGlobalAndOriginScopes() {
        val global = RssRecordScope.decode("global", null)!!
        val origin = RssRecordScope.decode("origin", "A")!!
        assertTrue(global.permits("B"))
        assertNull(global.origin())
        assertTrue(origin.permits("A"))
        assertFalse(origin.permits("B"))
        assertEquals("A", origin.origin())
    }

    @Test fun unknownMalformedScopeNeverMeansGlobal() {
        assertNull(RssRecordScope.decode(null, null))
        assertNull(RssRecordScope.decode("origin", null))
        assertNull(RssRecordScope.decode("origin", " "))
        assertNull(RssRecordScope.decode("global", "A"))
        assertNull(RssRecordScope.decode("other", "A"))
    }

    @Test fun oldConfirmCannotDeleteAfterModalStopOrNewView() {
        val host = RssOwnerLease()
        val first = host.child()
        val confirm = first.child()
        val fake = FakeIo()
        first.revoke()
        val newModal = host.child()
        if (confirm.consume()) fake.writes++
        assertEquals(0, fake.writes)
        if (newModal.child().consume()) fake.writes++
        assertEquals(1, fake.writes)
    }

    @Test fun viewCannotBorrowAnotherRouteCapability() {
        val a = RssOwnerLease()
        val b = RssOwnerLease()
        val view = a.child()
        assertTrue(view.isChildOf(a))
        assertFalse(view.isChildOf(b))
        assertFalse(view.child().isChildOf(a))
    }

    @Test fun acceptedIoIsNotPromisedRollback() {
        val old = RssOwnerLease()
        val accepted = old.admit()
        old.revoke()
        assertTrue(accepted)
        assertFalse(old.admit())
    }
}
