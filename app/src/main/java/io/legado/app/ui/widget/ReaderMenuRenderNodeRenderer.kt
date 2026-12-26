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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/** Opt-in reader menu renderer. Record real sibling content once, then blend
 * weak and strong blur on the same bounded reduced-resolution nodes. Four
 * logical pixel planes (raw, weak, strong, mask blend) incl halo are charged;
 * this is not a measurement of hardware driver allocations. */
internal class ReaderMenuRenderNodeRenderer(
    context: Context,
    private val host: View,
    private val edgeFromTop: Boolean,
    private val blurRadius: () -> Float
) : StableGlassRenderer {
    private var source: ViewGroup? = null
    private var observed: GlassContentRevisionSource? = null
    private var readyListener: ((Boolean) -> Unit)? = null
    private val raw = RenderNode("ReaderMenuBoundedSource")
    private val weak = RenderNode("ReaderMenuWeakBlur")
    private val strong = RenderNode("ReaderMenuStrongBlur")
    private val node = RenderNode("ReaderMenuGradientBlur")
    private val maskPaint = Paint().apply { blendMode = BlendMode.DST_IN }
    private val planeCount = 4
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
    private var captureCharge = 0
    private var captures = 0
    private val wake = Runnable { wakeFrame() }
    private val damage = Runnable { scheduleDamage() }
    private fun wakeFrame() {
        pending = false
        surface.invalidate()
    }
    private fun scheduleDamage() {
        if (surface.isAttachedToWindow && !pending) {
            pending = true
            surface.postDelayed(wake, (interval - (SystemClock.uptimeMillis() - lastMs)).coerceAtLeast(0))
        }
    }
    private val surface = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            drawActual(canvas)
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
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
    override val isReady get() = ready
    override val captureCount get() = captures
    // Charge all four logical planes incl halo; not measured driver memory.
    override val capturePixels get() = captureCharge
    override val captureDiagnostics get() = NativeGlassCaptureDiagnostics(
        (source as? GlassContentRevisionSource)?.glassContentRevision, revision, 0, 0, 0)
    override fun onReadyChanged(listener: ((Boolean) -> Unit)?) { readyListener = listener }
    override fun init(source: ViewGroup) {
        this.source = source
        failedTarget = null
        observe()
        surface.invalidate()
    }
    override fun configureCapture(intervalMs: Long, pixelBudget: Int) {
        if (budget == pixelBudget && interval == intervalMs) return
        interval = intervalMs
        budget = pixelBudget
        clear()
        failedTarget = null
        surface.invalidate()
    }
    override fun updateParameters() {
        if (lastBlur != blurRadius()) clear()
        failedTarget = null
        surface.invalidate()
    }
    override fun release() {
        unobserve()
        clear()
        source = null
        readyListener = null
    }
    private fun observe() {
        val producer = source as? GlassContentRevisionSource ?: return
        if (observed === producer || !surface.isAttachedToWindow) return
        unobserve()
        observed = producer
        producer.addUnobservedDrawListener(damage)
    }
    private fun unobserve() {
        observed?.removeUnobservedDrawListener(damage)
        observed = null
        surface.removeCallbacks(wake)
        pending = false
    }
    private fun markReady(value: Boolean) {
        if (ready == value) return
        ready = value
        surface.post { if (ready == value && surface.isAttachedToWindow) readyListener?.invoke(value) }
    }
    private fun clear() {
        surface.removeCallbacks(wake)
        pending = false
        listOf(node, strong, weak, raw).forEach {
            it.discardDisplayList()
            it.setRenderEffect(null)
        }
        maskPaint.shader = null
        bounds = null
        sample = null
        revision = null
        captureCharge = 0
        markReady(false)
    }

    private fun drawActual(canvas: Canvas) {
        val content = source ?: return
        val producer = content as? GlassContentRevisionSource ?: return
        val generation = producer.glassContentRevision
        if (!canvas.isHardwareAccelerated || generation == null || !content.isShown ||
            !host.isShown || host.windowToken != content.windowToken ||
            surface.width != host.width || surface.height != host.height || budget < planeCount ||
            host.width <= 0 || host.height <= 0) { if (ready) clear(); return }
        var parent = host.parent
        while (parent != null) {
            if (parent === content) { if (ready) clear(); return }
            parent = parent.parent
        }
        host.getLocationInWindow(hostPos)
        content.getLocationInWindow(sourcePos)
        val x = hostPos[0] - sourcePos[0]
        val y = hostPos[1] - sourcePos[1]
        if (x < 0 || y < 0 || x.toLong()+host.width>content.width ||
            y.toLong()+host.height>content.height) { if (ready) clear(); return }
        val target = Rect(x,y,x+host.width,y+host.height)
        val blur = blurRadius().coerceIn(.01f,96f)
        val changedGeometry = target != bounds || blur != lastBlur
        if (failedTarget == target) return
        if (!ready || changedGeometry || generation != revision) {
            val now = SystemClock.uptimeMillis()
            if (!ready || changedGeometry || now-lastMs>=interval) {
                val halo = ceil(3f*blur).toInt()
                val crop = Rect((target.left-halo).coerceAtLeast(0),
                    (target.top-halo).coerceAtLeast(0),
                    (target.right+halo).coerceAtMost(content.width),
                    (target.bottom+halo).coerceAtMost(content.height))
                val scale = min(1.0,sqrt(budget.toDouble()/(planeCount.toDouble()*crop.width()*crop.height())))
                val w = floor(crop.width()*scale).toInt().coerceAtLeast(1)
                val h = floor(crop.height()*scale).toInt().coerceAtLeast(1)
                val charge=planeCount.toLong()*w*h
                if(charge>budget) { clear(); failedTarget=Rect(target); return }
                val sx=w.toFloat()/crop.width()
                val sy=h.toFloat()/crop.height()
                val success=runCatching {
                    raw.setPosition(0,0,w,h)
                    val record=raw.beginRecording(w,h)
                    try {
                        record.clipRect(0,0,w,h)
                        record.scale(sx,sy)
                        record.translate(-crop.left.toFloat(),-crop.top.toFloat())
                        producer.withGlassProxyRecord { content.draw(record) }
                    } finally { raw.endRecording() }

                    fun effect(targetNode: RenderNode, factor: Float) {
                        targetNode.setPosition(0,0,w,h)
                        val layer = targetNode.beginRecording(w,h)
                        try { layer.drawRenderNode(raw) } finally { targetNode.endRecording() }
                        targetNode.setRenderEffect(RenderEffect.createBlurEffect(
                            (blur*sx*factor).coerceAtLeast(.01f),
                            (blur*sy*factor).coerceAtLeast(.01f),Shader.TileMode.CLAMP))
                    }
                    effect(weak,.26f)
                    effect(strong,1f)

                    // In reduced-resolution coordinates only. No full-size
                    // View layer, bitmap, repeated source.draw, or animation ticker.
                    val span = min(56f*host.resources.displayMetrics.density, target.height()*.36f)
                    val edge = if(edgeFromTop) (target.top-crop.top)*sy
                        else (target.bottom-crop.top)*sy
                    val extent = (span*sy).coerceAtLeast(1f)
                    val y0 = if(edgeFromTop) edge else edge-extent
                    val y1 = y0+extent
                    maskPaint.shader = LinearGradient(0f,y0,0f,y1,
                        if(edgeFromTop) 0x00000000 else 0xff000000.toInt(),
                        if(edgeFromTop) 0xff000000.toInt() else 0x00000000,
                        Shader.TileMode.CLAMP)
                    node.setPosition(0,0,w,h)
                    val blend = node.beginRecording(w,h)
                    try {
                        blend.drawRenderNode(weak)
                        val layer = blend.saveLayer(0f,0f,w.toFloat(),h.toFloat(),null)
                        try {
                            blend.drawRenderNode(strong)
                            blend.drawRect(0f,0f,w.toFloat(),h.toFloat(),maskPaint)
                        } finally { blend.restoreToCount(layer) }
                    } finally { node.endRecording() }
                    if (BuildConfig.DEBUG && changedGeometry) Log.d("LegadoReaderMenuGlass",
                        "gradientNode=${w}x$h planes=$planeCount charge=$charge budget=$budget " +
                            "target=${target.width()}x${target.height()} blur=$blur span=$span edgeFromTop=$edgeFromTop")
                }.isSuccess
                if(!success) { clear(); failedTarget=Rect(target); return }
                surface.removeCallbacks(wake); pending=false
                captureCharge=charge.toInt()
                captures++
                bounds=target
                sample=crop
                outputScaleX=1f/sx
                outputScaleY=1f/sy
                revision=generation
                lastBlur=blur
                lastMs=now
                markReady(true)
                if(producer.glassContentRevision!=generation) damage.run()
            } else damage.run()
        }
        val crop=sample ?: return
        if (!ready || !node.hasDisplayList() || bounds != target) return
        val saved=canvas.save()
        try {
            canvas.clipRect(0,0,host.width,host.height)
            canvas.translate((crop.left-target.left).toFloat(),(crop.top-target.top).toFloat())
            canvas.scale(outputScaleX,outputScaleY)
            canvas.drawRenderNode(node)
        } finally { canvas.restoreToCount(saved) }
    }
}
