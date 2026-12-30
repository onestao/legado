package dev.gate.m3d

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NativeReaderHazeProofTest {
    private data class Bounds(val x:Int,val y:Int,val width:Int,val height:Int,val dp:Float)
    private data class Stats(val r:Double,val gVariance:Double,val b:Double)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun waitFor(label:String, predicate:()->Boolean) {
        val until = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < until) {
            if (predicate()) return
            SystemClock.sleep(16)
        }
        fail("Not observed: $label")
    }
    private fun screenshot(name:String):Bitmap {
        val b=checkNotNull(inst.uiAutomation.takeScreenshot())
        // Test-only synthetic images; measurement, never source pixels.
        val dir=File(inst.targetContext.filesDir,"m3d-proof").apply { mkdirs() }
        File(dir,"$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
        return b
    }
    private fun bounds(a:NativeReaderHazeProofActivity):Bounds {
        val loc=IntArray(2);a.contentView.getLocationOnScreen(loc)
        return Bounds(loc[0],loc[1],a.contentView.width,a.contentView.height,a.resources.displayMetrics.density)
    }
    private fun stats(b:Bitmap, rect:Bounds, localY:Int):Stats {
        val x0=rect.x+rect.width/3;val x1=rect.x+2*rect.width/3
        val y=rect.y+localY
        require(x0>=0 && x1<=b.width && y>=0 && y<b.height)
        var r=0.0;var g=0.0;var gg=0.0;var blue=0.0
        for (x in x0 until x1) { val c=b.getPixel(x,y); val v=Color.green(c).toDouble();r+=Color.red(c);g+=v;gg+=v*v;blue+=Color.blue(c) }
        val n=(x1-x0).toDouble()
        return Stats(r/n,gg/n-(g/n)*(g/n),blue/n)
    }
    private fun assertBlur(s:Stats, warm:Boolean, sharpVariance:Double) {
        if(warm) { assertTrue("Warm rail red ${s.r}",s.r>165);assertTrue("Warm rail blue ${s.b}",s.b<85) }
        else { assertTrue("Cool rail blue ${s.b}",s.b>165);assertTrue("Cool rail red ${s.r}",s.r<85) }
        assertTrue("Sharp background or wrong blur ${s.gVariance} / $sharpVariance", s.gVariance < sharpVariance*0.35)
    }
    private fun visibleHeights(b:Bitmap,rect:Bounds):Pair<Int,Int> {
        val x=rect.x+(5*rect.dp).roundToInt();val rail=(96*rect.dp).roundToInt()
        fun white(y:Int):Boolean { val c=b.getPixel(x,y); return Color.red(c)>240&&Color.green(c)>240&&Color.blue(c)>240 }
        val top=(0 until rail.coerceAtMost(rect.height/2)).filter{white(rect.y+it)}.maxOrNull()?.plus(1) ?: 0
        val bottom=(0 until rail.coerceAtMost(rect.height/2)).filter{white(rect.y+rect.height-1-it)}.maxOrNull()?.plus(1) ?: 0
        return top to bottom
    }
    @Test fun nativeContentProof() {
        assertEquals("Exact device proof requires API35",35,Build.VERSION.SDK_INT)
        ActivityScenario.launch(NativeReaderHazeProofActivity::class.java).use { scenario ->
            lateinit var a:NativeReaderHazeProofActivity
            lateinit var rect:Bounds
            scenario.onActivity { a=it }
            waitFor("native view ready") { var ready=false; scenario.onActivity { ready=it.contentView.isAttachedToWindow && it.contentView.width>0 }; ready }
            scenario.onActivity { assertTrue("Hardware acceleration required",it.contentView.isHardwareAccelerated);rect=bounds(it) }
            val rail=(96*rect.dp).roundToInt(); val tol=maxOf(3,(3*rect.dp).roundToInt())
            assertTrue(rect.height>rail*3);assertFalse(a.sourceAttached)
            val baseline=screenshot("01-hidden-sharp")
            val sharpTop=stats(baseline,rect,rail/2).gVariance
            val sharpBottom=stats(baseline,rect,rect.height-1-rail/2).gVariance
            assertTrue("Negative control lacks sharp native stripes",sharpTop>9000 && sharpBottom>9000)
            assertEquals(0 to 0,visibleHeights(baseline,rect));baseline.recycle()
            for ((i,p) in listOf(0.25f,0.5f,0.75f,1f).withIndex()) {
                scenario.onActivity { it.moveTo(p) }
                waitFor("settled $p") { abs(a.observedProgress-p)<0.001f && a.sourceAttached }
                SystemClock.sleep(150)
                val screen=screenshot("02-opening-${i+1}")
                val (t,b)=visibleHeights(screen,rect);val expected=(p*rail).roundToInt()
                assertTrue("paired inward edges $t/$b expected $expected",abs(t-expected)<=tol&&abs(b-expected)<=tol)
                assertBlur(stats(screen,rect,maxOf(1,t/2)),true,sharpTop)
                assertBlur(stats(screen,rect,rect.height-1-maxOf(1,b/2)),false,sharpBottom)
                screen.recycle()
            }
            scenario.onActivity { it.swapRegions(true) };SystemClock.sleep(220)
            val changed=screenshot("03-swap-native");assertBlur(stats(changed,rect,rail/2),false,sharpTop)
            assertBlur(stats(changed,rect,rect.height-1-rail/2),true,sharpBottom);changed.recycle()
            scenario.onActivity { it.moveTo(0f) }
            waitFor("closing mid-motion") { a.observedProgress in 0.25f..0.75f && a.sourceAttached }
            val moving=screenshot("04-motion");val (t,b)=visibleHeights(moving,rect)
            assertTrue("No intermediate physical screenshot: $t/$b",t in (rail/6)..(rail*5/6) && b in (rail/6)..(rail*5/6))
            assertTrue("Opposite rails out of sync",abs(t-b)<=tol)
            assertBlur(stats(moving,rect,t/2),false,sharpTop)
            assertBlur(stats(moving,rect,rect.height-1-b/2),true,sharpBottom);moving.recycle()
            waitFor("hidden and source detached") { a.observedProgress==0f&&!a.sourceAttached }
            SystemClock.sleep(150); val hidden=screenshot("05-hidden-post-swap");assertEquals(0 to 0,visibleHeights(hidden,rect))
            assertTrue("Page sharpness lost while hidden",stats(hidden,rect,rail/2).gVariance>9000);hidden.recycle()
        }
    }
}
