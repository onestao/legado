package io.legado.app.ui.book.searchContent

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R

/** One real search field from the existing XML; only its title-slot host can change.
 * The owning Activity retains the original query listeners/input state. */
internal class OverflowRouteSearchInput(context: Context) {
    val input: SearchView = LayoutInflater.from(context)
        .inflate(R.layout.view_search, FrameLayout(context), false) as SearchView
    private val lease = SearchInputMountLease()
    private var restoreFocus = false
    private var initialImeRequested = false

    fun requestFocusOnAttach() {
        restoreFocus = true
        initialImeRequested = true
    }
    fun cancelPendingFocus() {
        restoreFocus = false
        initialImeRequested = false
        lease.cancelFocus()
    }

    @Composable
    fun Content(fieldHeight: Dp) {
        AndroidView(
            factory = ::mount,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .height(fieldHeight),
            onReset = null,
            onRelease = ::release,
        )
    }

    internal fun mount(context: Context): FrameLayout {
        val focused = input.hasFocus() || restoreFocus
        restoreFocus = focused
        (input.parent as? ViewGroup)?.removeView(input)
        val token = lease.advance()
        return FrameLayout(context).apply {
            addView(input, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (focused) input.post {
                if (lease.canRestore(token) && input.parent === this && input.isAttachedToWindow) {
                    // The original onSearchClicked/onActionViewExpanded
                    // requested IME before this host attached. Reapply only
                    // that explicit initial request, never a later resize.
                    if (initialImeRequested) {
                        initialImeRequested = false
                        input.isIconified = false
                    }
                    if (input.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.requestFocus() == true) {
                        restoreFocus = false
                    }
                }
            }
        }
    }

    internal fun release(host: FrameLayout) {
        // A late disposal of the previous Compose branch cannot detach the
        // current input or invalidate its pending focus request.
        if (input.parent !== host) return
        restoreFocus = restoreFocus || input.hasFocus()
        lease.advance()
        host.removeView(input)
    }
}

internal class SearchInputMountLease {
    private var generation = 0L
    private var cancelled = false
    fun advance(): Long {
        cancelled = false
        return ++generation
    }
    fun cancelFocus() { cancelled = true }
    fun canRestore(token: Long): Boolean = generation == token && !cancelled
}
