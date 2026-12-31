package io.legado.app.ui.main.bookshelf.style2

import android.graphics.drawable.Drawable
import android.view.View

/** Only the actual adopted title surface is suppressed. Keep the same
 * native toolbar, children, actions, focus and measurement; never globally
 * change TitleBar or replace its foreground with another toolbar.
 */
internal class ShelfTitleMaterialOwnership(private val title: View) {
    private data class Incumbent(
        val background: Drawable?,
        val elevation: Float,
        val translationZ: Float,
    )

    private var incumbent: Incumbent? = null

    fun setMaterialOwned(owned: Boolean) {
        if (owned) {
            if (incumbent != null) return
            incumbent = Incumbent(title.background, title.elevation, title.translationZ)
            title.background = null
            title.elevation = 0f
            title.translationZ = 0f
        } else {
            val saved = incumbent ?: return
            incumbent = null
            title.background = saved.background
            // TitleBar's background setter can change elevation; exact values last.
            title.elevation = saved.elevation
            title.translationZ = saved.translationZ
        }
    }
}
