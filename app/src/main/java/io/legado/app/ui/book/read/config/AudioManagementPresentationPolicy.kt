package io.legado.app.ui.book.read.config

/** UI-only navigation rules; never changes a speech route or stored batch selection. */
internal object AudioManagementPresentationPolicy {
    fun canSwipe(busy: Boolean = false, batchSelection: Boolean = false): Boolean =
        !busy && !batchSelection

    fun entryDirection(previousDepth: Int, depth: Int, reduceMotion: Boolean): Float = when {
        reduceMotion || previousDepth == depth -> 0f
        depth > previousDepth -> 1f
        else -> -1f
    }
}
