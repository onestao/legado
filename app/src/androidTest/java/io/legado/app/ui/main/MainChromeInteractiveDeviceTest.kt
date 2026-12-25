package io.legado.app.ui.main

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.navigation.NavigationBarView
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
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

    private fun waitFor(scenario: ActivityScenario<MainActivity>, name: String,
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

    private fun snapshot(scenario: ActivityScenario<MainActivity>, name: String): Bitmap {
        checkpoint("BEGIN snapshot $name")
        lateinit var window: Window
        var w=0; var h=0
        scenario.onActivity {
            window=it.window
            assertTrue(window.decorView.isHardwareAccelerated)
            w=window.decorView.width; h=window.decorView.height
        }
        checkpoint("BEFORE idle $name geometry=${w}x$h")
        inst.waitForIdleSync()
        checkpoint("AFTER idle $name")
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

    private fun send(down: Long, action: Int, x: Int, y: Int) {
        val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
        checkpoint("BEFORE physical pointer action=$action")
        try { inst.sendPointerSync(event) } finally { event.recycle() }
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

    @Test fun productionMainChromeUsesRealCacheAndSingleRoute() {
        requireFixture()
        checkpoint("fixture verified")
        val prefs=app.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+setOf(UiDesignPreferences.GLASS_BLUR,PreferKey.showDiscovery,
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
            UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.MEDIUM)
            for (engine in UiDesignEngine.entries) {
                val name=engine.name.lowercase()
                UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=engine,glass=true,uiFontScale=10))
                checkpoint("BEFORE launch $name")
                ActivityScenario.launch<MainActivity>(Intent(app,MainActivity::class.java)
                    .putExtra("targetPage","bookshelf")).use { scenario ->
                    checkpoint("AFTER launch $name")
                    waitFor(scenario,"initial real optical cache") {
                        selected(it)==R.id.menu_bookshelf && it.mainChromeRawReaderForTest?.let { r ->
                            r.successfulDraws>0 && r.lastSampleAvailable }==true
                    }
                    snapshot(scenario,"$name-product.png").recycle()
                    var slots=emptyMap<Int,Rect>()
                    lateinit var pattern:View
                    lateinit var content:FrameLayout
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
                    var raw=0;var draws=0
                    SystemClock.sleep(1200)
                    scenario.onActivity { a ->
                        raw=host.nativeCaptureCount
                        draws=checkNotNull(a.mainChromeRawReaderForTest).successfulDraws
                    }
                    phase=1
                    scenario.onActivity { pattern.invalidate() }
                    waitFor(scenario,"actual source change") { a ->
                        host.nativeCaptureCount>raw && checkNotNull(a.mainChromeRawReaderForTest).successfulDraws>draws
                    }
                    SystemClock.sleep(350)
                    val initial=snapshot(scenario,"$name-pattern.png")
                    var sample:Rect?=null;var count=0
                    scenario.onActivity { a ->
                        val r=checkNotNull(a.mainChromeRawReaderForTest)
                        val b=checkNotNull(r.lastSampleWindowBounds)
                        sample=Rect(b.left,b.top,b.right,b.bottom)
                        assertTrue(sample!!.width().toLong()*sample!!.height()<=120_000)
                        count=host.nativeCaptureCount;draws=r.successfulDraws
                    }
                    val book=slots.getValue(R.id.menu_bookshelf)
                    val stats=slots.getValue(R.id.menu_read_record)
                    scenario.onActivity { it.setMainChromeChromaticForTest(false) }
                    val down=SystemClock.uptimeMillis()
                    send(down,MotionEvent.ACTION_DOWN,book.centerX(),book.centerY())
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
                        assertEquals("Real static source must not recapture during lens-only gesture",count,host.nativeCaptureCount)
                    }
                    send(down,MotionEvent.ACTION_CANCEL,stats.centerX(),book.centerY())
                    SystemClock.sleep(350)
                    scenario.onActivity { a -> assertEquals(R.id.menu_bookshelf,selected(a)) }
                    snapshot(scenario,"$name-cancel.png").recycle()
                    scenario.onActivity { content.removeView(pattern) }
                    val again=SystemClock.uptimeMillis()
                    send(again,MotionEvent.ACTION_DOWN,book.centerX(),book.centerY())
                    for(i in 1..6) {
                        send(again,MotionEvent.ACTION_MOVE,book.centerX()+(stats.centerX()-book.centerX())*i/6,book.centerY())
                        SystemClock.sleep(18)
                    }
                    send(again,MotionEvent.ACTION_UP,stats.centerX(),book.centerY())
                    waitFor(scenario,"single real changed route") { selected(it)==R.id.menu_read_record }
                    snapshot(scenario,"$name-route.png").recycle()
                    // Actual click remains existing dispatch, no second owner.
                    val me=slots.getValue(R.id.menu_my_config)
                    val tap=SystemClock.uptimeMillis()
                    send(tap,MotionEvent.ACTION_DOWN,me.centerX(),me.centerY())
                    send(tap,MotionEvent.ACTION_UP,me.centerX(),me.centerY())
                    waitFor(scenario,"ordinary tap route") { selected(it)==R.id.menu_my_config }
                    snapshot(scenario,"$name-profile.png").recycle()
                    UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.OFF)
                    scenario.recreate()
                    waitFor(scenario,"off removes raw consumer") {
                        it.mainChromeRawReaderForTest==null &&
                            !it.findViewById<StableLiquidGlassView>(R.id.bottom_navigation_glass_view).glassReady
                    }
                    snapshot(scenario,"$name-off.png").recycle()
                    File(out,"metrics.txt").appendText("$name real 5 tabs; press/drag/cancel/route/tap/off; static raw=$count PASS\n")
                    checkpoint("BEFORE activity close $name")
                }
                checkpoint("AFTER activity close $name")
                UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.MEDIUM)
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
}
