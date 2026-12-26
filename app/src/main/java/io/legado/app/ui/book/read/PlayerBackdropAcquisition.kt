package io.legado.app.ui.book.read

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import io.legado.app.BuildConfig
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.reducedChromeMotion

/** A fresh draw after any miss belongs to a new reveal; an old animation
 * cannot reveal a newly acquired or invalid sample, even before composition. */
internal data class PlayerBackdropAcquisition(val live: Boolean = false, val generation: Int = 0) {
    fun observed(valid: Boolean): PlayerBackdropAcquisition = when {
        valid == live -> this
        valid -> PlayerBackdropAcquisition(true, generation + 1)
        else -> PlayerBackdropAcquisition(false, generation)
    }

    fun maskAlpha(runningGeneration: Int, animation: Float): Float =
        if (!live || generation != runningGeneration || !animation.isFinite()) 1f
        else animation.coerceIn(0f, 1f)
}

internal data class PlayerAcquisitionSnapshot(val generation: Int, val live: Boolean, val maskAlpha: Float)
internal val PlayerAcquisitionKey = SemanticsPropertyKey<() -> PlayerAcquisitionSnapshot>("PlayerAcquisition")

/** Material-only ownership handoff. Never fades from a cached prior owner,
 * stale scene, screenshot or fake tint. Once the NEW canonical material has
 * actually drawn a current sample, fade away its own exact opaque base (same
 * color as the contrast-checked tint) over 120ms. Adding opacity toward that
 * same base cannot reduce the original tint's conservative contrast floor.
 * For a dock-only continuity override, caller supplies an opaque tone inside
 * that same validated source/tint envelope. Invalid frames show it immediately.
 * Invalid/unsupported frame remains immediately opaque. Controls are siblings
 * outside this material-only modifier. Reduced motion stays instantaneous. */
@Composable
internal fun Modifier.smoothPlayerBackdropAcquisition(backdrop: LegadoBackdrop?, shape: Shape,
    opaqueSurface: Color, replaceMissingSurface: Boolean = false): Modifier {
    val reduced = reducedChromeMotion()
    if (backdrop == null) return this
    if (reduced) return if (!replaceMissingSurface) this else drawWithContent {
        drawContent()
        val valid = drawContext.canvas.nativeCanvas.isHardwareAccelerated &&
            backdrop.renderedThisPass && backdrop.hasRecordedSource()
        if (!valid) drawOutline(shape.createOutline(size,layoutDirection,this),opaqueSurface)
    }
    var acquisition by remember(backdrop) { mutableStateOf(PlayerBackdropAcquisition()) }
    val reveal = remember(backdrop) { Animatable(1f) }
    var runningGeneration by remember(backdrop) { mutableIntStateOf(-1) }
    LaunchedEffect(backdrop, acquisition) {
        runningGeneration = -1
        reveal.snapTo(1f)
        if (acquisition.live) {
            runningGeneration = acquisition.generation
            reveal.animateTo(0f, tween(120, easing = LinearEasing))
        }
    }
    val diagnostics = if (BuildConfig.DEBUG) Modifier.semantics {
        this[PlayerAcquisitionKey] = {
            PlayerAcquisitionSnapshot(acquisition.generation, acquisition.live,
                acquisition.maskAlpha(runningGeneration, reveal.value))
        }
    } else Modifier
    return this.then(diagnostics).drawWithContent {
        drawContent()
        val valid = drawContext.canvas.nativeCanvas.isHardwareAccelerated &&
            backdrop.renderedThisPass && backdrop.hasRecordedSource()
        val next = acquisition.observed(valid)
        if (next != acquisition) acquisition = next
        // If the underlying drawable has already failed closed, it has its
        // opaque base. If it drew a geometrically obsolete but overlapping
        // sample, retain no optical pixels from it in this frame either.
        if (replaceMissingSurface && !valid) {
            drawOutline(shape.createOutline(size,layoutDirection,this),opaqueSurface)
        } else if (valid || backdrop.renderedThisPass) {
            val alpha = next.maskAlpha(runningGeneration, reveal.value)
            if (alpha > 0f) drawOutline(shape.createOutline(size, layoutDirection, this),
                opaqueSurface.copy(alpha = alpha))
        }
    }
}
