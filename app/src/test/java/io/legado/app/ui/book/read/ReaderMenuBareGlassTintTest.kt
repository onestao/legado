package io.legado.app.ui.book.read

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import io.legado.app.lib.theme.safeReaderGlassTint
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class ReaderMenuBareGlassTintTest {
    private fun compare(c: Color, opacity: Int, texts: List<Color>, controls: List<Color>) {
        val baseline = safeReaderGlassTint(c, opacity, texts, controls)
        val candidate = readerMenuBareGlassTint(c, opacity, texts, controls)
        assertEquals("opacity=$opacity container=$c texts=$texts controls=$controls",
            baseline?.value, candidate?.value)
    }

    @Test fun allOpacityStepsBothChromePolesAndContrastingInks() {
        val backgrounds = listOf(Color.White, Color.Black, Color(0xff777777), Color(0xffaaccee))
        for (bg in backgrounds) for (opacity in -1..101) {
            compare(bg, opacity, listOf(Color.Black, Color.White, Color.Black), listOf(Color.Blue))
            val ink = if (bg == Color.Black) Color.White else Color.Black
            compare(bg, opacity, listOf(ink, ink), listOf(ink, Color.Red, Color.Red))
        }
    }

    @Test fun emptyAndControlsOnlyNullAndDuplicateRoles() {
        for (opacity in listOf(-1, 0, 39, 90, 99, 100, 101)) {
            compare(Color.White, opacity, emptyList(), emptyList())
            compare(Color.White, opacity, emptyList(), listOf(Color.Black, Color.Black))
            compare(Color.Black, opacity, listOf(Color.White), emptyList())
            compare(Color.Gray, opacity, listOf(Color.Black), listOf(Color.Black))
        }
    }

    @Test fun translucentAndUnspecifiedColoursPreserveBaseline() {
        val colors = listOf(Color.Transparent, Color.Unspecified, Color(0x4080a0c0),
            Color(0x01000000), Color(0xc0ffffff))
        for (bg in colors) for (ink in colors) for (opacity in listOf(0, 39, 50, 99, 100)) {
            compare(bg, opacity, listOf(ink, Color.Black), listOf(ink.copy(alpha = .3f)))
        }
    }

    @Test fun exactEncodedWideGamutAndExtendedSrgb() {
        val colors = listOf(Color(.4f, .6f, .7f, 1f, ColorSpaces.DisplayP3),
            Color(.8f, .2f, .6f, .45f, ColorSpaces.DisplayP3),
            Color(-.25f, .6f, 1.15f, .8f, ColorSpaces.ExtendedSrgb))
        for (bg in colors) for (ink in colors) for (opacity in listOf(0, 39, 65, 99)) {
            compare(bg, opacity, listOf(ink, Color.White), listOf(Color.Red, ink))
        }
    }

    @Test fun seededExactParityOverSyntheticColorTuples() {
        val rng = Random(2301)
        fun color() = Color(rng.nextInt())
        repeat(384) {
            val bg = color()
            val text = List(rng.nextInt(0, 5)) { color() }
            val controls = List(rng.nextInt(0, 5)) { color() } + text.take(1)
            compare(bg, rng.nextInt(-1, 102), text, controls)
        }
    }
}
