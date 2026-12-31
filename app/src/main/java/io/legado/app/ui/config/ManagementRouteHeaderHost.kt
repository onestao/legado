package io.legado.app.ui.config

import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.R
import io.legado.app.ui.widget.compose.setLegadoContent

/** Three management routes share the old XML layout with other owners.
 * Remove this route's real native action bar, rather than hide it or modify
 * the shared XML for screens outside the migration. Retain the same slot and
 * layout params (including weight/margins), and leave native sibling insets
 * dispatch unchanged. */
internal fun AppCompatActivity.installManagementRouteHeader(
    oldHeader: View,
    content: @Composable () -> Unit,
): ComposeView {
    val container = checkNotNull(oldHeader.parent as? ViewGroup)
    val index = container.indexOfChild(oldHeader)
    check(index >= 0)
    val params = oldHeader.layoutParams
    setSupportActionBar(null)
    container.removeView(oldHeader)
    return ComposeView(this).apply {
        id = R.id.route_header
        consumeWindowInsets = false
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setLegadoContent(content)
        container.addView(this, index, params)
    }
}
