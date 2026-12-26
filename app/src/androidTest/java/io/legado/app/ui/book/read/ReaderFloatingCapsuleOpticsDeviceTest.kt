package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassPolicy
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Narrow hardware diagnostic for the actual in-reader capsule, not an isolated
 * replacement lens or expanded player. Disposable Android test package only.
 * The source and cover are entirely synthetic; no reader DB, playback service,
 * remote source, user text, or test-only production renderer.
 */
@RunWith(AndroidJUnit4::class)
class ReaderFloatingCapsuleOpticsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val density get() = app.resources.displayMetrics.density
    private val out get() = File(app.filesDir, "visual-device-instrumentation/reader-floating-capsule")
        .apply { mkdirs() }

    private fun log(message: String) {
        File(out, "metrics.txt").appendText(message + "\n")
        android.util.Log.i("LegadoReaderCapsuleQA", message)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun waitFor(scenario: ActivityScenario<AudioResourceManagementActivity>, label: String,
        predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12000L
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            scenario.onActivity { done = predicate() }
            if (done) return
            SystemClock.sleep(80)
        }
        fail("Actual capsule did not converge: $label")
    }

    private fun changeScale(scale: String) {
        require(scale == "0" || scale == "1")
        shell("settings put global animator_duration_scale $scale")
        assertEquals(scale.toFloat(), shell("settings get global animator_duration_scale").toFloat(), 0f)
    }

    private fun rect(view: View): Rect {
        val p = IntArray(2)
        view.getLocationInWindow(p)
        return Rect(p[0], p[1], p[0] + view.width, p[1] + view.height)
    }

    private fun lenses(view: View): List<StableLiquidGlassView> =
        if (view is StableLiquidGlassView) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { lenses(view.getChildAt(it)) }
        else emptyList()

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String): Bitmap {
        lateinit var window: Window
        var width = 0
        var height = 0
        scenario.onActivity {
            window = it.window
            val decor = window.decorView
            assertTrue("Actual hardware Window", decor.isHardwareAccelerated)
            width = decor.width
            height = decor.height
        }
        assertTrue(width > 0 && height > 0)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(120)
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, b, { result = it; latch.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("Actual PixelCopy deadline", latch.await(8, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        File(out, "$name.png").outputStream().use {
            assertTrue(b.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return b
    }

    private fun luma(pixel: Int): Double =
        .2126 * Color.red(pixel) + .7152 * Color.green(pixel) + .0722 * Color.blue(pixel)

    private data class Difference(val pixels: Int, val meanAbsoluteLuma: Double, val changedPixels: Int)

    private fun difference(first: Bitmap, second: Bitmap, roi: Rect): Difference {
        assertEquals(first.width, second.width)
        assertEquals(first.height, second.height)
        assertTrue(Rect(0, 0, first.width, first.height).contains(roi))
        assertTrue(roi.width() > 0 && roi.height() > 0)
        var total = 0.0
        var changed = 0
        for (y in roi.top until roi.bottom) for (x in roi.left until roi.right) {
            val a = first.getPixel(x, y)
            val b = second.getPixel(x, y)
            total += abs(luma(a) - luma(b))
            if (a != b) changed++
        }
        val n = roi.width() * roi.height()
        return Difference(n, total / n, changed)
    }

    private fun glyphEdgeEnergy(frame: Bitmap, bounds: Rect): Double {
        // Middle playback control is centered in the three-button style.
        // Report edge energy for its actual foreground, separate from shell.
        val r = (8 * density).roundToInt()
        val roi = Rect(bounds.centerX() - r, bounds.centerY() - r,
            bounds.centerX() + r, bounds.centerY() + r)
        assertTrue(Rect(0, 0, frame.width, frame.height).contains(roi))
        var total = 0.0
        var n = 0
        for (y in roi.top until roi.bottom - 1) for (x in roi.left until roi.right - 1) {
            val v = luma(frame.getPixel(x, y))
            total += abs(v - luma(frame.getPixel(x + 1, y))) + abs(v - luma(frame.getPixel(x, y + 1)))
            n += 2
        }
        return total / n
    }

    private fun shellRoi(bounds: Rect): Rect {
        // The actual 50dp pill contains 36dp controls centered vertically:
        // sample its upper inner band (3..6dp), not button/cover/edge pixels.
        val radiusInset = (28 * density).roundToInt()
        return Rect(bounds.left + radiusInset, bounds.top + (3 * density).roundToInt(),
            bounds.right - radiusInset, bounds.top + (6 * density).roundToInt())
    }

    @Test
    fun actualCapsuleStaticOpticsWithReducedMotionAndOff() {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue("Disposable hardware API33+ fixture required", Build.VERSION.SDK_INT >= 33)
        val oldScale = shell("settings get global animator_duration_scale")
        assertTrue("Original setting can be safely restored",
            oldScale == "null" || oldScale.matches(Regex("[0-9]+(\\.[0-9]+)?")))
        val oldDesign = UiDesignPreferences.read(app)
        val oldBlur = UiDesignPreferences.readGlassBlur(app)
        val oldEInk = AppConfig.isEInkMode
        val oldGlassMode = AppConfig.bottomBarEffectMode
        val oldGlassLevel = AppConfig.liquidGlassLevel
        File(out, "metrics.txt").delete()
        val cover = File.createTempFile("capsule-optical-cover-", ".png", app.cacheDir)
        val coverBitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        try {
            coverBitmap.eraseColor(Color.rgb(77, 97, 117))
            cover.outputStream().use { assertTrue(coverBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { coverBitmap.recycle() }

        try {
            instrumentation.runOnMainSync {
                AppConfig.isEInkMode = false
                AppConfig.bottomBarEffectMode = "glass"
                AppConfig.liquidGlassLevel = 68
                UiDesignPreferences.write(app, oldDesign.copy(engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = true))
                UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.MEDIUM)
            }
            log("actual fixture glass mode=${AppConfig.bottomBarEffectMode} level=${AppConfig.liquidGlassLevel}")
            // Separate Activity launch per animator setting makes actual Compose
            // system duration scaling observable rather than overriding a policy.
            for (scale in listOf("0", "1")) {
                changeScale(scale)
                instrumentation.runOnMainSync {
                    UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.MEDIUM)
                }
                ActivityScenario.launch<AudioResourceManagementActivity>(
                    Intent(app, AudioResourceManagementActivity::class.java)).use { scenario ->
                    lateinit var source: FrameLayout
                    lateinit var pattern: View
                    lateinit var overlay: ComposeView
                    lateinit var noBlurControl: View
                    lateinit var controlPalette: ReadAloudCapsulePalette
                    var controlBounds = Rect()
                    var phase = 0
                    var fine = false
                    val showCapsule = mutableStateOf(true)
                    var capsuleBounds = RectF()
                    val state = ReadAloudPlayerPanel.PlayerUiState(
                        bookName = "Synthetic fixture", coverUrl = cover.absolutePath,
                        coverForcePath = true, coverAllowNameOverlay = false,
                        serviceRunning = true, playing = false
                    )
                    scenario.onActivity { activity ->
                        val root = FrameLayout(activity)
                        source = FrameLayout(activity)
                        pattern = object : View(activity) {
                            private val paint = Paint()
                            override fun onDraw(canvas: Canvas) {
                                val stripe = ((if (fine) 4 else 24) * density).coerceAtLeast(1f)
                                var i = 0
                                while (i * stripe < width) {
                                    paint.color = if ((i + phase) % 2 == 0) Color.BLACK else Color.WHITE
                                    canvas.drawRect(i * stripe, 0f, (i + 1) * stripe, height.toFloat(), paint)
                                    i++
                                }
                            }
                        }
                        source.addView(pattern, FrameLayout.LayoutParams(-1, -1))
                        root.addView(source, FrameLayout.LayoutParams(-1, -1))
                        // Explicit test-only configured-tint control: no lens,
                        // same base tint + shell gradient/highlight, no blur.
                        // Draw live source beneath; do not simulate product success.
                        noBlurControl = object : View(activity) {
                            private val paint = Paint()
                            override fun onDraw(canvas: Canvas) {
                                if (controlBounds.isEmpty) return
                                val own = rect(this)
                                val b = Rect(controlBounds).apply { offset(-own.left, -own.top) }
                                val palette = controlPalette
                                val frosted = AppConfig.bottomBarEffectMode == "frosted"
                                val level = ((if (frosted) AppConfig.frostedGlassLevel else AppConfig.liquidGlassLevel)
                                    .coerceIn(0, 100) / 200f).coerceIn(0f, .5f)
                                val tint = if (frosted) .08f + level * .06f else .03f + level * .04f
                                paint.shader = null
                                paint.color = palette.surfaceBaseArgb
                                paint.alpha = (tint * 255).roundToInt()
                                canvas.drawRect(b, paint)
                                paint.alpha = 255
                                paint.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                                    intArrayOf(palette.glassTop.toArgb(), palette.glassCenter.toArgb(), palette.glassBottom.toArgb()),
                                    floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
                                canvas.drawRect(b, paint)
                                paint.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                                    intArrayOf(palette.topHighlight.toArgb(), Color.TRANSPARENT, Color.TRANSPARENT),
                                    floatArrayOf(0f, .30f, 1f), Shader.TileMode.CLAMP)
                                canvas.drawRect(b, paint)
                                paint.shader = null
                            }
                        }.apply { visibility = View.GONE }
                        root.addView(noBlurControl, FrameLayout.LayoutParams(-1, -1))
                        overlay = ComposeView(activity).apply {
                            setContent {
                                LegadoComposeTheme {
                                    val p = rememberCapsulePalette(
                                        readerBgArgb = Color.rgb(218, 190, 142),
                                        primaryTone = ReadAloudCapsulePrimaryTone.SOFT,
                                        glassActive = true
                                    )
                                    SideEffect { controlPalette = p }
                                    if (showCapsule.value) ReadAloudInReaderCapsuleOverlay(
                                        state = state,
                                        style = ReadAloudCapsuleStyle.A_MINIMAL_3,
                                        primaryTone = ReadAloudCapsulePrimaryTone.SOFT,
                                        readerBgArgb = Color.rgb(218, 190, 142),
                                        side = 1, yPercent = 65, folded = false, autoFold = false,
                                        interactionVersion = 0, quickPopoverVisible = false,
                                        glassSampleSource = source, isEpubMode = false,
                                        onFoldedChange = {}, onInteraction = {},
                                        onToggleQuickPopover = {}, onDismissQuickPopover = {},
                                        onPersistPosition = { _, _ -> },
                                        onCapsuleBounds = { capsuleBounds = RectF(it) },
                                        onPopoverBounds = {}, onExpand = {}, onPlayPause = {},
                                        onStop = {}, onPrevParagraph = {}, onNextParagraph = {},
                                        onOpenSettings = {}, onStepSpeechRate = {}, onCycleTimer = {}
                                    )
                                }
                            }
                        }
                        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
                        activity.setContentView(root)
                    }
                    waitFor(scenario, "actual animator state scale=$scale") {
                        ValueAnimator.areAnimatorsEnabled() == (scale == "1")
                    }
                    waitFor(scenario, "real capsule hardware readiness scale=$scale") {
                        lenses(overlay).singleOrNull()?.let { it.glassReady && it.nativeCaptureCount > 0 } == true
                    }
                    lateinit var host: StableLiquidGlassView
                    lateinit var bounds: Rect
                    lateinit var roi: Rect
                    lateinit var src: Rect
                    var count = 0
                    scenario.onActivity {
                        host = lenses(overlay).single()
                        bounds = rect(host)
                        src = rect(source)
                        roi = shellRoi(bounds)
                        assertTrue(UiGlassPolicy.allowed(it))
                        assertTrue(source.isHardwareAccelerated && host.isHardwareAccelerated)
                        assertEquals(source.windowToken, host.windowToken)
                        assertTrue(src.contains(bounds))
                        assertEquals(bounds.width() * bounds.height(), host.nativeCapturePixels)
                        assertTrue(host.nativeCapturePixels in 1..600_000)
                        count = host.nativeCaptureCount
                        log("scale=$scale source=$src capsule=$bounds roi=$roi ready=${host.glassReady} pixels=${host.nativeCapturePixels} count=$count")
                    }
                    val frames = mutableListOf<Bitmap>()
                    fun capture(name: String) = snapshot(scenario, "scale-$scale-$name").also { frames += it }
                    fun measure(a: Bitmap, b: Bitmap): Difference = try {
                        difference(a, b, roi)
                    } finally {
                        frames.remove(a); a.recycle()
                        frames.remove(b); b.recycle()
                    }
                    try {
                        val onA = capture("on-phase0")
                        // Existing native fixture's calibrated idle contract:
                        // one allowed initial trailing update, then no self-loop.
                        SystemClock.sleep(150)
                        scenario.onActivity {
                            assertTrue(host.nativeCaptureCount - count <= 1)
                            count = host.nativeCaptureCount
                        }
                        SystemClock.sleep(300)
                        scenario.onActivity {
                            assertEquals("Static source must not recapture continuously", count, host.nativeCaptureCount)
                            phase = 1
                            pattern.invalidate()
                        }
                        waitFor(scenario, "new actual source frame scale=$scale") { host.nativeCaptureCount > count }
                        val onB = capture("on-phase1")
                        val onGlyph = listOf(glyphEdgeEnergy(onA, bounds), glyphEdgeEnergy(onB, bounds))
                        val on = measure(onA, onB)
                        fun changePattern(fineBands: Boolean, nextPhase: Int, activeHost: StableLiquidGlassView? = null) {
                            var previous = 0
                            scenario.onActivity {
                                previous = activeHost?.nativeCaptureCount ?: 0
                                fine = fineBands
                                phase = nextPhase
                                pattern.invalidate()
                            }
                            if (activeHost != null) waitFor(scenario, "real new pattern") {
                                activeHost.nativeCaptureCount > previous
                            }
                        }
                        changePattern(true, 0, host)
                        val fineOnA = capture("on-fine-phase0")
                        changePattern(true, 1, host)
                        val fineOnB = capture("on-fine-phase1")
                        val fineOn = measure(fineOnA, fineOnB)
                        scenario.onActivity {
                            assertEquals(bounds, rect(host))
                            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.OFF)
                        }
                        changePattern(false, 0)
                        waitFor(scenario, "OFF releases actual renderer") {
                            lenses(overlay).isEmpty() && !host.glassReady && host.nativeCapturePixels == 0
                        }
                        val offA = capture("off-phase0")
                        scenario.onActivity {
                            // Same actual shell bounds, though native lens is released.
                            val pos = IntArray(2); overlay.getLocationInWindow(pos)
                            val offBounds = Rect((capsuleBounds.left + pos[0]).roundToInt(),
                                (capsuleBounds.top + pos[1]).roundToInt(),
                                (capsuleBounds.right + pos[0]).roundToInt(),
                                (capsuleBounds.bottom + pos[1]).roundToInt())
                            assertEquals(bounds, offBounds)
                        }
                        changePattern(false, 1)
                        val offB = capture("off-phase1")
                        val offGlyph = listOf(glyphEdgeEnergy(offA, bounds), glyphEdgeEnergy(offB, bounds))
                        val off = measure(offA, offB)
                        changePattern(true, 0)
                        val fineOffA = capture("off-fine-phase0")
                        changePattern(true, 1)
                        val fineOffB = capture("off-fine-phase1")
                        val fineOff = measure(fineOffA, fineOffB)
                        scenario.onActivity { showCapsule.value = false }
                        waitFor(scenario, "actual capsule removed") { lenses(overlay).isEmpty() }
                        changePattern(false, 0)
                        val rawA = capture("raw-phase0")
                        changePattern(false, 1)
                        val rawB = capture("raw-phase1")
                        val raw = measure(rawA, rawB)
                        changePattern(true, 0)
                        val fineRawA = capture("raw-fine-phase0")
                        changePattern(true, 1)
                        val fineRawB = capture("raw-fine-phase1")
                        val fineRaw = measure(fineRawA, fineRawB)
                        scenario.onActivity {
                            controlBounds = Rect(bounds)
                            noBlurControl.visibility = View.VISIBLE
                            noBlurControl.invalidate()
                        }
                        changePattern(false, 0)
                        val controlA = capture("configured-tint-no-blur-phase0")
                        changePattern(false, 1)
                        val controlB = capture("configured-tint-no-blur-phase1")
                        val control = measure(controlA, controlB)
                        changePattern(true, 0)
                        val fineControlA = capture("configured-tint-no-blur-fine-phase0")
                        changePattern(true, 1)
                        val fineControlB = capture("configured-tint-no-blur-fine-phase1")
                        val fineControl = measure(fineControlA, fineControlB)
                        log("scale=$scale glyphEdgeEnergy actualOn=$onGlyph opaqueOff=$offGlyph (raw diagnostic, not contrast gate)")
                        log("scale=$scale broad raw=$raw readyOn=$on opaqueOff=$off configuredTintNoBlur=$control")
                        log("scale=$scale fine raw=$fineRaw readyOn=$fineOn opaqueOff=$fineOff configuredTintNoBlur=$fineControl")
                        // Relational diagnostic only: actual source must switch,
                        // and ready glass must transfer more broad phase change
                        // than opaque OFF. Quantitative optical strength and
                        // broad/fine attenuation ratio remain evidence, not a
                        // calibrated acceptance threshold for this tiny ROI.
                        assertTrue("Synthetic source switched in same ROI",
                            raw.meanAbsoluteLuma > 0.0 && fineRaw.meanAbsoluteLuma > 0.0)
                        assertTrue("Ready capsule transfers more actual source change than opaque OFF",
                            on.meanAbsoluteLuma > off.meanAbsoluteLuma)
                        log("scale=$scale normalized actual broad=${on.meanAbsoluteLuma / raw.meanAbsoluteLuma} " +
                            "fine=${fineOn.meanAbsoluteLuma / fineRaw.meanAbsoluteLuma}; configuredTintNoBlur broad=" +
                            "${control.meanAbsoluteLuma / raw.meanAbsoluteLuma} fine=${fineControl.meanAbsoluteLuma / fineRaw.meanAbsoluteLuma}")
                        scenario.onActivity { noBlurControl.visibility = View.GONE }
                        scenario.onActivity {
                            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.MEDIUM)
                            showCapsule.value = true
                        }
                        waitFor(scenario, "renderer reattaches after OFF") {
                            lenses(overlay).singleOrNull()?.let { it.glassReady && it.nativeCapturePixels > 0 } == true
                        }
                        scenario.onActivity {
                            val restored = lenses(overlay).single()
                            showCapsule.value = false
                            assertTrue(restored.glassReady)
                        }
                        waitFor(scenario, "capsule removes native renderer") { lenses(overlay).isEmpty() }
                    } finally { frames.forEach { it.recycle() } }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                AppConfig.isEInkMode = oldEInk
                AppConfig.bottomBarEffectMode = oldGlassMode
                AppConfig.liquidGlassLevel = oldGlassLevel
                UiDesignPreferences.write(app, oldDesign)
                UiDesignPreferences.writeGlassBlur(app, oldBlur)
            }
            if (oldScale == "null") shell("settings delete global animator_duration_scale")
            else shell("settings put global animator_duration_scale $oldScale")
            assertEquals(oldScale, shell("settings get global animator_duration_scale"))
            cover.delete()
        }
    }
}
