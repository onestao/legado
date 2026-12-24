package io.legado.app.ui.book.read

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView

/** Owns a view tree only; never owns playback state or request jobs. */
internal class ReaderPanelComposition(
    private val host: ViewGroup,
    private val params: () -> ViewGroup.LayoutParams,
    private val content: @Composable () -> Unit
) {
    private var mounted: ReaderTransientComposition? = null
    val view: ComposeView? get() = mounted?.view

    fun mount(): ComposeView {
        view?.let { return it }
        val composition = ReaderTransientComposition(host.context, host)
        val child = composition.view.apply { setContent(content) }
        mounted = composition
        host.addView(child, params())
        return child
    }

    fun unmount() {
        val child = mounted ?: return
        mounted = null
        child.dispose()
    }
}

internal data class ReaderPanelScroll(val index: Int = 0, val offset: Int = 0)
