package io.legado.app.ui.main.explore

import androidx.compose.ui.geometry.Rect

/** The actual body and full-page preview share the same window. Cover bounds
 * are local to the body Compose root; map by their measured window origins. */
internal fun mapSuitePreviewBounds(
    bounds: Rect?,
    bodyX: Int,
    bodyY: Int,
    pageX: Int,
    pageY: Int,
): Rect? = bounds?.let {
    val x = (bodyX - pageX).toFloat()
    val y = (bodyY - pageY).toFloat()
    Rect(it.left + x, it.top + y, it.right + x, it.bottom + y)
}
