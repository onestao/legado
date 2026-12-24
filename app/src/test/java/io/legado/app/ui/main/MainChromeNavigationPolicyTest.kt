package io.legado.app.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainChromeNavigationPolicyTest {
    @Test fun reorderedTabsKeepTheSameRouteInsteadOfNumericIndex() {
        assertEquals(3, MainChromeNavigationPolicy.selectedPosition(2, listOf(4, 0, 1, 2, 3), 0))
    }

    @Test fun hiddenSelectedDestinationFallsBackToBookshelfInItsConfiguredPosition() {
        assertEquals(1, MainChromeNavigationPolicy.selectedPosition(2, listOf(4, 0, 1), 0))
    }

    @Test fun bookshelfModeDoesNotCreateTwoNavRoutes() {
        // Both bookshelf fragment implementations map to the logical bookshelf route (id 0).
        assertEquals(1, MainChromeNavigationPolicy.selectedPosition(0, listOf(4, 0, 2), 0))
    }

    @Test fun swipeProgressUsesRealRouteIdsAndDoesNotCommitSelection() {
        val drag = checkNotNull(MainChromeNavigationPolicy.progress(101, 102, .25f))
        assertEquals(.75f, drag.indicator(101), 0f)
        assertEquals(.25f, drag.indicator(102), 0f)
        assertEquals(0f, drag.indicator(103), 0f)
        assertTrue(MainChromeNavigationPolicy.isSelected(101, 101))
        assertFalse(MainChromeNavigationPolicy.isSelected(102, 101))
        val canceled = checkNotNull(MainChromeNavigationPolicy.progress(101, 102, 0f))
        assertEquals(1f, canceled.indicator(101), 0f)
        assertEquals(0f, canceled.indicator(102), 0f)
        assertEquals(1f, checkNotNull(MainChromeNavigationPolicy.progress(101, 101, .5f)).indicator(101), 0f)
        assertEquals(null, MainChromeNavigationPolicy.progress(101, 102, Float.NaN))
    }

    @Test fun selectionIsDerivedFromPagerMenuIdAndNotStoredSeparately() {
        assertTrue(MainChromeNavigationPolicy.isSelected(3, 3))
        assertFalse(MainChromeNavigationPolicy.isSelected(2, 3))
    }
}
