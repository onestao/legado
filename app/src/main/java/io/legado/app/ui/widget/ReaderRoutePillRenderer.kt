package io.legado.app.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import com.qmdeve.liquidglass.Config
import io.legado.app.R


/** The local reader host is supplied by the actual Activity, not discovered
 * by the renderer. Ineligible entire reader routes retain their old renderer,
 * never an independent fallback within a shared native presentation. */
internal class ReaderLocalMaterialHost(
    val host:View,val source:ViewGroup,
    val eligibleRoute:()->Boolean,
    val acquireCurrentPage:()->(()->Boolean)?
)

/*
 * Optical shader and parameter contract: QmDeve AndroidLiquidGlassView v1.0.3
 * (MIT; Donny Yale, 2025-2026), LiquidGlassimpl.java and Config.java.
 * https://github.com/QmDeve/AndroidLiquidGlassView/tree/v1.0.3
 * The app's existing MIT-licensed R.raw.liquidglass_effect includes the
 * degenerate pill-gradient fix. No library preDraw or private proxy is used
 * for this reader-local renderer; only the route source owner records.
 *
 * Copyright (c) 2025-2026 Donny Yale
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
internal class ReaderRoutePillRenderer(
    context:Context,private val host:View,private val config:Config,
    private val route:ReaderLocalMaterialHost,private val slot:ReaderRouteMaterialRegion,
    private val strengthCap:()->Int
):StableGlassRenderer {
    private val node=RenderNode("ReaderRoutePill")
    private val shader=RuntimeShader(context.resources.openRawResource(R.raw.liquidglass_effect)
        .bufferedReader().use{it.readText()})
    private val group=ReaderMenuSharedLiveSourceOwner(route.host)
    private val required=setOf(slot)
    private var source:ViewGroup?=null
    private var listener:((Boolean)->Unit)?=null
    private var registered=false
    private var charged=0
    private var chargedCap=0
    private var failedAdmission:Triple<Int,Int,Long?>?=null
    private var interval=67L
    private var areaBudget=600_000
    private var lastMs=0L
    private var lastRect:Rect?=null
    private var revision:Long?=null
    private var recordedPlanGeneration:Long?=null
    private var pageProof:(()->Boolean)?=null
    private var configDirty=true
    private var effectWidth=0
    private var effectHeight=0
    private var ready=false
    private var recorded=false
    private var released=false
    private var count=0
    private var pixels=0
    private var failed:Rect?=null
    private val hostPosition=IntArray(2)
    private val sourcePosition=IntArray(2)
    private val surfacePosition=IntArray(2)
    private val surface:View=object:View(context) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow();failedAdmission=null;ensureRegistration()
        }
        override fun onDetachedFromWindow() {
            disconnect();failedAdmission=null;super.onDetachedFromWindow()
        }
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
            super.onSizeChanged(w,h,oldw,oldh)
            configDirty=true;ensureRegistration()
        }
        override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
            super.onLayout(changed,l,t,r,b);ensureRegistration()
        }
        override fun onDraw(canvas:Canvas) {
            if(released||!canvas.isHardwareAccelerated)return
            if(!registered) { ensureRegistration();return }
            if(!group.currentReceipt(required)||!current()) { setReady(false);return }
            canvas.drawRenderNode(node)
            setReady(true)
        }
    }.apply{isClickable=false;isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}

    override val view:View get()=surface
    override val isReady:Boolean get()=ready&&recorded
    override val captureCount:Int get()=count
    override val capturePixels:Int get()=pixels
    override val captureDiagnostics:NativeGlassCaptureDiagnostics get()=
        NativeGlassCaptureDiagnostics((source as? GlassContentRevisionSource)?.glassContentRevision,revision,0,0,0)
    override fun hasCurrentReaderOpeningRecording(expectedSource:ViewGroup):Boolean =
        source===expectedSource&&group.currentReceipt(required)&&current()

    private fun setReady(value:Boolean) {
        if(ready==value)return
        ready=value
        // Report after the actual surface draw, not during GPU recording.
        surface.post{if(!released&&ready==value&&surface.isAttachedToWindow)listener?.invoke(value)}
    }
    override fun onReadyChanged(listener:((Boolean)->Unit)?){this.listener=listener}
    override fun init(source:ViewGroup) {
        check(source===route.source&&slot in setOf(ReaderRouteMaterialRegion.CAPSULE,ReaderRouteMaterialRegion.POPOVER))
        this.source=source;ensureRegistration()
    }
    override fun configureCapture(intervalMs:Long,pixelBudget:Int) {
        interval=intervalMs.coerceIn(50L,200L)
        areaBudget=pixelBudget.coerceIn(1,600_000)
        ensureRegistration()
    }
    override fun updateParameters(){configDirty=true;failed=null;group.requestMotionFrame(required);surface.invalidate()}
    override fun release(){released=true;disconnect();group.close();source=null;listener=null}
    private fun clear() {
        if(node.hasDisplayList())node.discardDisplayList()
        recorded=false;lastRect=null;revision=null;recordedPlanGeneration=null;pageProof=null;pixels=0;setReady(false)
    }
    private fun disconnect() {
        clear()
        group.cancelAllocationWait()
        if(registered)group.unobserve(slot,this)
        registered=false;charged=0;chargedCap=0
        group.configure(emptySet())
    }
    private fun ensureRegistration() {
        val content=source?:return
        if(released)return
        val area=surface.width.toLong()*surface.height
        // Charge both clipped source and actual optical output (two logical
        // planes); no full-screen node and no hidden fallback sampler.
        val charge=area*2L
        val cap=strengthCap()
        if(!surface.isAttachedToWindow||!host.isAttachedToWindow||
            surface.width!=host.width||surface.height!=host.height||area<=0||
            area>areaBudget||charge>cap||cap !in 1..1_600_000) {
            if(registered)disconnect()
            return
        }
        if(registered&&charged==charge.toInt()&&chargedCap==cap&&group.isRegistered(slot,this))return
        if(registered&&!group.isRegistered(slot,this))disconnect()
        if(!registered&&failedAdmission==Triple(charge.toInt(),cap,group.allocationGeneration()))return
        disconnect()
        group.configure(required)
        if(!group.configureAllocations(mapOf(slot to ReaderRouteCaptureCharge(charge.toInt(),cap)))) {
            group.configure(emptySet())
            failedAdmission=Triple(charge.toInt(),cap,group.allocationGeneration())
            group.waitForAllocation { surface.invalidate();host.invalidate() }
            return
        }
        registered=group.observe(slot,this,content,surface,{expected->prepare(expected)},
            {current()},{revision},{surface.invalidate();host.invalidate()})
        if(registered) {
            charged=charge.toInt();chargedCap=cap;failedAdmission=null;group.cancelAllocationWait()
        } else {
            group.configure(emptySet())
            failedAdmission=Triple(charge.toInt(),cap,group.allocationGeneration())
            group.waitForAllocation { surface.invalidate();host.invalidate() }
        }
    }
    private fun rect(content:ViewGroup):Rect? {
        if(!registered||!surface.isAttachedToWindow||!surface.isShown||!host.isShown||
            !content.isAttachedToWindow||!content.isShown||!surface.isHardwareAccelerated||
            !host.isHardwareAccelerated||!content.isHardwareAccelerated||
            surface.windowToken==null||surface.windowToken!=content.windowToken||
            surface.width!=host.width||surface.height!=host.height||surface.width<=0||surface.height<=0)return null
        surface.getLocationInWindow(surfacePosition);host.getLocationInWindow(hostPosition)
        content.getLocationInWindow(sourcePosition)
        if(!surfacePosition.contentEquals(hostPosition))return null
        val x=surfacePosition[0]-sourcePosition[0];val y=surfacePosition[1]-sourcePosition[1]
        if(x<0||y<0||x.toLong()+surface.width>content.width||y.toLong()+surface.height>content.height)return null
        val area=surface.width.toLong()*surface.height
        if(area>areaBudget||area*2L!=charged.toLong())return null
        return Rect(x,y,x+surface.width,y+surface.height)
    }
    private fun current():Boolean {
        val content=source?:return false
        return recorded&&!configDirty&&recordedPlanGeneration!=null&&recordedPlanGeneration==group.routeGeneration()&&node.hasDisplayList()&&rect(content)==lastRect&&
            runCatching{pageProof?.invoke()==true}.getOrDefault(false)&&revision!=null&&
            (content as? GlassContentRevisionSource)?.glassContentRevision==revision
    }
    private fun effect(w:Int,h:Int) {
        val radius=config.CORNER_RADIUS_PX
        shader.setFloatUniform("size",w.toFloat(),h.toFloat())
        shader.setFloatUniform("offset",0f,0f)
        shader.setFloatUniform("cornerRadii",radius,radius,radius,radius)
        shader.setFloatUniform("refractionHeight",config.REFRACTION_HEIGHT)
        shader.setFloatUniform("refractionAmount",config.REFRACTION_OFFSET)
        shader.setFloatUniform("depthEffect",config.DEPTH_EFFECT)
        shader.setFloatUniform("chromaticAberration",config.DISPERSION)
        shader.setFloatUniform("contrast",config.CONTRAST)
        shader.setFloatUniform("whitePoint",config.WHITE_POINT)
        shader.setFloatUniform("chromaMultiplier",config.CHROMA_MULTIPLIER)
        shader.setFloatUniform("tintColor",config.TINT_COLOR_RED,config.TINT_COLOR_GREEN,config.TINT_COLOR_BLUE)
        shader.setFloatUniform("tintAlpha",config.TINT_ALPHA)
        val lens=RenderEffect.createRuntimeShaderEffect(shader,"content")
        val blur=config.BLUR_RADIUS.coerceAtLeast(0f)
        node.setRenderEffect(if(blur>.01f)RenderEffect.createChainEffect(lens,
            RenderEffect.createBlurEffect(blur,blur,Shader.TileMode.CLAMP))else lens)
        effectWidth=w;effectHeight=h
    }
    private fun prepare(expected:Long) {
        val content=source?:return
        val producer=content as? GlassContentRevisionSource?:return
        val target=rect(content)?:run{clear();return}
        if(producer.glassContentRevision!=expected){clear();return}
        val planGeneration=group.routeGeneration()?:run{clear();return}
        val proof=route.acquireCurrentPage()?:run{clear();return}
        if(!proof()){clear();return}
        val moved=lastRect!=target
        if(moved)failed=null
        if(failed==target)return
        val now=SystemClock.uptimeMillis()
        // Reuse same current source and geometry, but never draw stale page
        // pixels while awaiting the one bounded trailing wake.
        if(recorded&&!moved&&!configDirty&&revision==expected&&recordedPlanGeneration==planGeneration&&pageProof?.invoke()==true)return
        if(recorded&&!moved&&!configDirty&&recordedPlanGeneration==planGeneration&&now-lastMs<interval) {
            group.requestWake(slot,this,(interval-(now-lastMs)).coerceAtLeast(1L));return
        }
        group.cancelWake(slot,this)
        val success=runCatching {
            val w=target.width();val h=target.height()
            node.setPosition(0,0,w,h)
            val canvas=node.beginRecording(w,h)
            try {
                canvas.clipRect(0,0,w,h)
                canvas.translate(-target.left.toFloat(),-target.top.toFloat())
                producer.withGlassProxyRecord{content.draw(canvas)}
            }finally{node.endRecording()}
            if(configDirty||!recorded||effectWidth!=w||effectHeight!=h)effect(w,h)
            check(node.hasDisplayList())
        }.isSuccess
        if(!success){failed=Rect(target);clear();return}
        if(producer.glassContentRevision!=expected||!proof()||rect(content)!=target){clear();return}
        lastRect=Rect(target);revision=expected;recordedPlanGeneration=planGeneration;pageProof=proof;lastMs=now
        configDirty=false;recorded=true;count++;pixels=charged
        surface.invalidate();host.invalidate()
    }
}
