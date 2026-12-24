package io.legado.app.ui.widget.compose

import org.junit.Assert.*
import org.junit.Test

class AppChromeActionPolicyTest {
    private val plain = ChromeActionRole(false, false, false)
    private val menu = ChromeActionRole(false, false, true)
    private val primary = ChromeActionRole(true, false, false)
    private val danger = ChromeActionRole(false, true, false)

    @Test fun allFitPreservesOriginalOrderAndExistingMenuAnchor() {
        assertEquals(ChromeActionPlan(listOf(0, 1), emptyList()), AppChromeActionPolicy.topPlan(listOf(plain, menu), 2))
    }

    @Test fun typicalBookSourceTopbarShowsAddAndKeepsSortFilterAndMenuReachable() {
        val result = AppChromeActionPolicy.topPlan(listOf(plain, plain, plain, menu), 2)
        assertEquals(listOf(2), result.direct)
        assertEquals(listOf(0, 1, 3), result.overflow)
    }

    @Test fun declaredSaveActionGetsPriorityAtNarrowWidth() {
        val result = AppChromeActionPolicy.topPlan(listOf(primary, plain, menu), 2)
        assertEquals(listOf(0), result.direct)
        assertEquals(listOf(1, 2), result.overflow)
    }

    @Test fun allOverflowOnVeryNarrowLargeFontKeepsEveryOriginalIndex() {
        val result = AppChromeActionPolicy.topPlan(listOf(primary, plain, menu, danger), 1)
        assertEquals(emptyList<Int>(), result.direct)
        assertEquals(listOf(0,1,2,3), result.overflow)
        assertEquals(1, AppChromeActionPolicy.topSlots(320f, 2f, true))
    }

    @Test fun everyActionExactlyOnceAcrossWidthsAndFontScales() {
        val actions = listOf(plain, menu, primary, danger, plain, menu, danger)
        for (width in listOf(280f, 320f, 390f, 600f, 840f)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                for (hasBack in listOf(true, false)) {
                    val plan = AppChromeActionPolicy.topPlan(actions, AppChromeActionPolicy.topSlots(width, scale, hasBack))
                    assertEquals(actions.indices.toList(), (plan.direct + plan.overflow).sorted())
                }
            }
        }
    }

    @Test fun batchDestructiveActionNeverAutomaticallyPromoted() {
        assertEquals(1, AppChromeActionPolicy.batchPrimary(listOf(plain, primary, danger)))
        assertEquals(0, AppChromeActionPolicy.batchPrimary(listOf(plain, danger)))
        assertNull(AppChromeActionPolicy.batchPrimary(listOf(danger, menu)))
    }

    @Test fun disabledMotionAndRtlDirection() {
        assertTrue(AppMotionPolicy.reduced(true, 1f))
        assertTrue(AppMotionPolicy.reduced(false, 0f))
        assertTrue(AppMotionPolicy.reduced(false, Float.NaN))
        assertFalse(AppMotionPolicy.reduced(false, 0.5f))
        assertEquals(1, AppMotionPolicy.direction(true, false))
        assertEquals(-1, AppMotionPolicy.direction(true, true))
        assertEquals(-1, AppMotionPolicy.direction(false, false))
        assertEquals(1, AppMotionPolicy.direction(false, true))
    }
}
