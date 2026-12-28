package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test

/** Real production reservation/lease semantics, without Android audio or providers.
 * Main serialization and physical player disposal still require device verification. */
class RoleAuditionLeaseTest {
    @Test fun liveReadingRejectsWithoutReservation() {
        val gate = RoleAuditionLease()
        val owner = Any()
        assertNull(gate.begin(owner, reading = true))
        assertNotNull(gate.begin(owner, reading = false))
    }

    @Test fun duplicateAndDifferentOwnersCannotAcquireActiveLease() {
        val gate = RoleAuditionLease()
        val owner = Any()
        val ticket = gate.begin(owner, false)!!
        assertTrue(gate.owns(ticket))
        assertNull(gate.begin(owner, false))
        assertNull(gate.begin(Any(), false))
    }

    @Test fun staleOwnerCannotRevokeCurrentLease() {
        val gate = RoleAuditionLease()
        val owner = Any()
        val ticket = gate.begin(owner, false)!!
        assertNull(gate.revoke(Any()))
        assertTrue(gate.owns(ticket))
        assertSame(ticket, gate.revoke(owner))
        assertFalse(gate.owns(ticket))
        assertTrue(ticket.revoked)
    }

    @Test fun preemptionFencesBeforeCleanupAndRejectsNewWork() {
        val gate = RoleAuditionLease()
        val ticket = gate.begin(Any(), false)!!
        assertSame(ticket, gate.revoke())
        assertFalse(gate.owns(ticket))
        assertNull(gate.revoke())
        assertNull(gate.begin(Any(), false))
        assertTrue(gate.finish(ticket))
        assertNotNull(gate.begin(Any(), false))
    }

    @Test fun oldCompletionCannotReleaseNewGeneration() {
        val gate = RoleAuditionLease()
        val owner = Any()
        val old = gate.begin(owner, false)!!
        gate.revoke(owner)
        assertTrue(gate.finish(old))
        val fresh = gate.begin(owner, false)!!
        assertFalse(gate.finish(old))
        assertTrue(gate.owns(fresh))
    }

    @Test fun revokedBeforeRequestAdmissionNeverAdmits() {
        val gate = RoleAuditionLease()
        val ticket = gate.begin(Any(), false)!!
        assertSame(ticket, gate.revoke())
        assertFalse(ticket.tryAdmitRequest())
    }

    @Test fun requestAdmissionIsAtMostOnceAndRevocationCannotResurrect() {
        val gate = RoleAuditionLease()
        val ticket = gate.begin(Any(), false)!!
        assertTrue(ticket.tryAdmitRequest())
        assertFalse(ticket.tryAdmitRequest())
        assertSame(ticket, gate.revoke())
        assertFalse(ticket.tryAdmitRequest())
    }

    @Test fun legacySharedReservationRejectsDuplicateAndForeignRelease() {
        val first = Any()
        val second = Any()
        assertTrue(VoiceSamplePlayer.reserveRoleAudition(first))
        try {
            assertFalse(VoiceSamplePlayer.reserveRoleAudition(second))
            VoiceSamplePlayer.releaseRoleAudition(second)
            assertFalse(VoiceSamplePlayer.reserveRoleAudition(second))
        } finally {
            VoiceSamplePlayer.releaseRoleAudition(first)
        }
        assertTrue(VoiceSamplePlayer.reserveRoleAudition(second))
        VoiceSamplePlayer.releaseRoleAudition(second)
    }
}
