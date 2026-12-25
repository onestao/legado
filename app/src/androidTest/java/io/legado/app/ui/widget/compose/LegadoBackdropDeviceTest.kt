package io.legado.app.ui.widget.compose

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.lib.theme.LocalUiDesignSettings
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.widget.StableLiquidGlassView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DEVICE ONLY: actual hardware Window, real renderer, PixelCopy surface pixels.
 * No assumption/skip on the pinned Android >=33 test environment. Synthetic
 * contrast bars, no reading database fixture or online service. This verifies the
 * glass mechanism, NOT a claim about the complete reader or OnePlus GPU.
 */
@RunWith(AndroidJUnit4::class)
class LegadoBackdropDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val out = File(app.filesDir, "visual-device-instrumentation").apply { mkdirs() }
    private val stripePx get() = (64 * app.resources.displayMetrics.density).coerceAtLeast(24f)
    private val density get() = app.resources.displayMetrics.density

    private fun requireDevice() {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue("This pinned device test requires API33+ actual hardware, not software Robolectric", Build.VERSION.SDK_INT >= 33)
    }

    private fun append(name: String, message: String) {
        File(out, name).appendText("$message\n")
        android.util.Log.i("LegadoDeviceGlassQA", message)
    }

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String): Bitmap {
        lateinit var window: Window
        var width=0; var height=0
        scenario.onActivity {
            window=it.window
            val decor=window.decorView
            assertTrue("actual hardware Window", decor.isHardwareAccelerated)
            width=decor.width; height=decor.height
        }
        assertTrue(width>0 && height>0)
        // Capture the actual presented hardware surface, not a frame still
        // pending after the source's recording callback.
        instrumentation.waitForIdleSync()
        SystemClock.sleep(120)
        val b=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val latch=CountDownLatch(1)
        var result=-1
        PixelCopy.request(window,b,{ result=it; latch.countDown() },Handler(Looper.getMainLooper()))
        assertTrue("PixelCopy deadline",latch.await(8,TimeUnit.SECONDS))
        assertEquals("Actual compositor pixels",PixelCopy.SUCCESS,result)
        File(out,name).outputStream().use { assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return b
    }

    private fun waitFor(scenario:ActivityScenario<AudioResourceManagementActivity>, label:String,
        check:()->Boolean) {
        val deadline=SystemClock.uptimeMillis()+12000
        while(SystemClock.uptimeMillis()<deadline) {
            var done=false
            scenario.onActivity { done=check() }
            if(done) return
            SystemClock.sleep(80)
        }
        fail("Device rendering did not become ready: $label")
    }

    private fun rect(coordinates:LayoutCoordinates):Rect {
        val p=coordinates.positionInWindow()
        return Rect(p.x.roundToInt(),p.y.roundToInt(),(p.x+coordinates.size.width).roundToInt(),
            (p.y+coordinates.size.height).roundToInt())
    }
    private fun rect(view:View):Rect {
        val p=IntArray(2); view.getLocationInWindow(p)
        return Rect(p[0],p[1],p[0]+view.width,p[1]+view.height)
    }
    private fun luma(b:Bitmap,x:Int,y:Int):Double {
        val c=b.getPixel(x.coerceIn(0,b.width-1),y.coerceIn(0,b.height-1))
        return .2126*android.graphics.Color.red(c)+.7152*android.graphics.Color.green(c)+.0722*android.graphics.Color.blue(c)
    }
    private data class Proof(val bright:Double,val dark:Double,val intermediate:Int,val samples:List<Double>)

    /** Actual corresponding source stripes, not a white rim or average tint.
     * Exclude the rounded/refraction edge; measure multiple intermediate pixels
     * near a hard source edge to reject a simple translucent solid overlay. */
    private fun proof(b:Bitmap,source:Rect,effect:Rect,phase:Int,name:String):Proof {
        assertTrue("effect contained in real source",source.contains(effect))
        val inset=(24*density).roundToInt()
        val y=effect.centerY()
        val samples=mutableListOf<Double>()
        val dark=mutableListOf<Double>()
        val bright=mutableListOf<Double>()
        val indices=0..(source.width()/stripePx).toInt()
        indices.forEach { i ->
            val x=(source.left+(i+.5f)*stripePx).roundToInt()
            if (x in (effect.left+inset)..(effect.right-inset)) {
                val value=luma(b,x,y); samples+=value
                if ((i+phase)%2==0) dark+=value else bright+=value
            }
        }
        assertFalse("Need a real sampled dark stripe",dark.isEmpty())
        assertFalse("Need a real sampled bright stripe",bright.isEmpty())
        val d=dark.average(); val w=bright.average()
        assertTrue("Real corresponding background contrast through material: $w - $d", w-d>=15)
        // Locate any interior stripe transition. Lens may bend it by a few px,
        // so count intermediate values within the bounded transition neighborhood.
        val range=(stripePx*.40f).roundToInt()
        var transition=0
        indices.forEach { i ->
            val x=(source.left+i*stripePx).roundToInt()
            if(x-range>=effect.left+inset && x+range<=effect.right-inset) {
                val count=(x-range..x+range).count {
                    val v=luma(b,it,y)
                    v>d+(w-d)*.20 && v<d+(w-d)*.80
                }
                transition=maxOf(transition,count)
            }
        }
        assertTrue("Actual blur transition has intermediate pixels, not hard stripes: $transition",transition>=3)
        append(name,"source=$source material=$effect phase=$phase bright=$w dark=$d blurTransitionPx=$transition")
        return Proof(w,d,transition,samples)
    }

    @Test fun hardwareBackdropTracksSourceAndReleasesWhenOff() {
        requireDevice()
        val metrics="compose-metrics.txt"; File(out,metrics).delete()
        val original=UiDesignPreferences.readGlassBlur(app)
        val phase=mutableIntStateOf(0)
        val engine=mutableStateOf(UiDesignEngine.MATERIAL_EXPRESSIVE)
        var sourceRect=Rect(); var effectRect=Rect()
        var backdrop:LegadoBackdrop?=null
        try {
            UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.LOW)
            ActivityScenario.launch<AudioResourceManagementActivity>(
                Intent(app,AudioResourceManagementActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContentView(ComposeView(activity).apply {
                        setContent {
                            CompositionLocalProvider(LocalUiDesignSettings provides
                                UiDesignSettings(engine=engine.value,glass=true)) {
                                LegadoComposeTheme {
                                    val value=phase.intValue
                                    val actual=rememberLegadoBackdrop(allowBoundedStripCapture=true)
                                    SideEffect { backdrop=actual }
                                    Box(Modifier.fillMaxSize()) {
                                        Canvas(Modifier.fillMaxSize()
                                            .onGloballyPositioned { sourceRect=rect(it) }
                                            .legadoBackdropSource(actual,sourceVersion=value,animated=false)) {
                                            var i=0
                                            while (i*stripePx<size.width) {
                                                drawRect(if((i+value)%2==0) Color.Black else Color.White,
                                                    Offset(i*stripePx,0f),Size(stripePx,size.height))
                                                i++
                                            }
                                        }
                                        Box(Modifier.align(Alignment.Center).size(300.dp,180.dp)
                                            .onGloballyPositioned { effectRect=rect(it) }) {
                                            LegadoBackdropLayer(Modifier.matchParentSize(),actual,
                                                RoundedCornerShape(24.dp),Color.White,listOf(Color.Black))
                                        }
                                    }
                                }
                            }
                        }
                    })
                }
                waitFor(scenario,"first valid source triggers consumer draw without touch") {
                    backdrop?.let { it.captureCount>0 && it.consumerDrawCount>0 && it.renderedThisPass }==true
                }
                var count=0; var consumerDraws=0; var recordPixels=0
                scenario.onActivity {
                    val b=checkNotNull(backdrop)
                    count=b.captureCount; consumerDraws=b.consumerDrawCount
                    val record=checkNotNull(b.recordedPlan)
                    recordPixels=record.recorded.width*record.recorded.height
                    assertTrue("strictly local capture",record.rect.height<sourceRect.height())
                    assertTrue(recordPixels<=b.capturePixelBudget)
                }
                val initial=snapshot(scenario,"compose-initial-ready.png")
                val low=try { proof(initial,sourceRect,effectRect,0,metrics) } finally { initial.recycle() }
                SystemClock.sleep(300)
                scenario.onActivity { assertEquals("consumer-ready must NOT restart static source capture",count,backdrop!!.captureCount) }
                scenario.onActivity { phase.intValue=1 }
                waitFor(scenario,"changed real source reaches effect") {
                    backdrop!!.captureCount>count && backdrop!!.consumerDrawCount>consumerDraws && backdrop!!.renderedThisPass
                }
                val changed=snapshot(scenario,"compose-changed-source.png")
                val inverted=try { proof(changed,sourceRect,effectRect,1,metrics) } finally { changed.recycle() }
                assertEquals(low.samples.size,inverted.samples.size)
                assertTrue("Actual corresponding material pixels changed, not just a ready flag",
                    low.samples.zip(inverted.samples).map { abs(it.first-it.second) }.average()>=15)
                SystemClock.sleep(250)
                scenario.onActivity { assertEquals("one capture for changed static content",count+1,backdrop!!.captureCount) }

                // High blur independent of color/engine; source geometry unchanged.
                scenario.onActivity { UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.HIGH); phase.intValue=0 }
                waitFor(scenario,"high blur ready") {
                    backdrop?.let { it.strength==UiGlassBlurStrength.HIGH && it.captureCount>0 && it.renderedThisPass }==true
                }
                val highFrame=snapshot(scenario,"compose-high.png")
                val high=try { proof(highFrame,sourceRect,effectRect,0,metrics) } finally { highFrame.recycle() }
                assertTrue("High actual blur broadens a hard source transition: low=${low.intermediate} high=${high.intermediate}",
                    high.intermediate>low.intermediate)
                scenario.onActivity { engine.value=UiDesignEngine.MIUIX }
                waitFor(scenario,"Miuix same real backdrop") { backdrop!!.renderedThisPass }
                val miuix=snapshot(scenario,"compose-miuix.png")
                try { proof(miuix,sourceRect,effectRect,0,metrics) } finally { miuix.recycle() }
                scenario.onActivity { UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.OFF) }
                waitFor(scenario,"blur OFF releases actual backdrop") { backdrop==null }
                val off=snapshot(scenario,"compose-blur-off.png")
                try {
                    val y=effectRect.centerY()
                    val a=luma(off,effectRect.centerX()-30,y)
                    val b=luma(off,effectRect.centerX()+30,y)
                    assertTrue("OFF normal opaque surface",abs(a-b)<=2&&a>=248)
                } finally { off.recycle() }
                append(metrics,"firstCaptureCount=$count consumerDraws=$consumerDraws recordPixels=$recordPixels, changed static count=${count+1}, lowTransition=${low.intermediate} highTransition=${high.intermediate}, PASS")
            }
        } finally { UiDesignPreferences.writeGlassBlur(app,original) }
    }

    @Test fun nativeLensSamplesOnlyConsumerRegion() {
        requireDevice()
        val metrics="native-metrics.txt"; File(out,metrics).delete()
        lateinit var surface:FrameLayout
        lateinit var pattern:View
        lateinit var host:StableLiquidGlassView
        var phase=0
        ActivityScenario.launch<AudioResourceManagementActivity>(
            Intent(app,AudioResourceManagementActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val root=FrameLayout(activity)
                surface=FrameLayout(activity)
                pattern=object:View(activity) {
                    private val paint=Paint()
                    override fun onDraw(canvas:AndroidCanvas) {
                        var i=0
                        while (i*stripePx<width) {
                            paint.color=if((i+phase)%2==0) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                            canvas.drawRect(i*stripePx,0f,(i+1)*stripePx,height.toFloat(),paint);i++
                        }
                    }
                }
                surface.addView(pattern,FrameLayout.LayoutParams(-1,-1))
                root.addView(surface,FrameLayout.LayoutParams(-1,-1))
                host=StableLiquidGlassView(activity).apply {
                    setCapturePolicy(67L,600_000)
                    setCornerRadius(24*density)
                    setBlurRadius(16*density)
                    setRefractionHeight(12*density)
                    setRefractionOffset(22*density)
                    setTintAlpha(.18f)
                    setDispersion(.15f)
                }
                root.addView(host,FrameLayout.LayoutParams((300*density).roundToInt(),(180*density).roundToInt(),Gravity.CENTER))
                activity.setContentView(root)
                host.bind(surface)
            }
            waitFor(scenario,"actual core native lens localized source") { host.glassReady && host.nativeCaptureCount>0 }
            lateinit var src:Rect; lateinit var effect:Rect
            var n=0; var pixels=0
            scenario.onActivity {
                src=rect(surface);effect=rect(host)
                n=host.nativeCaptureCount;pixels=host.nativeCapturePixels
                assertEquals(effect.width()*effect.height(),pixels)
                assertTrue("Native original lens capture is bounded local, NOT full page",
                    pixels<=600_000&&pixels<src.width()*src.height())
            }
            val initial=snapshot(scenario,"native-initial-ready.png")
            val first=try { proof(initial,src,effect,0,metrics) } finally { initial.recycle() }
            // Drain at most one coalesced trailing update after initial readiness.
            SystemClock.sleep(150)
            scenario.onActivity {
                assertTrue("At most one initial trailing capture", host.nativeCaptureCount-n<=1)
                n=host.nativeCaptureCount
            }
            SystemClock.sleep(300)
            scenario.onActivity {
                assertEquals("Static source produces no timer-driven recapture", n,host.nativeCaptureCount)
            }
            scenario.onActivity { phase=1;pattern.invalidate() }
            waitFor(scenario,"native original lens reflects changed actual source") { host.nativeCaptureCount>n }
            val changed=snapshot(scenario,"native-changed-source.png")
            val second=try { proof(changed,src,effect,1,metrics) } finally { changed.recycle() }
            assertEquals(first.samples.size,second.samples.size)
            assertTrue(first.samples.zip(second.samples).map { abs(it.first-it.second) }.average()>=15)
            // Actual geometry change must recapture the new window offset even
            // when the static source itself did not invalidate.
            var beforeMove=0
            scenario.onActivity {
                beforeMove=host.nativeCaptureCount
                val lp=host.layoutParams as FrameLayout.LayoutParams
                lp.topMargin=(24*density).roundToInt()
                host.layoutParams=lp
            }
            waitFor(scenario,"native geometry changed local window region") { host.nativeCaptureCount>beforeMove }
            scenario.onActivity {
                assertEquals(effect.width()*effect.height(),host.nativeCapturePixels)
                assertTrue("actual geometry offset changed",rect(host).top!=effect.top)
                host.bind(null);host.visibility=View.GONE
                assertFalse(host.glassReady)
                assertEquals(0,host.nativeCapturePixels)
            }
            snapshot(scenario,"native-renderer-off.png").recycle()
            scenario.onActivity { host.visibility=View.VISIBLE;host.bind(surface) }
            waitFor(scenario,"native capture returns after renderer restore") { host.glassReady && host.nativeCapturePixels>0 }
            scenario.onActivity { host.bind(null) }
            append(metrics,"actual native core target area=$pixels originalPageArea=${src.width()*src.height()} sourceOffset=${effect.left-src.left},${effect.top-src.top} beforeChanged=$n; geometry recaptured; OFF release + restore passed; PASS")
        }
    }
}
