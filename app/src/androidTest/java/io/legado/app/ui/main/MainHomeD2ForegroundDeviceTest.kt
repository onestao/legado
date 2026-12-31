package io.legado.app.ui.main

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.help.config.TopBarConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real D2 common-route qualification, not ordinary-production certification.
 * Existing explicit candidate intent mounts actual page/foreground/dock; no
 * synthetic body field, no forced motion, no nominal slot as optical ROI.
 * The actual controlled achromatic icon is installed through the real local
 * menu asset editor in a disposable offline test package.
 */
@RunWith(AndroidJUnit4::class)
class MainHomeD2ForegroundDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val handler = Handler(Looper.getMainLooper())
    private val output = File(app.filesDir, "visual-device-instrumentation/d2-home-foreground").apply { mkdirs() }

    private fun <T> main(action: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        val task = FutureTask(Callable { action() })
        check(handler.post(task))
        return try { task.get(4, TimeUnit.SECONDS) }
        catch (failure: ExecutionException) { throw failure.cause ?: failure }
        catch (failure: java.util.concurrent.TimeoutException) {
            handler.removeCallbacks(task)
            task.cancel(false)
            throw AssertionError("Actual D2 main thread deadline", failure)
        }
    }

    private class Session(private val application: Application) : Application.ActivityLifecycleCallbacks {
        var resumed: MainActivity? = null
        var creates = 0
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity is MainActivity) creates++
        }
        override fun onActivityResumed(activity: Activity) { if (activity is MainActivity) resumed = activity }
        override fun onActivityPaused(activity: Activity) { if (resumed === activity) resumed = null }
        override fun onActivityDestroyed(activity: Activity) { if (resumed === activity) resumed = null }
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        fun register() = application.registerActivityLifecycleCallbacks(this)
        fun unregister() = application.unregisterActivityLifecycleCallbacks(this)
    }

    private fun await(session: Session, label: String, condition: (MainActivity) -> Boolean): MainActivity {
        val deadline = SystemClock.uptimeMillis() + 14_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val ready = main {
                session.resumed?.takeIf { a ->
                    !a.isDestroyed && !a.isFinishing && a.window.decorView.hasWindowFocus() &&
                        a.window.decorView.isHardwareAccelerated && a.window.decorView.width > 0 &&
                        condition(a)
                }
            }
            if (ready != null) return ready
            SystemClock.sleep(70)
        }
        val detail = main { session.resumed?.let {
            "HOME mounts=${it.actualHomeMountsForTest} disposed=${it.actualHomeDisposalsForTest}" +
                " foreground=${it.mainHomeForegroundProofForTest}" +
                " dock=${it.mainHomeDockOpticsProbeForTest?.snapshot()}"
        } }
        throw AssertionError("Actual D2 deadline: $label; $detail")
    }

    private fun owner(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            owner(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun selectedActualTab(activity: MainActivity): Rect {
        val host = activity.findViewById<View>(R.id.main_home_material_host)
        val actual = checkNotNull(owner(host))
        val selected = actual.semanticsOwner.getAllSemanticsNodes(true).filter {
            it.config.getOrNull(SemanticsProperties.Selected) == true
        }.filter { it.config.getOrNull(SemanticsProperties.ContentDescription)
            ?.contains(app.getString(R.string.bookshelf)) == true }
        assertEquals("One actual selected bookshelf control", 1, selected.size)
        val bounds = selected.single().boundsInRoot
        assertTrue("Actual 48dp hit size", bounds.width >= 48 * app.resources.displayMetrics.density - 1)
        val location = IntArray(2).also(actual.view::getLocationOnScreen)
        return Rect((location[0] + bounds.left).roundToInt(), (location[1] + bounds.top).roundToInt(),
            (location[0] + bounds.right).roundToInt(), (location[1] + bounds.bottom).roundToInt())
    }

    private fun pointer(down: Long, action: Int, x: Int, y: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
        val task = FutureTask { try { inst.sendPointerSync(event) } finally { event.recycle() } }
        Thread(task, "legado-d2-real-pointer").apply { isDaemon = true; start() }
        task.get(5, TimeUnit.SECONDS)
    }

    private fun capture(activity: MainActivity, name: String): Bitmap {
        val dimensions = main { activity.window.decorView.let { it.width to it.height } }
        val bitmap = Bitmap.createBitmap(dimensions.first, dimensions.second, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = -1
        PixelCopy.request(activity.window, bitmap, { result = it; latch.countDown() }, handler)
        assertTrue("Real Window PixelCopy", latch.await(8, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        File(output, "$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return bitmap
    }

    private fun physical(rect: androidx.compose.ui.geometry.Rect) =
        Rect(rect.left.roundToInt(), rect.top.roundToInt(), rect.right.roundToInt(), rect.bottom.roundToInt())

    private fun chroma(c: Int) = maxOf(Color.red(c), Color.green(c), Color.blue(c)) -
        minOf(Color.red(c), Color.green(c), Color.blue(c))
    private fun luminance(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
    private fun delta(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) +
        abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    private data class EdgeResult(val count: Int, val increased: Int, val meanRgb: Double)

    /** Select only ACTUAL neutral high-contrast glyph edge pixels from the
     * achromatic shader-off frame, before ever observing the chromatic frame. */
    private fun glyphFringe(neutral: Bitmap, chromatic: Bitmap, lens: Rect, glyph: Rect): EdgeResult {
        val area = Rect(glyph)
        assertTrue("Actual glyph overlaps physical sampled lens", area.intersect(lens))
        area.inset(2, 2)
        assertTrue(area.width() > 4 && area.height() > 4)
        assertTrue(area.left >= 1 && area.top >= 1 && area.right < neutral.width && area.bottom < neutral.height)
        var count = 0
        var increased = 0
        var sum = 0L
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val a = neutral.getPixel(x, y)
            val left = neutral.getPixel(x - 1, y)
            val right = neutral.getPixel(x + 1, y)
            val up = neutral.getPixel(x, y - 1)
            val down = neutral.getPixel(x, y + 1)
            if (chroma(a) > 6 || listOf(left, right, up, down).any { chroma(it) > 6 }) continue
            if (maxOf(abs(luminance(left) - luminance(right)),
                    abs(luminance(up) - luminance(down))) < 28) continue
            val b = chromatic.getPixel(x, y)
            count++
            if (chroma(b) >= 10 && chroma(b) > chroma(a) + 6) increased++
            sum += delta(a, b)
        }
        assertTrue("Actual neutral glyph edges required, not a stock colored fallback: $count", count >= 20)
        return EdgeResult(count, increased, sum.toDouble() / (count * 3))
    }

    private fun outsideDelta(a: Bitmap, b: Bitmap, rect: Rect): Double {
        assertTrue(rect.width() > 0 && rect.height() > 0)
        assertTrue(rect.left >= 0 && rect.top >= 0 && rect.right <= a.width && rect.bottom <= a.height)
        var sum = 0L
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) sum += delta(a.getPixel(x, y), b.getPixel(x, y))
        return sum.toDouble() / (rect.width().toLong() * rect.height() * 3)
    }

    @Test fun actualTransferredHomeRetainsOneRouteAndHeldGlyphLensChromaticAB() {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue(Build.VERSION.SDK_INT >= 33)
        assertEquals(1, Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
        assertTrue(LocalConfig.password.isNullOrEmpty())
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + UiDesignPreferences.glassSurfaceKeys + setOf(
            UiDesignPreferences.GLASS_BLUR, PreferKey.navigationBarPackageDay,
            PreferKey.topBarPackageDay, PreferKey.themeMode, PreferKey.bookGroupStyle,
            PreferKey.bottomBarLayoutMode, PreferKey.bottomBarEffectMode,
            PreferKey.autoRefresh, PreferKey.autoCheckNewBackup, "autoUpdateVariant"
        )
        val oldPrefs = prefs.all.filterKeys { it in keys }
        val savedLocal = listOf("privacyPolicyOk", "appVersionCode", "password").associateWith { LocalConfig.contains(it) }
        val oldPrivacy = LocalConfig.privacyPolicyOk
        val oldVersion = LocalConfig.versionCode
        val oldPasswordPresent = LocalConfig.password != null
        val oldEink = AppConfig.isEInkMode
        val priorPackage = NavigationBarIconConfig.currentEntry(false)
        val file = File(app.cacheDir, "d2-achromatic-${UUID.randomUUID()}.png")
        var created: NavigationBarIconConfig.Entry? = null
        val session = Session(app.applicationContext as Application)
        var registered = false
        try {
            LocalConfig.privacyPolicyOk = true
            LocalConfig.versionCode = app.packageManager.getPackageInfo(app.packageName,0).longVersionCode
            LocalConfig.password = ""
            prefs.edit().putString(PreferKey.themeMode, "1")
                .putString(PreferKey.topBarPackageDay, TopBarConfig.DEFAULT_DIR_NAME)
                .putBoolean(PreferKey.autoRefresh, false)
                .putBoolean(PreferKey.autoCheckNewBackup, false)
                .putBoolean("autoUpdateVariant", false).commit()
            AppConfig.isEInkMode = false
            AppConfig.bookGroupStyle = 1
            AppConfig.bottomBarEffectMode = "glass"
            AppConfig.bottomBarLayoutMode = "floating"
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = UiDesignEngine.MATERIAL_EXPRESSIVE,
                glass = true, uiFontScale = 10))
            UiDesignPreferences.writeGlassSurface(app, UiGlassSurface.MAIN_NAV,
                UiGlassSurfaceSettings(UiGlassBlurStrength.MEDIUM, 39))
            UiDesignPreferences.writeGlassSurface(app, UiGlassSurface.MAIN_TOP,
                UiGlassSurfaceSettings(UiGlassBlurStrength.LOW, 39))

            // Actual original-color custom PNG, not a fake post-capture overlay.
            Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { image ->
                val canvas = Canvas(image)
                val paint = Paint().apply { isAntiAlias = false }
                for (i in 0 until 6) {
                    paint.color = if (i % 2 == 0) Color.BLACK else Color.WHITE
                    canvas.drawRect(6f + i * 14f, 8f, 20f + i * 14f, 88f, paint)
                }
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
                image.recycle()
            }
            val entry = NavigationBarIconConfig.addOrUpdate(NavigationBarIconConfig.Config(
                name = "D2 optical ${UUID.randomUUID()}", isNightMode = false))
            created = entry
            val normal = runBlocking { NavigationBarIconConfig.saveIconToPackage(app, Uri.fromFile(file), entry, "bookshelf", false) }
            created = normal
            val selected = runBlocking { NavigationBarIconConfig.saveIconToPackage(app, Uri.fromFile(file), normal, "bookshelf", true) }
            created = selected
            NavigationBarIconConfig.select(selected)

            main {
                session.register()
                registered = true
                app.startActivity(Intent(app, MainActivity::class.java)
                    .putExtra("targetPage", "bookshelf")
                    .putExtra("legado_test_common_home_material", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            val activity = await(session, "actual adopted body and one shared dock recording") { a ->
                a.actualHomeMountsForTest == 1 && a.actualHomeDisposalsForTest == 0 &&
                    a.mainHomeForegroundProofForTest.complete &&
                    a.mainHomeMaterialHandlesForTest[HomeMaterialSlot.DOCK]?.hasFreshRecordedSource() == true &&
                    a.mainHomeDockOpticsProbeForTest?.snapshot()?.let { it.recordings > 0 } == true
            }
            main {
                assertEquals(1, session.creates)
                assertTrue(activity.mainHomeForegroundProofForTest.placements.isNotEmpty())
                activity.mainHomeForegroundProofForTest.placements.forEach { placement ->
                    assertNotSame(placement.slot.anchor, placement.slot.foreground.parent)
                    val rect = Rect()
                    assertTrue(placement.slot.foreground.getGlobalVisibleRect(rect))
                    assertEquals(Rect(placement.clip.left, placement.clip.top, placement.clip.right,
                        placement.clip.bottom), rect)
                }
            }

            // Separate idle gate; no screenshot/frame injection during it.
            val idle = main {
                Triple(activity.mainHomeSourceDamageForTest,
                    checkNotNull(activity.mainHomeMaterialHandlesForTest[HomeMaterialSlot.DOCK]).captureCount,
                    checkNotNull(activity.mainHomeDockOpticsProbeForTest).snapshot().recordings)
            }
            SystemClock.sleep(500)
            main {
                assertEquals(idle.first, activity.mainHomeSourceDamageForTest)
                assertEquals(idle.second, checkNotNull(activity.mainHomeMaterialHandlesForTest[HomeMaterialSlot.DOCK]).captureCount)
                assertEquals(idle.third, checkNotNull(activity.mainHomeDockOpticsProbeForTest).snapshot().recordings)
                assertNull(checkNotNull(activity.mainHomeDockOpticsProbeForTest).snapshot().lastOpticalFrame)
            }
            val tab = main { selectedActualTab(activity) }
            main { activity.setMainChromeChromaticForTest(false) }
            val down = SystemClock.uptimeMillis()
            pointer(down, MotionEvent.ACTION_DOWN, tab.centerX(), tab.centerY())
            try {
                await(session, "actual neutral held lens shader and glyph sample") {
                    it.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame?.chromatic == false
                }
                // Wait for real physical pressure geometry to stop changing.
                var stable: HomeDockOpticalFrame? = null
                var matches = 0
                repeat(30) {
                    if (matches < 3) {
                        val frame = main { activity.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame }
                        matches = if (frame != null && frame.chromatic == false &&
                            frame.lensWindowBounds == stable?.lensWindowBounds &&
                            frame.glyphWindowBounds == stable?.glyphWindowBounds) matches + 1 else 0
                        stable = frame
                        SystemClock.sleep(70)
                    }
                }
                assertTrue("Real held optical geometry must settle", matches >= 3)
                val neutralFrame = checkNotNull(stable)
                val neutral = capture(activity, "neutral-held")
                try {
                    main {
                        val actual = checkNotNull(activity.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame)
                        assertEquals(neutralFrame.lensWindowBounds, actual.lensWindowBounds)
                        assertEquals(neutralFrame.glyphWindowBounds, actual.glyphWindowBounds)
                        activity.setMainChromeChromaticForTest(true)
                    }
                    await(session, "fresh actual chromatic shader same held gesture") {
                        it.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame?.let { f ->
                            f.chromatic && f.sampleOrdinal > neutralFrame.sampleOrdinal
                        } == true
                    }
                    val chromatic = capture(activity, "chromatic-held")
                    try {
                        val chromaticFrame = main {
                            val f = checkNotNull(activity.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame)
                            assertTrue(f.chromatic)
                            assertTrue(f.sampleOrdinal > neutralFrame.sampleOrdinal)
                            assertEquals("Same actual physical lens bounds", neutralFrame.lensWindowBounds, f.lensWindowBounds)
                            assertEquals("Same actual glyph geometry", neutralFrame.glyphWindowBounds, f.glyphWindowBounds)
                            assertEquals(idle.first, activity.mainHomeSourceDamageForTest)
                            assertEquals(idle.second, checkNotNull(activity.mainHomeMaterialHandlesForTest[HomeMaterialSlot.DOCK]).captureCount)
                            assertEquals(idle.third, checkNotNull(activity.mainHomeDockOpticsProbeForTest).snapshot().recordings)
                            f
                        }
                        val lens = physical(chromaticFrame.lensWindowBounds)
                        val glyph = physical(checkNotNull(chromaticFrame.glyphWindowBounds[R.id.menu_bookshelf]))
                        val result = glyphFringe(neutral, chromatic, lens, glyph)
                        val outside = chromaticFrame.glyphWindowBounds.entries
                            .filter { it.key != R.id.menu_bookshelf }
                            .map { physical(it.value) }
                            .firstOrNull { !Rect.intersects(it,lens) }
                            ?: throw AssertionError("Need actual outside-lens glyph control")
                        val control = outsideDelta(neutral, chromatic, outside)
                        File(output,"metrics.txt").writeText(
                            "actual lens=$lens glyph=$glyph outside=$outside neutralSample=${neutralFrame.sampleOrdinal} " +
                                "chromaticSample=${chromaticFrame.sampleOrdinal} glyphEdges=$result outsideMeanRgb=$control")
                        // Preserve the original optical numerical threshold.
                        assertTrue("Actual achromatic glyph edge A/B: $result", result.increased >= 20 && result.meanRgb >= .5)
                        assertTrue("Actual outside-lens control remains unchanged: $control", control <= .5)
                    } finally { chromatic.recycle() }
                } finally { neutral.recycle() }
            } finally {
                pointer(down, MotionEvent.ACTION_CANCEL, tab.centerX(), tab.centerY())
                main { activity.setMainChromeChromaticForTest(null) }
            }
            await(session, "actual idle optical receipt retired") {
                it.mainHomeDockOpticsProbeForTest?.snapshot()?.lastOpticalFrame == null
            }
            main {
                assertEquals(1, activity.actualHomeMountsForTest)
                assertEquals(0, activity.actualHomeDisposalsForTest)
                assertEquals(tab, selectedActualTab(activity))
            }
        } finally {
            if (registered) main { session.resumed?.finish(); session.unregister() }
            NavigationBarIconConfig.select(priorPackage)
            created?.let(NavigationBarIconConfig::deleteLocal)
            file.delete()
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                oldPrefs.forEach { (key, value) -> when (value) {
                    is String -> editor.putString(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Int -> editor.putInt(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    else -> Unit
                } }
            }.commit()
            AppConfig.isEInkMode = oldEink
            LocalConfig.privacyPolicyOk = oldPrivacy
            LocalConfig.versionCode = oldVersion
            LocalConfig.password = if (oldPasswordPresent) "" else null
            LocalConfig.edit().also { ed -> savedLocal.filterValues { !it }.keys.forEach { key -> ed.remove(key) } }.commit()
        }
    }
}
