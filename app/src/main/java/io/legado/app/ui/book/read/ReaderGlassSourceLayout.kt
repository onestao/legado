package io.legado.app.ui.book.read

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import io.legado.app.R
import io.legado.app.ui.widget.GlassContentRevisionSource
import io.legado.app.ui.widget.ReaderRouteLiveSourceHub
import io.legado.app.ui.widget.ReaderRouteFixtureDecision

/** Observe only hardware damage from the real reader source sibling. */
class ReaderGlassRootLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    private var liveSourceHub:ReaderRouteLiveSourceHub?=null
    private var fixtureRequested:(()->Boolean)?=null
    private val fixtureDecision=ReaderRouteFixtureDecision()
    private var detaching=false
    internal fun configureReaderRouteFixture(request:()->Boolean) { fixtureRequested=request }
    internal fun readerRouteFixtureRequested():Boolean =
        fixtureDecision.choose(io.legado.app.BuildConfig.DEBUG){fixtureRequested?.invoke()==true}

    /** The exact content-only direct sibling, once for this attached route. */
    internal fun readerLiveSourceHub(directMenu:Boolean=false):ReaderRouteLiveSourceHub? {
        if(detaching||!isAttachedToWindow||!(readerRouteFixtureRequested()||
                io.legado.app.BuildConfig.DEBUG&&directMenu))return null
        val content=findViewById<ReaderGlassContentLayout>(R.id.read_content_container)?:return null
        if(content.parent!==this)return null
        liveSourceHub?.takeIf{!it.closed&&it.source===content}?.let{return it}
        liveSourceHub?.close()
        return ReaderRouteLiveSourceHub(this,content).also{liveSourceHub=it}
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow();detaching=false
    }
    override fun onDetachedFromWindow() {
        detaching=true
        val previous=liveSourceHub;liveSourceHub=null;previous?.close()
        super.onDetachedFromWindow()
    }

    @RequiresApi(26)
    override fun onDescendantInvalidated(child: View, target: View) {
        if (child.id == R.id.read_content_container) {
            (child as? ReaderGlassContentLayout)?.noteContentDamage()
        }
        super.onDescendantInvalidated(child, target)
    }
}

/** Event-driven revision tracking for this opted-in reader only. Existing
 * consumer listeners coalesce the notifications and enforce their budgets. */
internal class ReaderGlassContentLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr), GlassContentRevisionSource {
    private var revision = 0L
    private var lastNormalDrawRevision: Long? = null
    private var proxyRecordDepth = 0
    private val listeners = linkedSetOf<Runnable>()

    override val glassContentRevision: Long?
        get() = if (Build.VERSION.SDK_INT >= 26 && id == R.id.read_content_container &&
            parent is ReaderGlassRootLayout && isAttachedToWindow && isHardwareAccelerated) revision else null

    override fun addUnobservedDrawListener(listener: Runnable) { listeners.add(listener) }
    override fun removeUnobservedDrawListener(listener: Runnable) { listeners.remove(listener) }

    internal fun noteContentDamage() {
        revision++
        // A sibling display list may remain cached during a source frame.
        // Independently wake all consumers without ever invalidating the source.
        if (glassContentRevision != null) listeners.toList().forEach { it.run() }
    }

    override fun <T> withGlassProxyRecord(block: () -> T): T {
        proxyRecordDepth++
        return try { block() } finally { proxyRecordDepth-- }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (proxyRecordDepth == 0 && canvas.isHardwareAccelerated && glassContentRevision != null) {
            if (lastNormalDrawRevision == revision) noteContentDamage()
            lastNormalDrawRevision = revision
        }
        super.dispatchDraw(canvas)
    }

    override fun requestLayout() {
        // Superclass construction can call this before listener initialization.
        revision++
        super.requestLayout()
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        noteContentDamage()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        noteContentDamage()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) noteContentDamage()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl || t != oldt) noteContentDamage()
    }
}
