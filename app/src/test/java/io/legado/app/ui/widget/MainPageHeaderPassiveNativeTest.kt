package io.legado.app.ui.widget

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.ui.main.MainPageRenderAdmission
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual native anchors, RecyclerView and ComposeView; A separately proves actual pager geometry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MainPageHeaderPassiveNativeTest {
    @Before fun requireRealResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    private fun render(root: ViewGroup) {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 320, 640)
        }
    }

    private fun composeChildren(view: View): List<ComposeView> =
        if (view is ComposeView) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { composeChildren(view.getChildAt(it)) }
        else emptyList()

    @Test fun wholeHeaderReleasesPassiveArtworkButKeepsNativeControlsModelAndGeometry() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val header = MainTopBarView(activity)
        val admission = MainPageRenderAdmission()
        var clicks = 0
        header.setMainPageRenderLease(null)
        header.setMode(MainTopBarView.Mode.READ_RECORD)
        header.setTitle("Before")
        header.moreButton.setOnClickListener { clicks++ }
        root.addView(header, FrameLayout.LayoutParams(-1, -2))
        activity.setContentView(root)
        try {
            render(root)
            assertTrue(header.isShown) // attach/isShown alone cannot admit clipped page.
            assertTrue(composeChildren(header).isEmpty())
            assertEquals(0, header.moreButton.childCount)
            assertFalse(header.moreButton.performClick())
            val overlap = requireNotNull(admission.next(null, true, false))
            header.setMainPageRenderLease(overlap)
            render(root)
            assertTrue(header.moreButton.isShown)
            assertEquals("Before", header.titleText.text.toString())
            val glyph = header.moreButton.getChildAt(0) as ComposeView
            assertTrue(glyph.hasComposition)
            val width = header.moreButton.width
            val height = header.moreButton.height
            val description = header.moreButton.contentDescription
            assertTrue(width > 0 && height > 0)
            assertEquals("android.widget.ImageButton", header.moreButton.accessibilityClassName)
            assertTrue(header.moreButton.isFocusable)
            assertFalse(header.moreButton.performClick())
            val interactive = requireNotNull(admission.next(overlap, true, true))
            header.setMainPageRenderLease(interactive)
            render(root)
            assertSame(glyph, header.moreButton.getChildAt(0))
            assertTrue(header.moreButton.performClick())
            assertEquals(1, clicks)
            header.setMainPageRenderLease(null)
            header.setTitle("Newest")
            render(root)
            assertTrue(header.isShown)
            assertTrue(composeChildren(header).isEmpty())
            assertFalse(glyph.hasComposition)
            assertEquals(width, header.moreButton.width)
            assertEquals(height, header.moreButton.height)
            assertEquals(description, header.moreButton.contentDescription)
            assertFalse(header.moreButton.performClick())
            assertEquals(1, clicks)
            val entered = requireNotNull(admission.next(null, true, true))
            header.setMainPageRenderLease(entered)
            render(root)
            assertEquals("Newest", header.titleText.text.toString())
            assertNotSame(glyph, header.moreButton.getChildAt(0))
            assertTrue(header.moreButton.performClick())
            assertEquals(2, clicks)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun tagBarHiddenModelDoesNotNotifyAndOverlapDoesNotActivateNativeHolder() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val bar = RoundedTagBarView(activity)
        val row = bar.getChildAt(0) as RecyclerView
        root.addView(bar, FrameLayout.LayoutParams(300, 48))
        activity.setContentView(root)
        var changes = 0
        var clicks = 0
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { changes++ }
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) { changes++ }
        }
        val adapter = requireNotNull(row.adapter)
        adapter.registerAdapterDataObserver(observer)
        try {
            bar.submitItems(listOf("A", "B", "C").map { RoundedTagBarView.Item(it) }, 1)
            render(root)
            assertEquals(3, adapter.itemCount)
            bar.setPageAdmission(false, false)
            val hiddenAt = changes
            bar.submitItems(listOf("Ignored", "Intermediate", "Old", "Old2").map { RoundedTagBarView.Item(it) }, 3)
            bar.submitItems(listOf("Latest", "Chosen").map { RoundedTagBarView.Item(it) }, 1)
            bar.setSelectedIndex(0, smooth = true)
            bar.setSelectedIndex(1, smooth = true)
            render(root)
            assertEquals(hiddenAt, changes)
            assertEquals(3, adapter.itemCount)
            assertEquals(1, bar.getSelectedIndex())
            bar.setPageAdmission(true, false)
            render(root)
            assertEquals(hiddenAt + 1, changes)
            assertEquals(2, adapter.itemCount)
            assertEquals(1, bar.getSelectedIndex())
            bar.setOnTagClickListener { clicks++ }
            val holder = requireNotNull(row.findViewHolderForAdapterPosition(1))
            holder.itemView.performClick()
            assertEquals(0, clicks)
            bar.setPageAdmission(true, true)
            holder.itemView.performClick()
            assertEquals(1, clicks)
            bar.setSelectedIndex(0, smooth = true)
            bar.setPageAdmission(false, false)
            render(root)
            assertEquals(RecyclerView.SCROLL_STATE_IDLE, row.scrollState)
        } finally {
            adapter.unregisterAdapterDataObserver(observer)
            controller.pause().stop().destroy()
        }
    }

    @Test fun xmlAlternateAnchorReleasesSamePassiveCompositionAndUnmanagedRemainsNormal() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val managed = NativeMenuArtworkHost(activity)
        val standalone = NativeMenuArtworkHost(activity)
        val managedArt = ComposeView(activity)
        val standaloneArt = ComposeView(activity)
        managed.addView(managedArt, FrameLayout.LayoutParams(-1, -1))
        standalone.addView(standaloneArt, FrameLayout.LayoutParams(-1, -1))
        managed.setPageAdmission(false, false)
        managed.bindArtwork(managedArt) {}
        standalone.bindArtwork(standaloneArt) {}
        managed.contentDescription = "Component menu"
        var clicks = 0
        var standaloneClicks = 0
        managed.setOnClickListener { clicks++ }
        standalone.setOnClickListener { standaloneClicks++ }
        root.addView(managed, FrameLayout.LayoutParams(40,40))
        root.addView(standalone, FrameLayout.LayoutParams(40,40).apply { leftMargin = 60 })
        activity.setContentView(root)
        try {
            render(root)
            assertEquals(0, managed.childCount)
            assertEquals(1, standalone.childCount)
            assertTrue(standalone.performClick())
            assertEquals(1, standaloneClicks)
            assertEquals(40, managed.width)
            assertEquals(40, managed.height)
            assertTrue(managed.isFocusable)
            assertFalse(managed.performClick())
            managed.setPageAdmission(true, false)
            render(root)
            assertSame(managedArt, managed.getChildAt(0))
            assertTrue(managedArt.hasComposition)
            assertFalse(managed.performClick())
            managed.setPageAdmission(true, true)
            assertTrue(managed.performClick())
            managed.setPageAdmission(false, false)
            assertFalse(managedArt.hasComposition)
            assertEquals(0, managed.childCount)
            assertEquals("Component menu", managed.contentDescription)
            assertEquals("android.widget.ImageButton", managed.accessibilityClassName)
            assertEquals(1, clicks)
            managed.setPageAdmission(true, true)
            render(root)
            assertSame(managedArt, managed.getChildAt(0))
            assertTrue(managedArt.hasComposition)
            assertTrue(standaloneArt.hasComposition)
        } finally { controller.pause().stop().destroy() }
    }
}
