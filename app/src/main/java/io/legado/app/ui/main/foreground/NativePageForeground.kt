package io.legado.app.ui.main.foreground

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup

/** D1 declaration never touches this. D2 calls only after actual transfer. */
internal fun nativeTitleBarMaterial(view: View): (Boolean) -> Unit {
    data class Surface(val background: Drawable?, val elevation: Float)
    val owner = ForegroundMaterialOwnership(
        capture = { Surface(view.background, view.elevation) },
        suppress = {
            view.background = null
            view.elevation = 0f
        },
        restore = {
            view.background = it.background
            view.elevation = it.elevation
        },
    )
    return owner::setOwned
}

/** Both original geometry and adopted actual foreground follow the same mode. */
internal fun setPageForegroundVisible(anchor: ViewGroup, foreground: View, visible: Boolean) {
    val visibility = if (visible) View.VISIBLE else View.GONE
    if (anchor.visibility != visibility) anchor.visibility = visibility
    if (foreground.visibility != visibility) foreground.visibility = visibility
}
