package io.legado.app.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.Paint
import android.util.Log
import io.legado.app.BuildConfig
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

internal object ReaderMenuMaskedStrongEffectExperiment {
    // Never a user preference or release behavior. Only the owned, offline
    // disposable performance instrumentation fixture may opt in.
    @Volatile internal var enabled = false
}
/** Detached from all capture work until a positive exact native host allocation.
 * Ownerless View is ordinary measured MATCH_PARENT glass child, not a renderer.
 * Its only owner is installed at init and removed independently at release. */
internal class ReaderMenuPassiveSurface(context: Context) : View(context) {
    private var owner: ReaderMenuRenderNodeRenderer? = null
    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun install(renderer: ReaderMenuRenderNodeRenderer) {
        check(owner == null)
        owner = renderer
    }
    fun detach(renderer: ReaderMenuRenderNodeRenderer) {
        if (owner === renderer) owner = null
    }
    fun ownedBy(renderer: ReaderMenuRenderNodeRenderer): Boolean = owner === renderer
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        owner?.drawPassiveSurface(canvas)
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner?.attachPassiveSurface()
    }
    override fun onDetachedFromWindow() {
        // A detached experimental surface is never eligible to retain or
        // reacquire the transferred renderer. Fail closed even if release fails.
        val previous = owner
        owner = null
        runCatching { previous?.release() }
        super.onDetachedFromWindow()
    }
}

/** Opt-in reader menu renderer. Record real sibling content once, then blend
 * weak and strong blur on the same bounded reduced-resolution nodes. Four
 * logical pixel planes (raw, weak, strong, mask blend) incl halo are charged;
 * this is not a measurement of hardware driver allocations. */
internal class ReaderMenuRenderNodeRenderer(
    context: Context,
    private val host: View,
    private val edgeFromTop: Boolean,
    private val preparedSurface: ReaderMenuPassiveSurface?,
    private val blurRadius: () -> Float
) : StableGlassRenderer {
    constructor(context: Context, host: View, edgeFromTop: Boolean, blurRadius: () -> Float) :
        this(context, host, edgeFromTop, null, blurRadius)
    private var passiveReleased = false
    private fun ownsSurface(): Boolean = preparedSurface == null ||
        (!passiveReleased && preparedSurface.ownedBy(this))
    private var source: ViewGroup? = null
    private var observed: GlassContentRevisionSource? = null
    private var frameObserver: ViewTreeObserver? = null
    private var lastState: String? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener { captureActual(); if(directional != null) prepareDirectionalBlend(); true }
    private var readyListener: ((Boolean) -> Unit)? = null
    private val raw = RenderNode("ReaderMenuBoundedSource")
    private val weak = RenderNode("ReaderMenuWeakBlur")
    private val strong = RenderNode("ReaderMenuStrongBlur")
    private val node = RenderNode("ReaderMenuGradientBlur")
    private val maskPaint = Paint().apply { blendMode = BlendMode.DST_IN }
    private val planeCount = 4
    private var directional: ReaderMenuDirectionalMotion? = null
    private val directionalSlot = if(edgeFromTop) ReaderMenuDirectionalMotion.Slot.BOTTOM else ReaderMenuDirectionalMotion.Slot.TOP
    private var directionalBlendOffset: Int? = null
    private var urgentDirectionalRefreshUsed=false
    private var directionalEpochDisabled=false
    private val sharedLiveSource get()=directional?.sharedLiveSource
    internal fun useDirectionalMotion(value: ReaderMenuDirectionalMotion?) {
        check(source == null && ReaderMenuDirectionalMotion.rendererBindingAllowed(BuildConfig.DEBUG,
            value != null, value?.let { it.regularRecovery && it.sharedLiveSource != null } == true,
            preparedSurface != null, ReaderMenuMaskedStrongEffectExperiment.enabled))
        directional = value
    }
    private fun currentOffset(): Int = directional?.offset(directionalSlot,host.height) ?: 0
    private fun directionalRecordingCurrent(content: ViewGroup): Boolean {
        if(directionalEpochDisabled)return false
        val offset = currentOffset()
        return hasCurrentReaderOpeningRecording(content) &&
            (kotlin.math.abs(offset) == host.height || directionalBlendOffset == offset)
    }
    private val sourcePos = IntArray(2)
    private val hostPos = IntArray(2)
    private var bounds: Rect? = null
    private var sample: Rect? = null
    private var outputScaleX = 1f
    private var outputScaleY = 1f
    private var interval = 67L
    private var budget = 0
    private var lastMs = 0L
    private var revision: Long? = null
    private var lastBlur = -1f
    private var pending = false
    private var ready = false
    private var failedTarget: Rect? = null
    private var failedGeneration: Long? = null
    private var failureAttempts = 0
    private var captureInProgress = false
    private var captureCharge = 0
    private var captures = 0
    private var firstRecordStartedNs = 0L
    private var firstRecordDurationNs = 0L
    private var lastRecordStartedNs = 0L
    private var lastRecordDurationNs = 0L
    private var firstMaskMode: String? = null
    private var firstMaskExtentPx: Float? = null
    private var lastMaskMode: String? = null
    private var lastMaskExtentPx: Float? = null
    private val wake = Runnable { wakeFrame() }
    private val damage = Runnable { scheduleDamage() }
    private fun wakeFrame() {
        pending = false
        if (!ownsSurface()||directionalEpochDisabled) return
        // A single source-damage/interval wake; actual recording is pre-draw,
        // even while the Compose opaque readiness cover occludes the child.
        host.invalidate()
    }
    private fun scheduleDamage() {
        if (!ownsSurface()||directionalEpochDisabled) return
        // Proxy traversal can trigger synchronous descendant damage. Do not
        // let a capture wake itself; actual source invalidations already
        // schedule their own source frame. A failed geometry gets one retry
        // after a genuinely different producer generation, never an idle loop.
        if (captureInProgress || (failedTarget != null &&
            (failureAttempts >= 2 || sourceRevision() == failedGeneration))) return
        val shared=sharedLiveSource
        if(shared!=null) {
            shared.requestWake(directionalSlot.routeRegion(),this,(interval-(SystemClock.uptimeMillis()-lastMs)).coerceAtLeast(0L))
            return
        }
        if (surface.isAttachedToWindow && !pending) {
            pending = true
            surface.postDelayed(wake, (interval - (SystemClock.uptimeMillis() - lastMs)).coerceAtLeast(0))
        }
    }
    private val surface = preparedSurface ?: object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            drawCached(canvas)
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            resetFailure()
            observe()
            invalidate()
        }
        override fun onDetachedFromWindow() {
            unobserve()
            clear()
            super.onDetachedFromWindow()
        }
    }.apply {
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override val view: View get() = surface
    override val isReady get() = ownsSurface() && ready
    override val captureCount get() = captures
    // Charge all four logical planes incl halo; not measured driver memory.
    override val capturePixels get() = captureCharge
    override val captureDiagnostics get() = NativeGlassCaptureDiagnostics(
        (source as? GlassContentRevisionSource)?.glassContentRevision, revision, 0, 0, 0,
        if (BuildConfig.DEBUG && captures > 0 && lastRecordStartedNs > 0L) ReaderNativeRecordTiming(
            firstRecordStartedNs,firstRecordDurationNs,lastRecordStartedNs,lastRecordDurationNs,captures,
            firstMaskMode,firstMaskExtentPx,lastMaskMode,lastMaskExtentPx) else null)
    /** A readiness bit/revision alone is insufficient: drawCached also rejects
     * a moved target or absent node. Check its exact current placed rectangle,
     * blur, attached hardware/source and actual recorded layer before the
     * withheld parent can release. No re-record, allocation or invalidation. */
    override fun hasCurrentReaderOpeningRecording(expectedSource: ViewGroup): Boolean {
        if (!ownsSurface()||directionalEpochDisabled) return false
        val content = source ?: return false
        val target = bounds ?: return false
        val producer = content as? GlassContentRevisionSource ?: return false
        if (content !== expectedSource || !ready || !node.hasDisplayList() || sample == null ||
            !surface.isAttachedToWindow || !surface.isShown || !host.isAttachedToWindow ||
            !host.isShown || !content.isAttachedToWindow || !content.isShown ||
            !host.isHardwareAccelerated || !content.isHardwareAccelerated ||
            host.windowToken != content.windowToken || surface.windowToken != host.windowToken ||
            host.width <= 0 || host.height <= 0 || surface.width != host.width || surface.height != host.height ||
            producer.glassContentRevision == null || producer.glassContentRevision != revision ||
            lastBlur != blurRadius().coerceIn(.01f,96f) || captureCharge <= 0 || captureCharge > budget || captures <= 0)
            return false
        host.getLocationInWindow(hostPos)
        content.getLocationInWindow(sourcePos)
        val x=hostPos[0]-sourcePos[0]
        val y=hostPos[1]-sourcePos[1]
        // Same exact target rect as drawCached, still inside the producer.
        return x>=0 && y>=0 && x.toLong()+host.width<=content.width && y.toLong()+host.height<=content.height &&
            target.left==x && target.top==y && target.right==x+host.width && target.bottom==y+host.height
    }
    internal fun drawPassiveSurface(canvas: Canvas) = drawCached(canvas)
    internal fun attachPassiveSurface() {
        resetFailure()
        observe()
        surface.invalidate()
    }
    override fun onReadyChanged(listener: ((Boolean) -> Unit)?) { readyListener = listener }
    override fun init(source: ViewGroup) {
        check(!passiveReleased)
        preparedSurface?.install(this)
        this.source = source
        check(directional?.register(directionalSlot,this,{ surface.invalidate(); host.invalidate() },
            { this.source?.let { directionalRecordingCurrent(it) } == true },{ revision },{ recoverDirectionalStatic() },{ abandonDirectionalEpoch() }) != false)
        resetFailure()
        observe()
        surface.invalidate()
    }
    override fun configureCapture(intervalMs: Long, pixelBudget: Int) {
        if (budget == pixelBudget && interval == intervalMs) return
        interval = intervalMs
        budget = pixelBudget
        clear()
        resetFailure()
        surface.invalidate()
    }
    override fun updateParameters() {
        if (lastBlur != blurRadius()) clear()
        resetFailure()
        surface.invalidate()
    }
    override fun release() {
        if (preparedSurface != null) passiveReleased = true
        preparedSurface?.detach(this)
        unobserve()
        clear()
        directional?.unregister(directionalSlot,this)
        source = null
        readyListener = null
    }
    private fun observe() {
        if (!ownsSurface()||directionalEpochDisabled) return
        val content=source ?:return
        val producer = content as? GlassContentRevisionSource ?: return
        if (!surface.isAttachedToWindow) return
        val shared=sharedLiveSource
        if(shared!=null) {
            // One real source/one root preDraw owner. Never silently fall
            // back to independent watchers within this diagnostic epoch.
            val accepted=shared.observe(directionalSlot.routeRegion(),this,content,surface,{expected->
                captureActual(expected)
                if(sourceRevision()==expected)prepareDirectionalBlend()
            },{source?.let{directionalRecordingCurrent(it)}==true},{revision},{scheduleDamage()})
            if(!accepted){state("SHARED_OBSERVE_REJECTED");if(ready)clear()}
            return
        }
        val tree = surface.viewTreeObserver
        if (observed === producer && frameObserver === tree && tree.isAlive) return
        unobserve()
        observed = producer
        producer.addUnobservedDrawListener(damage)
        if (tree.isAlive) { tree.addOnPreDrawListener(preDraw); frameObserver = tree }
        host.invalidate()
    }
    private fun unobserve() {
        sharedLiveSource?.unobserve(directionalSlot.routeRegion(),this)
        observed?.removeUnobservedDrawListener(damage)
        observed = null
        frameObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        frameObserver = null
        surface.removeCallbacks(wake)
        pending = false
    }
    private fun markReady(value: Boolean) {
        if (ready == value) return
        ready = value
        surface.post {
            if (ownsSurface() && ready == value && surface.isAttachedToWindow)
                readyListener?.invoke(value)
        }
    }
    private fun clear() {
        sharedLiveSource?.cancelWake(directionalSlot.routeRegion(),this)
        surface.removeCallbacks(wake)
        pending = false
        listOf(node, strong, weak, raw).forEach {
            it.discardDisplayList()
            it.setRenderEffect(null)
        }
        directionalBlendOffset = null
        maskPaint.shader = null
        bounds = null
        sample = null
        revision = null
        captureCharge = 0
        markReady(false)
    }

    private fun sourceRevision() = (source as? GlassContentRevisionSource)?.glassContentRevision

    private fun resetFailure() {
        failedTarget = null
        failedGeneration = null
        failureAttempts = 0
    }

    private fun recordFailure(target: Rect, generation: Long, retryable: Boolean) {
        clear()
        failedTarget = Rect(target)
        failedGeneration = generation
        failureAttempts = if (retryable) failureAttempts + 1 else 2
    }

    private fun state(value: String) {
        if (lastState == value) return
        lastState = value
        if (BuildConfig.DEBUG) Log.d("LegadoReaderMenuGlass",
            "gradientState=$value edgeFromTop=$edgeFromTop budget=$budget")
    }

    /** A pre-draw observes actual laid-out geometry and source damage even
     * when the child is occluded. It never posts itself or requests a frame
     * at idle. Only a successful fresh recording or one pending damage does. */
    private fun captureActual(expectedGeneration:Long?=null) {
        if (directionalEpochDisabled || !ownsSurface()) return
        val content = source ?: run { state("NO_SOURCE"); return }
        val producer = content as? GlassContentRevisionSource
            ?: run { state("NO_REVISION_SOURCE"); if (ready) clear(); return }
        val generation = producer.glassContentRevision
        if(expectedGeneration!=null&&generation!=expectedGeneration)return
        val blocked = when {
            !surface.isAttachedToWindow || !host.isAttachedToWindow ||
                !content.isAttachedToWindow || !content.isShown || !host.isShown -> "NOT_ATTACHED_OR_VISIBLE"
            !host.isHardwareAccelerated || !content.isHardwareAccelerated -> "SOFTWARE"
            generation == null -> "NO_REVISION"
            host.windowToken != content.windowToken -> "WINDOW"
            surface.width != host.width || surface.height != host.height ||
                host.width <= 0 || host.height <= 0 ->
                    "GEOMETRY child=${surface.width}x${surface.height} host=${host.width}x${host.height}"
            budget < planeCount -> "BUDGET"
            else -> null
        }
        if (blocked != null) { state(blocked); if (ready) clear(); return }
        if (generation == null) return
        var parent = host.parent
        while (parent != null) {
            if (parent === content) { state("RECURSIVE_SOURCE"); if (ready) clear(); return }
            parent = parent.parent
        }
        host.getLocationInWindow(hostPos)
        content.getLocationInWindow(sourcePos)
        val x = hostPos[0] - sourcePos[0]
        val y = hostPos[1] - sourcePos[1]
        if (x < 0 || y < 0 || x.toLong()+host.width>content.width ||
            y.toLong()+host.height>content.height) { state("OUTSIDE_SOURCE"); if (ready) clear(); return }
        val target = Rect(x,y,x+host.width,y+host.height)
        val blur = blurRadius().coerceIn(.01f,96f)
        val changedGeometry = target != bounds || blur != lastBlur
        if (failedTarget != null && failedTarget != target) resetFailure()
        if (failedTarget == target) {
            if (failureAttempts >= 2) { state("FAILED_TARGET_EXHAUSTED"); return }
            if (generation == failedGeneration) { state("FAILED_TARGET_WAIT_REVISION"); return }
            state("RETRY_CHANGED_REVISION")
        }
        if (!ready || changedGeometry || generation != revision) {
            val now = SystemClock.uptimeMillis()
            val urgent=directional?.regularRecovery==true && directional?.motionProofRequired==true && ready &&
                !changedGeometry && generation!=revision && now-lastMs<interval && !urgentDirectionalRefreshUsed
            if (!ready || changedGeometry || now-lastMs>=interval || urgent) {
                if(urgent)urgentDirectionalRefreshUsed=true
                val halo = ceil(3f*blur).toInt()
                val crop = Rect((target.left-halo).coerceAtLeast(0),
                    (target.top-halo).coerceAtLeast(0),
                    (target.right+halo).coerceAtMost(content.width),
                    (target.bottom+halo).coerceAtMost(content.height))
                val scale = min(1.0,sqrt(budget.toDouble()/(planeCount.toDouble()*crop.width()*crop.height())))
                val w = floor(crop.width()*scale).toInt().coerceAtLeast(1)
                val h = floor(crop.height()*scale).toInt().coerceAtLeast(1)
                val charge=planeCount.toLong()*w*h
                if(charge>budget) { state("CHARGE_REJECTED"); recordFailure(target,generation,false); return }
                val sx=w.toFloat()/crop.width()
                val sy=h.toFloat()/crop.height()
                var stage = "RAW"
                var maskMode: String? = null
                var maskExtentPx: Float? = null
                captureInProgress = true
                val recordStartedNs = if (BuildConfig.DEBUG) System.nanoTime() else 0L
                val result=try { runCatching {
                    raw.setPosition(0,0,w,h)
                    val record=raw.beginRecording(w,h)
                    try {
                        record.clipRect(0,0,w,h)
                        record.scale(sx,sy)
                        record.translate(-crop.left.toFloat(),-crop.top.toFloat())
                        producer.withGlassProxyRecord { content.draw(record) }
                    } finally { raw.endRecording() }

                    fun effect(targetNode: RenderNode, factor: Float): RenderEffect {
                        targetNode.setPosition(0,0,w,h)
                        val layer = targetNode.beginRecording(w,h)
                        try { layer.drawRenderNode(raw) } finally { targetNode.endRecording() }
                        return RenderEffect.createBlurEffect(
                            (blur*sx*factor).coerceAtLeast(.01f),
                            (blur*sy*factor).coerceAtLeast(.01f),Shader.TileMode.CLAMP)
                    }
                    stage = "WEAK"
                    weak.setRenderEffect(effect(weak,.26f))
                    stage = "STRONG"
                    val strongBlur = effect(strong,1f)
                    stage = "BLEND"

                    // In reduced-resolution coordinates only. No full-size
                    // View layer, bitmap, repeated source.draw, or animation ticker.
                    val span = min(56f*host.resources.displayMetrics.density, target.height()*.36f)
                    val edge = if(edgeFromTop) (target.top-crop.top)*sy
                        else (target.bottom-crop.top)*sy
                    val extent = (span*sy).coerceAtLeast(1f)
                    val y0 = if(edgeFromTop) edge else edge-extent
                    val y1 = y0+extent
                    val mask = LinearGradient(0f,y0,0f,y1,
                        if(edgeFromTop) 0x00000000 else 0xff000000.toInt(),
                        if(edgeFromTop) 0xff000000.toInt() else 0x00000000,
                        Shader.TileMode.CLAMP)
                    // Same local gradient and blur halo, but mask before
                    // layer upsampling. This changes finite sampling order
                    // and is a diagnostic candidate, not pixel identity.
                    val experiment = BuildConfig.DEBUG && ReaderMenuMaskedStrongEffectExperiment.enabled
                    val fused = if (experiment && extent.isFinite() && extent >= 32f) {
                        runCatching {
                            strong.setRenderEffect(RenderEffect.createBlendModeEffect(strongBlur,
                                RenderEffect.createShaderEffect(mask), BlendMode.DST_IN))
                        }.isSuccess
                    } else false
                    if (experiment) {
                        maskExtentPx = extent
                        maskMode = when {
                            fused -> "FUSED"
                            extent < 32f -> "ORIGINAL_SHORT_SPAN"
                            else -> "ORIGINAL_CREATION_FAILED"
                        }
                    }
                    if (!fused) strong.setRenderEffect(strongBlur)
                    maskPaint.shader = if (fused) null else mask
                    node.setPosition(0,0,w,h)
                    val blend = node.beginRecording(w,h)
                    try {
                        blend.drawRenderNode(weak)
                        if (fused) {
                            // Single strong draw, exact full crop; no split
                            // clip or duplicate filter ROI/cache eviction.
                            val cropClip = blend.save()
                            try {
                                blend.clipRect(0,0,w,h)
                                blend.drawRenderNode(strong)
                            } finally { blend.restoreToCount(cropClip) }
                        } else {
                            val layer = blend.saveLayer(0f,0f,w.toFloat(),h.toFloat(),null)
                            try {
                                blend.drawRenderNode(strong)
                                blend.drawRect(0f,0f,w.toFloat(),h.toFloat(),maskPaint)
                            } finally { blend.restoreToCount(layer) }
                        }
                    } finally { node.endRecording() }
                    if (BuildConfig.DEBUG && changedGeometry) Log.d("LegadoReaderMenuGlass",
                        "gradientNode=${w}x$h planes=$planeCount charge=$charge budget=$budget " +
                            "target=${target.width()}x${target.height()} blur=$blur span=$span edgeFromTop=$edgeFromTop")
                } } finally { captureInProgress = false }
                if(result.isFailure) {
                    state("RECORD_FAILED_$stage ${result.exceptionOrNull()?.javaClass?.simpleName}")
                    recordFailure(target, producer.glassContentRevision ?: generation, true); return
                }
                if(expectedGeneration!=null&&producer.glassContentRevision!=expectedGeneration) {
                    // The overwritten native recording is no longer a current
                    // member of this pair. Do not publish a stale ready bit.
                    state("SHARED_REVISION_CHANGED_DURING_RECORD");clear();return
                }
                sharedLiveSource?.cancelWake(directionalSlot.routeRegion(),this)
                surface.removeCallbacks(wake); pending=false
                resetFailure()
                captureCharge=charge.toInt()
                if (BuildConfig.DEBUG) {
                    lastRecordStartedNs = recordStartedNs
                    lastRecordDurationNs = (System.nanoTime()-recordStartedNs).coerceAtLeast(0L)
                    lastMaskMode = maskMode
                    lastMaskExtentPx = maskExtentPx
                    if (captures == 0) {
                        firstMaskMode = lastMaskMode
                        firstMaskExtentPx = lastMaskExtentPx
                        firstRecordStartedNs = lastRecordStartedNs
                        firstRecordDurationNs = lastRecordDurationNs
                    }
                }
                captures++
                bounds=target
                sample=crop
                outputScaleX=1f/sx
                outputScaleY=1f/sy
                revision=generation
                if(directional != null) directionalBlendOffset = 0
                lastBlur=blur
                lastMs=now
                markReady(true)
                state("READY")
                surface.invalidate()
                // Never explicitly post a new wake because of changes caused
                // during this proxy draw. If source actually invalidated, its
                // normal frame will observe the new generation at pre-draw.
            } else damage.run()
        }
    }

    /** Reblend only the existing reduced-resolution node, using actual moving edge. No content.draw, blur rebuild or fifth plane.
     * Physical display, GPU cost and replay identity still require actual fixture evidence. */
    private fun prepareDirectionalBlend() {
        if (directional == null || directionalEpochDisabled || !ready || !ownsSurface()) return
        val offset = currentOffset()
        if (kotlin.math.abs(offset) == host.height || directionalBlendOffset == offset) return
        val target = bounds ?: return
        val crop = sample ?: return
        if (!node.hasDisplayList() || !weak.hasDisplayList() || !strong.hasDisplayList()) return
        val w = node.width
        val h = node.height
        if (w <= 0 || h <= 0 || crop.height() <= 0 || ReaderMenuMaskedStrongEffectExperiment.enabled) return
        val sy = h.toFloat()/crop.height()
        val span = min(56f*host.resources.displayMetrics.density, target.height()*.36f)
        val edge = (if(edgeFromTop) target.top + offset - crop.top else target.bottom + offset - crop.top)*sy
        val extent = (span*sy).coerceAtLeast(1f)
        val y0 = if(edgeFromTop) edge else edge-extent
        val y1 = y0+extent
        directionalBlendOffset = null
        val done = runCatching {
            maskPaint.shader = LinearGradient(0f,y0,0f,y1,
                if(edgeFromTop) 0x00000000 else 0xff000000.toInt(),
                if(edgeFromTop) 0xff000000.toInt() else 0x00000000,
                Shader.TileMode.CLAMP)
            val blend = node.beginRecording(w,h)
            try {
                blend.drawRenderNode(weak)
                val layer = blend.saveLayer(0f,0f,w.toFloat(),h.toFloat(),null)
                try {
                    blend.drawRenderNode(strong)
                    blend.drawRect(0f,0f,w.toFloat(),h.toFloat(),maskPaint)
                } finally { blend.restoreToCount(layer) }
            } finally { node.endRecording() }
            check(node.hasDisplayList())
        }.isSuccess
        if (done) { directionalBlendOffset = offset; surface.invalidate() }
        else state("DIRECTIONAL_BLEND_FAILED")
    }

    private fun recoverDirectionalStatic():Boolean {
        val content=source ?: return false
        prepareDirectionalBlend()
        if(directionalRecordingCurrent(content))return true
        clear();surface.invalidate();host.invalidate()
        return false
    }
    private fun abandonDirectionalEpoch() {
        if(directionalEpochDisabled)return
        directionalEpochDisabled=true // survives any late callback/configure on this renderer
        runCatching{unobserve()};runCatching{clear()}
        surface.invalidate();host.invalidate()
    }
    private fun drawCached(canvas: Canvas) {
        if (!ownsSurface()||directionalEpochDisabled) return
        if (!canvas.isHardwareAccelerated || !host.isShown) return
        val content = source ?: return
        val crop=sample ?: return
        if (!ready || !node.hasDisplayList() || !content.isShown ||
            host.windowToken != content.windowToken) return
        host.getLocationInWindow(hostPos)
        content.getLocationInWindow(sourcePos)
        val x=hostPos[0]-sourcePos[0]
        val y=hostPos[1]-sourcePos[1]
        val target=Rect(x,y,x+host.width,y+host.height)
        // Never paint a previous location while layout is being re-bound.
        if (bounds != target) return
        val offset=currentOffset()
        if (directional != null && (kotlin.math.abs(offset)==host.height || directionalBlendOffset!=offset ||
                (directional?.motionProofRequired == true && !directionalRecordingCurrent(content)))) return
        val saved=canvas.save()
        try {
            if(directional==null) {
                canvas.clipRect(0,0,host.width,host.height)
                canvas.translate((crop.left-target.left).toFloat(),(crop.top-target.top).toFloat())
            } else {
                canvas.clipRect(0,ReaderMenuDirectionalMotion.visibleLocalTop(host.height,offset),host.width,
                    ReaderMenuDirectionalMotion.visibleLocalBottom(host.height,offset))
                canvas.translate((crop.left-target.left).toFloat(),
                    ReaderMenuDirectionalMotion.sampleOffsetY(crop.top,target.top,offset).toFloat())
            }
            canvas.scale(outputScaleX,outputScaleY)
            canvas.drawRenderNode(node)
        } finally { canvas.restoreToCount(saved) }
    }
}
