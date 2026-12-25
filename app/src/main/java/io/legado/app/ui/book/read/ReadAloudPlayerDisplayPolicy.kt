package io.legado.app.ui.book.read

/** Display-only sizing. Never changes reader pagination, speech rate or UI density. */
internal object ReadAloudPlayerTypography {
    const val DEFAULT = 100
    val range = 70..150
    const val STEP = 5

    fun clamp(value: Int): Int = value.coerceIn(range)

    fun font(baseSp: Float, percent: Int, minimumSp: Float): Float =
        (baseSp * clamp(percent) / 100f).coerceAtLeast(minimumSp)

    fun line(baseSp: Float, baseLineSp: Float, percent: Int, minimumSp: Float): Float =
        font(baseSp, percent, minimumSp) * (baseLineSp / baseSp)
}

/** The chapter DAO's indices include volume rows (unique per book). A page
 * specifies an inclusive DB index range; it cannot change playback position. */
internal object ReadAloudChapterPages {
    const val PAGE_SIZE = 12
    fun count(chapterCount: Int): Int =
        if (chapterCount <= 0) 0 else (chapterCount - 1) / PAGE_SIZE + 1
    fun pageFor(chapterIndex: Int, chapterCount: Int): Int =
        if (chapterCount <= 0) 0 else chapterIndex.coerceIn(0, chapterCount - 1) / PAGE_SIZE
    fun clamp(page: Int, chapterCount: Int): Int =
        if (chapterCount <= 0) 0 else page.coerceIn(0, count(chapterCount) - 1)
    fun range(page: Int, chapterCount: Int): IntRange {
        if (chapterCount <= 0) return IntRange.EMPTY
        val start = clamp(page, chapterCount) * PAGE_SIZE
        val length = minOf(PAGE_SIZE, chapterCount - start)
        return start until start + length
    }
}

internal data class ReadAloudChapterPageRequest(
    val bookUrl: String,
    val page: Int,
    val chapterCount: Int,
    val openToken: Int,
    val generation: Int
) {
    val range get() = ReadAloudChapterPages.range(page, chapterCount)
}

internal data class ReadAloudChapterBrowseRow(val bookUrl: String, val index: Int, val title: String, val volume: Boolean, val chapterUrl: String = "") {
    val key get() = "$bookUrl:$index"
}

/** Reject incomplete identity, duplicate indices, or results for a different
 * request. Gaps can be shown as a genuinely empty page, never guessed chapters. */
internal fun validatedChapterPage(request: ReadAloudChapterPageRequest, rows: List<ReadAloudChapterBrowseRow>): List<ReadAloudChapterBrowseRow> {
    require(rows.size <= ReadAloudChapterPages.PAGE_SIZE && rows.all {
        it.bookUrl == request.bookUrl && it.index in request.range
    } && rows.map { it.index }.distinct().size == rows.size)
    return rows.sortedBy { it.index }
}
