package io.legado.app.lib.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.math.ceil

/** Actual control ink and its own fill over the material, not ink on bare page. */
internal data class ReaderGlassControl(val foreground: Color, val fill: Color)

/** Explicit requested reader opacity is a minimum, not a promise of unsafe
 * transparency. Use conservative foreground/background luminance extrema over
 * the real permitted opaque source envelope, with unknown source black/white.
 * Unlike the legacy policy this never lowers a 91..99% explicit request or
 * silently turns an explicit 100% solid into an admitted native renderer. */
internal fun safeReaderGlassTint(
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
