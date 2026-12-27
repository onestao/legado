package io.legado.app.ui.book.read

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

/** A fresh draw after any miss belongs to a new generation. No timer or
 * former generation can authorize an unverified sample. */
internal data class PlayerBackdropAcquisition(val live: Boolean = false, val generation: Int = 0) {
    fun observed(valid: Boolean): PlayerBackdropAcquisition = when {
        valid == live -> this
        valid -> PlayerBackdropAcquisition(true, generation + 1)
        else -> PlayerBackdropAcquisition(false, generation)
    }

    fun maskAlpha(validDraw: Boolean, drawnGeneration: Int): Float =
        if (live && validDraw && generation == drawnGeneration) 0f else 1f
}

internal data class PlayerAcquisitionSnapshot(val generation: Int, val live: Boolean, val maskAlpha: Float)
internal val PlayerAcquisitionKey = SemanticsPropertyKey<() -> PlayerAcquisitionSnapshot>("PlayerAcquisition")

/** Debug only: last actual material draw, not a sampled composition state. No source content, object address, bitmap or state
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

/** Material-only handoff: the first verified current canonical draw is
 * already contrast-checked. Do not cover it for another 120ms. A true missing,
 * obsolete or software frame remains immediately opaque. Controls stay siblings.
 * This is draw-stage validity, independent of animation/reduced-motion settings. */
@Composable
internal fun Modifier.smoothPlayerBackdropAcquisition(backdrop: LegadoBackdrop?, shape: Shape,
    opaqueSurface: Color, replaceMissingSurface: Boolean = false,
    debugDivisor: Int? = null, debugOpacity: Int? = null,
    debugSurfaceArgb: Int? = null, debugTintArgb: Int? = null): Modifier {
    if (backdrop == null) return this
    var acquisition by remember(backdrop) { mutableStateOf(PlayerBackdropAcquisition()) }
    val drawn = if (BuildConfig.DEBUG) remember(backdrop) { PlayerAcquisitionDrawReceipt() } else null
    val diagnostics = if (BuildConfig.DEBUG) Modifier.semantics {
        this[PlayerAcquisitionDrawKey] = { drawn?.last }
        this[PlayerAcquisitionKey] = {
            PlayerAcquisitionSnapshot(acquisition.generation, acquisition.live,
                acquisition.maskAlpha(acquisition.live, acquisition.generation))
        }
    } else Modifier
    return this.then(diagnostics).drawWithContent {
        drawContent()
        val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        val rendered = backdrop.renderedThisPass
        val valid = hardware && rendered && (if (acquisition.live) backdrop.hasRecordedSource()
            else backdrop.hasFreshRecordedSource())
        val next = acquisition.observed(valid)
        if (next != acquisition) acquisition = next
        // Underlying fallback is already opaque when nothing was rendered.
        // Mask any rendered but invalid sample, or use the dock's continuity
        // tone when explicitly requested. A verified fresh draw has zero mask.
        val alpha = next.maskAlpha(valid, next.generation)
        val replaced = alpha == 1f && (replaceMissingSurface || rendered)
        val appliedAlpha = if (replaced) 1f else 0f
        if (replaced) drawOutline(shape.createOutline(size,layoutDirection,this),opaqueSurface)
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
