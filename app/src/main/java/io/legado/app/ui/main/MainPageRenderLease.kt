package io.legado.app.ui.main

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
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
    private val canInteract: () -> Boolean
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
        val provenOffscreen: Boolean
    )

    private class Page(val root: View, val owner: LifecycleOwner) {
        val observers = linkedSetOf<(MainPageRenderLease?) -> Unit>()
        var registered = false
        var attached = root.isAttachedToWindow
        var lease: MainPageRenderLease? = null
        var geometry: Geometry? = null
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
    private var tree: ViewTreeObserver? = null
    private val drawObserver = ViewTreeObserver.OnPreDrawListener { refresh(); true }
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
            if (!page.registered && page.observers.isEmpty()) remove(page)
        }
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
            ordinary && rect == null && !raw.intersect(viewport.bounds).hasArea)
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
                    page.geometry = actual
                    if (next != page.lease) {
                        page.lease = next
                        changed += page to next
                    }
                }
                if (geometryChanged) source.notePageViewportChange()
                changed.forEach { (page, receipt) ->
                    if (pages[page.root] === page && page.lease == receipt) {
                        page.observers.toList().forEach { observer ->
                            if (pages[page.root] === page && page.lease == receipt &&
                                observer in page.observers) observer(receipt)
                        }
                    }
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
        if (wasLeased) page.observers.toList().forEach { it(null) }
    }

    private fun revokeAll() {
        val visible = pages.values.filter { it.lease != null }
        val hadGeometry = pages.values.any { it.geometry?.visible != null }
        pages.values.forEach { it.geometry = null; it.lease = null }
        if (hadGeometry) source.notePageViewportChange()
        visible.forEach { page -> page.observers.toList().forEach { it(null) } }
    }

    private fun remove(page: Page) {
        if (pages[page.root] !== page) return
        pages.remove(page.root)
        page.registered = false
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
