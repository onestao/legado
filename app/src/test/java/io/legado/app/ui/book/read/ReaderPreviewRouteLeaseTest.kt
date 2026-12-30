package io.legado.app.ui.book.read

import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import org.junit.Assert.*
import org.junit.Test

class ReaderPreviewRouteLeaseTest {
    @Test fun softwareOrSettledDrawCannotConsumeRouteProof() {
        val source = Any()
        var calls = 0
        val lease = ReaderPreviewRouteLease(source) { calls++; true }
        assertFalse(lease.rejectDraw(false, true, true, null))
        assertFalse(lease.rejectDraw(true, false, true, null))
        assertFalse(lease.rejectDraw(true, true, false, null))
        assertEquals(0, calls)
        assertTrue(lease.current(source))
        assertEquals(1, calls)
    }

    @Test fun nextActiveHardwareDrawRejectsReplacedRoute() {
        val source = Any()
        val lease = ReaderPreviewRouteLease(source) { true }
        assertFalse(lease.rejectDraw(true, false, true, Any()))
        assertTrue(lease.rejectDraw(true, true, true, Any()))
        assertFalse(lease.current(source))
    }

    @Test fun runtimeProofFailureIsRejectedWithoutRetry() {
        val source = Any()
        var calls = 0
        val lease = ReaderPreviewRouteLease(source) { calls++; error("invalid route") }
        assertFalse(lease.current(source))
        assertFalse(lease.current(source))
        assertEquals(1, calls)
    }

    @Test fun sameSourceRequiresLiveRouteProof() {
        val source = Any()
        var calls = 0
        val lease = ReaderPreviewRouteLease(source) { calls++; true }
        assertTrue(lease.current(source))
        assertTrue(lease.current(source))
        assertEquals(2, calls)
    }

    @Test fun identityLossDoesNotInvokeOrRearmOldRoute() {
        val source = Any()
        var calls = 0
        val lease = ReaderPreviewRouteLease(source) { calls++; true }
        assertFalse(lease.current(null))
        assertFalse(lease.current(source))
        assertEquals(0, calls)
    }

    @Test fun rejectedCloseReversalKeepsActuallySettledStaticMotionOnly() {
        val motion = ReaderMenuDirectionalMotion(regularRecovery = true)
        motion.update(1f)
        motion.motionProofRequired = false
        assertTrue(motion.canKeepStaticAfterRejectedReopen(1f, false, true, true))
        assertFalse(motion.canKeepStaticAfterRejectedReopen(0f, true, true, true))
        assertFalse(motion.canKeepStaticAfterRejectedReopen(1f, true, true, true))
        assertFalse(motion.canKeepStaticAfterRejectedReopen(1f, false, false, true))
        assertFalse(motion.canKeepStaticAfterRejectedReopen(1f, false, true, false))
        motion.motionProofRequired = true
        assertFalse(motion.canKeepStaticAfterRejectedReopen(1f, false, true, true))
        motion.motionProofRequired = false
        motion.update(.5f)
        assertFalse(motion.canKeepStaticAfterRejectedReopen(1f, false, true, true))
    }

    @Test fun routeLossDisablesBothRailsWithoutSettledRecapture() {
        val motion = ReaderMenuDirectionalMotion(regularRecovery = true)
        var recover = 0
        var disabled = 0
        motion.configure(true, true)
        ReaderMenuDirectionalMotion.Slot.entries.forEach { slot ->
            assertTrue(motion.register(slot, Any(), {}, { true }, { 7L },
                { recover++; true }, { disabled++ }))
        }
        motion.update(.5f)
        motion.rejectRoute()
        assertEquals(0, recover)
        assertEquals(2, disabled)
        assertTrue(motion.pairLatched)
        assertFalse(motion.allCurrent())
        assertEquals(1f, motion.fraction, 0f)
        assertFalse(motion.motionProofRequired)
    }

    @Test fun lossDuringRecoveryStopsBeforeSecondRailAndLatchesBoth() {
        val motion = ReaderMenuDirectionalMotion(regularRecovery = true)
        var routeCurrent = true
        var recover = 0
        var disabled = 0
        motion.configure(true, true)
        ReaderMenuDirectionalMotion.Slot.entries.forEach { slot ->
            assertTrue(motion.register(slot, Any(), {}, { true }, { 7L },
                { recover++; routeCurrent=false; true }, { disabled++ }))
        }
        assertFalse(motion.recoverSettled { routeCurrent })
        assertEquals(1, recover)
        assertEquals(2, disabled)
        assertTrue(motion.pairLatched)
    }

    @Test fun displayedRouteLossIsStickyForPresentationOnly() {
        val source = Any()
        var ready = true
        val lease = ReaderPreviewRouteLease(source) { ready }
        assertTrue(lease.current(source))
        ready = false
        assertFalse(lease.current(source))
        ready = true
        assertFalse(lease.current(source))
        assertTrue(ReaderPreviewRouteLease(source) { ready }.current(source))
    }
}
