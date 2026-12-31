package io.legado.app.help.readaloud.speech

/** Process-local runtime health only. Never owns a saved role, voice group or source row.
 *  Exact chapter/session/policy and physical/config identity; a cooldown cannot outlive
 *  that chapter. Monotonic clock and bounded memory, no wall-clock dependence. */
internal class NormalRouteRuntimeHealth<R>(
    private val now: () -> Long,
    private val maxEntries: Int = 64
) {
    class Scope(val book: String, val chapter: Any, val session: Long, val epoch: Any) {
        override fun equals(other: Any?): Boolean = other is Scope && book == other.book &&
            chapter === other.chapter && session == other.session && epoch === other.epoch
        override fun hashCode(): Int = 31 * (31 * (31 * book.hashCode() +
            System.identityHashCode(chapter)) + session.hashCode()) + System.identityHashCode(epoch)
    }
    data class RouteKey(val engineType: String, val engine: String, val voice: String, val config: String,
                        val emotionTag: String = "", val emotionName: String = "")
    enum class Failure { TRANSIENT, AUTH_OR_CONFIG, PROVIDER_UNAVAILABLE }
    private data class Key(val scope: Scope, val route: RouteKey)
    private data class Entry<R>(val replacement: R, val expiresAt: Long, val failures: Int)
    private val entries = LinkedHashMap<Key, Entry<R>>(16, .75f, true)

    @Synchronized
    fun replacement(scope: Scope, key: RouteKey): R? =
        entries[Key(scope,key)]?.takeIf { now() < it.expiresAt }?.replacement

    /** A provider-attributed failure and independently successful replacement are
     * required. Preload, cancellation, stale owner and no-contact never penalize. */
    @Synchronized
    fun record(scope: Scope, key: RouteKey, failure: Failure?, replacement: R,
               reached: Boolean, current: Boolean) {
        if (failure == null || !reached || !current) return
        val k = Key(scope,key)
        val previous = entries[k]
        val count = ((previous?.failures ?: 0) + 1).coerceAtMost(6)
        val duration = longArrayOf(60_000L, 60_000L, 300_000L, 1_800_000L, 7_200_000L, 43_200_000L)[count-1]
        entries[k] = Entry(replacement, now() + duration, count)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun recovered(scope: Scope, key: RouteKey) { entries.remove(Key(scope,key)) }
}

/** Unknown charge/admission state keyed by chapter/range, independent of queue rebuild,
 * source or rate. A separate ticket is one actual provider invocation. Only proven
 * complete output frees the range; stale/failed/cancelled output is never refunded. */
internal class NormalCueAttempts {
    class Ticket(val book: String, val url: String, val index: Int, val start: Int, val length: Int) {
        @Volatile internal var invoked = false
            private set
        @Volatile var blockedByPrior = false
            private set
        val mayHaveSent: Boolean get() = invoked || blockedByPrior
        internal fun markInvoked() { invoked = true }
        internal fun markPrior() { blockedByPrior = true }
    }
    private data class Chapter(val book: String, val url: String, val index: Int)
    private val uncertain = mutableMapOf<Chapter, java.util.TreeMap<Int, Ticket>>()
    @Synchronized fun claim(ticket: Ticket): Boolean {
        if (ticket.invoked || ticket.book.isBlank() || ticket.index < 0 ||
            ticket.start < 0 || ticket.length <= 0 || ticket.start > Int.MAX_VALUE-ticket.length) return false
        val end = ticket.start+ticket.length
        val key = Chapter(ticket.book,ticket.url,ticket.index)
        val ranges = uncertain.getOrPut(key) { java.util.TreeMap<Int,Ticket>() }
        val prior = ranges.floorEntry(ticket.start)?.value
        if (prior != null && prior.start+prior.length > ticket.start ||
            ranges.ceilingEntry(ticket.start)?.key?.let { it < end } == true) {
            ticket.markPrior()
            return false
        }
        ranges[ticket.start] = ticket
        ticket.markInvoked()
        return true
    }
    /** Only explicit user seek/re-read may release this precise uncertain range.
     * Never release a different or overlapping segment automatically. */
    @Synchronized fun explicitReplay(book: String, url: String, index: Int, start: Int, length: Int) {
        val key = Chapter(book,url,index)
        val ranges = uncertain[key] ?: return
        if (ranges[start]?.length == length) ranges.remove(start)
        if (ranges.isEmpty()) uncertain.remove(key)
    }
}
