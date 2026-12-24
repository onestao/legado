package io.legado.app.ui.book.read.config

import android.app.Application
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class ReaderSheetStyleContrastTest {
    @Test fun darkPageFollowDoesNotBecomeLightWithLightAppTheme() {
        val p = ReaderSheetStyle.resolvePalette(
            Color.BLACK, 0xffe6f2fa.toInt(), 0xffe6f2fa.toInt(), 0xffa4004a.toInt(), Color.BLACK, 0xff555555.toInt()
        )
        assertTrue(ColorUtils.calculateLuminance(p.surface) < 0.05)
        assertAllTextPairs(p)
    }

    @Test fun lightPageFollowDoesNotBecomeDarkWithDarkAppTheme() {
        val p = ReaderSheetStyle.resolvePalette(
            0xfff9ead0.toInt(), 0xff252525.toInt(), 0xff222222.toInt(), 0xffc8a6ff.toInt(), Color.WHITE, 0xffdddddd.toInt()
        )
        assertTrue(ColorUtils.calculateLuminance(p.surface) > 0.6)
        assertAllTextPairs(p)
    }

    @Test fun independentAppChromeKeepsItsPolarityAndReadablePairsEvenAtMidtones() {
        for (base in listOf(0xff222222.toInt(), 0xff777777.toInt(), 0xff757575.toInt(), 0xffeeeeee.toInt())) {
            val p = ReaderSheetStyle.resolvePalette(base, Color.WHITE, Color.BLACK, 0xffff00ff.toInt(), 0xff777777.toInt(), 0xff777777.toInt())
            assertEquals(ColorUtils.calculateLuminance(base) > 0.179, ColorUtils.calculateLuminance(p.surface) > 0.179)
            assertAllTextPairs(p)
        }
    }

    private fun assertAllTextPairs(p: ReaderSheetStyle.Palette) {
        for (bg in listOf(p.surface, p.panel, p.panelStrong)) {
            assertEquals(255, Color.alpha(bg))
            for (fg in listOf(p.textColor, p.secondaryTextColor, p.accentColor)) {
                assertTrue("contrast ${ColorUtils.calculateContrast(fg, bg)}", ColorUtils.calculateContrast(fg, bg) >= 4.5)
            }
        }
    }
}
