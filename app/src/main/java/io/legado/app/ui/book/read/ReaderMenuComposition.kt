package io.legado.app.ui.book.read

import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/** Hidden reader overlays must not create or retain a Compose tree just because the host attaches.
 * Use a fresh child on open, and remove it after the owner confirms its exit animation completed.
 * A lifecycle-only disposal strategy does not prevent an attached GONE/INVISIBLE ComposeView
 * from creating its composition. Leaving a disposed child attached can recreate it at measure.
 */
internal class ReaderMenuComposition(
    private val host: FrameLayout,
    private val contentHeight: Int = FrameLayout.LayoutParams.MATCH_PARENT,
    private val content: @Composable () -> Unit
) {
    private var child: ComposeView? = null

    fun mount() {
        if (child != null) return
        val view = ComposeView(host.context).apply {
            // The transient child is explicitly removed on close. A lifecycle-destroyed
            // strategy can leave an observer holding the disposed child until Activity destruction.
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }
        child = view
        host.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, contentHeight))
    }

    fun unmount() {
        val view = child ?: return
        child = null
        // Remove from the host even if it is INVISIBLE and still participates in measure.
        // The view-tree lifecycle strategy alone would retain it until Activity destruction.
        view.disposeComposition()
        host.removeView(view)
    }
}
