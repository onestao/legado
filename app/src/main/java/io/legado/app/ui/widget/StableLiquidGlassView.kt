package io.legado.app.ui.widget

import android.content.Context
import android.graphics.Outline
import android.graphics.Canvas
import android.graphics.RenderNode
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.qmdeve.liquidglass.Config
import com.qmdeve.liquidglass.LiquidGlass
import io.legado.app.BuildConfig
import io.legado.app.utils.dpToPx

/**
 * Stable wrapper for com.qmdeve.liquidglass.LiquidGlass.
 *
 * The library's LiquidGlassView posts parameter updates that dereference an
 * internal glass field later. If the view detaches before that runnable runs,
 * the field becomes null and the app can crash or keep a stale bound state.
 */
/** Opt-in producer hardware damage generation, read on the UI thread only. */
internal interface GlassContentRevisionSource {
    /** Null unless this is the real attached hardware producer. */
    val glassContentRevision: Long?
    fun <T> withGlassProxyRecord(block: () -> T): T
    fun addUnobservedDrawListener(listener: Runnable)
    fun removeUnobservedDrawListener(listener: Runnable)
}

/** Debug-only snapshots; no per-frame log, content or object identities. */
internal data class NativeGlassCaptureDiagnostics(
    val producerRevision: Long?,
    val recordedRevision: Long?,
    val dirtyWithoutRevision: Long,
    val changedDuringRecord: Long,
    val unobservedRefreshes: Long,
    val readerRecordTiming: ReaderNativeRecordTiming? = null
)

/** Debug-only actual successful CPU recording durations, never driver/GPU timing. */
internal data class ReaderNativeRecordTiming(
    val firstStartedNs: Long, val firstDurationNs: Long,
    val admittedStartedNs: Long, val admittedDurationNs: Long, val successfulCaptures: Int,
    val firstMaskMode: String? = null, val firstMaskExtentPx: Float? = null,
    val admittedMaskMode: String? = null, val admittedMaskExtentPx: Float? = null
)

internal interface StableGlassRenderer {
    val view: View
    val isReady: Boolean get() = true
    val captureCount: Int get() = 0
    val capturePixels: Int get() = 0
    val captureDiagnostics: NativeGlassCaptureDiagnostics? get() = null
    /** Opening-only exact draw lease, fail closed for ordinary renderers. */
    fun hasCurrentReaderOpeningRecording(expectedSource: ViewGroup): Boolean = false
    fun init(source: ViewGroup)
    fun updateParameters()
    fun configureCapture(intervalMs: Long, pixelBudget: Int) = Unit
    /** G0 opt-in cache reader: never captures or retains the renderer's layer. */
    fun drawCachedRawBackdrop(canvas: Canvas, consumer: View, windowX: Float, windowY: Float,
        sampleWidth: Int, sampleHeight: Int): Boolean = false
    fun onReadyChanged(listener: ((Boolean) -> Unit)?) = Unit
    fun release() = Unit
}

/**
 * Real, attached, consumer-sized target for the existing LiquidGlass library.
 * Core 1.0.3 calls target.draw() directly into a RenderNode sized to target.width/
 * height. The invisible proxy participates in ordinary layout but is not drawn
 * by its parent, so there is no second visible copy or fake window position.
 * Only the actual library-driven draw records the real, clipped sibling source.
 */
// Existing callers remain at the historic 600k admission. Reader menu only
// can partition one existing UiGlassBlurStrength budget over both regions.
private const val DEFAULT_NATIVE_CAPTURE_CAP = 600_000
private const val READER_MENU_CAPTURE_CAP = 1_600_000

private class BoundedNativeGlassSource(
    context: Context,
    private val lens: View
) : FrameLayout(context) {
    private var source: ViewGroup? = null
    private val layer = RenderNode("LegadoBoundedNativeSource")
    private val sourcePosition = IntArray(2)
    private val proxyPosition = IntArray(2)
    private val lensPosition = IntArray(2)
    // Read only by the G0 DrawScope; no observer/ticker is installed for ordinary hosts.
    private var rawRevision: MutableIntState? = null
    private val rawPosition = IntArray(2)
    private val rawSourcePosition = IntArray(2)
    private var lastRect: Rect? = null
    private var lastCaptureMs = 0L
    private var intervalMs = 67L
    private var pixelBudget = DEFAULT_NATIVE_CAPTURE_CAP
    private var pending = false
    private var refreshRequested = false
    private var ownReadyRefreshUntil = 0L
    private var lastSourceDirty = false
    private var recordedRevision: Long? = null
    private var dirtyWithoutRevision = 0L
    private var changedDuringRecord = 0L
    private var unobservedRefreshes = 0L
    private var observedProducer: GlassContentRevisionSource? = null
    private var unobservedFramePending = false
    private val refreshUnobservedFrame = Runnable {
        unobservedFramePending = false
        if (isAttachedToWindow && lens.isAttachedToWindow && source === observedProducer) {
            if (BuildConfig.DEBUG) unobservedRefreshes++
            // Only the consumer gets one additional frame. The existing
            // pre-draw/interval policy still owns actual raw recording.
            lens.invalidate()
        }
    }
    private val unobservedDrawListener = Runnable {
        if (!unobservedFramePending && isAttachedToWindow && lens.isAttachedToWindow) {
            unobservedFramePending = true
            postOnAnimation(refreshUnobservedFrame)
        }
    }
    val captureDiagnostics: NativeGlassCaptureDiagnostics? get() = if (BuildConfig.DEBUG)
        NativeGlassCaptureDiagnostics((source as? GlassContentRevisionSource)?.glassContentRevision,
            recordedRevision, dirtyWithoutRevision, changedDuringRecord, unobservedRefreshes) else null
    private var ready = false
    private var failedRect: Rect? = null
    var onReady: ((Boolean) -> Unit)? = null
    val isReady: Boolean get() = ready
    var captureCount = 0
        private set
    var capturePixels = 0
        private set

    private val trailingRefresh = Runnable {
        pending = false
        if (isAttachedToWindow && source?.isAttachedToWindow == true) {
            refreshRequested = true
            // A single trailing update captures the final scrolling frame.
            // No callback schedules itself after a successful recording.
            lens.invalidate()
        }
    }

    init {
        visibility = View.INVISIBLE
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bindSource(value: ViewGroup) {
        if (source === value) return
        release()
        source = value
        observeProducer()
    }

    private fun observeProducer() {
        val producer = (source as? GlassContentRevisionSource)?.takeIf {
            it.glassContentRevision != null && isAttachedToWindow
        }
        if (producer === observedProducer) return
        stopObservingProducer()
        observedProducer = producer
        producer?.addUnobservedDrawListener(unobservedDrawListener)
    }

    private fun stopObservingProducer() {
        observedProducer?.removeUnobservedDrawListener(unobservedDrawListener)
        observedProducer = null
        removeCallbacks(refreshUnobservedFrame)
        unobservedFramePending = false
    }

    fun configureCapture(interval: Long, budget: Int) {
        val nextInterval = interval.coerceIn(50L, 200L)
        val nextBudget = budget.coerceIn(1, READER_MENU_CAPTURE_CAP)
        if (nextInterval == intervalMs && nextBudget == pixelBudget) return
        intervalMs = nextInterval
        pixelBudget = nextBudget
        failedRect = null
        refreshRequested = true
        if (capturePixels > pixelBudget) clearCapture()
    }

    private fun setReady(value: Boolean) {
        if (ready == value) return
        ready = value
        // Suppress the one pre-draw caused by our own readiness notification,
        // not future explicit source invalidations.
        if (value) ownReadyRefreshUntil = SystemClock.uptimeMillis() + 32L
        // Deliver once after the actual capture draw, outside Android's draw stack.
        post { if (ready == value && isAttachedToWindow) onReady?.invoke(value) }
    }

    private fun cancelTrailing() {
        if (pending) removeCallbacks(trailingRefresh)
        pending = false
    }

    private fun clearCapture() {
        cancelTrailing()
        val hadLayer = layer.hasDisplayList()
        if (hadLayer) {
            layer.discardDisplayList()
            rawRevision?.let { it.intValue++ }
        }
        setReady(false)
        lastRect = null
        capturePixels = 0
        refreshRequested = false
        ownReadyRefreshUntil = 0L
        lastSourceDirty = false
        recordedRevision = null
    }

    private fun sourceIsDirty(content: ViewGroup): Boolean {
        // Hardware ViewGroup invalidation is normally propagated to the root.
        // Inspect only a bounded direct-child prefix as a fallback; never walk
        // the whole page tree or treat a lens-only pre-draw as content change.
        if (content.isDirty) return true
        for (i in 0 until minOf(8, content.childCount)) {
            if (content.getChildAt(i).isDirty) return true
        }
        return false
    }

    fun release() {
        stopObservingProducer()
        clearCapture()
        source = null
        failedRect = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observeProducer()
    }

    override fun onDetachedFromWindow() {
        stopObservingProducer()
        clearCapture()
        super.onDetachedFromWindow()
    }

    /**
     * Draw only a covered subrectangle from the existing unprocessed GPU display list.
     * The caller is responsible for an identity-scale window coordinate transform.
     * No source.draw(), allocation, invalidation, or RenderNode escape.
     */
    fun drawCachedRawBackdrop(canvas: Canvas, consumer: View, windowX: Float, windowY: Float,
        sampleWidth: Int, sampleHeight: Int): Boolean {
        // Compose observes this generation in the caller's draw pass, not composition.
        (rawRevision ?: mutableIntStateOf(0).also { rawRevision = it }).intValue
        val content = source ?: return false
        val captured = lastRect ?: return false
        if (!ready || !layer.hasDisplayList() || !canvas.isHardwareAccelerated ||
            !isAttachedToWindow || !consumer.isAttachedToWindow || !consumer.isHardwareAccelerated ||
            !consumer.isShown || !lens.isShown || !content.isAttachedToWindow || !content.isShown ||
            consumer.windowToken != windowToken || content.windowToken != windowToken ||
            !windowX.isFinite() || !windowY.isFinite() || sampleWidth <= 0 || sampleHeight <= 0 ||
            sampleWidth.toLong() * sampleHeight > 120_000L) return false
        getLocationInWindow(rawPosition)
        content.getLocationInWindow(rawSourcePosition)
        // Never sample stale geometry, even if a renderer refresh is still pending.
        if (rawPosition[0] - rawSourcePosition[0] != captured.left ||
            rawPosition[1] - rawSourcePosition[1] != captured.top ||
            width != captured.width() || height != captured.height()) return false
        val localX = windowX - rawPosition[0]
        val localY = windowY - rawPosition[1]
        if (localX < 0f || localY < 0f || localX + sampleWidth > width ||
            localY + sampleHeight > height) return false
        val save = canvas.save()
        try {
            canvas.clipRect(0f, 0f, sampleWidth.toFloat(), sampleHeight.toFloat())
            canvas.translate(-localX, -localY)
            canvas.drawRenderNode(layer)
        } finally {
            canvas.restoreToCount(save)
        }
        return true
    }

    /** Library calls this directly (even when INVISIBLE). Normal hierarchy
     * intentionally does not draw this proxy. No source content enters onDraw
     * from the consumer/lens itself. */
    override fun draw(canvas: Canvas) {
        val content = source ?: return
        if (!canvas.isHardwareAccelerated || !isAttachedToWindow || !content.isAttachedToWindow ||
            !content.isShown || !lens.isShown || windowToken != content.windowToken ||
            width <= 0 || height <= 0 || width.toLong() * height > pixelBudget) {
            if (ready) clearCapture()
            return
        }
        var ancestor: android.view.ViewParent? = parent
        while (ancestor != null) {
            if (ancestor === content) { clearCapture(); return }
            ancestor = ancestor.parent
        }
        getLocationInWindow(proxyPosition)
        lens.getLocationInWindow(lensPosition)
        content.getLocationInWindow(sourcePosition)
        val x = proxyPosition[0] - sourcePosition[0]
        val y = proxyPosition[1] - sourcePosition[1]
        // This is a genuinely attached matching region, not a fake coordinate
        // offset or sampling from content outside the real source bounds.
        if (!proxyPosition.contentEquals(lensPosition) || width != lens.width || height != lens.height ||
            x < 0 || y < 0 || x.toLong() + width > content.width || y.toLong() + height > content.height) {
            if (ready) clearCapture()
            return
        }
        val rect = Rect(x, y, x + width, y + height)
        if (failedRect == rect) return
        val geometryChanged = lastRect != rect
        val now = SystemClock.uptimeMillis()
        val remaining = intervalMs - (now - lastCaptureMs)
        val producer = content as? GlassContentRevisionSource
        val revision = producer?.glassContentRevision
        if (revision != null && producer !== observedProducer) observeProducer()
        val realSourceChange = if (revision != null) {
            // The main content producer has a genuine hardware damage event.
            // A persistent Android isDirty level is not another source frame.
            // Consumer redraws (including our own observed rawRevision) do
            // not increment this sibling's generation.
            val changed = revision != recordedRevision
            if (BuildConfig.DEBUG && !changed && sourceIsDirty(content)) dirtyWithoutRevision++
            changed
        } else {
            // Preserve generic host behavior and the original readiness guard.
            val dirty = sourceIsDirty(content)
            val ownReadyRefresh = now <= ownReadyRefreshUntil && ownReadyRefreshUntil != 0L
            ownReadyRefreshUntil = 0L
            val changed = dirty && (!ownReadyRefresh || !lastSourceDirty)
            lastSourceDirty = dirty
            changed
        }
        val needsRecord = !ready || geometryChanged || refreshRequested || realSourceChange
        if (needsRecord && (!ready || geometryChanged || refreshRequested || remaining <= 0)) {
            cancelTrailing()
            refreshRequested = false
            // Native GPU offscreen storage is bounded to *consumer* dimensions.
            // View.draw may still traverse page draw commands on CPU; clipping
            // and throttling reduce work but do not claim full-page CPU traversal is zero.
            val success = runCatching {
                layer.setPosition(0, 0, width, height)
                val recording = layer.beginRecording(width, height)
                try {
                    val saved = recording.save()
                    recording.clipRect(0, 0, width, height)
                    recording.translate(-x.toFloat(), -y.toFloat())
                    if (revision != null && producer != null) {
                        producer.withGlassProxyRecord { content.draw(recording) }
                    } else {
                        content.draw(recording)
                    }
                    recording.restoreToCount(saved)
                } finally {
                    layer.endRecording()
                }
            }.isSuccess
            if (!success) {
                failedRect = Rect(rect)
                clearCapture()
                Log.d("LegadoBackdrop", "native bounded source record failed ${width}x${height}")
                return
            }
            // Capture only the generation observed before recording. Damage
            // raised while drawing must remain eligible for a later capture.
            recordedRevision = revision
            if (BuildConfig.DEBUG && revision != null && producer?.glassContentRevision != revision)
                changedDuringRecord++
            lastRect = Rect(rect)
            lastCaptureMs = now
            captureCount++
            capturePixels = width * height
            rawRevision?.let { it.intValue++ }
            if (!ready || geometryChanged) Log.d("LegadoBackdrop",
                "native source local ${width}x${height} of ${content.width}x${content.height}; intervalMs=$intervalMs")
            setReady(true)
        } else if (needsRecord && !pending) {
            pending = true
            postDelayed(trailingRefresh, remaining.coerceAtLeast(1L))
        }
        if (ready && layer.hasDisplayList()) canvas.drawRenderNode(layer)
    }
}

private class NativeStableGlassRenderer(context: Context, config: Config) : StableGlassRenderer {
    private val native = LiquidGlass(context, config)
    private val proxy = BoundedNativeGlassSource(context, native)
    private val container = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
        addView(proxy, FrameLayout.LayoutParams(-1, -1))
        addView(native, FrameLayout.LayoutParams(-1, -1))
    }
    override val view: View get() = container
    override val isReady get() = proxy.isReady
    override val captureCount get() = proxy.captureCount
    override val capturePixels get() = proxy.capturePixels
    override val captureDiagnostics get() = proxy.captureDiagnostics
    override fun init(source: ViewGroup) {
        proxy.bindSource(source)
        // Preserve the *actual* library lens/blur shader, but its own target's
        // render node is now consumer-sized instead of the entire content page.
        native.init(proxy)
    }
    override fun drawCachedRawBackdrop(canvas: Canvas, consumer: View, windowX: Float,
        windowY: Float, sampleWidth: Int, sampleHeight: Int): Boolean =
        proxy.drawCachedRawBackdrop(canvas, consumer, windowX, windowY, sampleWidth, sampleHeight)
    override fun updateParameters() = native.updateParameters()
    override fun configureCapture(intervalMs: Long, pixelBudget: Int) =
        proxy.configureCapture(intervalMs, pixelBudget)
    override fun onReadyChanged(listener: ((Boolean) -> Unit)?) { proxy.onReady = listener }
    override fun release() {
        proxy.onReady = null
        proxy.release()
    }
}

class StableLiquidGlassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var sampleSource: ViewGroup? = null
    private var boundSource: ViewGroup? = null
    private var glass: StableGlassRenderer? = null
    // Internal seam for validating host attach/visibility/frame scheduling without a GPU.
    // Production always uses the existing native LiquidGlass renderer.
    internal var rendererFactory: (Context, Config) -> StableGlassRenderer =
        { ctx, cfg -> NativeStableGlassRenderer(ctx, cfg) }
    internal var hardwareAvailable: (View) -> Boolean = { it.isHardwareAccelerated }
    private var config: Config? = null
    private var configScheduled = false
    private var failedForSource = false
    private var creating = false
    private var hostWindowVisible = true
    private var hostForeground = true
    private var owner: LifecycleOwner? = null
    private val lifecycleObserver = LifecycleEventObserver { source, _ ->
        hostForeground = source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (!hostForeground) {
            stopObservingSource()
            removeGlass()
        } else if (sampleSource != null) {
            failedForSource = false
            observeSource()
            ensureGlass()
        }
    }
    private var captureIntervalMs = 67L
    private var capturePixelBudget = DEFAULT_NATIVE_CAPTURE_CAP
    private var readerPillStrengthCap=0
    private var readerMenuAllocation = false
    private var readerAdaptiveCapture = false
    // DEBUG reader-only one-shot plain child. Never holds a source or RenderNode
    // until the exact positive allocation invokes the ordinary renderer factory.
    private var readerPassivePreparationAllowed = false
    private var readerPassiveSlotForTest: String? = null
    private var preparedReaderSurface: ReaderMenuPassiveSurface? = null
    private var reportedReady = false
    private var observedSource: ViewGroup? = null
    private var sourceObserver: ViewTreeObserver? = null
    internal val observingSourceLayout: Boolean get() = sourceObserver?.isAlive == true
    // Visibility/layout events only, not an additional pre-draw capture. A sibling may
    // become GONE while the host is still shown; the native listener must be detached.
    private val sourceLayoutChanged = ViewTreeObserver.OnGlobalLayoutListener {
        val source = sampleSource
        if (source != null && observedSource === source) {
            if (validSource(source)) ensureGlass() else if (glass != null) removeGlass()
        }
    }
    private val sourceAttachment = object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            if (v === sampleSource) {
                failedForSource = false
                startSourceLayoutObserver(v)
                ensureGlass()
            }
        }
        override fun onViewDetachedFromWindow(v: View) {
            if (v === sampleSource) {
                stopSourceLayoutObserver()
                removeGlass()
            }
        }
    }
    private val configureFrame = Runnable {
        configScheduled = false
        applyConfigNow()
    }
    var onGlassReadyChanged: ((Boolean) -> Unit)? = null
    /** Actual renderer notification, distinct from synchronous wrapper/update reads. */
    internal var onReaderNativeReadyNotificationForTest: ((Boolean) -> Unit)? = null
    val glassReady: Boolean get() = glass?.isReady == true && boundSource === sampleSource
    internal val nativeCaptureCount: Int get() = glass?.captureCount ?: 0
    internal val nativeCapturePixels: Int get() = glass?.capturePixels ?: 0
    internal val nativeCaptureDiagnostics: NativeGlassCaptureDiagnostics? get() = glass?.captureDiagnostics
    internal fun hasCurrentReaderOpeningRecording(expectedSource: ViewGroup): Boolean =
        glassReady && sampleSource === expectedSource && boundSource === expectedSource &&
            glass?.hasCurrentReaderOpeningRecording(expectedSource) == true

    internal fun drawCachedRawBackdrop(canvas: Canvas, consumer: View, windowX: Float,
        windowY: Float, sampleWidth: Int, sampleHeight: Int): Boolean =
        glass?.drawCachedRawBackdrop(canvas, consumer, windowX, windowY, sampleWidth, sampleHeight) == true

    fun setCapturePolicy(intervalMs: Long, pixelBudget: Int) {
        readerMenuAllocation = false
        readerAdaptiveCapture = false
        revokeReaderPassivePreparation()
        configureCapturePolicy(intervalMs, pixelBudget, DEFAULT_NATIVE_CAPTURE_CAP)
    }

    /** Reader-local replacement of the generic proxy/observer path. The real
     * optical shader still uses the same Config and app MIT AGSL. */
    internal fun enableReaderRoutePillRenderer(route:ReaderLocalMaterialHost,region:ReaderRouteMaterialRegion) {
        check(sampleSource==null&&glass==null)
        readerMenuAllocation=true
        readerAdaptiveCapture=true
        rendererFactory={ctx,cfg->ReaderRoutePillRenderer(ctx,this,cfg,route,region){readerPillStrengthCap}}
    }

    internal fun setReaderRoutePillCapturePolicy(intervalMs:Long,strengthCap:Int) {
        val changed=readerPillStrengthCap!=strengthCap
        readerPillStrengthCap=strengthCap
        readerMenuAllocation=true
        readerAdaptiveCapture=true
        configureCapturePolicy(intervalMs,strengthCap,DEFAULT_NATIVE_CAPTURE_CAP)
        if(changed)glass?.configureCapture(captureIntervalMs,capturePixelBudget)
    }

    /** Only the reading-menu controller may allocate from its shared measured
     * two-region budget. Other hosts keep the original 600k cap exactly. */
    internal fun setReaderMenuCapturePolicy(intervalMs: Long, allocatedPixels: Int) {
        readerMenuAllocation = true
        configureCapturePolicy(intervalMs, allocatedPixels, READER_MENU_CAPTURE_CAP)
    }

    /** Reader menu opt-in only. Renderer records bounded reduced-resolution
     * nodes, not a consumer-sized third-party texture. The generic path and
     * legacy controller seam remain unchanged. */
    internal fun enableReaderMenuAdaptiveRenderer(edgeFromTop: Boolean,
        prepareUnboundChildForTest: Boolean = false,
        directionalMotion: ReaderMenuDirectionalMotion? = null) {
        check(sampleSource == null && glass == null && preparedReaderSurface == null)
        check(ReaderMenuDirectionalMotion.rendererBindingAllowed(BuildConfig.DEBUG,
            directionalMotion != null,
            directionalMotion?.let { it.regularRecovery && it.sharedLiveSource != null } == true,
            prepareUnboundChildForTest, ReaderMenuMaskedStrongEffectExperiment.enabled))
        readerAdaptiveCapture = true
        if (BuildConfig.DEBUG && prepareUnboundChildForTest) {
            readerPassivePreparationAllowed = true
            readerPassiveSlotForTest = if (edgeFromTop) "BOTTOM" else "TOP"
            val child = ReaderMenuPassiveSurface(context)
            preparedReaderSurface = child
            addView(child, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            Log.d("LegadoReaderMenuGlass", "passiveChildExperiment=PREPARED slot=$readerPassiveSlotForTest")
        }
        rendererFactory = { ctx, _ ->
            ReaderMenuRenderNodeRenderer(ctx, this, edgeFromTop, exactPreparedReaderSurface()) { blurRadius }
                .also { if (directionalMotion != null) it.useDirectionalMotion(directionalMotion) }
        }
    }

    private fun exactPreparedReaderSurface(): ReaderMenuPassiveSurface? =
        preparedReaderSurface?.takeIf {
            BuildConfig.DEBUG && readerPassivePreparationAllowed && readerMenuAllocation &&
                capturePixelBudget >= 4 && readerAdaptiveCapture && sampleSource != null && glass == null &&
                it.parent === this && isAttachedToWindow && it.isAttachedToWindow &&
                isShown && it.isShown && isLaidOut && it.isLaidOut &&
                !isLayoutRequested && !it.isLayoutRequested && windowToken == it.windowToken &&
                width > 0 && height > 0 && it.measuredWidth == width && it.measuredHeight == height &&
                it.left == 0 && it.top == 0 && it.right == width && it.bottom == height
        }

    internal fun revokeReaderPassivePreparation() {
        readerPassivePreparationAllowed = false
        val child = preparedReaderSurface ?: return
        preparedReaderSurface = null
        if (child.parent === this) removeView(child)
        if (BuildConfig.DEBUG) Log.d("LegadoReaderMenuGlass", "passiveChildExperiment=DISCARDED slot=$readerPassiveSlotForTest")
    }

    private fun fitsReaderMenuAllocation(w: Int = width, h: Int = height): Boolean =
        !readerMenuAllocation || (w > 0 && h > 0 &&
            (readerAdaptiveCapture || w.toLong() * h <= capturePixelBudget))

    private fun configureCapturePolicy(intervalMs: Long, pixelBudget: Int, limit: Int) {
        val nextInterval = intervalMs.coerceIn(50L, 200L)
        val nextBudget = pixelBudget.coerceIn(1, limit)
        val changed = nextInterval != captureIntervalMs || nextBudget != capturePixelBudget
        captureIntervalMs = nextInterval
        capturePixelBudget = nextBudget
        if (!fitsReaderMenuAllocation()) {
            // Reject oversize geometry before the native library can allocate a
            // render target. Source stays observed, so a valid resize can rebind.
            removeGlass()
            return
        }
        if (changed) glass?.configureCapture(nextInterval, nextBudget)
        if (readerMenuAllocation && sampleSource != null) ensureGlass()
    }

    /** Debug reason for the scoped menu admission; no content or continuous logs. */
    internal fun readerMenuCaptureStatus(): String {
        val source = sampleSource ?: return "NO_SOURCE_OR_NOT_ADMITTED"
        if (!readerMenuAllocation) return "NOT_READER_MENU"
        if (width > 0 && height > 0 && !fitsReaderMenuAllocation()) return "OVER_BUDGET"
        if (android.os.Build.VERSION.SDK_INT < 33 || !hardwareAvailable(this) || !hardwareAvailable(source))
            return "UNSUPPORTED_OR_SOFTWARE"
        if (!isAttachedToWindow || !isShown || !hostWindowVisible || !hostForeground ||
            !source.isAttachedToWindow || !source.isShown || windowToken != source.windowToken)
            return "LIFECYCLE_OR_WINDOW"
        if (width <= 0 || height <= 0 || source.width <= 0 || source.height <= 0)
            return "GEOMETRY_UNPLACED"
        var ancestor = parent
        while (ancestor != null) {
            if (ancestor === source) return "GEOMETRY_RECURSIVE_SOURCE"
            ancestor = ancestor.parent
        }
        val lens = IntArray(2)
        val producer = IntArray(2)
        getLocationInWindow(lens)
        source.getLocationInWindow(producer)
        val x = lens[0] - producer[0]
        val y = lens[1] - producer[1]
        if (x < 0 || y < 0 || x.toLong() + width > source.width || y.toLong() + height > source.height)
            return "GEOMETRY_OUTSIDE_SOURCE"
        if (failedForSource) return "RENDERER_FAILED"
        return if (glassReady) "READY" else "NOT_READY"
    }

    private fun reportReady() {
        val value = glassReady
        if (reportedReady == value) return
        reportedReady = value
        onGlassReadyChanged?.invoke(value)
    }

    private var cornerRadius = 40f.dpToPx()
    private var refractionHeight = 20f.dpToPx()
    private var refractionOffset = 70f.dpToPx()
    private var tintAlpha = 0f
    private var tintColorRed = 1f
    private var tintColorGreen = 1f
    private var tintColorBlue = 1f
    private var blurRadius = 0.01f
    private var dispersion = 0.5f
    private var pixelSafePill = false
    private val roundedOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        applyRoundedOutline()
    }

    fun bind(source: ViewGroup?) {
        // Controller deliberately unbinds all slots before applying a new
        // plan. Retain only the never-bound, ownerless first-layout child
        // through the initial zero plan / null -> exact positive bind.
        val preservePrepared = readerPassivePreparationAllowed &&
            preparedReaderSurface != null && sampleSource == null && glass == null
        if (sampleSource !== source) {
            stopObservingSource()
            removeGlass(preservePreparedReaderSurface = preservePrepared && source != null)
            sampleSource = source
            failedForSource = false
            observeSource()
        }
        if (source == null) {
            if (!preservePrepared) removeGlass()
            return
        }
        ensureGlass()
    }

    fun setCornerRadius(value: Float) {
        val next = value.coerceIn(0f, (height.takeIf { it > 0 } ?: Int.MAX_VALUE).toFloat() / 2f)
        if (cornerRadius == next) return
        cornerRadius = next
        applyRoundedOutline()
        applyConfig()
    }

    fun setRefractionHeight(value: Float) {
        val next = value.coerceIn(12f.dpToPx(), 50f.dpToPx())
        if (refractionHeight == next) return
        refractionHeight = next
        applyConfig()
    }

    fun setRefractionOffset(value: Float) {
        val next = value.coerceIn(20f.dpToPx(), 120f.dpToPx())
        if (refractionOffset == next) return
        refractionOffset = next
        applyConfig()
    }

    fun setTintColorRed(value: Float) {
        val next = value
        if (tintColorRed == next) return
        tintColorRed = next
        applyConfig()
    }

    fun setTintColorGreen(value: Float) {
        val next = value
        if (tintColorGreen == next) return
        tintColorGreen = next
        applyConfig()
    }

    fun setTintColorBlue(value: Float) {
        val next = value
        if (tintColorBlue == next) return
        tintColorBlue = next
        applyConfig()
    }

    fun setTintAlpha(value: Float) {
        val next = value
        if (tintAlpha == next) return
        tintAlpha = next
        applyConfig()
    }

    fun setDispersion(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (dispersion == next) return
        dispersion = next
        applyConfig()
    }

    fun setBlurRadius(value: Float) {
        val next = value.coerceIn(0.01f, 96f)
        if (blurRadius == next) return
        blurRadius = next
        applyConfig()
    }

    fun setPixelSafePillEnabled(enabled: Boolean) {
        if (pixelSafePill == enabled) return
        pixelSafePill = enabled
        applyConfig()
        invalidate()
    }

    fun setDraggableEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    fun setElasticEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    fun setTouchEffectEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hostWindowVisible = windowVisibility == View.VISIBLE
        owner = findViewTreeLifecycleOwner()
        hostForeground = owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true
        owner?.lifecycle?.addObserver(lifecycleObserver)
        failedForSource = false
        observeSource()
        ensureGlass()
    }

    override fun onDetachedFromWindow() {
        owner?.lifecycle?.removeObserver(lifecycleObserver)
        owner = null
        hostForeground = false
        stopObservingSource()
        removeGlass()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) {
            stopObservingSource()
            if (glass != null || preparedReaderSurface != null) removeGlass()
        } else if (sampleSource != null) {
            if (changedView === this && visibility == View.VISIBLE) failedForSource = false
            observeSource()
            ensureGlass()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        hostWindowVisible = visibility == View.VISIBLE
        if (!hostWindowVisible) {
            stopObservingSource()
            if (glass != null || preparedReaderSurface != null) removeGlass()
        } else if (sampleSource != null) {
            failedForSource = false
            observeSource()
            ensureGlass()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyRoundedOutline()
        if (w != oldw || h != oldh) {
            if (!fitsReaderMenuAllocation(w, h)) removeGlass()
            else applyConfig()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        layoutAdaptiveReaderChild()
    }

    /** AndroidView can add a renderer after Compose has measured this host.
     * FrameLayout then has a real host size but a zero-measured late child.
     * Give this passive MATCH_PARENT reader child its true laid-out host size
     * during mount/layout, not a fictitious renderer target. No idle work. */
    private fun layoutAdaptiveReaderChild() {
        if (!readerAdaptiveCapture || width <= 0 || height <= 0) return
        val child = glass?.view ?: return
        if (child.parent !== this) return
        if (child.measuredWidth != width || child.measuredHeight != height) {
            child.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        }
        if (child.left != 0 || child.top != 0 || child.right != width || child.bottom != height) {
            child.layout(0, 0, width, height)
        }
    }

    private fun applyRoundedOutline() {
        if (cornerRadius <= 0f) {
            outlineProvider = null
            clipToOutline = false
            return
        }
        outlineProvider = roundedOutlineProvider
        clipToOutline = true
        invalidateOutline()
    }

    private fun observeSource() {
        val source = sampleSource ?: return
        if (!isAttachedToWindow || !isShown || !hostWindowVisible || !hostForeground ||
            windowVisibility != View.VISIBLE || observedSource === source) return
        observedSource = source
        source.addOnAttachStateChangeListener(sourceAttachment)
        if (source.isAttachedToWindow) startSourceLayoutObserver(source)
    }

    private fun startSourceLayoutObserver(source: View) {
        val observer = source.viewTreeObserver
        if (sourceObserver === observer || !observer.isAlive) return
        stopSourceLayoutObserver()
        observer.addOnGlobalLayoutListener(sourceLayoutChanged)
        sourceObserver = observer
    }

    private fun stopSourceLayoutObserver() {
        sourceObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(sourceLayoutChanged)
        sourceObserver = null
    }

    private fun stopObservingSource() {
        stopSourceLayoutObserver()
        observedSource?.removeOnAttachStateChangeListener(sourceAttachment)
        observedSource = null
    }

    private fun validSource(source: ViewGroup): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33 || !isAttachedToWindow ||
            !source.isAttachedToWindow || !source.isShown || !isShown || !hostWindowVisible || !hostForeground ||
            source.alpha <= 0f || windowVisibility != View.VISIBLE || source.windowVisibility != View.VISIBLE ||
            windowToken != source.windowToken || source.width <= 0 || source.height <= 0 ||
            !hardwareAvailable(this) || !hardwareAvailable(source)) return false
        // A source containing this effect would recursively record itself.
        var ancestor = parent
        while (ancestor != null) {
            if (ancestor === source) return false
            ancestor = ancestor.parent
        }
        return source !== this
    }

    private fun ensureGlass() {
        val source = sampleSource ?: return
        if (!fitsReaderMenuAllocation()) {
            if (glass != null) removeGlass()
            return
        }
        if (creating) return
        if (failedForSource || !validSource(source) || width <= 0 || height <= 0) {
            revokeReaderPassivePreparation()
            return
        }
        if (glass != null && boundSource === source) {
            val current = glass
            val passive = current?.view as? ReaderMenuPassiveSurface
            if (passive != null && current is ReaderMenuRenderNodeRenderer &&
                (passive.parent !== this || !passive.isAttachedToWindow || !passive.ownedBy(current))) {
                // An independently detached/reparented experimental child is
                // unreusable. Remove it and take the original late-child path.
                removeGlass()
                if (sampleSource !== source || !validSource(source) ||
                    width <= 0 || height <= 0) return
            } else {
                layoutAdaptiveReaderChild()
                return
            }
        }
        creating = true
        val created = runCatching {
            val nextConfig = createConfig()
            val nextGlass = rendererFactory(context, nextConfig)
            config = nextConfig
            glass = nextGlass
            val reusedPrepared = preparedReaderSurface === nextGlass.view
            if (reusedPrepared) {
                // Ownership transfers exactly once before any callback/effect.
                preparedReaderSurface = null
                readerPassivePreparationAllowed = false
            } else revokeReaderPassivePreparation()
            nextGlass.configureCapture(captureIntervalMs, capturePixelBudget)
            nextGlass.onReadyChanged { actualReady ->
                if (glass === nextGlass && boundSource === sampleSource) {
                    if (BuildConfig.DEBUG) onReaderNativeReadyNotificationForTest?.invoke(actualReady)
                    reportReady()
                }
            }
            if (!reusedPrepared) {
                addView(nextGlass.view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                layoutAdaptiveReaderChild()
            }
            nextGlass.init(source)
            boundSource = source
            if (reusedPrepared && BuildConfig.DEBUG)
                Log.d("LegadoReaderMenuGlass", "passiveChildExperiment=REUSED slot=$readerPassiveSlotForTest")
        }.isSuccess
        creating = false
        if (!created) {
            failedForSource = true
            removeGlass()
        } else {
            reportReady()
            invalidate()
        }
    }

    /** Config.updateParameters() in the real core1.0.3 library records the source immediately.
     * Coalesce a batch of setters into one animation-frame update, and skip unchanged values.
     * Its own attached pre-draw listener still refreshes the actual moving backdrop. */
    private fun applyConfig() {
        val source = sampleSource ?: return
        if (!validSource(source) || failedForSource) return
        if (glass == null) {
            ensureGlass()
            return
        }
        if (!configScheduled) {
            configScheduled = true
            postOnAnimation(configureFrame)
        }
    }

    private fun applyConfigNow() {
        val source = sampleSource ?: return
        if (!validSource(source) || glass == null || failedForSource) return
        val updated = runCatching {
            config?.configure(overrides())
            glass?.updateParameters()
            invalidate()
        }.isSuccess
        if (!updated) {
            // Repeated shader init/record failures must not create a permanent retry loop.
            failedForSource = true
            removeGlass()
        }
    }

    private fun removeGlass(preservePreparedReaderSurface: Boolean = false) {
        removeCallbacks(configureFrame)
        configScheduled = false
        val child = glass
        glass = null
        config = null
        boundSource = null
        child?.let {
            val passive = it.view as? ReaderMenuPassiveSurface
            if (passive != null && it is ReaderMenuRenderNodeRenderer) {
                // Independent cleanup: a failed native release cannot preserve
                // a transferred delegate or leave its child attached.
                passive.detach(it)
                runCatching { it.onReadyChanged(null) }
                runCatching { it.release() }
                if (passive.parent === this) removeView(passive)
            } else runCatching { it.onReadyChanged(null); it.release(); removeView(it.view) }
        }
        if (!preservePreparedReaderSurface) revokeReaderPassivePreparation()
        reportReady()
    }

    private fun createConfig(): Config {
        return Config().apply {
            configure(overrides())
        }
    }

    private fun overrides(): Config.Overrides {
        val width = width.coerceAtLeast(1)
        val height = height.coerceAtLeast(1)
        val shaderCornerRadius = effectiveShaderCornerRadius(width, height)
        val shaderRefractionHeight = effectiveRefractionHeight(width, height)
        return Config.Overrides()
            .noFilter()
            .contrast(0f)
            .whitePoint(0f)
            .chromaMultiplier(1f)
            .blurRadius(blurRadius)
            .cornerRadius(shaderCornerRadius)
            .refractionHeight(shaderRefractionHeight)
            .refractionOffset(-refractionOffset)
            .tintAlpha(tintAlpha)
            .tintColorRed(tintColorRed)
            .tintColorGreen(tintColorGreen)
            .tintColorBlue(tintColorBlue)
            .dispersion(dispersion)
            .size(width, height)
    }

    private fun effectiveShaderCornerRadius(width: Int, height: Int): Float {
        val maxRadius = height / 2f
        return cornerRadius.coerceIn(0f, maxRadius)
    }

    private fun effectiveRefractionHeight(width: Int, height: Int): Float {
        if (!pixelSafePill || width <= height * 2) {
            return refractionHeight
        }
        val maxSafeHeight = height * 0.42f
        return refractionHeight.coerceAtMost(maxSafeHeight.coerceAtLeast(1f))
    }
}
