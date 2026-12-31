package io.legado.app.ui.main

import android.app.Application
import android.graphics.Point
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
    private val windowVisibilityProperty = "robolectric.areWindowsMarkedVisible"
    private var previousWindowVisibilityProperty: String? = null

    @Before fun enableFrameworkWindowVisibility() {
        // Robolectric 4.14.1's WindowSessionDelegate.getAddFlags() otherwise
        // omits ADD_FLAG_APP_VISIBLE in legacy graphics mode. Its upstream
        // ShadowWindowManagerGlobalTest.windowIsVisible uses this exact
        // migration toggle so Android's real ViewRootImpl sets window
        // visibility during traversal. Do not substitute View geometry or
        // bypass the production window visibility gate.
        previousWindowVisibilityProperty = System.getProperty(windowVisibilityProperty)
        System.setProperty(windowVisibilityProperty, "true")
    }

    @After fun restoreFrameworkWindowVisibility() {
        val previous = previousWindowVisibilityProperty
        if (previous == null) System.clearProperty(windowVisibilityProperty)
        else System.setProperty(windowVisibilityProperty, previous)
    }

    private class PageOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun actualPagerOverlapRevocationAndDamageClassification() {
        // Mirror the normal Activity launch: content, pager adapter and root
        // registration must exist before the first visible window traversal.
        // setup() already makes the window visible; calling it on an empty
        // Activity and then visible() again does not exercise that lifecycle.
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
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
        // Witness the actual receipt boundary, not just the eventual integer.
        // A programmatic jump after endFakeDrag can finish its original
        // scroller at a different page before the requested jump is applied.
        data class SecondReceiptWitness(
            val receipt: MainPageRenderLease?,
            val actualEligible: Boolean,
            val revokedPriorStillCurrent: Boolean,
            val scrollX: Int,
            val currentItem: Int,
            val details: String,
        )
        val secondWitnesses = mutableListOf<SecondReceiptWitness>()
        fun witnessSecond(receipt: MainPageRenderLease?) {
            val prior = secondReceipts.lastOrNull()
            val sourceRect = Rect()
            val pagerRect = Rect()
            val pageRect = Rect()
            val physicalSource = source.getGlobalVisibleRect(sourceRect)
            val physicalPager = pager.getGlobalVisibleRect(pagerRect)
            val physicalPage = second.getGlobalVisibleRect(pageRect)
            val clipped = Rect(pageRect)
            val positiveIntersection = physicalSource && physicalPager && physicalPage &&
                clipped.intersect(sourceRect) && clipped.intersect(pagerRect) &&
                clipped.width() > 0 && clipped.height() > 0
            val validRoot = source.isAttachedToWindow && pager.isAttachedToWindow &&
                second.isAttachedToWindow && second.parent === pager &&
                source.windowToken != null && second.windowToken == source.windowToken &&
                source.isShown && pager.isShown && second.isShown &&
                source.windowVisibility == View.VISIBLE && pager.windowVisibility == View.VISIBLE &&
                second.windowVisibility == View.VISIBLE &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                secondOwner.registry.currentState.isAtLeast(Lifecycle.State.STARTED)
            secondWitnesses += SecondReceiptWitness(
                receipt = receipt,
                actualEligible = validRoot && positiveIntersection,
                revokedPriorStillCurrent = receipt == null && prior != null &&
                    owner.isCurrent(second, prior, requireInteraction = false),
                scrollX = pager.scrollX,
                currentItem = pager.currentItem,
                details = "rootValid=$validRoot source=$physicalSource/$sourceRect " +
                    "pager=$physicalPager/$pagerRect page=$physicalPage/$pageRect " +
                    "intersection=$positiveIntersection/$clipped " +
                    "activity=${activity.lifecycle.currentState} pageState=${secondOwner.registry.currentState}",
            )
            secondReceipts += receipt
        }
        try {
            // A child cannot self-admit even if the observer claims a lifecycle.
            owner.observe(firstChild, firstOwner, { illegalReceipts.add(it) })
            owner.observe(first, firstOwner, { firstReceipts.add(it) })
            owner.observe(second, secondOwner, ::witnessSecond)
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
            controller.start().postCreate(null).resume().postResume().visible()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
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
            // A null receipt alone cannot distinguish an invalid test
            // window from a registered root rejected by production admission.
            // Record actual geometry and lifecycle without replacing either.
            fun describe(view: View): String {
                val rect = Rect()
                val offset = Point()
                val shownRect = view.getGlobalVisibleRect(rect, offset)
                return "${view.javaClass.simpleName}: attached=${view.isAttachedToWindow}," +
                    " shown=${view.isShown}, windowVisibility=${view.windowVisibility}," +
                    " token=${view.windowToken != null}, sourceToken=${view.windowToken == source.windowToken}," +
                    " size=${view.width}x${view.height}, bounds=${view.left},${view.top},${view.right},${view.bottom}," +
                    " visibleRect=$shownRect/$rect, offset=$offset," +
                    " laidOut=${view.isLaidOut}, layoutRequested=${view.isLayoutRequested}"
            }
            fun diagnostic(): String = listOf(
                "activity=${activity.lifecycle.currentState} first=${firstOwner.registry.currentState}" +
                    " second=${secondOwner.registry.currentState} scroll=${pager.scrollX}",
                describe(decor), describe(source), describe(pager), describe(first), describe(second),
                "receipts=${firstReceipts.lastOrNull()}/${secondReceipts.lastOrNull()}"
            ).joinToString("\n")
            assertEquals(diagnostic(), Lifecycle.State.RESUMED, activity.lifecycle.currentState)
            assertTrue(diagnostic(), source.windowToken != null)
            assertTrue(diagnostic(), first.isAttachedToWindow && second.isAttachedToWindow)
            assertEquals(diagnostic(), source.windowToken, first.windowToken)
            assertEquals(diagnostic(), source.windowToken, second.windowToken)
            assertEquals(diagnostic(), View.VISIBLE, source.windowVisibility)
            assertEquals(diagnostic(), View.VISIBLE, pager.windowVisibility)
            assertEquals(diagnostic(), View.VISIBLE, first.windowVisibility)
            assertTrue(diagnostic(), source.isShown && pager.isShown && first.isShown)
            assertTrue(diagnostic(), source.getGlobalVisibleRect(Rect()))
            assertTrue(diagnostic(), pager.getGlobalVisibleRect(Rect()))
            assertTrue(diagnostic(), first.getGlobalVisibleRect(Rect()))
            assertFalse(diagnostic(), second.getGlobalVisibleRect(Rect()))
            owner.refresh()
            val visible = requireNotNull(firstReceipts.last()) { diagnostic() }
            assertTrue(diagnostic(), visible.interactive)
            assertNull(diagnostic(), secondReceipts.last())
            assertNull(illegalReceipts.last())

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
            assertTrue(owner.isCurrent(second, secondOverlap, requireInteraction = false))
            assertFalse(owner.isCurrent(second, secondOverlap, requireInteraction = true))
            val secondOverlapWitnessIndex = secondWitnesses.size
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
            val settlementWitnesses = secondWitnesses.drop(secondOverlapWitnessIndex)
            val settlementDiagnostic = diagnostic() + "\nsecond overlap=$secondOverlap\n" +
                settlementWitnesses.joinToString("\n")
            var activeSecond: MainPageRenderLease? = secondOverlap
            var lastGeneration = secondOverlap.generation
            var overlapRevoked = false
            for (entry in settlementWitnesses) {
                val receipt = entry.receipt
                if (receipt == null) {
                    // A new generation is allowed ONLY after actual loss of the
                    // real page's viewport/lifecycle/attachment authority. A
                    // transient null while still physically eligible is a defect.
                    assertNotNull(settlementDiagnostic, activeSecond)
                    assertFalse(settlementDiagnostic, entry.actualEligible)
                    assertFalse(settlementDiagnostic, entry.revokedPriorStillCurrent)
                    activeSecond = null
                    overlapRevoked = true
                } else {
                    assertTrue(settlementDiagnostic, entry.actualEligible)
                    if (activeSecond == null) {
                        assertTrue(settlementDiagnostic, receipt.generation > lastGeneration)
                    } else {
                        assertEquals(settlementDiagnostic, activeSecond.generation, receipt.generation)
                    }
                    lastGeneration = receipt.generation
                    activeSecond = receipt
                }
            }
            assertEquals(settlementDiagnostic, currentSecond, activeSecond)
            if (overlapRevoked) {
                assertNotEquals(settlementDiagnostic, secondOverlap.generation, currentSecond.generation)
                assertFalse(settlementDiagnostic, owner.isCurrent(second, secondOverlap, requireInteraction = false))
            } else {
                // Uninterrupted geometry/interaction transitions still MUST
                // preserve the exact original render generation.
                assertEquals(settlementDiagnostic, secondOverlap.generation, currentSecond.generation)
                assertTrue(settlementDiagnostic, owner.isCurrent(second, secondOverlap, requireInteraction = false))
            }
            assertTrue(settlementDiagnostic, currentSecond.interactive)
            assertTrue(settlementDiagnostic, owner.isCurrent(second, currentSecond, requireInteraction = true))
            assertFalse(settlementDiagnostic, owner.isCurrent(second, secondOverlap, requireInteraction = true))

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
