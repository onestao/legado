package io.legado.app.lib.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeTonalSpot
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class GeneratedNeutralSurfaceRolesTest {
    @Test fun redSeedKeepsAccentAndToneButNeutralizesOrdinarySurfaces() {
        val seed=0xff983b42.toInt()
        for(night in listOf(false,true)) {
            val raw=SchemeTonalSpot(Hct.fromInt(seed),night,0.0)
            val actual=UiDesignColorSchemes.seed(seed,night,"TONAL_SPOT")
            val rest=listOf(raw.background to actual.background,raw.surfaceContainerLow to actual.surfaceContainerLow,
                raw.surfaceContainer to actual.surfaceContainer,raw.surfaceContainerHigh to actual.surfaceContainerHigh,
                raw.surfaceContainerHighest to actual.surfaceContainerHighest,raw.surfaceVariant to actual.surfaceVariant)
            rest.forEach{ (original,actualColor) ->
                val h=Hct.fromInt(original); val n=Hct.fromInt(actualColor.toArgb())
                assertTrue("Tone preserved: ${h.tone} vs ${n.tone}",abs(h.tone-n.tone)<1.1)
                assertTrue("Neutral surface chroma ${n.chroma}",n.chroma<=5.6)
                val argb=actualColor.toArgb()
                val channels=listOf(argb ushr 16 and 255,argb ushr 8 and 255,argb and 255)
                assertTrue("Visible surface channel spread must stay neutral: %08X".format(argb),
                    channels.max()-channels.min()<=8)
            }
            assertEquals(raw.primary,actual.primary.toArgb())
            assertEquals(raw.primaryContainer,actual.primaryContainer.toArgb())
            assertEquals(raw.secondaryContainer,actual.secondaryContainer.toArgb())
            assertEquals(raw.tertiaryContainer,actual.tertiaryContainer.toArgb())
            assertTrue(contrast(actual.onSurface,actual.surfaceContainerLow)>=4.5f)
            assertTrue(contrast(actual.onSurfaceVariant,actual.surfaceVariant)>=4.5f)
            assertTrue(contrast(actual.onPrimaryContainer,actual.primaryContainer)>=4.5f)
            assertNotEquals(actual.background,actual.surfaceContainerLow)
            println("red neutral night=$night page=%08X row=%08X selected=%08X".format(actual.background.toArgb(),actual.surfaceContainerLow.toArgb(),actual.primaryContainer.toArgb()))
        }
    }

    private fun contrast(a:Color,b:Color):Float =
        (maxOf(a.luminance(),b.luminance())+.05f)/(minOf(a.luminance(),b.luminance())+.05f)
}
