package io.legado.app.ui.book.read

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

class PlayerVisualAllocationTest {
    // Exact pre-change list enumeration, including the order of all eight output
    // corners. Literal alpha values pin the previous optical contract.
    private fun baseline(colors: PlayerColors, top: Boolean, bottom: Boolean,
        safety: Boolean, exposed: Boolean): List<Color> {
        val base = colors.background
        var samples = listOf(base, Color.Black.copy(alpha = .30f).compositeOver(base),
            Color.White.copy(alpha = .30f).compositeOver(base))
        samples = samples.flatMap { bg ->
            listOf(bg, colors.fluidC.copy(alpha = .28f).compositeOver(bg),
                colors.fluidB.copy(alpha = .22f).compositeOver(bg))
        }
        for ((fluid, alpha) in listOf(colors.fluidA to .30f, colors.fluidB to .26f, colors.fluidC to .22f)) {
            samples = samples.flatMap { bg -> listOf(bg, fluid.copy(alpha = alpha).compositeOver(bg)) }
        }
        val scrim = if (colors.night) listOf(Color.Black.copy(alpha = .32f),
            colors.background.copy(alpha = .54f), Color.Black.copy(alpha = .66f))
        else listOf(Color.White.copy(alpha = .40f), colors.background.copy(alpha = .76f),
            Color.White.copy(alpha = .82f))
        val stops = buildList {
            if (top) add(scrim[0])
            add(scrim[1])
            if (bottom) add(scrim[2])
        }
        val unflattened = samples
        samples = samples.flatMap { bg -> stops.map { it.compositeOver(bg) } }
        if (exposed) samples = samples + unflattened
        if (safety) samples = samples + base
        val rounding = 2f / 255f
        fun range(component: (Color) -> Float) =
            listOf((samples.minOf(component) - rounding).coerceAtLeast(0f),
                (samples.maxOf(component) + rounding).coerceAtMost(1f))
        return range { it.red }.flatMap { r ->
            range { it.green }.flatMap { g -> range { it.blue }.map { b -> Color(r, g, b) } }
        }
    }

    private fun palette(night: Boolean, bg: Color, a: Color, b: Color, c: Color) =
        PlayerColors(night, bg, bg, bg, bg, Color.White, Color.White, Color.White,
            a, Color.Black, a, b, c)

    private fun compareAll(colors: PlayerColors) {
        for (flags in 0..15) {
            val top = flags and 1 != 0
            val bottom = flags and 2 != 0
            val safety = flags and 4 != 0
            val exposed = flags and 8 != 0
            val actual = playerAtmosphereSourceBounds(colors, top, bottom, safety, exposed)
            assertEquals(8, actual.size)
            assertEquals("flags=$flags colors=$colors", baseline(colors, top, bottom, safety, exposed)
                .map { it.value }, actual.map { it.value })
        }
    }

    @Test fun exactEncodedCornersForSeededOpaquePalettes() {
        val random = Random(260)
        fun color() = Color(random.nextInt() or 0xff000000.toInt())
        repeat(128) {
            compareAll(palette(it % 2 == 0, color(), color(), color(), color()))
        }
    }

    @Test fun exactEncodedCornersForNeutralAndSaturatedEdges() {
        for (night in listOf(false, true)) {
            for (base in listOf(Color.Black, Color.White, Color.Red, Color.Blue, Color.Green, Color.Gray)) {
                compareAll(palette(night, base, Color.Red, Color.Green, Color.Blue))
            }
        }
    }

    @Test fun exactEncodedCornersForWideGamutAndTranslucentInputs() {
        val random = Random(261)
        fun color() = Color(random.nextFloat(), random.nextFloat(), random.nextFloat(),
            random.nextFloat().coerceAtLeast(.1f), ColorSpaces.DisplayP3)
        repeat(16) { compareAll(palette(it % 2 == 0, color(), color(), color(), color())) }
    }

    @Test fun fluidStopsPreserveExactEncodedColorsAndOrderAcrossPaletteChanges() {
        val random = Random(262)
        repeat(64) {
            val a = Color(random.nextInt())
            val b = Color(random.nextInt())
            val c = Color(random.nextInt())
            val s = PlayerFluidColorStops(a, b, c)
            assertEquals(listOf(c.copy(alpha = .28f), Color.Transparent, b.copy(alpha = .22f)), s.gradient)
            assertEquals(listOf(a.copy(alpha = .30f), Color.Transparent), s.circleA)
            assertEquals(listOf(b.copy(alpha = .26f), Color.Transparent), s.circleB)
            assertEquals(listOf(c.copy(alpha = .22f), Color.Transparent), s.circleC)
            // No old palette values may be carried into a newly constructed set.
            val changed = PlayerFluidColorStops(Color.White, Color.Black, Color.Red)
            assertEquals(listOf(Color.Red.copy(alpha = .28f), Color.Transparent,
                Color.Black.copy(alpha = .22f)), changed.gradient)
            assertNotEquals(PlayerFluidColorStops(Color.Red, b, c).circleA,
                PlayerFluidColorStops(Color.Blue, b, c).circleA)
        }
    }
}
