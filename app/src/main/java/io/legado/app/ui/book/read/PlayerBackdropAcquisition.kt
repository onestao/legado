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
import androidx.compose.runtime.snapshots.Snapshot
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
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

/** Debug only: last actual material draw, unlike the animation's sampled
 * composition state. No source content, object address, bitmap or state
 * observation escapes; an opaque serial identifies this acquisition handle. */
internal data class PlayerAcquisitionDrawSnapshot(
    val sequence: Long, val atMs: Long, val hardware: Boolean, val valid: Boolean,
    val rendered: Boolean, val overlayAlpha: Float, val opaqueReplacement: Boolean,
    val generation: Int, val live: Boolean, val budget: Int, val captures: Int,
    val handleToken: Long, val divisor: Int?, val requestedOpacity: Int?,
    val surfaceArgb: Int?, val candidateTintArgb: Int?, val sourceState: String
)
internal val PlayerAcquisitionDrawKey =
    SemanticsPropertyKey<() -> PlayerAcquisitionDrawSnapshot?>("PlayerAcquisitionDraw")
private object PlayerAcquisitionDrawTokens { val next = AtomicLong() }
private class PlayerAcquisitionDrawReceipt {
    val token = PlayerAcquisitionDrawTokens.next.incrementAndGet()
    var sequence = 0L
    var last: PlayerAcquisitionDrawSnapshot? = null
}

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
    opaqueSurface: Color, replaceMissingSurface: Boolean = false,
    debugDivisor: Int? = null, debugOpacity: Int? = null,
    debugSurfaceArgb: Int? = null, debugTintArgb: Int? = null): Modifier {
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
    val drawn = if (BuildConfig.DEBUG) remember(backdrop) { PlayerAcquisitionDrawReceipt() } else null
    val diagnostics = if (BuildConfig.DEBUG) Modifier.semantics {
        this[PlayerAcquisitionDrawKey] = { drawn?.last }
        this[PlayerAcquisitionKey] = {
            PlayerAcquisitionSnapshot(acquisition.generation, acquisition.live,
                acquisition.maskAlpha(runningGeneration, reveal.value))
        }
    } else Modifier
    return this.then(diagnostics).drawWithContent {
        drawContent()
        val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        val rendered = backdrop.renderedThisPass
        val valid = hardware && rendered && backdrop.hasRecordedSource()
        val next = acquisition.observed(valid)
        if (next != acquisition) acquisition = next
        // If the underlying drawable has already failed closed, it has its
        // opaque base. If it drew a geometrically obsolete but overlapping
        // sample, retain no optical pixels from it in this frame either.
        var appliedAlpha = 0f
        var replaced = false
        if (replaceMissingSurface && !valid) {
            drawOutline(shape.createOutline(size,layoutDirection,this),opaqueSurface)
            if (BuildConfig.DEBUG) { appliedAlpha = 1f; replaced = true }
        } else if (valid || rendered) {
            val alpha = next.maskAlpha(runningGeneration, reveal.value)
            if (alpha > 0f) {
                drawOutline(shape.createOutline(size, layoutDirection, this),opaqueSurface.copy(alpha = alpha))
                if (BuildConfig.DEBUG) appliedAlpha = alpha
            }
        }
        if (BuildConfig.DEBUG && drawn != null) {
            // Read numeric capture bookkeeping without subscribing this draw
            // to source state just for diagnostics. No extra draw or log.
            val source = Snapshot.withoutReadObservation { backdrop.captureStateForTest() }
            drawn.last = PlayerAcquisitionDrawSnapshot(++drawn.sequence,SystemClock.uptimeMillis(),
                hardware,valid,rendered,appliedAlpha,replaced,next.generation,next.live,
                backdrop.capturePixelBudget,backdrop.captureCount,drawn.token,debugDivisor,debugOpacity,
                debugSurfaceArgb,debugTintArgb,source)
        }
    }
}
