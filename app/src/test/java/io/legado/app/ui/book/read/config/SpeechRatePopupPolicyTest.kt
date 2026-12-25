package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test

class SpeechRatePopupPolicyTest {
    @Test fun compositorGateUsesRealWindowCapabilityNotMotionOrHeap() {
        assertTrue(speedPopupGlassAllowed(31, false, true, true))
        assertTrue(speedPopupGlassAllowed(36, false, true, true))
        assertFalse(speedPopupGlassAllowed(30, false, true, true))
        assertFalse(speedPopupGlassAllowed(24, false, true, true))
        assertFalse(speedPopupGlassAllowed(36, true, true, true))
        assertFalse(speedPopupGlassAllowed(36, false, false, true))
        assertFalse(speedPopupGlassAllowed(36, false, true, false))
    }

    @Test fun popupLeavesMarginsInSmallAndWideWindows() {
        assertEquals(288, speedPopupWidthDp(320))
        assertEquals(420, speedPopupWidthDp(800))
        assertEquals(312, speedPopupHeightDp(360))
        assertEquals(560, speedPopupHeightDp(900))
    }

    @Test fun lightAndDarkGlassAreVisibleAndProtectAllRolesOnExtremeBackdrops() {
        val light = SpeedPopupMaterial.resolve(
            0xfffaf7f2.toInt(), 0xffeee9e2.toInt(), 0xff202020.toInt(), 0xff777777.toInt(),
            0xff9584e8.toInt(), 0xfff44336.toInt(), true)
        val dark = SpeedPopupMaterial.resolve(
            0xff17171a.toInt(), 0xff29292d.toInt(), 0xffeeeeee.toInt(), 0xffaaaaaa.toInt(),
            0xff4a3b99.toInt(), 0xfff44336.toInt(), true)
        for (palette in listOf(light, dark)) {
            assertTrue(palette.translucent)
            assertTrue(palette.surface ushr 24 in 112..229)
            assertPaletteContrast(palette)
        }
    }

    @Test fun disabledOrImpossibleGlassUsesOpaqueReadableFallback() {
        val disabled = SpeedPopupMaterial.resolve(
            0xfffaf7f2.toInt(), 0xffeee9e2.toInt(), 0xff202020.toInt(), 0xff777777.toInt(),
            0xff9584e8.toInt(), 0xfff44336.toInt(), false)
        // Middle-gray with arbitrary opposing field and backdrop: no single black/white
        // foreground reaches AA across the whole permitted translucency range.
        val middle = SpeedPopupMaterial.resolve(
            0xff777777.toInt(), 0xff000000.toInt(), 0xff202020.toInt(), 0xff888888.toInt(),
            0xffaaaaaa.toInt(), 0xfff44336.toInt(), true)
        assertFalse(disabled.translucent)
        assertFalse(middle.translucent)
        assertPaletteContrast(disabled)
        assertPaletteContrast(middle)
    }

    @Test fun customColorsArePairedWithoutDependingOnBehindWindowContent() {
        val cases = listOf(
            0xfff0d4ad.toInt(), 0xff222f40.toInt(), 0xff4f5c67.toInt(), 0xffcdaeda.toInt(),
            0xffaaac72.toInt(), 0xff555555.toInt(), 0xffaaaaaa.toInt())
        for (base in cases) for (field in cases) {
            val colors = SpeedPopupMaterial.resolve(base, field, 0xaa555555.toInt(),
                0x6688aaee, 0xff33aa77.toInt(), 0xffee3333.toInt(), true)
            assertPaletteContrast(colors)
        }
    }

    @Test fun localizedRedAccentRemainsVisibleAndPairedWithoutChangingGlass() {
        for ((field, accent) in listOf(0xfff6f3f1.toInt() to 0xffba1a1a.toInt(),
            0xff242120.toInt() to 0xffffb4ab.toInt())) {
            val (fill, ink) = SpeedPopupMaterial.focus(field, accent)
            assertEquals(255, fill ushr 24)
            assertTrue(SpeedPopupMaterial.contrast(ink, fill) >= 4.5)
            assertTrue((ink ushr 16 and 255) > (ink ushr 8 and 255))
        }
    }

    private fun assertPaletteContrast(colors: SpeedPopupColors) {
        val backgrounds = listOf(
            SpeedPopupMaterial.composite(colors.surface, 0xff000000.toInt()),
            SpeedPopupMaterial.composite(colors.surface, 0xffffffff.toInt()), colors.field)
        for (fg in listOf(colors.primary, colors.secondary, colors.accent, colors.danger)) {
            assertEquals(255, fg ushr 24)
            for (bg in backgrounds) {
                assertTrue("Contrast for ${fg.toUInt().toString(16)} against ${bg.toUInt().toString(16)}",
                    SpeedPopupMaterial.contrast(fg, bg) >= 4.5)
            }
        }
        assertTrue(SpeedPopupMaterial.contrast(colors.onAccent, colors.accent) >= 4.5)
    }
}
