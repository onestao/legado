package io.legado.app.ui.book

/** Presentation-only decisions; neither saved book state nor chapter/search business rules depend on this. */
internal object BookSecondaryUiPolicy {
    fun shouldStackActions(availableWidthDp: Float, fontScale: Float): Boolean =
        availableWidthDp < 280f || fontScale >= 1.35f

    fun enclosingVolume(volumeIndexes: List<Int>, currentChapterIndex: Int): Int? =
        volumeIndexes.filter { it <= currentChapterIndex }.maxOrNull()

    fun isCurrentGeneration(generation: Long, currentGeneration: Long): Boolean = generation == currentGeneration

    /** Main-thread presentation commit. Count is always derived from accepted matching results. */
    fun <T> appendAcceptedResults(generation: Long, currentGeneration: Long, accepted: MutableList<T>, batch: List<T>): Boolean {
        if (!isCurrentGeneration(generation, currentGeneration)) return false
        accepted.addAll(batch)
        return true
    }
}
