package io.legado.app.ui.book.changesource

/** Per-dialog-view posted activation authority. Native widget/owner/host
 * checks stay at the actual dispatch boundary; closing or disposing revokes
 * pending callbacks even if a later open reuses the same FrameLayout. */
internal class ChangeSourceSearchActivationGate {
    private var epoch = 0L
    var disposed: Boolean = false
        private set

    fun capture(): Long = epoch

    fun invalidate() { epoch++ }

    fun dispose() {
        disposed = true
        invalidate()
    }

    fun canActivate(expected: Long, expanded: Boolean, ownerCurrent: Boolean, hostCurrent: Boolean): Boolean =
        !disposed && expected == epoch && expanded && ownerCurrent && hostCurrent
}
