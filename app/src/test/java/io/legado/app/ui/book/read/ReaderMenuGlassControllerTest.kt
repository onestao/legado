package io.legado.app.ui.book.read

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.unit.IntSize
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.NativeGlassCaptureDiagnostics
import io.legado.app.ui.widget.StableGlassRenderer
import io.legado.app.ui.widget.StableLiquidGlassView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual attached native hosts; recorder checks admission/lifecycle calls, not GPU pixels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderMenuGlassControllerTest {
    @Test fun releasesBeforeReallocatingAndRejectsOversizeWithoutChangingDefault() {
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val controller = ReaderMenuGlassController()
        try {
            val activity = owner.get()
            val root = FrameLayout(activity)
            val source = FrameLayout(activity)
            val top = StableLiquidGlassView(activity)
            val bottom = StableLiquidGlassView(activity)
            val defaultHost = StableLiquidGlassView(activity)
            var budget = 1_200_000
            val admitted = mutableMapOf<StableLiquidGlassView, Int>()
            val configured = mutableMapOf<StableLiquidGlassView, Pair<Long, Int>>()
            val revisions = mutableMapOf<StableLiquidGlassView, Pair<Long?,Long?>>()
            val recordings = mutableMapOf<StableLiquidGlassView, Pair<Int,Int>>()
            val currentGeometry = mutableSetOf<StableLiquidGlassView>()
            for (host in listOf(top, bottom, defaultHost)) {
                host.hardwareAvailable = { true }
                host.rendererFactory = { ctx, _ -> object : StableGlassRenderer {
                    override val view = View(ctx)
                    override val capturePixels get() = recordings[host]?.first ?: 0
                    override val captureCount get() = recordings[host]?.second ?: 0
                    override fun hasCurrentReaderOpeningRecording(expectedSource: ViewGroup) =
                        expectedSource === source && host in currentGeometry
                    override val captureDiagnostics: NativeGlassCaptureDiagnostics?
                        get() = revisions[host]?.let { NativeGlassCaptureDiagnostics(it.first,it.second,0,0,0) }
                    override fun configureCapture(intervalMs: Long, pixelBudget: Int) {
                        configured[host] = intervalMs to pixelBudget
                    }
                    override fun init(sourceGroup: ViewGroup) {
                        assertSame(source, sourceGroup)
                        if (host !== defaultHost) {
                            admitted[host] = checkNotNull(configured[host]).second
                            assertTrue(admitted.values.sum() <= budget)
                        }
                    }
                    override fun updateParameters() = Unit
                    override fun release() { admitted.remove(host) }
                } }
            }
            root.addView(source, FrameLayout.LayoutParams(1200, 1500))
            root.addView(top, FrameLayout.LayoutParams(1000, 400, Gravity.TOP))
            root.addView(bottom, FrameLayout.LayoutParams(1000, 750, Gravity.BOTTOM))
            root.addView(defaultHost, FrameLayout.LayoutParams(100, 100))
            activity.setContentView(root)
            fun settle() {
                root.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1500, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 1200, 1500)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            }
            settle()
            val attachInfo = ReflectionHelpers.getField<Any>(root, "mAttachInfo")
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE)
            root.dispatchWindowVisibilityChanged(View.VISIBLE)
            controller.register(ReaderMenuGlassSlot.TOP, top)
            controller.register(ReaderMenuGlassSlot.BOTTOM, bottom)
            // Already laid-out passive hosts while the real opening still
            // awaits both measured regions must not create any renderer.
            controller.configure(source,UiGlassBlurStrength.MEDIUM,
                ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,IntSize(1000,750),
                    UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            settle()
            assertTrue(top.width>0&&top.height>0&&bottom.width>0&&bottom.height>0)
            assertEquals(0,top.childCount)
            assertEquals(0,bottom.childCount)
            assertFalse(top.glassReady)
            assertFalse(bottom.glassReady)
            assertTrue(admitted.isEmpty())
            assertTrue(configured.isEmpty())
            val topSize=IntSize(1000,400);val bottomSize=IntSize(1000,750)
            val early=ReaderMenuGlassPlan.allocateAdaptive(topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM)
            assertTrue(controller.hasOpeningMeasuredHosts(early,topSize,bottomSize))
            assertFalse(controller.hasOpeningCurrentPlan(source,early,topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            assertFalse(controller.hasOpeningMeasuredHosts(early,IntSize(999,400),bottomSize))
            assertFalse(controller.hasOpeningMeasuredHosts(early,topSize,IntSize.Zero))
            assertFalse(controller.hasOpeningMeasuredHosts(ReaderMenuGlassPlan(),topSize,bottomSize))
            assertTrue(admitted.isEmpty()&&configured.isEmpty())
            fun configure(strength: UiGlassBlurStrength, bottomHeight: Int) {
                budget = strength.capturePixels
                controller.configure(source, strength, ReaderMenuGlassPlan.allocate(true,
                    IntSize(1000, 400), IntSize(1000, bottomHeight), strength))
                settle()
            }
            configure(UiGlassBlurStrength.MEDIUM, 750)
            val current = ReaderMenuGlassPlan.allocate(true,topSize,bottomSize,UiGlassBlurStrength.MEDIUM)
            assertTrue(controller.hasOpeningCurrentPlan(source,current,topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            assertFalse(controller.hasOpeningCurrentPlan(source,early,topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            assertFalse(controller.hasOpeningCurrentPlan(root,current,topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            assertFalse(controller.hasOpeningCurrentPlan(source,current,IntSize(999,400),bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.MEDIUM))
            assertFalse(controller.hasOpeningCurrentPlan(source,current,topSize,bottomSize,
                UiGlassBlurStrength.MEDIUM,UiGlassBlurStrength.LOW))
            assertTrue(top.glassReady)
            assertTrue(bottom.glassReady)
            assertEquals(1_150_000, admitted.values.sum())
            assertFalse(controller.hasOpeningMeasuredHosts(early,topSize,bottomSize))
            assertEquals(67L to 750_000, configured[bottom])
            // First presentation is stricter than ordinary live readiness:
            // missing / throttled / wrong-source receipts cannot reveal it.
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.TOP,source))
            revisions[top] = 5L to 4L
            assertTrue(controller.isReady(ReaderMenuGlassSlot.TOP))
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.TOP,source))
            revisions[top] = 5L to 5L
            assertEquals(5L,controller.currentRevision(ReaderMenuGlassSlot.TOP,source))
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            recordings[top] = 4 to 1
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            currentGeometry.add(top)
            assertEquals(ReaderMenuOpeningRecording(5L,4,1),
                controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,root))
            currentGeometry.remove(top)
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            currentGeometry.add(top)
            recordings[top] = 400001 to 1
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            recordings[top] = 4 to 0
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            recordings[top] = 4 to 1
            revisions[top] = 6L to 5L
            assertNull(controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,source))
            revisions[top] = 5L to 5L
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.TOP,root))
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.TOP,null))
            revisions[bottom] = (null as Long?) to 5L
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.BOTTOM,source))
            configure(UiGlassBlurStrength.LOW, 750)
            assertFalse(top.glassReady)
            assertTrue(bottom.glassReady)
            assertEquals(750_000, admitted.values.sum())
            assertEquals(100L to 750_000, configured[bottom])
            assertNull(controller.currentRevision(ReaderMenuGlassSlot.TOP,source))
            revisions[bottom] = 6L to 6L
            assertEquals(6L,controller.currentRevision(ReaderMenuGlassSlot.BOTTOM,source))

            bottom.layoutParams = FrameLayout.LayoutParams(1000, 900, Gravity.BOTTOM)
            settle()
            assertFalse(bottom.glassReady)
            assertEquals("OVER_BUDGET", bottom.readerMenuCaptureStatus())
            assertTrue(admitted.isEmpty())
            configure(UiGlassBlurStrength.LOW, 900)
            assertTrue(top.glassReady)
            assertFalse(bottom.glassReady)
            assertEquals(400_000, admitted.values.sum())
            defaultHost.setCapturePolicy(50L, 1_600_000)
            defaultHost.bind(source)
            settle()
            assertTrue(defaultHost.glassReady)
            assertEquals(50L to 600_000, configured[defaultHost])
            // Changing only reader opacity to 100% retains strength but
            // immediately releases every actual reader-menu renderer lease.
            controller.configure(source, UiGlassBlurStrength.LOW,
                ReaderMenuGlassPlan.allocate(false, IntSize(1000, 400),
                    IntSize(1000, 900), UiGlassBlurStrength.LOW, ReaderMenuGlassReason.SOLID_OPACITY))
            settle()
            assertTrue(admitted.isEmpty())
            assertFalse(top.glassReady)
            assertFalse(bottom.glassReady)
            assertTrue(defaultHost.glassReady)
            configure(UiGlassBlurStrength.LOW, 900)
            assertTrue(top.glassReady)
            assertEquals(400_000, admitted.values.sum())
            configure(UiGlassBlurStrength.OFF, 900)
            assertTrue(admitted.isEmpty())
            assertFalse(top.glassReady)
            assertFalse(bottom.glassReady)
            assertTrue(defaultHost.glassReady)
        } finally {
            controller.clear()
            owner.pause().stop().destroy()
        }
    }
}
