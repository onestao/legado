package io.legado.app.ui.widget

import android.graphics.Canvas
import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Rect
import kotlin.math.min

/** The exact bounded native reader gradient, independent of consumer host.
 * Owns only four native planes, no source observation or scheduling. The
 * caller owns revision, epoch, geometry, allocation and readiness admission.
 */
internal class ReaderMenuGradientCore(private val edgeFromTop: Boolean) {
    companion object { const val PLANE_COUNT = ReaderGradientCapturePlan.PLANES }
    private val raw = RenderNode("ReaderMenuBoundedSource")
    private val weak = RenderNode("ReaderMenuWeakBlur")
    private val strong = RenderNode("ReaderMenuStrongBlur")
    private val node = RenderNode("ReaderMenuGradientBlur")
    private val maskPaint = Paint().apply { blendMode = BlendMode.DST_IN }
    val hasDisplayList get() = node.hasDisplayList()
    data class Recording(
        val crop: Rect, val scaleX: Float, val scaleY: Float,
        val charge: Int, val width: Int, val height: Int,
        val maskMode: String?, val maskExtentPx: Float?
    )
    class RecordFailure(val stage: String, cause: Throwable?) : RuntimeException(stage,cause)

    fun clear() {
        listOf(node,strong,weak,raw).forEach {
            it.discardDisplayList()
            it.setRenderEffect(null)
        }
        maskPaint.shader = null
    }

    /** Record real sibling source exactly once. The existing proxy-record
     * caller guards producer revision/damage. No host View reference. */
    fun record(target: Rect, sourceWidth: Int, sourceHeight: Int, blur: Float,
        budget: Int, density: Float, experiment: Boolean,
        drawSource: (Canvas)->Unit): Recording {
        val plan=ReaderGradientCapturePlan.create(
            ReaderGradientRect(target.left,target.top,target.right,target.bottom),
            sourceWidth,sourceHeight,blur,budget) ?: throw RecordFailure("CHARGE_REJECTED",null)
        val crop=plan.crop.let{Rect(it.left,it.top,it.right,it.bottom)}
        val w=plan.width;val h=plan.height;val charge=plan.charge
        val sx=plan.scaleX;val sy=plan.scaleY
        var stage = "RAW"
        var maskMode: String? = null
        var maskExtentPx: Float? = null
        try {
            raw.setPosition(0,0,w,h)
            val record=raw.beginRecording(w,h)
            try {
                record.clipRect(0,0,w,h)
                record.scale(sx,sy)
                record.translate(-crop.left.toFloat(),-crop.top.toFloat())
                drawSource(record)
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
            val span = min(56f*density, target.height()*.36f)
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
        } catch (e: Throwable) { throw RecordFailure(stage,e) }
        return Recording(crop,1f/sx,1f/sy,charge,w,h,maskMode,maskExtentPx)
    }

    /** Same moving-edge reblend; no capture or extra plane. */
    fun canReblend(crop:Rect,experiment:Boolean)=node.hasDisplayList() && weak.hasDisplayList() &&
        strong.hasDisplayList() && node.width>0 && node.height>0 && crop.height()>0 && !experiment

    fun reblend(target: Rect,crop: Rect,offset:Int,density:Float,experiment:Boolean):Boolean {
        if (!canReblend(crop,experiment)) return false
        val w = node.width
        val h = node.height
        if (w <= 0 || h <= 0 || crop.height() <= 0 || experiment) return false
        val sy = h.toFloat()/crop.height()
        val span = min(56f*density, target.height()*.36f)
        val edge = (if(edgeFromTop) target.top + offset - crop.top else target.bottom + offset - crop.top)*sy
        val extent = (span*sy).coerceAtLeast(1f)
        val y0 = if(edgeFromTop) edge else edge-extent
        val y1 = y0+extent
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
        return done
    }

    fun draw(canvas: Canvas, target:Rect,crop:Rect, scaleX:Float,scaleY:Float,
        offset:Int,directional:Boolean) {
        val saved=canvas.save()
        try {
            if(!directional) {
                canvas.clipRect(0,0,target.width(),target.height())
                canvas.translate((crop.left-target.left).toFloat(),(crop.top-target.top).toFloat())
            } else {
                canvas.clipRect(0,ReaderMenuDirectionalMotion.visibleLocalTop(target.height(),offset),target.width(),
                    ReaderMenuDirectionalMotion.visibleLocalBottom(target.height(),offset))
                canvas.translate((crop.left-target.left).toFloat(),
                    ReaderMenuDirectionalMotion.sampleOffsetY(crop.top,target.top,offset).toFloat())
            }
            canvas.scale(scaleX,scaleY)
            canvas.drawRenderNode(node)
        } finally { canvas.restoreToCount(saved) }
    }
}
