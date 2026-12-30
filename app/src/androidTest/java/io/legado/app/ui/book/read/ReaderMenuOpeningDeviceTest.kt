package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.FrameMetrics
import android.view.Window
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.ReaderMenuPassiveSurface
import io.legado.app.ui.widget.ReaderMenuMaskedStrongEffectExperiment
import io.legado.app.utils.FileDoc
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Normal native TXT reader only. Actual touch, motion, renderer and display;
 * no TTS, injected pattern layer, PixelCopy, user books or network. */
@RunWith(AndroidJUnit4::class)
class ReaderMenuOpeningDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val handler=Handler(Looper.getMainLooper())
    private fun <T> bounded(label:String,onCancel:()->Unit={},block:()->T):T {
        val task=FutureTask(Callable{block()})
        Thread(task,"reader-menu-opening-"+label).apply{isDaemon=true;start()}
        try{return task.get(10,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(f:InterruptedException){onCancel();throw f}
        catch(_:TimeoutException){onCancel();throw AssertionError("Reader menu deadline: "+label)}
        finally{
            if(!task.isDone){
                onCancel()
                task.cancel(true)
            }
        }
    }
    private fun <T> main(label:String,block:()->T):T {
        val task=FutureTask(Callable{block()})
        check(handler.post(task))
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(_:TimeoutException){task.cancel(true);throw AssertionError("Reader main deadline: "+label)}
    }
    private fun offline():Boolean {
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try{return bounded("offline"){
            val script="set -eu\n"+
                "airplane=\$(settings get global airplane_mode_on)\n"+
                "route4=\$(ip -4 route show default)\nroute6=\$(ip -6 route show default)\n"+
                "test \"\$airplane\" = 1\ntest -z \"\$route4\"\ntest -z \"\$route6\"\n"+
                "printf 'READER_OPENING_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val b=ByteArray(48);var n=0
                while(n<b.size){val count=it.read(b,n,b.size-n);if(count<0)break;if(count>0)n+=count}
                n<b.size&&String(b,0,n,Charsets.UTF_8)=="READER_OPENING_OFFLINE_OK\n"
            }
        }}finally{pipes.forEach{runCatching{it.close()}}}
    }
    // Separate owned Android15 diagnostic, not a replacement for API36 preflight.
    // Host must independently verify dedicated emulator identity and no uplink.
    private fun directionalMumuOffline() : Boolean {
        if(!offline())return false
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try{return bounded("directional-mumu-offline"){
            val script="set -eu\n"+"test \"\$(settings get global wifi_on)\" = 0\n"+
                "test \"\$(settings get global mobile_data)\" = 0\n"+
                "printf 'DIRECTIONAL_MUMU_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val b=ByteArray(48);var n=0
                while(n<b.size){val count=it.read(b,n,b.size-n);if(count<0)break;if(count>0)n+=count}
                n<b.size&&String(b,0,n,Charsets.UTF_8)=="DIRECTIONAL_MUMU_OFFLINE_OK\n"
            }
        }}finally{pipes.forEach{runCatching{it.close()}}}
    }
    private fun await(label:String,condition:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<deadline){if(condition())return;SystemClock.sleep(20)}
        fail("Actual reader menu did not reach "+label)
    }
    private fun rect(view:View):Rect {
        val xy=IntArray(2);view.getLocationOnScreen(xy)
        return Rect(xy[0],xy[1],xy[0]+view.width,xy[1]+view.height)
    }
    private fun lenses(view:View):List<StableLiquidGlassView> =
        if(view is StableLiquidGlassView)listOf(view)
        else if(view is ViewGroup)(0 until view.childCount).flatMap{lenses(view.getChildAt(it))}
        else emptyList()
    private fun lensJson(menu:ReadMenu):JSONArray {
        val mid=rect(menu).centerY()
        return JSONArray(lenses(menu).map{
            val r=rect(it)
            JSONObject().put("region",if(r.centerY()<mid)"top" else "bottom")
                .put("rect",JSONArray(listOf(r.left,r.top,r.right,r.bottom)))
                .put("ready",it.glassReady).put("status",it.readerMenuCaptureStatus())
                .put("pixels",it.nativeCapturePixels).put("captures",it.nativeCaptureCount)
                .put("revision",it.nativeCaptureDiagnostics?.recordedRevision ?: JSONObject.NULL)
        }.sortedBy{it.getString("region")})
    }
    // Test-only scoped observation. Keep view references on main through this
    // opening, compare identity without emitting hashes/addresses, then clear.
    // No renderer callback or source mutation; missed prebind is UNKNOWN.
    private data class PassivePrepared(val host:StableLiquidGlassView,val child:ReaderMenuPassiveSurface,
        val atMs:Long,val width:Int,val height:Int,val windowTop:Int)
    private data class PassiveFirst(val atMs:Long,val width:Int,val height:Int,val windowTop:Int,
        val passive:Boolean,val sameHost:Boolean,val sameChild:Boolean,val exact:Boolean,
        val current:Boolean,val pixels:Int,val captures:Int,val revision:Long?)
    private inner class PassiveChildProbe(private val menu:ReadMenu,private val source:View) {
        var epoch=-1L
        var calls=0
        private var ambiguous=false
        private var planAt:Long?=null
        private val prepared=mutableMapOf<String,PassivePrepared>()
        private val first=mutableMapOf<String,PassiveFirst>()
        private fun observedHosts():List<StableLiquidGlassView>?{
            val pending=java.util.ArrayDeque<View>();pending.add(menu)
            val result=mutableListOf<StableLiquidGlassView>();var seen=0
            while(pending.isNotEmpty()){
                if(++seen>128){ambiguous=true;return null}
                val v=pending.removeFirst()
                if(v is StableLiquidGlassView){result+=v;if(result.size>2){ambiguous=true;return null}}
                else if(v is ViewGroup){
                    if(v.childCount>128||pending.size+v.childCount>128){ambiguous=true;return null}
                    for(i in 0 until v.childCount)pending.add(v.getChildAt(i))
                }
            }
            return result
        }
        private fun slot(v:View):String=if(rect(v).centerY()<rect(menu).centerY())"top" else "bottom"
        private fun y(v:View):Int=IntArray(2).also{v.getLocationInWindow(it)}[1]
        private fun exact(host:StableLiquidGlassView,child:View?):Boolean =
            child!=null&&host.childCount==1&&child.parent===host&&host.isAttachedToWindow&&child.isAttachedToWindow&&
                host.isShown&&child.isShown&&host.isLaidOut&&child.isLaidOut&&host.windowToken==child.windowToken&&
                host.width>0&&host.height>0&&child.measuredWidth==host.width&&child.measuredHeight==host.height&&
                child.left==0&&child.top==0&&child.right==host.width&&child.bottom==host.height
        val listener=ViewTreeObserver.OnGlobalLayoutListener{
            val receipt=menu.openingPresentationForTest
            if(receipt!=null&&receipt.epoch==epoch&&receipt.withheld&&receipt.phase==ReaderMenuOpeningPhase.WAITING&&calls<8){
                calls++
                val views=observedHosts()
                if(views!=null&&views.map(::slot).toSet().size!=views.size)ambiguous=true
                else for(host in views.orEmpty()){
                    val child=host.getChildAt(0) as? ReaderMenuPassiveSurface ?: continue
                    // Actual adaptive renderer diagnostics are nonnull even
                    // before successful capture. Null here proves no bound renderer.
                    if(exact(host,child)&&!host.isLayoutRequested&&!child.isLayoutRequested&&!host.glassReady&&host.nativeCaptureCount==0&&host.nativeCapturePixels==0&&
                        host.nativeCaptureDiagnostics==null){
                        val key=slot(host);val previous=prepared[key]
                        if(previous==null)prepared[key]=PassivePrepared(host,child,SystemClock.uptimeMillis(),host.width,host.height,y(host))
                        else if(previous.host!==host||previous.child!==child)ambiguous=true
                    }
                }
            }
        }
        fun onFirst(observation:ReadMenu.FirstVisibleObservation){
            try{observeFirst(observation)}catch(_:Exception){ambiguous=true}
        }
        private fun observeFirst(observation:ReadMenu.FirstVisibleObservation){
            if(observation.receipt.epoch!=epoch){ambiguous=true;return}
            val proof=observation.stages?.drawProof ?: return
            planAt=observation.stages?.positivePlanMs
            val sourceGroup=source as? ViewGroup ?: return
            val views=observedHosts() ?: return
            if(views.size!=2||views.map(::slot).toSet()!=setOf("top","bottom")){ambiguous=true;return}
            for(host in views){
                val key=slot(host);val child=host.getChildAt(0)
                val p=prepared[key];val actual=host.nativeCaptureDiagnostics
                val rec=if(key=="top")proof.top else proof.bottom
                val sz=if(key=="top")proof.topSize else proof.bottomSize
                val top=if(key=="top")proof.insets.topTop else proof.insets.bottomTop
                val bottom=if(key=="top")proof.insets.topBottom else proof.insets.bottomBottom
                val current=rec!=null&&actual!=null&&actual.producerRevision==rec.revision&&actual.recordedRevision==rec.revision&&
                    host.glassReady&&host.nativeCapturePixels==rec.pixels&&host.nativeCaptureCount==rec.captures&&
                    host.width==sz.width&&host.height==sz.height&&y(host).toFloat()==top&&(y(host)+host.height).toFloat()==bottom&&
                    host.hasCurrentReaderOpeningRecording(sourceGroup)
                first[key]=PassiveFirst(SystemClock.uptimeMillis(),host.width,host.height,y(host),
                    child is ReaderMenuPassiveSurface,p!=null&&p.host===host,p!=null&&p.child===child,exact(host,child),current,
                    host.nativeCapturePixels,host.nativeCaptureCount,actual?.recordedRevision)
            }
        }
        fun record(mode:String):JSONObject{
            val rows=JSONObject()
            for(key in listOf("top","bottom")){
                val p=prepared[key];val f=first[key]
                rows.put(key,JSONObject().put("prepared",p?.let{JSONObject().put("atMs",it.atMs)
                    .put("width",it.width).put("height",it.height).put("windowTop",it.windowTop)} ?: JSONObject.NULL)
                    .put("first",f?.let{JSONObject().put("atMs",it.atMs).put("width",it.width)
                        .put("height",it.height).put("windowTop",it.windowTop).put("passiveChild",it.passive)
                        .put("samePreparedHost",it.sameHost).put("samePreparedChild",it.sameChild)
                        .put("exactPlaced",it.exact).put("currentRecording",it.current)
                        .put("pixels",it.pixels).put("captures",it.captures).put("revision",it.revision ?: JSONObject.NULL)} ?: JSONObject.NULL))
            }
            val known=!ambiguous&&first.size==2&&first.values.all{it.exact&&it.current&&it.pixels>0&&it.captures>0}
            val plan=planAt
            val status=when{
                mode=="control-v1"&&known&&prepared.isEmpty()&&first.values.none{it.passive}->"CONTROL_NO_PASSIVE"
                mode=="prepared-v1"&&known&&plan!=null&&prepared.size==2&&first.all{(key,f)->val p=checkNotNull(prepared[key])
                    f.passive&&f.sameHost&&f.sameChild&&p.atMs<=plan&&plan<=f.atMs&&p.width==f.width&&p.height==f.height&&p.windowTop==f.windowTop}->"BOTH_PREPARED_REUSED"
                else->"UNOBSERVED_OR_AMBIGUOUS"
            }
            prepared.clear();first.clear()
            return JSONObject().put("layoutCalls",calls).put("ambiguous",ambiguous).put("slots",rows).put("structureStatus",status)
        }
    }
    private fun frame(value:ReaderMenuVisibleFrame?):Any = value?.let{
        JSONObject().put("phase",it.phase.name).put("topReady",it.topReady).put("bottomReady",it.bottomReady)
            .put("topSurface",it.topSurfaceArgb).put("bottomSurface",it.bottomSurfaceArgb)
            .put("topPrimary",it.topPrimaryArgb).put("bottomPrimary",it.bottomPrimaryArgb)
            .put("topSecondary",it.topSecondaryArgb).put("bottomSecondary",it.bottomSecondaryArgb)
            .put("topAccent",it.topAccentArgb).put("bottomAccent",it.bottomAccentArgb)
            .put("topTint",it.topTintArgb ?: JSONObject.NULL).put("bottomTint",it.bottomTintArgb ?: JSONObject.NULL)
            .put("reason",it.reason.name)
    } ?: JSONObject.NULL
    private fun receipt(value:ReaderMenuOpeningReceipt?):Any = value?.let{
        JSONObject().put("epoch",it.epoch).put("phase",it.phase.name).put("withheld",it.withheld)
            .put("startedMs",it.startedMs).put("firstVisibleMs",it.firstVisibleMs ?: JSONObject.NULL)
            .put("firstVisibleTopRevision",it.firstVisibleTopRevision ?: JSONObject.NULL)
            .put("firstVisibleBottomRevision",it.firstVisibleBottomRevision ?: JSONObject.NULL)
            .put("suppressedDraws",it.suppressedDraws).put("visibleDraws",it.visibleDraws)
            .put("firstVisible",frame(it.firstVisible)).put("committed",frame(it.committed))
            .put("fallbackReason",it.fallbackReason?.name ?: JSONObject.NULL)
    } ?: JSONObject.NULL
    // Store immutable receipts in the UI callbacks; no nested JSON allocation on the UI thread.
    private data class OpeningTraceRow(val preMs:Long,val commitMs:Long,val observedMs:Long,val shown:Boolean,
        val pre:ReaderMenuOpeningReceipt?,val post:ReaderMenuOpeningReceipt?)
    private fun traceRow(row:OpeningTraceRow)=JSONObject().put("preMs",row.preMs).put("commitMs",row.commitMs)
        .put("observedMs",row.observedMs).put("shown",row.shown).put("pre",receipt(row.pre)).put("post",receipt(row.post))
    private fun stageSize(s:ReadMenu.OpeningStageSize?):Any=s?.let{JSONObject().put("atMs",it.atMs)
        .put("width",it.width).put("height",it.height)} ?: JSONObject.NULL
    private fun openingRecording(r:ReaderMenuOpeningRecording?):Any=r?.let{JSONObject()
        .put("revision",it.revision).put("pixels",it.pixels).put("captures",it.captures)} ?: JSONObject.NULL
    private fun drawProof(p:ReadMenu.OpeningDrawProof?):Any=p?.let{JSONObject()
        .put("paletteEpoch",it.paletteEpoch).put("paletteCommittedMs",it.paletteCommittedMs)
        .put("palette",frame(it.palette)).put("topReadyMs",it.topReadyMs ?: JSONObject.NULL)
        .put("bottomReadyMs",it.bottomReadyMs ?: JSONObject.NULL)
        .put("top",openingRecording(it.top)).put("bottom",openingRecording(it.bottom))
        .put("topSize",stageSize(it.topSize)).put("bottomSize",stageSize(it.bottomSize))
        .put("topPixels",it.topPixels).put("bottomPixels",it.bottomPixels)
        .put("insets",JSONObject().put("rootTop",it.insets.rootTop).put("rootBottom",it.insets.rootBottom)
            .put("insetTop",it.insets.insetTop).put("insetBottom",it.insets.insetBottom)
            .put("topTop",it.insets.topTop.toDouble()).put("topBottom",it.insets.topBottom.toDouble())
            .put("bottomTop",it.insets.bottomTop.toDouble()).put("bottomBottom",it.insets.bottomBottom.toDouble()))} ?: JSONObject.NULL
    private fun stages(s:ReadMenu.OpeningStageTrace?):Any=s?.let{JSONObject()
        .put("topMeasure",stageSize(it.topMeasure)).put("bottomMeasure",stageSize(it.bottomMeasure))
        .put("positivePlanMs",it.positivePlanMs ?: JSONObject.NULL)
        .put("topPixels",it.topPixels ?: JSONObject.NULL).put("bottomPixels",it.bottomPixels ?: JSONObject.NULL)
        .put("topReadyCallbackMs",it.topReadyCallbackMs ?: JSONObject.NULL)
        .put("bottomReadyCallbackMs",it.bottomReadyCallbackMs ?: JSONObject.NULL)
        .put("topAdmittedReadyMs",it.topAdmittedReadyMs ?: JSONObject.NULL)
        .put("bottomAdmittedReadyMs",it.bottomAdmittedReadyMs ?: JSONObject.NULL)
        .put("drawProof",drawProof(it.drawProof))} ?: JSONObject.NULL
    private fun motion(m:ReadMenu.StagedEntranceObservation?):Any=m?.let{JSONObject()
        .put("scale",it.scale.toDouble()).put("pending",it.pending).put("running",it.running)
        .put("committedMs",it.committedMs ?: JSONObject.NULL)
        .put("startedMs",it.startedMs ?: JSONObject.NULL).put("finishedMs",it.finishedMs ?: JSONObject.NULL)
        .put("intermediateUpdates",it.intermediateUpdates)} ?: JSONObject.NULL
    private fun requireMotionArmed(m:ReadMenu.StagedEntranceObservation){
        assertEquals(.94f,m.scale,.0001f);assertTrue(m.pending);assertFalse(m.running)
        assertNull(m.committedMs);assertNull(m.startedMs);assertNull(m.finishedMs);assertEquals(0,m.intermediateUpdates)
    }
    private fun requireMotionReset(m:ReadMenu.StagedEntranceObservation){
        assertEquals(1f,m.scale,.0001f);assertFalse(m.pending);assertFalse(m.running)
    }
    private fun requireGlass(r:ReaderMenuOpeningReceipt){
        assertEquals("No solid fallback after a healthy opening",ReaderMenuOpeningPhase.GLASS,r.phase)
        assertFalse(r.withheld)
        assertNull(r.fallbackReason)
        val first=checkNotNull(r.firstVisible)
        val current=checkNotNull(r.committed)
        for(f in listOf(first,current)){
            assertEquals(ReaderMenuOpeningPhase.GLASS,f.phase)
            assertTrue("Both actual regions ready from first drawn card",f.topReady&&f.bottomReady)
            assertEquals(ReaderMenuGlassReason.ADAPTIVE_BOTH,f.reason)
            assertTrue(Color.alpha(checkNotNull(f.topTintArgb)) in 1..254)
            assertTrue(Color.alpha(checkNotNull(f.bottomTintArgb)) in 1..254)
        }
        assertEquals("No foreground or surface palette change after first visible draw",first,current)
        assertTrue(r.visibleDraws>0)
        assertTrue("Actual first drawn current top source revision",checkNotNull(r.firstVisibleTopRevision)>=0L)
        assertTrue("Actual first drawn current bottom source revision",checkNotNull(r.firstVisibleBottomRevision)>=0L)
        assertEquals("Both actual lenses sample the same first source generation",r.firstVisibleTopRevision,r.firstVisibleBottomRevision)
        assertTrue("Bounded healthy opening first draw",checkNotNull(r.firstVisibleMs)-r.startedMs in 0L..1500L)
    }
    private fun tap(x:Int,y:Int,beforeDown:((Long,Long)->Unit)?=null){
        bounded("actual touch"){
            val down=SystemClock.uptimeMillis()
            if(beforeDown!=null)beforeDown(down,System.nanoTime())
            for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue(inst.uiAutomation.injectInputEvent(e,true))}finally{e.recycle()}
            }
        }
    }
    private data class FirstCapture(val startMs:Long,val endMs:Long?)
    // Cancellation and final evidence publication use the same gate. Binder
    // interruption is best effort, so a late result must not update timing or
    // acquire a final PNG name after the enclosing fixture has closed its lease.
    private class CaptureLease {
        val timing=AtomicReference<FirstCapture>()
        private var cancelled=false
        @Synchronized fun cancel(){cancelled=true}
        private fun checkActive(){
            if(cancelled||Thread.currentThread().isInterrupted)
                throw InterruptedException("Reader screenshot cancelled")
        }
        @Synchronized fun record(value:FirstCapture){
            checkActive()
            timing.set(value)
        }
        @Synchronized fun publish(temp:File,target:File){
            checkActive()
            check(!target.exists()&&temp.renameTo(target)){"Could not publish reader screenshot"}
        }
    }
    private class ClosedTextNotPresented:RuntimeException("Actual closed native text page not presented")
    private fun screenshot(out:File,name:String,lease:CaptureLease=CaptureLease(),
        accept:((Bitmap)->Boolean)?=null):Bitmap =
        bounded("whole-display",onCancel=lease::cancel){
            val start=SystemClock.uptimeMillis()
            lease.record(FirstCapture(start,null))
            val b=checkNotNull(inst.uiAutomation.takeScreenshot())
            val end=SystemClock.uptimeMillis()
            var temporary:File?=null
            try{
                lease.record(FirstCapture(start,end))
                assertEquals(1440,b.width);assertEquals(3168,b.height)
                if(accept!=null&&!accept(b))throw ClosedTextNotPresented()
                // A sibling temporary on the same fixture filesystem stays outside
                // the archived output directory until the gated final rename.
                val temp=File.createTempFile("reader-capture-",".part",checkNotNull(out.parentFile))
                temporary=temp
                temp.outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}
                lease.publish(temp,File(out,name+".png"))
                b
            }catch(t:Throwable){b.recycle();throw t}
            finally{temporary?.delete()}
        }
    // Actual closed synthetic text must occupy separated upper/lower body
    // bands. A model-ready Loading... screen has no glyphs in either band.
    private fun closedTextPresented(b:Bitmap):Boolean {
        fun band(top:Double,bottom:Double):Boolean {
            var samples=0;var dark=0;var light=0
            for(y in (b.height*top).toInt() until (b.height*bottom).toInt() step 6)
                for(x in (b.width*.10).toInt() until (b.width*.90).toInt() step 6){
                    val c=b.getPixel(x,y)
                    val lum=.2126*Color.red(c)+.7152*Color.green(c)+.0722*Color.blue(c)
                    samples++;if(lum<100)dark++; if(lum>130)light++
                }
            return dark>=samples/100&&dark<samples/2&&light>samples/2
        }
        return band(.12,.37)&&band(.62,.87)
    }

    private fun closedTextScreenshot(out:File,name:String):Bitmap {
        // Bounded observation, not an opening retry; no invalid baseline is
        // published as accepted evidence. Keep the last actual PNG on failure.
        // Exactly two bounded captures at most; each has the original 10s deadline.
        try{return screenshot(out,name,accept=::closedTextPresented)}
        catch(_:ClosedTextNotPresented){}
        val last=screenshot(out,name)
        if(closedTextPresented(last))return last
        last.recycle();throw AssertionError("Closed native reader text was not physically presented")
    }

    private class DisplaySample(val width:Int,val height:Int,val colors:IntArray) {
        fun at(x:Int,y:Int)=colors[(y/12)*((width+11)/12)+x/12]
        companion object {
            fun from(b:Bitmap):DisplaySample {
                val colors=IntArray(((b.width+11)/12)*((b.height+11)/12))
                var i=0
                for(y in 0 until b.height step 12)for(x in 0 until b.width step 12)colors[i++]=b.getPixel(x,y)
                return DisplaySample(b.width,b.height,colors)
            }
        }
    }
    // This inexpensive first-display check rejects a stale ordinary text
    // frame; it is not a blur metric and cannot replace full-display review.
    private fun firstDisplayChange(closed:DisplaySample,first:DisplaySample,area:Rect):JSONObject {
        check(closed.width==first.width&&closed.height==first.height)
        val roi=Rect(area).apply{inset((width()*.10f).toInt(),(height()*.10f).toInt())}
        check(roi.width()>0&&roi.height()>0&&Rect(0,0,closed.width,closed.height).contains(roi))
        var n=0;var changed=0
        for(y in ((roi.top+11)/12)*12 until roi.bottom step 12)
            for(x in ((roi.left+11)/12)*12 until roi.right step 12){
                val a=closed.at(x,y);val b=first.at(x,y)
                val delta=maxOf(kotlin.math.abs(Color.red(a)-Color.red(b)),
                    kotlin.math.abs(Color.green(a)-Color.green(b)),kotlin.math.abs(Color.blue(a)-Color.blue(b)))
                n++;if(delta>=20)changed++
            }
        return JSONObject().put("roi",JSONArray(listOf(roi.left,roi.top,roi.right,roi.bottom)))
            .put("samples",n).put("changed",changed)
    }

    /** The source is the actual native TXT page; prove real glyph-like dark
     * contrast exists inside each later card ROI in the unoccluded screenshot.
     * This is not an optical metric or a replacement for whole-display review. */
    private fun glyphEvidence(closed:Bitmap,area:Rect):JSONObject {
        val roi=Rect(area).apply{inset((width()*.10f).toInt(),(height()*.10f).toInt())}
        check(roi.width()>0&&roi.height()>0&&Rect(0,0,closed.width,closed.height).contains(roi))
        val hist=IntArray(256);var n=0
        for(y in roi.top until roi.bottom step 3)for(x in roi.left until roi.right step 3){
            val c=closed.getPixel(x,y)
            val lum=(.2126*Color.red(c)+.7152*Color.green(c)+.0722*Color.blue(c)).toInt().coerceIn(0,255)
            hist[lum]++;n++
        }
        var count=0;var background=0
        while(background<255&&count+hist[background]<n*7/10){count+=hist[background];background++}
        val dark=hist.take((background-25).coerceAtLeast(0)).sum()
        assertTrue("Actual underlying text contrast in $roi",n>100&&dark>=16&&dark<n/2)
        return JSONObject().put("roi",JSONArray(listOf(roi.left,roi.top,roi.right,roi.bottom)))
            .put("samples",n).put("backgroundLuma70",background).put("darkSamples",dark)
    }

    // Bounded raw Window frame measurements. The listener is attached to the
    // real reader Window only, on a dedicated HandlerThread. No UI-thread JSON,
    // screenshots, content or provider values enter the metric callback.
    private class OpeningFrameProbe(private val window: Window) {
        private data class Sample(val vsync:Long,val actualVsync:Long,val firstDraw:Long,val total:Long,val layout:Long,val draw:Long,
            val sync:Long,val command:Long,val swap:Long,val gpu:Long,val deadline:Long)
        private val thread=HandlerThread("reader-opening-frame-metrics").apply{start()}
        private val handler=Handler(thread.looper)
        private val lock=Any()
        private val samples=ArrayList<Sample>(120)
        private var dropped=0L
        private var overflow=0L
        private var running=true
        private val listener=Window.OnFrameMetricsAvailableListener{ observed, metrics, lost ->
            if(observed===window) synchronized(lock){
                if(running){
                    dropped+=lost.coerceAtLeast(0).toLong()
                    if(samples.size>=120) overflow++ else samples+=Sample(
                        metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
                        metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME),metrics.getMetric(FrameMetrics.TOTAL_DURATION),metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                        metrics.getMetric(FrameMetrics.DRAW_DURATION),metrics.getMetric(FrameMetrics.SYNC_DURATION),
                        metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION),
                        metrics.getMetric(FrameMetrics.GPU_DURATION),metrics.getMetric(FrameMetrics.DEADLINE))
                }
            }
        }
        // Called on main, before the real tap. Only the exact Window is accepted.
        fun attach(){ window.addOnFrameMetricsAvailableListener(listener,handler) }
        // Called on main after the scoped visible/animation interval only.
        fun detach(){window.removeOnFrameMetricsAvailableListener(listener)}
        fun finish():JSONObject {
            val barrier=CountDownLatch(1)
            val drained=handler.post{barrier.countDown()}&&barrier.await(3,TimeUnit.SECONDS)
            val snapshot=synchronized(lock){running=false;Triple(samples.toList(),dropped,overflow)}
            thread.quitSafely();thread.join(1000)
            return JSONObject().put("drained",drained&&!thread.isAlive).put("dropped",snapshot.second).put("overflow",snapshot.third)
                .put("frames",JSONArray(snapshot.first.map{r->JSONObject().put("vsyncNs",r.vsync).put("actualVsyncNs",r.actualVsync)
                    .put("firstDrawFrame",r.firstDraw).put("totalNs",r.total)
                    .put("layoutNs",r.layout).put("drawNs",r.draw).put("syncNs",r.sync).put("commandNs",r.command)
                    .put("swapNs",r.swap).put("gpuNs",r.gpu).put("deadlineNs",r.deadline)}))
        }
    }
    private fun perfNative(r:ReaderMenuOpeningRecording?):Any=r?.let{record->record.debugTiming?.let{t->JSONObject()
        .put("firstStartedNs",t.firstStartedNs).put("firstDurationNs",t.firstDurationNs)
        .put("admittedStartedNs",t.admittedStartedNs).put("admittedDurationNs",t.admittedDurationNs)
        .put("successfulCaptures",t.successfulCaptures).put("admittedCaptureCount",record.captures).apply {
            if (t.firstMaskMode != null || t.admittedMaskMode != null) {
                put("firstMaskMode",t.firstMaskMode ?: JSONObject.NULL)
                put("firstMaskExtentPx",t.firstMaskExtentPx ?: JSONObject.NULL)
                put("admittedMaskMode",t.admittedMaskMode ?: JSONObject.NULL)
                put("admittedMaskExtentPx",t.admittedMaskExtentPx ?: JSONObject.NULL)
            }
        }}}?:JSONObject.NULL

    @Test fun actualNormalReaderGlassFirstOpenAndReopenNoWhiteFlash()=runOpening(false)
    @Test fun actualNormalReaderPopupPerformanceTwoOpenings()=runOpening(true)
    @Test fun actualNormalReaderPopupPassiveChildDiagnosticTwoOpenings()=runOpening(true,passiveDiagnostic=true)
    @Test fun actualReaderDirectionalOpticsTwoOpenings()=runOpening(true,directionalDiagnostic=true)
    private fun runOpening(performanceOnly:Boolean,passiveDiagnostic:Boolean=false,directionalDiagnostic:Boolean=false){
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        val args=InstrumentationRegistry.getArguments()
        val directionalMode=args.getString("reader_directional_motion")
        require(if(directionalDiagnostic)io.legado.app.BuildConfig.DEBUG&&performanceOnly&&!passiveDiagnostic&&
            directionalMode in setOf("control-v1","moving-v1") else directionalMode==null)
        val movingDirectional=directionalMode=="moving-v1"
        val directionalFixture=args.getString("reader_directional_fixture")
        val directionalMumu=directionalDiagnostic&&directionalFixture=="legado-test-api35"
        require(directionalFixture==null||directionalMumu)
        if(directionalMumu){
            require(args.getString("reader_opening_fixture")=="dedicated-legado-test-only")
            require(Build.VERSION.SDK_INT==35&&Build.FINGERPRINT==checkNotNull(args.getString("reader_directional_guest_fingerprint")))
            assertEquals(280,ctx.resources.displayMetrics.densityDpi)
            val owner=checkNotNull(args.getString("reader_directional_owner"))
            val marker=File(ctx.dataDir,"reader-menu-directional-owner")
            check(owner.matches(Regex("[a-f0-9]{48}"))&&ctx.applicationInfo.uid in 10000..19999&&
                marker.isFile&&!java.nio.file.Files.isSymbolicLink(marker.toPath())&&marker.length()==48L&&
                marker.canonicalFile.parentFile==ctx.dataDir.canonicalFile&&marker.readText(Charsets.US_ASCII)==owner)
            check(directionalMumuOffline())
            // Only known synthetic URL is permitted. The host must verify exact
            // /sdcard/Download/Legado-Test.txt SHA before providing this arg.
            val knownUrl=FileDoc.fromUri(Uri.fromFile(File("/sdcard/Download/Legado-Test.txt")),false).toString()
            val bookUrls=runBlocking { withTimeout(5000) { appDb.bookDao.flowAll().first() } }.map { it.bookUrl }
            check(bookUrls.isEmpty() || (bookUrls==listOf(knownUrl)&&args.getString("reader_directional_existing_synthetic")==knownUrl))
        } else {
            require(args.getString("reader_opening_fixture")=="disposable-emulator-only")
            require(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
            assertEquals(560,ctx.resources.displayMetrics.densityDpi)
        }
        check(offline()&&ReadBook.book==null&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        assertTrue(ValueAnimator.areAnimatorsEnabled())
        fun requirePerformanceOwner(){
            if(!performanceOnly)return
            val owner=checkNotNull(InstrumentationRegistry.getArguments().getString("reader_performance_owner"))
            val marker=File(ctx.dataDir,"reader-menu-performance-owner")
            check(owner.matches(Regex("[a-f0-9]{48}"))&&ctx.applicationInfo.uid in 10000..19999&&
                marker.isFile&&!java.nio.file.Files.isSymbolicLink(marker.toPath())&&marker.length()==48L&&
                marker.canonicalFile.parentFile==ctx.dataDir.canonicalFile&&marker.readText(Charsets.US_ASCII)==owner)
        }
        requirePerformanceOwner()
        val maskExperimentArg=InstrumentationRegistry.getArguments().getString("reader_performance_masked_effect")
        require(maskExperimentArg==null || (io.legado.app.BuildConfig.DEBUG && performanceOnly && maskExperimentArg=="fused-v1"))
        val passiveMode=InstrumentationRegistry.getArguments().getString("reader_performance_passive_child")
        require(if(passiveDiagnostic)io.legado.app.BuildConfig.DEBUG&&performanceOnly&&
            maskExperimentArg==null&&passiveMode!=null&&passiveMode in setOf("control-v1","prepared-v1") else passiveMode==null)
        require(!directionalDiagnostic || (maskExperimentArg==null && passiveMode==null))
        val maskExperiment=maskExperimentArg=="fused-v1"
        check(!ReaderMenuMaskedStrongEffectExperiment.enabled)
        val parent=File(ctx.filesDir.canonicalFile,"visual-device-instrumentation")
        if(performanceOnly)check(!java.nio.file.Files.isSymbolicLink(parent.toPath())&&parent.canonicalFile.parentFile==ctx.filesDir.canonicalFile)
        val out=if(directionalDiagnostic)File(parent,"reader-menu-directional") else if(performanceOnly)File(parent,"reader-menu-performance") else File(ctx.filesDir,"visual-device-instrumentation/reader-menu-opening")
        check(!out.exists()&&!java.nio.file.Files.isSymbolicLink(out.toPath())&&out.mkdirs())
        val trace=JSONArray()
        val records=JSONArray()
        val diagnostics=JSONArray()
        val performance=JSONArray()
        val passiveRows=JSONArray()
        val directionalRows=JSONArray()
        var directionalComplete=false
        fun persistDirectional(){if(directionalDiagnostic)File(out,"directional-draw-intent.json").writeText(JSONObject()
            .put("scope","R13_DIRECTIONAL_DRAW_INTENT_NOT_PHYSICAL_DISPLAY").put("mode",directionalMode)
            .put("mumuApi35",directionalMumu).put("fixtureComplete",directionalComplete).put("opens",directionalRows).toString(2))}
        fun drawIntents(rows:List<ReadMenu.DirectionalDraw>)=JSONArray(rows.map{v->JSONObject()
            .put("epoch",v.epoch).put("atMs",v.atMs).put("fraction",v.fraction.toDouble())
            .put("topHeight",v.topHeight).put("topOffset",v.topOffset)
            .put("bottomHeight",v.bottomHeight).put("bottomOffset",v.bottomOffset).put("closing",v.closing)})
        var passiveComplete=false
        var lateRejected=0
        var structuralUnobserved=false
        fun persistPassive(){if(passiveDiagnostic)File(out,"passive-child-diagnostic.json").writeText(JSONObject()
            .put("scope","R8_PASSIVE_CHILD_AB_V1_DIAGNOSTIC_ONLY").put("mode",passiveMode)
            .put("fusedMask",false).put("fixtureComplete",passiveComplete).put("opens",passiveRows).toString(2))}
        fun persistPerf(){if(performanceOnly)File(out,"performance.json").writeText(JSONObject()
            .put("scope",if(directionalDiagnostic)"R13_DIRECTIONAL_WINDOW_METRICS_DIAGNOSTIC_ONLY"
                else if(passiveDiagnostic)"R8_PASSIVE_CHILD_AB_V1_WINDOW_METRICS_DIAGNOSTIC_ONLY"
                else "ACTUAL_TWO_OPENING_WINDOW_FRAME_METRICS_MOUNT_ATTRIBUTION_V1_DIAGNOSTIC_ONLY")
            .put("opens",performance).toString(2))}
        var cancelled:Any=JSONObject.NULL
        fun persist(){File(out,"opening.json").writeText(JSONObject().put("frames",trace).put("opens",records)
            .put("pendingCancellation",cancelled).put("diagnostics",diagnostics).toString(2))}
        val pref=ctx.defaultSharedPreferences
        val keys=listOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,PreferKey.showReadTitleAddition,
            PreferKey.showBrightnessView,PreferKey.themeMode)+UiDesignPreferences.glassSurfaceKeys
        val saved=pref.all.filterKeys{it in keys}
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val oldEngine=AppConfig.textReadEngine;val oldEink=AppConfig.isEInkMode;val oldTheme=AppConfig.themeMode
        val oldDesign=UiDesignPreferences.read(ctx);val oldBlur=UiDesignPreferences.readGlassBlur(ctx)
        val oldOpacity=UiDesignPreferences.readReaderGlassOpacity(ctx)
        val directionalCache=if(directionalDiagnostic)java.nio.file.Files.createTempDirectory(
            ctx.cacheDir.toPath(),"reader-directional-").toFile() else null
        val file=if(directionalCache!=null)File(directionalCache,"Legado-Directional-Test.txt") else
            File.createTempFile("reader-menu-opening-fixture-",".txt",ctx.cacheDir)
        val marker="Synthetic opening reader"
        if(directionalDiagnostic)file.writeText("Chapter 1\n"+(1..120).joinToString(""){n->
            "$marker $n 雨后山间薄雾渐散，林中落叶轻响。灰瓦石桥连着街角，灯影在水中摇曳。\n"+
            "巷口旧木门缓缓开启，纸上墨色深浅交错。湖边芦苇随风起伏，远处白鹭掠过平静水面。\n"})
        else file.writeText("Chapter 1\n"+(marker+" 雨后山间薄雾渐散，林中落叶轻响。灰瓦石桥连着街角，灯影在水中摇曳。\n"+
            "巷口旧木门缓缓开启，纸上墨色深浅交错。湖边芦苇随风起伏，远处白鹭掠过平静水面。\n").repeat(120))
        val uri=Uri.fromFile(file);val expectedUrl=FileDoc.fromUri(uri,false).toString()
        val book=try{check(appDb.bookDao.getBook(expectedUrl)==null);LocalBook.importFile(uri).also{check(it.bookUrl==expectedUrl)}}
        catch(t:Throwable){file.delete();directionalCache?.delete();throw t}
        try{
            main("configure normal text reader"){
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putBoolean(PreferKey.showReadTitleAddition,true).putBoolean(PreferKey.showBrightnessView,true).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.themeMode="1";AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,oldDesign.copy(engine=UiDesignEngine.MIUIX,colorMode=UiDesignColorMode.SEED,
                    seedArgb=0xffa92525.toInt(),paletteStyle="TONAL_SPOT",glass=true))
                UiDesignPreferences.writeGlassBlur(ctx,UiGlassBlurStrength.HIGH)
                UiDesignPreferences.writeGlassSurface(ctx,UiGlassSurface.READER_TOP,UiGlassSurfaceSettings(UiGlassBlurStrength.HIGH,39))
                UiDesignPreferences.writeGlassSurface(ctx,UiGlassSurface.READER_BOTTOM,UiGlassSurfaceSettings(UiGlassBlurStrength.HIGH,39))
            }
            for(surface in listOf(UiGlassSurface.READER_TOP,UiGlassSurface.READER_BOTTOM)){
                assertEquals(UiGlassSurfaceSettings(UiGlassBlurStrength.HIGH,39),UiDesignPreferences.readGlassSurface(ctx,surface))
            }
            requirePerformanceOwner()
            check(!ReaderMenuMaskedStrongEffectExperiment.enabled)
            ReaderMenuMaskedStrongEffectExperiment.enabled=maskExperiment
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(entry).use{scenario->
                lateinit var reader:ReadBookActivity;lateinit var source:View;lateinit var native:View;lateinit var menu:ReadMenu;lateinit var root:View
                scenario.onActivity{
                    reader=it;source=checkNotNull(it.findViewById(R.id.read_content_container))
                    native=checkNotNull(it.findViewById(R.id.read_view));menu=checkNotNull(it.findViewById(R.id.read_menu))
                    root=it.window.decorView
                }
                await("real native reader text and closed menu"){main("reader ready"){
                    reader.hasWindowFocus()&&ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&
                        ReadBook.curTextChapter?.pages?.any{it.text.contains(marker)}==true&&source.isShown&&native.isShown&&
                        !menu.isShown&&menu.childCount==0&&root.isHardwareAccelerated
                }}
                val pos=main("reader position"){ReadBook.durChapterIndex to ReadBook.durChapterPos}
                fun stillReader(){assertTrue(main("same reader"){
                    !reader.isFinishing&&!reader.isDestroyed&&reader.hasWindowFocus()&&ReadBook.book?.bookUrl==book.bookUrl&&
                        pos==(ReadBook.durChapterIndex to ReadBook.durChapterPos)&&source===reader.findViewById<View>(R.id.read_content_container)&&
                        native===reader.findViewById<View>(R.id.read_view)&&native.isShown&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun
                })}
                var priorEpoch:Long?=null
                for(index in 1..2){
                    val prefix="open"+index
                    stillReader()
                    requirePerformanceOwner()
                    val passiveProbe=if(passiveDiagnostic)PassiveChildProbe(menu,source) else null
                    val lateFailures=mutableListOf<String>()
                    fun lateGate(code:String,block:()->Unit){
                        if(!passiveDiagnostic){block();return}
                        try{block()}catch(e:AssertionError){lateFailures+=code}
                    }
                    val passiveRow=if(passiveDiagnostic)JSONObject().put("open",index)
                        .put("epoch",JSONObject.NULL).put("structure",JSONObject.NULL)
                        .put("strictLateFailures",JSONArray()).put("strictOpeningRecorded",false)
                        .put("closedAndUnmounted",false).put("sameReaderPage",false) else null
                    if(passiveRow!=null){
                        passiveRows.put(passiveRow)
                        main("R8 exact preopen opt-in"){
                            check(!menu.isShown&&menu.childCount==0&&!ReaderMenuMaskedStrongEffectExperiment.enabled)
                            menu.readerPassiveChildExperimentForTest=passiveMode=="prepared-v1"
                        }
                    }
                    val directionalRow=if(directionalDiagnostic)JSONObject().put("open",index)
                        .put("epoch",JSONObject.NULL).put("drawIntent",JSONArray()) else null
                    if(directionalRow!=null){
                        directionalRows.put(directionalRow);persistDirectional()
                        if(directionalMumu)check(directionalMumuOffline())
                        main("directional exact closed preopen"){
                            check(!menu.isShown&&menu.childCount==0&&!ReaderMenuMaskedStrongEffectExperiment.enabled)
                            check(!menu.readerPassiveChildExperimentForTest)
                            menu.readerDirectionalOpticsForTest=movingDirectional
                        }
                    }
                    val before=closedTextScreenshot(out,prefix+"-closed")
                    val closedSample=DisplaySample.from(before)
                    val firstSample=AtomicReference<DisplaySample>()
                    val firstSignal=CountDownLatch(1)
                    val commitSignal=CountDownLatch(1)
                    val firstCommitted=AtomicReference<Long>()
                    val firstObservation=AtomicReference<ReadMenu.FirstVisibleObservation>()
                    val frames=mutableListOf<OpeningTraceRow>()
                    var active=true
                    val listener=ViewTreeObserver.OnPreDrawListener{
                        if(active&&frames.size<180){
                            val time=SystemClock.uptimeMillis()
                            val pre=menu.openingPresentationForTest
                            val shown=menu.isShown
                            root.viewTreeObserver.registerFrameCommitCallback{
                                val commit=SystemClock.uptimeMillis()
                                val deliver={
                                    if(active&&frames.size<180){

                                        val post=menu.openingPresentationForTest
                                        frames+=OpeningTraceRow(time,commit,SystemClock.uptimeMillis(),shown,pre,post)
                                        // Independent hardware commit associated with an exposed draw attempt,
                                        // not a claim of physical scanout or complete moving-card pixels.
                                        if(movingDirectional){
                                            val receipt=firstObservation.get()?.receipt
                                            val at=receipt?.firstVisibleMs
                                            if(receipt!=null&&at!=null&&post!=null&&receipt.epoch==post.epoch&&
                                                post.visibleDraws>0&&at in time..commit&&firstCommitted.compareAndSet(null,commit))
                                                commitSignal.countDown()
                                        }
                                    }
                                    Unit
                                }
                                if(Looper.myLooper()==Looper.getMainLooper())deliver() else handler.post{deliver()}
                            }
                        }
                        true
                    }
                    val captureLease=CaptureLease()
                    val armedEpoch=main("trace and first actual dispatch pre-registration"){
                        val legacyCommit:((Long)->Unit)?=if(movingDirectional)null else {whenMs->
                            firstCommitted.set(whenMs);commitSignal.countDown()
                        }
                        val epoch=menu.armFirstVisibleFrameForTest(commit=legacyCommit) { observation ->
                            passiveProbe?.onFirst(observation)
                            firstObservation.set(observation)
                            firstSignal.countDown()
                        }
                        root.viewTreeObserver.addOnPreDrawListener(listener)
                        passiveProbe?.let{it.epoch=epoch;root.viewTreeObserver.addOnGlobalLayoutListener(it.listener)}
                        epoch
                    }
                    passiveRow?.put("epoch",armedEpoch)
                    directionalRow?.put("epoch",armedEpoch);persistDirectional()
                    // Pre-start the independent receiver: synchronous input injection can
                    // itself wait on main, so don't wait for tap() to return before capture.
                    val captureTask=FutureTask(Callable {
                        val deadline=SystemClock.uptimeMillis()+15000L
                        check(firstSignal.await(15,TimeUnit.SECONDS)){"Actual reader menu did not dispatch first visible card"}
                        check(commitSignal.await((deadline-SystemClock.uptimeMillis()).coerceAtLeast(0L),TimeUnit.MILLISECONDS)){
                            "Actual first menu hardware frame did not commit"}
                        // Capture only after the exact admitted hardware frame
                        // was submitted. The original dispatch-to-capture
                        // <=500ms gate remains unchanged and can still fail.
                        val image=screenshot(out,prefix+"-first",captureLease)
                        try{firstSample.set(DisplaySample.from(image))}finally{image.recycle()}
                        Unit
                    })
                    Thread(captureTask,"reader-menu-first-capture-"+index).apply{isDaemon=true;start()}
                    val probe=if(performanceOnly)OpeningFrameProbe(reader.window) else null
                    var probeAttached=false
                    val perf=if(performanceOnly)JSONObject().put("open",index) else null
                    if(perf!=null)performance.put(perf)
                    var perfFinished=false
                    var perfOpeningComplete=false
                    fun recordPerfPartial(observed:ReadMenu.FirstVisibleObservation?,
                        lastStage:ReadMenu.OpeningStageTrace?=null,
                        lastReceipt:ReaderMenuOpeningReceipt?=null,
                        lastMotion:ReadMenu.StagedEntranceObservation?=null){
                        if(perf==null||perfOpeningComplete)return
                        val stage=observed?.stages ?: lastStage
                        val actual=observed?.receipt ?: lastReceipt
                        // This is a failure-only typed supplemental receipt, not
                        // a substitute for the strict first optical observation.
                        perf.put("partialStageSource",if(observed?.stages!=null)"FIRST_OBSERVATION"
                            else if(lastStage!=null)"LAST_AVAILABLE_STAGE" else "UNAVAILABLE")
                            .put("openingStartedMs",actual?.startedMs ?: JSONObject.NULL)
                            .put("firstDrawMs",actual?.firstVisibleMs ?: JSONObject.NULL)
                            .put("firstCommitMs",firstCommitted.get() ?: JSONObject.NULL)
                            .put("motionStartedMs",lastMotion?.startedMs ?: JSONObject.NULL)
                            .put("motionFinishedMs",lastMotion?.finishedMs ?: JSONObject.NULL)
                            .put("mountStartMs",stage?.mountStartMs ?: JSONObject.NULL)
                            .put("mountFinishedMs",stage?.mountFinishedMs ?: JSONObject.NULL)
                            .put("firstComposeCommitMs",stage?.firstComposeCommitMs ?: JSONObject.NULL)
                            .put("mountDetail",stage?.let { JSONObject(it.mountDetail) } ?: JSONObject.NULL)
                            .put("topMeasureMs",stage?.topMeasure?.atMs ?: JSONObject.NULL)
                            .put("bottomMeasureMs",stage?.bottomMeasure?.atMs ?: JSONObject.NULL)
                            .put("positivePlanMs",stage?.positivePlanMs ?: JSONObject.NULL)
                            .put("topNative",perfNative(stage?.drawProof?.top))
                            .put("bottomNative",perfNative(stage?.drawProof?.bottom))
                            .put("settledObservedMs",JSONObject.NULL)
                            .put("observedThroughNs",System.nanoTime())
                    }
                    fun stopPerf(){
                        if(probe==null||perfFinished)return
                        perfFinished=true
                        // Never let diagnostic teardown turn a failed opening into a pass.
                        try{if(probeAttached)main("detach actual Window metrics"){probe.detach()}}
                        finally{perf?.put("windowMetrics",probe.finish());persistPerf()}
                    }
                    val opened=SystemClock.uptimeMillis()
                    val openedNs=if(performanceOnly)System.nanoTime() else 0L
                    perf?.put("tapAnchorUptimeMs",opened)?.put("tapAnchorNs",openedNs)
                    val diagnostic=JSONObject().put("open",index).put("tapMs",opened)
                        .put("firstCaptureStartMs",JSONObject.NULL).put("firstCaptureEndMs",JSONObject.NULL)
                        .put("first",JSONObject.NULL).put("stagesAtFirst",JSONObject.NULL)
                        .put("stagesAtSettled",JSONObject.NULL).put("settledObservedMs",JSONObject.NULL)
                        .put("lastStages",JSONObject.NULL)
                        .put("motionAtFirst",JSONObject.NULL).put("motionAtSettled",JSONObject.NULL)
                        .put("exactMotionCommitMs",JSONObject.NULL)
                        .put("motionAfterClose",JSONObject.NULL)
                        .put("firstDisplayChange",JSONObject.NULL)
                    diagnostics.put(diagnostic)
                    try{
                        if(probe!=null){main("attach exact reader Window metrics"){probe.attach()};probeAttached=true}
                        val point=main("touch center"){rect(native).let{it.centerX() to it.centerY()}}
                        if(perf!=null){
                            val actualDown=AtomicReference<Pair<Long,Long>>()
                            perf.put("tapDispatchUptimeMs",SystemClock.uptimeMillis()).put("tapDispatchNs",System.nanoTime())
                            tap(point.first,point.second){ms,ns->actualDown.set(ms to ns)}
                            val down=checkNotNull(actualDown.get())
                            perf.put("actualDownUptimeMs",down.first).put("actualDownNs",down.second)
                        }else tap(point.first,point.second)
                        try{captureTask.get(26,TimeUnit.SECONDS)}
                        catch(f:ExecutionException){throw(f.cause?:f)}
                        catch(_:TimeoutException){throw AssertionError("Reader first capture deadline")}
                        finally{
                            val observed=firstObservation.get()
                            val timing=captureLease.timing.get()
                            diagnostic.put("firstCaptureStartMs",timing?.startMs ?: JSONObject.NULL)
                                .put("firstCaptureEndMs",timing?.endMs ?: JSONObject.NULL)
                                .put("first",receipt(observed?.receipt)).put("stagesAtFirst",stages(observed?.stages))
                                .put("motionAtFirst",motion(observed?.motion))
                                .put("exactMotionCommitMs",firstCommitted.get() ?: JSONObject.NULL)
                            if(performanceOnly)runCatching{recordPerfPartial(observed)}
                            persist()
                        }
                        val observation=checkNotNull(firstObservation.get())
                        val timing=checkNotNull(captureLease.timing.get())
                        val first=observation.receipt
                        val captureStart=timing.startMs
                        val captureEnd=checkNotNull(timing.endMs)
                        assertEquals(armedEpoch,first.epoch)
                        assertTrue("New actual opening epoch",first.epoch!=priorEpoch)
                        // Retain the earliest actual display even if the gate fails.
                        requireGlass(first)
                        if(!movingDirectional)requireMotionArmed(observation.motion)
                        // This pause captures the actual settled presentation, not
                        // a readiness synchronization or a substitute for early evidence.
                        SystemClock.sleep(350)
                        await("both live native lenses"){main("ready lenses"){lenses(menu).let{
                            it.size==2&&it.all{v->v.glassReady&&v.nativeCapturePixels>0&&v.nativeCaptureCount>0}
                        }}}
                        if(movingDirectional)await("directional settled draw intent"){main("directional settled"){
                            menu.directionalFractionForTest==1f && menu.directionalDrawsForTest.any{it.fraction==1f&&!it.closing}
                        }}
                        val settledObservation=main("settled receipt"){Pair(Triple(
                            checkNotNull(menu.openingPresentationForTest),menu.openingStagesForTest,SystemClock.uptimeMillis()),
                            checkNotNull(menu.stagedEntranceForTest))}
                        val exactMotionCommit=checkNotNull(firstCommitted.get())
                        val settledMotion=settledObservation.second
                        val settledTriple=settledObservation.first
                        val settled=settledTriple.first
                        diagnostic.put("stagesAtSettled",stages(settledTriple.second))
                            .put("settledObservedMs",settledTriple.third)
                            .put("motionAtSettled",motion(settledMotion))
                        persist()
                        // Retain the actual settled display even on motion assertion failure.
                        screenshot(out,prefix+"-settled").recycle()
                        val settledStages=checkNotNull(settledTriple.second)
                        if(perf!=null){
                            val firstStage=checkNotNull(observation.stages)
                            perf.put("firstDrawMs",first.firstVisibleMs).put("firstCommitMs",exactMotionCommit)
                                .put("openingStartedMs",first.startedMs).put("motionStartedMs",settledMotion.startedMs)
                                .put("motionFinishedMs",settledMotion.finishedMs)
                                .put("mountStartMs",firstStage.mountStartMs).put("mountFinishedMs",firstStage.mountFinishedMs)
                                .put("firstComposeCommitMs",firstStage.firstComposeCommitMs)
                                .put("mountDetail",JSONObject(firstStage.mountDetail))
                                .put("topMeasureMs",firstStage.topMeasure?.atMs).put("bottomMeasureMs",firstStage.bottomMeasure?.atMs)
                                .put("positivePlanMs",firstStage.positivePlanMs)
                                .put("topNative",perfNative(firstStage.drawProof?.top)).put("bottomNative",perfNative(firstStage.drawProof?.bottom))
                                .put("settledObservedMs",settledTriple.third).put("observedThroughNs",System.nanoTime())
                            perf.remove("partialStageSource")
                            perfOpeningComplete=true
                            stopPerf()
                        }
                        assertNotNull("Actual top native callback received by settled",settledStages.topReadyCallbackMs)
                        assertNotNull("Actual bottom native callback received by settled",settledStages.bottomReadyCallbackMs)
                        val insetProof = checkNotNull(observation.stages?.drawProof).insets
                        assertTrue("Fixture has nonzero system bar insets",insetProof.insetTop>0&&insetProof.insetBottom>0)
                        val safeTop = insetProof.rootTop+insetProof.insetTop
                        val safeBottom = insetProof.rootBottom-insetProof.insetBottom
                        assertTrue("Actual first top and bottom cards are within stable system-bar safe window",
                            safeTop<safeBottom && insetProof.topTop>=safeTop && insetProof.topBottom<=safeBottom &&
                                insetProof.bottomTop>=safeTop && insetProof.bottomBottom<=safeBottom &&
                                insetProof.topTop<insetProof.topBottom && insetProof.bottomTop<insetProof.bottomBottom)
                        requireGlass(settled)
                        assertEquals(first.epoch,settled.epoch);assertEquals(first.firstVisible,settled.firstVisible)
                        assertEquals(first.firstVisibleTopRevision,settled.firstVisibleTopRevision)
                        assertEquals(first.firstVisibleBottomRevision,settled.firstVisibleBottomRevision)
                        val nativeEvidence=main("actual lens and glyph geometry"){lensJson(menu)}
                        assertEquals(2,nativeEvidence.length())
                        val glyphs=JSONObject()
                        val displayChanges=JSONObject()
                        for(i in 0 until nativeEvidence.length()){
                            val v=nativeEvidence.getJSONObject(i);val r=v.getJSONArray("rect")
                            assertTrue("Actual producer revision",v.getLong("revision")>=0L)
                            val area=Rect(r.getInt(0),r.getInt(1),r.getInt(2),r.getInt(3))
                            glyphs.put(v.getString("region"),glyphEvidence(before,area))
                            displayChanges.put(v.getString("region"),firstDisplayChange(closedSample,checkNotNull(firstSample.get()),area))
                        }
                        assertEquals(setOf("top","bottom"),glyphs.keys().asSequence().toSet())
                        diagnostic.put("firstDisplayChange",displayChanges);persist()
                        if(!movingDirectional)for(region in listOf("top","bottom")){
                            val change=displayChanges.getJSONObject(region)
                            val n=change.getInt("samples");val changed=change.getInt("changed")
                            lateGate(if(region=="top")"FIRST_DISPLAY_TOP" else "FIRST_DISPLAY_BOTTOM"){
                                assertTrue("Actual first display changes in $region",n>100&&changed*10>=n)
                            }
                        }
                        requireMotionReset(settledMotion)
                        if(!movingDirectional){
                        val motionStarted=checkNotNull(settledMotion.startedMs)
                        val motionFinished=checkNotNull(settledMotion.finishedMs)
                        assertEquals(exactMotionCommit,checkNotNull(settledMotion.committedMs))
                        assertTrue("Motion starts only after exact admitted hardware frame commit",
                            exactMotionCommit>=checkNotNull(first.firstVisibleMs)&&motionStarted>=exactMotionCommit)
                        assertTrue("First physical capture starts only after committed frame",captureStart>=exactMotionCommit)
                        lateGate("MOTION_INTERMEDIATES"){
                            assertTrue("Actual intermediate animation updates before settled",
                                settledMotion.intermediateUpdates>0 && motionFinished>motionStarted &&
                                    motionFinished<=settledTriple.third && motionFinished-motionStarted<=1000L)
                        }
                        } else assertTrue("First capture after independently associated frame commit",captureStart>=exactMotionCommit)
                        val committedFrames=main("stop early trace"){
                            active=false;root.viewTreeObserver.removeOnPreDrawListener(listener);frames.toList()
                        }.map(::traceRow)
                        assertTrue("Actual committed-frame trace must not be saturated",committedFrames.size in 1..179)
                        val visible=committedFrames.filter{row->
                            row.getLong("preMs")>=opened&&row.getLong("commitMs")>=checkNotNull(first.firstVisibleMs)&&row.getBoolean("shown")&&
                                (row.opt("post") as? JSONObject)?.let{it.optLong("epoch")==first.epoch&&it.optInt("visibleDraws")>0}==true
                        }
                        assertTrue("First visible draw independently frame-committed",visible.isNotEmpty())
                        val firstCommit=visible.first().getLong("commitMs")
                        val firstDraw=checkNotNull(first.firstVisibleMs)
                        if(passiveDiagnostic)assertTrue("Joined first capture frame interval",
                            firstCommit>=firstDraw&&captureEnd>=firstCommit)
                        lateGate("EARLY_CAPTURE"){
                            assertTrue("Early capture near first committed display",firstCommit>=firstDraw&&captureStart<=firstDraw+500&&captureEnd>=firstCommit)
                        }
                        for(row in committedFrames){
                            for(key in listOf("pre","post")){
                                val r=row.opt(key) as? JSONObject ?: continue
                                if(r.optLong("epoch")!=first.epoch)continue
                                assertTrue("Only healthy opening phases",r.getString("phase") in setOf("WAITING","GLASS"))
                                if(r.getBoolean("withheld")){
                                    assertTrue("No drawn/interactable pending card",r.getInt("visibleDraws")==0&&r.isNull("firstVisible")&&r.isNull("firstVisibleMs")&&
                                        r.isNull("firstVisibleTopRevision")&&r.isNull("firstVisibleBottomRevision"))
                                }
                                if(r.getString("phase")=="WAITING")assertTrue(r.getBoolean("withheld"))
                                if(r.getInt("visibleDraws")>0){
                                    assertFalse(r.getBoolean("withheld"))
                                    assertEquals("GLASS",r.getString("phase"))
                                    assertEquals(frame(first.firstVisible).toString(),r.getJSONObject("firstVisible").toString())
                                    assertEquals(frame(first.firstVisible).toString(),r.getJSONObject("committed").toString())
                                    assertEquals(checkNotNull(first.firstVisibleTopRevision),r.getLong("firstVisibleTopRevision"))
                                    assertEquals(checkNotNull(first.firstVisibleBottomRevision),r.getLong("firstVisibleBottomRevision"))
                                }
                            }
                        }
                        trace.put(JSONObject().put("open",index).put("rows",JSONArray(committedFrames)))
                        val strictRecorded=lateFailures.isEmpty()
                        if(strictRecorded)records.put(JSONObject().put("open",index).put("tapMs",opened).put("firstCaptureStartMs",captureStart)
                            .put("firstCaptureEndMs",captureEnd).put("firstCommitMs",firstCommit)
                            .put("first",receipt(first)).put("settled",receipt(settled)).put("lenses",nativeEvidence).put("glyphs",glyphs))
                        persist()
                        priorEpoch=settled.epoch
                        val close=main("dismiss point"){rect(native).let{it.centerX() to it.centerY()}}
                        tap(close.first,close.second)
                        if(movingDirectional&&index==2){
                            // Exercise actual owner reversal during the exit without injecting fake readiness.
                            await("directional middle exit"){main("directional exit progress"){
                                menu.isShown&&menu.directionalFractionForTest in 0.05f..0.95f &&
                                    menu.directionalDrawsForTest.lastOrNull()?.closing==true
                            }}
                            main("reverse actual menu owner"){menu.runMenuIn(anim=true)}
                            await("directional reversal settles"){main("reopened same epoch"){
                                menu.isShown&&menu.openingPresentationForTest?.epoch==armedEpoch&&
                                    menu.directionalFractionForTest==1f&&menu.directionalDrawsForTest.lastOrNull()?.closing==false
                            }}
                            tap(close.first,close.second)
                        }
                        await("fully closed and unmounted"){main("actual closed menu"){!menu.isShown&&menu.childCount==0&&lenses(menu).isEmpty()}}
                        if(directionalRow!=null){
                            val ds=main("actual directional drawn intents"){menu.directionalDrawsForTest}
                            val suppressed=main("directional suppression count"){menu.directionalSuppressedDrawsForTest}
                            val finalFraction=main("directional closed fraction"){menu.directionalFractionForTest}
                            directionalRow.put("drawIntent",drawIntents(ds)).put("suppressions",suppressed).put("finalFraction",finalFraction.toDouble())
                            persistDirectional()
                            if(movingDirectional){
                                assertTrue(ds.isNotEmpty()&&ds.size<96&&ds.all{it.epoch==armedEpoch&&it.topHeight>0&&it.bottomHeight>0})
                                assertTrue(ds.map{it.topHeight}.distinct().size==1&&ds.map{it.bottomHeight}.distinct().size==1)
                                assertTrue(ds.all{it.topOffset in -it.topHeight..0&&it.bottomOffset in 0..it.bottomHeight})
                                assertTrue(ds.any{!it.closing&&it.topOffset<0&&it.topOffset> -it.topHeight}&&
                                    ds.any{!it.closing&&it.bottomOffset>0&&it.bottomOffset<it.bottomHeight})
                                assertTrue(ds.any{it.closing&&it.topOffset<0&&it.topOffset> -it.topHeight}&&
                                    ds.any{it.closing&&it.bottomOffset>0&&it.bottomOffset<it.bottomHeight})
                                assertTrue(ds.any{!it.closing&&it.topOffset==0&&it.bottomOffset==0})
                                ds.zipWithNext().filter{(a,b)->a.closing==b.closing}.forEach{(a,b)->
                                    if(a.closing)assertTrue(b.topOffset<=a.topOffset&&b.bottomOffset>=a.bottomOffset)
                                    else assertTrue(b.topOffset>=a.topOffset&&b.bottomOffset<=a.bottomOffset)
                                }
                                val firstExposed=ds.first{it.topOffset> -it.topHeight||it.bottomOffset<it.bottomHeight}
                                assertTrue(checkNotNull(first.firstVisibleMs)>=firstExposed.atMs)
                                assertEquals(0f,finalFraction,0f);assertEquals(0,suppressed)
                                if(index==2)assertTrue(ds.zipWithNext().any{(a,b)->a.closing&&!b.closing&&a.epoch==b.epoch})
                            } else assertTrue(ds.isEmpty())
                        }
                        val closedMotion=main("closed foreground motion"){checkNotNull(menu.stagedEntranceForTest)}
                        diagnostic.put("motionAfterClose",motion(closedMotion))
                        requireMotionReset(closedMotion)
                        stillReader()
                        if(strictRecorded)records.getJSONObject(records.length()-1).put("closedAndUnmounted",true).put("sameReaderPage",true)
                        passiveRow?.put("strictOpeningRecorded",strictRecorded)?.put("closedAndUnmounted",true)?.put("sameReaderPage",true)
                        if(!strictRecorded)lateRejected++
                        persist()
                    }finally{
                        if(directionalRow!=null){
                            val partial=runCatching{main("partial directional draw intents"){menu.directionalDrawsForTest}}.getOrNull()
                            directionalRow.put("partialLast",partial?.let(::drawIntents)?:JSONObject.NULL);persistDirectional()
                        }
                        // Collect the actual last stage before the independent
                        // metrics listener is stopped. On failure its typed
                        // partial record survives even if the visual gate did not.
                        if(performanceOnly&&!perfOpeningComplete){
                            val last=runCatching{main("partial exact opening performance stage"){
                                Triple(menu.openingStagesForTest,menu.openingPresentationForTest,menu.stagedEntranceForTest)
                            }}.getOrNull()
                            runCatching{recordPerfPartial(firstObservation.get(),last?.first,last?.second,last?.third)}
                        }
                        if(performanceOnly)runCatching{stopPerf()}
                        captureLease.cancel()
                        captureTask.cancel(true)
                        val partialObservation=main("remove trace listener"){
                            menu.cancelFirstVisibleFrameForTest(armedEpoch)
                            active=false;root.viewTreeObserver.removeOnPreDrawListener(listener)
                            passiveProbe?.let{root.viewTreeObserver.removeOnGlobalLayoutListener(it.listener)}
                            frames.toList() to menu.openingStagesForTest
                        }
                        val observed=firstObservation.get()
                        val timing=captureLease.timing.get()
                        diagnostic.put("firstCaptureStartMs",timing?.startMs ?: JSONObject.NULL)
                            .put("firstCaptureEndMs",timing?.endMs ?: JSONObject.NULL)
                            .put("first",receipt(observed?.receipt)).put("stagesAtFirst",stages(observed?.stages))
                                .put("motionAtFirst",motion(observed?.motion))
                                .put("exactMotionCommitMs",firstCommitted.get() ?: JSONObject.NULL)
                            .put("lastStages",stages(partialObservation.second))
                        // Incomplete evidence on failure is retained, never promoted.
                        if(trace.length()<index){
                            trace.put(JSONObject().put("open",index).put("rows",JSONArray(partialObservation.first.map(::traceRow))))
                        }
                        if(passiveRow!=null&&passiveProbe!=null){
                            val structural=main("R8 bounded typed passive observation"){
                                passiveProbe.record(checkNotNull(passiveMode))
                            }
                            passiveRow.put("structure",structural).put("strictLateFailures",JSONArray(lateFailures))
                            if(structural.getString("structureStatus")=="UNOBSERVED_OR_AMBIGUOUS")structuralUnobserved=true
                            persistPassive()
                        }
                        persist()
                        before.recycle()
                    }
                }
                stillReader()
                if(passiveDiagnostic)main("R8 reset exact closed opt-in"){
                    check(!menu.isShown&&menu.childCount==0&&!ReaderMenuMaskedStrongEffectExperiment.enabled)
                    menu.readerPassiveChildExperimentForTest=false
                }
                if(directionalDiagnostic)main("directional reset closed flag"){
                    check(!menu.isShown&&menu.childCount==0)
                    menu.readerDirectionalOpticsForTest=false
                }
                if(!performanceOnly){
                // Separate deterministic pending-host cancellation AFTER the two
                // actual touch openings. This exercises the real owner before
                // its first frame without injecting a fake readiness event.
                var completed=false
                val pending=main("pending touch and close"){
                    val accessibility=menu.importantForAccessibility
                    val focusability=menu.descendantFocusability
                    menu.runMenuIn(anim=true)
                    val r=checkNotNull(menu.openingPresentationForTest)
                    requireMotionArmed(checkNotNull(menu.stagedEntranceForTest))
                    assertTrue(r.epoch!=priorEpoch&&r.phase==ReaderMenuOpeningPhase.WAITING&&r.withheld)
                    assertEquals(0,r.visibleDraws);assertNull(r.firstVisible)
                    assertNull(r.firstVisibleTopRevision);assertNull(r.firstVisibleBottomRevision)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,menu.importantForAccessibility)
                    assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS,menu.descendantFocusability)
                    val down=SystemClock.uptimeMillis()
                    for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                        val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,
                            menu.width/2f,menu.height*.80f,0)
                        e.source=InputDevice.SOURCE_TOUCHSCREEN
                        try{assertTrue("Pending hidden controls consume touch",menu.dispatchTouchEvent(e))}finally{e.recycle()}
                    }
                    assertEquals(r,menu.openingPresentationForTest)
                    menu.runMenuOut(anim=true){completed=true}
                    Triple(r,accessibility,focusability)
                }
                await("pending close/unmount"){main("actual pending cancellation"){
                    completed&&!menu.isShown&&menu.childCount==0&&lenses(menu).isEmpty()
                }}
                val after=main("pending close restored owner"){
                    assertEquals(pending.second,menu.importantForAccessibility)
                    assertEquals(pending.third,menu.descendantFocusability)
                    val m=checkNotNull(menu.stagedEntranceForTest)
                    requireMotionReset(m)
                    assertNull(m.committedMs);assertNull(m.startedMs);assertNull(m.finishedMs);assertEquals(0,m.intermediateUpdates)
                    checkNotNull(menu.openingPresentationForTest) to m
                }
                val cancelledMotion=after.second
                val afterReceipt=after.first
                assertEquals(pending.first.epoch,afterReceipt.epoch)
                assertEquals(ReaderMenuOpeningPhase.LEGACY_SOLID,afterReceipt.phase)
                assertFalse(afterReceipt.withheld);assertNull(afterReceipt.firstVisible);assertEquals(0,afterReceipt.visibleDraws)
                assertNull(afterReceipt.firstVisibleTopRevision);assertNull(afterReceipt.firstVisibleBottomRevision)
                stillReader()
                // Reduced-motion request uses the same real owner, but never
                // arms the foreground animator. Close before any native draw.
                val reducedMotion=main("reduced motion pending owner"){
                    menu.runMenuIn(anim=false)
                    val r=checkNotNull(menu.openingPresentationForTest)
                    assertTrue(r.withheld&&r.firstVisible==null)
                    val m=checkNotNull(menu.stagedEntranceForTest)
                    requireMotionReset(m);assertNull(m.committedMs);assertNull(m.startedMs);assertNull(m.finishedMs)
                    assertEquals(0,m.intermediateUpdates)
                    menu.runMenuOut(anim=false)
                    m
                }
                await("reduced motion close/unmount"){main("reduced motion closed"){
                    !menu.isShown&&menu.childCount==0&&lenses(menu).isEmpty()
                }}
                val reducedAfter=main("reduced motion cleanup"){checkNotNull(menu.stagedEntranceForTest)}
                requireMotionReset(reducedAfter);assertNull(reducedAfter.committedMs);assertNull(reducedAfter.startedMs);assertNull(reducedAfter.finishedMs)
                assertEquals(0,reducedAfter.intermediateUpdates);stillReader()
                cancelled=JSONObject().put("before",receipt(pending.first)).put("after",receipt(afterReceipt))
                    .put("motionAfterCancel",motion(cancelledMotion))
                    .put("reducedMotionPending",motion(reducedMotion)).put("reducedMotionAfterCancel",motion(reducedAfter))
                    .put("touchConsumed",true).put("focusAndAccessRestored",true)
                    .put("unmounted",true).put("sameReaderPage",true)
                persist()
                }
            }
            assertEquals(if(passiveDiagnostic)2-lateRejected else 2,records.length())
            assertEquals(2,trace.length());check(if(performanceOnly)cancelled===JSONObject.NULL else cancelled is JSONObject);check(offline())
            if(passiveDiagnostic){
                assertEquals(2,passiveRows.length())
                for(i in 0..1)check(passiveRows.getJSONObject(i).getBoolean("closedAndUnmounted")&&
                    passiveRows.getJSONObject(i).getBoolean("sameReaderPage"))
            }
            if(performanceOnly){assertEquals(2,performance.length());persistPerf()}
        }finally{
            // Clear experiment even when strict optical/timing assertion or
            // subsequent cleanup fails; ordinary reader remains baseline.
            ReaderMenuMaskedStrongEffectExperiment.enabled=false
            main("restore reader fixture"){
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;AppConfig.themeMode=oldTheme
                UiDesignPreferences.write(ctx,oldDesign);UiDesignPreferences.writeGlassBlur(ctx,oldBlur)
                if(oldOpacity==null)UiDesignPreferences.resetReaderGlassOpacity(ctx) else UiDesignPreferences.writeReaderGlassOpacity(ctx,oldOpacity)
                pref.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                    is Boolean->e.putBoolean(k,v);is String->e.putString(k,v);is Int->e.putInt(k,v);else->error("unexpected fixture pref type")
                }}}.commit()
                LocalConfig.edit().also{e->helpKeys.forEach{e.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)e.putInt(k,v)}}.commit()
                assertEquals(saved,pref.all.filterKeys{it in keys})
                assertEquals(helpSaved,LocalConfig.all.filterKeys{it in helpKeys})
                assertEquals(oldEngine,AppConfig.textReadEngine);assertEquals(oldEink,AppConfig.isEInkMode);assertEquals(oldTheme,AppConfig.themeMode)
                assertEquals(oldDesign,UiDesignPreferences.read(ctx));assertEquals(oldBlur,UiDesignPreferences.readGlassBlur(ctx))
                assertEquals(oldOpacity,UiDesignPreferences.readReaderGlassOpacity(ctx))
            }
            appDb.bookChapterDao.getChapterList(book.bookUrl).forEach{BookHelp.delContent(book,it)}
            appDb.bookDao.getBook(book.bookUrl)?.let{check(it.bookUrl==expectedUrl);appDb.bookDao.delete(it)}
            check(appDb.bookDao.getBook(book.bookUrl)==null)
            check(!file.exists()||file.delete())
            if(directionalCache!=null)check(directionalCache.delete())
        }
        check(offline());requirePerformanceOwner()
        if(directionalMumu)check(directionalMumuOffline())
        File(out,"cleanup.txt").writeText("READER_OPENING_OFFLINE_SCOPED_CLEANUP=PASS\n")
        if(directionalDiagnostic){
            assertEquals(2,directionalRows.length());directionalComplete=true;persistDirectional()
        }
        if(passiveDiagnostic){
            passiveComplete=true
            persistPassive()
            // Late diagnostic failure survives both actual openings and cleanup.
            // Never label the strict opening accepted or return a false JUnit pass.
            if(lateRejected>0)fail("R8_PASSIVE_CHILD_STRICT_LATE_GATE_FAILURE")
            if(structuralUnobserved)fail("R8_PASSIVE_CHILD_STRUCTURE_UNOBSERVED")
        }
    }
}
