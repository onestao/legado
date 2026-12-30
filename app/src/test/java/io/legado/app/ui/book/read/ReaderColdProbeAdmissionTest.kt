package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class ReaderColdProbeAdmissionTest {
    @Test fun rejectedEligibilityDoesNotConsumeProcess() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertFalse(gate.admit(first, 1, false))
        assertFalse(gate.consumed)
        assertTrue(gate.finish(first, false))
        assertNotNull(gate.reserve(1))
    }

    @Test fun staleGenerationDoesNotConsumeProcess() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertFalse(gate.admit(first, 2, true))
        assertTrue(gate.finish(first, false))
        val second = checkNotNull(gate.reserve(2))
        assertTrue(gate.admit(second, 2, true))
        assertTrue(gate.consumed)
    }

    @Test fun reservationBlocksReentrancyBeforeEligibilityCallback() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertNull(gate.reserve(1))
        assertNull(gate.reserve(2))
        assertTrue(gate.admit(first, 1, true))
        assertFalse(gate.admit(first, 1, true))
        assertNull(gate.reserve(2))
    }

    @Test fun oneActualAttemptPerProcessEvenAfterNewGeneration() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertTrue(gate.admit(first, 1, true))
        assertTrue(gate.finish(first, false))
        assertNull(gate.reserve(1))
        assertNull(gate.reserve(2))
        assertNull(gate.reserve(0))
        assertFalse(gate.quarantined)
    }

    @Test fun foreignAndStaleLeaseCannotReleaseOrAdmitActiveReservation() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        val foreign = checkNotNull(ReaderColdProbeAdmission().reserve(1))
        assertFalse(gate.admit(foreign, 1, true))
        assertFalse(gate.finish(foreign, true))
        assertFalse(gate.quarantined)
        assertNull(gate.reserve(2))
        assertTrue(gate.finish(first, false))
        val second = checkNotNull(gate.reserve(2))
        assertFalse(gate.finish(first, true))
        assertFalse(gate.admit(first, 1, true))
        assertTrue(gate.admit(second, 2, true))
    }

    @Test fun quarantineBeforeAdmissionBlocksLaterAttempt() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertTrue(gate.finish(first, true))
        assertFalse(gate.consumed)
        assertTrue(gate.quarantined)
        assertNull(gate.reserve(2))
    }

    @Test fun failureAfterAdmissionQuarantinesPermanently() {
        val gate = ReaderColdProbeAdmission()
        val first = checkNotNull(gate.reserve(1))
        assertTrue(gate.admit(first, 1, true))
        assertTrue(gate.finish(first, true))
        assertTrue(gate.quarantined)
        assertNull(gate.reserve(2))
        assertFalse(gate.finish(first, false))
        assertTrue(gate.quarantined)
    }
}
