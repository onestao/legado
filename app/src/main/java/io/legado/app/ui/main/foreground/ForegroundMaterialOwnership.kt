package io.legado.app.ui.main.foreground

/** One actual native foreground surface, not a theme or material renderer.
 * Main-thread owner retains only its own incumbent state while adopted. */
internal class ForegroundMaterialOwnership<T : Any>(
    private val capture: () -> T,
    private val suppress: () -> Unit,
    private val restore: (T) -> Unit,
) {
    private var incumbent: T? = null

    fun setOwned(owned: Boolean) {
        if (owned) {
            if (incumbent != null) return
            incumbent = capture()
            suppress()
        } else {
            val old = incumbent ?: return
            incumbent = null
            restore(old)
        }
    }
}
