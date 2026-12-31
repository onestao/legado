package io.legado.app.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.viewpager.widget.ViewPager
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.ui.widget.GlassContentRevisionSource

/**
 * Main's glass consumers are siblings of this one actual content producer.
 * Observe Android's hardware invalidation at their common parent, distinguishing
 * the direct content child from the bottom controls and other screen chrome.
 */
class MainGlassRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {
    @RequiresApi(26)
    override fun onDescendantInvalidated(child: View, target: View) {
        if (child.id == R.id.content_container) {
            (child as? MainGlassContentLayout)?.noteContentDamage(target)
        }
        super.onDescendantInvalidated(child, target)
    }
}

/**
 * Only this explicitly opted-in producer uses the hardware damage generation.
 * Structural/layout requests are conservative extra events. Ordinary ViewGroup
 * glass sources continue using the existing cache policy.
 */
internal class MainGlassContentLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr), GlassContentRevisionSource {
    private var revision = 0L
    private var pageDamageClassifier: ((View) -> Boolean)? = null

    internal fun setPageDamageClassifier(classifier: ((View) -> Boolean)?) {
        pageDamageClassifier = classifier
    }
    // In the explicit common-route fixture the real producer is mounted in an
    // AndroidView instead of MainGlassRootLayout. Observe native damage here,
    // exactly once per frame; never infer a source revision from a glass draw.
    private var routeSourceDamageObserver: (() -> Unit)? = null
    private var routeSourceDamagePending = false
    private val routeSourceDamageDispatch = Runnable {
        routeSourceDamagePending = false
        routeSourceDamageObserver?.invoke()
    }

    internal fun setRouteSourceDamageObserver(observer: (() -> Unit)?) {
        removeCallbacks(routeSourceDamageDispatch)
        routeSourceDamagePending = false
        routeSourceDamageObserver = observer
        noteRouteSourceDamage()
    }

    private fun noteRouteSourceDamage() {
        if (routeSourceDamageObserver == null || routeSourceDamagePending || !isAttachedToWindow) return
        routeSourceDamagePending = true
        postOnAnimation(routeSourceDamageDispatch)
    }

    @RequiresApi(26)
    override fun onDescendantInvalidated(child: View, target: View) {
        if (pageDamageClassifier?.invoke(target) != true) noteRouteSourceDamage()
        super.onDescendantInvalidated(child, target)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        noteRouteSourceDamage()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(routeSourceDamageDispatch)
        routeSourceDamagePending = false
        super.onDetachedFromWindow()
    }

    private var lastNormalDrawRevision: Long? = null
    private var proxyRecordDepth = 0
    private var eventTrace: MainGlassEventTrace? = null
    private val unobservedDrawListeners = linkedSetOf<Runnable>()
    override val glassContentRevision: Long?
        get() = if (Build.VERSION.SDK_INT >= 26 && id == R.id.content_container &&
            parent is MainGlassRootLayout && isAttachedToWindow && isHardwareAccelerated) revision else null
    internal val glassProxyRecordDepthForTest: Int get() = proxyRecordDepth
    internal val glassFallbackListenerCountForTest: Int get() = unobservedDrawListeners.size

    override fun addUnobservedDrawListener(listener: Runnable) {
        unobservedDrawListeners.add(listener)
    }

    override fun removeUnobservedDrawListener(listener: Runnable) {
        unobservedDrawListeners.remove(listener)
    }
    internal var glassNormalDrawFallbackEvents: Long = 0
        private set
    internal var glassDamageEvents: Long = 0
        private set
    internal var glassLayoutEvents: Long = 0
        private set

    internal fun noteContentDamage(target: View? = null) {
        // Only the exact registered direct page's stable disjoint bounds may
        // exclude damage. Null, unknown, visible, moving and layout remain.
        if (target != null && pageDamageClassifier?.invoke(target) == true) return
        noteRouteSourceDamage()
        revision++
        if (BuildConfig.DEBUG) {
            glassDamageEvents++
            eventTrace?.damage(this, target, proxyRecordDepth != 0)
        }
    }

    internal fun notePageViewportChange() = noteLayoutChange("pageViewport")

    private fun noteLayoutChange(kind: String) {
        noteRouteSourceDamage()
        revision++
        if (BuildConfig.DEBUG) {
            glassLayoutEvents++
            eventTrace?.event(kind, proxyRecordDepth != 0)
            if (kind == "requestLayout") eventTrace?.layoutRequest()
        }
    }

    internal fun beginGlassEventTraceForTest() {
        check(BuildConfig.DEBUG && context.packageName == "io.legado.app.tts.test")
        check(Looper.myLooper() == Looper.getMainLooper() && eventTrace == null)
        eventTrace = MainGlassEventTrace(SystemClock.uptimeMillis(), revision)
    }

    internal fun endGlassEventTraceForTest(): String {
        check(BuildConfig.DEBUG && context.packageName == "io.legado.app.tts.test")
        check(Looper.myLooper() == Looper.getMainLooper())
        val trace = checkNotNull(eventTrace)
        eventTrace = null
        return trace.summary(SystemClock.uptimeMillis(), revision)
    }

    override fun <T> withGlassProxyRecord(block: () -> T): T {
        // An actual nested proxy recording may unwind through an exception.
        // Do not classify its source traversal as a new normal source frame.
        proxyRecordDepth++
        eventTrace?.event("proxyRecordBegin", true)
        return try {
            block()
        } finally {
            eventTrace?.event("proxyRecordEnd", true)
            proxyRecordDepth--
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (canvas.isHardwareAccelerated) {
            eventTrace?.event("dispatchDraw", proxyRecordDepth != 0)
        }
        if (proxyRecordDepth == 0 && canvas.isHardwareAccelerated &&
            glassContentRevision != null) {
            // HWUI may coalesce damage before re-recording a producer display
            // list. If an actual normal source draw arrives without any new
            // producer event since its last normal draw, conservatively mark
            // this frame. A sibling-only render of a cached display list does
            // not execute dispatchDraw, and the proxy traversal is excluded.
            if (lastNormalDrawRevision == revision) {
                revision++
                if (BuildConfig.DEBUG) {
                    glassNormalDrawFallbackEvents++
                    eventTrace?.event("normalDrawFallback", false)
                }
                // This source's renderer already ran before traversal. Only
                // notify the registered consumers, never invalidate the
                // producer or post a recurring refresh.
                unobservedDrawListeners.forEach { it.run() }
            }
            lastNormalDrawRevision = revision
        }
        super.dispatchDraw(canvas)
    }

    override fun requestLayout() {
        noteLayoutChange("requestLayout")
        super.requestLayout()
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        noteLayoutChange("addView")
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        noteLayoutChange("removeView")
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) noteLayoutChange("onLayoutChanged") else eventTrace?.event("onLayoutUnchanged", proxyRecordDepth != 0)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl || t != oldt) noteContentDamage()
    }
}


/** Exists only for a bounded, explicitly armed disposable debug device fixture.
 * No View reference, text, book data, drawable content, or process-wide logger. */
private class MainGlassEventTrace(private val started: Long, private val initialRevision: Long) {
    private val events = linkedMapOf<String, Int>()
    private val damageTargets = linkedMapOf<String, Int>()
    private val requests = linkedMapOf<String, Int>()
    private var stackSamples = 0

    private fun count(map: MutableMap<String, Int>, key: String, limit: Int) {
        val bucket = if (map.containsKey(key) || map.size < limit) key else "other"
        map[bucket] = (map[bucket] ?: 0) + 1
    }

    fun event(kind: String, inProxy: Boolean) {
        count(events, "$kind/proxy=$inProxy", 24)
    }

    private fun identity(view: View): String =
        view.javaClass.name + "#id=" + view.id.toUInt().toString(16) + "/visibility=" + view.visibility

    fun damage(source: View, target: View?, inProxy: Boolean) {
        event(if (target == null) "sourceScrollDamage" else "rootHwDamage", inProxy)
        if (target == null) return
        // The previous trace stopped at four anonymous LinearLayouts, so
        // it could not distinguish the current page from an offscreen retained
        // ViewPager page. Capture only geometry and class/ID, never text,
        // accessibility labels, drawable contents or View.toString().
        fun geometry(view: View): String {
            val rect = Rect()
            val visible = view.getGlobalVisibleRect(rect)
            val inside = if(visible) rect.toShortString() else "none"
            val index = (view.parent as? ViewGroup)?.indexOfChild(view) ?: -1
            return identity(view) + "/child=$index/local=" +
                Rect(view.left,view.top,view.right,view.bottom).toShortString() +
                "/visible=$inside/shown=${view.isShown}/alpha=${view.alpha}"
        }
        val chain = ArrayList<String>(12)
        var node: View? = target
        var pagerPage: View? = null
        var pager: ViewPager? = null
        var branch: View? = null
        var hops = 0
        while(node != null && node !== source && hops++ < 32) {
            val value = node
            val parent = value.parent as? View
            if(chain.size < 12) chain.add(identity(value))
            if(parent is ViewPager && pager == null) {
                pagerPage = value
                pager = parent
            }
            if(parent === source) branch = value
            node = parent
        }
        val page = pagerPage?.let(::geometry) ?: "none"
        val pagerState = pager?.let{geometry(it)+"/current=${it.currentItem}/scrollX=${it.scrollX}"} ?: "none"
        val targetState = if(target is TextView)
            "/selected=${target.isSelected}/focus=${target.hasFocus()}/ellipsize=${target.ellipsize}" else ""
        val directBranch = branch?.let(::identity) ?: "unknown"
        count(damageTargets, identity(source) + "/directBranch=" + directBranch +
            "/target=" + geometry(target) + targetState + "/page=" + page +
            "/pager=" + pagerState + "<-" + chain.joinToString("<-") + "/proxy=$inProxy", 8)
    }

    fun layoutRequest() {
        // Sample at most 24 stacks during the armed window and retain at most
        // eight distinct class/method slices; no stack arguments or data.
        if (stackSamples >= 24) return
        stackSamples++
        val frames = Throwable().stackTrace.asSequence()
            .dropWhile { it.className == javaClass.name || it.className == MainGlassContentLayout::class.java.name }
            .map { it.className + "." + it.methodName }
            .distinct()
            .take(14)
            .joinToString("<-")
        count(requests, frames, 8)
    }

    fun summary(ended: Long, finalRevision: Long): String =
        "windowMs=${ended-started} producer=${initialRevision}->${finalRevision} events=$events " +
            "damageTargets=$damageTargets layoutStackSamples=$stackSamples layoutStacks=$requests"
}
