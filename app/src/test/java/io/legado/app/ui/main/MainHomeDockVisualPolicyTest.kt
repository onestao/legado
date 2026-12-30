package io.legado.app.ui.main

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainHomeDockVisualPolicyTest {
    @Test fun singlePointerGestureKeepsNormalDownMoveAndRelease() {
        val owner = MainChromeRimGesture()
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 9, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 9, true))
        assertTrue(owner.observe(MotionEvent.ACTION_MOVE, 1, 9, true))
        assertFalse(owner.observe(MotionEvent.ACTION_UP, 1, 9, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 9, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 12, true))
    }

    @Test fun multiPointerCancellationNeverRelightsOnRemainingFinger() {
        val owner = MainChromeRimGesture()
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_POINTER_DOWN, 2, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 2, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_POINTER_UP, 2, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 7, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 7, true))
    }

    @Test fun disabledMotionWindowLossAndCancellationRequireFreshDown() {
        val owner = MainChromeRimGesture()
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 1, true))
        assertFalse(owner.observe(MotionEvent.ACTION_CANCEL, 1, 1, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 1, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 1, true))
        owner.reset() // pause/focus/mode teardown
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 1, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 1, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 1, false))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 1, true))
    }

    @Test fun zeroPointersMismatchedIdAndOtherActionsFailClosed() {
        val owner = MainChromeRimGesture()
        assertFalse(owner.observe(MotionEvent.ACTION_DOWN, 0, -1, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 6, true))
        assertFalse(owner.observe(MotionEvent.ACTION_MOVE, 1, 2, true))
        assertTrue(owner.observe(MotionEvent.ACTION_DOWN, 1, 2, true))
        assertFalse(owner.observe(MotionEvent.ACTION_OUTSIDE, 1, 2, true))
    }

    @Test fun localIndicatorOnlyExistsOnActualVisibleLocalRoutes() {
        val policy = MainChromeNavigationPolicy
        assertFalse(policy.slotOwnsSelectionIndicator(standard = false, localFloatingIndicator = false))
        assertTrue(policy.slotOwnsSelectionIndicator(standard = false, localFloatingIndicator = true))
        assertTrue(policy.slotOwnsSelectionIndicator(standard = true, localFloatingIndicator = false))
        assertTrue(policy.slotOwnsSelectionIndicator(standard = true, localFloatingIndicator = true))
        val progress = MainChromePagerProgress(3, 7, .25f)
        assertEquals(.75f, progress.indicator(3), 0f)
        assertEquals(.25f, progress.indicator(7), 0f)
        assertEquals(0f, progress.indicator(6), 0f)
        // Real selected destination stays independent of visual pager fraction.
        assertTrue(policy.isSelected(3, 3))
        assertFalse(policy.isSelected(7, 3))
    }
}
