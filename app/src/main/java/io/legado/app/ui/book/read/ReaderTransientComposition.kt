package io.legado.app.ui.book.read

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import io.legado.app.ui.widget.compose.installViewTreeOwnersFrom

/**
 * The reader's transient views are discarded, not retained across an Activity recreation.
 * The automatically installed Compose lifecycle retained store lives in the view-tree
 * ViewModelStore under the ComposeView ID. A detached child can otherwise reuse a released
 * store (and its pending frame-end callback) from another transient or previous composition.
 *
 * Give each disposable tree its own VM store; preserve the parent's lifecycle and saved-state
 * owner. App state and actual playback remain owned by the caller/service, never this class.
 */
internal class ReaderTransientComposition(context: Context, anchor: View) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    val view = ComposeView(context).apply {
        id = View.generateViewId()
        // Compose 1.12 resolves its context from the nearest lifecycle OR saved-state
        // owner tag, not the nearest VM owner tag. Install the inherited owners explicitly
        // on this root so Compose really selects our private store.
        installViewTreeOwnersFrom(anchor)
        setViewTreeViewModelStoreOwner(this@ReaderTransientComposition)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    }
    private var disposed = false

    /** Remove the disposed child before clearing only its local store, cancelling pending retain callbacks. */
    fun dispose() {
        if (disposed) return
        view.disposeComposition()
        (view.parent as? ViewGroup)?.removeView(view)
        viewModelStore.clear()
        disposed = true
    }
}
