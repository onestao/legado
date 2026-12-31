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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Real Android ViewPager layout, fake drag and exact root attachment. No
 * substituted visibility callback, no forced model state or pixel mock.
 * Device qualification remains separate from this JVM framework witness.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MainPageRenderOwnerNativeTest {
    private class PageOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun actualPagerOverlapRevocationAndDamageClassification() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val source = MainGlassContentLayout(activity).apply { id = R.id.content_container }
        val pager = ViewPager(activity)
        val first = FrameLayout(activity)
        val second = FrameLayout(activity)
        val firstChild = View(activity)
        val secondChild = View(activity)
        first.addView(firstChild, FrameLayout.LayoutParams(40, 40))
        second.addView(secondChild, FrameLayout.LayoutParams(40, 40))
        source.addView(pager, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(source)
        val firstOwner = PageOwner().apply { registry.currentState = Lifecycle.State.RESUMED }
        val secondOwner = PageOwner().apply { registry.currentState = Lifecycle.State.STARTED }
        val pages = listOf(first, second)
        val owner = MainPageRenderOwner(pager, source, activity,
            selectedRoot = { pages[pager.currentItem] }, canInteract = { true })
        val firstReceipts = mutableListOf<MainPageRenderLease?>()
        val secondReceipts = mutableListOf<MainPageRenderLease?>()
        val illegalReceipts = mutableListOf<MainPageRenderLease?>()
        try {
            // A child cannot self-admit even if the observer claims a lifecycle.
            owner.observe(firstChild, firstOwner, { illegalReceipts.add(it) })
            owner.observe(first, firstOwner, { firstReceipts.add(it) })
            owner.observe(second, secondOwner, { secondReceipts.add(it) })
            assertNull(firstReceipts.last())
            owner.register(first, firstOwner)
            owner.register(second, secondOwner)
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
            shadowOf(Looper.getMainLooper()).idle()
            // Use the actual attached decor's physical metrics/normal Android
            // measurement pass rather than assigning simulated page bounds.
            val decor = activity.window.decorView
            val metrics = activity.resources.displayMetrics
            decor.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            assertTrue(source.isAttachedToWindow)
            assertTrue(pager.width > 0 && pager.height > 0)
            assertSame(pager, first.parent)
            assertSame(pager, second.parent)
            owner.refresh()
            val visible = requireNotNull(firstReceipts.last())
            assertTrue(visible.interactive)
            assertNull(secondReceipts.last())
            assertNull(illegalReceipts.last())
            assertTrue(first.getGlobalVisibleRect(Rect()))
            assertFalse(second.getGlobalVisibleRect(Rect()))

            // Test exactly the production classifier reachable from native HW
            // invalidation. Stable clipped root is ignored; current and unknown
            // content damage and global layout requests remain observable.
            val before = source.glassDamageEvents
            source.noteContentDamage(secondChild)
            assertEquals(before, source.glassDamageEvents)
            source.noteContentDamage(firstChild)
            assertEquals(before + 1, source.glassDamageEvents)
            source.noteContentDamage(source)
            assertEquals(before + 2, source.glassDamageEvents)
            // A transformed ancestor makes the offscreen proof uncertain.
            pager.translationY = 1f
            val uncertain = source.glassDamageEvents
            source.noteContentDamage(secondChild)
            assertEquals(uncertain + 1, source.glassDamageEvents)
            pager.translationY = 0f
            val layout = source.glassLayoutEvents
            source.requestLayout()
            assertTrue(source.glassLayoutEvents > layout)

            val membership = source.glassLayoutEvents
            assertTrue(pager.beginFakeDrag())
            pager.fakeDragBy(-pager.width / 2f)
            owner.refresh()
            val firstOverlap = requireNotNull(firstReceipts.last())
            val secondOverlap = requireNotNull(secondReceipts.last())
            assertTrue(source.glassLayoutEvents > membership)
            assertEquals(visible.generation, firstOverlap.generation)
            assertFalse(firstOverlap.interactive)
            assertFalse(secondOverlap.interactive)
            assertFalse(owner.isCurrent(first, visible, requireInteraction = true))
            assertTrue(owner.isCurrent(first, visible, requireInteraction = false))
            val overlapDamage = source.glassDamageEvents
            source.noteContentDamage(secondChild)
            assertEquals(overlapDamage + 1, source.glassDamageEvents)

            pager.endFakeDrag()
            pager.setCurrentItem(1, false)
            firstOwner.registry.currentState = Lifecycle.State.STARTED
            secondOwner.registry.currentState = Lifecycle.State.RESUMED
            // Real ViewPager scroller may still be settling after fake drag.
            // Step its bounded frame clock, not model state or wall sleeps.
            repeat(50) {
                if (pager.scrollX != second.left || secondReceipts.last()?.interactive != true) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    pager.computeScroll()
                    owner.refresh()
                }
            }
            assertEquals(second.left, pager.scrollX)
            owner.refresh()
            assertNull(firstReceipts.last())
            assertFalse(owner.isCurrent(first, visible, requireInteraction = false))
            val currentSecond = requireNotNull(secondReceipts.last())
            assertEquals(secondOverlap.generation, currentSecond.generation)
            assertTrue(currentSecond.interactive)

            pager.setCurrentItem(0, false)
            secondOwner.registry.currentState = Lifecycle.State.STARTED
            firstOwner.registry.currentState = Lifecycle.State.RESUMED
            shadowOf(Looper.getMainLooper()).idle()
            owner.refresh()
            val returned = requireNotNull(firstReceipts.last())
            assertNotEquals(visible.generation, returned.generation)
            assertTrue(returned.interactive)
            assertNull(secondReceipts.last())
            // Source clipping/visibility ends the receipt even though the
            // fragment object and root are retained by the pager.
            source.visibility = View.INVISIBLE
            owner.refresh()
            assertNull(firstReceipts.last())
            assertFalse(owner.isCurrent(first, returned, requireInteraction = false))
            source.visibility = View.VISIBLE
            owner.refresh()
            val shownAgain = requireNotNull(firstReceipts.last())
            assertNotEquals(returned.generation, shownAgain.generation)
            firstOwner.registry.currentState = Lifecycle.State.DESTROYED
            assertNull(firstReceipts.last())
            assertFalse(owner.isCurrent(first, shownAgain, requireInteraction = false))
            assertNull(illegalReceipts.last())
        } finally {
            owner.close()
            controller.pause().stop().destroy()
        }
    }
}
