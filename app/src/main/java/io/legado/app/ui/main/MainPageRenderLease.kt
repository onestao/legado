package io.legado.app.ui.main

import android.graphics.Point
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.viewpager.widget.ViewPager

/**
 * One Activity-owned observer, installed on the actual content producer. Only
 * registered direct fragment roots can acquire or classify a receipt. Children
 * cannot acquire a separate lease. The fragment's data lifetime is independent.
 */
internal class MainPageRenderOwner(
    private val pager: ViewPager,
    private val source: MainGlassContentLayout,
    private val activity: LifecycleOwner,
    private val selectedRoot: () -> View?,
    private val canInteract: () -> Boolean,
    private val onViewportTransaction: (MainPageViewportTransaction?) -> Unit = {},
    private val transferredForeground: (View, MainPageRenderLease, MainPageForegroundSlot) -> MainHomeTransferredForeground? =
        { _, _, _ -> null },
    private val onForegroundRetiring: (View) -> Unit = {},
    private val onBeforeDraw: (MainPageViewportTransaction?) -> Unit = {}
) : AutoCloseable, DefaultLifecycleObserver {

    private data class Viewport(
        val bounds: MainPageViewportRect,
        val offsetX: Int,
        val offsetY: Int,
        val ordinary: Boolean
    )

    private data class Geometry(
        val visible: MainPageViewportRect?,
        val viewport: MainPageViewportRect?,
        val rawPage: MainPageViewportRect?,
        val provenOffscreen: Boolean,
        val axisAligned: Boolean = false
    )

    private class Page(val root: View, val owner: LifecycleOwner) {
        val observers = linkedSetOf<(MainPageRenderLease?) -> Unit>()
        var registered = false
        var attached = root.isAttachedToWindow
        var lease: MainPageRenderLease? = null
        var geometry: Geometry? = null
        var foregroundSlots: List<MainPageForegroundSlot>? = null
        var firstDrawGate: ((Int) -> Boolean)? = null
        var firstDrawGeneration: Long? = null
        var firstDrawDeferrals = 0
        var firstDrawFinished = false
        lateinit var lifecycle: DefaultLifecycleObserver
        lateinit var attach: View.OnAttachStateChangeListener
    }

    private val pages = linkedMapOf<View, Page>()
    private val admission = MainPageRenderAdmission()
    private var closed = false
    private var sourceAttached = source.isAttachedToWindow
    private var refreshing = false
    private var refreshAgain = false
    private var moving = false
    private var viewportTransaction: MainPageViewportTransaction? = null
    private var foregroundDirty = false
    private var tree: ViewTreeObserver? = null
    private val drawObserver = ViewTreeObserver.OnPreDrawListener {
        refresh()
        val ready = allowCurrentVisiblePageFirstDraw()
        if (ready) onBeforeDraw(viewportTransaction)
        ready
    }
    private val layoutObserver = ViewTreeObserver.OnGlobalLayoutListener { refresh() }
    private val scrollObserver = ViewTreeObserver.OnScrollChangedListener { refresh() }
    private val pagerObserver = object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) = refresh()
        override fun onPageSelected(position: Int) = refresh()
        override fun onPageScrollStateChanged(state: Int) {
            moving = state != ViewPager.SCROLL_STATE_IDLE
            refresh()
        }
    }
    private val sourceAttach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { sourceAttached = true; bindTree(); refresh() }
        override fun onViewDetachedFromWindow(v: View) {
            sourceAttached = false
            unbindTree()
            revokeAll()
        }
    }

    init {
        checkMain()
        source.addOnAttachStateChangeListener(sourceAttach)
        pager.addOnPageChangeListener(pagerObserver)
        source.setPageDamageClassifier(::canIgnoreDamage)
        activity.lifecycle.addObserver(this)
        bindTree()
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    private fun bindTree() {
        if (closed || !source.isAttachedToWindow) return
        val observer = source.viewTreeObserver
        if (tree === observer) return
        unbindTree()
        tree = observer
        observer.addOnPreDrawListener(drawObserver)
        observer.addOnGlobalLayoutListener(layoutObserver)
        observer.addOnScrollChangedListener(scrollObserver)
    }

    private fun unbindTree() {
        tree?.takeIf { it.isAlive }?.let {
            it.removeOnPreDrawListener(drawObserver)
            it.removeOnGlobalLayoutListener(layoutObserver)
            it.removeOnScrollChangedListener(scrollObserver)
        }
        tree = null
    }

    private fun obtain(root: View, owner: LifecycleOwner): Page {
        pages[root]?.let {
            check(it.owner === owner) { "A main page root cannot have two view lifecycles" }
            return it
        }
        val page = Page(root, owner)
        page.lifecycle = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = refresh()
            override fun onResume(owner: LifecycleOwner) = refresh()
            override fun onPause(owner: LifecycleOwner) = refresh()
            override fun onStop(owner: LifecycleOwner) = refresh()
            override fun onDestroy(owner: LifecycleOwner) = remove(page)
        }
        page.attach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { page.attached = true; refresh() }
            override fun onViewDetachedFromWindow(v: View) {
                page.attached = false
                revoke(page)
            }
        }
        pages[root] = page
        root.addOnAttachStateChangeListener(page.attach)
        owner.lifecycle.addObserver(page.lifecycle)
        return page
    }

    /** Registration comes only from actual FragmentLifecycleCallbacks, not an observer's payload. */
    fun register(root: View, owner: LifecycleOwner) {
        checkMain()
        if (closed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        val page = obtain(root, owner)
        page.registered = true
        refresh()
    }

    fun observe(root: View, owner: LifecycleOwner, observer: (MainPageRenderLease?) -> Unit): AutoCloseable {
        checkMain()
        if (closed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            observer(null)
            return AutoCloseable {}
        }
        // Fragment.onViewCreated may subscribe immediately before the host's
        // FragmentLifecycleCallbacks registration. No receipt until registered.
        val page = obtain(root, owner)
        if (page.registered) refresh()
        page.observers.add(observer)
        observer(page.lease)
        return AutoCloseable {
            checkMain()
            page.observers.remove(observer)
            if (!page.registered && page.observers.isEmpty() && page.foregroundSlots == null &&
                page.firstDrawGate == null) remove(page)
        }
    }

    /**
     * Real page composition may first acquire its render lease during this
     * actual window OnPreDraw, after measure. A gate can defer at most two
     * traversals per render generation while the actual newly mounted child
     * gets measured. It cannot block hidden pages or indefinitely freeze HOME.
     */
    fun registerFirstDrawGate(root: View, owner: LifecycleOwner, gate: (Int) -> Boolean): AutoCloseable {
        checkMain()
        if (closed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return AutoCloseable {}
        val page = obtain(root, owner)
        check(page.firstDrawGate == null) { "The page already owns first-draw readiness" }
        page.firstDrawGate = gate
        return AutoCloseable {
            checkMain()
            if (pages[root] === page && page.firstDrawGate === gate) {
                page.firstDrawGate = null
                if (!page.registered && page.observers.isEmpty() && page.foregroundSlots == null) remove(page)
            }
        }
    }

    private fun allowCurrentVisiblePageFirstDraw(): Boolean {
        var draw = true
        pages.values.toList().forEach { page ->
            val receipt = page.lease ?: return@forEach
            val gate = page.firstDrawGate ?: return@forEach
            if (!isCurrent(page.root, receipt, requireInteraction = false)) return@forEach
            if (page.firstDrawGeneration != receipt.generation) {
                page.firstDrawGeneration = receipt.generation
                page.firstDrawDeferrals = 0
                page.firstDrawFinished = false
            }
            if (page.firstDrawFinished) return@forEach
            val remaining = (2 - page.firstDrawDeferrals).coerceAtLeast(0)
            val ready = gate(remaining)
            // The callback may synchronously retire/recreate the page's actual
            // mount. A retired lease never spends another traversal's budget.
            if (pages[page.root] !== page ||
                page.lease?.generation != receipt.generation) return@forEach
            if (ready || remaining == 0) {
                page.firstDrawFinished = true
            } else {
                page.firstDrawDeferrals++
                draw = false
            }
        }
        return draw
    }

    /** Declarations share the exact existing direct page/lifecycle admission. */
    fun registerForegroundSlots(
        root: View,
        owner: LifecycleOwner,
        slots: List<MainPageForegroundSlot>
    ): AutoCloseable {
        checkMain()
        if (closed || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return AutoCloseable {}
        require(slots.isNotEmpty())
        require(slots.map { it.anchor }.distinct().size == slots.size)
        require(slots.map { it.foreground }.distinct().size == slots.size)
        require(slots.all { slot ->
            slot.anchor !== root && isDescendantOf(slot.anchor, root) &&
                slot.foreground.parent === slot.anchor && slot.anchor.childCount == 1
        }) { "Foreground must be the exact direct child of its authored in-page anchor" }
        require(slots.none { slot -> slots.any { other ->
            slot !== other && isDescendantOf(slot.anchor, other.anchor)
        } }) { "Foreground anchors must be disjoint" }
        val page = obtain(root, owner)
        check(page.foregroundSlots == null) { "The page already owns foreground declarations" }
        val declaration = slots.toList()
        page.foregroundSlots = declaration
        foregroundDirty = true
        refresh()
        return AutoCloseable {
            checkMain()
            if (pages[root] === page && page.foregroundSlots === declaration) {
                // Restore the exact native child before its adapter disposes
                // the original layout/owner.
                onForegroundRetiring(page.root)
                page.foregroundSlots = null
                foregroundDirty = true
                if (!page.registered && page.observers.isEmpty() && page.firstDrawGate == null) remove(page)
                else refresh()
            }
        }
    }

    /** A D2 consumer must validate its exact current transaction before adoption. */
    fun isViewportTransactionCurrent(transaction: MainPageViewportTransaction): Boolean {
        checkMain()
        return !closed && transaction === viewportTransaction &&
            transaction == buildViewportTransaction()
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var parent: View? = child.parent as? View
        while (parent != null) {
            if (parent === ancestor) return true
            parent = parent.parent as? View
        }
        return false
    }

    private fun actualForegroundGeometry(
        page: Page,
        geometry: Geometry,
        slot: MainPageForegroundSlot
    ): MainPageForegroundGeometry {
        val anchor = slot.anchor
        // D2 may adopt the exact same real foreground into an attached
        // sibling plane. Its in-page placeholder proves geometry only; actual
        // transferred native clip is separately verified by the transfer owner.
        val witness = page.lease?.let { transferredForeground(page.root, it, slot) }
        val direct = slot.foreground.parent === anchor && anchor.childCount == 1
        val moved = witness != null && witness.page === page.root &&
            witness.renderGeneration == page.lease?.generation && witness.slot === slot &&
            witness.placeholder.parent === anchor && anchor.childCount == 1 &&
            slot.foreground.parent === witness.host && witness.host.isAttachedToWindow &&
            witness.host.windowToken == source.windowToken && !isDescendantOf(witness.host, source)
        val anchored = if (moved) checkNotNull(witness).placeholder else slot.foreground
        if (!geometry.axisAligned || !isDescendantOf(anchor, page.root) ||
            (!direct && !moved) ||
            !anchor.isAttachedToWindow || anchor.windowToken != source.windowToken ||
            !untransformedAncestors(anchor) || !untransformedAncestors(anchored)) {
            return MainPageForegroundGeometry(slot, null, null, false, moved)
        }
        // getGlobalVisibleRect's offset includes a View's own scroll; add
        // that scroll back to locate its actual local origin in the same
        // root coordinate space as the page's raw rectangle.
        val physical = Rect()
        val offset = Point()
        if (anchor.windowVisibility != View.VISIBLE) {
            return MainPageForegroundGeometry(slot, null, null, false, moved)
        }
        // An explicitly hidden ancestor has no painted child even before its
        // first layout. A visible-but-unmeasured anchor is NOT an absent slot.
        if (!anchor.isShown) return MainPageForegroundGeometry(slot, null, null, true, moved)
        if (!anchor.isLaidOut || anchor.isLayoutRequested ||
            !anchored.isLaidOut || anchored.isLayoutRequested ||
            anchored.visibility != View.VISIBLE ||
            anchored.left != 0 || anchored.top != 0 ||
            anchored.width != anchor.width || anchored.height != anchor.height ||
            slot.foreground.visibility != View.VISIBLE) {
            return MainPageForegroundGeometry(slot, null, null, false, moved)
        }
        // Real zero-height/fully clipped anchors have no material segment.
        if (anchor.width <= 0 || anchor.height <= 0 ||
            !anchor.getGlobalVisibleRect(physical, offset)) {
            return MainPageForegroundGeometry(slot, null, null, true, moved)
        }
        val foregroundVisible = Rect()
        if (!anchored.getGlobalVisibleRect(foregroundVisible) ||
            foregroundVisible != physical) return MainPageForegroundGeometry(slot, null, null, false, moved)
        val raw = MainPageViewportRect(
            offset.x + anchor.scrollX, offset.y + anchor.scrollY,
            offset.x + anchor.scrollX + anchor.width, offset.y + anchor.scrollY + anchor.height
        )
        val actual = MainPageViewportRect(physical.left, physical.top, physical.right, physical.bottom)
            .intersect(requireNotNull(geometry.viewport)).takeIf { it.hasArea }
        val expected = raw.intersect(requireNotNull(geometry.visible)).takeIf { it.hasArea }
        // A nested ScrollView/ancestor may clip the actual compact header
        // more tightly than the page itself. Never enlarge that native clip.
        val verified = raw.hasArea && actual != null && expected != null &&
            actual.intersect(expected) == actual
        return MainPageForegroundGeometry(slot, raw, actual, verified, moved)
    }

    private fun buildViewportTransaction(): MainPageViewportTransaction? {
        val viewport = viewport() ?: return null
        val token = source.windowToken ?: return null
        val visible = pages.values.mapNotNull { page ->
            val receipt = page.lease ?: return@mapNotNull null
            val actual = geometry(page, viewport)
            val raw = actual.rawPage ?: return@mapNotNull null
            val clipped = actual.visible ?: return@mapNotNull null
            MainPageViewportEntry(page.root, receipt, raw, clipped, actual.axisAligned,
                page.foregroundSlots?.map { actualForegroundGeometry(page, actual, it) })
        }.sortedWith(compareBy<MainPageViewportEntry> { it.rawPage.left }.thenBy { it.rawPage.top })
        // A restore/unknown direct renderer must not quietly disappear from
        // the optical coverage requirement just because it has no lease yet.
        val visibleRoots = (0 until pager.childCount).map { pager.getChildAt(it) }.filter { child ->
            globalVisible(child)?.intersect(viewport.bounds)?.hasArea == true
        }
        val coversActualChildren = visibleRoots.size == visible.size &&
            visibleRoots.all { root -> visible.any { it.page === root } } &&
            visible.all { entry -> pages[entry.page]?.let { interaction(it) == entry.receipt.interactive } == true }
        return MainPageViewportTransaction(source, token, viewport.bounds, coversActualChildren, visible)
    }

    private fun publishViewportTransaction(force: Boolean = false, observedViewport: Viewport? = viewport()) {
        // The incumbent route has no foreground consumers yet. Avoid redoing
        // geometry on stationary frames unless an authored slot needs live
        // geometry (its header can resize independently of the page root).
        val previous = viewportTransaction
        if (!force && !foregroundDirty && previous != null && previous.coversActualVisiblePagerChildren &&
            previous.windowToken == source.windowToken &&
            previous.viewport == observedViewport?.bounds &&
            pages.values.none { it.lease != null && it.foregroundSlots != null } &&
            (0 until pager.childCount).all { index ->
                pages[pager.getChildAt(index)]?.let {
                    it.registered && (it.lease != null || it.geometry?.provenOffscreen == true)
                } == true
            }) return
        foregroundDirty = false
        val next = buildViewportTransaction()
        if (next == viewportTransaction) return
        viewportTransaction = next
        onViewportTransaction(next)
    }

    fun isCurrent(root: View, lease: MainPageRenderLease, requireInteraction: Boolean): Boolean {
        checkMain()
        val page = pages[root] ?: return false
        val current = page.lease ?: return false
        if (closed || !admission.isSameRender(lease, current)) return false
        val actual = geometry(page)
        return actual.visible != null && (!requireInteraction || (
            lease.interactive && current.interactive &&
                lease.interactionGeneration == current.interactionGeneration && interaction(page)
        ))
    }

    override fun onStart(owner: LifecycleOwner) = refresh()
    override fun onResume(owner: LifecycleOwner) = refresh()
    override fun onPause(owner: LifecycleOwner) = refresh()
    override fun onStop(owner: LifecycleOwner) = refresh()
    override fun onDestroy(owner: LifecycleOwner) = close()

    private fun interaction(page: Page): Boolean =
        !moving && page.root === selectedRoot() &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            page.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            canInteract()

    private fun globalVisible(view: View): MainPageViewportRect? {
        val rect = Rect()
        return if (view.isShown && view.windowVisibility == View.VISIBLE &&
            view.getGlobalVisibleRect(rect)) MainPageViewportRect(rect.left, rect.top, rect.right, rect.bottom).takeIf { it.hasArea }
        else null
    }

    private fun viewport(): Viewport? {
        if (!sourceAttached || !source.isAttachedToWindow || !pager.isAttachedToWindow ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return null
        val sourceRect = globalVisible(source) ?: return null
        val pagerRect = Rect()
        val pagerOffset = android.graphics.Point()
        if (!pager.isShown || pager.windowVisibility != View.VISIBLE ||
            !pager.getGlobalVisibleRect(pagerRect, pagerOffset)) return null
        val bounds = sourceRect.intersect(MainPageViewportRect(
            pagerRect.left, pagerRect.top, pagerRect.right, pagerRect.bottom
        )).takeIf { it.hasArea } ?: return null
        val ordinary = pager.isLaidOut && source.isLaidOut &&
            !pager.isLayoutRequested && !source.isLayoutRequested &&
            pager.parent === source && pager.clipChildren && untransformedAncestors(pager)
        return Viewport(bounds, pagerOffset.x, pagerOffset.y, ordinary)
    }

    private fun geometry(page: Page, viewport: Viewport? = viewport()): Geometry {
        val root = page.root
        if (viewport == null || !page.registered || !page.attached ||
            root.parent !== pager || !root.isAttachedToWindow ||
            root.windowToken != source.windowToken ||
            !page.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return Geometry(null, null, null, false)

        val rect = globalVisible(root)?.intersect(viewport.bounds)?.takeIf { it.hasArea }
        // Android globalOffset includes the pager's own scroll, so these
        // are direct page layout coordinates, not currentItem estimates.
        val raw = MainPageViewportRect(
            viewport.offsetX + root.left, viewport.offsetY + root.top,
            viewport.offsetX + root.right, viewport.offsetY + root.bottom
        )
        // Offscreen damage is only classifiable for an ordinary positive-size
        // direct root with a proven disjoint untransformed rectangle in the
        // *same* source coordinate system. Uncertain geometry stays damage.
        val ordinary = viewport.ordinary && root.isLaidOut && !root.isLayoutRequested &&
            root.matrix.isIdentity && root.animation == null &&
            root.visibility == View.VISIBLE && root.alpha == 1f && root.isShown && raw.hasArea
        return Geometry(rect, viewport.bounds, raw,
            ordinary && rect == null && !raw.intersect(viewport.bounds).hasArea,
            ordinary && rect != null && raw.intersect(viewport.bounds) == rect)
    }

    private fun untransformedAncestors(view: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (!current.matrix.isIdentity || current.animation != null) return false
            current = current.parent as? View
        }
        return true
    }

    fun refresh() {
        checkMain()
        if (closed) return
        if (refreshing) {
            refreshAgain = true
            return
        }
        refreshing = true
        try {
            do {
                refreshAgain = false
                val changed = ArrayList<Pair<Page, MainPageRenderLease?>>()
                var geometryChanged = false
                var viewportChanged = false
                // Publish the complete membership transaction before any owner
                // callback, so an old page cannot commit during another's entry.
                val viewport = viewport()
                pages.values.toList().forEach { page ->
                    val previous = page.geometry
                    val actual = geometry(page, viewport)
                    val next = admission.next(page.lease, actual.visible != null, interaction(page))
                    if ((previous?.visible != null || actual.visible != null) &&
                        (previous?.visible != actual.visible || previous?.rawPage != actual.rawPage ||
                            previous?.viewport != actual.viewport)) geometryChanged = true
                    if (previous != actual) viewportChanged = true
                    page.geometry = actual
                    if (next != page.lease) {
                        page.lease = next
                        changed += page to next
                    }
                }
                if (geometryChanged) source.notePageViewportChange()
                changed.forEach { (page, receipt) ->
                    if (receipt == null) onForegroundRetiring(page.root)
                }
                changed.forEach { (page, receipt) ->
                    if (pages[page.root] === page && page.lease == receipt) {
                        page.observers.toList().forEach { observer ->
                            if (pages[page.root] === page && page.lease == receipt &&
                                observer in page.observers) observer(receipt)
                        }
                    }
                }
                if (!closed && !refreshAgain) {
                    publishViewportTransaction(force = viewportChanged || changed.isNotEmpty(), observedViewport = viewport)
                } else if (viewportChanged || changed.isNotEmpty()) {
                    // A page observer may synchronously enter a new layout /
                    // register / revoke. Carry the change into the next complete
                    // transaction instead of losing it when intermediate
                    // geometry has already been stored.
                    foregroundDirty = true
                }
            } while (refreshAgain && !closed)
        } finally {
            refreshing = false
        }
    }

    /** Called on actual HW invalidation. Unknown/decor/visible/layout-changing damage stays conservative. */
    private fun canIgnoreDamage(target: View): Boolean {
        if (closed || refreshing || moving) return false
        var node: View? = target
        while (node != null && node.parent !== pager) node = node.parent as? View
        val page = pages[node ?: return false] ?: return false
        val prior = page.geometry ?: return false
        if (page.lease != null || !prior.provenOffscreen) return false
        // No publication here: invalidation can occur inside a drawing/layout
        // request. The next real pager/tree event publishes the transaction.
        val actual = geometry(page)
        return actual.provenOffscreen && prior == actual
    }

    private fun revoke(page: Page) {
        val wasVisible = page.geometry?.visible != null
        val wasLeased = page.lease != null
        page.geometry = null
        page.lease = null
        if (wasVisible) source.notePageViewportChange()
        if (wasLeased) {
            onForegroundRetiring(page.root)
            page.observers.toList().forEach { it(null) }
        }
        if (wasVisible || wasLeased) {
            if (refreshing) refreshAgain = true else publishViewportTransaction(force = true)
        }
    }

    private fun revokeAll() {
        val visible = pages.values.filter { it.lease != null }
        val hadGeometry = pages.values.any { it.geometry?.visible != null }
        pages.values.forEach { it.geometry = null; it.lease = null }
        if (hadGeometry) source.notePageViewportChange()
        visible.forEach { page ->
            onForegroundRetiring(page.root)
            page.observers.toList().forEach { it(null) }
        }
        if (viewportTransaction != null) {
            viewportTransaction = null
            onViewportTransaction(null)
        }
    }

    private fun remove(page: Page) {
        if (pages[page.root] !== page) return
        pages.remove(page.root)
        page.registered = false
        onForegroundRetiring(page.root)
        page.foregroundSlots = null
        page.firstDrawGate = null
        revoke(page)
        page.root.removeOnAttachStateChangeListener(page.attach)
        page.owner.lifecycle.removeObserver(page.lifecycle)
        page.observers.clear()
    }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        revokeAll()
        source.setPageDamageClassifier(null)
        pager.removeOnPageChangeListener(pagerObserver)
        source.removeOnAttachStateChangeListener(sourceAttach)
        unbindTree()
        activity.lifecycle.removeObserver(this)
        pages.values.toList().forEach(::remove)
    }
}
