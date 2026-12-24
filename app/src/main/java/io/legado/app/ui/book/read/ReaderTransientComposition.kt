package io.legado.app.ui.book.read

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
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
        installViewTreeOwnersFrom(anchor)
        // Compose 1.12 findViewTreeComposeViewRoot resolves its context from the
        // nearest distinct lifecycle OR saved-state owner tag, not the nearest VM
        // owner tag. Replicating the exact Activity owner tag is insufficient:
        // findDepthToTag coalesces equal tags and can climb to the Activity root.
        // This identity boundary delegates the SAME lifecycle (no new registry,
        // events, or observers), while preserving the parent's saved-state owner.
        val hostLifecycle = checkNotNull(findViewTreeLifecycleOwner()) {
            "A reader transient composition requires its host lifecycle"
        }.lifecycle
        setViewTreeLifecycleOwner(object : LifecycleOwner {
            override val lifecycle: Lifecycle = hostLifecycle
        })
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
