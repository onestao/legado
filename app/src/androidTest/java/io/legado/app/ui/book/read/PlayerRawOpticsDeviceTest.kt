package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntRect
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.Status
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.model.AudioPlay
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.audio.AudioPlayerClock
import io.legado.app.ui.book.audio.AudioPlayerScreen
import io.legado.app.ui.book.audio.AudioPlayerUiState
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.safeBackdropTint
import androidx.compose.ui.graphics.toArgb
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual hardware window and production renderers with offline synthetic state,
 * NOT a TTS engine/audio service/physical OnePlus claim. */
@RunWith(AndroidJUnit4::class)
class PlayerRawOpticsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val out = File(app.filesDir, "visual-device-instrumentation/player-optics").apply { mkdirs() }

    @Test fun ttsMaterialActualPrimaryOpticsAndCallbacks() = exercise(true, UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun audioMiuixActualPrimaryOpticsAndCallbacks() = exercise(false, UiDesignEngine.MIUIX, true)

    private data class Observation(val button: IntRect, val sample: PlayerLensDeviceSnapshot?, val coverReady: Boolean,val coverUnavailable:Boolean, val localScrim:Boolean,val ordinaryScrim:Boolean,
        val screenOffsetX: Int, val screenOffsetY: Int)

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }

    private fun observe(activity: AudioResourceManagementActivity, tag: String): Observation? {
        for (root in roots(activity.window.decorView)) {
            val nodes = root.semanticsOwner.getAllSemanticsNodes(true)
            val hit = nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag } ?: continue
            val location = IntArray(2); root.view.getLocationInWindow(location)
            val screen = IntArray(2); root.view.getLocationOnScreen(screen)
            val b = hit.boundsInRoot
            val rect = IntRect(location[0] + b.left.roundToInt(), location[1] + b.top.roundToInt(),
                location[0] + b.right.roundToInt(), location[1] + b.bottom.roundToInt())
            return Observation(rect, hit.config.getOrNull(PlayerLensDiagnosticsKey)?.invoke(),
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-cover-blur:ready" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-cover-blur:unavailable" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-atmosphere-scrim:local" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-atmosphere-scrim:ordinary" },
                screen[0] - location[0], screen[1] - location[1])
        }
        return null
    }

    private fun await(scenario: ActivityScenario<AudioResourceManagementActivity>, tag: String, label: String,
        predicate: (Observation) -> Boolean): Observation {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var observation: Observation? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { observation = observe(it, tag) }
            observation?.takeIf(predicate)?.let { return it }
            SystemClock.sleep(80)
        }
        throw AssertionError("Actual player did not reach $label: $observation")
    }

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String): Bitmap {
        lateinit var window: Window
        var width = 0; var height = 0
        scenario.onActivity {
            window = it.window
            val decor = window.decorView
            assertTrue("Actual hardware window required", decor.isHardwareAccelerated)
            width = decor.width; height = decor.height
        }
        assertTrue(width > 0 && height > 0)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(120)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("Actual PixelCopy deadline", done.await(8, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        File(out, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return bitmap
    }

    private fun rawRect(observation: Observation): IntRect {
        val sample = checkNotNull(observation.sample)
        assertTrue("Canonical real background sampled", sample.canonicalCaptures > 0)
        assertTrue("Actual raw local draws", sample.localDraws > 0 && sample.sampleAvailable)
        val rect = checkNotNull(sample.sampleWindowBounds)
        assertTrue("One bounded actual primary hit", rect.width > 0 && rect.height > 0 &&
            rect.width.toLong() * rect.height <= 120_000)
        val b = observation.button
        assertTrue("Same actual physical button and local sample: $b vs $rect",
            abs(b.left - rect.left) <= 2 && abs(b.top - rect.top) <= 2 &&
                abs(b.right - rect.right) <= 2 && abs(b.bottom - rect.bottom) <= 2)
        return rect
    }

    /** Fixed idle A/B: no glyph center, press ripple, or different source. */
    private fun proveFringe(off: Bitmap, on: Bitmap, rect: IntRect, name: String) {
        assertEquals(off.width, on.width); assertEquals(off.height, on.height)
        assertTrue(rect.left >= 0 && rect.top >= 0 && rect.right <= on.width && rect.bottom <= on.height)
        var roi = 0; var changed = 0; var fringe = 0
        var maxChromaticDelta = 0
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            val nx = (x + .5f - (rect.left + rect.right) / 2f) / rect.width
            val ny = (y + .5f - (rect.top + rect.bottom) / 2f) / rect.height
            val rr = nx * nx + ny * ny
            if (rr < .30f * .30f || rr > .475f * .475f) continue
            roi++
            val a = off.getPixel(x, y); val b = on.getPixel(x, y)
            val dr = AndroidColor.red(b) - AndroidColor.red(a)
            val dg = AndroidColor.green(b) - AndroidColor.green(a)
            val db = AndroidColor.blue(b) - AndroidColor.blue(a)
            val spread = maxOf(dr, dg, db) - minOf(dr, dg, db)
            if (maxOf(abs(dr), abs(dg), abs(db)) >= 2) changed++
            if (spread >= 3) fringe++
            maxChromaticDelta = maxOf(maxChromaticDelta, spread)
        }
        val evidence="rect=$rect roi=$roi changed=$changed chromaticDeltaPixels=$fringe maxChromaticDelta=$maxChromaticDelta"
        File(out, "$name-metrics.txt").appendText("$evidence\n")
        android.util.Log.i("LegadoPlayerOptics","$name $evidence")
        println("PLAYER-RAW-OPTICS $name $evidence")
        System.out.flush()
        assertTrue("Actual idle optical rim must change, not a counter-only pass", changed >= maxOf(4, roi / 500))
        assertTrue("Chromatic mode must change rim RGB non-uniformly", fringe >= maxOf(2, roi / 1000))
    }

    private fun pointer(o: Observation, down: Long, action: Int, offsetX: Float = 0f) {
        val b = o.button
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
            (b.left + b.right) / 2f + o.screenOffsetX + offsetX,
            (b.top + b.bottom) / 2f + o.screenOffsetY, 0)
        try { event.source = InputDevice.SOURCE_TOUCHSCREEN; instrumentation.sendPointerSync(event) }
        finally { event.recycle() }
    }

    private fun exercise(reader: Boolean, engine: UiDesignEngine, dark: Boolean) {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue("Real API33+ device required", Build.VERSION.SDK_INT >= 33)
        val name = (if (reader) "tts" else "audio") + "-" + engine.name + "-" + (if (dark) "dark" else "light")
        File(out, "$name-metrics.txt").delete()
        val oldTheme = AppConfig.themeMode
        val prefs = app.defaultSharedPreferences
        val oldThemePref = prefs.getString(PreferKey.themeMode, null)
        val oldInk = AppConfig.isEInkMode
        val oldDesign = UiDesignPreferences.read(app)
        val oldBlur = UiDesignPreferences.readGlassBlur(app)
        val runField = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val pauseField = BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible = true }
        val wasRunning = runField.getBoolean(null); val wasPaused = pauseField.getBoolean(null)
        val play = AtomicInteger(); val stop = AtomicInteger()
        val clock = mutableStateOf(AudioPlayerClock(11_000, 60_000, 25_000))
        val cover = File(app.cacheDir, "$name-static-cover.png")
        val audioCover=mutableStateOf(PlayerCoverIdentity("Local fixture", "", cover.absolutePath, null, true, false))
        // Actual existing BookCover/Glide blur sees local neutral half-plane,
        // not an artificial raw source or any user media.
        Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888).let { bitmap ->
            try {
                val c = Canvas(bitmap); c.drawColor(AndroidColor.WHITE)
                val paint = Paint().apply { color = AndroidColor.BLACK }
                c.drawRect(0f, 0f, 400f, 1200f, paint)
                cover.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
        try {
            instrumentation.runOnMainSync {
                val mode = if (dark) "2" else "1"
                prefs.edit().putString(PreferKey.themeMode, mode).commit()
                AppConfig.themeMode = mode; AppConfig.isEInkMode = false
                UiDesignPreferences.write(app, oldDesign.copy(engine = engine, colorMode = UiDesignColorMode.SEED,
                    seedArgb = 0xff808080.toInt(), paletteStyle = "NEUTRAL", glass = true, uiFontScale = 10))
                UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
                PlayerLensDeviceProbe.setChromatic(false)
            }
            ActivityScenario.launch<AudioResourceManagementActivity>(
                Intent(app, AudioResourceManagementActivity::class.java)).use { scenario ->
                var player: ReadAloudPlayerPanel? = null
                lateinit var actualHost:View
                fun updateReaderCover(path:String?) {
                    val panel=checkNotNull(player)
                    val getter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply{isAccessible=true}
                    val setter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState",ReadAloudPlayerPanel.PlayerUiState::class.java).apply{isAccessible=true}
                    val current=getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                    setter.invoke(panel,current.copy(coverUrl=path,coverForcePath=true,coverAllowNameOverlay=false))
                }
                try {
                    scenario.onActivity { activity ->
                        if (reader) {
                            runField.setBoolean(null, true); pauseField.setBoolean(null, true)
                            val panel = ReadAloudPlayerPanel(activity).apply {
                                visibility = View.GONE
                                attach(activity, object : ReadAloudPlayerPanel.CallBack {
                                    override fun showMenuBar() {}
                                    override fun openChapterList() {}
                                    override fun onClickReadAloud() { play.incrementAndGet() }
                                    override fun finish() {}
                                    override fun openBookCharacters() {}
                                    override fun onReadAloudPlayerVisibilityChanged(visible: Boolean) {}
                                })
                            }
                            player = panel
                            actualHost=panel
                            activity.setContentView(FrameLayout(activity).apply {
                                addView(panel, FrameLayout.LayoutParams(-1, -1))
                            })
                            panel.setForegroundActive(true)
                            panel.openFromBottom(force = true)
                        } else {
                            actualHost=ComposeView(activity).apply {
                            setContent {
                                LegadoComposeTheme {
                                    AudioPlayerScreen(AudioPlayerUiState(
                                        bookUrl = "fixture://book", title = "Local fixture", chapterTitle = "Chapter 1",
                                        chapterUrl = "fixture://chapter/1", chapterIndex = 0, realChapterCount = 2, simulatedCount = 2,
                                        cover = audioCover.value,
                                        status = Status.PAUSE, ready = true, serviceRunning = true, mode = AudioPlay.PlayMode.LIST_END_STOP,
                                        cacheTotal = 2), clock, {},
                                        { play.incrementAndGet() }, { stop.incrementAndGet() }, {}, {}, { _, _ -> }, {},
                                        "List stop", { emptyList() }, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })
                                }
                            }
                            }
                            activity.setContentView(FrameLayout(activity).apply {
                                addView(actualHost,FrameLayout.LayoutParams(-1,-1))
                            })
                        }
                    }
                    val tag = if (reader) "player-transport-play" else "audio-transport-play"
                    if (reader) {
                        await(scenario, tag, "actual reader panel mount") { true }
                        scenario.onActivity {
                            val panel = checkNotNull(player)
                            val getter = ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply { isAccessible = true }
                            val setter = ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState", ReadAloudPlayerPanel.PlayerUiState::class.java).apply { isAccessible = true }
                            val current = getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                            setter.invoke(panel, current.copy(bookName = "Local fixture", chapterTitle = "Chapter 1",
                                coverUrl = cover.absolutePath, coverForcePath = true, coverAllowNameOverlay = false,
                                playing = false, serviceRunning = true, foregroundActive = true, expanded = true,
                                panelPhase = ReadAloudPlayerPanel.PanelPhase.Expanded, paragraphCount = 2,
                                progress = .5f, progressText = "1/2", chapterIndexText = "1/2", chapterCount = 2,
                                paragraphText = "Local neutral fixture",
                                focusText = ReadAloudPlayerPanel.FocusTextUi("fixture", 0, "Local neutral fixture")))
                        }
                    }
                    await(scenario, tag, "real cover, measured local source and initial raw sample") {
                        it.coverReady && it.localScrim && !it.ordinaryScrim && it.sample?.sampleAvailable == true
                    }
                    // Allow the actual rate-limited final cover decode recording
                    // to settle, then prove the baseline didn't change during PixelCopy.
                    SystemClock.sleep(250)
                    val before = await(scenario, tag, "stable source and actual chromatic-off sample") {
                        it.coverReady && it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == false } == true
                    }
                    val rect = rawRect(before)
                    assertTrue(before.localScrim && !before.ordinaryScrim)
                    scenario.onActivity { activity ->
                        val colors=playerColorsForPalette(ReaderSheetStyle.resolve(activity))
                        val bounds=playerAtmosphereSourceBounds(colors,exposedDock=true)
                        val tint=safeBackdropTint(colors.panelStrong,listOf(colors.primaryText,colors.secondaryText),
                            .44f,listOf(colors.accent),bounds)
                        assertNotNull("Actual local source requires readable optical material",tint)
                        val msg="realDockTintAlpha=${tint!!.alpha} sourceBounds=${bounds.map{it.toArgb().toUInt().toString(16)}}"
                        File(out,"$name-metrics.txt").appendText("$msg\n")
                    }
                    android.util.Log.i("LegadoPlayerOptics","$name neutral ready $before")
                    println("PLAYER-RAW-OPTICS $name neutral ready $before")
                    System.out.flush()
                    val off = snapshot(scenario, "$name-chromatic-off")
                    try {
                        val offObserved = await(scenario, tag, "unchanged actual neutral shader baseline") {
                            it.coverReady && it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == false } == true
                        }
                        assertEquals(false,offObserved.sample!!.actualChromatic)
                        assertEquals(rect, rawRect(offObserved))
                        assertEquals(before.sample!!.canonicalCaptures, offObserved.sample!!.canonicalCaptures)
                        scenario.onActivity { PlayerLensDeviceProbe.setChromatic(true) }
                        val ready = await(scenario, tag, "real new local optical draw") {
                            it.sample?.let { d -> d.sampleAvailable && d.actualChromatic == true && d.localDraws > checkNotNull(offObserved.sample).localDraws } == true
                        }
                        val on = snapshot(scenario, "$name-chromatic-on")
                        try {
                            val after = await(scenario, tag, "actual chromatic-on sample after PixelCopy") {
                                it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == true } == true
                            }
                            assertEquals(true,after.sample!!.actualChromatic)
                            assertEquals(rect, rawRect(ready)); assertEquals(rect, rawRect(after))
                            assertEquals("Control-only change must not re-record the source", before.sample!!.canonicalCaptures, after.sample!!.canonicalCaptures)
                            val modes="before=$before\nafter=$after"
                            File(out, "$name-metrics.txt").appendText("$modes\n")
                            android.util.Log.i("LegadoPlayerOptics","$name $modes")
                            println("PLAYER-RAW-OPTICS $name $modes")
                            System.out.flush()
                            proveFringe(off, on, rect, name)
                        } finally { on.recycle() }

                        if (!reader) {
                            scenario.onActivity { clock.value = AudioPlayerClock(12_000, 60_000, 28_000) }
                            snapshot(scenario, "$name-clock-only").recycle()
                            val tick = await(scenario, tag, "valid material after clock tick") { it.sample?.sampleAvailable == true }
                            assertEquals(rect, rawRect(tick))
                            assertEquals("Time-only tick cannot re-record cover", before.sample!!.canonicalCaptures, tick.sample!!.canonicalCaptures)
                        }

                        val preTouch = await(scenario, tag, "real pre-touch sample") { it.sample?.sampleAvailable == true }
                        var down = SystemClock.uptimeMillis()
                        pointer(before, down, MotionEvent.ACTION_DOWN)
                        try {
                            pointer(before, down, MotionEvent.ACTION_MOVE, 4f)
                            if (reader) {
                                // No TTS long-click action, so a held actual pointer
                                // can present the local pressure/flow frame safely.
                                val held = snapshot(scenario, "$name-pressed")
                                try {
                                    val press = await(scenario, tag, "real held local material") { it.sample?.sampleAvailable == true }
                                    assertEquals(rect, rawRect(press))
                                    assertEquals(before.sample!!.canonicalCaptures, press.sample!!.canonicalCaptures)
                                    assertTrue(press.sample!!.localDraws > preTouch.sample!!.localDraws)
                                } finally { held.recycle() }
                            }
                        } finally { pointer(before, down, MotionEvent.ACTION_CANCEL, 4f) }
                        instrumentation.waitForIdleSync()
                        assertEquals("Cancelled native pointer no action", 0, play.get()); assertEquals(0, stop.get())

                        down = SystemClock.uptimeMillis()
                        pointer(before, down, MotionEvent.ACTION_DOWN)
                        pointer(before, down, MotionEvent.ACTION_UP)
                        instrumentation.waitForIdleSync()
                        assertEquals("One native play action", 1, play.get()); assertEquals(0, stop.get())

                        if (!reader) {
                            val preLongPress = await(scenario, tag, "actual before audio long press") { it.sample?.sampleAvailable == true }
                            down = SystemClock.uptimeMillis()
                            pointer(before, down, MotionEvent.ACTION_DOWN)
                            var release = false
                            try {
                                SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100L)
                                snapshot(scenario, "$name-long-pressed").recycle()
                                val pressed = await(scenario, tag, "actual held audio local material") { it.sample?.sampleAvailable == true }
                                assertEquals(rect, rawRect(pressed))
                                assertEquals(before.sample!!.canonicalCaptures, pressed.sample!!.canonicalCaptures)
                                assertTrue(pressed.sample!!.localDraws > preLongPress.sample!!.localDraws)
                                release = true
                            } finally {
                                pointer(before, down, if (release) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL)
                            }
                            instrumentation.waitForIdleSync()
                            assertEquals("Audio long press only stops", 1, play.get()); assertEquals(1, stop.get())
                        }
                        snapshot(scenario, "$name-after-pointer").recycle()
                        val idle = await(scenario, tag, "valid idle sample again") { it.sample?.sampleAvailable == true }
                        assertEquals(rect, rawRect(idle))
                        assertEquals("Pointer-only change cannot re-record source", before.sample!!.canonicalCaptures, idle.sample!!.canonicalCaptures)

                        // Actual narrow client layout and absent supplied cover.
                        // The app may use its legitimate default image; this is
                        // not a claim of absent pixels or a fake optically rich source.
                        scenario.onActivity { activity ->
                            val narrow=(320*activity.resources.displayMetrics.density).roundToInt()
                                .coerceAtMost(actualHost.width-1)
                            assertTrue(narrow>0)
                            actualHost.layoutParams=actualHost.layoutParams.apply{width=narrow}
                        }
                        val narrow=await(scenario,tag,"real narrower dock and local profile"){
                            it.localScrim&&it.sample?.sampleAvailable==true&&it.button.right<rect.right
                        }
                        rawRect(narrow)
                        snapshot(scenario,"$name-narrow").recycle()
                        scenario.onActivity {
                            actualHost.layoutParams=actualHost.layoutParams.apply{width=-1}
                            if(reader)updateReaderCover(null)else audioCover.value=audioCover.value.copy(path=null)
                        }
                        val noCover=await(scenario,tag,"no user cover, restored full dock"){
                            it.localScrim&&it.button==before.button&&(it.coverReady||it.coverUnavailable)&&it.sample?.sampleAvailable==true
                        }
                        rawRect(noCover)
                        SystemClock.sleep(250)
                        val noCoverStable=await(scenario,tag,"settled fallback source"){it.localScrim&&it.sample?.sampleAvailable==true}
                        snapshot(scenario,"$name-default-cover-paused").recycle()
                        val still=await(scenario,tag,"idle fallback source"){it.localScrim&&it.sample?.sampleAvailable==true}
                        assertEquals("Paused source not continually recorded",noCoverStable.sample!!.canonicalCaptures,still.sample!!.canonicalCaptures)
                        scenario.onActivity { UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.OFF) }
                        await(scenario, tag, "ordinary OFF button, no reader") { it.sample == null && it.ordinaryScrim && !it.localScrim }
                        snapshot(scenario, "$name-glass-off").recycle()
                        scenario.onActivity {
                            AppConfig.isEInkMode = true
                            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
                        }
                        await(scenario, tag, "ordinary eInk button, no reader") { it.sample == null && it.ordinaryScrim && !it.localScrim }
                        snapshot(scenario, "$name-eink").recycle()
                    } finally { off.recycle() }
                } finally {
                    scenario.onActivity { player?.setForegroundActive(false) }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                PlayerLensDeviceProbe.setChromatic(null)
                runField.setBoolean(null, wasRunning); pauseField.setBoolean(null, wasPaused)
                prefs.edit().also { if (oldThemePref == null) it.remove(PreferKey.themeMode) else it.putString(PreferKey.themeMode, oldThemePref) }.commit()
                AppConfig.themeMode = oldTheme; AppConfig.isEInkMode = oldInk
                UiDesignPreferences.write(app, oldDesign); UiDesignPreferences.writeGlassBlur(app, oldBlur)
            }
            cover.delete()
        }
    }
}
