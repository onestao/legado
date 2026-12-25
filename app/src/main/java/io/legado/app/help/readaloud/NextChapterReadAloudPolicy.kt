package io.legado.app.help.readaloud

/** Pure identity/ownership contract, shared by service and deterministic fixtures. */
internal data class NextChapterReadAloudOwner(
    val bookUrl: String, val sourceIndex: Int, val targetIndex: Int, val session: Long
) {
    fun sourceMatches(book: String?, index: Int, session: Long, playing: Boolean): Boolean =
        playing && targetIndex == sourceIndex + 1 && book == bookUrl && index == sourceIndex && session == this.session

    fun entryMatches(book: String?, target: Int?, playing: Boolean, handedOff: Boolean): Boolean =
        playing && handedOff && targetIndex == sourceIndex + 1 && book == bookUrl && target == targetIndex
}

/** Observe the existing normal load, then at most one retry. Cancellation is never swallowed. */
internal suspend fun <T : Any> awaitNextReadAloudChapter(
    owned: () -> Boolean,
    ready: () -> T?,
    waitForInitialLoad: suspend () -> Unit,
    retryOnce: suspend () -> Unit
): T? {
    if (!owned()) return null
    ready()?.let { return it }
    waitForInitialLoad()
    if (!owned()) return null
    ready()?.let { return it }
    retryOnce()
    return if (owned()) ready() else null
}

/** These are the reader's actual synthetic error payload prefixes, not chapter facts. */
internal fun isReadAloudContentFailure(text: String): Boolean {
    val value = text.trimStart()
    return value.isBlank() || listOf("获取正文失败", "加载正文失败", "Load content canceled",
        "Load content error").any { value.startsWith(it) }
}

/** Same real cache key for speculative and current synthesis: no temp role ID or session suffix. */
internal fun readAloudSpeakFileKey(
    chapterTitle: String, engineKey: String, routeKey: String, effectiveRateKey: String, text: String
): String = io.legado.app.utils.MD5Utils.md5Encode16(chapterTitle) + "_" +
    io.legado.app.utils.MD5Utils.md5Encode16("$engineKey-|-$routeKey-|-$effectiveRateKey-|-$text")

/** Failure and observation side effects belong only to actual playback, not background prefetch. */
internal data class ReadAloudSynthesisEffects(val prefetch: Boolean) {
    val learnLoudness: Boolean get() = !prefetch
    val markInvalidRoute: Boolean get() = !prefetch
    val permitErrorSilence: Boolean get() = !prefetch
}

internal fun hasRealReadAloudContent(paragraphs: List<String>): Boolean =
    paragraphs.isNotEmpty() && paragraphs.take(3).none(::isReadAloudContentFailure)
