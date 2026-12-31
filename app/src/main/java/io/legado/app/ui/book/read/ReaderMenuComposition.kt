package io.legado.app.ui.book.read

import android.widget.FrameLayout
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.Composable

/** Hidden reader overlays must not create or retain a Compose tree just because the host attaches.
 * Use a fresh child on open, and remove it after the owner confirms its exit animation completed.
 * A lifecycle-only disposal strategy does not prevent an attached GONE/INVISIBLE ComposeView
 * from creating its composition. Leaving a disposed child attached can recreate it at measure.
 */
internal class ReaderMenuComposition(
    private val host: FrameLayout,
    private val contentHeight: Int = FrameLayout.LayoutParams.MATCH_PARENT,
    private val consumeInsets: Boolean? = null,
    private val content: @Composable () -> Unit
) {
    private var child: ReaderTransientComposition? = null

    fun mount() = mount(null)

    fun mount(onStage: ((String) -> Unit)?) {
        if (child != null) return
        onStage?.invoke("constructStart")
        val mounted = ReaderTransientComposition(host.context, host)
        onStage?.invoke("constructEnd")
        onStage?.invoke("setContentStart")
        val view = mounted.view.apply {
            consumeInsets?.let { consumeWindowInsets = it }
            setContent(content)
        }
        onStage?.invoke("setContentEnd")
        child = mounted
        onStage?.invoke("attachStart")
        host.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, contentHeight))
        onStage?.invoke("attachEnd")
    }

    fun unmount() {
        val view = child ?: return
        child = null
        // Remove from the host even if it is INVISIBLE and still participates in measure.
        // The view-tree lifecycle strategy alone would retain it until Activity destruction.
        view.dispose()
    }
}
