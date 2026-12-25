package io.legado.app.ui.book.audio

import kotlin.math.roundToInt

/** Media clock conversion only; never TTS paragraph/cue normalization. */
internal fun audioSeekMillis(fraction: Float, duration: Int): Int =
    if (duration <= 0 || !fraction.isFinite()) 0
    else (fraction.coerceIn(0f,1f).toDouble()*duration).roundToInt().coerceIn(0,duration)

internal fun audioCacheChapterRange(start: String,end: String,total: Int): IntRange? {
    val first=start.toIntOrNull() ?: return null
    val last=end.toIntOrNull() ?: return null
    return if(first>0 && last>=first && last<=total) (first-1)..(last-1) else null
}


/** Validity only, not playback order. Boundary commands remain the actual
 * AudioPlay.prev/next commands: stop, repeat, shuffle and wrap are its concern. */
internal fun audioTransportAvailable(ready: Boolean, bookUrl: String, chapterUrl: String,
    index: Int, realCount: Int, simulatedCount: Int): Boolean =
    ready && bookUrl.isNotBlank() && chapterUrl.isNotBlank() &&
        realCount > 0 && simulatedCount > 0 && index in 0 until minOf(realCount, simulatedCount)
