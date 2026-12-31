package io.legado.app.ui.widget.compose.menuicon

import androidx.compose.ui.unit.IntRect
import io.legado.app.ui.widget.popupAnchorInHost
import io.legado.app.ui.widget.StrictPopupDispatch
import io.legado.app.ui.widget.StrictPopupCloseReason
import io.legado.app.ui.widget.shouldRestoreStrictPopupFocus
import org.junit.Assert.*
import org.junit.Test

class ComposePopupAnchorPolicyTest {
    @Test fun realNestedWindowOriginIsRemovedAndPartialClipStaysWithinHost() {
        assertEquals(IntRect(28, 18, 76, 66),
            popupAnchorInHost(IntRect(128, 218, 176, 266), 100, 200, 320, 480))
        assertEquals(IntRect(0, 0, 20, 32),
            popupAnchorInHost(IntRect(90, 190, 120, 232), 100, 200, 320, 480))
        assertEquals(IntRect(300, 460, 320, 480),
            popupAnchorInHost(IntRect(400, 660, 450, 720), 100, 200, 320, 480))
    }

    @Test fun absentOffscreenOrInvalidGeometryDoesNotOpenAtAnInventedAnchor() {
        assertNull(popupAnchorInHost(IntRect(1, 1, 49, 49), 0, 0, 0, 480))
        assertNull(popupAnchorInHost(IntRect(1, 1, 1, 49), 0, 0, 320, 480))
        assertNull(popupAnchorInHost(IntRect(500, 600, 548, 648), 0, 0, 320, 480))
        assertNull(popupAnchorInHost(IntRect(-100, -100, -1, -1), 0, 0, 320, 480))
        assertNull(popupAnchorInHost(IntRect(Int.MIN_VALUE, Int.MIN_VALUE, -1, -1),
            Int.MAX_VALUE, Int.MAX_VALUE, 320, 480))
    }

    @Test fun strictPopupClaimsOnlyOnceAndHoldsDispatchUntilFinish() {
        val popup = StrictPopupDispatch()
        assertTrue(popup.claim())
        assertFalse(popup.claim())
        assertTrue(popup.begin())
        assertFalse(popup.begin())
        assertFalse(popup.cancel())
        popup.finish()
        assertFalse(popup.claim())
        assertFalse(popup.begin())
        assertFalse(popup.cancel())
    }

    @Test fun backOrDetachCancelsPendingActionAndCannotReopenSameLifetime() {
        val old = StrictPopupDispatch()
        assertTrue(old.claim())
        assertTrue(old.cancel())
        assertFalse(old.begin())
        assertFalse(old.claim())
        val fresh = StrictPopupDispatch()
        assertTrue(fresh.claim())
        assertFalse(old.begin())
        assertTrue(fresh.begin())
        fresh.finish()
    }

    @Test fun onlyCancellationWithCurrentKeyboardFocusAndSameWindowRestoresFocus() {
        val cancelled = StrictPopupCloseReason.Cancelled
        assertTrue(shouldRestoreStrictPopupFocus(cancelled, true, true, true))
        assertFalse(shouldRestoreStrictPopupFocus(cancelled, false, true, true))
        assertFalse(shouldRestoreStrictPopupFocus(cancelled, true, false, true))
        assertFalse(shouldRestoreStrictPopupFocus(cancelled, true, true, false))
        assertFalse(shouldRestoreStrictPopupFocus(StrictPopupCloseReason.Selected, true, true, true))
        assertFalse(shouldRestoreStrictPopupFocus(StrictPopupCloseReason.Detached, true, true, true))
    }
}
