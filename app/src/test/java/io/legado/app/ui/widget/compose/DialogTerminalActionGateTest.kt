package io.legado.app.ui.widget.compose

import org.junit.Assert.*
import org.junit.Test

class DialogTerminalActionGateTest {
    @Test fun dismissFirstAfterActionCannotRevokeApprovedSingleCallback() {
        var revoked = 0
        val gate = DialogTerminalActionGate { revoked++ }
        assertTrue(gate.claimAction())
        gate.revoke()
        gate.revoke()
        assertEquals(0, revoked)
        assertFalse(gate.claimAction())
    }

    @Test fun cancelBeforeViewDestroyImmediatelyDeniesOldAction() {
        var revoked = 0
        val gate = DialogTerminalActionGate { revoked++ }
        gate.revoke()
        assertFalse(gate.claimAction())
        gate.revoke()
        assertEquals(1, revoked)
    }

    @Test fun hiddenWindowBeforeCancelListenerRevokesAndDeniesStaleClick() {
        var revoked = 0
        val gate = DialogTerminalActionGate { revoked++ }
        assertFalse(gate.claimAction(exactWindowShowing = false))
        // A stale listener or newly shown window cannot revive this terminal decision.
        assertFalse(gate.claimAction(exactWindowShowing = true))
        gate.revoke()
        assertEquals(1, revoked)
    }

    @Test fun noTerminalDecisionDuringCancelledPreviewLeavesActionAvailable() {
        var revoked = 0
        val gate = DialogTerminalActionGate { revoked++ }
        // Gesture preview/cancellation never calls revoke or claimAction.
        assertEquals(0, revoked)
        assertTrue(gate.claimAction())
        assertFalse(gate.claimAction())
    }
}
