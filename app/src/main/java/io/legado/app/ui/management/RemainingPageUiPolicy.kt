package io.legado.app.ui.management

/** Bounded presentation text only. Never executes or rewrites user/provider rules. */
internal object RemainingPageUiPolicy {
    fun preview(value: String?, maxChars: Int = 100): String = value.orEmpty().trim()
        .replace('\r', ' ').replace('\n', '↵').let { if (it.length > maxChars) it.take(maxChars) + "…" else it }

    /** An expanded classic discovery section follows a source ID, not a recycled row index. */
    fun expandedIndex(sourceUrls: List<String>, expandedUrl: String?): Int =
        expandedUrl?.let(sourceUrls::indexOf) ?: -1

    /** Identity protects deferred rendering from delivering a previous source into a rebound View. */
    fun isCurrentBinding(currentToken: Any?, capturedToken: Any?, expandedUrl: String?, sourceUrl: String): Boolean =
        currentToken != null && currentToken === capturedToken && expandedUrl == sourceUrl
}
