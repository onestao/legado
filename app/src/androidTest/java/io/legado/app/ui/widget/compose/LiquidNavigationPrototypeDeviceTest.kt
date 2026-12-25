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
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.widget.StableLiquidGlassView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * G0 only: a real hardware-window, one raw cache, one moving consumer.
 * Not wired to production navigation. Test-only touch owner (no fake page/route).
 * Material model inspired by Apache-2.0 Kyant catalog LiquidBottomTabs,
 * tag 1.0.6 / 896a94a3ade1cc1a940b92365f942a34971fecda: real variable lens,
 * chromatic aberration, directional highlight, shadows, bounded velocity stretch.
 * No copied catalog gesture/duplicate content row. No external service or user data.
 */
@RunWith(AndroidJUnit4::class)
class LiquidNavigationPrototypeDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val density get() = app.resources.displayMetrics.density
    private val output = File(app.filesDir, "visual-device-instrumentation/g0").apply { mkdirs() }
    private val metrics get() = File(output, "metrics.txt")

    private class RawBackdrop(private val host: StableLiquidGlassView, private val consumer: View,
        private val state: State) : Backdrop {
        override val isCoordinatesDependent = true
        var successfulDraws = 0
            private set
        var refusedDraws = 0
            private set
        var invalidCoverageChecks = 0
            private set
        var lastDrawEffectPass = 0
            private set
        var lastDrawChromatic: Boolean? = null
            private set
        override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
            layerBlock: (GraphicsLayerScope.() -> Unit)?) {
            // G0 uses physical layout size and offset, not a transformed layer.
            // Validate actual affine basis as well as the source's own coverage guard.
            if (coordinates?.isAttached != true || layerBlock != null) {
                refusedDraws++
                return
            }
            val p = coordinates.localToWindow(Offset.Zero)
            val x = coordinates.localToWindow(Offset(coordinates.size.width.toFloat(), 0f))
            val y = coordinates.localToWindow(Offset(0f, coordinates.size.height.toFloat()))
            if (abs(x.x - p.x - coordinates.size.width) > .5f || abs(x.y - p.y) > .5f ||
                abs(y.y - p.y - coordinates.size.height) > .5f || abs(y.x - p.x) > .5f) {
                refusedDraws++
                return
            }
            val canvas = drawContext.canvas.nativeCanvas
            if (host.drawCachedRawBackdrop(canvas, consumer, p.x, p.y,
                    coordinates.size.width, coordinates.size.height)) {
                successfulDraws++
                // Record the actual effect callback generation associated with
                // this real successful local sample, never a hypothetical frame.
                lastDrawEffectPass = state.effectPasses
                lastDrawChromatic = state.lastEffectChromatic
                if (invalidCoverageChecks == 0) {
                    // Actual same-window hardware record, invalid extent must be
                    // refused without traversing the source or changing capture.
                    val before = host.nativeCaptureCount
                    check(!host.drawCachedRawBackdrop(canvas, consumer, p.x-10_000f, p.y, 4,4))
                    check(!host.drawCachedRawBackdrop(canvas, consumer, p.x, p.y, 500,500))
                    check(before == host.nativeCaptureCount)
                    invalidCoverageChecks=2
                }
            } else refusedDraws++
        }
    }

    private class State {
        var enabled by mutableStateOf(true)
        var ready by mutableStateOf(false)
        var chromatic by mutableStateOf(true)
        var pressed by mutableStateOf(false)
        var center by mutableFloatStateOf(1f / 6f)
        var speed by mutableFloatStateOf(0f)
        var angle by mutableFloatStateOf(45f)
        var selected = 0
        var commits = 0
        var cancels = 0
        var lastProgress = 0f
        var lastCenter = 1f / 6f
        var lensRect = Rect()
        // Plain diagnostic fields only; a draw/effect must not mutate snapshot state.
        var effectPasses = 0
        var lastEffectChromatic: Boolean? = null
        var lastLocalDrawChromatic: Boolean? = null
    }

    // Actual Android MotionEvents, one owner in the isolated fixture. No
    // production gesture arbitration implied by this harness.
    private class TouchOwner(private val state: State) : View.OnTouchListener {
        private var pointer = -1
        private var tracker: VelocityTracker? = null
        private var downX = 0f
        private var downY = 0f
        private var previousX = 0f
        private var cancelled = false
        private fun restore(cancel: Boolean) {
            if (cancel) state.cancels++
            state.center = (state.selected + .5f) / 3f
            state.speed = 0f
            state.pressed = false
            tracker?.recycle()
            tracker = null
            pointer = -1
            cancelled = false
        }
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (!state.enabled) {
                if (pointer >= 0) restore(true)
                return false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (pointer >= 0) restore(true)
                    pointer = event.getPointerId(0)
                    tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    downX = event.x
                    downY = event.y
                    previousX = event.x
                    state.pressed = true
                    state.speed = 0f
                    state.center = (event.x / v.width).coerceIn(0f, 1f)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelled = true
                    restore(true)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (pointer >= 0) restore(true)
                    return true
                }
            }
            if (pointer < 0) return true
            val index = event.findPointerIndex(pointer)
            if (index < 0) {
                restore(true)
                return true
            }
            val x = event.getX(index)
            val y = event.getY(index)
            val slop = ViewConfiguration.get(v.context).scaledTouchSlop
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (abs(y - downY) > slop && abs(y - downY) > abs(x - downX))
                        cancelled = true
                    if (cancelled) {
                        restore(true)
                        return true
                    }
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    state.speed = ((tracker?.getXVelocity(pointer) ?: 0f) / (v.width * 3f))
                        .coerceIn(-1f, 1f)
                    state.center = (x / v.width).coerceIn(0f, 1f)
                    if (abs(x - previousX) > .5f)
                        state.angle = (atan2(y - v.height / 2f, x - previousX) * 180f / PI).toFloat()
                    previousX = x
                }
                MotionEvent.ACTION_UP -> {
                    val valid = !cancelled && x >= 0 && x < v.width && y >= 0 && y < v.height
                    if (valid) {
                        val target = (3f * x / v.width).toInt().coerceIn(0, 2)
                        if (target != state.selected) {
                            state.selected = target
                            state.commits++
                        }
                    }
                    restore(!valid)
                }
            }
            return true
        }
    }

    @Composable
    private fun FixtureLens(state: State, host: StableLiquidGlassView, onBackdrop: (RawBackdrop) -> Unit) {
        Box(Modifier.fillMaxSize()) {
            if (state.enabled && state.ready) {
                val view = LocalView.current
                val source = remember(host, view, state) { RawBackdrop(host, view, state).also(onBackdrop) }
                // 1.0.6 updates the GraphicsLayer effect in observeReads but
                // does not explicitly invalidate a static consumer's draw node.
                // Capture the toggle in this *local* composition and observe it
                // in the local draw scope; no new root capture or timer.
                val chromaticMode = state.chromatic
                val progress by animateFloatAsState(if (state.pressed) 1f else 0f,
                    spring(dampingRatio = .78f, stiffness = 490f), label = "G0 pressure")
                val position by animateFloatAsState(state.center,
                    animationSpec = if (state.pressed) snap() else spring(dampingRatio=.79f, stiffness=440f),
                    label = "G0 release position")
                val p = progress.coerceIn(0f, 1f)
                val velocity = abs(state.speed) * p
                // Animate actual bounded geometry. No scaled/translated texture transform.
                val w = (86f * (1f + .14f * p + .06f * velocity)).dp
                val h = (42f * (1f + .12f * p - .03f * velocity)).dp
                val x = (300.dp * position.coerceIn(0f,1f) - w / 2f).coerceIn(0.dp, 300.dp - w)
                val y = (64.dp - h) / 2f
                val shape = RoundedCornerShape(50)
                Box(Modifier.offset(x, y).size(w, h)
                    .onGloballyPositioned {
                        val pos = it.localToWindow(Offset.Zero)
                        state.lensRect = Rect(pos.x.roundToInt(), pos.y.roundToInt(),
                            (pos.x + it.size.width).roundToInt(), (pos.y + it.size.height).roundToInt())
                    }
                    .drawWithContent {
                        val requested = state.chromatic
                        drawContent()
                        state.lastLocalDrawChromatic = requested
                    }
                    .drawBackdrop(
                        backdrop = source,
                        shape = { shape },
                        effects = {
                            // Same genuine 1.0.6 pressure-driven optical effect as catalog.
                            val amount = progress.coerceIn(0f, 1f)
                            lens(10.dp.toPx() * amount, 14.dp.toPx() * amount,
                                chromaticAberration = chromaticMode)
                            if (amount > 0f && renderEffect != null && size.width.isFinite() &&
                                size.height.isFinite() && size.width > 0f && size.height > 0f) {
                                state.effectPasses++
                                state.lastEffectChromatic = chromaticMode
                            }
                        },
                        highlight = {
                            Highlight.Default.copy(alpha = .18f + .82f * progress.coerceIn(0f, 1f),
                                style = HighlightStyle.Default(angle = state.angle))
                        },
                        shadow = { Shadow(radius = 8.dp, alpha = progress.coerceIn(0f, 1f)) },
                        innerShadow = {
                            InnerShadow(radius = 6.dp * progress.coerceIn(0f, 1f),
                                alpha = progress.coerceIn(0f, 1f))
                        }
                        // No tint surface: a refused raw sample must not be disguised.
                    ))
                SideEffect { state.lastProgress = p; state.lastCenter=position }
            }
        }
    }

    private fun waitFor(scenario: ActivityScenario<AudioResourceManagementActivity>, label: String,
        predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ok = false
            scenario.onActivity { ok = predicate() }
            if (ok) return
            SystemClock.sleep(60)
        }
        fail("G0 did not reach $label")
    }

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String): Bitmap {
        lateinit var window: Window
        var width = 0
        var height = 0
        scenario.onActivity {
            window = it.window
            assertTrue(window.decorView.isHardwareAccelerated)
            width = window.decorView.width
            height = window.decorView.height
        }
        assertTrue(width > 0 && height > 0)
        inst.waitForIdleSync()
        SystemClock.sleep(120)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue(done.await(8, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        File(output, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return bitmap
    }

    private fun chroma(bitmap: Bitmap, rect: Rect): Int {
        // Only inner lens pixels, skip antialiasing/background corners.
        var pixels = 0
        for (y in rect.top + 3 until rect.bottom - 3) for (x in rect.left + 3 until rect.right - 3) {
            val c = bitmap.getPixel(x, y)
            val r = android.graphics.Color.red(c)
            val g = android.graphics.Color.green(c)
            val b = android.graphics.Color.blue(c)
            if (maxOf(r,g,b) - minOf(r,g,b) >= 9) pixels++
        }
        return pixels
    }

    private fun pixelDifference(first: Bitmap, second: Bitmap, rect: Rect): Double {
        var delta = 0L
        var samples = 0
        for (y in rect.top + 4 until rect.bottom - 4 step 2) for (x in rect.left + 4 until rect.right - 4 step 2) {
            val a = first.getPixel(x,y)
            val b = second.getPixel(x,y)
            delta += abs(android.graphics.Color.red(a) - android.graphics.Color.red(b))
            delta += abs(android.graphics.Color.green(a) - android.graphics.Color.green(b))
            delta += abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))
            samples += 3
        }
        return delta.toDouble() / samples.coerceAtLeast(1)
    }

    private fun note(text: String) { metrics.appendText("$text\n"); android.util.Log.i("LegadoG0",text) }

    @Test fun nativeRawCacheDrivesRealInteractiveKyantLens() {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue("G0 requires API33+ hardware, no skipped/emulated bitmap proof", Build.VERSION.SDK_INT >= 33)
        metrics.writeText("")
        val state = State()
        lateinit var source: FrameLayout
        lateinit var pattern: View
        lateinit var host: StableLiquidGlassView
        lateinit var touch: View
        var adapter: RawBackdrop? = null
        var phase = 0
        ActivityScenario.launch<AudioResourceManagementActivity>(
            Intent(app, AudioResourceManagementActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val root = FrameLayout(activity)
                source = FrameLayout(activity)
                pattern = object : View(activity) {
                    private val paint = Paint()
                    override fun onDraw(canvas: AndroidCanvas) {
                        // Dense neutral vertical stripes: the only RGB effect should come from optics.
                        val stripe = (7f * density).coerceAtLeast(5f)
                        var i = 0
                        while (i * stripe < width) {
                            paint.color = if ((i + phase) % 2 == 0) android.graphics.Color.BLACK
                                else android.graphics.Color.WHITE
                            canvas.drawRect(i * stripe, 0f, (i + 1) * stripe, height.toFloat(), paint)
                            i++
                        }
                    }
                }
                source.addView(pattern, FrameLayout.LayoutParams(-1, -1))
                root.addView(source, FrameLayout.LayoutParams(-1, -1))
                val overlay = FrameLayout(activity)
                val lp = FrameLayout.LayoutParams((300 * density).roundToInt(),
                    (64 * density).roundToInt(), Gravity.CENTER)
                root.addView(overlay, lp)
                host = StableLiquidGlassView(activity).apply {
                    setCapturePolicy(67L, 600_000)
                    setCornerRadius(30 * density)
                    setBlurRadius(2 * density)
                    setRefractionHeight(5 * density)
                    setRefractionOffset(6 * density)
                    setTintAlpha(.08f)
                    setDispersion(0f)
                    onGlassReadyChanged = { state.ready = it }
                }
                overlay.addView(host, FrameLayout.LayoutParams(-1,-1))
                overlay.addView(ComposeView(activity).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                    setContent { FixtureLens(state, host) { adapter = it } }
                }, FrameLayout.LayoutParams(-1,-1))
                touch = View(activity).apply { setOnTouchListener(TouchOwner(state)) }
                overlay.addView(touch, FrameLayout.LayoutParams(-1,-1))
                activity.setContentView(root)
                host.bind(source)
                state.ready = host.glassReady
            }
            waitFor(scenario, "shared raw cache and real Kyant recording") {
                host.glassReady && host.nativeCapturePixels > 0 && adapter?.invalidCoverageChecks == 2 &&
                    (adapter?.successfulDraws ?: 0) > 0 &&
                    state.lensRect.width() > 0
            }
            snapshot(scenario,"initial").recycle()
            scenario.onActivity {
                val before = host.nativeCaptureCount
                val scratch = Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
                try {
                    assertFalse("Software Canvas never samples RenderNode or crashes",
                        host.drawCachedRawBackdrop(AndroidCanvas(scratch),touch,0f,0f,4,4))
                    assertEquals(before,host.nativeCaptureCount)
                } finally { scratch.recycle() }
            }
            SystemClock.sleep(220)
            var rawCount=0; var lensDraws=0
            lateinit var initialRect: Rect
            var rawPixels = 0
            scenario.onActivity {
                assertEquals(host.width * host.height, host.nativeCapturePixels)
                rawPixels = host.nativeCapturePixels
                assertTrue(rawPixels <= 600_000 && rawPixels < source.width * source.height)
                rawCount=host.nativeCaptureCount
                lensDraws=adapter!!.successfulDraws
                initialRect=Rect(state.lensRect)
            }
            SystemClock.sleep(300)
            scenario.onActivity {
                assertEquals("No idle raw capture",rawCount,host.nativeCaptureCount)
                assertEquals("No idle lens draw",lensDraws,adapter!!.successfulDraws)
            }
            var downTime = 0L
            fun event(action: Int, fraction: Float, heightFraction: Float = .5f) {
                var x=0f; var y=0f
                scenario.onActivity {
                    val xy=IntArray(2); touch.getLocationOnScreen(xy)
                    x=xy[0]+touch.width*fraction; y=xy[1]+touch.height*heightFraction
                }
                val now=SystemClock.uptimeMillis()
                if(action==MotionEvent.ACTION_DOWN) downTime=now
                MotionEvent.obtain(downTime,now,action,x,y,0).also {
                    try { inst.sendPointerSync(it) } finally { it.recycle() }
                }
            }
            event(MotionEvent.ACTION_DOWN, .18f)
            waitFor(scenario,"actual press geometry") { state.pressed && state.lastProgress > .98f &&
                state.lensRect.width() > initialRect.width() }
            snapshot(scenario,"down").recycle()
            var firstAngle = 0f
            event(MotionEvent.ACTION_MOVE,.40f,.35f)
            scenario.onActivity { firstAngle=state.angle }
            event(MotionEvent.ACTION_MOVE,.58f,.65f)
            waitFor(scenario,"follow pointer, physical lens move") {
                state.lensRect.centerX() > initialRect.centerX() + initialRect.width()/2 && state.pressed
            }
            scenario.onActivity {
                assertTrue("Actual pointer movement changes directional light",abs(state.angle-firstAngle)>10f)
            }
            // Freeze pointer; compare exactly the same geometry/lighting with genuine
            // shader dispersion disabled and enabled. A tint/outline cannot pass this gate.
            waitFor(scenario,"steady pressed lens before optical comparison") {
                state.pressed && state.lastProgress >= .9999f &&
                    abs(state.lastCenter-state.center) < .0001f
            }
            lateinit var r:Rect
            scenario.onActivity {
                r=Rect(state.lensRect)
                assertTrue(r.width()*r.height()<=120_000)
                assertEquals(0,state.commits)
            }
            fun captureRealChromaticMode(requested: Boolean, name: String): Bitmap {
                var beforeDraws=0
                var beforeEffects=0
                scenario.onActivity {
                    assertEquals(r,state.lensRect)
                    assertEquals(rawCount,host.nativeCaptureCount)
                    assertNotEquals("Mode must actually change", requested,state.chromatic)
                    beforeDraws=adapter!!.successfulDraws
                    beforeEffects=state.effectPasses
                    state.chromatic=requested
                }
                try {
                    waitFor(scenario,"new local hardware sample with chromatic=$requested") {
                        state.lensRect==r && state.pressed && state.lastProgress>=.9999f &&
                            state.effectPasses>beforeEffects && state.lastEffectChromatic==requested &&
                            state.lastLocalDrawChromatic==requested &&
                            adapter!!.successfulDraws>beforeDraws &&
                            adapter!!.lastDrawEffectPass==state.effectPasses &&
                            adapter!!.lastDrawChromatic==requested
                    }
                } catch (failure: AssertionError) {
                    scenario.onActivity {
                        note("FAILED optical mode=$requested effects=$beforeEffects->${state.effectPasses} applied=${state.lastEffectChromatic} local=${state.lastLocalDrawChromatic} samples=$beforeDraws->${adapter!!.successfulDraws} sampledMode=${adapter!!.lastDrawChromatic} sampledGeneration=${adapter!!.lastDrawEffectPass} expectedGeometry=$r actualGeometry=${state.lensRect} rawCaptures=${host.nativeCaptureCount}")
                    }
                    throw failure
                }
                val pixels=snapshot(scenario,name)
                try {
                    scenario.onActivity {
                        assertEquals("No geometry change allowed in optical A/B",r,state.lensRect)
                        assertEquals("Mode changes cannot recapture the raw source",rawCount,host.nativeCaptureCount)
                        assertEquals("Actual applied shader mode",requested,state.lastEffectChromatic)
                        assertEquals("Applied mode for the actual sampled draw",requested,adapter!!.lastDrawChromatic)
                        assertEquals(state.effectPasses,adapter!!.lastDrawEffectPass)
                        assertTrue(adapter!!.successfulDraws>beforeDraws)
                        note("actual optical mode=$requested effects=$beforeEffects->${state.effectPasses} samples=$beforeDraws->${adapter!!.successfulDraws} rawCaptures=$rawCount fixedGeometry=$r")
                    }
                } catch (failure: Throwable) {
                    pixels.recycle()
                    throw failure
                }
                return pixels
            }
            val noChroma=captureRealChromaticMode(false,"drag-no-dispersion")
            try {
                val chromatic=captureRealChromaticMode(true,"drag-dispersion")
                try {
                    scenario.onActivity { assertEquals(r,state.lensRect) }
                    val a=chroma(noChroma,r);val b=chroma(chromatic,r)
                    note("optical RGB pixels neutral=$a dispersion=$b delta=${pixelDifference(noChroma,chromatic,r)} lens=${r.width()}x${r.height()}")
                    assertTrue("True chromatic edge pixels (not static colored tint)",b>=a+8)
                    assertTrue("Same geometry genuine shader changes compositor pixels",
                        pixelDifference(noChroma,chromatic,r) > .05)
                } finally { chromatic.recycle() }
            } finally { noChroma.recycle() }
            event(MotionEvent.ACTION_UP,.58f)
            waitFor(scenario,"single release and spring settle") { state.commits==1 && !state.pressed &&
                state.lastProgress<.02f && abs(state.lastCenter-.5f)<.002f && state.selected==1 }
            snapshot(scenario,"released").recycle()
            scenario.onActivity {
                assertEquals("Gesture only samples existing raw cache",rawCount,host.nativeCaptureCount)
                assertEquals(1,state.commits)
            }
            event(MotionEvent.ACTION_DOWN,.55f)
            waitFor(scenario,"second press") { state.pressed && state.lastProgress>.95f }
            event(MotionEvent.ACTION_MOVE,.81f,.4f)
            snapshot(scenario,"cancel-before").recycle()
            event(MotionEvent.ACTION_CANCEL,.81f)
            waitFor(scenario,"cancel backs out without route") { !state.pressed && state.lastProgress<.02f && abs(state.lastCenter-.5f)<.002f && state.cancels==1 }
            val beforeSource=snapshot(scenario,"cancel-after")
            try {
                lateinit var lensRegion: Rect
                var beforeDraws=0
                scenario.onActivity {
                    assertEquals(1,state.commits); assertEquals(1,state.selected)
                    assertEquals(rawCount,host.nativeCaptureCount)
                    lensRegion=Rect(state.lensRect)
                    beforeDraws=adapter!!.successfulDraws
                    phase=1;pattern.invalidate()
                }
                waitFor(scenario,"new source generation reaches same consumer") {
                    host.nativeCaptureCount>rawCount && adapter!!.successfulDraws>beforeDraws
                }
                val updated=snapshot(scenario,"source-inverted")
                try {
                    val delta=pixelDifference(beforeSource,updated,lensRegion)
                    note("Shared raw source inversion pixel delta=$delta")
                    assertTrue("Actual lens tracks changed source pixels",delta>=10)
                } finally { updated.recycle() }
            } finally { beforeSource.recycle() }
            SystemClock.sleep(180)
            scenario.onActivity {
                rawCount=host.nativeCaptureCount
                lensDraws=adapter!!.successfulDraws
            }
            SystemClock.sleep(280)
            scenario.onActivity {
                assertEquals(rawCount,host.nativeCaptureCount)
                assertEquals(lensDraws,adapter!!.successfulDraws)
                state.enabled=false;host.bind(null);host.visibility=View.GONE
                assertFalse(host.glassReady);assertEquals(0,host.nativeCapturePixels)
            }
            snapshot(scenario,"off").recycle()
            val finalDraws=adapter!!.successfulDraws
            SystemClock.sleep(350)
            scenario.onActivity {
                assertEquals("OFF does not redraw lens",finalDraws,adapter!!.successfulDraws)
                assertEquals(0,host.nativeCapturePixels)
                note("rawPixels=$rawPixels sourcePixels=${source.width*source.height} captures=$rawCount actualKyantDraws=$finalDraws refusedDraws=${adapter!!.refusedDraws} commits=${state.commits} cancels=${state.cancels} PASS")
            }
        }
    }
}
