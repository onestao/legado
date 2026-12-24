package io.legado.app.ui.book.read

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/** Owns a view tree only; never owns playback state or request jobs. */
internal class ReaderPanelComposition(
    private val host: ViewGroup,
    private val params: () -> ViewGroup.LayoutParams,
    private val content: @Composable () -> Unit
) {
    var view: ComposeView? = null
        private set

    fun mount(): ComposeView {
        view?.let { return it }
        val child = ComposeView(host.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }
        view = child
        host.addView(child, params())
        return child
    }

    fun unmount() {
        val child = view ?: return
        view = null
        child.disposeComposition()
        host.removeView(child)
    }
}

internal data class ReaderPanelScroll(val index: Int = 0, val offset: Int = 0)
