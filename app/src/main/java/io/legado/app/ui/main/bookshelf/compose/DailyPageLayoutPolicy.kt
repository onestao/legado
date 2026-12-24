package io.legado.app.ui.main.bookshelf.compose

/** Only geometry and display-state rules. No book, source, cache or reading-record mutation. */
internal object DailyPageLayoutPolicy {
    enum class ContentState { LOADING, EMPTY, ERROR, CONTENT }

    /** A cached/nonempty result stays visible even while the next query is loading. */
    fun contentState(itemCount: Int, loaded: Boolean, failed: Boolean): ContentState = when {
        itemCount > 0 -> ContentState.CONTENT
        failed -> ContentState.ERROR
        !loaded -> ContentState.LOADING
        else -> ContentState.EMPTY
    }

    fun stackStatus(widthDp: Float, fontScale: Float): Boolean =
        widthDp < 330f || fontScale > 1.3f

    fun limitCoverWidth(requestedDp: Float, availableDp: Float): Float =
        requestedDp.coerceAtMost((availableDp * 0.26f).coerceAtLeast(48f))

    fun rankingRowHeight(baseDp: Float, fontScale: Float): Float =
        baseDp * fontScale.coerceAtLeast(1f)

    fun singleMetricColumn(widthDp: Float, fontScale: Float): Boolean =
        widthDp < 320f || fontScale > 1.45f
}
