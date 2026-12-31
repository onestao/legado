package io.legado.app.ui.main

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/** Actual transferred topology, never supplied by a page adapter. */
internal data class MainHomeTransferredForeground(
    val page: View,
    val renderGeneration: Long,
    val slot: MainPageForegroundSlot,
    val placeholder: View,
    val host: ViewGroup
)

internal data class MainHomeForegroundPlacement(
    val page: View,
    val receipt: MainPageRenderLease,
    val slot: MainPageForegroundSlot,
    val raw: MainPageViewportRect,
    val clip: MainPageViewportRect
)

internal data class MainHomeForegroundPresentation(
    val placements: List<MainHomeForegroundPlacement>,
    /** Actual native transfer/placement proof, not shared optical capture proof. */
    val complete: Boolean
)

/**
 * One actual native foreground plane, mounted as a later sibling of the
 * canonical body producer. It owns real clipped control hosts, not a captured
 * bitmap or a second background source.
 */
internal class MainHomeForegroundPlane(context: Context) : ViewGroup(context) {
    init {
        clipChildren = true
        clipToPadding = true
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal fun physicalBounds(): Pair<MainPageViewportRect, Point>? {
        val rect = Rect()
        val offset = Point()
        if (!isAttachedToWindow || !isLaidOut || !isShown ||
            windowVisibility != VISIBLE || !getGlobalVisibleRect(rect, offset)) return null
        return MainPageViewportRect(rect.left, rect.top, rect.right, rect.bottom) to
            Point(offset.x + scrollX, offset.y + scrollY)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        for (i in 0 until childCount) (getChildAt(i) as MainHomeForegroundHost).measurePlacement()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) (getChildAt(i) as MainHomeForegroundHost).layoutPlacement()
    }
}

/** Full-width real child inside its smaller actual sampled clip. */
internal class MainHomeForegroundHost(
    context: Context,
    private val slot: MainPageForegroundSlot,
    private val placeholder: View,
    private val originalHeight: Int,
    private val onRealHeightChanged: () -> Unit,
    private val isInteractionCurrent: () -> Boolean
) : ViewGroup(context) {
    private var placement: MainHomeForegroundPlacement? = null
    private var origin = Point()
    private var maximumHeight = 0
    private var firstMeasure = true
    var measuredForegroundHeight = 0
        private set

    init {
        clipChildren = true
        clipToPadding = true
        isClickable = false
        isFocusable = false
    }

    fun place(next: MainHomeForegroundPlacement, planeOrigin: Point, pageHeight: Int) {
        val previous = placement
        placement = next
        origin = Point(planeOrigin.x, planeOrigin.y)
        maximumHeight = pageHeight.coerceAtLeast(next.raw.bottom - next.raw.top)
        val interactive = next.receipt.interactive && isInteractionCurrent()
        if (!interactive && hasFocus()) findFocus()?.clearFocus()
        importantForAccessibility = if (interactive) IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = if (interactive) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        if (previous?.raw != next.raw || previous?.clip != next.clip ||
            isLayoutRequested || slot.foreground.isLayoutRequested) {
            measurePlacement()
        }
        layoutPlacement()
    }

    fun measurePlacement() {
        val actual = placement ?: return
        val w = actual.clip.right - actual.clip.left
        val h = actual.clip.bottom - actual.clip.top
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    fun layoutPlacement() {
        val actual = placement ?: return
        val clipped = actual.clip
        layout(clipped.left - origin.x, clipped.top - origin.y,
            clipped.right - origin.x, clipped.bottom - origin.y)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val actual = placement
        if (actual == null || childCount != 1) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            return
        }
        val foreground = getChildAt(0)
        val fullWidth = actual.raw.right - actual.raw.left
        val priorHeight = actual.raw.bottom - actual.raw.top
        val heightSpec = if (firstMeasure || originalHeight != LayoutParams.WRAP_CONTENT) {
            MeasureSpec.makeMeasureSpec(priorHeight, MeasureSpec.EXACTLY)
        } else {
            MeasureSpec.makeMeasureSpec(maximumHeight, MeasureSpec.AT_MOST)
        }
        foreground.measure(MeasureSpec.makeMeasureSpec(fullWidth, MeasureSpec.EXACTLY), heightSpec)
        firstMeasure = false
        measuredForegroundHeight = foreground.measuredHeight
        // The placeholder owns layout only. The real foreground determines its
        // new height, which is then checked against the next actual page layout.
        if (placeholder.layoutParams.height != measuredForegroundHeight &&
            measuredForegroundHeight > 0) {
            placeholder.layoutParams = placeholder.layoutParams.apply { height = measuredForegroundHeight }
            placeholder.requestLayout()
            onRealHeightChanged()
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val actual = placement ?: return
        val foreground = getChildAt(0) ?: return
        val x = actual.raw.left - actual.clip.left
        val y = actual.raw.top - actual.clip.top
        foreground.layout(x, y, x + foreground.measuredWidth, y + foreground.measuredHeight)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (placement?.receipt?.interactive != true || !isInteractionCurrent()) return false
        return super.dispatchTouchEvent(ev)
    }

    fun actualContainerClipMatches(next: MainHomeForegroundPlacement): Boolean {
        val hostRect = Rect()
        val expected = Rect(next.clip.left, next.clip.top, next.clip.right, next.clip.bottom)
        return isAttachedToWindow && slot.foreground.isAttachedToWindow &&
            getGlobalVisibleRect(hostRect) && hostRect == expected
    }

    fun actualClipMatches(next: MainHomeForegroundPlacement): Boolean {
        val childRect = Rect()
        if (!actualContainerClipMatches(next) || !slot.foreground.getGlobalVisibleRect(childRect)) return false
        val expected = Rect(next.clip.left, next.clip.top, next.clip.right, next.clip.bottom)
        return childRect == expected &&
            slot.foreground.width == next.raw.right - next.raw.left &&
            slot.foreground.height == next.raw.bottom - next.raw.top &&
            placeholder.height == slot.foreground.height
    }
}

/**
 * Reversible adoption transaction. This class never creates a glass recorder.
 * No local surface is suppressed until a later caller supplies fresh actual
 * shared-material proof against the same native placement.
 */
internal class MainHomeForegroundTransferOwner(
    private val source: View,
    private val plane: MainHomeForegroundPlane,
    private val isTransactionCurrent: (MainPageViewportTransaction) -> Boolean,
    private val isRenderCurrent: (View, MainPageRenderLease, Boolean) -> Boolean,
    private val onActualSourceChanged: () -> Unit
) : AutoCloseable {
    private class Record(
        val page: View,
        var receipt: MainPageRenderLease,
        val slot: MainPageForegroundSlot,
        val placeholder: View,
        val host: MainHomeForegroundHost,
        val originalParams: ViewGroup.LayoutParams,
        var placement: MainHomeForegroundPlacement,
        var ownsMaterial: Boolean = false
    )
    private data class TransferKey(val page: View, val generation: Long, val foreground: View,
        val raw: MainPageViewportRect, val clip: MainPageViewportRect)
    private fun key(placements: List<MainHomeForegroundPlacement>) = placements.map {
        TransferKey(it.page, it.receipt.generation, it.slot.foreground, it.raw, it.clip)
    }.toSet()

    private val records = linkedMapOf<View, Record>()
    private var failedKey: Set<TransferKey>? = null
    private var closed = false
    private var pendingLayoutTraversals = 0
    private var lastPresentation = MainHomeForegroundPresentation(emptyList(), false)

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    fun witness(page: View, receipt: MainPageRenderLease, slot: MainPageForegroundSlot): MainHomeTransferredForeground? {
        checkMain()
        val record = records[slot.foreground] ?: return null
        if (closed || record.page !== page || record.receipt.authority !== receipt.authority ||
            record.receipt.generation != receipt.generation || record.slot !== slot ||
            record.placeholder.parent !== slot.anchor || slot.foreground.parent !== record.host ||
            record.host.parent !== plane) return null
        return MainHomeTransferredForeground(page, receipt.generation, slot, record.placeholder, record.host)
    }

    /** Must be called on the actual route's main-thread pre-draw transaction. */
    fun reconcile(transaction: MainPageViewportTransaction?): MainHomeForegroundPresentation {
        checkMain()
        if (closed || transaction == null || transaction.source !== source ||
            !isTransactionCurrent(transaction) || !transaction.coversActualVisiblePagerChildren) {
            restoreAll()
            return lastPresentation
        }
        if (!transaction.hasCompleteForegroundGeometry) {
            // Removing/adding the real child requests a normal layout. Retain
            // it only for the bounded settling interval if its actual anchor
            // is STILL at the exact current clip and the actual page is
            // current. Never keep stale geometry, never admit optical capture
            // while native placement is pending, never retry forever.
            val stillReal = records.isNotEmpty() && transaction.pages.all { it.foreground != null } &&
                records.values.all { record ->
                    val actual = Rect()
                    val clip = record.placement.clip
                    isRenderCurrent(record.page, record.receipt, false) &&
                        record.slot.anchor.getGlobalVisibleRect(actual) &&
                        actual == Rect(clip.left, clip.top, clip.right, clip.bottom) &&
                        record.host.actualContainerClipMatches(record.placement)
                }
            if (stillReal && pendingLayoutTraversals < 2) {
                pendingLayoutTraversals++
                clearMaterialOwnership()
                lastPresentation = MainHomeForegroundPresentation(records.values.map { it.placement }, false)
            } else {
                if (records.isNotEmpty()) failedKey = key(records.values.map { it.placement })
                restoreAll()
            }
            return lastPresentation
        }
        pendingLayoutTraversals = 0
        val (planeBounds, origin) = plane.physicalBounds() ?: run {
            restoreAll()
            return lastPresentation
        }
        if (plane.windowToken != transaction.windowToken || source.windowToken != transaction.windowToken ||
            isDescendantOf(plane, source)) {
            restoreAll()
            return lastPresentation
        }
        val placements = transaction.pages.flatMap { page ->
            requireNotNull(page.foreground).mapNotNull { geometry ->
                val raw = geometry.rawBounds ?: return@mapNotNull null
                val clip = geometry.clippedBounds ?: return@mapNotNull null
                MainHomeForegroundPlacement(page.page, page.receipt, geometry.slot, raw, clip)
            }
        }
        // A page modal's actual view is the last foreground over its own page.
        val ordered = placements.sortedBy { it.slot.role == MainPageForegroundRole.MODAL }
        val currentKey = key(ordered)
        if (records.isEmpty() && failedKey == currentKey) return lastPresentation
        if (failedKey != currentKey) failedKey = null
        if (ordered.any { p -> p.clip.intersect(planeBounds) != p.clip ||
                !isRenderCurrent(p.page, p.receipt, false) }) {
            restoreAll()
            return lastPresentation
        }
        val active = ordered.map { it.slot.foreground }.toSet()
        var changed = false
        records.values.toList().filter { it.slot.foreground !in active }.forEach {
            restore(it)
            changed = true
        }
        for (placement in ordered) {
            val existing = records[placement.slot.foreground]
            val record = if (existing != null &&
                existing.receipt.authority === placement.receipt.authority &&
                existing.receipt.generation == placement.receipt.generation &&
                existing.page === placement.page && existing.slot === placement.slot) {
                existing
            } else {
                if (existing != null) restore(existing)
                adopt(placement) ?: run {
                    failedKey = currentKey
                    restoreAll()
                    return lastPresentation
                }.also { changed = true }
            }
            if (record.ownsMaterial && (record.placement.raw != placement.raw ||
                    record.placement.clip != placement.clip)) {
                record.slot.setMaterialOwned(false)
                record.ownsMaterial = false
            }
            record.receipt = placement.receipt
            record.placement = placement
            val pageHeight = transaction.pages.first { it.page === placement.page }.rawPage.let {
                it.bottom - it.top
            }
            record.host.place(placement, origin, pageHeight)
        }
        // One actual native z-order, no second modal renderer or material.
        val desired = ordered.mapNotNull { records[it.slot.foreground]?.host }
        if ((0 until plane.childCount).map { plane.getChildAt(it) } != desired) {
            desired.forEach(plane::bringChildToFront)
        }
        if (changed) onActualSourceChanged()
        val complete = transaction.pages.all { page ->
            requireNotNull(page.foreground).all { it.clippedBounds == null || it.transferred }
        } && ordered.all { p ->
            records[p.slot.foreground]?.let { record ->
                witness(p.page, p.receipt, p.slot) != null && record.host.actualClipMatches(p)
            } == true
        }
        if (!complete) clearMaterialOwnership()
        val next = MainHomeForegroundPresentation(ordered, complete)
        if (next != lastPresentation) lastPresentation = next
        return lastPresentation
    }

    /**
     * Actual renderer is responsible for checking its one shared backdrop's
     * fresh recorded source and exact consumer geometry. A geometry transfer
     * alone never invokes true or advertises glass.
     */
    fun syncMaterialOwnership(presentation: MainHomeForegroundPresentation,
        freshMaterialFor: (MainHomeForegroundPlacement) -> Boolean) {
        checkMain()
        val current = presentation === lastPresentation && presentation.complete
        records.values.forEach { record ->
            val placement = record.placement
            val shouldOwn = current && placement.slot.role == MainPageForegroundRole.CHROME &&
                isRenderCurrent(placement.page, placement.receipt, false) &&
                record.host.actualClipMatches(placement) && freshMaterialFor(placement)
            if (record.ownsMaterial != shouldOwn) {
                record.slot.setMaterialOwned(shouldOwn)
                record.ownsMaterial = shouldOwn
            }
        }
    }

    private fun adopt(placement: MainHomeForegroundPlacement): Record? {
        val slot = placement.slot
        val anchor = slot.anchor as? FrameLayout ?: return null
        val foreground = slot.foreground
        if (foreground.parent !== anchor || anchor.childCount != 1 ||
            !anchor.isAttachedToWindow || !foreground.isAttachedToWindow ||
            foreground.width != placement.raw.right - placement.raw.left ||
            foreground.height != placement.raw.bottom - placement.raw.top) return null
        val layout = foreground.layoutParams ?: return null
        val lifecycle = foreground.findViewTreeLifecycleOwner() ?: return null
        val viewModels = foreground.findViewTreeViewModelStoreOwner()
        val savedState = foreground.findViewTreeSavedStateRegistryOwner()
        val placeholder = View(anchor.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, foreground.height)
        }
        lateinit var record: Record
        val host = MainHomeForegroundHost(plane.context, slot, placeholder, layout.height,
            onRealHeightChanged = onActualSourceChanged,
            isInteractionCurrent = {
                isRenderCurrent(record.page, record.receipt, true)
            })
        // Bridge actual inherited owners on the TRANSFER PARENT. The real
        // foreground's existing direct owner tags and parent CompositionContext
        // stay untouched, so returning it restores the original owner chain.
        host.setViewTreeLifecycleOwner(lifecycle)
        viewModels?.let { host.setViewTreeViewModelStoreOwner(it) }
        savedState?.let { host.setViewTreeSavedStateRegistryOwner(it) }
        record = Record(placement.page, placement.receipt, slot, placeholder, host, layout, placement)
        records[foreground] = record
        try {
            anchor.removeView(foreground)
            anchor.addView(placeholder)
            plane.addView(host, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            host.addView(foreground, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (foreground.findViewTreeLifecycleOwner() !== lifecycle ||
                foreground.findViewTreeViewModelStoreOwner() !== viewModels ||
                foreground.findViewTreeSavedStateRegistryOwner() !== savedState ||
                !isRenderCurrent(placement.page, placement.receipt, false)) {
                restore(record)
                return null
            }
            return record
        } catch (failure: RuntimeException) {
            restore(record)
            return null
        }
    }

    fun retirePage(page: View) {
        checkMain()
        var changed = false
        records.values.toList().filter { it.page === page }.forEach {
            restore(it)
            changed = true
        }
        if (changed) {
            lastPresentation = MainHomeForegroundPresentation(emptyList(), false)
            onActualSourceChanged()
        }
    }

    private fun restore(record: Record) {
        if (records[record.slot.foreground] !== record) return
        records.remove(record.slot.foreground)
        val foreground = record.slot.foreground
        if (record.ownsMaterial) record.slot.setMaterialOwned(false)
        record.ownsMaterial = false
        if (foreground.parent === record.host) record.host.removeView(foreground)
        // Never remove another owner's replacement child or place a destroyed
        // foreign view in a new anchor. Original registered anchor is exact.
        val anchor = record.slot.anchor
        if (record.placeholder.parent === anchor) anchor.removeView(record.placeholder)
        if (foreground.parent == null && anchor.childCount == 0) {
            anchor.addView(foreground, record.originalParams)
        }
        if (record.host.parent === plane) plane.removeView(record.host)
    }

    private fun clearMaterialOwnership() {
        records.values.forEach { record ->
            if (record.ownsMaterial) {
                record.slot.setMaterialOwned(false)
                record.ownsMaterial = false
            }
        }
    }

    fun restoreAll() {
        checkMain()
        pendingLayoutTraversals = 0
        val had = records.isNotEmpty()
        records.values.toList().forEach(::restore)
        lastPresentation = MainHomeForegroundPresentation(emptyList(), false)
        if (had) onActualSourceChanged()
    }

    override fun close() {
        checkMain()
        if (closed) return
        restoreAll()
        closed = true
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var current = view.parent as? View
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }
}
