package io.legado.app

import android.content.res.Configuration
import android.graphics.Color
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.utils.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Contrast regressions on actual Android resource resolution and color implementation. */
@RunWith(AndroidJUnit4::class)
class ViewContrastDeviceTest {
    @Test fun sharedTextStylesRemainReadableInBothModes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val themed = context.createConfigurationContext(config)
            val surface = themed.getColor(R.color.background)
            for (style in listOf(R.style.Style_Text_Primary_Normal, R.style.Style_Text_Second_Normal)) {
                val attrs = themed.obtainStyledAttributes(style, intArrayOf(android.R.attr.textColor))
                val foreground = try {
                    attrs.getColor(0, Color.TRANSPARENT)
                } finally {
                    attrs.recycle()
                }
                assertTrue("mode=$mode style=$style", AndroidColorUtils.calculateContrast(foreground, surface) >= 4.5)
            }
            val accent = themed.getColor(R.color.accent)
            assertTrue(AndroidColorUtils.calculateContrast(themed.getColor(R.color.black), accent) >= 4.5)
        }
    }

    @Test fun filledBadgesAndActionsUseTheMoreReadableForeground() {
        val blue = Color.rgb(10,132,255)
        assertEquals(Color.BLACK, ColorUtils.contrastTextColor(blue, Color.BLACK))
        assertEquals(Color.WHITE, ColorUtils.contrastTextColor(Color.rgb(32,32,32), Color.WHITE))
        for (backdrop in listOf(Color.WHITE, Color.BLACK)) {
            for (surface in listOf(blue, Color.TRANSPARENT, 0x806E6E6E.toInt(), Color.rgb(120,120,120))) {
                val composite = AndroidColorUtils.compositeColors(surface, backdrop)
                val fg = ColorUtils.contrastTextColor(surface, backdrop)
                assertTrue(AndroidColorUtils.calculateContrast(fg, composite) >= 4.5)
            }
        }
    }
}
