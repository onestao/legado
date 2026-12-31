package io.legado.app.ui.main

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MainHomeForegroundTransferNativeTest {
    private val property = "robolectric.areWindowsMarkedVisible"
    private var previous: String? = null
    @Before fun realWindowVisibility() {
        previous = System.getProperty(property)
        System.setProperty(property, "true")
    }
    @After fun resetWindowVisibility() {
        previous?.let { System.setProperty(property, it) } ?: System.clearProperty(property)
    }

    private class PageOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun state(state: Lifecycle.State) { registry.currentState = state }
    }

    @Test fun originalForegroundMovesOnceIntoRealClipAndReturnsWithOwnersAndParams() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val source = MainGlassContentLayout(activity).apply { id = R.id.content_container }
        val plane = MainHomeForegroundPlane(activity)
        val pager = ViewPager(activity)
        val pages = listOf(FrameLayout(activity), FrameLayout(activity))
        val owners = listOf(PageOwner(), PageOwner())
        owners[0].state(Lifecycle.State.RESUMED)
        owners[1].state(Lifecycle.State.STARTED)
        val anchors = pages.mapIndexed { index, page ->
            page.setViewTreeLifecycleOwner(owners[index])
            FrameLayout(activity).also { page.addView(it, FrameLayout.LayoutParams(-1, 60 + index * 20)) }
        }
        val foregrounds = anchors.mapIndexed { index, anchor ->
            TextView(activity).apply { text = "actual header $index" }.also {
                anchor.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
        }
        val original = foregrounds.map { it.layoutParams }
        source.addView(pager, FrameLayout.LayoutParams(-1, -1))
        root.addView(source, FrameLayout.LayoutParams(-1, -1))
        root.addView(plane, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root)

        var latest: MainPageViewportTransaction? = null
        var manager: MainHomeForegroundTransferOwner? = null
        var materialCalls = 0
        val owner = MainPageRenderOwner(pager, source, activity, { pages[pager.currentItem] }, { true },
            onViewportTransaction = { latest = it },
            transferredForeground = { page, receipt, slot -> manager?.witness(page, receipt, slot) },
            onForegroundRetiring = { page -> manager?.retirePage(page) })
        val slots = pages.indices.map { index ->
            owner.registerForegroundSlots(pages[index], owners[index], listOf(
                MainPageForegroundSlot(anchors[index], foregrounds[index], { materialCalls++ })
            ))
        }
        try {
            pages.indices.forEach { index -> owner.register(pages[index], owners[index]) }
            pager.offscreenPageLimit = 1
            pager.adapter = object : PagerAdapter() {
                override fun getCount() = pages.size
                override fun isViewFromObject(view: View, any: Any) = view === any
                override fun instantiateItem(container: ViewGroup, position: Int): Any =
                    pages[position].also { container.addView(it) }
                override fun destroyItem(container: ViewGroup, position: Int, any: Any) {
                    container.removeView(any as View)
                }
            }
            controller.start().postCreate(null).resume().postResume().visible()
            val decor = activity.window.decorView
            val metrics = activity.resources.displayMetrics
            fun layout() {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                decor.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
                owner.refresh()
            }
            layout()
            assertTrue(requireNotNull(latest).hasCompleteForegroundGeometry)
            assertSame(anchors[0], foregrounds[0].parent)
            val originalClip = Rect().also { assertTrue(foregrounds[0].getGlobalVisibleRect(it)) }
            val lifecycle = foregrounds[0].findViewTreeLifecycleOwner()
            val viewModel = foregrounds[0].findViewTreeViewModelStoreOwner()
            val saved = foregrounds[0].findViewTreeSavedStateRegistryOwner()
            manager = MainHomeForegroundTransferOwner(source, plane, owner::isViewportTransactionCurrent,
                owner::isCurrent, source::notePageViewportChange)
            val moved = checkNotNull(manager)
            moved.reconcile(latest)
            assertNotSame(anchors[0], foregrounds[0].parent)
            assertSame(plane, (foregrounds[0].parent as View).parent)
            assertSame(lifecycle, foregrounds[0].findViewTreeLifecycleOwner())
            assertSame(viewModel, foregrounds[0].findViewTreeViewModelStoreOwner())
            assertSame(saved, foregrounds[0].findViewTreeSavedStateRegistryOwner())
            assertEquals(1, anchors[0].childCount)
            assertNotSame(foregrounds[0], anchors[0].getChildAt(0))
            assertEquals(0, materialCalls)

            layout()
            val presentation = moved.reconcile(latest)
            assertTrue("Actual transfer proof: $presentation", presentation.complete)
            assertTrue(requireNotNull(latest).pages.single().foreground!!.single().transferred)
            assertEquals(originalClip, Rect().also { assertTrue(foregrounds[0].getGlobalVisibleRect(it)) })
            assertEquals(0, materialCalls)
            assertSame(anchors[1], foregrounds[1].parent)

            assertTrue(pager.beginFakeDrag())
            pager.fakeDragBy(-pager.width / 2f)
            owner.refresh()
            moved.reconcile(latest)
            layout()
            val overlap = moved.reconcile(latest)
            assertTrue("Actual clipped overlap: $overlap", overlap.complete)
            assertEquals(2, overlap.placements.size)
            overlap.placements.forEach { placement ->
                val actual = Rect()
                assertTrue(placement.slot.foreground.getGlobalVisibleRect(actual))
                assertEquals(Rect(placement.clip.left, placement.clip.top, placement.clip.right,
                    placement.clip.bottom), actual)
                assertTrue(placement.raw.right - placement.raw.left > actual.width())
                assertFalse(placement.receipt.interactive)
            }
            assertEquals(0, materialCalls)

            // Actual adapter retirement restores exact child before the
            // adapter can destroy the original view lifecycle.
            slots[0].close()
            assertSame(anchors[0], foregrounds[0].parent)
            assertSame(original[0], foregrounds[0].layoutParams)
            assertSame(lifecycle, foregrounds[0].findViewTreeLifecycleOwner())
            moved.restoreAll()
            assertSame(anchors[1], foregrounds[1].parent)
            assertSame(original[1], foregrounds[1].layoutParams)
            assertEquals(0, plane.childCount)
            assertEquals(0, materialCalls)
            pager.endFakeDrag()
        } finally {
            slots.forEach { it.close() }
            manager?.close()
            owner.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun currentFirstDrawGateDefersAtMostTwoActualTraversalsAndNeverHiddenPage() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val source = MainGlassContentLayout(activity).apply { id = R.id.content_container }
        val pager = ViewPager(activity)
        val page = FrameLayout(activity)
        val pageOwner = PageOwner().apply { state(Lifecycle.State.RESUMED) }
        val other = FrameLayout(activity)
        val otherOwner = PageOwner().apply { state(Lifecycle.State.STARTED) }
        source.addView(pager, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(source)
        val owner = MainPageRenderOwner(pager, source, activity, { page }, { true })
        try {
            owner.register(page, pageOwner)
            owner.register(other, otherOwner)
            pager.adapter = object : PagerAdapter() {
                override fun getCount() = 2
                override fun isViewFromObject(view: View, any: Any) = view === any
                override fun instantiateItem(container: ViewGroup, position: Int): Any =
                    (if (position == 0) page else other).also { container.addView(it) }
                override fun destroyItem(container: ViewGroup, position: Int, any: Any) {
                    container.removeView(any as View)
                }
            }
            controller.start().postCreate(null).resume().postResume().visible()
            val decor = activity.window.decorView
            val metrics = activity.resources.displayMetrics
            decor.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            owner.refresh()
            assertTrue(page.getGlobalVisibleRect(Rect()))
            assertFalse(other.getGlobalVisibleRect(Rect()))
            val calls = mutableListOf<Int>()
            val first = owner.registerFirstDrawGate(page, pageOwner) { remaining -> calls.add(remaining); false }
            val hidden = owner.registerFirstDrawGate(other, otherOwner) { error("Hidden page drew") }
            try {
                // Real ViewTreeObserver dispatch reports whether the current
                // draw is deferred. Even a misbehaving page cannot freeze it.
                assertTrue(decor.viewTreeObserver.dispatchOnPreDraw())
                assertTrue(decor.viewTreeObserver.dispatchOnPreDraw())
                assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
                assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
                assertEquals(listOf(2, 1, 0), calls)
            } finally {
                first.close()
                hidden.close()
            }
        } finally {
            owner.close()
            controller.pause().stop().destroy()
        }
    }
}
