package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test

class ReaderSpeechRateOpacityTest {
    @Test fun explicitReaderPopupOpacityKeepsContrastAndDoesNotClampHighValuesToLegacy() {
        val surface=0xfffaf7f2.toInt()
        val field=0xffeee9e2.toInt()
        val primary=0xff202020.toInt()
        val secondary=0xff777777.toInt()
        val accent=0xff9584e8.toInt()
        val danger=0xfff44336.toInt()
        fun resolve(percent:Int?)=SpeedPopupMaterial.resolve(surface,field,primary,secondary,accent,danger,true,percent)
        assertEquals(SpeedPopupMaterial.resolve(surface,field,primary,secondary,accent,danger,true),resolve(null))
        for(percent in listOf(0,1,44,91,99)){
            val colors=resolve(percent)
            assertTrue("Actual local palette can retain glass for $percent",colors.translucent)
            assertTrue((colors.surface ushr 24)>=kotlin.math.ceil(percent*255.0/100.0).toInt())
            assertPaletteContrast(colors)
        }
        val solid=resolve(100)
        assertFalse(solid.translucent)
        assertEquals(SpeedPopupMaterial.resolve(surface,field,primary,secondary,accent,danger,false),solid)
        assertPaletteContrast(solid)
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
