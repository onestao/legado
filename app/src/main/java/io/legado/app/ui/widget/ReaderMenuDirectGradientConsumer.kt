package io.legado.app.ui.widget

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import io.legado.app.BuildConfig
import kotlin.math.abs

/** A single actual Compose draw slot. No AndroidView, proxy host, observer or
 * independent frame ticker. The already existing route source hub prepares
 * this exact slot at pre-draw; its DrawModifierNode invalidates its own layer.
 * The four-plane optical implementation is shared with native consumers. */
internal class ReaderMenuDirectGradientConsumer(
    private val composeHost:View,
    private val slot:ReaderMenuDirectionalMotion.Slot,
    private val directional:ReaderMenuDirectionalMotion,
    private val epoch:Long,
    private val targetNow:(ViewGroup)->ReaderGradientRect?,
    private val invalidateDraw:()->Unit,
    private val readyChanged:(Boolean)->Unit
) {
    private val region=slot.routeRegion()
    private val shared get()=directional.sharedLiveSource
    private var source:ViewGroup?=null
    private var core:ReaderMenuGradientCore?=null
    private var geometry:ReaderGradientRect?=null
    private var lease:ReaderGradientLease?=null
    private var record:ReaderMenuGradientCore.Recording?=null
    private var revision:Long?=null
    private var blendOffset:Int?=null
    private var generation=0L
    private var interval=67L
    private var budget=0
    private var blur=0f
    private var lastMs=0L
    private var captures=0
    private var firstStarted=0L
    private var firstDuration=0L
    private var lastStarted=0L
    private var lastDuration=0L
    private var urgentUsed=false
    private var failedTarget:ReaderGradientRect?=null
    private var failedGeneration:Long?=null
    private var failures=0
    private var disabled=false
    private var ready=false
    private var recording=false
    val isBound get()=source!=null
    val isReady get()=ready&&!disabled
    val capturePixels get()=record?.charge?:0
    val captureCount get()=captures
    val diagnostics get()=NativeGlassCaptureDiagnostics(
        (source as? GlassContentRevisionSource)?.glassContentRevision,revision,0,0,0,
        if(BuildConfig.DEBUG&&captures>0&&lastStarted>0)ReaderNativeRecordTiming(
            firstStarted,firstDuration,lastStarted,lastDuration,captures) else null)

    private fun target(content:ViewGroup):ReaderGradientRect? {
        if(disabled||!composeHost.isAttachedToWindow||!composeHost.isShown||
            !composeHost.isHardwareAccelerated||!content.isAttachedToWindow||!content.isShown||
            !content.isHardwareAccelerated||composeHost.windowToken==null||
            composeHost.windowToken!=content.windowToken)return null
        return try{targetNow(content)?.takeIf{it.inside(content.width,content.height)}}catch(_:RuntimeException){null}
    }
    fun placedSize(content:ViewGroup):Pair<Int,Int>?=target(content)?.let{it.width to it.height}
    private fun currentLease(content:ViewGroup)=target(content)?.let{
        ReaderGradientLease(epoch,generation,content,it,blur,budget)
    }
    private fun offset(target:ReaderGradientRect)=directional.offset(slot,target.height)
    private fun currentRecording(content:ViewGroup,requireMovingOffset:Boolean):Boolean {
        val existing=lease?:return false
        val next=currentLease(content)?:return false
        val p=content as? GlassContentRevisionSource?:return false
        val r=record?:return false
        return source===content&&shared?.directAnchorCurrent(region,this,content,budget)==true&&ready&&captures>0&&core?.hasDisplayList==true&&
            existing.accepts(next,p.glassContentRevision,revision,r.charge,
                if(requireMovingOffset)blendOffset else offset(next.target),offset(next.target))
    }
    fun currentOpeningRecording(content:ViewGroup)=currentRecording(content,false)
    private fun currentMoving()=source?.let{currentRecording(it,true)}==true
    fun bind(content:ViewGroup,allocation:Int,intervalMs:Long,blurPx:Float):Boolean {
        release()
        if(directional.pairLatched)return false
        // The existing controller may explicitly reset a latched pair only
        // after all old participants were removed. This is a fresh generation.
        disabled=false
        if(allocation<ReaderGradientCapturePlan.PLANES||
            target(content)==null||content !is GlassContentRevisionSource||shared==null||
            !shared!!.usesRouteFixture())return false
        generation++;source=content;budget=allocation;interval=intervalMs;blur=blurPx.coerceIn(.01f,96f)
        geometry=target(content)
        if(!directional.register(slot,this,{invalidateDraw()},{currentMoving()},{revision},
                {recoverStatic()},{disableEpoch()})) {
            release();return false
        }
        if(shared?.observeDirect(region,this,content,composeHost,budget,{wanted->
                prepare(wanted)
                if((source as? GlassContentRevisionSource)?.glassContentRevision==wanted)prepareBlend()
            },{currentMoving()},{revision},{scheduleDamage()},
                {source===content&&target(content)!=null},{invalidateDraw()})!=true) {
            release();return false
        }
        composeHost.invalidate()
        return true
    }
    /** Actual placed callback: old geometry may never reuse a recording, even
     * if a later layout happens to return to identical coordinates. */
    fun placementChanged() {
        val content=source?:return
        val actual=target(content)
        if(actual!=geometry) {
            geometry=actual;generation++;clearRecording();resetFailure()
            composeHost.invalidate();invalidateDraw()
        }
    }
    private fun markReady(value:Boolean) {
        if(ready==value)return
        ready=value
        val token=generation
        composeHost.post {
            if(token==generation&&ready==value&&composeHost.isAttachedToWindow)readyChanged(value)
        }
    }
    private fun clearRecording() {
        shared?.cancelWake(region,this)
        core?.clear();core=null;lease=null;record=null;revision=null;blendOffset=null
        markReady(false)
    }
    private fun resetFailure(){failedTarget=null;failedGeneration=null;failures=0}
    private fun fail(target:ReaderGradientRect,wanted:Long,retryable:Boolean) {
        clearRecording();failedTarget=target;failedGeneration=wanted
        failures=if(retryable)failures+1 else 2
        invalidateDraw()
    }
    fun release() {
        if(BuildConfig.DEBUG&&captures>0)Log.d("LegadoReaderMenuGlass",
            "direct release epoch=$epoch slot=$slot captures=$captures")
        generation++
        shared?.unobserve(region,this)
        directional.unregister(slot,this)
        clearRecording();source=null;geometry=null;budget=0
        resetFailure();captures=0;firstStarted=0;firstDuration=0;lastStarted=0;lastDuration=0
        urgentUsed=false;lastMs=0
    }
    private fun disableEpoch() {
        disabled=true
        release()
        invalidateDraw()
    }
    private fun scheduleDamage() {
        if(disabled||recording)return
        val p=source as? GlassContentRevisionSource?:return
        if(failedTarget!=null&&(failures>=2||p.glassContentRevision==failedGeneration))return
        shared?.requestWake(region,this,(interval-(SystemClock.uptimeMillis()-lastMs)).coerceAtLeast(0L))
    }
    private fun prepare(wanted:Long) {
        val content=source?:return
        val p=content as? GlassContentRevisionSource?:return
        if(p.glassContentRevision!=wanted||shared?.directAnchorCurrent(region,this,content,budget)!=true)return
        val current=currentLease(content)?:run{if(ready)clearRecording();return}
        val target=current.target
        if(geometry!=target){geometry=target;generation++;clearRecording();resetFailure()}
        val exact=currentLease(content)?:return
        val changed=lease!=exact
        if(failedTarget!=null&&failedTarget!=target)resetFailure()
        if(failedTarget==target&&(failures>=2||failedGeneration==wanted))return
        if(ready&&!changed&&revision==wanted)return
        val now=SystemClock.uptimeMillis()
        val urgent=directional.regularRecovery&&directional.motionProofRequired&&ready&&!changed&&
            revision!=wanted&&now-lastMs<interval&&!urgentUsed
        if(ready&&!changed&&now-lastMs<interval&&!urgent){scheduleDamage();return}
        if(urgent)urgentUsed=true
        val t=Rect(target.left,target.top,target.right,target.bottom)
        val gradient=core?:ReaderMenuGradientCore(slot==ReaderMenuDirectionalMotion.Slot.BOTTOM).also{core=it}
        val start=if(BuildConfig.DEBUG)System.nanoTime() else 0L
        recording=true
        val result=try{runCatching{
            gradient.record(t,content.width,content.height,blur,budget,
                composeHost.resources.displayMetrics.density,false){canvas->p.withGlassProxyRecord{content.draw(canvas)}}
        }}finally{recording=false}
        val recorded=result.getOrElse{
            fail(target,p.glassContentRevision?:wanted,
                (it as? ReaderMenuGradientCore.RecordFailure)?.stage!="CHARGE_REJECTED")
            return
        }
        if(source!==content||p.glassContentRevision!=wanted||currentLease(content)!=exact) {
            clearRecording();invalidateDraw();return
        }
        shared?.cancelWake(region,this);resetFailure()
        lease=exact;record=recorded;revision=wanted;blendOffset=0;lastMs=now
        if(BuildConfig.DEBUG) {
            lastStarted=start;lastDuration=(System.nanoTime()-start).coerceAtLeast(0L)
            if(captures==0){firstStarted=start;firstDuration=lastDuration}
        }
        captures++
        if(BuildConfig.DEBUG&&captures==1)Log.d("LegadoReaderMenuGlass",
            "direct recorded epoch=$epoch slot=$slot revision=$wanted pixels=${recorded.charge} size=${target.width}x${target.height}")
        markReady(true);invalidateDraw()
    }
    private fun prepareBlend() {
        val r=record?:return
        val t=lease?.target?:return
        if(!ready||disabled)return
        val value=offset(t)
        if(abs(value)==t.height||blendOffset==value)return
        val c=core?:return
        if(!c.canReblend(r.crop,false))return
        blendOffset=null
        if(c.reblend(Rect(t.left,t.top,t.right,t.bottom),r.crop,value,
                composeHost.resources.displayMetrics.density,false)) {
            blendOffset=value;invalidateDraw()
        }
    }
    private fun recoverStatic():Boolean {
        prepareBlend()
        if(currentMoving())return true
        clearRecording();invalidateDraw();return false
    }
    /** Only direct draw with actual hardware canvas; the existing Compose
     * opaque underlay and foreground tint are still the renderer's safety cover. */
    fun draw(canvas:Canvas,width:Int,height:Int) {
        val content=source?:return
        val exact=currentLease(content)?:return
        val old=lease?:return
        val r=record?:return
        val c=core?:return
        val t=exact.target
        if(!canvas.isHardwareAccelerated||shared?.directAnchorCurrent(region,this,content,budget)!=true||!ready||!c.hasDisplayList||old!=exact||
            t.width!=width||t.height!=height)return
        val value=offset(t)
        if(abs(value)==t.height||blendOffset!=value||
            (directional.motionProofRequired&&!currentMoving()))return
        c.draw(canvas,Rect(t.left,t.top,t.right,t.bottom),r.crop,r.scaleX,r.scaleY,value,true)
    }
}
