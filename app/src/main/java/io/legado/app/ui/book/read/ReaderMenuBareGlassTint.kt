package io.legado.app.ui.book.read

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.math.ceil

/**
 * Reader-menu-only value computation for the exact default black/white opaque
 * source envelope and bare text/control foregrounds of safeReaderGlassTint.
 * Do NOT use for custom source bounds or layered controls.
 * Same Color operations, alpha scan/order, contrast formulas and thresholds;
 * avoids temporary foreground/background luminance lists for each alpha/ink.
 * No persistent cache, owner, view, shader, source capture or UI state.
 */
internal fun readerMenuBareGlassTint(
    containerColor: Color,
    requestedOpacity: Int,
    textForegrounds: List<Color>,
    controlForegrounds: List<Color> = emptyList()
): Color? {
    if (requestedOpacity !in 0..99 ||
        textForegrounds.isEmpty() && controlForegrounds.isEmpty()) return null
    fun Color.valid(): Boolean = red.isFinite() && green.isFinite() && blue.isFinite() && alpha.isFinite()
    if (!containerColor.valid() || !textForegrounds.all { it.valid() } ||
        !controlForegrounds.all { it.valid() }) return null

    val firstAlpha = ceil(requestedOpacity * 255.0 / 100.0).toInt()
    val opaque = containerColor.copy(alpha = 1f)
    val texts = textForegrounds.distinct()
    val controls = controlForegrounds.distinct().filterNot { it in texts }
    for (alpha in firstAlpha..254) {
        val color = opaque.copy(alpha = alpha / 255f)
        val onBlack = color.compositeOver(Color.Black)
        val onWhite = color.compositeOver(Color.White)
        val blackLuma = onBlack.luminance()
        val whiteLuma = onWhite.luminance()
        val bgMin = minOf(blackLuma, whiteLuma)
        val bgMax = maxOf(blackLuma, whiteLuma)
        fun contrast(foreground: Color): Float {
            val dark = foreground.compositeOver(onBlack).luminance()
            val light = foreground.compositeOver(onWhite).luminance()
            val fgMin = minOf(dark, light)
            val fgMax = maxOf(dark, light)
            return maxOf((bgMin + .05f) / (fgMax + .05f), (fgMin + .05f) / (bgMax + .05f))
        }
        if (texts.all { contrast(it) >= 4.5f } &&
            controls.all { contrast(it) >= 3f }) return color
    }
    return null
}
