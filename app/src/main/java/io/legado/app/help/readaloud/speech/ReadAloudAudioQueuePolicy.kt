package io.legado.app.help.readaloud.speech

/**
 * The configured narrator is the same fallback on the speculative and active paths.
 * Only provisional characters use the projected route: committed playback re-resolves
 * their current assignment instead of inheriting a speculative/cache identity.
 */
internal fun preferredChapterAudioRoute(
    defaultRoute: SpeechRoute?,
    multiRoleEnabled: Boolean,
    roleType: String?,
    plannedRoute: SpeechRoute?,
    provisional: Boolean = false,
    freshCharacter: () -> SpeechRoute? = { null }
): SpeechRoute? {
    if (!multiRoleEnabled) return defaultRoute
    return (if (roleType == "character" || roleType == "thought") {
        if (provisional) plannedRoute else freshCharacter()
    } else plannedRoute) ?: defaultRoute
}

internal const val NEXT_AUDIO_PREFIX_LIMIT = 8

internal fun <T, K> orderedNextChapterAudioRequests(
    requests: List<T>, fileMode: Boolean, key: (T) -> K
): List<T> {
    val distinct = requests.asSequence().distinctBy(key)
    // File mode can continue after the priority prefix: all current files are ready,
    // and the serial budget is at most the original chapter's distinct request set.
    return (if (fileMode) distinct else distinct.take(NEXT_AUDIO_PREFIX_LIMIT)).toList()
}

internal fun <T, K> nextChapterAudioPrefix(requests: List<T>, key: (T) -> K): List<T> =
    orderedNextChapterAudioRequests(requests, fileMode = false, key = key)

internal data class CachedStartupBatch<T>(
    val first: T,
    val remaining: List<T>,
    val remainingToPrepare: List<T>
)

/** Split only an exact ready file; keep queued order and the original batch's deduplication. */
internal fun <T, K> cachedStartupBatch(
    chunk: List<T>, isFirstBatch: Boolean, ready: (T) -> Boolean, key: (T) -> K
): CachedStartupBatch<T>? {
    if (!isFirstBatch || chunk.size < 2) return null
    val first = chunk.first()
    if (!ready(first)) return null
    val rest = chunk.drop(1)
    return CachedStartupBatch(first, rest, rest.filter { key(it) != key(first) })
}

/** Exact source/queue owner. A repeated book/rate selection is a different generation. */
internal data class NextAudioQueueOwner(
    val bookUrl: String,
    val sourceChapter: Int,
    val session: Long,
    val generation: Long
) {
    fun matches(bookUrl: String?, sourceChapter: Int, session: Long, generation: Long): Boolean =
        this.bookUrl == bookUrl && this.sourceChapter == sourceChapter &&
            this.session == session && this.generation == generation
}

/**
 * Caller serializes access with the existing audio download mutex.
 * Record a key before dispatch, even if cancelled: only its complete, currently
 * permitted cache file may allow advancing on resume; never re-request it blindly.
 */
internal class NextAudioPrefetchAdmission {
    enum class Decision { READY, START, STOP }
    private val attempted = hashSetOf<String>()
    private var orderedKeys: List<String>? = null
    private var allowedKeys = emptySet<String>()
    var finished = false
        private set

    /** Freeze the finite original admitted set/order; a changed re-plan is not permission to spend again. */
    fun bind(keys: List<String>): Boolean {
        if (finished || keys.isEmpty() || keys.size != keys.toSet().size) return false
        val prior = orderedKeys
        if (prior != null) return prior == keys
        orderedKeys = keys.toList()
        allowedKeys = keys.toSet()
        return true
    }

    fun decide(key: String, exactReady: Boolean): Decision {
        if (finished || key !in allowedKeys) return Decision.STOP
        if (exactReady) return Decision.READY
        if (key in attempted) return Decision.STOP
        attempted += key
        return Decision.START
    }

    fun finish() { finished = true }
}
