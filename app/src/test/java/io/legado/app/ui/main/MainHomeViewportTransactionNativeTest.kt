package io.legado.app.ui.main

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real ViewPager/root geometry; D1 never transfers material or paints a substitute. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MainHomeViewportTransactionNativeTest {
    private val property = "robolectric.areWindowsMarkedVisible"
    private var previous: String? = null

    @Before fun realWindowVisibility() {
        // Pinned Robolectric 4.14.1 WindowSessionDelegate#getAddFlags:
        // framework APP_VISIBLE flag rather than substituted View geometry.
        previous = System.getProperty(property)
        System.setProperty(property, "true")
    }

    @After fun restoreWindowVisibility() {
        previous?.let { System.setProperty(property, it) } ?: System.clearProperty(property)
    }

    private class PageOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun state(state: Lifecycle.State) { registry.currentState = state }
    }

    @Test fun actualForegroundTransactionsCoverBothVisiblePagesAndRejectRetiredReceipt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val source = MainGlassContentLayout(activity).apply { id = R.id.content_container }
        val pager = ViewPager(activity)
        val first = FrameLayout(activity)
        val second = FrameLayout(activity)
        val pages = listOf(first, second)
        val owners = listOf(PageOwner(), PageOwner())
        owners[0].state(Lifecycle.State.RESUMED)
        owners[1].state(Lifecycle.State.STARTED)
        val anchor1 = FrameLayout(activity)
        val anchor2 = FrameLayout(activity)
        val foreground1 = View(activity)
        val foreground2 = View(activity)
        val modalAnchor = FrameLayout(activity).apply { visibility = View.GONE }
        val modal = View(activity)
        anchor1.addView(foreground1, FrameLayout.LayoutParams(-1, -1))
        anchor2.addView(foreground2, FrameLayout.LayoutParams(-1, -1))
        modalAnchor.addView(modal, FrameLayout.LayoutParams(-1, -1))
        first.addView(anchor1, FrameLayout.LayoutParams(-1, 60))
        first.addView(modalAnchor, FrameLayout.LayoutParams(-1, -1))
        second.addView(anchor2, FrameLayout.LayoutParams(-1, 80))
        source.addView(pager, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(source)
        var latest: MainPageViewportTransaction? = null
        var materialCalls = 0
        val owner = MainPageRenderOwner(pager, source, activity, { pages[pager.currentItem] },
            { true }, { latest = it })
        val firstSlots = owner.registerForegroundSlots(first, owners[0], listOf(
            MainPageForegroundSlot(anchor1, foreground1, { materialCalls++ }),
            MainPageForegroundSlot(modalAnchor, modal, {}, MainPageForegroundRole.MODAL)
        ))
        try {
            owner.register(first, owners[0])
            owner.register(second, owners[1])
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
            fun settle() {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                decor.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
                owner.refresh()
            }
            settle()
            assertEquals(View.VISIBLE, source.windowVisibility)
            assertTrue(first.getGlobalVisibleRect(Rect()))
            assertFalse(second.getGlobalVisibleRect(Rect()))
            val settled = requireNotNull(latest)
            assertTrue(owner.isViewportTransactionCurrent(settled))
            assertTrue(settled.coversActualVisiblePagerChildren)
            assertTrue(settled.hasCompleteForegroundGeometry)
            assertSame(source, settled.source)
            val current = settled.pages.single()
            assertSame(first, current.page)
            assertTrue(current.receipt.interactive)
            val top = requireNotNull(current.foreground).first()
            assertTrue(top.verified)
            val rawTop = requireNotNull(top.rawBounds)
            assertEquals(60, rawTop.bottom - rawTop.top)
            assertNull(requireNotNull(current.foreground).last().clippedBounds)
            assertEquals(0, materialCalls)
            assertSame(anchor1, foreground1.parent)

            // Genuine modal visibility changes the same page's transaction;
            // it is a foreground role, not another material.
            modalAnchor.visibility = View.VISIBLE
            settle()
            val modalActive = requireNotNull(latest)
            assertFalse(owner.isViewportTransactionCurrent(settled))
            assertTrue(modalActive.hasCompleteForegroundGeometry)
            val visibleModal = requireNotNull(modalActive.pages.single().foreground).last()
            assertEquals(MainPageForegroundRole.MODAL, visibleModal.slot.role)
            assertEquals(modalActive.pages.single().clippedPage, visibleModal.clippedBounds)
            modalAnchor.visibility = View.GONE
            settle()

            assertTrue(pager.beginFakeDrag())
            pager.fakeDragBy(-pager.width / 2f)
            owner.refresh()
            val undeclaredOverlap = requireNotNull(latest)
            assertEquals(2, undeclaredOverlap.pages.size)
            assertTrue(undeclaredOverlap.coversActualVisiblePagerChildren)
            assertFalse(undeclaredOverlap.hasCompleteForegroundGeometry)
            assertTrue(undeclaredOverlap.pages.all { !it.receipt.interactive })
            try {
                owner.registerForegroundSlots(second, owners[1], listOf(
                    MainPageForegroundSlot(anchor1, foreground1, {})
                ))
                fail("A sibling's real foreground cannot register against another page")
            } catch (_: IllegalArgumentException) { }
            assertFalse(requireNotNull(latest).hasCompleteForegroundGeometry)
            val secondSlots = owner.registerForegroundSlots(second, owners[1], listOf(
                MainPageForegroundSlot(anchor2, foreground2, { materialCalls++ })
            ))
            try {
                val actualOverlap = requireNotNull(latest)
                assertTrue(actualOverlap.hasCompleteForegroundGeometry)
                assertTrue(owner.isViewportTransactionCurrent(actualOverlap))
                assertFalse(owner.isViewportTransactionCurrent(undeclaredOverlap))
                for (entry in actualOverlap.pages) {
                    val rect = Rect()
                    assertTrue(entry.page.getGlobalVisibleRect(rect))
                    assertEquals(MainPageViewportRect(rect.left, rect.top, rect.right, rect.bottom), entry.clippedPage)
                    val header = requireNotNull(entry.foreground).first()
                    val clip = requireNotNull(header.clippedBounds)
                    val raw = requireNotNull(header.rawBounds)
                    assertTrue(clip.hasArea)
                    assertTrue(raw.right - raw.left > clip.right - clip.left)
                    assertEquals(clip, clip.intersect(entry.clippedPage))
                }
                // Scope retirement is immediate even with a retained native root.
                firstSlots.close()
                assertFalse(requireNotNull(latest).hasCompleteForegroundGeometry)
                assertFalse(owner.isViewportTransactionCurrent(actualOverlap))
                assertEquals(0, materialCalls)
                assertSame(anchor2, foreground2.parent)
            } finally {
                secondSlots.close()
            }
            // A genuinely visible but unregistered (retired) native root is
            // not silently excluded from the full foreground coverage proof.
            owners[1].state(Lifecycle.State.DESTROYED)
            assertTrue(second.getGlobalVisibleRect(Rect()))
            val unknownVisible = requireNotNull(latest)
            assertFalse(unknownVisible.coversActualVisiblePagerChildren)
            assertFalse(unknownVisible.hasCompleteForegroundGeometry)
            pager.endFakeDrag()
            source.visibility = View.INVISIBLE
            owner.refresh()
            assertNull(latest)
        } finally {
            firstSlots.close()
            owner.close()
            controller.pause().stop().destroy()
        }
    }
}
