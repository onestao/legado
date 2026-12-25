package io.legado.app.ui.main

import org.junit.Assert.*
import org.junit.Test

class MainChromeGesturePolicyTest {
    private val rtl = listOf(
        MainChromeGesturePolicy.Slot(11, 100f, 0f, 150f, 64f, true),
        MainChromeGesturePolicy.Slot(22, 50f, 0f, 100f, 64f, false),
        MainChromeGesturePolicy.Slot(33, 0f, 0f, 50f, 64f, true),
    )

    @Test fun actualRectOwnsRtlHitAndDisabledNotSelected() {
        assertEquals(33, MainChromeGesturePolicy.target(rtl, 20f, 20f)?.menuId)
        assertEquals(11, MainChromeGesturePolicy.target(rtl, 120f, 20f)?.menuId)
        assertNull(MainChromeGesturePolicy.target(rtl, 70f, 20f))
        assertNull(MainChromeGesturePolicy.target(rtl, 151f, 20f))
        assertNull(MainChromeGesturePolicy.target(rtl, 20f, 65f))
    }

    @Test fun requireHorizontalSlopAndSingleChangedDestination() {
        val p = MainChromeGesturePolicy
        assertEquals(MainChromeGesturePolicy.Motion.Pending, p.classify(-8f, 7f, 8f))
        assertEquals(MainChromeGesturePolicy.Motion.Horizontal, p.classify(-16f, 8f, 8f))
        assertEquals(MainChromeGesturePolicy.Motion.Rejected, p.classify(8f, 17f, 8f))
        assertEquals(MainChromeGesturePolicy.Motion.Rejected, p.classify(Float.NaN, 0f, 8f))
        assertEquals(33, p.commitTarget(rtl, 10f, 20f, 11, true, false))
        assertNull(p.commitTarget(rtl, 110f, 20f, 11, true, false))
        assertNull(p.commitTarget(rtl, 10f, 20f, 11, false, false))
        assertNull(p.commitTarget(rtl, 10f, 20f, 11, true, true))
        assertNull(p.commitTarget(rtl, 70f, 20f, 11, true, false))
        assertNull(p.commitTarget(rtl, 200f, 20f, 11, true, false))
    }

    @Test fun missingOrAmbiguousGeometryFailsClosed() {
        val p = MainChromeGesturePolicy
        assertNull(p.target(emptyList(), 10f, 10f))
        assertNull(p.target(rtl + rtl.last(), 10f, 10f))
        assertNull(p.target(listOf(MainChromeGesturePolicy.Slot(1, 100f, 0f, 100f, 10f, true)), 100f, 5f))
    }
}
