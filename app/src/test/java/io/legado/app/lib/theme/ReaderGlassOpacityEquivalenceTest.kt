package io.legado.app.lib.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class ReaderGlassOpacityEquivalenceTest {
    private data class Input(
        val container: Color,
        val text: List<Color>,
        val controls: List<Color> = emptyList(),
        val bounds: List<Color> = listOf(Color.Black, Color.White),
        val layered: List<ReaderGlassControl> = emptyList()
    )

    private fun compare(input: Input, opacity: Int, label: String) {
        val before = referenceSafeReaderGlassTint(input.container, opacity,
            input.text, input.controls, input.bounds, input.layered)
        val after = safeReaderGlassTint(input.container, opacity,
            input.text, input.controls, input.bounds, input.layered)
        // Compare the packed color, including quantized alpha/color space, not
        // approximate components; the null fallback is part of the contract.
        assertEquals("$label opacity=$opacity", before?.value, after?.value)
    }

    @Test fun readerLikePalettesAllRequestedOpacities() {
        val cases = listOf(
            Input(Color(0xffeeeeee), listOf(Color.Black, Color.Black, Color.Black),
                listOf(Color.Black, Color.Black)),
            Input(Color(0xff202124), listOf(Color.White, Color(0xffc4c7c5), Color.White),
                listOf(Color(0xff8ab4f8), Color.White)),
            Input(Color(0xffe4dfc5), listOf(Color(0xff302c22), Color(0xff655742), Color.Black),
                listOf(Color(0xff2a513f), Color(0xff302c22), Color(0xff2a513f))),
            Input(Color(0xff999999), listOf(Color(0x80333333), Color(0xff777777)),
                listOf(Color(0xff777777), Color(0x80333333)))
        )
        cases.forEachIndexed { i, input ->
            for (opacity in -1..101) compare(input, opacity, "reader palette $i")
        }
    }

    @Test fun layeredOnlyBareOnlyAndInvalidBounds() {
        val foreground = Color(0x80333333)
        val fill = Color(0xcceeeeee)
        val layer = ReaderGlassControl(foreground, fill)
        val cases = listOf(
            Input(Color.White, emptyList(), emptyList(), layered = listOf(layer, layer)),
            Input(Color.White, emptyList(), listOf(foreground, foreground),
                layered = listOf(layer)),
            Input(Color.White, listOf(Color.Black), listOf(Color.Black),
                bounds = emptyList(), layered = listOf(layer)),
            Input(Color.Black, listOf(Color.White, Color.White), listOf(Color.White),
                bounds = List(9) { Color.White }),
            Input(Color.White, listOf(Color.Black), listOf(Color.Black),
                bounds = listOf(Color.Transparent, Color.White)),
            Input(Color.White, listOf(Color.Black), listOf(Color.Black),
                bounds = listOf(Color(0xff555555), Color(0xffbbbbbb))),
            Input(Color.Black, emptyList())
        )
        cases.forEachIndexed { i, input ->
            listOf(0, 1, 39, 78, 90, 99, 100, -1).forEach { opacity ->
                compare(input, opacity, "bounds/layer $i")
            }
        }
    }

    @Test fun displayP3AndMixedColorSpaces() {
        val light = Color(0.94f, 0.95f, 0.85f, 1f, ColorSpaces.DisplayP3)
        val ink = Color(0.1f, 0.15f, 0.2f, 0.84f, ColorSpaces.DisplayP3)
        val accent = Color(0.2f, 0.3f, 0.7f, 1f, ColorSpaces.DisplayP3)
        val layered = ReaderGlassControl(ink, light.copy(alpha = 0.65f))
        val cases = listOf(
            Input(light, listOf(ink, ink, Color.Black), listOf(accent, ink, accent)),
            Input(light, listOf(ink, Color.Black), listOf(accent, ink),
                bounds = listOf(Color.Black, light), layered = listOf(layered)),
            Input(Color.White, listOf(ink, ink), listOf(ink, Color.Black),
                bounds = listOf(light, Color.Black), layered = listOf(layered))
        )
        cases.forEachIndexed { i, input ->
            listOf(0, 1, 39, 50, 78, 90, 99).forEach { opacity ->
                compare(input, opacity, "P3 $i")
            }
        }
    }

    @Test fun deterministicMixedCases() {
        val random = Random(0x524541444552L)
        repeat(128) { i ->
            val background = Color(random.nextInt() or 0xff000000.toInt())
            val text = Color(random.nextInt())
            val control = Color(random.nextInt())
            val layer = ReaderGlassControl(Color(random.nextInt()), Color(random.nextInt()))
            val input = Input(background, listOf(text, text, Color.Black),
                listOf(control, text, control), layered = if (i % 2 == 0) listOf(layer) else emptyList())
            compare(input, random.nextInt(100), "mixed $i")
        }
    }
}

// Frozen R11 baseline (706560330e443de540c97c44839893f5b0cf9555),
// exact solver body and defaults; only its function name is changed.
private fun referenceSafeReaderGlassTint(
    containerColor: Color,
    requestedOpacity: Int,
    textForegrounds: List<Color>,
    controlForegrounds: List<Color> = emptyList(),
    sourceBackgrounds: List<Color> = listOf(Color.Black, Color.White),
    layeredControls: List<ReaderGlassControl> = emptyList()
): Color? {
    if (requestedOpacity !in 0..99 ||
        textForegrounds.isEmpty() && controlForegrounds.isEmpty() && layeredControls.isEmpty()) return null
    fun Color.valid(): Boolean = red.isFinite() && green.isFinite() && blue.isFinite() && alpha.isFinite()
    if (!containerColor.valid() || !textForegrounds.all { it.valid() } ||
        !controlForegrounds.all { it.valid() } || !layeredControls.all { it.foreground.valid() && it.fill.valid() }) return null
    val bounds = sourceBackgrounds.takeIf { colors ->
        colors.isNotEmpty() && colors.size <= 8 && colors.all { it.alpha == 1f && it.valid() }
    } ?: listOf(Color.Black, Color.White)
    val initial = ceil(requestedOpacity * 255.0 / 100.0).toInt()
    val opaque = containerColor.copy(alpha = 1f)
    fun worstContrast(foreground: Color, backgrounds: List<Color>): Float {
        val backgroundLuma = backgrounds.map { it.luminance() }
        val foregroundLuma = backgrounds.map { foreground.compositeOver(it).luminance() }
        val bgMin = backgroundLuma.min()
        val bgMax = backgroundLuma.max()
        val fgMin = foregroundLuma.min()
        val fgMax = foregroundLuma.max()
        return maxOf((bgMin + .05f) / (fgMax + .05f), (fgMin + .05f) / (bgMax + .05f))
    }
    for (alpha in initial..254) {
        val color = opaque.copy(alpha = alpha / 255f)
        val visible = bounds.map { color.compositeOver(it) }
        if (textForegrounds.all { worstContrast(it, visible) >= 4.5f } &&
            controlForegrounds.all { worstContrast(it, visible) >= 3f } &&
            layeredControls.all { control ->
                worstContrast(control.foreground, visible.map { control.fill.compositeOver(it) }) >= 3f
            }) return color
    }
    return null
}
