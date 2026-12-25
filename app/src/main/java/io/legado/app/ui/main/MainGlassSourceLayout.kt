package io.legado.app.ui.main

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.constraintlayout.widget.ConstraintLayout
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
            (child as? MainGlassContentLayout)?.noteContentDamage()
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
    private var lastNormalDrawRevision: Long? = null
    private var proxyRecordDepth = 0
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

    internal fun noteContentDamage() {
        revision++
        if (BuildConfig.DEBUG) glassDamageEvents++
    }

    private fun noteLayoutChange() {
        revision++
        if (BuildConfig.DEBUG) glassLayoutEvents++
    }

    override fun <T> withGlassProxyRecord(block: () -> T): T {
        // An actual nested proxy recording may unwind through an exception.
        // Do not classify its source traversal as a new normal source frame.
        proxyRecordDepth++
        return try {
            block()
        } finally {
            proxyRecordDepth--
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (proxyRecordDepth == 0 && canvas.isHardwareAccelerated &&
            glassContentRevision != null) {
            // HWUI may coalesce damage before re-recording a producer display
            // list. If an actual normal source draw arrives without any new
            // producer event since its last normal draw, conservatively mark
            // this frame. A sibling-only render of a cached display list does
            // not execute dispatchDraw, and the proxy traversal is excluded.
            if (lastNormalDrawRevision == revision) {
                revision++
                if (BuildConfig.DEBUG) glassNormalDrawFallbackEvents++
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
        noteLayoutChange()
        super.requestLayout()
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        noteLayoutChange()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        noteLayoutChange()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) noteLayoutChange()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl || t != oldt) noteContentDamage()
    }
}
