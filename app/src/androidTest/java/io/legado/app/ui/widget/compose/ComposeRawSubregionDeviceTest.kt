package io.legado.app.ui.widget.compose

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Device-only test of the Compose backend, not the native G0 RenderNode.
 * Exactly one canonical strip capture and one read-only Kyant local consumer.
 */
@RunWith(AndroidJUnit4::class)
class ComposeRawSubregionDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val app=inst.targetContext
    private val out=File(app.filesDir,"visual-device-instrumentation/g1-compose").apply { mkdirs() }
    private val dpi get()=app.resources.displayMetrics.density
    private fun waitUntil(scenario:ActivityScenario<AudioResourceManagementActivity>, name:String, condition:()->Boolean) {
        val end=SystemClock.uptimeMillis()+12_000
        while(SystemClock.uptimeMillis()<end) {
            var ready=false
            scenario.onActivity { ready=condition() }
            if(ready) return
            SystemClock.sleep(60)
        }
        fail("Actual Compose subreader did not reach $name")
    }
    private fun screenshot(scenario:ActivityScenario<AudioResourceManagementActivity>, name:String):Bitmap {
        lateinit var w:Window
        var width=0;var height=0
        scenario.onActivity {
            w=it.window;assertTrue(w.decorView.isHardwareAccelerated)
            width=w.decorView.width;height=w.decorView.height
        }
        inst.waitForIdleSync();SystemClock.sleep(120)
        val b=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val latch=CountDownLatch(1);var result=-1
        PixelCopy.request(w,b,{result=it;latch.countDown()},Handler(Looper.getMainLooper()))
        assertTrue(latch.await(8,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,result)
        File(out,name).outputStream().use { assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return b
    }
    private fun pixels(a:Bitmap,b:Bitmap,r:IntRect):Pair<Int,Double> {
        var fringe=0;var changes=0L;var n=0
        for(y in r.top.coerceAtLeast(0) until r.bottom.coerceAtMost(a.height))
            for(x in r.left.coerceAtLeast(0) until r.right.coerceAtMost(a.width)) {
                val ca=a.getPixel(x,y);val cb=b.getPixel(x,y)
                fun chroma(c:Int):Int {
                    val red=android.graphics.Color.red(c);val green=android.graphics.Color.green(c)
                    val blue=android.graphics.Color.blue(c)
                    return maxOf(red,green,blue)-minOf(red,green,blue)
                }
                if(chroma(cb)>=10 && chroma(cb)>chroma(ca)+6) fringe++
                changes+=abs(android.graphics.Color.red(ca)-android.graphics.Color.red(cb))+
                    abs(android.graphics.Color.green(ca)-android.graphics.Color.green(cb))+
                    abs(android.graphics.Color.blue(ca)-android.graphics.Color.blue(cb))
                n+=3
            }
        assertTrue(n>0)
        return fringe to changes.toDouble()/n
    }
    private fun pointer(start:Long,action:Int,x:Float,y:Float) {
        val e=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x,y,0)
        try { inst.sendPointerSync(e) } finally { e.recycle() }
    }

    @Test fun composeRawReaderSharesCaptureAndRealColorFringe() {
        assertEquals("io.legado.app.tts.test",app.packageName)
        assertTrue(Build.VERSION.SDK_INT>=33)
        val previous=UiDesignPreferences.readGlassBlur(app)
        val phase=mutableIntStateOf(0)
        var chromatic by mutableStateOf(false)
        var xDp by mutableFloatStateOf(80f)
        var yDp by mutableFloatStateOf(70f)
        var oversized by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        var canonical:LegadoBackdrop?=null
        var shared:RawBackdropReader?=null
        File(out,"metrics.txt").delete()
        try {
            UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.MEDIUM)
            ActivityScenario.launch<AudioResourceManagementActivity>(Intent(app,AudioResourceManagementActivity::class.java)).use { scenario ->
                scenario.onActivity { a ->
                    a.setContentView(ComposeView(a).apply {
                        setContent {
                            CompositionLocalProvider(LocalUiDesignSettings provides UiDesignSettings(
                                engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=enabled)) {
                                LegadoComposeTheme {
                                    val actual=rememberLegadoBackdrop(allowBoundedStripCapture=true)
                                    val raw=actual?.rawSubregionReader()
                                    SideEffect { canonical=actual;shared=raw }
                                    val value=phase.intValue
                                    Box(Modifier.fillMaxSize()) {
                                        Canvas(Modifier.fillMaxSize().legadoBackdropSource(actual,
                                            sourceVersion=value,animated=false)) {
                                            val stripe=14.dp.toPx()
                                            var i=0
                                            while(i*stripe<size.width) {
                                                drawRect(if((i+value)%2==0)Color.White else Color.Black,
                                                    Offset(i*stripe,0f),Size(stripe,size.height))
                                                i++
                                            }
                                        }
                                        Box(Modifier.align(Alignment.Center).size(300.dp,180.dp)) {
                                            LegadoBackdropLayer(Modifier.matchParentSize(),actual,RoundedCornerShape(24.dp),
                                                Color.White,listOf(Color.Black))
                                            val density=LocalDensity.current
                                            Box(Modifier.offset(x=xDp.dp,y=yDp.dp)
                                                .size(if(oversized) 300.dp else 96.dp,
                                                    if(oversized) 180.dp else 46.dp)
                                                .rawInteractiveLens(raw,RoundedCornerShape(50),Color.White,
                                                    controlForegrounds=listOf(Color.Black),pressure=1f,
                                                    lightAngle=45f,lensDp=10f,chromatic=chromatic,tintAlpha=.25f)
                                                .pointerInput(Unit) {
                                                    detectDragGestures { change,amount ->
                                                        change.consume()
                                                        xDp=(xDp+with(density){amount.x.toDp().value}).coerceIn(-200f,210f)
                                                    }
                                                })
                                        }
                                    }
                                }
                            }
                        }
                    })
                }
                waitUntil(scenario,"covered canonical record and successful local draw") {
                    canonical?.let{ it.captureCount>0 && it.renderedThisPass }==true &&
                        shared?.let{ it.successfulDraws>0 && it.lastSampleAvailable }==true
                }
                val r=checkNotNull(shared)
                val b=checkNotNull(canonical)
                lateinit var rect:IntRect
                var count=0;var drawn=0
                scenario.onActivity {
                    assertSame(r,b.rawSubregionReader())
                    assertEquals(false,r.lastSuccessfulChromatic)
                    rect=checkNotNull(r.lastSampleWindowBounds)
                    assertTrue(rect.width.toLong()*rect.height<=120_000)
                    count=b.captureCount;drawn=r.successfulDraws
                    assertTrue(checkNotNull(b.recordedPlan).recorded.width.toLong()*
                        checkNotNull(b.recordedPlan).recorded.height<=b.capturePixelBudget)
                }
                val neutral=screenshot(scenario,"neutral.png")
                scenario.onActivity { chromatic=true }
                waitUntil(scenario,"fresh same-geometry chromatic draw") { r.successfulDraws>drawn && r.lastSampleAvailable && r.lastSuccessfulChromatic==true }
                val dispersion=screenshot(scenario,"dispersion.png")
                scenario.onActivity {
                    assertEquals(rect,r.lastSampleWindowBounds);assertEquals(count,b.captureCount)
                    drawn=r.successfulDraws
                }
                val optical=pixels(neutral,dispersion,rect)
                assertTrue("Actual color fringe difference and RGB pixel delta: $optical",optical.first>=20 && optical.second>=0.5)
                neutral.recycle()
                scenario.onActivity { phase.intValue=1 }
                waitUntil(scenario,"actual source inversion") { b.captureCount>count && r.successfulDraws>drawn }
                val inverse=screenshot(scenario,"inverted.png")
                assertTrue("Real local source inversion pixels",pixels(dispersion,inverse,rect).second>=10)
                inverse.recycle();dispersion.recycle()
                scenario.onActivity { assertEquals(count+1,b.captureCount);count=b.captureCount;drawn=r.successfulDraws }
                val start=SystemClock.uptimeMillis()
                val cx=(rect.left+rect.right)/2f;val cy=(rect.top+rect.bottom)/2f
                // Physical touch on the actual local material; same canonical source remains.
                pointer(start,MotionEvent.ACTION_DOWN,cx,cy)
                for(i in 1..5) { pointer(start,MotionEvent.ACTION_MOVE,cx+i*8*dpi,cy);SystemClock.sleep(18) }
                pointer(start,MotionEvent.ACTION_UP,cx+40*dpi,cy)
                waitUntil(scenario,"local geometry moves without extra source capture") {
                    r.successfulDraws>drawn && r.lastSampleWindowBounds!=rect && r.lastSampleAvailable
                }
                screenshot(scenario,"drag.png").recycle()
                scenario.onActivity { assertEquals(count,b.captureCount);drawn=r.successfulDraws;yDp=-130f }
                waitUntil(scenario,"out-of-coverage sample refused") { !r.lastSampleAvailable }
                screenshot(scenario,"outside.png").recycle()
                scenario.onActivity {
                    assertEquals(drawn,r.successfulDraws);assertEquals(count,b.captureCount)
                    xDp=0f;yDp=0f;oversized=true
                }
                SystemClock.sleep(350)
                scenario.onActivity { assertFalse(r.lastSampleAvailable);assertEquals(count,b.captureCount) }
                screenshot(scenario,"oversized.png").recycle()
                scenario.onActivity { enabled=false }
                waitUntil(scenario,"off releases exact canonical and reader") { canonical==null && shared==null && !b.hasRecordedSource() }
                screenshot(scenario,"off.png").recycle()
                File(out,"metrics.txt").writeText("actual sameRect=$rect chromaticPixels=${optical.first} rgbDelta=${optical.second} captureCount=$count successfulDraws=${r.successfulDraws} PASS\n")
            }
        } finally { UiDesignPreferences.writeGlassBlur(app,previous) }
    }
}
