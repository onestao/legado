package io.legado.app.ui.book.read

/** Platform root and menu host use one native window coordinate system.
 * The returned padding is the part of the stable vertical inset not already
 * excluded by the host's actual bounds, never a second full-root inset. */
internal data class ReaderOpeningInsetGeometry(
    val root: Any,
    val epoch: Long,
    val rotation: Int,
    val rootTop: Int,
    val rootBottom: Int,
    val hostTop: Int,
    val hostBottom: Int,
    val insetTop: Int,
    val insetBottom: Int
) {
    fun matchesOwner(root: Any, epoch: Long, rotation: Int): Boolean =
        this.root === root && this.epoch == epoch && this.rotation == rotation

    fun remaining(): ReaderOpeningInsetReserve? {
        if (rootBottom <= rootTop || hostTop < rootTop || hostBottom > rootBottom ||
            hostBottom <= hostTop || insetTop < 0 || insetBottom < 0) return null
        // Long arithmetic also makes malformed/extreme input fail closed.
        val safeTop = rootTop.toLong() + insetTop
        val safeBottom = rootBottom.toLong() - insetBottom
        if (safeBottom <= safeTop) return null
        val top = (safeTop - hostTop).coerceAtLeast(0L)
        val bottom = (hostBottom.toLong() - safeBottom).coerceAtLeast(0L)
        if (top + bottom >= hostBottom.toLong() - hostTop ||
            top > Int.MAX_VALUE || bottom > Int.MAX_VALUE) return null
        return ReaderOpeningInsetReserve(top.toInt(), bottom.toInt())
    }
}

internal data class ReaderOpeningInsetReserve(val top: Int, val bottom: Int)
