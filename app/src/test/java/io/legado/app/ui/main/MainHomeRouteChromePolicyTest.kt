package io.legado.app.ui.main

import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainHomeRouteChromePolicyTest {
    @Test fun topAndDockProfilesAreIndependent() {
        val top = UiGlassSurfaceSettings(UiGlassBlurStrength.OFF, 20)
        val dock = UiGlassSurfaceSettings(UiGlassBlurStrength.MEDIUM, 44)
        assertFalse(top.routeGlassEnabled())
        assertTrue(dock.routeGlassEnabled())
        assertFalse(dock.copy(opacityPercent = 100).routeGlassEnabled())
        assertTrue(top.copy(strength = UiGlassBlurStrength.LOW).routeGlassEnabled())
    }

    @Test fun budgetCountsOnlyEligibleMaterialSurfaces() {
        assertEquals(1, homeMaterialDivisor(false, false, false))
        assertEquals(1, homeMaterialDivisor(false, true, false))
        assertEquals(2, homeMaterialDivisor(true, true, false))
        assertEquals(3, homeMaterialDivisor(true, true, true))
    }

    @Test fun dockGrowthUsesItsReservedWidthAndReturnsToRest() {
        val expanded = homeDockScale(1f, 320f, 332f)
        assertTrue(expanded > 1f)
        assertTrue(expanded * 320f <= 332.001f)
        assertEquals(1f, homeDockScale(0f, 320f, 332f), 0f)
        assertEquals(1f, homeDockScale(1f, 320f, 320f), 0f)
        assertEquals(1f, homeDockScale(Float.NaN, 320f, 332f), 0f)
        assertEquals(1f, homeDockScale(1f, 0f, 332f), 0f)
    }
}
