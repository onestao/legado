package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChromeContrastTest {
    @Test fun lightReaderMenuAndPlayerUseDarkIcons() {
        assertTrue(ReaderChromeContrast.prefersDarkIcons(0xffe7f1f8.toInt()))
        assertTrue(ReaderChromeContrast.prefersDarkIcons(0xffececf3.toInt()))
    }
    @Test fun darkReaderChromeUsesLightIcons() {
        assertFalse(ReaderChromeContrast.prefersDarkIcons(0xff111318.toInt()))
        assertFalse(ReaderChromeContrast.prefersDarkIcons(0xff000000.toInt()))
    }
    @Test fun midToneUsesHigherContrastNotPointFiveThreshold() {
        assertTrue(ReaderChromeContrast.prefersDarkIcons(0xff888888.toInt()))
        assertFalse(ReaderChromeContrast.prefersDarkIcons(0xff555555.toInt()))
    }
}
