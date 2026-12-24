package io.legado.app.lib.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDesignColorSchemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
    }

    @Test fun generatedRolesKeepReadableTextOnColoredAndNeutralSurfaces() {
        for (seed in listOf(0xff008b8b.toInt(), 0xff6750a4.toInt(), 0xffffff00.toInt(), 0xff000000.toInt(), 0xffff0000.toInt())) {
            for (style in UiDesignPreferences.paletteStyles) for (night in listOf(false, true)) {
                val s = UiDesignColorSchemes.seed(seed, night, style)
                val pairs = listOf(
                    s.primary to s.onPrimary, s.primaryContainer to s.onPrimaryContainer,
                    s.secondary to s.onSecondary, s.tertiary to s.onTertiary,
                    s.surface to s.onSurface, s.surfaceVariant to s.onSurfaceVariant,
                    s.background to s.onBackground, s.error to s.onError,
                    s.surfaceContainerHigh to s.onSurface,
                )
                pairs.forEach { (a, b) ->
                    // Allow tiny quantization error at the 4.5:1 target.
                    assertTrue("$seed/$style/$night: ${contrast(a, b)}", contrast(a, b) >= 4.45f)
                }
                assertEquals(night, s.surface.luminance() < 0.5f)
            }
        }
    }

    @Test fun stylesAreActualDifferentMonetPalettesAndUnknownStyleRestoresDefault() {
        val seed = 0xff2a7d9f.toInt()
        val schemes = UiDesignPreferences.paletteStyles.map { UiDesignColorSchemes.seed(seed, false, it) }
        assertEquals(4, schemes.map { Triple(it.primary, it.secondary, it.tertiary) }.distinct().size)
        assertEquals(schemes.first().primary, UiDesignColorSchemes.seed(seed, false, "invalid").primary)
        assertNotEquals(UiDesignColorSchemes.seed(seed, false, "TONAL_SPOT").surface,
            UiDesignColorSchemes.seed(seed, true, "TONAL_SPOT").surface)
    }
}
