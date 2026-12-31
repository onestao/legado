package io.legado.app.ui.main

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.InputDevice
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import com.google.android.material.navigation.NavigationBarView
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.MainLayoutPresetConfig
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.AudioPlayService
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.AppearanceSection
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real MainActivity, real ViewPager and Menu. No simulated navigation screen.
 * Device-only offline disposable app state. The stripes cover only the actual
 * bottom sampling area and are removed before cross-page assertions.
 */
@RunWith(AndroidJUnit4::class)
class MainChromeInteractiveDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val out = File(app.filesDir, "visual-device-instrumentation/g1-main").apply { mkdirs() }
    private val d get() = app.resources.displayMetrics.density

    private fun requireFixture() {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue(Build.VERSION.SDK_INT >= 33)
        assertEquals(1, Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
    }

    private fun checkpoint(step:String) {
        val evidence="$step uptimeMs=${SystemClock.uptimeMillis()}"
        android.util.Log.i("LegadoG1Main",evidence)
        println("MAIN-CHROME-DEVICE $evidence")
        System.out.flush()
    }

    /**
     * Real MainActivity lifecycle without androidx.test:core 1.6.1's global
     * idle waits. The pinned ActivityScenario/Instrumentation.startActivitySync
     * implementation waits for MessageQueue.IdleHandler even after a real
     * window has drawn. A moving native surface can keep a queue non-idle.
     * We still require actual CREATED/RESUMED/draw/focus and every original
     * optical/route assertion; an unresponsive application is a hard failure.
     */
    private val mainHandler=Handler(Looper.getMainLooper())

    private fun deadlineFailure(label:String):Nothing {
        val mainStack=Looper.getMainLooper().thread.stackTrace.take(35)
            .joinToString("\n"){it.toString()}
        android.util.Log.e("LegadoG1Main","DEADLINE $label main stack:\n$mainStack")
        File(out,"main-deadline.txt").appendText("$label\n$mainStack\n")
        throw AssertionError("Actual Main deadline: $label")
    }

    private fun <T> main(label:String,action:()->T):T {
        check(Looper.myLooper()!=Looper.getMainLooper())
        val started=SystemClock.uptimeMillis()
        val task=FutureTask(java.util.concurrent.Callable { action() })
        check(mainHandler.post(task))
        try{
            return task.get(3,TimeUnit.SECONDS).also{
                val elapsed=SystemClock.uptimeMillis()-started
                if(elapsed>250)checkpoint("main Handler $label latencyMs=$elapsed")
            }
        }catch(failure:ExecutionException){
            // Preserve the real assertion from the UI thread so an independent
            // theme can run. Non-assertion failures remain fatal.
            throw (failure.cause ?: failure)
        }catch(_:TimeoutException){
            mainHandler.removeCallbacks(task)
            task.cancel(false) // never interrupt Android's actual main thread
            deadlineFailure("main Handler $label")
        }
    }

    private inner class MainSession : AutoCloseable, Application.ActivityLifecycleCallbacks {
        private val application=app.applicationContext as Application
        private var current:MainActivity?=null
        private var resumed:MainActivity?=null
        private var drawn:MainActivity?=null
        private var destroyed:MainActivity?=null
        private var createCount=0
        private var resumeCount=0
        private var drawObserver:Pair<View,ViewTreeObserver.OnDrawListener>?=null
        private var registered=false

        fun launch(intent:Intent){
            main("register lifecycle"){
                application.registerActivityLifecycleCallbacks(this)
                registered=true
            }
            // Same task flags as pinned AndroidX InstrumentationActivityInvoker,
            // on this already-guarded disposable test package only.
            main("start explicit real Main"){
                app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            awaitWindow("initial launch",null)
            main("initial actual lifecycle"){
                assertEquals(1,createCount)
                assertTrue(resumeCount>=1)
            }
        }

        private fun removeDrawObserver(){
            val pair=drawObserver?:return
            drawObserver=null
            val (view,listener)=pair
            if(view.viewTreeObserver.isAlive)view.viewTreeObserver.removeOnDrawListener(listener)
        }

        private fun awaitWindow(label:String,previous:MainActivity?){
            val deadline=SystemClock.uptimeMillis()+12_000L
            while(SystemClock.uptimeMillis()<deadline){
                val ready=main("real $label state"){
                    val a=current
                    if(a==null || a===previous || a!==resumed || a!==drawn || a.isDestroyed || a.isFinishing)false
                    else {
                        val decor=a.window.decorView
                        decor.isAttachedToWindow&&decor.isHardwareAccelerated&&
                            decor.width>0&&decor.height>0&&decor.hasWindowFocus()&&
                            a.findViewById<View>(R.id.main_native_chrome)?.isAttachedToWindow==true
                    }
                }
                if(ready){
                    onActivity{a->checkpoint("actual $label ready instance="+System.identityHashCode(a)+
                        " geometry="+a.window.decorView.width+"x"+a.window.decorView.height+
                        " focus="+a.window.decorView.hasWindowFocus())}
                    return
                }
                SystemClock.sleep(80)
            }
            deadlineFailure("actual $label CREATED/RESUMED/first draw/focus")
        }

        fun onActivity(action:(MainActivity)->Unit){
            main("actual activity action"){
                val a=checkNotNull(current)
                check(a===resumed&&!a.isDestroyed&&!a.isFinishing)
                action(a)
            }
        }

        fun recreate(){
            lateinit var previous:MainActivity
            val before=main("actual recreate"){
                previous=checkNotNull(current)
                check(previous===resumed)
                val oldCount=createCount
                previous.recreate()
                oldCount
            }
            awaitWindow("recreate",previous)
            main("actual recreated instance"){
                assertNotSame(previous,current)
                assertSame(previous,destroyed)
                assertEquals(before+1,createCount)
            }
        }

        override fun onActivityCreated(activity:Activity,savedInstanceState:Bundle?){
            val a=activity as? MainActivity?:return
            current=a
            resumed=null;drawn=null
            createCount++
            checkpoint("lifecycle CREATED instance="+System.identityHashCode(a))
            removeDrawObserver()
            val decor=a.window.decorView
            val listener=object:ViewTreeObserver.OnDrawListener{
                override fun onDraw(){
                    if(current===a&&drawn!==a){
                        drawn=a
                        checkpoint("first actual draw instance="+System.identityHashCode(a)+
                            " hardware="+decor.isHardwareAccelerated+" geometry="+decor.width+"x"+decor.height)
                        // Android disallows removing this listener inside onDraw.
                        mainHandler.post { if(drawObserver?.second===this)removeDrawObserver() }
                    }
                }
            }
            drawObserver=decor to listener
            decor.viewTreeObserver.addOnDrawListener(listener)
        }
        override fun onActivityStarted(activity:Activity)=Unit
        override fun onActivityResumed(activity:Activity){
            if(activity===current){
                resumed=activity as MainActivity;resumeCount++
                checkpoint("lifecycle RESUMED instance="+System.identityHashCode(activity))
            }
        }
        override fun onActivityPaused(activity:Activity){if(activity===resumed)resumed=null}
        override fun onActivityStopped(activity:Activity)=Unit
        override fun onActivitySaveInstanceState(activity:Activity,outState:Bundle)=Unit
        override fun onActivityDestroyed(activity:Activity){
            if(activity !is MainActivity)return
            destroyed=activity
            checkpoint("lifecycle DESTROYED instance="+System.identityHashCode(activity))
            if(activity===current){
                removeDrawObserver()
                current=null;resumed=null;drawn=null
            }
        }

        override fun close(){
            if(!registered)return
            try{
                val closing=main("finish actual Main"){
                    current?.also{it.finish()}
                }
                if(closing!=null){
                    val deadline=SystemClock.uptimeMillis()+12_000L
                    while(SystemClock.uptimeMillis()<deadline){
                        if(main("actual finish state"){destroyed===closing&&current==null})return
                        SystemClock.sleep(80)
                    }
                    deadlineFailure("actual Main DESTROYED")
                }
            }finally{
                main("unregister lifecycle"){
                    removeDrawObserver()
                    application.unregisterActivityLifecycleCallbacks(this)
                    registered=false
                }
            }
        }
    }

    private fun waitFor(scenario: MainSession, name: String,
        condition: (MainActivity) -> Boolean) {
        checkpoint("BEGIN wait $name")
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            var yes = false
            scenario.onActivity { yes = condition(it) }
            if (yes) { checkpoint("PASS wait $name"); return }
            SystemClock.sleep(80)
        }
        checkpoint("FAIL wait $name")
        fail("Actual MainActivity missing: $name")
    }

    private fun root(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) root(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun tabBounds(activity: MainActivity): Map<Int, Rect> {
        val chrome = activity.findViewById<View>(R.id.main_native_chrome)
        val owner = checkNotNull(root(chrome))
        val nativeView = owner.view
        val p = IntArray(2).also(nativeView::getLocationOnScreen)
        val menu = activity.findViewById<NavigationBarView>(R.id.bottom_navigation_view).menu
        val nodes = owner.semanticsOwner.getAllSemanticsNodes(true)
        return buildMap {
            for (i in 0 until menu.size()) {
                val item = menu.getItem(i)
                if (!item.isVisible) continue
                val title = item.title.toString()
                val matches = nodes.filter {
                    it.config.getOrNull(SemanticsProperties.Selected) != null &&
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(title) == true
                }
                assertEquals("One actual slot for $title", 1, matches.size)
                val b = matches.single().boundsInRoot
                assertTrue("Actual >=48dp control $title $b", b.width >= 48*d-1 && b.height >= 48*d-1)
                assertTrue("Visible label $title",
                    matches.single().config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true ||
                        matches.single().children.any { it.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true })
                put(item.itemId, Rect((p[0]+b.left).roundToInt(),(p[1]+b.top).roundToInt(),
                    (p[0]+b.right).roundToInt(),(p[1]+b.bottom).roundToInt()))
            }
        }
    }

    private fun snapshot(scenario: MainSession, name: String): Bitmap {
        checkpoint("BEGIN snapshot $name")
        lateinit var window: Window
        var w=0; var h=0
        scenario.onActivity {
            window=it.window
            assertTrue(window.decorView.isHardwareAccelerated)
            w=window.decorView.width; h=window.decorView.height
        }
        checkpoint("BEFORE frame $name geometry=${w}x$h")
        val frame=CountDownLatch(1)
        main("schedule frame $name"){window.decorView.postOnAnimation{frame.countDown()}}
        if(!frame.await(3,TimeUnit.SECONDS))deadlineFailure("actual frame $name")
        checkpoint("AFTER frame $name")
        SystemClock.sleep(100)
        val image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val latch=CountDownLatch(1)
        var result=-1
        checkpoint("BEFORE PixelCopy $name")
        PixelCopy.request(window,image,{ result=it; latch.countDown() },Handler(Looper.getMainLooper()))
        assertTrue(latch.await(8,TimeUnit.SECONDS))
        checkpoint("AFTER PixelCopy $name result=$result")
        assertEquals(PixelCopy.SUCCESS,result)
        File(out,name).outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        checkpoint("SAVED snapshot $name")
        return image
    }

    private class IdleSourceCopy(val roi: Rect, val bitmap: Bitmap) {
        val ready = CountDownLatch(1)
        var status = -1
    }

    /** Actual already-rendered window ROI, excluding measured bottom chrome
     * and system bars. No postOnAnimation or source/window invalidation. */
    private fun requestVisibleIdleSource(activity: MainActivity): IdleSourceCopy {
        val window = activity.window
        val root = window.decorView
        val source = activity.findViewById<View>(R.id.content_container)
        val chrome = activity.findViewById<View>(R.id.bottom_controls)
        val sourcePos = IntArray(2).also(source::getLocationInWindow)
        val chromePos = IntArray(2).also(chrome::getLocationInWindow)
        val insets = checkNotNull(root.rootWindowInsets).getInsets(WindowInsets.Type.systemBars())
        val roi = Rect(
            maxOf(insets.left, sourcePos[0]),
            maxOf(insets.top, sourcePos[1]),
            minOf(root.width-insets.right, sourcePos[0]+source.width),
            minOf(root.height-insets.bottom, sourcePos[1]+source.height, chromePos[1])
        )
        assertTrue(root.isHardwareAccelerated && roi.width()>0 && roi.height()>0)
        val copy = IdleSourceCopy(roi, Bitmap.createBitmap(roi.width(),roi.height(),Bitmap.Config.ARGB_8888))
        try {
            PixelCopy.request(window,roi,copy.bitmap,{result->copy.status=result;copy.ready.countDown()},mainHandler)
        } catch(failure:Throwable) {
            copy.bitmap.recycle()
            throw failure
        }
        return copy
    }

    private fun awaitIdleSource(copy: IdleSourceCopy) {
        assertTrue("Actual visible source PixelCopy",copy.ready.await(8,TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS,copy.status)
    }

    private fun idleSourcePixelDelta(first: IdleSourceCopy, second: IdleSourceCopy): String {
        assertEquals("Same actual visible source ROI",first.roi,second.roi)
        val w=first.bitmap.width
        val h=first.bitmap.height
        val before=IntArray(w)
        val after=IntArray(w)
        var changed=0L
        var total=0L
        var maxChannelDelta=0
        for(y in 0 until h){
            first.bitmap.getPixels(before,0,w,0,y,w,1)
            second.bitmap.getPixels(after,0,w,0,y,w,1)
            for(x in 0 until w){
                val r=abs(Color.red(before[x])-Color.red(after[x]))
                val g=abs(Color.green(before[x])-Color.green(after[x]))
                val b=abs(Color.blue(before[x])-Color.blue(after[x]))
                if(r+g+b>0)changed++
                total+=r+g+b
                maxChannelDelta=maxOf(maxChannelDelta,r,g,b)
            }
        }
        val pixels=w.toLong()*h
        return "rect=${first.roi} pixels=$pixels changed=$changed maxChannelDelta=$maxChannelDelta meanRgbDelta=${total.toDouble()/(pixels*3)}"
    }

    private fun send(down: Long, action: Int, x: Int, y: Int) {
        val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
        checkpoint("BEFORE physical pointer action=$action")
        // Existing genuine target-UID physical injection; no direct Compose
        // semantics/callbacks. Keep a finite deadline if system input waits.
        val task=FutureTask{
            try{inst.sendPointerSync(event)}finally{event.recycle()}
        }
        Thread(task,"legado-g1-physical-input").apply{isDaemon=true;start()}
        try{task.get(5,TimeUnit.SECONDS)}catch(_:TimeoutException){
            deadlineFailure("physical pointer action=$action")
        }
        checkpoint("AFTER physical pointer action=$action")
    }

    private fun selected(activity: MainActivity): Int =
        activity.findViewById<NavigationBarView>(R.id.bottom_navigation_view).selectedItemId

    private fun cropDelta(a: Bitmap,b: Bitmap,rect: Rect): Double {
        var sum=0L;var n=0
        for (y in rect.top.coerceAtLeast(0) until rect.bottom.coerceAtMost(a.height)) {
            for (x in rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(a.width)) {
                val ca=a.getPixel(x,y); val cb=b.getPixel(x,y)
                sum += abs(Color.red(ca)-Color.red(cb))+abs(Color.green(ca)-Color.green(cb))+abs(Color.blue(ca)-Color.blue(cb))
                n+=3
            }
        }
        assertTrue(n>0)
        return sum.toDouble()/n
    }

    private data class Fringe(val before:Int,val after:Int,val increased:Int,val delta:Double)
    private fun fringe(a:Bitmap,b:Bitmap,r:Rect):Fringe {
        var before=0;var after=0;var increased=0;var n=0;var sum=0L
        fun chroma(c:Int)=maxOf(Color.red(c),Color.green(c),Color.blue(c))-
            minOf(Color.red(c),Color.green(c),Color.blue(c))
        // Actual row keeps its native coloured central icon and caption. Restrict
        // to the side rim of the pressed lens, away from icon/caption geometry.
        for(y in r.top+r.height()/3 until r.top+2*r.height()/3)
            for(x in r.left until r.right) {
                val f=(x-r.left).toFloat()/r.width()
                if(f in .24f.. .76f || x !in 0 until a.width || y !in 0 until a.height) continue
                val ca=a.getPixel(x,y);val cb=b.getPixel(x,y)
                val na=chroma(ca);val nb=chroma(cb)
                if(na>=10) before++
                if(nb>=10) after++
                if(nb>=10 && nb>na+6) increased++
                sum+=abs(Color.red(ca)-Color.red(cb))+abs(Color.green(ca)-Color.green(cb))+abs(Color.blue(ca)-Color.blue(cb))
                n+=3
            }
        assertTrue(n>0)
        return Fringe(before,after,increased,sum.toDouble()/n)
    }

    /** Real global InputDispatcher edge input, not AndroidX test dispatch or
     * Activity.dispatchTouchEvent. Root visual launcher proof is the separate
     * retained whole-display and system-WM evidence, not app-window pixels. */
    @Test fun actualSystemEdgeSidebarCancelReverseCommitAndQuietRoot() {
        requireFixture()
        assertEquals("Admit only the dedicated fresh offline emulator fixture",
            "true", InstrumentationRegistry.getArguments().getString("legadoPredictiveSystemFixture"))
        assertTrue("Real native progress requires SDK34+", Build.VERSION.SDK_INT >= 34)
        assertEquals("Host must verify and select actual gestural system navigation",
            2, Settings.Secure.getInt(app.contentResolver, "navigation_mode", -1))
        assertTrue("Device animation scale must permit motion", android.animation.ValueAnimator.areAnimatorsEnabled())
        assertFalse("Quiet root fixture only; never interrupt an existing TTS owner", BaseReadAloudService.isRun)
        assertFalse("Quiet root fixture only; never interrupt existing audio", AudioPlayService.isRun)
        val evidence = File(app.filesDir,"visual-device-instrumentation/predictive-system").apply { mkdirs() }
        val automation = inst.uiAutomation
        val captureLog = File(evidence,"capture-log.txt")
        captureLog.writeText("device=${Build.FINGERPRINT} sdk=${Build.VERSION.SDK_INT} source=GLOBAL_TOUCHSCREEN\n")
        fun <T> bounded(label: String, timeoutMs: Long = 6_000L, action: () -> T): T {
            check(timeoutMs > 0L) { "No remaining system predictive operation budget: $label" }
            val work = FutureTask(java.util.concurrent.Callable { action() })
            Thread(work,"legado-predictive-$label").apply { isDaemon = true; start() }
            try { return work.get(timeoutMs,TimeUnit.MILLISECONDS) }
            catch (failure: ExecutionException) { throw (failure.cause ?: failure) }
            catch (_: TimeoutException) { work.cancel(true); throw AssertionError("System predictive operation timed out: $label") }
        }
        fun shell(command: String): ByteArray = bounded("shell") {
            val descriptor = automation.executeShellCommand(command)
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(bytes.size() + n <= 16 * 1024 * 1024) { "Bounded system dump exceeded 16MiB" }
                    bytes.write(buffer,0,n)
                }
                bytes.toByteArray()
            }
        }
        fun systemSnapshot(name: String): Pair<Int, Int> {
            val started = SystemClock.uptimeMillis()
            // Capture the exact composed display before encoding it. A
            // separate capture receipt distinguishes SurfaceFlinger/automation
            // failure from CPU/PNG encoding failure (run 51990309739).
            // Release even a late bitmap if the native screenshot returns
            // after the capture deadline and its FutureTask was cancelled.
            val captureLock = Any()
            var captureAbandoned = false
            var captured: Bitmap? = null
            val bitmap = try {
                bounded("display-capture:$name") {
                    val b = checkNotNull(automation.takeScreenshot()) { "No actual composed display screenshot: $name" }
                    synchronized(captureLock) {
                        if (captureAbandoned) {
                            b.recycle()
                            error("Abandoned display capture: $name")
                        }
                        captured = b
                    }
                    b
                }.also { synchronized(captureLock) { captured = null } }
            } catch (failure: Throwable) {
                synchronized(captureLock) {
                    captureAbandoned = true
                    captured?.recycle()
                    captured = null
                }
                throw failure
            }
            val geometry = bitmap.width to bitmap.height
            val encodeLock = Any()
            var encodeAbandoned = false
            var encodeOwnsBitmap = false
            var partial: File? = null
            try {
                captureLog.appendText("capture=$name uptimeMs=${SystemClock.uptimeMillis()} geometry=${geometry.first}x${geometry.second}\n")
                // Only launcher-before is an OS HOME setup picture, before
                // Main launch or any pointer. Its native capture remains 6s,
                // but PNG encoding can use its own bounded 12s. Every other
                // screenshot retains the original combined 6s budget, so
                // held gesture timing and genuine WM evidence stay strict.
                val temp = File.createTempFile("snapshot-$name-", ".partial", evidence)
                partial = temp
                val finalFile = File(evidence,"$name.png")
                assertFalse("Never overwrite base physical evidence: $name", finalFile.exists())
                val encodeBudget = if (name == "launcher-before") 12_000L
                    else 6_000L - (SystemClock.uptimeMillis() - started)
                assertTrue("No remaining display encode budget: $name", encodeBudget > 0L)
                bounded("display-encode:$name",encodeBudget) {
                    synchronized(encodeLock) {
                        check(!encodeAbandoned) { "Abandoned display encode: $name" }
                        encodeOwnsBitmap = true
                    }
                    try {
                        temp.outputStream().use {
                            assertTrue("Actual PNG compression failed: $name",
                                bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                        }
                        // Native PNG encoding can be interrupted mid-IDAT;
                        // require the real encoder's terminal IEND chunk before
                        // the caller atomically publishes the exact filename.
                        val iend = byteArrayOf(0,0,0,0,73,69,78,68,-82,66,96,-126)
                        java.io.RandomAccessFile(temp,"r").use { input ->
                            assertTrue("PNG missing terminal chunk: $name",input.length() >= iend.size)
                            input.seek(input.length()-iend.size)
                            val tail = ByteArray(iend.size)
                            input.readFully(tail)
                            assertArrayEquals("PNG terminal IEND: $name",iend,tail)
                        }
                    } finally {
                        bitmap.recycle()
                        synchronized(encodeLock) { if (encodeAbandoned) temp.delete() }
                    }
                }
                assertTrue("Atomic publication of complete display: $name",temp.renameTo(finalFile))
                captureLog.appendText("display=$name uptimeMs=${SystemClock.uptimeMillis()} geometry=${geometry.first}x${geometry.second}\n")
                if (name != "launcher-before") {
                    assertTrue("Combined display operation exceeded original 6s: $name",
                        SystemClock.uptimeMillis() - started <= 6_000L)
                }
                return geometry
            } finally {
                synchronized(encodeLock) {
                    encodeAbandoned = true
                    // If cancellation won before worker acquisition, the
                    // caller still owns the bitmap. Otherwise only the worker
                    // recycles it; no race with native compression.
                    if (!encodeOwnsBitmap) bitmap.recycle()
                    // No timed-out worker is ever authorized to rename. A
                    // running native encode can only use an unpublishable temp.
                    partial?.delete()
                }
            }
        }
        fun wm(name: String) {
            val bytes = shell("dumpsys window --proto")
            assertTrue("Actual WindowManager proto evidence required",bytes.isNotEmpty())
            File(evidence,"$name-window.pb").writeBytes(bytes)
            captureLog.appendText("wm=$name uptimeMs=${SystemClock.uptimeMillis()} bytes=${bytes.size}\n")
        }
        fun activePackage(): String? = bounded("active-window") {
            automation.rootInActiveWindow?.packageName?.toString()
        }
        fun awaitPackage(expected: String) {
            val until = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < until) {
                if (activePackage() == expected) return
                SystemClock.sleep(100)
            }
            fail("Actual foreground window package expected=$expected observed=" + activePackage())
        }
        val homeResolve = shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
            .toString(Charsets.UTF_8)
        val home = checkNotNull(homeResolve.lineSequence().map { it.trim() }
            .lastOrNull { it.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")) })
            .substringBefore('/')
        assertNotEquals(app.packageName,home)
        File(evidence,"home-resolver.txt").writeText(homeResolve)
        // HOME is setup only, NOT a replacement for either Back test.
        shell("input keyevent KEYCODE_HOME")
        awaitPackage(home)
        val (screenWidth,screenHeight) = systemSnapshot("launcher-before")
        assertTrue("Portrait actual display fixture",screenWidth > 0 && screenHeight > screenWidth)
        val y = screenHeight / 2
        val edge = 1
        fun pointer(down: Long, action: Int, x: Int) {
            assertTrue("Real system InputDispatcher rejected action=$action x=$x",bounded("global-touch") {
                val event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { automation.injectInputEvent(event,true) } finally { event.recycle() }
            })
            captureLog.appendText("touch action=$action x=$x y=$y downMs=$down uptimeMs=${SystemClock.uptimeMillis()}\n")
        }
        fun move(down: Long, from: Int, to: Int, steps: Int = 8) {
            repeat(steps) { i ->
                SystemClock.sleep(32)
                pointer(down,MotionEvent.ACTION_MOVE,from+(to-from)*(i+1)/steps)
            }
        }
        fun gesture(start: Int, action: (Long, (Int,Int)->Unit, (Int)->Unit)->Unit) {
            val down = SystemClock.uptimeMillis()
            var last = start
            var ended = false
            pointer(down,MotionEvent.ACTION_DOWN,start)
            try {
                action(down,{ from,to -> move(down,from,to); last=to },{ terminal ->
                    pointer(down,terminal,last); ended=true
                })
            } finally {
                if (!ended) pointer(down,MotionEvent.ACTION_CANCEL,last)
            }
        }
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode, PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit, PreferKey.bookGroupStyle, PreferKey.bottomBarLayoutMode,
            PreferKey.bottomBarSidebarGravity, PreferKey.defaultToRead, PreferKey.autoRefresh, PreferKey.autoCheckNewBackup,"autoUpdateVariant",
            PreferKey.mainLayoutPreset, PreferKey.defaultTopBarStyle, PreferKey.navigationBarPackageDay,
            PreferKey.navigationBarPackageNight, PreferKey.topBarPackageDay, PreferKey.topBarPackageNight,
            PreferKey.defaultTopBarShowSearch, PreferKey.floatingBottomBarHideSearch,
            PreferKey.bottomBarEffectMode, PreferKey.liquidGlassLevel, PreferKey.frostedGlassLevel, PreferKey.mergeDiscoveryRss)
        val saved = prefs.all.filterKeys { it in keys }
        val oldEink = AppConfig.isEInkMode
        val savedLocal = mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"), "password" to LocalConfig.contains("password"))
        val oldPrivacy = LocalConfig.privacyPolicyOk
        val oldVersion = LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent = LocalConfig.password != null
        try {
            LocalConfig.privacyPolicyOk = true
            LocalConfig.versionCode = app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password = ""
            prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit,false).putInt(PreferKey.bookGroupStyle,0)
                .putBoolean(PreferKey.defaultToRead,false).putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MIUIX,glass=false))
            // Real Main startup reapplies its canonical active package/preset.
            // A derived sidebar string alone was overwritten by default floating
            // in device run 51934161790 before any native edge case was tested.
            MainLayoutPresetConfig.apply(app,MainLayoutPresetConfig.PRESET_SIDEBAR,notify=false)
            assertEquals(MainLayoutPresetConfig.PRESET_SIDEBAR,MainLayoutPresetConfig.currentPreset())
            assertEquals("sidebar",NavigationBarIconConfig.currentEntry(false).config.layoutMode)
            MainSession().use { scenario ->
                val launch = checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
                assertEquals(app.packageName, launch.component?.packageName)
                assertTrue("Actual Welcome/launcher alias must hand off to Main",
                    checkNotNull(launch.component?.className).startsWith("io.legado.app.ui.welcome."))
                assertEquals(Intent.ACTION_MAIN,launch.action)
                assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
                // Actual Welcome starts singleTask Main and finishes itself;
                // no fabricated previous Activity or override of root route.
                scenario.launch(launch)
                lateinit var originalContent: ViewGroup
                var originalPage = -1
                var panelWidth = 0
                scenario.onActivity { a ->
                    originalContent = a.findViewById(R.id.content_container)
                    originalPage = a.findViewById<ViewPager>(R.id.view_pager_main).currentItem
                }
                waitFor(scenario,"initial quiet root with real sidebar preset and no app Back owner") {
                    val panel=it.findViewById<View>(R.id.side_navigation_panel)
                    val scrim=it.findViewById<View>(R.id.side_navigation_scrim)
                    AppConfig.bottomBarLayoutMode=="sidebar" && panel.isShown && panel.width>0 &&
                        !scrim.isShown && panel.translationX<=-panel.width &&
                        !it.onBackPressedDispatcher.hasEnabledCallbacks()
                }
                // Actual interior swipe opens the real existing drawer (ordinary app
                // action). The following x=1 edge input cannot take this path: Main
                // rejects its interior recognizer's ACTION_DOWN within 28dp of edge.
                val interior = screenWidth / 2
                gesture(interior) { _, drag, finish ->
                    drag(interior,screenWidth*4/5); finish(MotionEvent.ACTION_UP)
                }
                waitFor(scenario,"real sidebar fully opened before system gesture") { a ->
                    val panel = a.findViewById<View>(R.id.side_navigation_panel)
                    val scrim = a.findViewById<View>(R.id.side_navigation_scrim)
                    panelWidth = panel.width
                    panelWidth > 0 && panel.isShown && scrim.isShown &&
                        abs(panel.translationX)<=0.5f && scrim.alpha>=0.999f
                }
                systemSnapshot("sidebar-open")
                // Native row retains focus and pointer ownership; the passive
                // Compose children expose neither keyboard nor accessibility owner.
                scenario.onActivity { a ->
                    val row=a.findViewById<ViewGroup>(R.id.side_nav_bookshelf_row)
                    val icon=a.findViewById<View>(R.id.side_nav_bookshelf)
                    assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS,row.descendantFocusability)
                    assertTrue(row.isClickable && row.isFocusable)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,icon.importantForAccessibility)
                    assertFalse(icon.requestFocus())
                }
                fun verifyUnchangedPage(a: MainActivity) {
                    assertSame(originalContent,a.findViewById<ViewGroup>(R.id.content_container))
                    assertEquals(originalPage,a.findViewById<ViewPager>(R.id.view_pager_main).currentItem)
                    assertFalse(BaseReadAloudService.isRun)
                    assertFalse(AudioPlayService.isRun)
                }
                fun sidebarState(): Pair<Float,Float> {
                    var result=0f to 0f
                    scenario.onActivity { a ->
                        verifyUnchangedPage(a)
                        val panel = a.findViewById<View>(R.id.side_navigation_panel)
                        val scrim = a.findViewById<View>(R.id.side_navigation_scrim)
                        assertTrue("Existing click-through shield remains mounted",scrim.isShown && scrim.isClickable)
                        result=panel.translationX to scrim.alpha
                    }
                    return result
                }
                val forward=screenWidth*3/5
                val reverse=screenWidth/4
                gesture(edge) { _, drag, finish ->
                    drag(edge,forward)
                    waitFor(scenario,"OS edge progresses real sidebar") { a ->
                        val panel=a.findViewById<View>(R.id.side_navigation_panel)
                        val scrim=a.findViewById<View>(R.id.side_navigation_scrim)
                        panel.translationX < -panelWidth*0.05f && scrim.alpha < 0.95f && scrim.isShown
                    }
                    val advanced = sidebarState()
                    systemSnapshot("sidebar-held")
                    drag(forward,reverse)
                    waitFor(scenario,"OS edge reverse restores partial real sidebar") { a ->
                        a.findViewById<View>(R.id.side_navigation_panel).translationX > advanced.first+1f &&
                            a.findViewById<View>(R.id.side_navigation_scrim).alpha > advanced.second
                    }
                    systemSnapshot("sidebar-reversed")
                    finish(MotionEvent.ACTION_CANCEL)
                }
                waitFor(scenario,"OS cancellation restores actual drawer") { a ->
                    val panel=a.findViewById<View>(R.id.side_navigation_panel)
                    val scrim=a.findViewById<View>(R.id.side_navigation_scrim)
                    abs(panel.translationX)<=0.5f && scrim.alpha>=0.999f && scrim.isShown
                }
                systemSnapshot("sidebar-cancelled")
                gesture(edge) { _, drag, finish ->
                    drag(edge,screenWidth*4/5)
                    waitFor(scenario,"second real OS edge progress before commit") { a ->
                        a.findViewById<View>(R.id.side_navigation_panel).translationX < -panelWidth*0.05f
                    }
                    finish(MotionEvent.ACTION_UP)
                }
                waitFor(scenario,"committed sidebar closed, quiet native root released") { a ->
                    val panel=a.findViewById<View>(R.id.side_navigation_panel)
                    !a.findViewById<View>(R.id.side_navigation_scrim).isShown &&
                        abs(panel.translationX)>=panel.width && !a.onBackPressedDispatcher.hasEnabledCallbacks()
                }
                scenario.onActivity { verifyUnchangedPage(it) }
                systemSnapshot("root-before")
                wm("root-before")
                // Capture actual composed display and system state during root
                // native gesture. The protocol/screenshot are preserved for
                // independent RETURN_TO_HOME visual adjudication; a mere commit
                // to launcher is not a launcher-preview pixel assertion.
                gesture(edge) { _, drag, finish ->
                    drag(edge,screenWidth*4/5)
                    SystemClock.sleep(220)
                    systemSnapshot("root-held")
                    wm("root-held")
                    finish(MotionEvent.ACTION_CANCEL)
                }
                awaitPackage(app.packageName)
                scenario.onActivity { a ->
                    verifyUnchangedPage(a)
                    assertFalse(a.onBackPressedDispatcher.hasEnabledCallbacks())
                }
                SystemClock.sleep(320)
                systemSnapshot("root-cancelled")
                wm("root-cancelled")
                gesture(edge) { _, drag, finish ->
                    drag(edge,screenWidth*4/5)
                    SystemClock.sleep(120)
                    finish(MotionEvent.ACTION_UP)
                }
                awaitPackage(home)
                systemSnapshot("launcher-after")
                wm("launcher-after")
                assertFalse(BaseReadAloudService.isRun)
                assertFalse(AudioPlayService.isRun)
                File(evidence,"metrics.txt").writeText(
                    "sdk=${Build.VERSION.SDK_INT} navigation_mode=2 display=${screenWidth}x${screenHeight}\n" +
                    "homePackage=$home\n" +
                    "SIDEBAR_OS_EDGE_PROGRESS_REVERSE_CANCEL_COMMIT=PASS\n" +
                    "QUIET_ROOT_OWNER_RELEASE_AND_REAL_HOME_COMMIT=PASS\n" +
                    "ROOT_LAUNCHER_PREVIEW_PIXEL_GATE=RAW_EVIDENCE_REVIEW_REQUIRED\n")
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key,value) -> when(value) {
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy
            LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach { key -> ed.remove(key) } }.commit()
            AppConfig.isEInkMode=oldEink
        }
    }


    /** Diagnostic-only actual cross-activity preview against two real settings
     * destinations, never a fabricated previous surface or a simulated Back tap. */
    @Test fun actualSettingsCrossActivityPredictiveBack() {
        requireFixture()
        assertEquals("Dedicated disposable emulator-only fixture", "true",
            InstrumentationRegistry.getArguments().getString("legadoPredictiveSettingsFixture"))
        assertTrue(Build.VERSION.SDK_INT >= 34)
        assertEquals(2, Settings.Secure.getInt(app.contentResolver, "navigation_mode", -1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val evidence=File(app.filesDir,"visual-device-instrumentation/predictive-settings").apply { mkdirs() }
        val automation=inst.uiAutomation
        val log=File(evidence,"metrics.txt")
        log.writeText("sdk=${Build.VERSION.SDK_INT} navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        var resumedConfig: ConfigActivity?=null
        val application=app.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) { if(a is ConfigActivity) resumedConfig=a }
            override fun onActivityPaused(a:Activity) { if(resumedConfig===a) resumedConfig=null }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) { if(resumedConfig===a) resumedConfig=null }
        }
        fun <T> bounded(label:String, block:()->T):T {
            val task=FutureTask(java.util.concurrent.Callable { block() })
            Thread(task,"settings-predictive-$label").apply {isDaemon=true;start()}
            try { return task.get(6,TimeUnit.SECONDS) }
            catch(f:ExecutionException) {throw(f.cause?:f)}
            catch(_:TimeoutException) {task.cancel(true);throw AssertionError("Settings predictive deadline: $label")}
        }
        fun capture(name:String):Pair<Int,Int> = bounded("screen") {
            val bitmap=checkNotNull(automation.takeScreenshot())
            try {
                File(evidence,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                bitmap.width to bitmap.height
            } finally { bitmap.recycle() }
        }
        fun dump(name:String) = bounded("window-dump") {
            val pipe=automation.executeShellCommand("dumpsys window --proto")
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val file=File(evidence,"$name-window.pb")
                file.outputStream().use { output ->
                    val buffer=ByteArray(8192)
                    var total=0
                    while(true) {
                        val n=input.read(buffer); if(n<0) break
                        total+=n;check(total<=16*1024*1024) {"WindowManager dump too large"}
                        output.write(buffer,0,n)
                    }
                    assertTrue(total>0)
                }
            }
        }
        fun awaitConfig(expectedSection:String?):ConfigActivity {
            val deadline=SystemClock.uptimeMillis()+12_000
            while(SystemClock.uptimeMillis()<deadline) {
                val active=main("real settings window") {
                    resumedConfig?.takeIf { !it.isFinishing && !it.isDestroyed &&
                        it.hasWindowFocus() && it.intent.getStringExtra(AppearanceSettingsRoutes.SECTION_EXTRA)==expectedSection &&
                        it.supportFragmentManager.findFragmentById(R.id.configFrameLayout)?.isResumed==true }
                }
                if(active!=null)return active
                SystemClock.sleep(100)
            }
            fail("Actual ConfigActivity never became resumed/focused, section=$expectedSection")
            error("unreachable")
        }
        fun gesture(w:Int,h:Int,terminal:Int,held:()->Unit) {
            val down=SystemClock.uptimeMillis();val y=h/2f
            var last=1;var finished=false
            fun send(action:Int, x:Int) {
                assertTrue("Real system input rejected $action",bounded("touch") {
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try { automation.injectInputEvent(event,true) } finally {event.recycle()}
                })
            }
            send(MotionEvent.ACTION_DOWN,last)
            try {
                repeat(10) { i -> SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last) }
                SystemClock.sleep(220);held()
                send(terminal,last);finished=true
            } finally { if(!finished)send(MotionEvent.ACTION_CANCEL,last) }
        }
        fun assertQuiet(a:ConfigActivity) = main("quiet settings dispatcher") {
            assertFalse("Actual quiet settings route must release app Back callback",a.onBackPressedDispatcher.hasEnabledCallbacks())
            assertFalse(a.isFinishing)
        }
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+setOf(PreferKey.themeMode,PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit,PreferKey.defaultToRead,PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup,"autoUpdateVariant")
        val saved=prefs.all.filterKeys {it in keys}
        val oldEink=AppConfig.isEInkMode
        val savedLocal=mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"),"password" to LocalConfig.contains("password"))
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent=LocalConfig.password!=null
        main("register actual settings lifecycle tracker") {application.registerActivityLifecycleCallbacks(tracker)}
        try {
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit,false).putBoolean(PreferKey.defaultToRead,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MIUIX,glass=false))
            MainSession().use { scenario ->
                scenario.launch(checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)))
                scenario.onActivity { a ->
                    a.startActivity(Intent(a,ConfigActivity::class.java).putExtra("configTag",ConfigTag.THEME_CONFIG))
                }
                val overview=awaitConfig(null);assertQuiet(overview)
                main("launch real appearance child on same activity stack") {
                    overview.startActivity(Intent(overview,ConfigActivity::class.java)
                        .putExtra("configTag",ConfigTag.THEME_CONFIG)
                        .putExtra(AppearanceSettingsRoutes.SECTION_EXTRA,AppearanceSection.EFFECTS.name))
                }
                val child=awaitConfig(AppearanceSection.EFFECTS.name);assertQuiet(child)
                val (w,h)=capture("child-before");assertTrue(w>0 && h>w);dump("child-before")
                gesture(w,h,MotionEvent.ACTION_CANCEL) {capture("child-held");dump("child-held")}
                assertSame(child,awaitConfig(AppearanceSection.EFFECTS.name));assertQuiet(child)
                SystemClock.sleep(320)
                capture("child-cancelled");dump("child-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP) {capture("child-commit-held");dump("child-commit-held")}
                assertSame("Actual previous overview must be the same instance",overview,awaitConfig(null))
                assertQuiet(overview);SystemClock.sleep(320);capture("overview-return");dump("overview-return")
                gesture(w,h,MotionEvent.ACTION_CANCEL) {capture("overview-held");dump("overview-held")}
                assertSame(overview,awaitConfig(null));assertQuiet(overview)
                SystemClock.sleep(320)
                capture("overview-cancelled");dump("overview-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP) {capture("overview-commit-held");dump("overview-commit-held")}
                waitFor(scenario,"Actual previous Main survives settings system Back") {a -> a.hasWindowFocus()}
                SystemClock.sleep(320)
                capture("main-return");dump("main-return")
                log.appendText("ACTUAL_SETTINGS_CROSS_ACTIVITY_CANCEL_AND_COMMIT=PASS\nWM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED\n")
            }
        } finally {
            main("unregister and close only the disposable settings fixture") {
                resumedConfig?.finish();application.unregisterActivityLifecycleCallbacks(tracker)
            }
            prefs.edit().also { editor ->
                keys.forEach {editor.remove(it)}
                saved.forEach{(key,value)->when(value){
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                }}
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy
            LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach {key -> ed.remove(key)} }.commit()
            AppConfig.isEInkMode=oldEink
        }
    }

    @Test fun actualAiImageProviderAndCoverDetailPredictiveBack() {
        requireFixture()
        assertEquals("Dedicated disposable emulator-only fixture", "true",
            InstrumentationRegistry.getArguments().getString("legadoPredictiveSettingsA9Fixture"))
        assertEquals(36,Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk"))
        assertEquals(2, Settings.Secure.getInt(app.contentResolver, "navigation_mode", -1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val evidence=File(app.filesDir,"visual-device-instrumentation/predictive-settings-a9").apply { mkdirs() }
        val automation=inst.uiAutomation
        val log=File(evidence,"metrics.txt")
        log.writeText("sdk=${Build.VERSION.SDK_INT} navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        var resumedPage: Activity?=null
        val application=app.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) { resumedPage=a }
            override fun onActivityPaused(a:Activity) { if(resumedPage===a) resumedPage=null }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) { if(resumedPage===a) resumedPage=null }
        }
        fun <T> bounded(label:String, block:()->T):T {
            val task=FutureTask(java.util.concurrent.Callable { block() })
            Thread(task,"settings-predictive-$label").apply {isDaemon=true;start()}
            try { return task.get(6,TimeUnit.SECONDS) }
            catch(f:ExecutionException) {throw(f.cause?:f)}
            catch(_:TimeoutException) {task.cancel(true);throw AssertionError("Settings predictive deadline: $label")}
        }
        fun capture(name:String):Pair<Int,Int> = bounded("screen") {
            val bitmap=checkNotNull(automation.takeScreenshot())
            try {
                File(evidence,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                bitmap.width to bitmap.height
            } finally { bitmap.recycle() }
        }
        fun dump(name:String) = bounded("window-dump") {
            val pipe=automation.executeShellCommand("dumpsys window --proto")
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val file=File(evidence,"$name-window.pb")
                file.outputStream().use { output ->
                    val buffer=ByteArray(8192)
                    var total=0
                    while(true) {
                        val n=input.read(buffer); if(n<0) break
                        total+=n;check(total<=16*1024*1024) {"WindowManager dump too large"}
                        output.write(buffer,0,n)
                    }
                    assertTrue(total>0)
                }
            }
        }
        fun awaitPage(type:Class<out Activity>, aiImageSection:Boolean=false):Activity {
            val deadline=SystemClock.uptimeMillis()+12_000
            while(SystemClock.uptimeMillis()<deadline) {
                val active=main("actual ordinary window") {
                    resumedPage?.takeIf { type.isInstance(it) && !it.isFinishing && !it.isDestroyed &&
                        it.hasWindowFocus() && (!aiImageSection || (it is ConfigActivity &&
                            it.intent.getStringExtra(io.legado.app.ui.config.AiSettingsRoutes.EXTRA_SECTION)=="image" &&
                            it.supportFragmentManager.findFragmentById(R.id.configFrameLayout) is io.legado.app.ui.config.AiConfigFragment &&
                            it.supportFragmentManager.findFragmentById(R.id.configFrameLayout)?.isResumed==true)) }
                }
                if(active!=null)return active
                SystemClock.sleep(100)
            }
            fail("Actual page never became resumed/focused: ${type.simpleName} aiImageSection=$aiImageSection")
            error("unreachable")
        }
        fun gesture(w:Int,h:Int,terminal:Int,reverseHeld:(()->Unit)?=null,held:()->Unit) {
            val down=SystemClock.uptimeMillis();val y=h/2f
            var last=1;var finished=false
            fun send(action:Int, x:Int) {
                assertTrue("Real system input rejected $action",bounded("touch") {
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try { automation.injectInputEvent(event,true) } finally {event.recycle()}
                })
            }
            send(MotionEvent.ACTION_DOWN,last)
            try {
                repeat(10) { i -> SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last) }
                SystemClock.sleep(220);held()
                if(reverseHeld!=null){
                    check(terminal==MotionEvent.ACTION_CANCEL)
                    val outer=last;val inner=w/5
                    repeat(8){i->SystemClock.sleep(32);last=outer-(outer-inner)*(i+1)/8;send(MotionEvent.ACTION_MOVE,last)}
                    SystemClock.sleep(180);reverseHeld()
                }
                send(terminal,last);finished=true
            } finally { if(!finished)send(MotionEvent.ACTION_CANCEL,last) }
        }
        fun assertQuiet(a:androidx.activity.ComponentActivity) = main("quiet settings dispatcher") {
            assertFalse("Actual quiet ordinary route must release app Back callback",a.onBackPressedDispatcher.hasEnabledCallbacks())
            assertFalse(a.isFinishing)
        }
        // Entry actions use actual visible Compose semantics. Back acceptance
        // below always uses real global touchscreen gestures, never this helper.
        fun tapActualLabel(activity:Activity,label:String){
            val end=SystemClock.uptimeMillis()+12000
            while(SystemClock.uptimeMillis()<end){
                val acted=main("A9 actual entry action"){
                    if(!activity.hasWindowFocus())return@main false
                    fun owners(v:View):List<ViewRootForTest> = when(v){
                        is ViewRootForTest -> listOf(v)
                        is ViewGroup -> (0 until v.childCount).flatMap{owners(v.getChildAt(it))}
                        else -> emptyList()
                    }
                    val found=owners(activity.window.decorView).flatMap{owner->
                        if(!owner.view.isShown)emptyList() else owner.semanticsOwner.getAllSemanticsNodes(false).filter{n->
                            n.boundsInRoot.width>0&&n.boundsInRoot.height>0&&
                                n.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true
                        }.mapNotNull{n->generateSequence(n){it.parent}.firstOrNull{
                            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)!=null&&
                                it.config.getOrNull(SemanticsProperties.Disabled)==null
                        }}
                    }
                    val action=found.singleOrNull()?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.action
                    if(action==null)false else {assertTrue(action());true}
                }
                if(acted)return
                SystemClock.sleep(100)
            }
            error("Actual A9 source label not uniquely actionable")
        }
        fun awaitVisibleText(label:String){
            val deadline=SystemClock.uptimeMillis()+12000
            while(SystemClock.uptimeMillis()<deadline){
                val found=bounded("A9 exact visible text"){
                    val root=automation.rootInActiveWindow?:return@bounded false
                    root.findAccessibilityNodeInfosByText(label).any{
                        it.isVisibleToUser&&it.packageName?.toString()==app.packageName&&
                            (it.text?.toString()==label||it.contentDescription?.toString()==label)
                    }
                }
                if(found)return
                val unmerged=main("A9 exact Compose text"){
                    val a=resumedPage?:return@main false
                    fun owners(v:View):List<ViewRootForTest> = when(v){
                        is ViewRootForTest -> listOf(v)
                        is ViewGroup -> (0 until v.childCount).flatMap{owners(v.getChildAt(it))}
                        else -> emptyList()
                    }
                    a.hasWindowFocus()&&owners(a.window.decorView).any{owner->
                        owner.view.isShown&&owner.semanticsOwner.getAllSemanticsNodes(false).any{n->
                            n.boundsInRoot.width>0&&n.boundsInRoot.height>0&&
                                n.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true
                        }
                    }
                }
                if(unmerged)return
                SystemClock.sleep(100)
            }
            error("Exact A9 visible text missing")
        }
        fun coverDialog(activity:Activity){
            val deadline=SystemClock.uptimeMillis()+12000
            var clicked=false
            while(SystemClock.uptimeMillis()<deadline&&!clicked){
                clicked=main("A9 actual one owned cover cell"){
                    val list=activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recycler_view)
                    if(list==null||list.adapter?.itemCount!=1||list.childCount!=1||!activity.hasWindowFocus())false
                    else {val cell=list.getChildAt(0);assertTrue(cell.isShown);assertTrue(cell.performLongClick());true}
                }
                if(!clicked)SystemClock.sleep(100)
            }
            assertTrue(clicked)
            awaitVisibleText(app.getString(R.string.cover_collection_delete_image_confirm))
            capture("a9-cover-dialog")
            bounded("A9 real dialog Back key"){
                val down=SystemClock.uptimeMillis()
                for(action in intArrayOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP)){
                    assertTrue(automation.injectInputEvent(android.view.KeyEvent(down,SystemClock.uptimeMillis(),action,
                        android.view.KeyEvent.KEYCODE_BACK,0),true))
                }
            }
            assertSame(activity,awaitPage(activity.javaClass))
            assertQuiet(activity as androidx.activity.ComponentActivity)
            capture("a9-cover-dialog-cancelled")
        }
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+setOf(PreferKey.themeMode,PreferKey.defaultHomePage,PreferKey.mainDoubleBackExit,
            PreferKey.defaultToRead,PreferKey.autoRefresh,PreferKey.autoCheckNewBackup,"autoUpdateVariant",
            PreferKey.aiImageProviderList,PreferKey.aiCurrentImageProviderId,PreferKey.coverCollectionDay,PreferKey.coverCollectionNight)
        val saved=prefs.all.filterKeys{it in keys}
        val oldEink=AppConfig.isEInkMode
        val savedLocal=mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"),"password" to LocalConfig.contains("password"))
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent=LocalConfig.password!=null
        val manager=io.legado.app.help.config.CoverCollectionManager
        val originalCollections=kotlinx.coroutines.runBlocking{manager.load(false)}
        assertTrue(originalCollections.isEmpty());assertTrue(AppConfig.aiImageProviderList.isEmpty())
        val provider=io.legado.app.ui.main.ai.AiImageProviderConfig(id="a9-local-provider",name="A9 local provider",
            baseUrl="http://127.0.0.1:9/v1",model="fixture")
        var fixture:io.legado.app.help.config.CoverCollectionManager.Collection?=null
        val input=File(app.cacheDir,"a9-cover-input.png");assertFalse(input.exists())
        main("register A9 lifecycle tracker"){application.registerActivityLifecycleCallbacks(tracker)}
        try{
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit,false).putBoolean(PreferKey.defaultToRead,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            main("owned A9 local provider"){
                AppConfig.aiImageProviderList=listOf(provider);AppConfig.aiCurrentImageProviderId=provider.id
            }
            val bitmap=Bitmap.createBitmap(40,60,Bitmap.Config.ARGB_8888)
            try{bitmap.eraseColor(Color.rgb(44,112,93));input.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}
            finally{bitmap.recycle()}
            fixture=kotlinx.coroutines.runBlocking{manager.create("A9 local cover",false)}
            fixture=kotlinx.coroutines.runBlocking{manager.addImages(app,checkNotNull(fixture),listOf(android.net.Uri.fromFile(input)))}
            val cover=checkNotNull(fixture);val coverPath=File(cover.images.single());assertTrue(coverPath.isFile)
            val imageBytes=coverPath.readBytes()
            val providerKeys=setOf(PreferKey.aiImageProviderList,PreferKey.aiCurrentImageProviderId)
            val providerPreference=prefs.all.filterKeys{it in providerKeys}
            fun unchanged(){
                main("A9 unchanged provider config"){
                    assertEquals(providerPreference,prefs.all.filterKeys{it in providerKeys})
                    assertEquals(listOf(provider),AppConfig.aiImageProviderList);assertEquals(provider.id,AppConfig.aiCurrentImageProviderId)
                    assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
                }
                assertEquals(cover,kotlinx.coroutines.runBlocking{manager.get(false,cover.id)})
                assertTrue(imageBytes.contentEquals(coverPath.readBytes()))
            }
            MainSession().use{scenario->
                scenario.launch(checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)))
                val mainHost=awaitPage(MainActivity::class.java)
                fun physical(parent:Activity,child:androidx.activity.ComponentActivity,prefix:String,ai:Boolean=false){
                    assertQuiet(child);unchanged()
                    val(w,h)=capture("$prefix-before");assertTrue(w>0&&h>w);dump("$prefix-before")
                    gesture(w,h,MotionEvent.ACTION_CANCEL,reverseHeld={
                        assertQuiet(child);unchanged();capture("$prefix-reversed");dump("$prefix-reversed")
                    }){assertQuiet(child);unchanged();capture("$prefix-held");dump("$prefix-held")}
                    assertSame(child,awaitPage(child.javaClass));assertQuiet(child);unchanged()
                    SystemClock.sleep(320);capture("$prefix-cancelled");dump("$prefix-cancelled")
                    gesture(w,h,MotionEvent.ACTION_UP){assertQuiet(child);unchanged();capture("$prefix-commit-held");dump("$prefix-commit-held")}
                    assertSame(parent,awaitPage(parent.javaClass,ai));assertQuiet(parent as androidx.activity.ComponentActivity)
                    main("A9 exact terminal identity"){assertTrue(child.isFinishing||child.isDestroyed)}
                    unchanged();SystemClock.sleep(320);capture("$prefix-return");dump("$prefix-return")
                    log.appendText("A9_PHYSICAL=${child.javaClass.simpleName} SAME_INSTANCE_CANCEL=PASS EXACT_PARENT_COMMIT=PASS STATE_UNCHANGED=PASS\n")
                }
                main("actual AI image settings section"){
                    mainHost.startActivity(Intent(mainHost,ConfigActivity::class.java).putExtra("configTag",ConfigTag.AI_CONFIG)
                        .putExtra(io.legado.app.ui.config.AiSettingsRoutes.EXTRA_SECTION,"image"))
                }
                val aiParent=awaitPage(ConfigActivity::class.java,true) as ConfigActivity
                assertQuiet(aiParent);capture("a9-provider-parent-before")
                tapActualLabel(aiParent,app.getString(R.string.ai_image_provider_manage))
                val aiChild=awaitPage(io.legado.app.ui.config.AiImageProviderManageActivity::class.java) as androidx.activity.ComponentActivity
                awaitVisibleText(provider.name);physical(aiParent,aiChild,"a9-provider",true)
                main("close exact AI parent"){aiParent.finish()};assertSame(mainHost,awaitPage(MainActivity::class.java))
                main("actual cover collection manager"){mainHost.startActivity(Intent(mainHost,
                    io.legado.app.ui.config.CoverCollectionManageActivity::class.java))}
                val coverParent=awaitPage(io.legado.app.ui.config.CoverCollectionManageActivity::class.java) as androidx.activity.ComponentActivity
                assertQuiet(coverParent);tapActualLabel(coverParent,app.getString(R.string.theme_day))
                awaitVisibleText(cover.name);capture("a9-cover-parent-before")
                tapActualLabel(coverParent,cover.name)
                val coverChild=awaitPage(io.legado.app.ui.config.CoverCollectionDetailActivity::class.java) as androidx.activity.ComponentActivity
                assertEquals(cover.id,coverChild.intent.getStringExtra("id"));assertFalse(coverChild.intent.getBooleanExtra("isNight",true))
                coverDialog(coverChild);unchanged();log.appendText("A9_COVER_DELETE_DIALOG_BACK_ONLY=PASS\n")
                physical(coverParent,coverChild,"a9-cover")
                main("close exact cover parent"){coverParent.finish()};assertSame(mainHost,awaitPage(MainActivity::class.java))
            }
        }finally{
            main("unregister A9 fixture tracker"){
                resumedPage?.takeUnless{it is MainActivity}?.finish();application.unregisterActivityLifecycleCallbacks(tracker)
            }
            fixture?.let{owned->
                val current=kotlinx.coroutines.runBlocking{manager.get(false,owned.id)}
                if(current!=null)kotlinx.coroutines.runBlocking{manager.delete(current)}
            }
            if(input.exists())assertTrue(input.delete())
            assertEquals(originalCollections,kotlinx.coroutines.runBlocking{manager.load(false)})
            prefs.edit().also{editor->
                keys.forEach{editor.remove(it)}
                saved.forEach{(key,value)->when(value){
                    is String->editor.putString(key,value)
                    is Boolean->editor.putBoolean(key,value)
                    is Int->editor.putInt(key,value)
                    is Long->editor.putLong(key,value)
                    is Float->editor.putFloat(key,value)
                    is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else->Unit
                }}
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy;LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent)"" else null
            LocalConfig.edit().also{ed->savedLocal.filterValues{!it}.keys.forEach{key->ed.remove(key)}}.commit()
            AppConfig.isEInkMode=oldEink
            assertEquals(saved,prefs.all.filterKeys{it in keys})
        }
        log.appendText("A9_FIXTURE_STATE_RESTORED=PASS\nA9_PHYSICAL_ROUTES=2/2\nWM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED\n")
    }

    @Test fun actualBookSourceDynamicPredictiveBack() {
        requireFixture()
        assertEquals("Dedicated disposable emulator-only fixture", "true",
            InstrumentationRegistry.getArguments().getString("legadoPredictiveBookSourceA10Fixture"))
        assertEquals(36,Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk"))
        assertEquals(2, Settings.Secure.getInt(app.contentResolver, "navigation_mode", -1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val evidence=File(app.filesDir,"visual-device-instrumentation/predictive-book-source-a10").apply { mkdirs() }
        val automation=inst.uiAutomation
        val log=File(evidence,"metrics.txt")
        log.writeText("sdk=${Build.VERSION.SDK_INT} navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        var resumedPage: Activity?=null
        val application=app.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) { resumedPage=a }
            override fun onActivityPaused(a:Activity) { if(resumedPage===a) resumedPage=null }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) { if(resumedPage===a) resumedPage=null }
        }
        fun <T> bounded(label:String, block:()->T):T {
            val task=FutureTask(java.util.concurrent.Callable { block() })
            Thread(task,"settings-predictive-$label").apply {isDaemon=true;start()}
            try { return task.get(6,TimeUnit.SECONDS) }
            catch(f:ExecutionException) {throw(f.cause?:f)}
            catch(_:TimeoutException) {task.cancel(true);throw AssertionError("Settings predictive deadline: $label")}
        }
        fun capture(name:String):Pair<Int,Int> = bounded("screen") {
            val bitmap=checkNotNull(automation.takeScreenshot())
            try {
                File(evidence,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                bitmap.width to bitmap.height
            } finally { bitmap.recycle() }
        }
        fun dump(name:String) = bounded("window-dump") {
            val pipe=automation.executeShellCommand("dumpsys window --proto")
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val file=File(evidence,"$name-window.pb")
                file.outputStream().use { output ->
                    val buffer=ByteArray(8192)
                    var total=0
                    while(true) {
                        val n=input.read(buffer); if(n<0) break
                        total+=n;check(total<=16*1024*1024) {"WindowManager dump too large"}
                        output.write(buffer,0,n)
                    }
                    assertTrue(total>0)
                }
            }
        }
        fun awaitPage(type:Class<out Activity>):Activity {
            val deadline=SystemClock.uptimeMillis()+12_000
            while(SystemClock.uptimeMillis()<deadline) {
                val active=main("actual ordinary window") {
                    resumedPage?.takeIf { type.isInstance(it) && !it.isFinishing && !it.isDestroyed &&
                        it.hasWindowFocus() }
                }
                if(active!=null)return active
                SystemClock.sleep(100)
            }
            fail("Actual page never became resumed/focused: ${type.simpleName}")
            error("unreachable")
        }
        fun gesture(w:Int,h:Int,terminal:Int,reverseHeld:(()->Unit)?=null,held:()->Unit) {
            val down=SystemClock.uptimeMillis();val y=h/2f
            var last=1;var finished=false
            fun send(action:Int, x:Int) {
                assertTrue("Real system input rejected $action",bounded("touch") {
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try { automation.injectInputEvent(event,true) } finally {event.recycle()}
                })
            }
            send(MotionEvent.ACTION_DOWN,last)
            try {
                repeat(10) { i -> SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last) }
                SystemClock.sleep(220);held()
                if(reverseHeld!=null){
                    check(terminal==MotionEvent.ACTION_CANCEL)
                    val outer=last;val inner=w/5
                    repeat(8){i->SystemClock.sleep(32);last=outer-(outer-inner)*(i+1)/8;send(MotionEvent.ACTION_MOVE,last)}
                    SystemClock.sleep(180);reverseHeld()
                }
                send(terminal,last);finished=true
            } finally { if(!finished)send(MotionEvent.ACTION_CANCEL,last) }
        }
        fun awaitOwnership(a:androidx.activity.ComponentActivity,owned:Boolean) {
            val end=SystemClock.uptimeMillis()+12000
            while(SystemClock.uptimeMillis()<end){
                if(main("A10 exact Back ownership") { !a.isFinishing && a.hasWindowFocus() && a.onBackPressedDispatcher.hasEnabledCallbacks()==owned })return
                SystemClock.sleep(80)
            }
            error("A10 Back ownership not reached: $owned")
        }
        // Current-process top-level actual windows only. A focusable
        // Compose DropdownMenu/Popup and the filter Dialog own independent
        // roots; the unfocused child's decor is not a popup proxy.
        data class A10WindowNode(val top:View,val owner:ViewRootForTest,
                                 val node:androidx.compose.ui.semantics.SemanticsNode)
        fun composeOwners(view:View):List<ViewRootForTest> = when(view){
            is ViewRootForTest -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap{composeOwners(view.getChildAt(it))}
            else -> emptyList()
        }
        fun focusedTopWindows():List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews().filter {
            it.isAttachedToWindow&&it.isShown&&it.hasWindowFocus()
        }
        fun focusedWindowNodes(activity:Activity,independent:Boolean):List<A10WindowNode>{
            if(resumedPage!==activity||activity.isFinishing||activity.isDestroyed)return emptyList()
            val top=focusedTopWindows().singleOrNull()?:return emptyList()
            if(independent){
                if(top===activity.window.decorView||activity.hasWindowFocus())return emptyList()
            }else if(top!==activity.window.decorView||!activity.hasWindowFocus())return emptyList()
            return composeOwners(top).flatMap{owner->
                if(!owner.view.isAttachedToWindow||!owner.view.isShown)emptyList()
                else owner.semanticsOwner.getAllSemanticsNodes(false).map{A10WindowNode(top,owner,it)}
            }
        }
        fun windowNodeRect(ref:A10WindowNode,full:Boolean=false):Rect?{
            val owner=ref.owner.view
            val clip=Rect()
            if(!owner.isAttachedToWindow||!owner.isShown||owner.alpha<=0f||
                !owner.getLocalVisibleRect(clip)||clip.isEmpty)return null
            val offset=IntArray(2);owner.getLocationInWindow(offset)
            val b=ref.node.boundsInWindow
            if(b.width<=0f||b.height<=0f||!b.left.isFinite()||!b.top.isFinite()||
                !b.right.isFinite()||!b.bottom.isFinite())return null
            val left=maxOf(b.left,clip.left+offset[0].toFloat())
            val top=maxOf(b.top,clip.top+offset[1].toFloat())
            val right=minOf(b.right,clip.right+offset[0].toFloat())
            val bottom=minOf(b.bottom,clip.bottom+offset[1].toFloat())
            if(right<=left||bottom<=top)return null
            // Parent evidence requires the entire interactive row, not a
            // partially clipped semantic node from the in-flight ViewPager.
            if(full&&(left!=b.left||top!=b.top||right!=b.right||bottom!=b.bottom||
                b.width<ref.node.size.width.toFloat()||b.height<ref.node.size.height.toFloat()))return null
            val screen=IntArray(2);val window=IntArray(2)
            ref.top.getLocationOnScreen(screen);ref.top.getLocationInWindow(window)
            val dx=screen[0]-window[0];val dy=screen[1]-window[1]
            return Rect(kotlin.math.ceil(left+dx).toInt(),kotlin.math.ceil(top+dy).toInt(),
                kotlin.math.floor(right+dx).toInt(),kotlin.math.floor(bottom+dy).toInt())
                .takeIf{!it.isEmpty}
        }
        fun A10WindowNode.exactLabel(label:String):Boolean =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any{it.text==label}||
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any{it==label}
        fun actionableRects(refs:List<A10WindowNode>,label:String,full:Boolean=false):List<Rect>{
            return refs.filter{it.exactLabel(label)&&windowNodeRect(it)!=null}.mapNotNull{ref->
                generateSequence(ref.node){it.parent}.firstOrNull{
                    it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.action!=null&&
                        it.config.getOrNull(SemanticsProperties.Disabled)==null
                }?.let{ref.copy(node=it)}
            }.distinctBy{it.owner to it.node.id}.mapNotNull{windowNodeRect(it,full)}
        }
        fun uniqueAction(refs:List<A10WindowNode>,label:String,topmost:Boolean=false,full:Boolean=false):Rect?{
            val hits=actionableRects(refs,label,full)
            return if(topmost)hits.minByOrNull{it.top}?.takeIf{first->hits.count{it.top==first.top}==1}
                else hits.singleOrNull()
        }
        data class MePlacement(val pagerScrollX:Int,val pagerItem:Int,val host:Rect,val target:Rect)
        fun settledMePlacement(parent:MainActivity,label:String):MePlacement?=main("A10 actual Me page geometry"){
            if(resumedPage!==parent||!parent.hasWindowFocus()||parent.isFinishing||parent.isDestroyed||
                selected(parent)!=R.id.menu_my_config)return@main null
            val pager=parent.findViewById<ViewPager>(R.id.view_pager_main)?:return@main null
            val host=parent.findViewById<View>(R.id.settings_overview_content_compose)?:return@main null
            if(!pager.isAttachedToWindow||!host.isAttachedToWindow||!host.isShown||
                pager.width<=0||host.width<=0||host.height<=0)return@main null
            val pagerScreen=IntArray(2);val hostScreen=IntArray(2)
            pager.getLocationOnScreen(pagerScreen);host.getLocationOnScreen(hostScreen)
            val clip=Rect()
            if(!host.getLocalVisibleRect(clip)||clip.left!=0||clip.right!=host.width)return@main null
            // Me's actual Compose host is MATCH_PARENT in its pager page.
            // Any horizontally shifted/clipped page is still in transition.
            if(hostScreen[0]!=pagerScreen[0]+pager.paddingLeft||
                host.width!=pager.width-pager.paddingLeft-pager.paddingRight)return@main null
            val owned=focusedWindowNodes(parent,false).filter{ref->
                generateSequence(ref.owner.view as View){it.parent as? View}.any{it===host}
            }
            val target=uniqueAction(owned,label,full=true)?:return@main null
            val hostRect=Rect(hostScreen[0],hostScreen[1],
                hostScreen[0]+host.width,hostScreen[1]+host.height)
            if(!hostRect.contains(target))return@main null
            MePlacement(pager.scrollX,pager.currentItem,hostRect,target)
        }
        fun awaitSettledMe(parent:MainActivity,label:String):Rect{
            val end=SystemClock.uptimeMillis()+12000
            var previous:MePlacement?=null;var stable=0
            while(SystemClock.uptimeMillis()<end){
                val sample=settledMePlacement(parent,label)
                stable=if(sample!=null&&sample==previous)stable+1 else if(sample!=null)1 else 0
                previous=sample
                if(sample!=null&&stable>=3)return sample.target
                SystemClock.sleep(80)
            }
            // Capture only owned synthetic parent on failure; it cannot count
            // as a passing parent/Back receipt.
            if(!File(evidence,"a10-parent.png").exists()&&main("A10 failed Me owner"){
                resumedPage===parent&&parent.hasWindowFocus()
            })runCatching{capture("a10-parent")}
            error("A10 Me selected/whole row stable geometry not reached; last=$previous")
        }
        fun menuFailure(child:Activity,stage:String,labels:List<String>,captureName:String):Nothing{
            val counts=runCatching{main("A10 bounded popup diagnostics"){
                val refs=focusedWindowNodes(child,true)
                val rootRefs=focusedWindowNodes(child,false)
                val exactCounts=labels.map{label->actionableRects(refs,label).size}
                val rootCounts=labels.map{label->actionableRects(rootRefs,label).size}
                "focusedWindows=${focusedTopWindows().size} childFocused=${child.hasWindowFocus()} " +
                    "popupNodes=${refs.size} popupMatches=$exactCounts rootMatches=$rootCounts"
            }}.getOrDefault("UNAVAILABLE")
            val owned=runCatching{main("A10 fail screenshot owner"){
                resumedPage===child&&!child.isFinishing&&!child.isDestroyed&&focusedTopWindows().size==1
            }}.getOrDefault(false)
            val captured=owned&&!File(evidence,"$captureName.png").exists()&&
                runCatching{capture(captureName)}.isSuccess
            error("A10 actual popup stage=$stage $counts diagnostic=$captureName captured=$captured")
        }
        data class IndependentMenu(val top:View,val token:android.os.IBinder,val actions:List<Rect>)
        fun independentMenuPlacement(child:androidx.activity.ComponentActivity,labels:List<String>):IndependentMenu?=
            main("A10 exact independent window labels"){
                val refs=focusedWindowNodes(child,true)
                val top=refs.firstOrNull()?.top?:return@main null
                val token=top.windowToken?:return@main null
                if(!child.onBackPressedDispatcher.hasEnabledCallbacks()||refs.any{it.top!==top})return@main null
                val rects=labels.map{uniqueAction(refs,it)}
                if(rects.any{it==null})null else IndependentMenu(top,token,rects.filterNotNull())
            }
        fun awaitIndependentMenu(child:androidx.activity.ComponentActivity,stage:String,
                                 labels:List<String>,captureName:String):IndependentMenu{
            val end=SystemClock.uptimeMillis()+12000
            var prior:IndependentMenu?=null
            while(SystemClock.uptimeMillis()<end){
                val ready=independentMenuPlacement(child,labels)
                if(ready!=null&&ready==prior)return ready
                prior=ready
                SystemClock.sleep(80)
            }
            menuFailure(child,stage,labels,captureName)
        }
        fun tapRect(rect:Rect){
            assertTrue(rect.width()>0&&rect.height()>0)
            bounded("A10 actual pointer"){
                val down=SystemClock.uptimeMillis()
                fun send(action:Int):Boolean{
                    val ev=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,rect.centerX().toFloat(),rect.centerY().toFloat(),0)
                    ev.source=InputDevice.SOURCE_TOUCHSCREEN
                    return try{automation.injectInputEvent(ev,true)}finally{ev.recycle()}
                }
                assertTrue(send(MotionEvent.ACTION_DOWN))
                var completed=false
                try{
                    SystemClock.sleep(40)
                    assertTrue(send(MotionEvent.ACTION_UP));completed=true
                }finally{if(!completed)send(MotionEvent.ACTION_CANCEL)}
            }
        }
        data class RootControl(val top:View,val token:android.os.IBinder,val rect:Rect)
        fun rootControl(child:Activity,label:String,topmost:Boolean=false):RootControl?=main("A10 exact active root control"){
            val refs=focusedWindowNodes(child,false)
            val top=refs.firstOrNull()?.top?:return@main null
            val token=top.windowToken?:return@main null
            uniqueAction(refs,label,topmost,full=true)?.let{RootControl(top,token,it)}
        }
        fun tapRootControl(child:Activity,label:String,stage:String,captureName:String,topmost:Boolean=false){
            val end=SystemClock.uptimeMillis()+12000
            var prior:RootControl?=null
            while(SystemClock.uptimeMillis()<end){
                val hit=rootControl(child,label,topmost)
                if(hit!=null&&hit==prior&&hit==rootControl(child,label,topmost)){tapRect(hit.rect);return}
                prior=hit
                SystemClock.sleep(80)
            }
            menuFailure(child,stage,listOf(label),captureName)
        }
        fun tapIndependentAction(child:androidx.activity.ComponentActivity,menu:IndependentMenu,
                                 labels:List<String>,stage:String,captureName:String,index:Int){
            if(menu!=independentMenuPlacement(child,labels))menuFailure(child,stage,labels,captureName)
            tapRect(menu.actions[index])
        }
        fun <T> poll(label:String, read:()->T?):T {
            val end=SystemClock.uptimeMillis()+12000
            while(SystemClock.uptimeMillis()<end){ val value=read();if(value!=null)return value;SystemClock.sleep(80) }
            error("A10 actual state missing: $label")
        }
        fun nodes(root:android.view.accessibility.AccessibilityNodeInfo):List<android.view.accessibility.AccessibilityNodeInfo>{
            val all=mutableListOf(root);var index=0
            while(index<all.size){
                val n=all[index++]
                for(i in 0 until n.childCount)n.getChild(i)?.let{all.add(it)}
                check(all.size<=2000){"A10 owned window hierarchy too large"}
            }
            return all
        }
        fun field():android.view.accessibility.AccessibilityNodeInfo? = bounded("A10 exact actual search field"){
            val root=automation.rootInActiveWindow?:return@bounded null
            if(root.packageName?.toString()!=app.packageName)return@bounded null
            nodes(root).filter{it.isVisibleToUser&&it.isEditable&&it.packageName?.toString()==app.packageName}.singleOrNull()
        }
        fun query(expected:String){
            poll<Unit>("exact actual Compose query") {
                val value=main("A10 source field semantics"){
                    val a=resumedPage?:return@main null
                    if(!a.hasWindowFocus())return@main null
                    fun owners(v:View):List<ViewRootForTest> = when(v){
                        is ViewRootForTest -> listOf(v)
                        is ViewGroup -> (0 until v.childCount).flatMap{owners(v.getChildAt(it))}
                        else -> emptyList()
                    }
                    owners(a.window.decorView).flatMap{owner->
                        if(!owner.view.isShown)emptyList() else owner.semanticsOwner.getAllSemanticsNodes(false)
                            .filter{n->n.boundsInRoot.width>0&&n.boundsInRoot.height>0}
                            .mapNotNull{n->n.config.getOrNull(SemanticsProperties.EditableText)?.text}
                    }.singleOrNull()
                }
                if(value==expected)Unit else null
            }
        }
        fun backKey(){
            bounded("A10 real modal Back key") {
                val down=SystemClock.uptimeMillis()
                for(action in intArrayOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP))
                    assertTrue(automation.injectInputEvent(android.view.KeyEvent(down,SystemClock.uptimeMillis(),action,
                        android.view.KeyEvent.KEYCODE_BACK,0),true))
            }
        }
        fun ime(a:Activity,expected:Boolean){
            poll<Unit>("actual IME visible=$expected"){
                if(main("A10 IME inset ownership"){
                    androidx.core.view.ViewCompat.getRootWindowInsets(a.window.decorView)
                        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==expected
                })Unit else null
            }
        }
        // Read actual visible Compose title nodes from the SAME focused child in
        // one main-thread snapshot. A missing/inactive root is never evidence
        // of a filtered row's absence. Use unmerged exact Text, not substring
        // matches in the merged Android accessibility row (which can combine
        // title, switch and action descriptions).
        data class OwnedRows(
            val ownerCount:Int,
            val visibleOwnerCount:Int,
            val alphaAll:Int,
            val betaAll:Int,
            val alphaVisible:Int,
            val betaVisible:Int
        )
        fun ownedRows(child:Activity,alpha:String,beta:String):OwnedRows? =
            main("A10 owned visible row snapshot"){
                if(resumedPage!==child||child.isFinishing||child.isDestroyed||!child.hasWindowFocus())
                    return@main null
                fun owners(v:View):List<ViewRootForTest> = when(v){
                    is ViewRootForTest -> listOf(v)
                    is ViewGroup -> (0 until v.childCount).flatMap{owners(v.getChildAt(it))}
                    else -> emptyList()
                }
                val roots=owners(child.window.decorView)
                var visibleRoots=0
                var alphaAll=0;var betaAll=0
                var alphaVisible=0;var betaVisible=0
                for(owner in roots){
                    val view=owner.view
                    val clip=Rect()
                    if(!view.isAttachedToWindow||!view.isShown||view.alpha<=0f||
                        view.width<=0||view.height<=0||!view.getLocalVisibleRect(clip)||clip.isEmpty)continue
                    visibleRoots++
                    for(node in owner.semanticsOwner.getAllSemanticsNodes(false)){
                        val texts=node.config.getOrNull(SemanticsProperties.Text)?:continue
                        val isAlpha=texts.any{it.text==alpha}
                        val isBeta=texts.any{it.text==beta}
                        if(!isAlpha&&!isBeta)continue
                        if(isAlpha)alphaAll++
                        if(isBeta)betaAll++
                        // boundsInRoot belongs to this Compose owner. Intersect
                        // its clipped/laid-out bounds with the owning View's
                        // actual local visible rectangle; never infer a row
                        // from DAO contents or an offscreen semantics entry.
                        val bounds=node.boundsInRoot
                        val visible=bounds.width>0f&&bounds.height>0f&&
                            bounds.left.isFinite()&&bounds.top.isFinite()&&
                            bounds.right.isFinite()&&bounds.bottom.isFinite()&&
                            bounds.left<clip.right&&bounds.right>clip.left&&
                            bounds.top<clip.bottom&&bounds.bottom>clip.top
                        if(visible&&isAlpha)alphaVisible++
                        if(visible&&isBeta)betaVisible++
                    }
                }
                OwnedRows(roots.size,visibleRoots,alphaAll,betaAll,alphaVisible,betaVisible)
            }
        fun requireOwnedRows(stage:String,child:Activity,alpha:String,beta:String,
                             alphaExpected:Boolean,diagnosticCapture:String){
            val deadline=SystemClock.uptimeMillis()+12000
            var last:OwnedRows?=null
            while(SystemClock.uptimeMillis()<deadline){
                last=ownedRows(child,alpha,beta)
                val sample=last
                if(sample!=null&&sample.visibleOwnerCount>0&&sample.betaAll==1&&sample.betaVisible==1&&
                    (if(alphaExpected)sample.alphaAll==1&&sample.alphaVisible==1
                    else sample.alphaAll==0&&sample.alphaVisible==0))return
                SystemClock.sleep(80)
            }
            // Bounded fail-only diagnostic. Counts and fixed synthetic stage
            // labels only: never emit arbitrary hierarchy text or user data.
            val a11y=runCatching{bounded("A10 failed row accessibility counts"){
                val root=automation.rootInActiveWindow?:return@bounded "NO_ROOT"
                if(root.packageName?.toString()!=app.packageName)return@bounded "WRONG_OWNER"
                fun count(label:String)=root.findAccessibilityNodeInfosByText(label).count{
                    it.isVisibleToUser&&it.packageName?.toString()==app.packageName&&it.text?.toString()==label
                }
                "alpha=${count(alpha)},beta=${count(beta)}"
            }}.getOrDefault("UNAVAILABLE")
            val ownsChild=runCatching{main("A10 failed row child ownership"){
                resumedPage===child&&!child.isFinishing&&!child.isDestroyed&&child.hasWindowFocus()
            }}.getOrDefault(false)
            val count=runCatching{bounded("A10 failed row fixture count"){
                io.legado.app.data.appDb.bookSourceDao.allCount()
            }}.getOrDefault(-1)
            // Reuse a not-yet-written expected artifact name only on failure
            // so the unchanged host retains a child screenshot for diagnosis.
            // It cannot satisfy any gesture gate: method will fail and metrics
            // remain incomplete.
            val captured=ownsChild&&!File(evidence,"$diagnosticCapture.png").exists()&&
                runCatching{capture(diagnosticCapture)}.isSuccess
            error("A10 owned row stage=$stage alphaExpected=$alphaExpected childOwned=$ownsChild " +
                "compose=$last a11y=$a11y fixtureCount=$count diagnostic=$diagnosticCapture captured=$captured")
        }
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+setOf(PreferKey.themeMode,PreferKey.defaultHomePage,PreferKey.mainDoubleBackExit,
            PreferKey.defaultToRead,PreferKey.autoRefresh,PreferKey.autoCheckNewBackup,"autoUpdateVariant")
        val saved=prefs.all.filterKeys{it in keys}
        val oldEink=AppConfig.isEInkMode
        val localKeys=setOf("privacyPolicyOk","appVersionCode","password","bookSourceHelpVersion")
        val savedLocal=localKeys.associateWith{LocalConfig.contains(it)}
        val oldPrivacy=LocalConfig.privacyPolicyOk;val oldVersion=LocalConfig.versionCode
        val oldHelp=LocalConfig.getInt("bookSourceHelpVersion",0)
        val oldPasswordPresent=LocalConfig.password!=null
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val dao=io.legado.app.data.appDb.bookSourceDao
        assertEquals("Disposable database only",0,dao.allCount())
        val a=io.legado.app.data.entities.BookSource(bookSourceUrl="http://127.0.0.1:9/a10-a",
            bookSourceName="A10 Alpha",bookSourceGroup="A10 owned group",enabled=false,enabledExplore=false)
        val b=io.legado.app.data.entities.BookSource(bookSourceUrl="http://127.0.0.1:9/a10-b",
            bookSourceName="A10 Beta",enabled=false,enabledExplore=false,customOrder=1)
        val alpha=a.getDisPlayNameGroup();val beta=b.getDisPlayNameGroup()
        var inserted=false
        fun unchanged(){
            assertEquals(2,dao.allCount())
            for(source in listOf(a,b)){
                val actual=checkNotNull(dao.getBookSource(source.bookSourceUrl))
                assertTrue(source.equal(actual))
                assertEquals(source.enabled,actual.enabled);assertEquals(source.enabledExplore,actual.enabledExplore)
                assertEquals(source.customOrder,actual.customOrder)
            }
            assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
        }
        main("register A10 lifecycle tracker"){application.registerActivityLifecycleCallbacks(tracker)}
        try{
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            LocalConfig.edit().putInt("bookSourceHelpVersion",1).commit()
            prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit,false).putBoolean(PreferKey.defaultToRead,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            dao.insert(a,b);inserted=true
            MainSession().use{scenario->
                scenario.launch(checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)))
                val parent=awaitPage(MainActivity::class.java) as MainActivity
                val me=main("A10 actual main tab bounds"){tabBounds(parent).getValue(R.id.menu_my_config)}
                tapRect(me)
                val sourceLabel=app.getString(R.string.book_source_manage)
                awaitSettledMe(parent,sourceLabel)
                capture("a10-parent");dump("a10-parent")
                fun enter(stage:String,diagnosticCapture:String):io.legado.app.ui.book.source.manage.BookSourceActivity{
                    // Same actual, fully placed Me row and physical pointer for
                    // both initial entry and re-entry after native return.
                    tapRect(awaitSettledMe(parent,sourceLabel))
                    val child=awaitPage(io.legado.app.ui.book.source.manage.BookSourceActivity::class.java)
                        as io.legado.app.ui.book.source.manage.BookSourceActivity
                    assertEquals(parent.taskId,child.taskId);assertFalse(child.isTaskRoot)
                    query("");requireOwnedRows(stage,child,alpha,beta,true,diagnosticCapture);awaitOwnership(child,false);unchanged()
                    return child
                }
                var child=enter("initial-entry","a10-root-before")
                // Popup owns a real Back before filter/search/parent cases.
                val menuLabel=app.getString(R.string.more_menu)
                val pageMenuLabels=listOf(app.getString(R.string.import_local),app.getString(R.string.import_on_line))
                tapRootControl(child,menuLabel,"page-menu-button","a10-menu-open",topmost=true)
                val pageMenu=awaitIndependentMenu(child,"page-menu",pageMenuLabels,"a10-menu-open")
                capture("a10-menu-open")
                if(pageMenu!=independentMenuPlacement(child,pageMenuLabels))
                    menuFailure(child,"page-menu-stale-before-back",pageMenuLabels,"a10-menu-open")
                backKey()
                assertSame(child,awaitPage(child.javaClass));awaitOwnership(child,false);query("");unchanged()
                poll<Unit>("exact page popup detached/hidden after real Back"){
                    val gone=main("A10 independent popup owner removed"){
                        android.view.inspector.WindowInspector.getGlobalWindowViews().none{
                            it===pageMenu.top&&it.isAttachedToWindow&&it.isShown
                        }
                    }
                    if(gone)Unit else null
                }
                capture("a10-menu-dismissed")
                // Group filter sets a non-empty query without focusing the search field.
                // A compact layout may place this actual control in page overflow.
                val groupLabel=app.getString(R.string.menu_action_group)
                val groupDirect=rootControl(child,groupLabel)
                if(groupDirect!=null)tapRootControl(child,groupLabel,"group-button","a10-query-before")
                else{
                    tapRootControl(child,menuLabel,"group-overflow-button","a10-query-before",topmost=true)
                    val labels=listOf(groupLabel)+pageMenuLabels
                    val actions=awaitIndependentMenu(child,"group-overflow",labels,"a10-query-before")
                    tapIndependentAction(child,actions,labels,"group-overflow-stale","a10-query-before",0)
                }
                val noGroup=app.getString(R.string.no_group)
                val filterLabels=listOf(noGroup,app.getString(R.string.group_manage))
                val filter=awaitIndependentMenu(child,"group-filter",filterLabels,"a10-query-before")
                tapIndependentAction(child,filter,filterLabels,"group-filter-stale","a10-query-before",0)
                assertSame(child,awaitPage(child.javaClass))
                query(noGroup);requireOwnedRows("filter-no-group",child,alpha,beta,false,"a10-query-before")
                ime(child,false);awaitOwnership(child,true);unchanged()
                val(w,h)=capture("a10-query-before");dump("a10-query-before")
                gesture(w,h,MotionEvent.ACTION_CANCEL){
                    awaitOwnership(child,true);capture("a10-query-held");dump("a10-query-held")
                }
                assertSame(child,awaitPage(child.javaClass));query(noGroup)
                awaitOwnership(child,true);unchanged();capture("a10-query-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP){awaitOwnership(child,true);capture("a10-query-commit-held")}
                assertSame(child,awaitPage(child.javaClass));query("");requireOwnedRows("filter-cleared",child,alpha,beta,true,"a10-query-cleared")
                awaitOwnership(child,false);unchanged();capture("a10-query-cleared")
                log.appendText("A10_QUERY_CANCEL_AND_CLEAR=PASS SAME_CHILD=PASS\n")
                capture("a10-root-before");dump("a10-root-before")
                gesture(w,h,MotionEvent.ACTION_CANCEL,reverseHeld={
                    awaitOwnership(child,false);capture("a10-root-reversed");dump("a10-root-reversed")
                }){awaitOwnership(child,false);capture("a10-root-held");dump("a10-root-held")}
                assertSame(child,awaitPage(child.javaClass));awaitOwnership(child,false);unchanged()
                SystemClock.sleep(320);capture("a10-root-cancelled");dump("a10-root-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP){awaitOwnership(child,false);capture("a10-root-commit-held");dump("a10-root-commit-held")}
                assertSame(parent,awaitPage(MainActivity::class.java))
                main("A10 exact terminal identity"){assertTrue(child.isFinishing||child.isDestroyed)}
                unchanged();SystemClock.sleep(320);awaitSettledMe(parent,sourceLabel)
                capture("a10-root-return");dump("a10-root-return")
                log.appendText("A10_QUIET_PHYSICAL_ROOT_CANCEL=PASS EXACT_PARENT_COMMIT=PASS\n")
                child=enter("ime-reentry","a10-ime-before")
                val search=poll("search focus target"){field()}
                tapRect(Rect().also(search::getBoundsInScreen))
                ime(child,true);awaitOwnership(child,true)
                val n=poll("focused editable field"){field()?.takeIf{it.isFocused}}
                val args=Bundle().apply{putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE," ")}
                assertTrue(bounded("A10 actual editable whitespace query"){
                    n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,args)
                })
                query(" ");capture("a10-ime-before")
                gesture(w,h,MotionEvent.ACTION_UP){capture("a10-ime-held")}
                assertSame(child,awaitPage(child.javaClass));ime(child,false);query(" ");awaitOwnership(child,true)
                capture("a10-ime-hidden-query-retained");unchanged()
                gesture(w,h,MotionEvent.ACTION_UP){awaitOwnership(child,true)}
                assertSame(child,awaitPage(child.javaClass));query("");unchanged()
                capture("a10-whitespace-query-cleared")
                log.appendText("A10_IME_BACK_RETAINS_WHITESPACE=PASS A10_NEXT_BACK_CLEARS_WHITESPACE=PASS SAME_CHILD=PASS\n")
                // This focused field is deliberately app-owned while focused even after IME dismissal.
                // Do not falsely claim it has become a quiet native-root route.
                main("A10 fixture close after search scope"){child.finish()}
                assertSame(parent,awaitPage(MainActivity::class.java))
            }
        }finally{
            main("unregister A10 fixture tracker"){
                resumedPage?.takeUnless{it is MainActivity}?.let{it.finish();if(!it.isFinishing)it.finish()}
                application.unregisterActivityLifecycleCallbacks(tracker)
            }
            if(inserted){dao.delete(a.bookSourceUrl);dao.delete(b.bookSourceUrl)}
            assertEquals(0,dao.allCount())
            prefs.edit().also{editor->
                keys.forEach{editor.remove(it)}
                saved.forEach{(key,value)->when(value){
                    is String->editor.putString(key,value)
                    is Boolean->editor.putBoolean(key,value)
                    is Int->editor.putInt(key,value)
                    is Long->editor.putLong(key,value)
                    is Float->editor.putFloat(key,value)
                    is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else->Unit
                }}
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy;LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent)"" else null
            LocalConfig.edit().also{ed->ed.putInt("bookSourceHelpVersion",oldHelp);savedLocal.filterValues{!it}.keys.forEach{key->ed.remove(key)}}.commit()
            AppConfig.isEInkMode=oldEink
            assertEquals(saved,prefs.all.filterKeys{it in keys})
        }
        log.appendText("A10_FIXTURE_STATE_RESTORED=PASS A10_MODAL_OWNER=PASS\nWM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED\n")
    }

    @Test fun actualQuietOrdinaryActivityCrossActivityPredictiveBack() {
        requireFixture()
        assertEquals("Dedicated disposable emulator-only fixture", "true",
            InstrumentationRegistry.getArguments().getString("legadoPredictiveOrdinaryFixture"))
        assertTrue(Build.VERSION.SDK_INT >= 34)
        assertEquals(2, Settings.Secure.getInt(app.contentResolver, "navigation_mode", -1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val evidence=File(app.filesDir,"visual-device-instrumentation/predictive-ordinary").apply { mkdirs() }
        val automation=inst.uiAutomation
        val log=File(evidence,"metrics.txt")
        log.writeText("sdk=${Build.VERSION.SDK_INT} navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        var resumedPage: Activity?=null
        val application=app.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) { resumedPage=a }
            override fun onActivityPaused(a:Activity) { if(resumedPage===a) resumedPage=null }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) { if(resumedPage===a) resumedPage=null }
        }
        fun <T> bounded(label:String, block:()->T):T {
            val task=FutureTask(java.util.concurrent.Callable { block() })
            Thread(task,"settings-predictive-$label").apply {isDaemon=true;start()}
            try { return task.get(6,TimeUnit.SECONDS) }
            catch(f:ExecutionException) {throw(f.cause?:f)}
            catch(_:TimeoutException) {task.cancel(true);throw AssertionError("Settings predictive deadline: $label")}
        }
        fun capture(name:String):Pair<Int,Int> = bounded("screen") {
            val bitmap=checkNotNull(automation.takeScreenshot())
            try {
                File(evidence,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                bitmap.width to bitmap.height
            } finally { bitmap.recycle() }
        }
        fun dump(name:String) = bounded("window-dump") {
            val pipe=automation.executeShellCommand("dumpsys window --proto")
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val file=File(evidence,"$name-window.pb")
                file.outputStream().use { output ->
                    val buffer=ByteArray(8192)
                    var total=0
                    while(true) {
                        val n=input.read(buffer); if(n<0) break
                        total+=n;check(total<=16*1024*1024) {"WindowManager dump too large"}
                        output.write(buffer,0,n)
                    }
                    assertTrue(total>0)
                }
            }
        }
        fun awaitPage(type:Class<out Activity>, expectedSection:String?=null):Activity {
            val deadline=SystemClock.uptimeMillis()+12_000
            while(SystemClock.uptimeMillis()<deadline) {
                val active=main("actual ordinary window") {
                    resumedPage?.takeIf { type.isInstance(it) && !it.isFinishing && !it.isDestroyed &&
                        it.hasWindowFocus() && (it !is ConfigActivity ||
                            it.intent.getStringExtra(AppearanceSettingsRoutes.SECTION_EXTRA)==expectedSection &&
                            it.supportFragmentManager.findFragmentById(R.id.configFrameLayout)?.isResumed==true) }
                }
                if(active!=null)return active
                SystemClock.sleep(100)
            }
            fail("Actual page never became resumed/focused: ${type.simpleName} section=$expectedSection")
            error("unreachable")
        }
        fun gesture(w:Int,h:Int,terminal:Int,held:()->Unit) {
            val down=SystemClock.uptimeMillis();val y=h/2f
            var last=1;var finished=false
            fun send(action:Int, x:Int) {
                assertTrue("Real system input rejected $action",bounded("touch") {
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try { automation.injectInputEvent(event,true) } finally {event.recycle()}
                })
            }
            send(MotionEvent.ACTION_DOWN,last)
            try {
                repeat(10) { i -> SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last) }
                SystemClock.sleep(220);held()
                send(terminal,last);finished=true
            } finally { if(!finished)send(MotionEvent.ACTION_CANCEL,last) }
        }
        fun assertQuiet(a:androidx.activity.ComponentActivity) = main("quiet settings dispatcher") {
            assertFalse("Actual quiet ordinary route must release app Back callback",a.onBackPressedDispatcher.hasEnabledCallbacks())
            assertFalse(a.isFinishing)
        }
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+setOf(PreferKey.themeMode,PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit,PreferKey.defaultToRead,PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup,"autoUpdateVariant")
        val saved=prefs.all.filterKeys {it in keys}
        val oldEink=AppConfig.isEInkMode
        val savedLocal=mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"),"password" to LocalConfig.contains("password"))
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent=LocalConfig.password!=null
        main("register actual settings lifecycle tracker") {application.registerActivityLifecycleCallbacks(tracker)}
        try {
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            prefs.edit().putString(PreferKey.themeMode,"1").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit,false).putBoolean(PreferKey.defaultToRead,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            MainSession().use { scenario ->
                scenario.launch(checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)))
                scenario.onActivity { a ->
                    a.startActivity(Intent(a,ConfigActivity::class.java).putExtra("configTag",ConfigTag.THEME_CONFIG)
                        .putExtra(AppearanceSettingsRoutes.SECTION_EXTRA,AppearanceSection.HOME.name))
                }
                val parent=awaitPage(ConfigActivity::class.java,AppearanceSection.HOME.name) as ConfigActivity
                assertQuiet(parent)
                val (w,h)=capture("settings-parent-before")
                assertTrue(w>0 && h>w)
                main("launch actual navigation bar destination from its appearance section") {
                    parent.startActivity(Intent(parent,io.legado.app.ui.config.NavigationBarManageActivity::class.java))
                }
                val child=awaitPage(io.legado.app.ui.config.NavigationBarManageActivity::class.java)
                    as androidx.activity.ComponentActivity
                assertQuiet(child);capture("settings-child-before");dump("settings-child-before")
                gesture(w,h,MotionEvent.ACTION_CANCEL) {capture("settings-child-held");dump("settings-child-held")}
                assertSame(child,awaitPage(child.javaClass));assertQuiet(child)
                SystemClock.sleep(320);capture("settings-child-cancelled");dump("settings-child-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP) {capture("settings-child-commit-held");dump("settings-child-commit-held")}
                assertSame(parent,awaitPage(ConfigActivity::class.java,AppearanceSection.HOME.name))
                assertQuiet(parent);SystemClock.sleep(320);capture("settings-parent-return");dump("settings-parent-return")
                gesture(w,h,MotionEvent.ACTION_UP) {capture("settings-parent-held");dump("settings-parent-held")}
                waitFor(scenario,"Actual Main survives settings return") { it.hasWindowFocus() }
                capture("main-before-list")
                scenario.onActivity { a ->
                    a.startActivity(Intent(a,io.legado.app.ui.book.bookmark.AllBookmarkActivity::class.java))
                }
                val list=awaitPage(io.legado.app.ui.book.bookmark.AllBookmarkActivity::class.java)
                    as androidx.activity.ComponentActivity
                assertQuiet(list);capture("list-before");dump("list-before")
                gesture(w,h,MotionEvent.ACTION_CANCEL) {capture("list-held");dump("list-held")}
                assertSame(list,awaitPage(list.javaClass));assertQuiet(list)
                SystemClock.sleep(320);capture("list-cancelled");dump("list-cancelled")
                gesture(w,h,MotionEvent.ACTION_UP) {capture("list-commit-held");dump("list-commit-held")}
                waitFor(scenario,"Actual Main survives bookmark list return") {it.hasWindowFocus()}
                SystemClock.sleep(320);capture("main-return");dump("main-return")

                // A2: eight actual quiet Activity roots. The two physical
                // representatives retain their real Activity predecessor;
                // the other six prove the application's runtime callback
                // ownership and ordinary terminal Back, not OS-held pixels.
                val mainHost=awaitPage(MainActivity::class.java)
                fun launchA2(from:Activity,type:Class<out androidx.activity.ComponentActivity>):
                    androidx.activity.ComponentActivity {
                    main("launch A2 ${type.simpleName}") { from.startActivity(Intent(from,type)) }
                    return (awaitPage(type) as androidx.activity.ComponentActivity).also { assertQuiet(it) }
                }
                fun awaitA2Return(from:Activity,section:String?,child:Activity) {
                    assertSame(from,awaitPage(from.javaClass,section))
                    main("A2 exact terminal ownership") {
                        assertTrue(child.isFinishing || child.isDestroyed)
                    }
                    if(from is ConfigActivity) assertQuiet(from)
                }
                fun ordinaryA2(from:Activity,section:String?,type:Class<out androidx.activity.ComponentActivity>) {
                    val child=launchA2(from,type)
                    bounded("A2 ordinary system Back key") {
                        val down=SystemClock.uptimeMillis()
                        for(action in intArrayOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP)) {
                            val event=android.view.KeyEvent(down,SystemClock.uptimeMillis(),action,
                                android.view.KeyEvent.KEYCODE_BACK,0)
                            assertTrue(automation.injectInputEvent(event,true))
                        }
                    }
                    awaitA2Return(from,section,child)
                    log.appendText("A2_RUNTIME_QUIET=${type.simpleName} TERMINAL_RETURN=PASS\n")
                }
                fun physicalA2(from:Activity,section:String?,type:Class<out androidx.activity.ComponentActivity>,name:String,family:String="A2") {
                    capture("$name-parent-before")
                    val child=launchA2(from,type)
                    capture("$name-before");dump("$name-before")
                    gesture(w,h,MotionEvent.ACTION_CANCEL) { capture("$name-held");dump("$name-held") }
                    assertSame(child,awaitPage(type));assertQuiet(child)
                    SystemClock.sleep(320);capture("$name-cancelled");dump("$name-cancelled")
                    gesture(w,h,MotionEvent.ACTION_UP) { capture("$name-commit-held");dump("$name-commit-held") }
                    awaitA2Return(from,section,child)
                    SystemClock.sleep(320);capture("$name-return");dump("$name-return")
                    log.appendText("${family}_RUNTIME_QUIET=${type.simpleName} TERMINAL_RETURN=PASS PHYSICAL_CANCEL_COMMIT=PASS\n")
                }
                // Main directly owns the actual list Activity predecessor.
                physicalA2(mainHost,null,io.legado.app.ui.dict.rule.DictRuleActivity::class.java,"a2-dict")
                for(type in listOf(
                    io.legado.app.ui.main.bookshelf.BookshelfTagManageActivity::class.java,
                    io.legado.app.ui.rss.subscription.RuleSubActivity::class.java,
                    io.legado.app.ui.autoTask.AutoTaskActivity::class.java,
                    io.legado.app.ui.book.toc.rule.TxtTocRuleActivity::class.java,
                    io.legado.app.ui.config.CoverCollectionManageActivity::class.java
                )) ordinaryA2(mainHost,null,type)
                main("open actual appearance reader section") {
                    mainHost.startActivity(Intent(mainHost,ConfigActivity::class.java)
                        .putExtra("configTag",ConfigTag.THEME_CONFIG)
                        .putExtra(AppearanceSettingsRoutes.SECTION_EXTRA,AppearanceSection.READER.name))
                }
                val readerAppearance=awaitPage(ConfigActivity::class.java,AppearanceSection.READER.name) as ConfigActivity
                assertQuiet(readerAppearance)
                physicalA2(readerAppearance,AppearanceSection.READER.name,
                    io.legado.app.ui.config.BubbleManageActivity::class.java,"a2-bubble")
                ordinaryA2(readerAppearance,AppearanceSection.READER.name,
                    io.legado.app.ui.config.EpubLoadingTemplateManageActivity::class.java)
                // A3: reader presentation list roots preserve existing editor/dialog owners.
                // Share template uses its actual appearance predecessor. Advanced lists
                // here are explicit Activity launches: runtime/terminal proof only.
                physicalA2(readerAppearance,AppearanceSection.READER.name,
                    io.legado.app.ui.config.ShareNoteTemplateManageActivity::class.java,"a3-share","A3")
                fun ordinaryA3(from:Activity,section:String?,type:Class<out androidx.activity.ComponentActivity>,
                    extras:(Intent)->Unit = {}) {
                    main("launch A3 ${type.simpleName}") {
                        from.startActivity(Intent(from,type).apply { extras(this) })
                    }
                    val child=awaitPage(type) as androidx.activity.ComponentActivity
                    assertQuiet(child)
                    bounded("A3 ordinary system Back key") {
                        val down=SystemClock.uptimeMillis()
                        for(action in intArrayOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP)) {
                            val event=android.view.KeyEvent(down,SystemClock.uptimeMillis(),action,
                                android.view.KeyEvent.KEYCODE_BACK,0)
                            assertTrue(automation.injectInputEvent(event,true))
                        }
                    }
                    awaitA2Return(from,section,child)
                    log.appendText("A3_RUNTIME_QUIET=${type.simpleName} TERMINAL_RETURN=PASS\n")
                }
                ordinaryA3(readerAppearance,AppearanceSection.READER.name,
                    io.legado.app.ui.config.AdvancedTitleManageActivity::class.java)
                ordinaryA3(readerAppearance,AppearanceSection.READER.name,
                    io.legado.app.ui.config.AdvancedTipManageActivity::class.java) {
                    it.putExtra("slot","HEADER")
                }
                val epubHost=launchA2(readerAppearance,io.legado.app.ui.config.EpubLoadingTemplateManageActivity::class.java)
                ordinaryA3(epubHost,null,io.legado.app.ui.config.EpubLoadingTemplatePreviewActivity::class.java) {
                    it.putExtra("templateId",io.legado.app.help.config.EpubLoadingTemplateStore.selected(epubHost).id)
                    it.putExtra("night",false)
                }
                main("close A3 epub template parent") { epubHost.finish() }
                awaitA2Return(readerAppearance,AppearanceSection.READER.name,epubHost)
                log.appendText("A3_ACTUAL_ROOTS_RUNTIME_QUIET_AND_TERMINAL=4/4 PHYSICAL_REPRESENTATIVES=1/1\n")
                // Close the fixture's parent only after its two child routes
                // returned, so no leftover window can invalidate the next case.
                main("close A2 reader appearance parent") { readerAppearance.finish() }
                assertSame(mainHost,awaitPage(MainActivity::class.java))
                log.appendText("A2_ACTUAL_ROOTS_RUNTIME_QUIET_AND_TERMINAL=8/8 PHYSICAL_REPRESENTATIVES=2/2\n")
                log.appendText("ACTUAL_ORDINARY_ACTIVITY_CROSS_ACTIVITY_CANCEL_AND_COMMIT=PASS\nWM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED\n")
            }
        } finally {
            main("unregister and close only the disposable settings fixture") {
                resumedPage?.takeUnless{it is MainActivity}?.finish();application.unregisterActivityLifecycleCallbacks(tracker)
            }
            prefs.edit().also { editor ->
                keys.forEach {editor.remove(it)}
                saved.forEach{(key,value)->when(value){
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                }}
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy
            LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach {key -> ed.remove(key)} }.commit()
            AppConfig.isEInkMode=oldEink
        }
    }

    @Test fun productionMainChromeUsesRealCacheAndSingleRoute() {
        requireFixture()
        checkpoint("fixture verified")
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+UiDesignPreferences.glassSurfaceKeys+setOf(UiDesignPreferences.GLASS_BLUR,PreferKey.showDiscovery,
            PreferKey.showRss,PreferKey.showReadRecord,PreferKey.mergeDiscoveryRss,PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup,"autoUpdateVariant",PreferKey.bottomBarLayoutMode,
            PreferKey.bottomBarEffectMode,PreferKey.themeMode)
        val saved=prefs.all.filterKeys { it in keys }
        val savedLocal=mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"), "password" to LocalConfig.contains("password"))
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        // Fresh runner only; never read/use a nonempty password, or act on user data.
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent=LocalConfig.password!=null
        val oldEink=AppConfig.isEInkMode
        try {
            // This is controlled test setup, not the independent first-run smoke.
            // The latter actually exercises three dialogs on a fresh install.
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            prefs.edit().putBoolean(PreferKey.showDiscovery,true).putBoolean(PreferKey.showRss,true)
                .putBoolean(PreferKey.showReadRecord,true).putBoolean(PreferKey.mergeDiscoveryRss,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).putString(PreferKey.themeMode,"1").commit()
            AppConfig.isEInkMode=false
            AppConfig.bottomBarEffectMode="glass"
            AppConfig.bottomBarLayoutMode="floating"
            // Preserve the existing legacy global-strength test path regardless of a prior explicit MAIN_NAV profile.
            UiDesignPreferences.resetGlassSurface(app,UiGlassSurface.MAIN_NAV)
            UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.MEDIUM)
            val themeFailures = mutableListOf<AssertionError>()
            for (engine in UiDesignEngine.entries) {
                val name=engine.name.lowercase()
                try {
                UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=engine,glass=true,uiFontScale=10))
                checkpoint("BEFORE launch $name")
                MainSession().use { scenario ->
                    scenario.launch(Intent(app,MainActivity::class.java).putExtra("targetPage","bookshelf"))
                    checkpoint("AFTER launch $name")
                    waitFor(scenario,"initial real optical cache") {
                        selected(it)==R.id.menu_bookshelf && it.mainChromeRawReaderForTest?.let { r ->
                            r.successfulDraws>0 && r.lastSampleAvailable }==true
                    }
                    snapshot(scenario,"$name-product.png").recycle()
                    scenario.onActivity { a ->
                        val chrome = a.findViewById<View>(R.id.main_native_chrome)
                        val visibleOwner=checkNotNull(root(chrome)).view
                        assertTrue("Visible dock admits local artwork", homeMenuHostVisible(visibleOwner,a.lifecycle,Rect()))
                        val oldVisibility=chrome.visibility
                        try {
                            chrome.visibility=View.INVISIBLE
                            assertFalse("Hidden dock cannot admit local animation",homeMenuHostVisible(visibleOwner,a.lifecycle,Rect()))
                        } finally { chrome.visibility=oldVisibility }
                        assertFalse("Detached child cannot admit local animation",homeMenuHostVisible(View(a),a.lifecycle,Rect()))
                        fun imageViews(v: View): Int = when (v) {
                            is android.widget.ImageView -> 1
                            is ViewGroup -> (0 until v.childCount).sumOf { imageViews(v.getChildAt(it)) }
                            else -> 0
                        }
                        assertEquals("No native ImageView inside the Compose navigation",0,imageViews(chrome))
                        val bounds = tabBounds(a)
                        assertEquals("Five actual visible semantic tabs",5,bounds.size)
                        val owner = checkNotNull(root(chrome))
                        val menu = a.findViewById<NavigationBarView>(R.id.bottom_navigation_view).menu
                        val tabs = owner.semanticsOwner.getAllSemanticsNodes(true).filter {
                            it.config.getOrNull(SemanticsProperties.Selected) != null
                        }
                        assertEquals("One selected actual Compose slot",1,tabs.count {
                            it.config.getOrNull(SemanticsProperties.Selected) == true
                        })
                        for (i in 0 until menu.size()) {
                            val item = menu.getItem(i)
                            if (!item.isVisible) continue
                            val tab = tabs.single {
                                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(item.title.toString()) == true
                            }
                            assertEquals(item.itemId == R.id.menu_bookshelf,tab.config.getOrNull(SemanticsProperties.Selected))
                            assertTrue("Actual tab click action",tab.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)!=null)
                        }
                    }
                    scenario.onActivity{a->
                        val source=a.findViewById<MainGlassContentLayout>(R.id.content_container)
                        val revision=checkNotNull(source.glassContentRevision)
                        assertEquals("Two actual main/search consumers",2,source.glassFallbackListenerCountForTest)
                        class SyntheticRecordFailure:RuntimeException()
                        val thrown=runCatching {
                            source.withGlassProxyRecord {
                                assertEquals(1,source.glassProxyRecordDepthForTest)
                                source.withGlassProxyRecord {
                                    assertEquals(2,source.glassProxyRecordDepthForTest)
                                    throw SyntheticRecordFailure()
                                }
                            }
                        }.exceptionOrNull()
                        assertTrue(thrown is SyntheticRecordFailure)
                        assertEquals(0,source.glassProxyRecordDepthForTest)
                        assertEquals(revision,source.glassContentRevision)
                    }
                    // Exercise real independent search renderer release and
                    // reattachment before measuring stationary optical frames.
                    scenario.onActivity{a->
                        val source=a.findViewById<MainGlassContentLayout>(R.id.content_container)
                        val search=a.findViewById<StableLiquidGlassView>(R.id.search_button_glass_view)
                        search.bind(null)
                        assertEquals("Only detached search listener released",1,source.glassFallbackListenerCountForTest)
                        search.bind(source)
                    }
                    waitFor(scenario,"actual search renderer rebind and own listener"){
                        val source=it.findViewById<MainGlassContentLayout>(R.id.content_container)
                        it.findViewById<StableLiquidGlassView>(R.id.search_button_glass_view).glassReady&&
                            source.glassFallbackListenerCountForTest==2
                    }
                    var idleRaw=0
                    var idleRevision=0L
                    var idleFallbackRefreshes=0L
                    var idleSearchFallbackRefreshes=0L
                    var armedSource: MainGlassContentLayout? = null
                    var traceSummary: String? = null
                    val sourceCopies = mutableListOf<IdleSourceCopy>()
                    var originalIdleFailure: Throwable? = null
                    try {
                        repeat(2){index->
                            SystemClock.sleep(500)
                            lateinit var copy: IdleSourceCopy
                            var assertionFailure: Throwable? = null
                            scenario.onActivity{a->
                                val h=a.findViewById<StableLiquidGlassView>(R.id.bottom_navigation_glass_view)
                                val source=a.findViewById<MainGlassContentLayout>(R.id.content_container)
                                val r=checkNotNull(a.mainChromeRawReaderForTest)
                                val revision=checkNotNull(source.glassContentRevision)
                                val diagnostic=checkNotNull(h.nativeCaptureDiagnostics)
                                checkpoint("actual idle observation $name nominalWaitMs="+(index+1)*500+
                                    " focus="+a.window.decorView.hasWindowFocus()+" raw="+h.nativeCaptureCount+
                                    " pixels="+h.nativeCapturePixels+" draws="+r.successfulDraws+
                                    " producer="+revision+" damage="+source.glassDamageEvents+
                                    " layout="+source.glassLayoutEvents+
                                    " normalFallback="+source.glassNormalDrawFallbackEvents+" diagnostics="+diagnostic)
                                if(index==0){
                                    source.beginGlassEventTraceForTest()
                                    armedSource=source
                                }else{
                                    traceSummary=source.endGlassEventTraceForTest()
                                    armedSource=null
                                }
                                copy=requestVisibleIdleSource(a)
                                // Retain exact threshold failures, but collect
                                // both actual diagnostic frames before rethrow.
                                assertionFailure=runCatching{
                                    assertEquals(revision,diagnostic.producerRevision)
                                    val searchDiagnostic=checkNotNull(a.findViewById<StableLiquidGlassView>(
                                        R.id.search_button_glass_view).nativeCaptureDiagnostics)
                                    assertTrue("At most one fallback frame per actual source event",
                                        diagnostic.unobservedRefreshes<=source.glassNormalDrawFallbackEvents)
                                    assertTrue("Independent search fallback bounded",
                                        searchDiagnostic.unobservedRefreshes<=source.glassNormalDrawFallbackEvents)
                                    if(index==0){
                                        idleRaw=h.nativeCaptureCount;idleRevision=revision
                                        idleFallbackRefreshes=diagnostic.unobservedRefreshes
                                        idleSearchFallbackRefreshes=searchDiagnostic.unobservedRefreshes
                                    }else{
                                        assertEquals("Static main fallback does not schedule frames",idleFallbackRefreshes,
                                            diagnostic.unobservedRefreshes)
                                        assertEquals("Static search fallback does not schedule frames",idleSearchFallbackRefreshes,
                                            searchDiagnostic.unobservedRefreshes)
                                        assertEquals("Stationary real Main source producer",idleRevision,revision)
                                        assertEquals("Stationary real Main must not recapture",idleRaw,h.nativeCaptureCount)
                                        assertEquals("Final genuine source frame recorded",revision,diagnostic.recordedRevision)
                                    }
                                }.exceptionOrNull()
                            }
                            sourceCopies.add(copy)
                            awaitIdleSource(copy)
                            assertionFailure?.let{throw it}
                        }
                    }catch(failure:Throwable){
                        originalIdleFailure=failure
                        throw failure
                    }finally{
                        try{
                        armedSource?.let{source->
                            scenario.onActivity{
                                traceSummary=source.endGlassEventTraceForTest()
                                armedSource=null
                            }
                        }
                        traceSummary?.let{summary->
                            // Full single aggregate is retained as an artifact;
                            // log bounded chunks to avoid Android log truncation.
                            File(out,"$name-idle-source-trace.txt").writeText(summary+"\n")
                            summary.chunked(3000).forEachIndexed{index,part->
                                checkpoint("actual idle source trace $name chunk=$index $part")
                            }
                        }
                        try{
                            sourceCopies.forEachIndexed{index,copy->
                                if(copy.status==PixelCopy.SUCCESS){
                                    File(out,"$name-idle-source-${index+1}.png").outputStream().use{
                                        assertTrue(copy.bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                                    }
                                }
                            }
                            if(sourceCopies.size==2&&sourceCopies.all{it.status==PixelCopy.SUCCESS}){
                                val (first,second)=sourceCopies
                                val delta=idleSourcePixelDelta(first,second)
                                checkpoint("actual idle visible source $name $delta")
                                File(out,"$name-idle-source-trace.txt").appendText("\nvisible source $delta\n")
                            }
                        }finally{
                            // A timed-out asynchronous copy may still own the
                            // buffer; leave it for disposable process cleanup.
                            sourceCopies.filter{it.ready.count==0L}.forEach{it.bitmap.recycle()}
                        }
                        }catch(diagnosticFailure:Throwable){
                            val original=originalIdleFailure
                            if(original!=null)original.addSuppressed(diagnosticFailure) else throw diagnosticFailure
                        }
                    }
                    var slots=emptyMap<Int,Rect>()
                    lateinit var pattern:View
                    lateinit var content:MainGlassContentLayout
                    lateinit var host:StableLiquidGlassView
                    var phase=0
                    scenario.onActivity { a ->
                        slots=tabBounds(a)
                        assertEquals(5,slots.size)
                        content=a.findViewById(R.id.content_container)
                        host=a.findViewById(R.id.bottom_navigation_glass_view)
                        val pos=IntArray(2).also(host::getLocationInWindow)
                        val cp=IntArray(2).also(content::getLocationInWindow)
                        val paint=Paint()
                        pattern=object:View(a) {
                            override fun onDraw(canvas: Canvas) {
                                val step=(14*d).roundToInt().coerceAtLeast(6)
                                for (x in 0 until width step step) {
                                    paint.color=if(((x/step)+phase)%2==0) Color.WHITE else Color.BLACK
                                    canvas.drawRect(x.toFloat(),0f,(x+step).toFloat(),height.toFloat(),paint)
                                }
                            }
                        }.apply { isClickable=false; isFocusable=false; importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                        content.addView(pattern,FrameLayout.LayoutParams(host.width,host.height).apply {
                            leftMargin=pos[0]-cp[0];topMargin=pos[1]-cp[1]
                        })
                    }
                    var raw=0;var draws=0;var producer=0L
                    SystemClock.sleep(1200)
                    var originalPatternWidth=0
                    scenario.onActivity {
                        originalPatternWidth=pattern.width
                        assertTrue(originalPatternWidth>2)
                        raw=host.nativeCaptureCount
                        producer=checkNotNull(content.glassContentRevision)
                        pattern.layoutParams=pattern.layoutParams.also{it.width=originalPatternWidth-2}
                    }
                    waitFor(scenario,"actual source child geometry change") {
                        pattern.width==originalPatternWidth-2 &&
                            checkNotNull(content.glassContentRevision)>producer && host.nativeCaptureCount>raw
                    }
                    scenario.onActivity {
                        raw=host.nativeCaptureCount
                        producer=checkNotNull(content.glassContentRevision)
                        pattern.layoutParams=pattern.layoutParams.also{it.width=originalPatternWidth}
                    }
                    waitFor(scenario,"actual restored source child geometry") {
                        pattern.width==originalPatternWidth &&
                            checkNotNull(content.glassContentRevision)>producer && host.nativeCaptureCount>raw
                    }
                    scenario.onActivity { a ->
                        raw=host.nativeCaptureCount
                        draws=checkNotNull(a.mainChromeRawReaderForTest).successfulDraws
                        producer=checkNotNull(content.glassContentRevision)
                        // Existing explicit self-invalidation must still be a
                        // genuine producer event, not confused with chrome.
                        content.invalidate()
                    }
                    waitFor(scenario,"actual source self-invalidation") { a ->
                        checkNotNull(content.glassContentRevision)>producer &&
                            host.nativeCaptureCount>raw &&
                            checkNotNull(a.mainChromeRawReaderForTest).successfulDraws>draws
                    }
                    scenario.onActivity { a ->
                        raw=host.nativeCaptureCount
                        draws=checkNotNull(a.mainChromeRawReaderForTest).successfulDraws
                        producer=checkNotNull(content.glassContentRevision)
                        phase=1
                        pattern.invalidate()
                    }
                    waitFor(scenario,"actual descendant source change") { a ->
                        checkNotNull(content.glassContentRevision)>producer &&
                            host.nativeCaptureCount>raw &&
                            checkNotNull(a.mainChromeRawReaderForTest).successfulDraws>draws
                    }
                    SystemClock.sleep(350)
                    val initial=snapshot(scenario,"$name-pattern.png")
                    var sample:Rect?=null;var count=0;var settledRevision=0L
                    scenario.onActivity { a ->
                        val r=checkNotNull(a.mainChromeRawReaderForTest)
                        val b=checkNotNull(r.lastSampleWindowBounds)
                        sample=Rect(b.left,b.top,b.right,b.bottom)
                        assertTrue(sample!!.width().toLong()*sample!!.height()<=120_000)
                        count=host.nativeCaptureCount;draws=r.successfulDraws
                        settledRevision=checkNotNull(content.glassContentRevision)
                        assertEquals("Latest real source generation recorded",settledRevision,
                            checkNotNull(host.nativeCaptureDiagnostics).recordedRevision)
                    }
                    val book=slots.getValue(R.id.menu_bookshelf)
                    val stats=slots.getValue(R.id.menu_read_record)
                    scenario.onActivity { it.setMainChromeChromaticForTest(false) }
                    scenario.onActivity{assertTrue(it.window.decorView.hasWindowFocus())}
                    var outerBoundsBefore = Rect()
                    scenario.onActivity { a ->
                        val outer = a.findViewById<MainNavigationPressLayout>(R.id.bottom_navigation_glass)
                        val xy = IntArray(2).also(outer::getLocationInWindow)
                        outerBoundsBefore = Rect(xy[0], xy[1], xy[0] + outer.width, xy[1] + outer.height)
                        assertEquals(1f, outer.visualPressScale, .001f)
                    }
                    val down=SystemClock.uptimeMillis()
                    send(down,MotionEvent.ACTION_DOWN,book.centerX(),book.centerY())
                    waitFor(scenario,"actual entire shell expands without moving hit bounds") { a ->
                        a.findViewById<MainNavigationPressLayout>(R.id.bottom_navigation_glass).visualPressScale > 1.02f
                    }
                    scenario.onActivity { a ->
                        val outer = a.findViewById<MainNavigationPressLayout>(R.id.bottom_navigation_glass)
                        val xy = IntArray(2).also(outer::getLocationInWindow)
                        assertEquals(outerBoundsBefore, Rect(xy[0], xy[1], xy[0] + outer.width, xy[1] + outer.height))
                        assertEquals(slots, tabBounds(a))
                    }
                    waitFor(scenario,"actual pressed raw draw") {
                        checkNotNull(it.mainChromeRawReaderForTest).successfulDraws>draws
                    }
                    SystemClock.sleep(500)
                    waitFor(scenario,"actual neutral press effect applied") {
                        it.mainChromeRawReaderForTest?.lastSuccessfulChromatic==false
                    }
                    val neutral=snapshot(scenario,"$name-neutral.png")
                    lateinit var fixed:Rect
                    scenario.onActivity { a ->
                        val r=checkNotNull(a.mainChromeRawReaderForTest)
                        val rb=checkNotNull(r.lastSampleWindowBounds)
                        fixed=Rect(rb.left,rb.top,rb.right,rb.bottom)
                        draws=r.successfulDraws
                        checkpoint("actual neutral producer="+content.glassContentRevision+
                            " raw="+host.nativeCaptureCount+" diagnostics="+host.nativeCaptureDiagnostics)
                        assertEquals("Lens-only press does not invalidate actual source",settledRevision,content.glassContentRevision)
                        assertEquals(count,host.nativeCaptureCount)
                        a.setMainChromeChromaticForTest(true)
                    }
                    waitFor(scenario,"fresh actual chromatic press effect applied") {
                        val r=checkNotNull(it.mainChromeRawReaderForTest)
                        r.successfulDraws>draws && r.lastSuccessfulChromatic==true
                    }
                    val pressed=snapshot(scenario,"$name-pressed.png")
                    scenario.onActivity { a ->
                        val r=checkNotNull(a.mainChromeRawReaderForTest)
                        val rb=checkNotNull(r.lastSampleWindowBounds)
                        assertEquals("Same physical pressured geometry",fixed,Rect(rb.left,rb.top,rb.right,rb.bottom))
                        assertEquals("Same actual producer generation",settledRevision,content.glassContentRevision)
                        assertEquals("Same raw source",count,host.nativeCaptureCount)
                    }
                    val optical=fringe(neutral,pressed,fixed)
                    File(out,"metrics.txt").appendText("$name sameRect=$fixed actual chromatic A/B=$optical\n")
                    assertTrue("Actual side-rim chromatic increase at fixed geometry: $optical",
                        optical.increased>=20 && optical.delta>=0.5)
                    assertTrue("Actual optical/geometry motion",cropDelta(initial,pressed,checkNotNull(sample))>0.4)
                    neutral.recycle();pressed.recycle();initial.recycle()
                    scenario.onActivity { it.setMainChromeChromaticForTest(null) }
                    for(i in 1..6) {
                        send(down,MotionEvent.ACTION_MOVE,book.centerX()+(stats.centerX()-book.centerX())*i/6,book.centerY())
                        SystemClock.sleep(18)
                    }
                    waitFor(scenario,"raw sample follows physical drag") {
                        val b=it.mainChromeRawReaderForTest?.lastSampleWindowBounds
                        b!=null && abs((b.left+b.right)/2 - stats.centerX())<30*d
                    }
                    snapshot(scenario,"$name-drag.png").recycle()
                    scenario.onActivity { a ->
                        assertEquals(R.id.menu_bookshelf, selected(a))
                        assertEquals("Drag cannot invalidate actual source",settledRevision,content.glassContentRevision)
                        assertEquals("Real static source must not recapture during lens-only gesture",count,host.nativeCaptureCount)
                    }
                    send(down,MotionEvent.ACTION_CANCEL,stats.centerX(),book.centerY())
                    waitFor(scenario,"whole shell springs back on canceled drag") { a ->
                        abs(a.findViewById<MainNavigationPressLayout>(R.id.bottom_navigation_glass).visualPressScale - 1f) < .001f
                    }
                    SystemClock.sleep(350)
                    scenario.onActivity { a -> assertEquals(R.id.menu_bookshelf,selected(a)) }
                    snapshot(scenario,"$name-cancel.png").recycle()
                    scenario.onActivity { content.removeView(pattern) }
                    waitFor(scenario,"actual source structure removal") {
                        checkNotNull(content.glassContentRevision)>settledRevision && host.nativeCaptureCount>count
                    }
                    var beforeRouteRaw=0;var beforeRouteRevision=0L;var beforePage=0
                    scenario.onActivity{
                        assertTrue(it.window.decorView.hasWindowFocus())
                        beforeRouteRaw=host.nativeCaptureCount
                        beforeRouteRevision=checkNotNull(content.glassContentRevision)
                        beforePage=it.findViewById<ViewPager>(R.id.view_pager_main).currentItem
                    }
                    val again=SystemClock.uptimeMillis()
                    send(again,MotionEvent.ACTION_DOWN,book.centerX(),book.centerY())
                    for(i in 1..6) {
                        send(again,MotionEvent.ACTION_MOVE,book.centerX()+(stats.centerX()-book.centerX())*i/6,book.centerY())
                        SystemClock.sleep(18)
                    }
                    send(again,MotionEvent.ACTION_UP,stats.centerX(),book.centerY())
                    waitFor(scenario,"single real changed route") { selected(it)==R.id.menu_read_record }
                    waitFor(scenario,"actual ViewPager route source refresh") {
                        it.findViewById<ViewPager>(R.id.view_pager_main).currentItem!=beforePage &&
                            checkNotNull(content.glassContentRevision)>beforeRouteRevision &&
                            host.nativeCaptureCount>beforeRouteRaw
                    }
                    snapshot(scenario,"$name-route.png").recycle()
                    // Actual click remains existing dispatch, no second owner.
                    val me=slots.getValue(R.id.menu_my_config)
                    scenario.onActivity{assertTrue(it.window.decorView.hasWindowFocus())}
                    val tap=SystemClock.uptimeMillis()
                    send(tap,MotionEvent.ACTION_DOWN,me.centerX(),me.centerY())
                    send(tap,MotionEvent.ACTION_UP,me.centerX(),me.centerY())
                    waitFor(scenario,"ordinary tap route") { selected(it)==R.id.menu_my_config }
                    waitFor(scenario,"whole shell springs back on tap release") { a ->
                        abs(a.findViewById<MainNavigationPressLayout>(R.id.bottom_navigation_glass).visualPressScale - 1f) < .001f
                    }
                    snapshot(scenario,"$name-profile.png").recycle()
                    UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.OFF)
                    scenario.recreate()
                    waitFor(scenario,"off removes raw consumer") {
                        it.mainChromeRawReaderForTest==null &&
                            !it.findViewById<StableLiquidGlassView>(R.id.bottom_navigation_glass_view).glassReady
                    }
                    scenario.onActivity{a->
                        assertEquals("Destroyed source has no fallback listeners",0,content.glassFallbackListenerCountForTest)
                        assertEquals("Off source has no active fallback listeners",0,
                            a.findViewById<MainGlassContentLayout>(R.id.content_container).glassFallbackListenerCountForTest)
                    }
                    snapshot(scenario,"$name-off.png").recycle()
                    File(out,"metrics.txt").appendText("$name real 5 tabs; press/drag/cancel/route/tap/off; static raw=$count PASS\n")
                    checkpoint("BEFORE activity close $name")
                }
                checkpoint("AFTER activity close $name")
                } catch (failure: AssertionError) {
                    // Retain the failure and collect the other real theme in a
                    // new session. A failed precondition never enables its
                    // later gestures and no failure is converted to a pass.
                    themeFailures.add(failure)
                    checkpoint("FAILED real theme $name")
                } finally {
                    UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.MEDIUM)
                }
            }
            if(themeFailures.isNotEmpty()) {
                val first=themeFailures.first()
                themeFailures.drop(1).forEach(first::addSuppressed)
                throw first
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key,value) -> when(value) {
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy
            LocalConfig.versionCode=oldVersion
            LocalConfig.password=if(oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach { key -> ed.remove(key) } }.commit()
            AppConfig.isEInkMode=oldEink
        }
    }

    /**
     * Ordinary body swipe gate, independent of the legacy dock color-rim gate.
     * No debug route, synthetic overlay, fake drag, selectedItem setter, or
     * hidden page capture. My and Stats are real offline pages. Actual exposed
     * pixels are compared in page-local coordinates with earlier settled My.
     */
    @Test fun ordinaryHomeBodySwipeExposesNextPageAndSettlesQuietly() {
        requireFixture()
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + UiDesignPreferences.glassSurfaceKeys +
            setOf(UiDesignPreferences.GLASS_BLUR, PreferKey.defaultHomePage,
                PreferKey.showDiscovery, PreferKey.showRss, PreferKey.showReadRecord,
                PreferKey.mergeDiscoveryRss, PreferKey.autoRefresh, PreferKey.autoCheckNewBackup,
                "autoUpdateVariant", PreferKey.bottomBarLayoutMode, PreferKey.bottomBarEffectMode,
                PreferKey.themeMode, PreferKey.floatingBottomBarHideSearch)
        val saved = prefs.all.filterKeys { it in keys }
        val localKeys = listOf("privacyPolicyOk", "appVersionCode", "password")
        val existed = localKeys.associateWith { LocalConfig.contains(it) }
        val oldPrivacy = LocalConfig.privacyPolicyOk
        val oldVersion = LocalConfig.versionCode
        val oldPassword = LocalConfig.password
        val oldEink = AppConfig.isEInkMode
        assertTrue(oldPassword.isNullOrEmpty())
        val failures = mutableListOf<AssertionError>()
        try {
            LocalConfig.privacyPolicyOk = true
            LocalConfig.versionCode = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
            LocalConfig.password = ""
            prefs.edit().putString(PreferKey.defaultHomePage, "my")
                .putString(PreferKey.themeMode, "1")
                .putBoolean(PreferKey.showDiscovery, true).putBoolean(PreferKey.showRss, true)
                .putBoolean(PreferKey.showReadRecord, true).putBoolean(PreferKey.mergeDiscoveryRss, false)
                .putBoolean(PreferKey.autoRefresh, false).putBoolean(PreferKey.autoCheckNewBackup, false)
                .putBoolean("autoUpdateVariant", false)
                .putBoolean(PreferKey.floatingBottomBarHideSearch, false).commit()
            AppConfig.isEInkMode = false
            AppConfig.bottomBarEffectMode = "glass"
            AppConfig.bottomBarLayoutMode = "floating"
            UiDesignPreferences.resetGlassSurface(app, UiGlassSurface.MAIN_NAV)
            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.MEDIUM)
            for (engine in UiDesignEngine.entries) {
                val name = "body-swipe-${engine.name.lowercase()}"
                try {
                    UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
                        glass = true, uiFontScale = 10))
                    MainSession().use { scenario ->
                        scenario.launch(Intent(app, MainActivity::class.java))
                        val snapshots = mutableListOf<Bitmap>()
                        lateinit var pager: io.legado.app.ui.widget.LockableViewPager
                        lateinit var source: MainGlassContentLayout
                        lateinit var host: StableLiquidGlassView
                        lateinit var myRoot: View
                        lateinit var statsRoot: View
                        var myIndex = -1
                        var statsIndex = -1
                        var state = ViewPager.SCROLL_STATE_IDLE
                        val selections = mutableListOf<Int>()
                        var listenerAttached = false
                        val listener = object : ViewPager.SimpleOnPageChangeListener() {
                            override fun onPageSelected(position: Int) { selections += position }
                            override fun onPageScrollStateChanged(next: Int) { state = next }
                        }
                        fun current(a: MainActivity): MainPageViewportTransaction? =
                            a.mainHomeViewportTransaction?.takeIf {
                                a.isMainHomeViewportTransactionCurrent(it) && it.coversActualVisiblePagerChildren
                            }
                        fun ready(a: MainActivity, menu: Int, root: View): Boolean =
                            current(a)?.let { t ->
                                state == ViewPager.SCROLL_STATE_IDLE && selected(a) == menu &&
                                    t.pages.size == 1 && t.pages.single().page === root &&
                                    t.pages.single().receipt.interactive &&
                                    t.pages.single().clippedPage.hasArea &&
                                    t.pages.single().axisAligned
                            } == true
                        fun screenRect(view: View): Rect {
                            val xy = IntArray(2).also(view::getLocationOnScreen)
                            return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
                        }
                        fun windowRect(view: View): Rect {
                            val xy = IntArray(2).also(view::getLocationInWindow)
                            return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
                        }
                        fun move(down: Long, from: Int, to: Int, y: Int, steps: Int = 8) {
                            for (i in 1..steps) {
                                send(down, MotionEvent.ACTION_MOVE, from + (to - from) * i / steps, y)
                                SystemClock.sleep(22)
                            }
                        }
                        fun image(label: String): Bitmap = snapshot(scenario, "$name-$label.png").also {
                            snapshots += it
                        }
                        data class Geometry(val page: Rect, val visible: Rect, val body: Rect)
                        // Rects from actual native page location and visible clipping;
                        // independently bind global receipt coordinates to window pixels.
                        fun geometry(a: MainActivity, root: View): Geometry {
                            val t = checkNotNull(current(a))
                            val entry = t.pages.single { it.page === root }
                            val sourceWindow = windowRect(source)
                            val sourceGlobal = Rect()
                            val origin = android.graphics.Point()
                            assertTrue(source.getGlobalVisibleRect(sourceGlobal, origin))
                            val ox = sourceWindow.left - origin.x
                            val oy = sourceWindow.top - origin.y
                            fun physical(r: MainPageViewportRect) =
                                Rect(r.left + ox, r.top + oy, r.right + ox, r.bottom + oy)
                            val raw = windowRect(root)
                            assertEquals("Exact page window receipt", raw, physical(entry.rawPage))
                            val clipped = physical(entry.clippedPage)
                            val actual = Rect()
                            assertTrue(root.getGlobalVisibleRect(actual))
                            actual.offset(ox, oy)
                            assertTrue(actual.intersect(physical(t.viewport)))
                            assertEquals("Actual clipped page receipt", actual, clipped)
                            assertTrue(clipped.width() > 0 && clipped.height() > 0)
                            val chrome = windowRect(a.findViewById(R.id.bottom_controls))
                            val insets = checkNotNull(a.window.decorView.rootWindowInsets)
                                .getInsets(WindowInsets.Type.systemBars())
                            val body = Rect(maxOf(sourceWindow.left, insets.left),
                                maxOf(sourceWindow.top, insets.top),
                                minOf(sourceWindow.right, a.window.decorView.width - insets.right),
                                minOf(sourceWindow.bottom, chrome.top, a.window.decorView.height - insets.bottom))
                            assertTrue(body.width() > 0 && body.height() > 0)
                            return Geometry(raw, clipped, body)
                        }
                        data class Quiet(val revision: Long, val raw: Int, val rawPixels: Long,
                            val searchRaw: Int, val mainRefresh: Long, val searchRefresh: Long)
                        fun quietReceipt(a: MainActivity): Quiet {
                            val search = a.findViewById<StableLiquidGlassView>(R.id.search_button_glass_view)
                            val revision = checkNotNull(source.glassContentRevision)
                            val mainDiagnostic = checkNotNull(host.nativeCaptureDiagnostics)
                            val searchDiagnostic = checkNotNull(search.nativeCaptureDiagnostics)
                            assertEquals(revision, mainDiagnostic.producerRevision)
                            assertEquals(revision, mainDiagnostic.recordedRevision)
                            return Quiet(revision, host.nativeCaptureCount, host.nativeCapturePixels.toLong(),
                                search.nativeCaptureCount, mainDiagnostic.unobservedRefreshes,
                                searchDiagnostic.unobservedRefreshes)
                        }
                        fun quiet(label: String, menu: Int, root: View) {
                            waitFor(scenario, "$label actual final source recording") { a ->
                                ready(a, menu, root) && host.nativeCaptureDiagnostics?.let {
                                    it.recordedRevision == source.glassContentRevision &&
                                        it.producerRevision == source.glassContentRevision
                                } == true
                            }
                            val copies = mutableListOf<IdleSourceCopy>()
                            val receipts = mutableListOf<Quiet>()
                            try {
                                repeat(2) { i ->
                                    SystemClock.sleep(500)
                                    scenario.onActivity { a ->
                                        assertTrue("Real settled root $label", ready(a, menu, root))
                                        receipts += quietReceipt(a)
                                        copies += requestVisibleIdleSource(a)
                                    }
                                    val copy = copies.last()
                                    awaitIdleSource(copy)
                                    File(out, "$name-$label-idle-${i+1}.png").outputStream().use {
                                        assertTrue(copy.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                                    }
                                }
                                assertEquals("No idle producer or recapture (including independent search)", receipts[0], receipts[1])
                                assertTrue("Real glass captured", receipts[1].raw > 0 && receipts[1].rawPixels > 0)
                                val delta = idleSourcePixelDelta(copies[0], copies[1])
                                checkpoint("$name $label quiet ${receipts[1]} $delta")
                                assertTrue("Actual stationary source pixels unchanged: $delta",
                                    copies[0].bitmap.sameAs(copies[1].bitmap))
                            } finally {
                                copies.filter { it.ready.count == 0L }.forEach { it.bitmap.recycle() }
                            }
                        }
                        try {
                            waitFor(scenario, "ordinary My and adjacent Stats actual roots") { a ->
                                val my = a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.main.my.MyFragment>()
                                    .singleOrNull { it.view != null }
                                val stats = a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.main.readrecord.ReadRecordFragment>()
                                    .singleOrNull { it.view != null }
                                my != null && stats != null && selected(a) == R.id.menu_my_config &&
                                    current(a)?.pages?.singleOrNull()?.let {
                                        it.page === my.view && it.receipt.interactive
                                    } == true && a.mainChromeRawReaderForTest?.lastSampleAvailable == true
                            }
                            lateinit var touch: Rect
                            scenario.onActivity { a ->
                                pager = a.findViewById(R.id.view_pager_main)
                                source = a.findViewById(R.id.content_container)
                                host = a.findViewById(R.id.bottom_navigation_glass_view)
                                assertTrue(pager.swipeEnabled && pager.isShown && host.isShown)
                                val my = a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.main.my.MyFragment>()
                                    .single { it.view != null }
                                val stats = a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.main.readrecord.ReadRecordFragment>()
                                    .single { it.view != null }
                                myRoot = my.requireView(); statsRoot = stats.requireView()
                                myIndex = checkNotNull(my.position); statsIndex = checkNotNull(stats.position)
                                assertEquals("Fixture adjacent actual Stats → My", statsIndex + 1, myIndex)
                                assertEquals(myIndex, pager.currentItem)
                                touch = screenRect(pager)
                                assertTrue(touch.intersect(screenRect(source)))
                                assertTrue("Positive real swipe region", touch.width() >= 240 * d && touch.height() >= 200 * d)
                                pager.addOnPageChangeListener(listener)
                                listenerAttached = true
                            }
                            quiet("my-initial", R.id.menu_my_config, myRoot)
                            lateinit var myReference: Geometry
                            scenario.onActivity { a -> myReference = geometry(a, myRoot) }
                            val myPixels = image("my-reference")
                            val y = touch.top + touch.height() / 2
                            val left = touch.left + touch.width() / 8
                            val right = touch.right - touch.width() / 8
                            // User physical rightward swipe, not programmatic pager selection.
                            val setup = SystemClock.uptimeMillis()
                            send(setup, MotionEvent.ACTION_DOWN, left, y)
                            var setupReleased = false
                            try {
                                move(setup, left, right, y)
                                send(setup, MotionEvent.ACTION_UP, right, y)
                                setupReleased = true
                            } finally {
                                if (!setupReleased) send(setup, MotionEvent.ACTION_CANCEL, right, y)
                            }
                            waitFor(scenario, "physical setup selected Stats") { a -> ready(a, R.id.menu_read_record, statsRoot) }
                            quiet("stats-reference", R.id.menu_read_record, statsRoot)
                            val statsPixels = image("stats-reference")
                            scenario.onActivity { a ->
                                assertEquals(statsIndex, pager.currentItem)
                                assertEquals(listOf(statsIndex), selections)
                                selections.clear()
                                assertTrue(ready(a, R.id.menu_read_record, statsRoot))
                            }
                            val holdX = right - touch.width() * 3 / 8
                            val reverseX = right - touch.width() / 5
                            fun held(a: MainActivity): Boolean = current(a)?.let { t ->
                                state == ViewPager.SCROLL_STATE_DRAGGING && selected(a) == R.id.menu_read_record &&
                                    pager.currentItem == statsIndex && selections.isEmpty() &&
                                    t.pages.size == 2 && t.pages.any { it.page === myRoot } &&
                                    t.pages.any { it.page === statsRoot } &&
                                    t.pages.all { it.axisAligned && it.clippedPage.hasArea && !it.receipt.interactive } &&
                                    t.pages.single { it.page === myRoot }.clippedPage.let {
                                        it.right - it.left > 32*d
                                    }
                            } == true
                            lateinit var previousGeometryCapture: Quiet
                            scenario.onActivity { a -> previousGeometryCapture = quietReceipt(a) }
                            fun heldPixels(label: String): Pair<Geometry, Bitmap> {
                                waitFor(scenario, "$label two positive leases and actual fresh source recording") { a ->
                                    held(a) && host.nativeCaptureDiagnostics?.let {
                                        it.recordedRevision == source.glassContentRevision &&
                                            it.producerRevision == source.glassContentRevision &&
                                            checkNotNull(source.glassContentRevision) > previousGeometryCapture.revision &&
                                            host.nativeCaptureCount > previousGeometryCapture.raw
                                    } == true
                                }
                                // A finite stationary finger hold after the legitimate
                                // geometry damage; no need to re-record hidden pages.
                                SystemClock.sleep(350)
                                lateinit var before: Geometry
                                lateinit var receipt: Quiet
                                scenario.onActivity { a ->
                                    before = geometry(a, myRoot)
                                    receipt = quietReceipt(a)
                                }
                                val bmp = image(label)
                                SystemClock.sleep(350)
                                scenario.onActivity { a ->
                                    assertTrue("Still held, no selected route or interaction leak", held(a))
                                    assertEquals("Same held physical geometry across PixelCopy", before, geometry(a, myRoot))
                                    assertEquals("No idle capture during stationary physical hold", receipt, quietReceipt(a))
                                    previousGeometryCapture = receipt
                                }
                                checkpoint("$name $label actual held source receipt $receipt")
                                return before to bmp
                            }
                            // Geometry-defined interior, never posthoc changed-pixel bounds.
                            // Positive reference features must differ from the old Stats
                            // pixel and match the same local My feature in the exposed strip.
                            fun verifyExposure(label: String, geometry: Geometry, actual: Bitmap) {
                                val roi = Rect(geometry.visible)
                                assertTrue(roi.intersect(geometry.body))
                                roi.inset((8*d).roundToInt(), (8*d).roundToInt())
                                roi.top = maxOf(roi.top, geometry.page.top + (96*d).roundToInt())
                                val dx = myReference.page.left - geometry.page.left
                                val dy = myReference.page.top - geometry.page.top
                                val translatedReference = Rect(myReference.body).apply { offset(-dx, -dy) }
                                assertTrue(roi.intersect(translatedReference))
                                assertTrue(roi.width() > 4 && roi.height() > 4)
                                assertTrue(roi.left >= 0 && roi.top >= 0 && roi.right < actual.width && roi.bottom <= actual.height)
                                assertEquals(statsPixels.width, actual.width)
                                assertEquals(statsPixels.height, actual.height)
                                fun delta(a: Int, b: Int) = maxOf(abs(Color.red(a)-Color.red(b)),
                                    abs(Color.green(a)-Color.green(b)), abs(Color.blue(a)-Color.blue(b)))
                                var distinct = 0
                                var matched = 0
                                for (yy in roi.top until roi.bottom step 2) for (xx in roi.left until roi.right - 2 step 2) {
                                    val rx = xx + dx; val ry = yy + dy
                                    if (rx < 0 || rx+2 >= myPixels.width || ry !in 0 until myPixels.height) continue
                                    val target = myPixels.getPixel(rx, ry)
                                    val neighbor = myPixels.getPixel(rx+2, ry)
                                    val old = statsPixels.getPixel(xx, yy)
                                    if (delta(target, neighbor) < 24 || delta(target, old) < 24) continue
                                    distinct++
                                    val shown = actual.getPixel(xx, yy)
                                    if (delta(target, shown) <= 12 && delta(old, shown) >= 12) matched++
                                }
                                checkpoint("$name $label actual My local feature receipt roi=$roi shift=$dx,$dy distinct=$distinct matched=$matched")
                                assertTrue("Informative actual local My edges vs prior Stats, not a flat background", distinct >= 100)
                                assertTrue("Most independently identified visible My features match the real exposed page ($matched/$distinct)",
                                    matched.toLong()*100 >= distinct.toLong()*65)
                            }
                            val down = SystemClock.uptimeMillis()
                            send(down, MotionEvent.ACTION_DOWN, right, y)
                            try {
                                move(down, right, holdX, y)
                                val (first, firstPixels) = heldPixels("partial")
                                verifyExposure("partial", first, firstPixels)
                                move(down, holdX, reverseX, y)
                                val (reverse, reversePixels) = heldPixels("reversed")
                                assertTrue("Actual exposed next width decreases during reverse",
                                    reverse.visible.width() < first.visible.width())
                                verifyExposure("reversed", reverse, reversePixels)
                            } finally {
                                send(down, MotionEvent.ACTION_CANCEL, reverseX, y)
                            }
                            waitFor(scenario, "real canceled swipe returns Stats") { a -> ready(a, R.id.menu_read_record, statsRoot) }
                            scenario.onActivity {
                                assertEquals(statsIndex, pager.currentItem)
                                assertTrue("No route commit during reverse/cancel", selections.isEmpty())
                            }
                            quiet("cancel", R.id.menu_read_record, statsRoot)
                            lateinit var cancelBody: Rect
                            scenario.onActivity { a -> cancelBody = geometry(a, statsRoot).body }
                            val canceledPixels = image("cancel")
                            assertEquals("Actual canceled Stats body restored", 0.0,
                                cropDelta(statsPixels, canceledPixels, cancelBody), 0.0)
                            val commit = SystemClock.uptimeMillis()
                            send(commit, MotionEvent.ACTION_DOWN, right, y)
                            var released = false
                            try {
                                move(commit, right, left, y)
                                send(commit, MotionEvent.ACTION_UP, left, y)
                                released = true
                            } finally {
                                if (!released) send(commit, MotionEvent.ACTION_CANCEL, left, y)
                            }
                            waitFor(scenario, "real full body swipe commits My") { a -> ready(a, R.id.menu_my_config, myRoot) }
                            scenario.onActivity {
                                assertEquals(myIndex, pager.currentItem)
                                assertEquals("Exactly one genuine pager route selection", listOf(myIndex), selections)
                            }
                            quiet("commit", R.id.menu_my_config, myRoot)
                            lateinit var committed: Geometry
                            scenario.onActivity { a -> committed = geometry(a, myRoot) }
                            assertEquals("Same settled My geometry as reference", myReference, committed)
                            val committedPixels = image("commit")
                            assertEquals("Actual committed My body restored", 0.0,
                                cropDelta(myPixels, committedPixels, committed.body), 0.0)
                        } finally {
                            if (listenerAttached) scenario.onActivity { pager.removeOnPageChangeListener(listener) }
                            snapshots.forEach { it.recycle() }
                        }
                    }
                } catch (failure: AssertionError) {
                    failures += failure
                    checkpoint("$name FAILED")
                }
            }
            if (failures.isNotEmpty()) {
                val first = failures.first()
                failures.drop(1).forEach(first::addSuppressed)
                throw first
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk = oldPrivacy
            LocalConfig.versionCode = oldVersion
            LocalConfig.password = oldPassword
            LocalConfig.edit().also { ed -> existed.filterValues { !it }.keys.forEach { ed.remove(it) } }.commit()
            AppConfig.isEInkMode = oldEink
        }
    }

    /** Actual native shell remains opaque and owns no artwork/accessibility.
     * Real pointer navigation uses the exact existing pager/Menu route IDs. */
    @Test fun actualEInkBottomArtworkStandardAndFloating() {
        requireFixture()
        val prefs=app.defaultSharedPreferences
        val keys=setOf(PreferKey.themeMode,PreferKey.defaultHomePage,PreferKey.mainLayoutPreset,
            PreferKey.defaultTopBarStyle,PreferKey.navigationBarPackageDay,PreferKey.navigationBarPackageNight,
            PreferKey.topBarPackageDay,PreferKey.topBarPackageNight,PreferKey.defaultTopBarShowSearch,
            PreferKey.bottomBarLayoutMode,PreferKey.bottomBarSidebarGravity,PreferKey.bottomBarEffectMode,
            PreferKey.floatingBottomBarHideSearch,PreferKey.liquidGlassLevel,PreferKey.frostedGlassLevel,
            PreferKey.showDiscovery,PreferKey.showRss,PreferKey.showReadRecord,PreferKey.mergeDiscoveryRss,
            PreferKey.autoRefresh,PreferKey.autoCheckNewBackup,"autoUpdateVariant")
        val saved=prefs.all.filterKeys { it in keys }
        val oldEink=AppConfig.isEInkMode
        val oldPrivacy=LocalConfig.privacyPolicyOk
        val oldVersion=LocalConfig.versionCode
        val oldPassword=LocalConfig.password
        val localKeys=listOf("privacyPolicyOk","appVersionCode","password")
        val existed=localKeys.associateWith { LocalConfig.contains(it) }
        assertTrue(oldPassword.isNullOrEmpty())
        try {
            LocalConfig.privacyPolicyOk=true
            LocalConfig.versionCode=app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password=""
            prefs.edit().putString(PreferKey.themeMode,"3").putString(PreferKey.defaultHomePage,"bookshelf")
                .putBoolean(PreferKey.showDiscovery,true).putBoolean(PreferKey.showRss,true)
                .putBoolean(PreferKey.showReadRecord,true).putBoolean(PreferKey.mergeDiscoveryRss,false)
                .putBoolean(PreferKey.autoRefresh,false).putBoolean(PreferKey.autoCheckNewBackup,false)
                .putBoolean("autoUpdateVariant",false).commit()
            AppConfig.isEInkMode=true
            for (preset in listOf(MainLayoutPresetConfig.PRESET_DEFAULT,MainLayoutPresetConfig.PRESET_REGULAR)) {
                MainLayoutPresetConfig.apply(app,preset,notify=false)
                MainSession().use { scenario ->
                    scenario.launch(Intent(app,MainActivity::class.java).putExtra("targetPage","bookshelf"))
                    waitFor(scenario,"EInk Compose dock $preset") {
                        it.findViewById<View>(R.id.main_native_chrome).isShown &&
                            selected(it)==R.id.menu_bookshelf &&
                            !it.findViewById<View>(R.id.bottom_navigation_glass_view).isShown
                    }
                    lateinit var target:Rect
                    scenario.onActivity { a ->
                        val menuView=a.findViewById<NavigationBarView>(R.id.bottom_navigation_view)
                        assertEquals(View.INVISIBLE,menuView.visibility)
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,menuView.importantForAccessibility)
                        val chrome=a.findViewById<View>(R.id.main_native_chrome)
                        val owner=checkNotNull(root(chrome))
                        val nodes=owner.semanticsOwner.getAllSemanticsNodes(true).filter {
                            it.config.getOrNull(SemanticsProperties.Selected)!=null
                        }
                        val visible=(0 until menuView.menu.size()).map { menuView.menu.getItem(it) }.filter { it.isVisible }
                        assertEquals(visible.size,nodes.size)
                        visible.forEach { item -> assertTrue(item.icon==null) }
                        assertEquals(1,nodes.count { it.config.getOrNull(SemanticsProperties.Selected)==true })
                        val first=nodes.first().boundsInRoot.width
                        nodes.forEach { node ->
                            assertEquals(first,node.boundsInRoot.width,2f)
                            assertTrue(node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
                            assertTrue(node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)!=null)
                        }
                        val my=menuView.menu.findItem(R.id.menu_my_config)
                        val node=nodes.single {
                            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(my.title.toString())==true
                        }
                        val rect=node.boundsInRoot
                        val origin=IntArray(2).also(owner.view::getLocationOnScreen)
                        target=Rect((origin[0]+rect.left).roundToInt(),(origin[1]+rect.top).roundToInt(),
                            (origin[0]+rect.right).roundToInt(),(origin[1]+rect.bottom).roundToInt())
                        assertFalse(a.findViewById<View>(R.id.bottom_navigation_indicator_container).isShown)
                        assertTrue(a.mainChromeRawReaderForTest==null)
                    }
                    snapshot(scenario,"eink-$preset-before.png").recycle()
                    val down=SystemClock.uptimeMillis()
                    send(down,MotionEvent.ACTION_DOWN,target.centerX(),target.centerY())
                    send(down,MotionEvent.ACTION_UP,target.centerX(),target.centerY())
                    waitFor(scenario,"EInk exact My route $preset") { selected(it)==R.id.menu_my_config }
                    snapshot(scenario,"eink-$preset-selected.png").recycle()
                }
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key,value) -> when(value) {
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk=oldPrivacy
            LocalConfig.versionCode=oldVersion
            LocalConfig.password=oldPassword
            LocalConfig.edit().also { ed -> existed.filterValues { !it }.keys.forEach { ed.remove(it) } }.commit()
            AppConfig.isEInkMode=oldEink
        }
    }

    /** The real Me -> About row now enters the same MainActivity's Nav3 child.
     * This checks actual UI ownership and cancellation, not physical system
     * preview pixels (those still require the separate gesture fixture). */
    @Test fun actualHomeAboutNav3EntryModalCancelAndRestore() {
        requireFixture()
        assertEquals("Use only the isolated fresh offline fixture", "true",
            InstrumentationRegistry.getArguments().getString("legadoPredictiveSystemFixture"))
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup, "autoUpdateVariant", PreferKey.themeMode,
            PreferKey.defaultHomePage, PreferKey.bottomBarLayoutMode)
        val saved = prefs.all.filterKeys { it in keys }
        val savedLocal = mapOf("privacyPolicyOk" to LocalConfig.contains("privacyPolicyOk"),
            "appVersionCode" to LocalConfig.contains("appVersionCode"), "password" to LocalConfig.contains("password"))
        val oldPrivacy = LocalConfig.privacyPolicyOk
        val oldVersion = LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent = LocalConfig.password != null
        val oldEink = AppConfig.isEInkMode
        fun actualAbout(a: MainActivity) =
            a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.about.AboutFragment>().singleOrNull()
        fun tapLabel(view: View, label: String): Rect? {
            val owner = root(view) ?: return null
            val nodes = owner.semanticsOwner.getAllSemanticsNodes(false)
            val hit = nodes.filter {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
            }.mapNotNull { node ->
                generateSequence(node) { it.parent }.firstOrNull {
                    it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.action != null
                }
            }.distinctBy { it.id }.singleOrNull() ?: return null
            val b = hit.boundsInRoot
            val pos = IntArray(2).also(owner.view::getLocationOnScreen)
            val rect = Rect((pos[0]+b.left).roundToInt(), (pos[1]+b.top).roundToInt(),
                (pos[0]+b.right).roundToInt(), (pos[1]+b.bottom).roundToInt())
            return rect.takeIf { !it.isEmpty && owner.view.isShown }
        }
        fun tap(rect: Rect) {
            val down = SystemClock.uptimeMillis()
            send(down, MotionEvent.ACTION_DOWN, rect.centerX(), rect.centerY())
            send(down, MotionEvent.ACTION_UP, rect.centerX(), rect.centerY())
        }
        try {
            LocalConfig.privacyPolicyOk = true
            LocalConfig.versionCode = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
            LocalConfig.password = ""
            prefs.edit().putString(PreferKey.themeMode, "1")
                .putString(PreferKey.defaultHomePage, "my")
                .putBoolean(PreferKey.autoRefresh, false)
                .putBoolean(PreferKey.autoCheckNewBackup, false)
                .putBoolean("autoUpdateVariant", false).commit()
            AppConfig.isEInkMode = false
            AppConfig.bottomBarLayoutMode = "floating"
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(
                engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = false))
            MainSession().use { scenario ->
                scenario.launch(Intent(app, MainActivity::class.java))
                waitFor(scenario, "actual Me parent restored") { selected(it) == R.id.menu_my_config }
                val aboutLabel = app.getString(R.string.about)
                // Search the real Me screen to bring the actual action into view.
                scenario.onActivity { a ->
                    val owner = checkNotNull(root(a.findViewById(R.id.settings_overview_content_compose)))
                    val action = owner.semanticsOwner.getAllSemanticsNodes(false).mapNotNull {
                        it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText)?.action
                    }.single()
                    assertTrue(action(androidx.compose.ui.text.AnnotatedString(aboutLabel)))
                }
                var entry: Rect? = null
                waitFor(scenario, "actual About row") { a ->
                    entry = tapLabel(a.findViewById(R.id.settings_overview_content_compose), aboutLabel)
                    entry != null
                }
                val parent = arrayOfNulls<MainActivity>(1)
                scenario.onActivity { parent[0] = it }
                tap(checkNotNull(entry))
                waitFor(scenario, "real Nav3 About child attached to Main") { a ->
                    a === parent[0] && a.findViewById<MainHomeChildNavigation>(R.id.main_home_child_navigation)
                        .isAboutOpen && actualAbout(a)?.view?.isShown == true
                }
                var originalChild: io.legado.app.ui.about.AboutFragment? = null
                scenario.onActivity { a ->
                    originalChild = actualAbout(a)
                    assertNotNull(originalChild)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                        a.findViewById<View>(R.id.content_container).importantForAccessibility)
                    // Dispatcher cancellation, not an assertion about physical compositor pixels.
                    val dispatcher = a.onBackPressedDispatcher
                    val edge = androidx.activity.BackEventCompat.EDGE_LEFT
                    dispatcher.dispatchOnBackStarted(androidx.activity.BackEventCompat(0f, 300f, 0f, edge))
                    dispatcher.dispatchOnBackProgressed(androidx.activity.BackEventCompat(120f, 300f, .45f, edge))
                    dispatcher.dispatchOnBackCancelled()
                }
                waitFor(scenario, "cancel keeps exact actual About child") { a ->
                    a === parent[0] && actualAbout(a) === originalChild &&
                        a.findViewById<MainHomeChildNavigation>(R.id.main_home_child_navigation).isAboutOpen
                }
                var logEntry: Rect? = null
                waitFor(scenario, "real local update log action") { a ->
                    val child = actualAbout(a)?.view ?: return@waitFor false
                    logEntry = tapLabel(child, app.getString(R.string.update_log))
                    logEntry != null
                }
                tap(checkNotNull(logEntry))
                waitFor(scenario, "About owns local dialog") { a ->
                    actualAbout(a)?.childFragmentManager?.fragments?.any {
                        (it as? androidx.fragment.app.DialogFragment)?.dialog?.isShowing == true
                    } == true
                }
                inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                waitFor(scenario, "modal Back does not pop About") { a ->
                    a.findViewById<MainHomeChildNavigation>(R.id.main_home_child_navigation).isAboutOpen &&
                        actualAbout(a)?.childFragmentManager?.fragments?.none {
                            (it as? androidx.fragment.app.DialogFragment)?.dialog?.isShowing == true
                        } == true
                }
                scenario.recreate()
                waitFor(scenario, "same logical parent and one restored route") { a ->
                    a !== parent[0] && selected(a) == R.id.menu_my_config &&
                        a.findViewById<MainHomeChildNavigation>(R.id.main_home_child_navigation).isAboutOpen &&
                        actualAbout(a)?.view?.isShown == true
                }
                inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                waitFor(scenario, "one Back removes child and restores parent") { a ->
                    selected(a) == R.id.menu_my_config &&
                        !a.findViewById<MainHomeChildNavigation>(R.id.main_home_child_navigation).isBlocking &&
                        actualAbout(a) == null &&
                        a.findViewById<View>(R.id.content_container).importantForAccessibility !=
                            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk = oldPrivacy
            LocalConfig.versionCode = oldVersion
            LocalConfig.password = if (oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach { key -> ed.remove(key) } }.commit()
            AppConfig.isEInkMode = oldEink
        }
    }

    /**
     * Gate for native AndroidView producer interop in the actual route-owned
     * home shell. Synthetic native field only; not a real-top-control migration
     * or production activation. Explicit offline disposable package required.
     */
    @Test fun commonHomeNativeProducerPixelSignal() {
        requireFixture()
        assertEquals("true", InstrumentationRegistry.getArguments().getString("legadoCommonHomeMaterialFixture"))
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.autoRefresh,
            PreferKey.autoCheckNewBackup, "autoUpdateVariant", PreferKey.themeMode,
            PreferKey.defaultHomePage, PreferKey.bottomBarLayoutMode, PreferKey.bottomBarEffectMode)
        val saved = prefs.all.filterKeys { it in keys }
        val savedLocal = listOf("privacyPolicyOk", "appVersionCode", "password").associateWith { LocalConfig.contains(it) }
        val oldPrivacy = LocalConfig.privacyPolicyOk
        val oldVersion = LocalConfig.versionCode
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val oldPasswordPresent = LocalConfig.password != null
        val oldEink = AppConfig.isEInkMode
        val live = io.legado.app.lib.theme.UiGlassSurfaceSettings(UiGlassBlurStrength.LOW, 35)
        val off = live.copy(strength = UiGlassBlurStrength.OFF, opacityPercent = 100)
        val bothSlots = setOf(HomeMaterialSlot.TOP, HomeMaterialSlot.DOCK)
        fun ready(a: MainActivity, expected: Set<HomeMaterialSlot>) =
            a.mainHomeMaterialHandlesForTest.keys == expected &&
                a.mainHomeMaterialHandlesForTest.values.all { it.captureCount > 0 && it.renderedThisPass &&
                    it.consumerCoordinates?.isAttached == true && it.sourceCoordinates?.isAttached == true &&
                    it.hasFreshRecordedSource() }
        fun regions(a: MainActivity): Map<HomeMaterialSlot, Rect> =
            a.mainHomeMaterialHandlesForTest.mapValues { (_, handle) ->
                val c = checkNotNull(handle.consumerCoordinates)
                val p = c.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                Rect(p.x.roundToInt(), p.y.roundToInt(), (p.x+c.size.width).roundToInt(),
                    (p.y+c.size.height).roundToInt())
            }
        fun diagnostics(a: MainActivity): String =
            "producerDamage=${a.mainHomeSourceDamageForTest} slots=" +
                a.mainHomeMaterialHandlesForTest.entries.joinToString { (slot, h) ->
                    "$slot(id=${System.identityHashCode(h)} count=${h.captureCount} " +
                        "rendered=${h.renderedThisPass} sourceAttached=${h.sourceCoordinates?.isAttached} " +
                        "consumerAttached=${h.consumerCoordinates?.isAttached} budget=${h.capturePixelBudget} " +
                        "state=${h.captureStateForTest()})"
                }
        fun waitHome(scenario: MainSession, label: String, evidenceName: String,
            condition: (MainActivity) -> Boolean) {
            try {
                waitFor(scenario, label, condition)
            } catch (failure: Throwable) {
                // Preserve real last state and native frame BEFORE MainSession
                // tears down. Evidence collection must not hide the failure.
                runCatching { scenario.onActivity { checkpoint("FAILURE $label ${diagnostics(it)}") } }
                runCatching { snapshot(scenario, "native-common-home-failure-$evidenceName.png").recycle() }
                    .onFailure { checkpoint("failure screenshot unavailable: ${it.javaClass.simpleName}") }
                throw failure
            }
        }
        fun sample(b: Bitmap, x: Int, y: Int): Float {
            val radius = (2*d).roundToInt().coerceAtLeast(2)
            assertTrue(x-radius >= 0 && y-radius >= 0 && x+radius < b.width && y+radius < b.height)
            var sum = 0L
            var count = 0
            for (yy in y-radius..y+radius) for (xx in x-radius..x+radius) {
                val pixel = b.getPixel(xx, yy)
                sum += Color.red(pixel)-Color.blue(pixel)
                count++
            }
            return sum.toFloat()/count
        }
        try {
            LocalConfig.privacyPolicyOk = true
            LocalConfig.versionCode = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
            LocalConfig.password = ""
            prefs.edit().putString(PreferKey.themeMode, "1").putString(PreferKey.defaultHomePage, "my")
                .putBoolean(PreferKey.autoRefresh, false).putBoolean(PreferKey.autoCheckNewBackup, false)
                .putBoolean("autoUpdateVariant", false).putString(PreferKey.bottomBarEffectMode, "glass").commit()
            AppConfig.isEInkMode = false
            AppConfig.bottomBarLayoutMode = "floating"
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(
                engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = true))
            MainSession().use { scenario ->
                scenario.launch(Intent(app, MainActivity::class.java)
                    .putExtra("legado_test_common_home_material", true)
                    .putExtra("legado_test_common_home_native_fixture", true))
                waitHome(scenario, "both real bounded consumers and actual native body", "initial") { a ->
                    ready(a, bothSlots) && a.findViewById<View>(R.id.content_container)?.isShown == true
                }
                var top = Rect()
                var dock = Rect()
                scenario.onActivity { a ->
                    val materialHost = a.findViewById<View>(R.id.main_home_material_host)
                    assertTrue(materialHost.isShown)
                    assertEquals(View.GONE, a.findViewById<View>(R.id.bottom_controls).visibility)
                    assertTrue(a.mainChromeRawReaderForTest==null)
                    var p: android.view.ViewParent? = a.findViewById<View>(R.id.content_container).parent
                    while (p != null && p !== materialHost) p = p.parent
                    assertSame("Real pager producer mounted in the same route composition", materialHost, p)
                    val bounds = regions(a)
                    top = bounds.getValue(HomeMaterialSlot.TOP); dock = bounds.getValue(HomeMaterialSlot.DOCK)
                    assertTrue(top.bottom < dock.top)
                }
                // Points are safely inside actual aperture geometry, not the
                // gap/touch target or uncovered body. Top label is far left.
                fun topSignal(b: Bitmap) = sample(b, top.left + top.width()*3/4, top.centerY())
                fun dockSignal(b: Bitmap) = sample(b, dock.centerX(), dock.top+(8*d).roundToInt())
                fun bodySignal(b: Bitmap) = sample(b, dock.centerX(), (top.bottom+dock.top)/2)
                fun pair(name: String, topProfile: io.legado.app.lib.theme.UiGlassSurfaceSettings,
                    dockProfile: io.legado.app.lib.theme.UiGlassSurfaceSettings,
                    expected: Set<HomeMaterialSlot>): Triple<Float,Float,Float> {
                    val previous = scenario.run {
                        var slots = emptyMap<HomeMaterialSlot, io.legado.app.ui.widget.compose.LegadoBackdrop>()
                        onActivity { a ->
                            slots = a.mainHomeMaterialHandlesForTest.toMap()
                            checkpoint("$name before profile change expected=$expected ${diagnostics(a)}")
                            a.setMainHomeFixtureProfilesForTest(topProfile, dockProfile)
                        }
                        slots
                    }
                    // Count alone admits a stale dock when switching {dock} ->
                    // {top}. Require the exact new slot set and retain surviving
                    // handles, so a retired handle's counter cannot be compared
                    // with a newly admitted slot's capture generation.
                    waitHome(scenario, "$name material configuration", "$name-config") { a ->
                        ready(a, expected) && previous.keys.intersect(expected).all { slot ->
                            a.mainHomeMaterialHandlesForTest[slot] === previous[slot]
                        }
                    }
                    scenario.onActivity { checkpoint("$name after profile change ${diagnostics(it)}") }
                    fun field(color: Int, suffix: String): Triple<Float,Float,Float> {
                        var oldRevision = 0
                        var oldSlots = emptyMap<HomeMaterialSlot,
                            Pair<io.legado.app.ui.widget.compose.LegadoBackdrop, Int>>()
                        scenario.onActivity { a ->
                            assertTrue("Expected slots ready before native field change", ready(a, expected))
                            oldRevision = a.mainHomeSourceDamageForTest
                            oldSlots = a.mainHomeMaterialHandlesForTest.mapValues { (_, h) -> h to h.captureCount }
                            checkpoint("$name $suffix before native change ${diagnostics(a)}")
                            a.setMainHomeFixtureColorForTest(color)
                        }
                        waitHome(scenario, "$name $suffix actual native damage and rerecord", "$name-$suffix") { a ->
                            a.mainHomeSourceDamageForTest > oldRevision && ready(a, expected) &&
                                expected.all { slot ->
                                    val (oldHandle, oldCount) = oldSlots.getValue(slot)
                                    val now = a.mainHomeMaterialHandlesForTest.getValue(slot)
                                    now === oldHandle && now.captureCount > oldCount
                                }
                        }
                        scenario.onActivity { checkpoint("$name $suffix after native rerecord ${diagnostics(it)}") }
                        return snapshot(scenario, "native-common-home-$name-$suffix.png").let { bmp ->
                            try {
                                Triple(bodySignal(bmp), topSignal(bmp), dockSignal(bmp))
                            } finally { bmp.recycle() }
                        }
                    }
                    // Start actual source already red. First change to blue to
                    // make native invalidation mandatory on every pair.
                    val blue = field(Color.BLUE, "blue")
                    val red = field(Color.RED, "red")
                    assertTrue("Uncovered native source must be actually blue: $blue", blue.first < -220f)
                    assertTrue("Uncovered native source must be actually red: $red", red.first > 220f)
                    val diff = Triple(red.first-blue.first, red.second-blue.second, red.third-blue.third)
                    checkpoint("$name RGB dominance delta body/top/dock=$diff red=$red blue=$blue")
                    // A visible raw hole/transparent aperture is NOT a glass pass.
                    if (topProfile.strength != UiGlassBlurStrength.OFF) assertTrue(
                        "Top materially tints actual native signal", diff.second in 15f..480f)
                    if (dockProfile.strength != UiGlassBlurStrength.OFF) assertTrue(
                        "Dock materially tints actual native signal", diff.third in 15f..480f)
                    return diff
                }
                val both = pair("both", live, live, bothSlots)
                assertTrue(both.second > 15f && both.third > 15f)
                val topOff = pair("top-off", off, live, setOf(HomeMaterialSlot.DOCK))
                assertTrue("Top OFF changes no pixels with native field", abs(topOff.second) < 5f)
                assertTrue("Dock still tracks actual field independently", topOff.third > 15f)
                val dockOff = pair("dock-off", live, off, setOf(HomeMaterialSlot.TOP))
                assertTrue("Top still tracks actual field independently", dockOff.second > 15f)
                assertTrue("Dock OFF changes no pixels with native field", abs(dockOff.third) < 5f)
            }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    else -> Unit
                } }
            }.commit()
            LocalConfig.privacyPolicyOk = oldPrivacy
            LocalConfig.versionCode = oldVersion
            LocalConfig.password = if (oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach { key -> ed.remove(key) } }.commit()
            AppConfig.isEInkMode = oldEink
        }
    }
}
