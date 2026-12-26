package io.legado.app.ui.book.read

import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

/** Existing ordinary gradient, expressed as the native shader used for the
 * local dock feather. No additional explicit layer or offscreen texture. */
internal fun ordinaryPlayerScrimShader(colors: List<Color>, height: Int): Shader =
    LinearGradient(0f,0f,0f,height.toFloat(),colors.map { it.toArgb() }.toIntArray(),null,Shader.TileMode.CLAMP)

/** Piecewise smoothstep ramp, exactly zero outside the actual dock edges.
 * Distinct start/end lengths preserve a fully exposed interior on short docks. */
internal fun playerDockFeatherStops(span: Int, enter: Float, exit: Float): Pair<IntArray,FloatArray> {
    require(span>0 && enter.isFinite() && exit.isFinite() && enter>0 && exit>0 && enter+exit<span)
    val alphas=mutableListOf<Int>()
    val positions=mutableListOf<Float>()
    fun add(position: Float, exposure: Float) {
        positions+=position.coerceIn(0f,1f)
        val alpha=(255f*exposure).roundToInt().coerceIn(0,255)
        alphas+=alpha shl 24
    }
    fun ease(value: Float)=value*value*(3f-2f*value)
    for (i in 0..4) {
        val fraction=i/4f
        add(fraction*enter/span,ease(fraction))
    }
    for (i in 0..4) {
        val fraction=i/4f
        add((span-exit+fraction*exit)/span,1f-ease(fraction))
    }
    return alphas.toIntArray() to positions.toFloatArray()
}

/** The local exposure mask is a product of vertical and horizontal feathering.
 * DST_OUT scales the ordinary scrim's premultiplied color and alpha, preserving
 * its exact RGB gradient and the source beyond the dock. Since the result is
 * a convex interpolation between original scrim and its unflattened source,
 * the existing conservative exposedDock source-envelope bounds remain valid.
 * API31+ hardware consumers only; constructor failure uses ordinary scrim. */
internal fun createPlayerDockScrimShader(colors: List<Color>, region: PlayerDockScrimRegion,
    topFadePx: Float, sideFadePx: Float, bottomFadePx: Float): Shader? = runCatching {
    val (verticalColors,verticalStops)=playerDockFeatherStops(region.dockHeight,
        topFadePx.coerceAtMost(region.dockHeight*.45f),
        bottomFadePx.coerceAtMost(region.dockHeight*.20f))
    val side=sideFadePx.coerceAtMost(region.dockWidth*.24f)
    val (horizontalColors,horizontalStops)=playerDockFeatherStops(region.dockWidth,side,side)
    val vertical=LinearGradient(0f,region.topPx.toFloat(),0f,(region.topPx+region.dockHeight).toFloat(),
        verticalColors,verticalStops,Shader.TileMode.CLAMP)
    val horizontal=LinearGradient(region.leftPx.toFloat(),0f,(region.leftPx+region.dockWidth).toFloat(),0f,
        horizontalColors,horizontalStops,Shader.TileMode.CLAMP)
    val exposure=ComposeShader(vertical,horizontal,PorterDuff.Mode.DST_IN)
    ComposeShader(ordinaryPlayerScrimShader(colors,region.sourceHeight),exposure,PorterDuff.Mode.DST_OUT)
}.getOrNull()
