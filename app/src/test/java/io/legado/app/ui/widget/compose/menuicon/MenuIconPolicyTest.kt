package io.legado.app.ui.widget.compose.menuicon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class MenuIconPolicyTest {
    @Test fun selectedVectorAndPainterUseActualVariantOrNormalFallback() {
        fun vector(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).build()
        val normal = vector("normal")
        val selected = vector("selected")
        assertSame(normal, MenuIcon.Vector(normal, selected).glyph(false))
        assertSame(selected, MenuIcon.Vector(normal, selected).glyph(true))
        assertSame(normal, MenuIcon.Vector(normal).glyph(true))
        val ordinaryPainter = ColorPainter(Color.Black)
        val selectedPainter = ColorPainter(Color.White)
        assertSame(ordinaryPainter, MenuIcon.Painted(ordinaryPainter, selectedPainter).glyph(false))
        assertSame(selectedPainter, MenuIcon.Painted(ordinaryPainter, selectedPainter).glyph(true))
        assertSame(ordinaryPainter, MenuIcon.Painted(ordinaryPainter).glyph(true))
    }

    @Test fun themeSelectedTintAndDisabledOpacityAreIndependentOfOriginalColorPolicy() {
        val normal = Color(0xFF102030)
        val selected = Color(0xFF307050)
        val colors = MenuIconColors(normal, selected)
        assertEquals(normal, colors.themeTint(BuiltinTint.Theme, false))
        assertEquals(selected, colors.themeTint(BuiltinTint.Theme, true))
        assertNull(colors.themeTint(BuiltinTint.Original, false))
        assertNull(colors.themeTint(BuiltinTint.Original, true))
        assertEquals(1f, colors.alpha(true), 0f)
        assertEquals(.38f, colors.alpha(false), 0f)
        assertEquals(0f, MenuIconColors(normal, selected, 0f).alpha(false), 0f)
        assertThrows(IllegalArgumentException::class.java) { MenuIconColors(normal, selected, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { MenuIconColors(normal, selected, 1.01f) }
    }

    @Test fun localAssetNeedsExplicitFallbackAndRevisionChangesIdentity() {
        val asset = MenuIconLocalAsset("/menu/icon.png", "rev1")
        val fallback = MenuIcon.Painted(ColorPainter(Color.White))
        val icon = MenuIcon.Local(asset, fallback)
        assertSame(asset, icon.asset)
        assertSame(fallback, icon.fallback)
        assertNotEquals(icon, icon.copy(asset = asset.copy(revision = "rev2")))
        assertNotEquals(icon, icon.copy(asset = asset.copy(path = "/menu/selected.png")))
        assertEquals(icon, MenuIcon.Local(MenuIconLocalAsset("/menu/icon.png", "rev1"), fallback))
    }

    @Test fun sizeRejectsUndefinedOrNonpositiveAndDoesNotEnlargeVisualIcon() {
        assertEquals(24.dp, requireMenuIconSize(24.dp))
        assertEquals(18.dp, requireMenuIconSize(18.dp))
        for (invalid in listOf(0.dp, (-1).dp, Dp.Unspecified, Dp.Infinity)) {
            assertThrows(IllegalArgumentException::class.java) { requireMenuIconSize(invalid) }
        }
    }

    @Test fun rectangularTargetUsesActualIndependentPixelsAndRejectsOversizedRequests() {
        assertEquals(MenuIconTargetPixels(74, 102), menuIconTargetPixels(74.dp, 102.dp, 1f))
        assertEquals(MenuIconTargetPixels(204, 281), menuIconTargetPixels(74.dp, 102.dp, 2.75f))
        assertEquals(MenuIconTargetPixels(296, 408), menuIconTargetPixels(74.dp, 102.dp, 4f))
        assertEquals(MenuIconTargetPixels(1, 1), menuIconTargetPixels(.1.dp, .1.dp, 1f))
        assertEquals(MenuIconTargetPixels(2048, 2048), menuIconTargetPixels(512.dp, 512.dp, 4f))
        assertThrows(IllegalArgumentException::class.java) { menuIconTargetPixels(513.dp, 512.dp, 4f) }
        assertThrows(IllegalArgumentException::class.java) { menuIconTargetPixels(74.dp, Dp.Unspecified, 1f) }
        assertThrows(IllegalArgumentException::class.java) { menuIconTargetPixels(74.dp, 102.dp, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { menuIconTargetPixels(74.dp, 102.dp, 0f) }
    }


    @Test fun fitInsideCropHaveDistinctDecodePolicyWithoutTintChanges() {
        assertFalse(MenuIconScale.Fit.decodeFills)
        assertTrue(MenuIconScale.Fit.decodeExact)
        assertFalse(MenuIconScale.Inside.decodeFills)
        assertFalse(MenuIconScale.Inside.decodeExact)
        assertTrue(MenuIconScale.Crop.decodeFills)
        assertTrue(MenuIconScale.Crop.decodeExact)
        val original = ColorPainter(Color(0xFFA25E18))
        val icon = MenuIcon.Painted(original, tintPolicy = BuiltinTint.Original)
        for (scale in MenuIconScale.entries) {
            assertSame(original, icon.glyph(true))
            assertNull(MenuIconColors(Color.Black, Color.Green).themeTint(icon.tintPolicy, true))
        }
    }

}
