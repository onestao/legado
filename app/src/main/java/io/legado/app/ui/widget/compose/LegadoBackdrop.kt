package io.legado.app.ui.widget.compose

import android.os.Build
import android.view.View
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.rememberUiDesignSettings
import kotlin.math.min
import kotlin.math.floor
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.PI

/** Single-source, single-effect policy. No app bitmap or full-screen extra source layer. */
internal object LegadoBackdropPolicy {
    // High-density 1440px phone × 280dp at 3.5 density = 1.411M pixels. One bounded
    // layer, ~6.4MB RGBA-equivalent at the hard limit (GPU intermediate storage varies).
    const val MAX_CAPTURE_PIXELS = 1_600_000
    // Android cross-window blur controls SurfaceFlinger windows, not Kyant's local RenderEffect.
    // Low battery/reduced animation can stop motion, but must not switch off static glass.
    fun enabled(sdk: Int, glass: Boolean, eInk: Boolean, hardware: Boolean): Boolean =
        sdk >= 31 && glass && !eInk && hardware

    fun nearestAngle(previous: Float, target: Float): Float {
        val delta = ((target - previous + 180f) % 360f + 360f) % 360f - 180f
        return if (abs(delta) >= 1f) previous + delta else previous
    }

    fun direct(width: Int, height: Int, maxHeight: Int): Boolean =
        width > 0 && height > 0 && height <= maxHeight &&
            width.toLong() * height <= MAX_CAPTURE_PIXELS

    fun stripHeight(width: Int, height: Int, maxHeight: Int): Int =
        if (width <= 0 || height <= 0 || maxHeight <= 0) 0
        else min(min(height, maxHeight), MAX_CAPTURE_PIXELS / width).coerceAtLeast(0)

    data class CapturePlan(val rect: IntRect, val recorded: IntSize)

    // Use the actual consumer bounds, not a guessed full-width strip. Include a blur margin;
    // for high-density/large modals capture a lower-resolution *real* region instead of silently
    // falling back opaque. The renderer scales it back to original coordinates before blur.
    fun plan(source: IntSize, offset: Offset, consumer: IntSize, padding: Int): CapturePlan? {
        if (source.width <= 0 || source.height <= 0 || consumer.width <= 0 || consumer.height <= 0 ||
            !offset.x.isFinite() || !offset.y.isFinite() || !covers(offset.x, offset.y, consumer.width,
                consumer.height, source.width, 0, source.height)) return null
        val margin = padding.coerceAtLeast(0)
        val left = (floor(offset.x).toInt().toLong() - margin).coerceIn(0, source.width.toLong()).toInt()
        val top = (floor(offset.y).toInt().toLong() - margin).coerceIn(0, source.height.toLong()).toInt()
        val right = (ceil(offset.x + consumer.width).toInt().toLong() + margin).coerceIn(0, source.width.toLong()).toInt()
        val bottom = (ceil(offset.y + consumer.height).toInt().toLong() + margin).coerceIn(0, source.height.toLong()).toInt()
        val rect = IntRect(left, top, right, bottom)
        if (rect.width <= 0 || rect.height <= 0) return null
        val area = rect.width.toDouble() * rect.height
        val ratio = minOf(1.0, sqrt(MAX_CAPTURE_PIXELS / area), 2048.0 / rect.width, 2048.0 / rect.height)
        val recorded = IntSize((rect.width * ratio).toInt().coerceAtLeast(1), (rect.height * ratio).toInt().coerceAtLeast(1))
        if (recorded.width.toLong() * recorded.height > MAX_CAPTURE_PIXELS) return null
        return CapturePlan(rect, recorded)
    }

    fun covers(left: Float, top: Float, width: Int, height: Int, sourceWidth: Int,
        sourceTop: Int, sourceHeight: Int): Boolean =
        left.isFinite() && top.isFinite() && width > 0 && height > 0 &&
            left >= -.5f && top >= sourceTop - .5f &&
            left + width <= sourceWidth + .5f && top + height <= sourceTop + sourceHeight + .5f
}

/**
 * Kyant Backdrop 1.0.6 actual shared source/effect. One source per instance.
 * Already-bounded layouts use the library's source. The explicitly selected player source
 * records a clipped bottom strip into a Compose GraphicsLayer, never a bitmap/full-size
 * recording. Other consumers keep default direct-source behavior.
 */
internal enum class LegadoBackdropRegion { BOTTOM, CENTER }

internal class LegadoBackdrop(
    private val direct: LayerBackdrop,
    private val strip: GraphicsLayer,
    val allowBoundedStripCapture: Boolean,
    private val captureRegion: LegadoBackdropRegion
) : Backdrop {
    internal var sourceCoordinates: LayoutCoordinates? = null
    internal var sourceSize by mutableStateOf(IntSize.Zero)
    internal var directMode by mutableStateOf(false)
    internal var stripMode by mutableStateOf(false)
    // Draw-stage fields: never publish per-frame Compose state.
    internal var consumerCoordinates: LayoutCoordinates? = null
    internal var capturePlan by mutableStateOf<LegadoBackdropPolicy.CapturePlan?>(null)
    internal var recordedPlan: LegadoBackdropPolicy.CapturePlan? = null
    internal var marginPx = 0
    internal var renderedThisPass = false
    internal var stripFailed = false
    internal var lightDirection by mutableFloatStateOf(45f)
    private var lastStatus: String? = null
    // Report a real capability or geometry fallback once per status transition, never per frame.
    internal fun status(value: String) {
        if (lastStatus == value) return
        lastStatus = value
        Log.d("LegadoBackdrop", value)
    }

    override val isCoordinatesDependent: Boolean = true

    private fun distinctSource(source: LayoutCoordinates, consumer: LayoutCoordinates): Boolean {
        var ancestor: LayoutCoordinates? = consumer
        // Recording a source which contains its own effect is recursion, never a glass material.
        while (ancestor != null) {
            if (ancestor === source) return false
            ancestor = ancestor.parentLayoutCoordinates
        }
        return true
    }

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        renderedThisPass = false
        val source = sourceCoordinates?.takeIf { it.isAttached } ?: return
        val consumer = coordinates?.takeIf { it.isAttached } ?: return
        if (!distinctSource(source, consumer)) { status("rejected recursive source"); return }
        // Neither our consumer nor the approved controller applies a transforming layerBlock.
        // In a future transformed caller, fail closed rather than misaligning the real contents.
        if (layerBlock != null) return
        val offset = runCatching { source.localPositionOf(consumer) }.getOrNull() ?: return
        val dst = consumer.size
        if (directMode && direct.graphicsLayer.size == sourceSize && sourceSize != IntSize.Zero &&
            LegadoBackdropPolicy.covers(offset.x, offset.y, dst.width, dst.height,
                sourceSize.width, 0, sourceSize.height)) {
            with(direct) { drawBackdrop(density, consumer, null) }
            renderedThisPass = true
            status("active direct ${sourceSize.width}x${sourceSize.height}")
        } else if (stripMode && recordedPlan != null) {
            val plan = recordedPlan ?: return
            val rect = plan.rect
            if (!LegadoBackdropPolicy.covers(offset.x - rect.left, offset.y, dst.width, dst.height,
                    rect.width, rect.top, rect.height)) {
                status("capture does not cover consumer ${dst.width}x${dst.height}")
                return
            }
            translate(left = rect.left - offset.x, top = rect.top - offset.y) {
                scale(rect.width.toFloat() / plan.recorded.width, rect.height.toFloat() / plan.recorded.height,
                    pivot = Offset.Zero) { drawLayer(strip) }
            }
            renderedThisPass = true
            status("active ${captureRegion.name.lowercase()} ${rect.width}x${rect.height} at ${plan.recorded.width}x${plan.recorded.height}")
        } else {
            status("source does not cover consumer ${dst.width}x${dst.height}; source=${sourceSize.width}x${sourceSize.height}")
        }
    }

    internal fun clearSource() {
        sourceCoordinates = null
        sourceSize = IntSize.Zero
        directMode = false
        stripMode = false
        consumerCoordinates = null
        capturePlan = null
        recordedPlan = null
        renderedThisPass = false
        stripFailed = false
        lightDirection = 45f
        lastStatus = null
    }

    internal fun updateCapturePlan() {
        val src = sourceCoordinates?.takeIf { it.isAttached }
        val dst = consumerCoordinates?.takeIf { it.isAttached }
        val offset = if (src != null && dst != null && distinctSource(src, dst))
            runCatching { src.localPositionOf(dst) }.getOrNull() else null
        val next = if (src != null && dst != null && offset != null)
            LegadoBackdropPolicy.plan(src.size, offset, dst.size, marginPx) else null
        if (capturePlan != next) {
            capturePlan = next
            // Genuine changed layout/target can recover one transient record failure.
            // Identical failed geometry does not retry every frame.
            stripFailed = false
            if (next == null) recordedPlan = null
        }
    }

    internal fun directSource(): Modifier = Modifier.layerBackdrop(direct)
    internal fun stripSource(freeze: Boolean): Modifier = Modifier.drawWithContent {
        // Original source remains on screen, with just one extra actual consumer-local
        // region recorded. Do not record an unbounded full-screen GraphicsLayer or bitmap.
        drawContent()
        // A hardware-accelerated host may still be asked to draw a software bitmap
        // (screenshot/print/transition). Never record or invalidate its valid GPU layer
        // during that incapable pass.
        if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated) return@drawWithContent
        val plan = capturePlan
        // Modal obscures the dock; keep its last real refracted source, but do not
        // record it each frame while the center modal's source is active.
        if (freeze && plan != null && recordedPlan == plan) return@drawWithContent
        if (!stripMode || stripFailed || plan == null) {
            recordedPlan = null
            return@drawWithContent
        }
        recordedPlan = null
        val rect = plan.rect
        val capture = plan.recorded
        val recorded = runCatching {
            strip.record(size = capture) {
                clipRect(right = capture.width.toFloat(), bottom = capture.height.toFloat()) {
                    scale(capture.width.toFloat() / rect.width, capture.height.toFloat() / rect.height,
                        pivot = Offset.Zero) {
                        translate(left = -rect.left.toFloat(), top = -rect.top.toFloat()) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
            }
        }.isSuccess
        if (recorded) recordedPlan = plan else {
            stripFailed = true
            status("bounded capture failed at ${capture.width}x${capture.height}")
        }
    }

}

@Composable
internal fun rememberLegadoBackdrop(allowBoundedStripCapture: Boolean = false): LegadoBackdrop? =
    rememberLegadoBackdrop(allowBoundedStripCapture, LegadoBackdropRegion.BOTTOM)

@Composable
internal fun rememberLegadoBackdrop(allowBoundedStripCapture: Boolean = false,
    captureRegion: LegadoBackdropRegion): LegadoBackdrop? {
    val view = LocalView.current
    // Composition can start before its Android view is attached. Observe attachment instead
    // of snapshotting a false isHardwareAccelerated value forever.
    var hardware by remember(view) { mutableStateOf(view.isAttachedToWindow && view.isHardwareAccelerated) }
    DisposableEffect(view) {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { hardware = v.isHardwareAccelerated }
            override fun onViewDetachedFromWindow(v: View) { hardware = false }
        }
        view.addOnAttachStateChangeListener(listener)
        hardware = view.isAttachedToWindow && view.isHardwareAccelerated
        onDispose { view.removeOnAttachStateChangeListener(listener) }
    }
    val enabled = LegadoBackdropPolicy.enabled(Build.VERSION.SDK_INT,
        rememberUiDesignSettings().glass, AppConfig.isEInkMode, hardware)
    if (!enabled) return null
    val layer = rememberLayerBackdrop()
    val strip = rememberGraphicsLayer()
    return remember(layer, strip, allowBoundedStripCapture, captureRegion) {
        LegadoBackdrop(layer, strip, allowBoundedStripCapture, captureRegion)
    }
}

/** Source must be a distinct real sibling of the effect. Never register a parent containing it. */
internal fun Modifier.legadoBackdropSource(backdrop: LegadoBackdrop?): Modifier = legadoBackdropSource(backdrop, false)

internal fun Modifier.legadoBackdropSource(backdrop: LegadoBackdrop?, freeze: Boolean): Modifier =
    if (backdrop == null) this else composed {
        val maxHeight = with(LocalDensity.current) { 280.dp.roundToPx() }
        val margin = with(LocalDensity.current) { 24.dp.roundToPx() }
        DisposableEffect(backdrop) { onDispose { backdrop.clearSource() } }
        val source = Modifier.onSizeChanged {
            if (backdrop.sourceSize != it) {
                backdrop.recordedPlan = null
                // A failed recorder is not retried every draw; only a new source composition resets it.
            }
            backdrop.sourceSize = it
            // Explicit player/modal source always uses consumer-local recording, even
            // in a short split-screen, so freeze never secretly becomes full-source record.
            backdrop.directMode = !backdrop.allowBoundedStripCapture && LegadoBackdropPolicy.direct(it.width, it.height, maxHeight)
            backdrop.stripMode = !backdrop.directMode && backdrop.allowBoundedStripCapture && it.width > 0 && it.height > 0
            if (!backdrop.stripMode) backdrop.recordedPlan = null
        }.onGloballyPositioned {
            backdrop.sourceCoordinates = it
            backdrop.marginPx = margin
            backdrop.updateCapturePlan()
        }
        this.then(source).then(when {
            backdrop.directMode -> backdrop.directSource()
            backdrop.stripMode -> backdrop.stripSource(freeze)
            else -> Modifier
        })
    }

/** Attached to the actual foreground parent so pressed or dragged child controls update the
 * official Kyant light direction. Final-pass observation never consumes the child's events. */
@Composable
internal fun Modifier.legadoBackdropInteraction(backdrop: LegadoBackdrop?): Modifier {
    if (backdrop == null) return this
    val reduced = reducedChromeMotion()
    if (reduced || Build.VERSION.SDK_INT < 33) {
        LaunchedEffect(backdrop) { backdrop.lightDirection = 45f }
        return this
    }
    return pointerInput(backdrop) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val active = event.changes.firstOrNull { it.pressed }
                    val target = if (active == null) 45f else
                        (atan2(active.position.y - size.height / 2f, active.position.x - size.width / 2f) * 180 / PI).toFloat()
                    backdrop.lightDirection = LegadoBackdropPolicy.nearestAngle(backdrop.lightDirection, target)
                }
            }
        } finally {
            backdrop.lightDirection = 45f
        }
    }
}

/** Separate empty material layer from foreground controls. If Android asks an otherwise
 * hardware-capable View for a software Canvas snapshot, skip the whole Kyant chain and paint
 * the ordinary native background for that single draw only. A real hardware frame resumes
 * the live material immediately; no preference/global capability changes. */
private val UnknownBackdropBounds = listOf(Color.Black, Color.White)

@Composable
internal fun LegadoBackdropLayer(
    modifier: Modifier, backdrop: LegadoBackdrop?, shape: Shape, containerColor: Color,
    foregrounds: List<Color>, controlForegrounds: List<Color> = emptyList(),
    lensEnabled: Boolean = true, tintAlpha: Float = .44f
) = LegadoBackdropLayer(modifier, backdrop, shape, containerColor, foregrounds, controlForegrounds,
    lensEnabled, tintAlpha, sourceBackgrounds = UnknownBackdropBounds)

/** Known-source overload: caller must supply opaque conservative RGB envelope corners for
 * all actual composited source pixels. Unknown or malformed samples use black/white bounds. */
@Composable
internal fun LegadoBackdropLayer(
    modifier: Modifier, backdrop: LegadoBackdrop?, shape: Shape, containerColor: Color,
    foregrounds: List<Color>, controlForegrounds: List<Color> = emptyList(),
    lensEnabled: Boolean = true, tintAlpha: Float = .44f, sourceBackgrounds: List<Color>
) {
    val opaque = containerColor.copy(alpha = 1f)
    Box(modifier.drawWithContent {
        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) drawContent()
        else {
            backdrop?.renderedThisPass = false // diagnostic for this draw only; retain valid recorded source.
            drawOutline(shape.createOutline(size, layoutDirection, this), opaque)
        }
    }.legadoBackdropMaterial(backdrop, shape, containerColor, foregrounds, lensEnabled,
        tintAlpha, controlForegrounds, sourceBackgrounds))
}

private class BackdropDrawPass {
    var hardware by mutableStateOf(true)
}

/** Actual Kyant effect. Unavailable/unpositioned source paints an opaque native surface. */
@Composable
internal fun Modifier.legadoBackdropMaterial(backdrop: LegadoBackdrop?, shape: Shape,
    containerColor: Color, foregrounds: List<Color> = emptyList(), lensEnabled: Boolean = true,
    tintAlpha: Float = .44f): Modifier = legadoBackdropMaterial(backdrop, shape, containerColor,
        foregrounds, lensEnabled, tintAlpha, controlForegrounds = emptyList())

/** Text/values must remain 4.5:1; independently exposed non-text control geometry 3:1. */
@Composable
internal fun Modifier.legadoBackdropMaterial(backdrop: LegadoBackdrop?, shape: Shape,
    containerColor: Color, foregrounds: List<Color> = emptyList(), lensEnabled: Boolean = true,
    tintAlpha: Float = .44f, controlForegrounds: List<Color>): Modifier = legadoBackdropMaterial(
        backdrop, shape, containerColor, foregrounds, lensEnabled, tintAlpha, controlForegrounds, UnknownBackdropBounds)

@Composable
internal fun Modifier.legadoBackdropMaterial(backdrop: LegadoBackdrop?, shape: Shape,
    containerColor: Color, foregrounds: List<Color> = emptyList(), lensEnabled: Boolean = true,
    tintAlpha: Float = .44f, controlForegrounds: List<Color>, sourceBackgrounds: List<Color>): Modifier {
    val opaque = containerColor.copy(alpha = 1f)
    if (backdrop == null || (!backdrop.directMode && !backdrop.stripMode))
        return background(opaque, shape)
    // Per-surface controls are independent from bottom navigation preferences.
    // All real foregrounds rendered directly on this surface must remain AA.
    val tint = safeBackdropTint(opaque, foregrounds, tintAlpha, controlForegrounds, sourceBackgrounds)
    if (tint == null) {
        SideEffect { backdrop.status("foreground contrast requires solid material") }
        return background(opaque, shape)
    }
    val pass = remember(backdrop) { BackdropDrawPass() }
    val reduced = reducedChromeMotion()
    val animatedAngle by animateFloatAsState(if (reduced) 45f else backdrop.lightDirection,
        animationSpec = if (reduced) snap() else tween(180), label = "glassDirection")
    val geometry = this.onGloballyPositioned {
        backdrop.consumerCoordinates = it
        backdrop.updateCapturePlan()
    }.drawWithContent {
        // Check the actual drawing canvas, not just View.isHardwareAccelerated.
        // This per-pass guard also protects Android software snapshots of hardware Views.
        val next = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (pass.hardware != next) pass.hardware = next
        drawContent()
    }
    return geometry.drawBackdrop(backdrop = backdrop, shape = { shape },
        effects = {
            if (pass.hardware) {
                blur(13.dp.toPx())
                if (Build.VERSION.SDK_INT >= 33 && lensEnabled &&
                    (shape is RoundedCornerShape || shape is AbsoluteRoundedCornerShape)) {
                    lens(14.dp.toPx(), 22.dp.toPx(), depthEffect = true, chromaticAberration = true)
                }
            }
        }, highlight = {
            if (pass.hardware) Highlight(width = 1.2.dp, blurRadius = .7.dp,
                alpha = .9f, style = HighlightStyle.Default(color = Color.White.copy(alpha = .76f), angle = animatedAngle)) else null
        }, shadow = null,
        onDrawBehind = { backdrop.renderedThisPass = false },
        onDrawBackdrop = { drawSource -> if (pass.hardware) drawSource() },
        onDrawSurface = { drawRect(if (pass.hardware && backdrop.renderedThisPass) tint else opaque) })
}

/** Actual caller foregrounds, not a hypothetical best black/white. */
internal fun safeBackdropTint(containerColor: Color, foregrounds: List<Color>,
    requestedAlpha: Float): Color? = safeBackdropTint(containerColor, foregrounds, requestedAlpha, emptyList())

internal fun safeBackdropTint(containerColor: Color, foregrounds: List<Color>,
    requestedAlpha: Float, controlForegrounds: List<Color>): Color? = safeBackdropTint(containerColor,
        foregrounds, requestedAlpha, controlForegrounds, UnknownBackdropBounds)

internal fun safeBackdropTint(containerColor: Color, foregrounds: List<Color>,
    requestedAlpha: Float, controlForegrounds: List<Color>, sourceBackgrounds: List<Color>): Color? {
    if ((foregrounds.isEmpty() && controlForegrounds.isEmpty()) || !requestedAlpha.isFinite()) return null
    val validBounds = sourceBackgrounds.isNotEmpty() && sourceBackgrounds.size <= 8 && sourceBackgrounds.all {
        it.alpha == 1f && it.red.isFinite() && it.green.isFinite() && it.blue.isFinite()
    }
    val bounds = if (validBounds) sourceBackgrounds else UnknownBackdropBounds
    // Begin at user/material opacity and only increase for real foreground contrast.
    // Former 72% minimum hid the very backdrop a person chose to see.
    val initial = (requestedAlpha.coerceIn(.25f, .90f) * 255).toInt().coerceIn(64, 229)
    val opaque = containerColor.copy(alpha = 1f)
    return (initial..229).firstNotNullOfOrNull { alpha ->
        val color = opaque.copy(alpha = alpha / 255f)
        // Componentwise opaque RGB corners bound luminance monotonically. Use worst
        // foreground/background extrema together, not just per-corner pairing: dark/light
        // polarities cannot switch at an untested interior source color.
        val visible = bounds.map { color.compositeOver(it) }
        val bgMin = visible.minOf { it.luminance() }
        val bgMax = visible.maxOf { it.luminance() }
        fun worstContrast(foreground: Color): Float {
            val rendered = visible.map { foreground.compositeOver(it).luminance() }
            val fgMin = rendered.min()
            val fgMax = rendered.max()
            return maxOf((bgMin + .05f) / (fgMax + .05f), (fgMin + .05f) / (bgMax + .05f))
        }
        val contrastSafe = foregrounds.all { worstContrast(it) >= 4.5f } &&
            controlForegrounds.all { worstContrast(it) >= 3f }
        color.takeIf { contrastSafe }
    }
}
