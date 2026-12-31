package io.legado.app.ui.widget.compose

import android.os.Build
import android.os.SystemClock
import android.app.ActivityManager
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import io.legado.app.BuildConfig
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.rememberUiGlassBlurStrength
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.safeReaderGlassTint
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

    fun captureBudget(strength: UiGlassBlurStrength, lowRam: Boolean): Int =
        if (lowRam) minOf(strength.capturePixels, 600_000) else strength.capturePixels

    // The top material-only blend uses an explicitly bounded local saveLayer.
    // Charge its whole pixel rectangle before the source capture plan, even
    // though rounded corners clip some pixels. Keep the same hard 100k and
    // 1/4 per-consumer caps. At high DPI or with several live consumers, shrink
    // the actual leading band rather than dropping the entire transition.
    fun leadingFeatherPixels(width: Int, height: Int, bandPx: Int, budget: Int): Int {
        if (width <= 0 || height <= 0 || bandPx <= 0 || budget <= 0) return 0
        val maxCharge = minOf(100_000, budget / 4)
        val admittedBand = minOf(height, bandPx, maxCharge / width)
        // By construction this multiplication is <= maxCharge <= 100k.
        return width * admittedBand
    }

    fun captureInterval(strength: UiGlassBlurStrength, lowRam: Boolean): Long =
        if (lowRam) maxOf(100L, strength.intervalMs) else strength.intervalMs

    fun direct(width: Int, height: Int, maxHeight: Int, maxPixels: Int = MAX_CAPTURE_PIXELS): Boolean =
        width > 0 && height > 0 && height <= maxHeight &&
            width.toLong() * height <= maxPixels

    fun stripHeight(width: Int, height: Int, maxHeight: Int): Int =
        if (width <= 0 || height <= 0 || maxHeight <= 0) 0
        else min(min(height, maxHeight), MAX_CAPTURE_PIXELS / width).coerceAtLeast(0)

    data class CapturePlan(val rect: IntRect, val recorded: IntSize)

    fun stripChargeExceeds(size: IntSize, feather: Int, budget: Int): Boolean =
        size.width < 0 || size.height < 0 || feather < 0 || budget < 0 ||
            size.width.toLong() * size.height + feather > budget

    fun usableSharedPlan(recorded: CapturePlan, requested: CapturePlan?, feather: Int, budget: Int,
        allocationPending: Boolean, allowGrowth: Boolean, currentRevision: Boolean): Boolean {
        if (requested == null || feather < 0 || budget <= 0 ||
            recorded.recorded.width <= 0 || recorded.recorded.height <= 0 ||
            stripChargeExceeds(recorded.recorded,feather,budget)) return false
        if (recorded == requested) return !allocationPending || currentRevision
        // Only a budget growth may retain the exact same currently recorded
        // source rectangle at its prior resolution until the in-place upgrade.
        return allocationPending && allowGrowth && currentRevision && recorded.rect == requested.rect &&
            recorded.recorded.width <= requested.recorded.width && recorded.recorded.height <= requested.recorded.height
    }

    // Use the actual consumer bounds, not a guessed full-width strip. Include a blur margin;
    // for high-density/large modals capture a lower-resolution *real* region instead of silently
    // falling back opaque. The renderer scales it back to original coordinates before blur.
    fun plan(source: IntSize, offset: Offset, consumer: IntSize, padding: Int,
        maxPixels: Int = MAX_CAPTURE_PIXELS): CapturePlan? {
        val budget = maxPixels.coerceAtMost(MAX_CAPTURE_PIXELS)
        if (budget <= 0 || source.width <= 0 || source.height <= 0 || consumer.width <= 0 || consumer.height <= 0 ||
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
        val ratio = minOf(1.0, sqrt(budget / area), 2048.0 / rect.width, 2048.0 / rect.height)
        val recorded = IntSize((rect.width * ratio).toInt().coerceAtLeast(1), (rect.height * ratio).toInt().coerceAtLeast(1))
        if (recorded.width.toLong() * recorded.height > budget) return null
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
    private val captureRegion: LegadoBackdropRegion,
    val strength: UiGlassBlurStrength,
    private val lowRam: Boolean,
    private val host: View,
    budgetDivisor: Int = 1,
    private val leadingFeatherBandPx: Int = 0,
    private val stableSharedBudget: Boolean = false
) : Backdrop {
    // All consumers of one real base share one conservative aggregate bound.
    private var allocationDivisor = budgetDivisor.coerceAtLeast(1)
    var capturePixelBudget = LegadoBackdropPolicy.captureBudget(strength, lowRam) / allocationDivisor
        private set
    // Main-thread composition applies quotas before source or consumer draws.
    private var allocationPending = false
    private var allowCurrentGrowthPlan = false
    private var allocationRevision by mutableIntStateOf(0)
    private var discardAttempted = false

    internal fun updateSharedBudget(divisor: Int) {
        val nextDivisor = divisor.coerceAtLeast(1)
        if (allocationDivisor == nextDivisor) return
        val oldBudget = capturePixelBudget
        allocationDivisor = nextDivisor
        capturePixelBudget = LegadoBackdropPolicy.captureBudget(strength, lowRam) / nextDivisor
        allocationPending = true
        discardAttempted = false
        allocationRevision++ // source draw invalidation even when the crop plan is unchanged
        allowCurrentGrowthPlan = capturePixelBudget > oldBudget
        updateCapturePlan()
        // Never expose an old over-budget recording on shrink.
        if (recordedPlan?.let { !usableStripPlan(it) } == true) recordedPlan = null
        consumerRevision++
    }

    private fun usableStripPlan(plan: LegadoBackdropPolicy.CapturePlan): Boolean =
        strip.size == plan.recorded && LegadoBackdropPolicy.usableSharedPlan(plan, capturePlan, leadingFeatherReservedPixels,
            capturePixelBudget, allocationPending, allowCurrentGrowthPlan,
            !allocationPending || (!sourceDynamic && capturedRevision == sourceRevision))

    // An unsuccessful in-place shrink can leave an old native layer's logical
    // size allocated. Do not allocate newly admitted siblings on top of it.
    internal fun hasOverchargedStrip(): Boolean = stableSharedBudget &&
        LegadoBackdropPolicy.stripChargeExceeds(strip.size,leadingFeatherReservedPixels,capturePixelBudget)

    internal fun discardInvalidOverchargedStrip(source: ContentDrawScope) = with(source) {
        if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated || !hasOverchargedStrip() ||
            discardAttempted || recordedPlan?.let(::usableStripPlan) == true) return@with
        discardAttempted = true
        recordedPlan = null
        consumerRevision++
        // One bounded in-place retirement attempt only. Never advertise this
        // empty record as optical content; ordinary fallback remains active.
        if (!runCatching { strip.record(size = IntSize(1,1)) {} }.isSuccess)
            status("old overcharged strip retirement failed")
    }

    internal fun hasFreshRecordedSource(): Boolean = hasRecordedSource() &&
        (directMode || (capturedRevision == sourceRevision &&
            (!sourceDynamic || SystemClock.uptimeMillis() - lastCaptureMs <= intervalMs)))
    internal var leadingFeatherReservedPixels = 0
        private set
    internal var leadingFeatherDrawnPixels = 0
        private set
    private val leadingFeatherPaint = Paint()
    private val intervalMs = LegadoBackdropPolicy.captureInterval(strength, lowRam)
    // Only drawing scopes read these revisions. Geometry and content changes do
    // NOT recompose the entire page. A consumer-only refresh never dirties the
    // source; an unchanged static source is not recorded again.
    private var sourceRevision by mutableIntStateOf(0)
    private var consumerRevision by mutableIntStateOf(0)
    private var capturedRevision = -1
    private var sourceKey: Any? = null
    private var sourceConfigured = false
    private var sourceDynamic = false
    private var sourceFrozen = false
    private var lastCaptureMs = 0L
    private var pendingRefresh = false
    internal var captureCount = 0
        private set
    private var debugLastCaptureReason = "none"
    internal fun isCurrentStaticCaptureForTest(): Boolean = capturePlan != null &&
        recordedPlan == capturePlan && capturedRevision == sourceRevision &&
        !sourceDynamic && !pendingRefresh
    // Numeric state only: no cover, content key, pixel or user data.
    internal fun captureStateForTest(): String =
        "source=$sourceRevision captured=$capturedRevision planCurrent=${recordedPlan == capturePlan} " +
            "dynamic=$sourceDynamic frozen=$sourceFrozen deferred=$pendingRefresh last=$debugLastCaptureReason"
    internal var consumerDrawCount = 0
        private set
    private val deferredCapture = Runnable {
        pendingRefresh = false
        if (host.isAttachedToWindow && !sourceFrozen && sourceCoordinates?.isAttached == true)
            sourceRevision++
    }
    private fun cancelDeferredCapture() {
        if (pendingRefresh) host.removeCallbacks(deferredCapture)
        pendingRefresh = false
    }
    private fun deferCapture(delayMs: Long) {
        if (pendingRefresh || !host.isAttachedToWindow) return
        pendingRefresh = true
        host.postDelayed(deferredCapture, delayMs.coerceAtLeast(1))
    }
    internal fun configureSource(key: Any?, dynamic: Boolean, frozen: Boolean) {
        val changed = !sourceConfigured || key != sourceKey ||
            dynamic != sourceDynamic || sourceFrozen && !frozen
        sourceConfigured = true
        sourceKey = key
        sourceDynamic = dynamic
        sourceFrozen = frozen
        if (frozen) cancelDeferredCapture()
        if (changed) {
            stripFailed = false
            sourceRevision++
        }
    }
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
    /** Draw-stage readiness also gates the separate Kyant rim. A blank or
     * unavailable capture is an ordinary surface, not a decorative fake glass edge. */
    internal fun hasRecordedSource(): Boolean {
        val revision = consumerRevision
        if (revision < 0) return false
        return if (directMode) sourceCoordinates?.isAttached == true &&
            direct.graphicsLayer.size == sourceSize && sourceSize != IntSize.Zero
        else stripMode && sourceCoordinates?.isAttached == true &&
            recordedPlan?.let(::usableStripPlan) == true
    }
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
        // Read this state during the real Kyant draw pass (not composition).
        // A first or updated capture invalidates the consumer even if it already
        // drew an opaque fallback before the source was available.
        val revision = consumerRevision
        consumerDrawCount++
        renderedThisPass = false
        val source = sourceCoordinates?.takeIf { it.isAttached }
            ?: run { status("source not attached; revision=$revision"); return }
        val consumer = coordinates?.takeIf { it.isAttached }
            ?: run { status("consumer not attached; revision=$revision"); return }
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
            if (stableSharedBudget && !usableStripPlan(plan)) return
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

    // A subreader only reads the existing canonical recording. Its local geometry
    // must not replace consumerCoordinates or request a new plan/capture.
    private val rawReader: RawBackdropReader by lazy(LazyThreadSafetyMode.NONE) {
        object : RawBackdropReader() {
            override fun sample(scope: DrawScope, density: Density, coordinates: LayoutCoordinates): Boolean {
                // Observe precisely the same generation as the canonical consumer.
                val revision = consumerRevision
                if (revision < 0 || !host.isAttachedToWindow || !host.isHardwareAccelerated ||
                    !host.isShown) return false
                val source = sourceCoordinates?.takeIf { it.isAttached } ?: return false
                if (!distinctSource(source, coordinates) ||
                    RawBackdropReader.root(source) !== RawBackdropReader.root(coordinates) ||
                    RawBackdropReader.unitWindowOrigin(source) == null) return false
                val offset = runCatching { source.localPositionOf(coordinates) }.getOrNull() ?: return false
                val dst = coordinates.size
                if (directMode && direct.graphicsLayer.size == sourceSize &&
                    sourceSize != IntSize.Zero && LegadoBackdropPolicy.covers(offset.x, offset.y,
                        dst.width, dst.height, sourceSize.width, 0, sourceSize.height)) {
                    with(direct) { with(scope) { drawBackdrop(density, coordinates, null) } }
                    return true
                }
                val plan = recordedPlan ?: return false
                if (!stripMode || !usableStripPlan(plan)) return false
                val rect = plan.rect
                if (!LegadoBackdropPolicy.covers(offset.x - rect.left, offset.y, dst.width, dst.height,
                        rect.width, rect.top, rect.height)) return false
                with(scope) {
                    clipRect(0f, 0f, dst.width.toFloat(), dst.height.toFloat()) {
                        translate(left = rect.left - offset.x, top = rect.top - offset.y) {
                            scale(rect.width.toFloat() / plan.recorded.width,
                                rect.height.toFloat() / plan.recorded.height, pivot = Offset.Zero) {
                                drawLayer(strip)
                            }
                        }
                    }
                }
                return true
            }
        }
    }

    internal fun rawSubregionReader(): RawBackdropReader = rawReader

    // This is a second DRAW of the canonical recording, not a second RECORD.
    // The existing full-strength blur is below it. Blend a fading amount of
    // actual source detail over up to the leading 18dp (before the first seek
    // control), leaving controls sharp in their sibling. The temporary
    // saveLayer is strictly restricted to the charged band, never the dock.
    internal fun drawLeadingFeather(scope: DrawScope, shape: Shape, enabled: Boolean) = with(scope) {
        leadingFeatherDrawnPixels = 0
        if (!enabled || leadingFeatherReservedPixels <= 0 || !renderedThisPass ||
            !drawContext.canvas.nativeCanvas.isHardwareAccelerated || !stripMode) return@with
        val consumer = consumerCoordinates?.takeIf { it.isAttached } ?: return@with
        val source = sourceCoordinates?.takeIf { it.isAttached } ?: return@with
        val plan = recordedPlan?.takeIf(::usableStripPlan) ?: return@with
        if (!distinctSource(source, consumer) || RawBackdropReader.root(source) !== RawBackdropReader.root(consumer) ||
            RawBackdropReader.unitWindowOrigin(source) == null || RawBackdropReader.unitWindowOrigin(consumer) == null)
            return@with
        val offset = runCatching { source.localPositionOf(consumer) }.getOrNull() ?: return@with
        val rect = plan.rect
        if (!LegadoBackdropPolicy.covers(offset.x-rect.left,offset.y,consumer.size.width,consumer.size.height,
                rect.width,rect.top,rect.height)) return@with
        if (consumer.size.width <= 0 || consumer.size.height <= 0 ||
            plan.recorded.width.toLong() * plan.recorded.height + leadingFeatherReservedPixels > capturePixelBudget ||
            size.width != consumer.size.width.toFloat() || size.height != consumer.size.height.toFloat()) return@with
        // Reserve and draw the identical admitted rectangular band. A stale
        // reserve after a geometry change must never enlarge the saveLayer.
        val reserve = LegadoBackdropPolicy.leadingFeatherPixels(consumer.size.width,
            consumer.size.height, leadingFeatherBandPx, capturePixelBudget)
        if (reserve != leadingFeatherReservedPixels) return@with
        val band = reserve / consumer.size.width
        if (band <= 0 || consumer.size.width.toLong() * band != reserve.toLong()) return@with
        val outline = shape.createOutline(size, layoutDirection, this) as? Outline.Rounded ?: return@with
        val path = Path().apply { addRoundRect(outline.roundRect) }
        val gradient = Brush.verticalGradient(0f to Color.Black.copy(alpha = .52f),
            .28f to Color.Black.copy(alpha = .34f), .62f to Color.Black.copy(alpha = .10f),
            1f to Color.Transparent, startY = 0f, endY = band.toFloat())
        clipPath(path) {
            clipRect(0f, 0f, size.width, band.toFloat()) {
                val canvas = drawContext.canvas
                canvas.saveLayer(Rect(0f, 0f, size.width, band.toFloat()), leadingFeatherPaint)
                try {
                    // Draw the same canonical strip directly, with the same
                    // verified source/consumer transform. No RawBackdropReader
                    // state/counters are shared with the primary lens diagnostic.
                    translate(left = rect.left-offset.x, top = rect.top-offset.y) {
                        scale(rect.width.toFloat()/plan.recorded.width,rect.height.toFloat()/plan.recorded.height,
                            pivot = Offset.Zero) { drawLayer(strip) }
                    }
                    drawRect(gradient, size = Size(size.width, band.toFloat()), blendMode = BlendMode.DstIn)
                    leadingFeatherDrawnPixels = leadingFeatherReservedPixels
                } finally { canvas.restore() }
            }
        }
    }

    internal fun clearSource() {
        cancelDeferredCapture()
        sourceConfigured = false
        sourceKey = null
        sourceFrozen = false
        sourceDynamic = false
        capturedRevision = -1
        lastCaptureMs = 0L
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
        leadingFeatherReservedPixels = 0
        leadingFeatherDrawnPixels = 0
        allocationPending = false
        allowCurrentGrowthPlan = false
        discardAttempted = false
    }

    internal fun updateCapturePlan() {
        val src = sourceCoordinates?.takeIf { it.isAttached }
        val dst = consumerCoordinates?.takeIf { it.isAttached }
        val offset = if (src != null && dst != null && distinctSource(src, dst))
            runCatching { src.localPositionOf(dst) }.getOrNull() else null
        val reserve = if (src != null && dst != null && offset != null)
            LegadoBackdropPolicy.leadingFeatherPixels(dst.size.width, dst.size.height,
                leadingFeatherBandPx, capturePixelBudget) else 0
        if (reserve != leadingFeatherReservedPixels) {
            leadingFeatherReservedPixels = reserve
            leadingFeatherDrawnPixels = 0
        }
        val next = if (src != null && dst != null && offset != null)
            LegadoBackdropPolicy.plan(src.size, offset, dst.size, marginPx, capturePixelBudget - reserve) else null
        if (capturePlan != next) {
            capturePlan = next
            // Genuine changed layout/target can recover one transient record failure.
            // Identical failed geometry does not retry every frame.
            stripFailed = false
            discardAttempted = false
            if (next == null) {
                if (recordedPlan != null) consumerRevision++
                recordedPlan = null
            }
        }
    }

    internal fun directSource(): Modifier = Modifier.layerBackdrop(direct)
    internal fun stripSource(): Modifier = Modifier.drawWithContent {
        val requestedRevision = requestedStripRevision()
        drawContent()
        refreshPendingSharedPlan()
        recordStrip(this, requestedRevision)
    }

    internal fun requestedStripRevision(): Int {
        // Both revisions are observed by the producer draw, not by composition.
        // Allocation changes do not falsely claim source content has changed.
        allocationRevision
        return sourceRevision
    }

    // Refresh all live plans before the group classifies actual layer charges.
    // No drawing or record; source-thread geometry and newly admitted feather
    // rows are reflected before the first sibling allocation.
    internal fun refreshPendingSharedPlan() {
        if (allocationPending) updateCapturePlan()
    }

    // One actual base can feed multiple independently bounded consumers; the
    // caller draws the base once, then invokes this for each disjoint region.
    internal fun recordStrip(source: ContentDrawScope, requestedRevision: Int) = with(source) {
        if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated) return@with
        val plan = capturePlan
        if (sourceFrozen && plan != null && recordedPlan == plan) return@with
        if (!stripMode || stripFailed || plan == null) {
            if (recordedPlan != null) consumerRevision++
            recordedPlan = null
            return@with
        }
        val geometryChanged = recordedPlan != plan
        val contentChanged = capturedRevision != requestedRevision
        if (!geometryChanged && !contentChanged && !sourceDynamic) {
            allocationPending = false
            allowCurrentGrowthPlan = false
            return@with
        }
        val now = SystemClock.uptimeMillis()
        val remaining = intervalMs - (now - lastCaptureMs)
        if (!geometryChanged && remaining > 0 && !allocationPending) {
            // Dynamic content naturally supplies another actual draw. A discrete
            // cover/cue/page change is guaranteed ONE deferred capture if idle.
            if (contentChanged) deferCapture(remaining)
            return@with
        }
        cancelDeferredCapture()
        val rect = plan.rect
        val capture = plan.recorded
        val recorded = runCatching {
            strip.record(size = capture) {
                clipRect(right = capture.width.toFloat(), bottom = capture.height.toFloat()) {
                    scale(capture.width.toFloat() / rect.width, capture.height.toFloat() / rect.height,
                        pivot = Offset.Zero) {
                        translate(left = -rect.left.toFloat(), top = -rect.top.toFloat()) {
                            source.drawContent()
                        }
                    }
                }
            }
        }.isSuccess
        if (recorded) {
            recordedPlan = plan
            capturedRevision = requestedRevision
            allocationPending = false
            allowCurrentGrowthPlan = false
            lastCaptureMs = now
            captureCount++
            if (BuildConfig.DEBUG) debugLastCaptureReason =
                "geometry=$geometryChanged content=$contentChanged dynamic=$sourceDynamic"
            consumerRevision++
        } else {
            if (recordedPlan != null) consumerRevision++
            recordedPlan = null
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
    captureRegion: LegadoBackdropRegion, strengthOverride: UiGlassBlurStrength? = null,
    budgetDivisor: Int = 1, leadingFeatherDp: Float = 0f,
    stableSharedBudget: Boolean = false): LegadoBackdrop? {
    val view = LocalView.current
    val leadingFeatherBandPx = with(LocalDensity.current) { leadingFeatherDp.dp.roundToPx() }.coerceAtLeast(0)
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val globalStrength = rememberUiGlassBlurStrength()
    val strength = strengthOverride ?: globalStrength
    val lowRam = remember(context) {
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    }
    var hardware by remember(view) { mutableStateOf(view.isAttachedToWindow && view.isHardwareAccelerated) }
    var foreground by remember(owner) {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(view, owner) {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { hardware = v.isHardwareAccelerated }
            override fun onViewDetachedFromWindow(v: View) { hardware = false }
        }
        val lifecycleListener = LifecycleEventObserver { _, _ ->
            foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        view.addOnAttachStateChangeListener(listener)
        owner.lifecycle.addObserver(lifecycleListener)
        hardware = view.isAttachedToWindow && view.isHardwareAccelerated
        foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose {
            view.removeOnAttachStateChangeListener(listener)
            owner.lifecycle.removeObserver(lifecycleListener)
        }
    }
    val permission = rememberUiDesignSettings().glass
    val enabled = LegadoBackdropPolicy.enabled(Build.VERSION.SDK_INT,
        permission, AppConfig.isEInkMode, hardware) && foreground && strength != UiGlassBlurStrength.OFF &&
        (strengthOverride == null || UiDesignPreferences.isGlassHardwareAllowed(context))
    if (!enabled) {
        LaunchedEffect(permission, AppConfig.isEInkMode, hardware, foreground, strength) {
            Log.d("LegadoBackdrop", "disabled sdk=${Build.VERSION.SDK_INT} permission=$permission eInk=${AppConfig.isEInkMode} hardware=$hardware foreground=$foreground strength=$strength")
        }
        return null
    }
    val layer = rememberLayerBackdrop()
    val strip = rememberGraphicsLayer()
    val result = remember(layer, strip, allowBoundedStripCapture, captureRegion, strength, lowRam, view,
        if (stableSharedBudget) 0 else budgetDivisor, leadingFeatherBandPx, stableSharedBudget) {
        LegadoBackdrop(layer, strip, allowBoundedStripCapture, captureRegion, strength, lowRam, view,
            budgetDivisor, leadingFeatherBandPx, stableSharedBudget)
    }
    if (stableSharedBudget) SideEffect { result.updateSharedBudget(budgetDivisor) }
    DisposableEffect(result) { onDispose { result.clearSource() } }
    return result
}

/** Source must be a distinct real sibling of the effect. Never register a parent containing it. */
internal fun Modifier.legadoBackdropSource(backdrop: LegadoBackdrop?): Modifier = legadoBackdropSource(backdrop, false)

internal fun Modifier.legadoBackdropSource(backdrop: LegadoBackdrop?, freeze: Boolean): Modifier =
    legadoBackdropSource(backdrop, freeze, sourceVersion = Unit, animated = false)

/** Source contentVersion is meaningful source state, never a material/consumer revision. */
internal fun Modifier.legadoBackdropSource(backdrop: LegadoBackdrop?, freeze: Boolean = false,
    sourceVersion: Any?, animated: Boolean = false): Modifier =
    if (backdrop == null) this else composed {
        val maxHeight = with(LocalDensity.current) { 280.dp.roundToPx() }
        val margin = with(LocalDensity.current) { (backdrop.strength.blurDp + backdrop.strength.lensDp + 4f).dp.roundToPx() }
        SideEffect { backdrop.configureSource(sourceVersion, animated, freeze) }
        DisposableEffect(backdrop) { onDispose { backdrop.clearSource() } }
        val source = Modifier.onSizeChanged {
            if (backdrop.sourceSize != it) {
                backdrop.recordedPlan = null
                // A failed recorder is not retried every draw; only a new source composition resets it.
            }
            backdrop.sourceSize = it
            // Explicit player/modal source always uses consumer-local recording, even
            // in a short split-screen, so freeze never secretly becomes full-source record.
            backdrop.directMode = !backdrop.allowBoundedStripCapture && LegadoBackdropPolicy.direct(it.width, it.height, maxHeight, backdrop.capturePixelBudget)
            backdrop.stripMode = !backdrop.directMode && backdrop.allowBoundedStripCapture && it.width > 0 && it.height > 0
            if (!backdrop.stripMode) backdrop.recordedPlan = null
        }.onGloballyPositioned {
            backdrop.sourceCoordinates = it
            backdrop.marginPx = margin
            backdrop.updateCapturePlan()
        }
        this.then(source).then(when {
            backdrop.directMode -> backdrop.directSource()
            backdrop.stripMode -> backdrop.stripSource()
            else -> Modifier
        })
    }

/**
 * A shared player base: no chained capture modifiers, no consumer inside the
 * base. Each live handle owns a bounded strip and shares the capture budget.
 * No duplicate full-size layer or bitmap; record only current region when its
 * revision/geometry needs it. The same real source is drawn once per display.
 */
internal fun Modifier.legadoBackdropSources(backdrops: List<LegadoBackdrop>,
    sourceVersion: Any?, animated: Boolean = false): Modifier =
    if (backdrops.isEmpty()) this else composed {
        val margins = with(LocalDensity.current) {
            backdrops.map { (it.strength.blurDp + it.strength.lensDp + 4f).dp.roundToPx() }
        }
        SideEffect { backdrops.forEach { it.configureSource(sourceVersion, animated, false) } }
        // Source-membership disposal is per handle: adding/removing a sibling
        // must not clear the still-attached dock's canonical source.
        backdrops.forEach { backdrop -> key(backdrop) {
            DisposableEffect(backdrop) { onDispose { backdrop.clearSource() } }
        } }
        this.onGloballyPositioned { coordinates ->
            backdrops.forEachIndexed { index, backdrop ->
                if (backdrop.sourceSize != coordinates.size) {
                    backdrop.recordedPlan = null
                    backdrop.sourceSize = coordinates.size
                }
                backdrop.directMode = false
                backdrop.stripMode = backdrop.allowBoundedStripCapture && coordinates.size.width > 0 && coordinates.size.height > 0
                if (!backdrop.stripMode) backdrop.recordedPlan = null
                backdrop.sourceCoordinates = coordinates
                backdrop.marginPx = margins[index]
                backdrop.updateCapturePlan()
            }
        }.drawWithContent {
            val revisions = backdrops.map { it.requestedStripRevision() }
            drawContent()
            // First refresh EVERY pending plan from actual geometry. Feather
            // admission changes the charge even if the old strip size did not.
            backdrops.forEach { it.refreshPendingSharedPlan() }
            // Retire/shrink charged surviving layers before new allocations.
            // Each handle records at most once in this source pass.
            val shrink = backdrops.indices.filter { backdrops[it].hasOverchargedStrip() }
            shrink.forEach {
                backdrops[it].recordStrip(this, revisions[it])
                backdrops[it].discardInvalidOverchargedStrip(this)
            }
            // Re-read actual layer size + current reserve before EACH further
            // admission, not just once: a failed in-place record may leave its
            // old allocation. Never allocate a sibling on top of that charge.
            for (index in backdrops.indices) {
                if (index in shrink) continue
                if (backdrops.any { it.hasOverchargedStrip() }) break
                val backdrop = backdrops[index]
                backdrop.recordStrip(this, revisions[index])
                backdrop.discardInvalidOverchargedStrip(this)
            }
        }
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
    lensEnabled: Boolean = true, tintAlpha: Float = .44f, readerOpacityPercent: Int? = null,
    highlightEnabled: Boolean = true, leadingFeatherEnabled: Boolean = false,
    consumerGeometryManagedExternally: Boolean = false
) = LegadoBackdropLayer(modifier, backdrop, shape, containerColor, foregrounds, controlForegrounds,
    lensEnabled, tintAlpha, sourceBackgrounds = UnknownBackdropBounds, readerOpacityPercent = readerOpacityPercent,
    highlightEnabled = highlightEnabled, leadingFeatherEnabled = leadingFeatherEnabled,
    consumerGeometryManagedExternally = consumerGeometryManagedExternally)

/** Known-source overload: caller must supply opaque conservative RGB envelope corners for
 * all actual composited source pixels. Unknown or malformed samples use black/white bounds. */
@Composable
internal fun LegadoBackdropLayer(
    modifier: Modifier, backdrop: LegadoBackdrop?, shape: Shape, containerColor: Color,
    foregrounds: List<Color>, controlForegrounds: List<Color> = emptyList(),
    lensEnabled: Boolean = true, tintAlpha: Float = .44f, sourceBackgrounds: List<Color>,
    readerOpacityPercent: Int? = null, highlightEnabled: Boolean = true,
    leadingFeatherEnabled: Boolean = false, consumerGeometryManagedExternally: Boolean = false
) {
    val opaque = containerColor.copy(alpha = 1f)
    Box(modifier.drawWithContent {
        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            drawContent()
            if (backdrop != null && (leadingFeatherEnabled || backdrop.leadingFeatherDrawnPixels > 0))
                backdrop.drawLeadingFeather(this, shape, leadingFeatherEnabled)
        } else {
            backdrop?.drawLeadingFeather(this, shape, false)
            backdrop?.renderedThisPass = false // diagnostic for this draw only; retain valid recorded source.
            drawOutline(shape.createOutline(size, layoutDirection, this), opaque)
        }
    }.legadoBackdropMaterial(backdrop, shape, containerColor, foregrounds, lensEnabled,
        tintAlpha, controlForegrounds, sourceBackgrounds, readerOpacityPercent, highlightEnabled,
        consumerGeometryManagedExternally))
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
    tintAlpha: Float = .44f, controlForegrounds: List<Color>, sourceBackgrounds: List<Color>,
    readerOpacityPercent: Int? = null, highlightEnabled: Boolean = true,
    consumerGeometryManagedExternally: Boolean = false): Modifier {
    val opaque = containerColor.copy(alpha = 1f)
    if (backdrop == null || (!backdrop.directMode && !backdrop.stripMode)) {
        SideEffect { backdrop?.renderedThisPass = false }
        return background(opaque, shape)
    }
    // Per-surface controls are independent from bottom navigation preferences.
    // All real foregrounds rendered directly on this surface must remain AA.
    val tint = safeBackdropTint(opaque, foregrounds, tintAlpha, controlForegrounds, sourceBackgrounds, readerOpacityPercent)
    if (tint == null) {
        SideEffect { backdrop.renderedThisPass = false; backdrop.status("foreground contrast requires solid material") }
        return background(opaque, shape)
    }
    val pass = remember(backdrop) { BackdropDrawPass() }
    val reduced = reducedChromeMotion()
    val animatedAngle by animateFloatAsState(if (reduced) 45f else backdrop.lightDirection,
        animationSpec = if (reduced) snap() else tween(180), label = "glassDirection")
    // Default: exactly the existing material owns capture geometry. A home
    // dock may lease one fixed maximum real-layout anchor while its actual
    // rounded effect moves within that recorded rect. Backdrop.drawBackdrop
    // still checks the actual consumer coordinates and recorded coverage.
    val positionOwner = if (consumerGeometryManagedExternally) this else this.onGloballyPositioned {
        backdrop.consumerCoordinates = it
        backdrop.updateCapturePlan()
    }
    val geometry = positionOwner.drawWithContent {
        // Check the actual drawing canvas, not just View.isHardwareAccelerated.
        // This per-pass guard also protects Android software snapshots of hardware Views.
        val next = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (pass.hardware != next) pass.hardware = next
        drawContent()
    }
    return geometry.drawBackdrop(backdrop = backdrop, shape = { shape },
        effects = {
            if (pass.hardware) {
                blur(backdrop.strength.blurDp.dp.toPx())
                if (Build.VERSION.SDK_INT >= 33 && lensEnabled &&
                    (shape is RoundedCornerShape || shape is AbsoluteRoundedCornerShape)) {
                    lens(backdrop.strength.lensDp.dp.toPx(),
                        (backdrop.strength.lensDp * 1.5f).dp.toPx(), depthEffect = true,
                        chromaticAberration = backdrop.strength != UiGlassBlurStrength.LOW)
                }
            }
        }, highlight = {
            if (highlightEnabled && pass.hardware && backdrop.hasRecordedSource()) Highlight(
                width = if (backdrop.strength == UiGlassBlurStrength.HIGH) 1.dp else .75.dp,
                blurRadius = .7.dp, alpha = .72f,
                style = HighlightStyle.Default(color = Color.White.copy(alpha = .60f), angle = animatedAngle)) else null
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
    requestedAlpha: Float, controlForegrounds: List<Color>, sourceBackgrounds: List<Color>,
    readerOpacityPercent: Int? = null): Color? {
    // Reader-only explicit preference. The original solver remains byte-for-byte
    // below for legacy/null and for all unrelated surfaces, including audiobook.
    if (readerOpacityPercent != null) return safeReaderGlassTint(containerColor, readerOpacityPercent,
        foregrounds, controlForegrounds, sourceBackgrounds)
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
