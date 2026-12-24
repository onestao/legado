package io.legado.app.ui.widget

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.qmdeve.liquidglass.Config
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import splitties.init.injectAsAppCtx
import java.time.Duration

/**
 * Real Android View attachment, visibility and frame callbacks. An injected recording renderer
 * checks exactly how many calls reach the native library; this test does not prove GPU rendering.
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [35], application = Application::class, manifest = RoboConfig.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class StableLiquidGlassLifecycleTest {
    private class Recorder(override val view: View, val config: Config) : StableGlassRenderer {
        var initializations = 0
        var updates = 0
        var source: ViewGroup? = null
        override fun init(source: ViewGroup) {
            this.source = source
            initializations++
        }
        override fun updateParameters() { updates++ }
    }

    @Test fun batchedUpdatesHiddenDetachAndFreshRebind() {
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get()
            val root = FrameLayout(activity)
            val source = FrameLayout(activity)
            val host = StableLiquidGlassView(activity)
            val renderers = mutableListOf<Recorder>()
            val ready = mutableListOf<Boolean>()
            host.rendererFactory = { ctx, config -> Recorder(View(ctx), config).also(renderers::add) }
            // Exercise an explicit software fallback, then simulate only the hardware
            // capability gate so the fake renderer can validate Android lifecycle.
            host.hardwareAvailable = { false }
            host.onGlassReadyChanged = { ready += it }
            root.addView(source, FrameLayout.LayoutParams(360, 600))
            root.addView(host, FrameLayout.LayoutParams(220, 50))
            activity.setContentView(root)
            fun settle() {
                root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 360, 600)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            }
            settle()
            // Robolectric's headless Activity has attached, shown children but reports
            // AttachInfo.mWindowVisibility=GONE even after setup(). Emulate the actual
            // WindowManager visibility transition for this fixture (not a production override).
            val attachInfo = ReflectionHelpers.getField<Any>(root, "mAttachInfo")
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE)
            root.dispatchWindowVisibilityChanged(View.VISIBLE)
            assertEquals(View.VISIBLE, source.windowVisibility)
            assertEquals(View.VISIBLE, host.windowVisibility)
            host.bind(source)
            settle()
            assertFalse(host.glassReady)
            assertTrue(renderers.isEmpty())
            host.hardwareAvailable = { true }
            root.viewTreeObserver.dispatchOnGlobalLayout()
            settle()
            assertTrue("host=(attached=${host.isAttachedToWindow}, shown=${host.isShown}, vis=${host.windowVisibility}, ${host.width}x${host.height}, token=${host.windowToken}) source=(attached=${source.isAttachedToWindow}, shown=${source.isShown}, vis=${source.windowVisibility}, ${source.width}x${source.height}, token=${source.windowToken}) observers=${host.observingSourceLayout} renderers=${renderers.size}", host.glassReady)
            assertTrue(host.observingSourceLayout)
            assertEquals(1, renderers.size)
            repeat(5) { root.viewTreeObserver.dispatchOnGlobalLayout() }
            assertEquals(1, renderers.size)
            val first = renderers.first()
            assertSame(source, first.source)
            assertEquals(1, first.initializations)
            val before = first.updates
            host.setTintAlpha(.2f)
            host.setTintAlpha(.3f)
            host.setDispersion(.14f)
            host.setTintColorRed(.60f)
            host.bind(source)
            settle()
            assertEquals(before + 1, first.updates)
            assertEquals(.30f, first.config.TINT_ALPHA, .001f)
            assertEquals(.14f, first.config.DISPERSION, .001f)
            host.setTintAlpha(.3f)
            host.bind(source)
            settle()
            assertEquals(before + 1, first.updates)

            // Pending config from old instance must never reach the hidden renderer.
            host.setTintAlpha(.4f)
            host.visibility = View.GONE
            settle()
            assertFalse(host.glassReady)
            assertFalse(host.observingSourceLayout)
            assertEquals(before + 1, first.updates)
            assertNull(first.view.parent)
            host.setTintAlpha(.5f)
            host.visibility = View.VISIBLE
            settle()
            assertTrue(host.glassReady)
            assertEquals(2, renderers.size)
            assertEquals(.5f, renderers.last().config.TINT_ALPHA, .001f)

            source.visibility = View.INVISIBLE
            root.viewTreeObserver.dispatchOnGlobalLayout()
            settle()
            assertFalse(host.glassReady)
            assertNull(renderers.last().view.parent)
            source.visibility = View.VISIBLE
            root.viewTreeObserver.dispatchOnGlobalLayout()
            settle()
            assertTrue(host.glassReady)
            assertEquals(3, renderers.size)

            root.removeView(source)
            settle()
            assertFalse(host.glassReady)
            assertNull(renderers.last().view.parent)
            root.addView(source, 0, FrameLayout.LayoutParams(360, 600))
            settle()
            assertTrue(host.glassReady)
            assertEquals(4, renderers.size)
            host.dispatchWindowVisibilityChanged(View.INVISIBLE)
            repeat(5) { root.viewTreeObserver.dispatchOnGlobalLayout() }
            settle()
            assertFalse(host.glassReady)
            assertFalse(host.observingSourceLayout)
            assertEquals(4, renderers.size)
            host.dispatchWindowVisibilityChanged(View.VISIBLE)
            settle()
            assertTrue(host.glassReady)
            assertTrue(host.observingSourceLayout)
            assertEquals(5, renderers.size)
            host.bind(null)
            settle()
            assertFalse(host.glassReady)
            assertNull(renderers.last().view.parent)
            // A source containing host must not recursively capture host.
            host.bind(root)
            settle()
            assertFalse(host.glassReady)
            assertEquals(5, renderers.size)
            host.bind(source)
            settle()
            assertTrue(host.glassReady)
            assertEquals(6, renderers.size)
            root.removeView(host)
            settle()
            assertFalse(host.glassReady)
            assertFalse(host.observingSourceLayout)
            assertNull(renderers.last().view.parent)
            assertEquals(listOf(true, false, true, false, true, false, true, false, true, false, true, false), ready)
        } finally {
            owner.pause().stop().destroy()
        }
    }
}
