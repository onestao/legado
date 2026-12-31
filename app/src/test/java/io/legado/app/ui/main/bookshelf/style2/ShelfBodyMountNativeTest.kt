package io.legado.app.ui.main.bookshelf.style2

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Actual native parent/ComposeView attachment; A separately tests real viewport receipts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ShelfBodyMountNativeTest {
    @Test fun sameActualBodyOnlyMountsOnAdmissionAndRetainsLatestModelWithoutHiddenComposition() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val first = View(activity)
        val last = View(activity)
        val body = ComposeView(activity).apply { id = View.generateViewId() }
        val params = FrameLayout.LayoutParams(300, 400)
        root.addView(first, FrameLayout.LayoutParams(20,20))
        root.addView(body, params)
        root.addView(last, FrameLayout.LayoutParams(20,20))
        val owner = ShelfBodyMount(body)
        val model = mutableStateOf("initial")
        val applied = mutableListOf<String>()
        var mountedCount = 0
        var disposedCount = 0
        fun admit() = owner.mount {
            val current = model.value
            DisposableEffect(Unit) { mountedCount++; onDispose { disposedCount++ } }
            SideEffect { applied.add(current) }
        }
        activity.setContentView(root)
        fun frame() {
            repeat(8) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY))
                root.layout(0,0,320,640)
            }
        }
        try {
            frame()
            assertFalse(owner.mounted)
            assertNull(body.parent)
            assertFalse(body.hasComposition)
            assertTrue(applied.isEmpty())
            model.value = "prefetched while hidden"
            frame()
            assertTrue(applied.isEmpty())
            admit()
            frame()
            assertTrue(owner.mounted)
            assertSame(root, body.parent)
            assertEquals(1, root.indexOfChild(body))
            assertSame(params, body.layoutParams)
            assertEquals(300, body.width)
            assertEquals(400, body.height)
            assertTrue(body.hasComposition)
            assertEquals(1, mountedCount)
            assertEquals("prefetched while hidden", applied.last())
            admit() // duplicate receipt cannot mount a second real body
            frame()
            assertEquals(1, mountedCount)
            owner.release()
            assertFalse(owner.mounted)
            assertNull(body.parent)
            assertFalse(body.hasComposition)
            assertEquals(1, disposedCount)
            val former = applied.size
            model.value = "latest after revoke"
            frame()
            assertEquals(former, applied.size)
            admit()
            frame()
            assertSame(root, body.parent)
            assertSame(params, body.layoutParams)
            assertEquals(1, root.indexOfChild(body))
            assertEquals(2, mountedCount)
            assertEquals("latest after revoke", applied.last())
        } finally {
            owner.release()
            controller.pause().stop().destroy()
        }
    }
}
