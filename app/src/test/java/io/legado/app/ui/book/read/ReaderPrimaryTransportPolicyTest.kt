package io.legado.app.ui.book.read

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ReaderPrimaryTransportPolicyTest {
    @Test fun noReaderAccentOrDisabledUsesExistingGeneralTransportRoute() {
        assertNull(readerThemePrimaryBlock(null, true))
        assertNull(readerThemePrimaryBlock(null, false))
        assertNull(readerThemePrimaryBlock(Color.Red to Color.White, false))
    }

    @Test fun opaqueReaderBlockMatchesPreviousExactNativeBlockAcrossThemes() {
        val random = Random(27)
        val edge = listOf(Color.Black, Color.White, Color.Gray, Color.Red, Color.Blue,
            Color(0x00d829a7), Color(0x804285f4))
        val palette = edge + List(32) { Color(random.nextInt()) }
        for (accent in palette) for (preferred in palette) {
            val args = accent to preferred
            val (fill, ink) = checkNotNull(readerThemePrimaryBlock(args, true))
            // This is the precise pre-change expression for the actual reader.
            val legacyBlock = args.takeIf { true }?.let {
                PlayerControlTones.accentBlock(it.first.toArgb(), it.second.toArgb())
            }
            assertEquals(legacyBlock, fill to ink)
            assertEquals(accent.toArgb() or 0xff000000.toInt(), fill)
            assertEquals(255, ink ushr 24)
            assertTrue(PlayerControlTones.contrast(ink, fill) >= 4.5)
        }
    }

    @Test fun changedInputProducesNewBlockAndRestoresOldBlock() {
        val light = Color(0xffeeeeee) to Color.White
        val dark = Color(0xff141414) to Color.Black
        val first = checkNotNull(readerThemePrimaryBlock(light, true))
        assertNull(readerThemePrimaryBlock(light, false))
        val next = checkNotNull(readerThemePrimaryBlock(dark, true))
        assertEquals(light.first.toArgb(), first.first)
        assertEquals(dark.first.toArgb(), next.first)
        assertEquals(Color.Black.toArgb(), first.second)
        assertEquals(Color.White.toArgb(), next.second)
        assertEquals(first, readerThemePrimaryBlock(light, true))
    }
}
