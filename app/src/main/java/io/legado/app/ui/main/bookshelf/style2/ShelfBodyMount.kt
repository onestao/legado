package io.legado.app.ui.main.bookshelf.style2

import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/**
 * Actual XML Compose body retained by its fragment binding, but physically
 * mounted only by current page receipt. Original parent/index/params survive;
 * no second body or hidden setContent. Must be called on the UI thread.
 */
internal class ShelfBodyMount(private val body: ComposeView) {
    private val parent = body.parent as ViewGroup
    private val index = parent.indexOfChild(body)
    private val params = requireNotNull(body.layoutParams)
    var mounted: Boolean = false
        private set

    init {
        parent.removeView(body)
    }

    fun mount(content: @Composable () -> Unit) {
        if (mounted) return
        check(body.parent == null)
        mounted = true
        body.visibility = View.VISIBLE
        body.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        body.setContent(content)
        parent.addView(body, index.coerceIn(0, parent.childCount), params)
    }

    fun release() {
        if (!mounted) return
        check(body.parent === parent)
        mounted = false
        body.disposeComposition()
        parent.removeView(body)
    }
}
