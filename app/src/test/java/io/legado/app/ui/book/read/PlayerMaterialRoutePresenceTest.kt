package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMaterialRoutePresenceTest {
    @Test fun settledHiddenRetiresProducer() {
        assertFalse(playerMaterialRoutePresent(false, false, true))
    }

    @Test fun keepsRealEnteringSettledAndExitingRoutes() {
        assertTrue(playerMaterialRoutePresent(false, true, false))
        assertTrue(playerMaterialRoutePresent(true, true, true))
        assertTrue(playerMaterialRoutePresent(true, false, false))
    }

    @Test fun interruptedEntranceKeepsProducerUntilActualExitFinishes() {
        assertTrue(playerMaterialRoutePresent(false, false, false))
        assertFalse(playerMaterialRoutePresent(false, false, true))
    }
}
