package io.legado.app.utils

import android.app.Application
import android.graphics.Color
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class UiForegroundContrastTest {
    @Test fun retainedReadableCustomizationAndCorrectedUnreadableText() {
        val dark = 0xff13161a.toInt()
        val light = 0xffe7f1f8.toInt()
        val chosen = 0xffdddddd.toInt()
        assertEquals(chosen, ColorUtils.readableForeground(chosen, dark))
        assertEquals(Color.WHITE, ColorUtils.readableForeground(Color.BLACK, dark))
        assertEquals(Color.BLACK, ColorUtils.readableForeground(Color.WHITE, light))
    }
    @Test fun blackOrWhitePairAlwaysMeetsNormalTextContrastOnSolidColors() {
        for (level in 0..255) {
            val surface = Color.rgb(level, level, level)
            val ink = if (ColorUtils.prefersDarkForeground(surface)) Color.BLACK else Color.WHITE
            assertTrue(AndroidColorUtils.calculateContrast(ink, surface) >= 4.5)
        }
    }
}
