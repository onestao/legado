package io.legado.app.ui.main

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import io.legado.app.ui.widget.LockableViewPager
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

/** Actual production ViewPager and touch events, with isolated fixture page content. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMainPagerMotionTest {
    @Test fun realPagerSlidesAndCanceledGestureDoesNotSelectAnotherRoute() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val pager = LockableViewPager(activity).apply {
            id = View.generateViewId()
            adapter = object : PagerAdapter() {
                override fun getCount() = 3
                override fun isViewFromObject(view: View, item: Any) = view === item
                override fun instantiateItem(container: ViewGroup, position: Int): Any =
                    TextView(activity).apply { text = "Destination $position"; container.addView(this) }
                override fun destroyItem(container: ViewGroup, position: Int, item: Any) { container.removeView(item as View) }
            }
        }
        val ids = listOf(11, 22, 33)
        var committed = ids.first()
        val intermediate = mutableListOf<MainChromePagerProgress>()
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) { committed = ids[position] }
            override fun onPageScrolled(position: Int, offset: Float, pixels: Int) {
                if (offset > 0f && offset < 1f && position < ids.lastIndex)
                    MainChromeNavigationPolicy.progress(ids[position], ids[position + 1], offset)?.let(intermediate::add)
            }
        })
        activity.setContentView(pager)
        fun layout() {
            pager.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            pager.layout(0, 0, 360, 640)
        }
        fun frame() {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); pager.computeScroll(); layout()
        }
        try {
            layout(); repeat(3) { frame() }
            pager.setCurrentItem(1, true)
            val actualScrollPositions = mutableListOf<Int>()
            repeat(60) { frame(); actualScrollPositions += pager.scrollX }
            assertTrue("Must move real page content through intermediate scroll positions", actualScrollPositions.any { it in 1..359 })
            assertTrue(intermediate.any { it.indicator(11) in 0.01f..0.99f && it.indicator(22) in 0.01f..0.99f })
            assertEquals(360, pager.scrollX); assertEquals(22, committed)
            pager.setCurrentItem(0, false); repeat(4) { frame() }
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float, dt: Long) {
                val ev = MotionEvent.obtain(down, down + dt, action, x, 320f, 0)
                try { pager.dispatchTouchEvent(ev) } finally { ev.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 300f, 0L)
            touch(MotionEvent.ACTION_MOVE, 260f, 20L)
            touch(MotionEvent.ACTION_MOVE, 150f, 40L)
            assertTrue("Real content must move during finger drag", pager.scrollX > 0)
            touch(MotionEvent.ACTION_CANCEL, 150f, 60L)
            repeat(60) { frame() }
            assertEquals(0, pager.currentItem); assertEquals(0, pager.scrollX); assertEquals(11, committed)
            pager.swipeEnabled = false
            val ev = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 300f, 320f, 0)
            try { assertFalse(pager.onTouchEvent(ev)) } finally { ev.recycle() }
        } finally { owner.pause().stop().destroy() }
    }
}
