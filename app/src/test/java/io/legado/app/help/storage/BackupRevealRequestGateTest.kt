package io.legado.app.help.storage

import android.app.Activity
import org.junit.Assert.*
import org.junit.Test

/** Synthetic authorization-state tests only. These do not pretend to exercise
 * Android's real credential UI or real user authentication. */
class BackupRevealRequestGateTest {
    @Test fun noRequestCanceledAndReplayedResultCannotIssueGrant(){
        var now=100L
        val gate=BackupRevealRequestGate{now}
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertNull(gate.takeGrant())
        assertTrue(gate.begin())
        assertFalse(gate.begin())
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_CANCELED))
        assertNull(gate.takeGrant())
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertTrue(gate.begin())
        now+=200L
        assertTrue(gate.acceptDeviceResult(Activity.RESULT_OK))
        val grant=checkNotNull(gate.takeGrant())
        assertNull(gate.takeGrant())
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertTrue(grant.consume())
        assertFalse(grant.consume())
    }

    @Test fun destroyedViewRejectsLateResultAndWillNotReusePendingSlot(){
        val gate=BackupRevealRequestGate{100L}
        assertTrue(gate.begin())
        gate.invalidateView()
        assertFalse(gate.begin())
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertNull(gate.takeGrant())
        assertTrue(gate.begin())
        assertTrue(gate.acceptDeviceResult(Activity.RESULT_OK))
        gate.cancelAuthorized()
        assertNull(gate.takeGrant())
    }

    @Test fun expiredChallengeAndExpiredOrRevokedGrantFailClosed(){
        var now=0L
        val gate=BackupRevealRequestGate{now}
        assertTrue(gate.begin())
        now=120_001L
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertNull(gate.takeGrant())
        assertTrue(gate.begin())
        assertTrue(gate.acceptDeviceResult(Activity.RESULT_OK))
        val expired=checkNotNull(gate.takeGrant())
        now+=15_001L
        assertFalse(expired.consume())
        assertFalse(expired.consume())
        assertTrue(gate.begin())
        assertTrue(gate.acceptDeviceResult(Activity.RESULT_OK))
        val revoked=checkNotNull(gate.takeGrant())
        revoked.revoke()
        assertFalse(revoked.consume())
    }

    @Test fun synchronousLaunchFailureCannotAuthorizeWithoutNewRequest(){
        val gate=BackupRevealRequestGate{100L}
        assertTrue(gate.begin())
        gate.launchFailed()
        assertFalse(gate.acceptDeviceResult(Activity.RESULT_OK))
        assertNull(gate.takeGrant())
    }
}
