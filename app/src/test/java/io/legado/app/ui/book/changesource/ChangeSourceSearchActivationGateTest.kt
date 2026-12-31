package io.legado.app.ui.book.changesource

import org.junit.Assert.*
import org.junit.Test

class ChangeSourceSearchActivationGateTest {
    @Test fun currentExpandedHostOnly() {
        val gate = ChangeSourceSearchActivationGate()
        val token = gate.capture()
        assertTrue(gate.canActivate(token, true, true, true))
        assertFalse(gate.canActivate(token, false, true, true))
        assertFalse(gate.canActivate(token, true, false, true))
        assertFalse(gate.canActivate(token, true, true, false))
        // A resumed owner may retry the same still-expanded mount.
        assertTrue(gate.canActivate(token, true, true, true))
    }

    @Test fun closeThenReopenRevokesOldPostEvenWithSameHost() {
        val gate = ChangeSourceSearchActivationGate()
        gate.invalidate()
        val firstOpen = gate.capture()
        gate.invalidate() // close
        gate.invalidate() // reopen
        assertFalse(gate.canActivate(firstOpen, true, true, true))
        assertTrue(gate.canActivate(gate.capture(), true, true, true))
    }

    @Test fun disposeIsTerminalForAllPostedActivations() {
        val gate = ChangeSourceSearchActivationGate()
        val old = gate.capture()
        gate.dispose()
        assertTrue(gate.disposed)
        assertFalse(gate.canActivate(old, true, true, true))
        assertFalse(gate.canActivate(gate.capture(), true, true, true))
        val newOwner = ChangeSourceSearchActivationGate()
        assertTrue(newOwner.canActivate(newOwner.capture(), true, true, true))
    }
}
