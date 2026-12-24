package io.legado.app.help.readaloud.speech

import java.util.concurrent.atomic.AtomicLong

/** Queue ownership is monotonic even for repeated A→B→A rate settings. */
internal class ReadAloudQueueEpoch {
    private val generation = AtomicLong()
    fun next(): Long = generation.incrementAndGet()
    fun current(): Long = generation.get()
    fun isCurrent(value: Long): Boolean = current() == value

    data class RetainedWindow(val removeBefore: Int, val removeAfterStart: Int, val nextCue: Int)

    companion object {
        fun retainedWindow(currentMediaIndex: Int, currentCue: Int?, mediaCount: Int, cueCount: Int): RetainedWindow? {
            if (currentMediaIndex !in 0 until mediaCount || currentCue == null || currentCue !in 0 until cueCount) return null
            // After removing all earlier items the single retained item is at index zero.
            return RetainedWindow(currentMediaIndex, 1, currentCue + 1)
        }
        fun nextUnfinishedCue(currentCue: Int?, cueCount: Int): Int? =
            currentCue?.takeIf { it >= 0 && it < cueCount - 1 }?.plus(1)
    }
}
