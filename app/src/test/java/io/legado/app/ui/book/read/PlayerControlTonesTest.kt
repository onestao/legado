package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerControlTonesTest {
    @Test fun tonalSurfaceRemainsOpaqueAndNeutralDominant() {
        val panel = 0xffeeeeee.toInt()
        val accent = 0xffff0080.toInt()
        val fill = PlayerControlTones.surface(panel, accent)
        assertEquals(255, fill ushr 24)
        assertNotEquals(accent, fill)
        assertNotEquals(panel, fill)
        assertTrue((fill ushr 8 and 255) > 180) // green remains close to neutral, not saturated pink
    }

    @Test fun bothPolarityAndMidtoneCustomThemesKeepReadableInk() {
        val colors = listOf(0xff101010.toInt(), 0xffeeeeee.toInt(), 0xff777777.toInt(),
            0xfffcf0ca.toInt(), 0xff121f45.toInt(), 0xffd829a7.toInt())
        for (panel in colors) for (accent in colors) {
            for (amount in listOf(0.10f, 0.16f, 0.28f)) {
                val fill = PlayerControlTones.surface(panel, accent, amount)
                for (preferred in colors) {
                    val ink = PlayerControlTones.ink(preferred, fill)
                    assertEquals(255, ink ushr 24)
                    assertTrue(PlayerControlTones.contrast(ink, fill) >= 4.5)
                }
            }
        }
    }

    @Test fun preferredInkIsKeptWhenReadable() {
        val white = 0xffffffff.toInt()
        val navy = 0xff123456.toInt()
        assertEquals(navy, PlayerControlTones.ink(navy, white))
        // Restore the theme accent exactly, even for a normally translucent
        // theme value; an unreadable preferred ink is safely replaced.
        for (accent in listOf(0x00d829a7, 0x804285f4.toInt(), 0xff000000.toInt(), 0xffffffff.toInt(), 0xff777777.toInt())) {
            for (preferred in listOf(accent, navy, white)) {
                val (fill, ink) = PlayerControlTones.accentBlock(accent, preferred)
                assertEquals(accent or 0xff000000.toInt(), fill)
                assertEquals(255, ink ushr 24)
                assertTrue(PlayerControlTones.contrast(ink, fill) >= 4.5)
            }
        }
        assertEquals(0xff000000.toInt(), PlayerControlTones.accentBlock(white, white).second)
        assertEquals(white, PlayerControlTones.accentBlock(0xff000000.toInt(), 0xff000000.toInt()).second)
    }
}
