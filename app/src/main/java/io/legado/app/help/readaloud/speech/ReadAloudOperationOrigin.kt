package io.legado.app.help.readaloud.speech

/**
 * Provenance of a real explicitly attributed reader start, NOT authorization to
 * use a provider, reserve quota, spend money, or retry. These values live only
 * in the issuing process; no persistence, logging, transport or content reads.
 */
internal data class ReadAloudStartPosition(
    val bookUrl: String, val chapterIndex: Int, val chapterUrl: String, val chapterPosition: Int
) {
    fun valid(): Boolean = bookUrl.isNotBlank() && chapterUrl.isNotBlank() &&
        chapterIndex >= 0 && chapterPosition >= 0
    override fun toString(): String = "ReadAloudStartPosition(REDACTED)"
}

internal class ReadAloudExplicitStartOrigin internal constructor(
    val id: String, val position: ReadAloudStartPosition
)

/** One outstanding opaque ticket; a newer explicit action supersedes it.
 * Clock is elapsed realtime (NOT wall clock); a new process has no tickets. */
internal class ReadAloudOriginRegistry(
    private val elapsedMillis: () -> Long,
    private val freshId: () -> String
) {
    private data class Ticket(val token: String, val issued: Long, val origin: ReadAloudExplicitStartOrigin)
    private var pending: Ticket? = null

    @Synchronized fun issue(position: ReadAloudStartPosition): String? {
        pending = null
        if (!position.valid()) return null
        val now = elapsedMillis()
        if (now < 0) return null
        val token = freshId()
        val ownerId = freshId()
        if (token.isBlank() || ownerId.isBlank() || token == ownerId) return null
        pending = Ticket(token, now, ReadAloudExplicitStartOrigin(ownerId, position))
        return token
    }

    @Synchronized fun consume(token: String?, position: ReadAloudStartPosition): ReadAloudExplicitStartOrigin? {
        val ticket = pending ?: return null
        val now = elapsedMillis()
        if (now < ticket.issued || now - ticket.issued >= MAX_TICKET_LIFETIME_MS) {
            pending = null
            return null
        }
        if (token == null || token != ticket.token) return null
        // Even an exact-token position mismatch burns this ticket. Never
        // transfer a real explicit action to a changed book/chapter/position.
        pending = null
        return ticket.origin.takeIf { position.valid() && it.position == position }
    }

    @Synchronized fun invalidate() { pending = null }

    @Synchronized fun discard(token: String?) {
        if (token != null && pending?.token == token) pending = null
    }

    companion object {
        private const val MAX_TICKET_LIFETIME_MS = 30_000L
    }
}

/** Service-local attribution of the original explicit start. Automatic
 * same-book session rotations cannot create or replace this origin. */
internal class ActiveReadAloudOrigin {
    // Identity rather than a wrapping integer: a consumed async callback can
    // never revive an older admission, including after service stop/replacement.
    internal class Admission internal constructor(val position: ReadAloudStartPosition)
    private var pending: Admission? = null
    private var current: ReadAloudExplicitStartOrigin? = null
    private var revoked = false

    @Synchronized fun begin(position: ReadAloudStartPosition, ownsService: () -> Boolean): Admission? {
        if (revoked || !ownsService()) return null
        pending = null
        current = null
        return Admission(position).also { pending = it }
    }

    @Synchronized fun consumeForAdmission(
        admission: Admission?, ownsService: () -> Boolean,
        consume: () -> ReadAloudExplicitStartOrigin?
    ): ReadAloudExplicitStartOrigin? =
        if (!revoked && admission != null && pending === admission && ownsService()) consume() else null

    @Synchronized fun cancel(admission: Admission?) {
        if (admission != null && pending === admission) pending = null
    }

    @Synchronized fun revoke() {
        revoked = true
        pending = null
        current = null
    }

    @Synchronized fun adopt(
        admission: Admission?, origin: ReadAloudExplicitStartOrigin?,
        position: ReadAloudStartPosition, ownsService: () -> Boolean
    ) {
        if (revoked || admission == null || pending !== admission) return
        pending = null
        current = origin?.takeIf {
            ownsService() && admission.position == position && it.position == position
        }
    }

    @Synchronized fun retainForBook(bookUrl: String?) {
        if (bookUrl.isNullOrBlank() || pending?.position?.bookUrl != bookUrl) pending = null
        if (bookUrl.isNullOrBlank() || current?.position?.bookUrl != bookUrl) current = null
    }

    @Synchronized fun ownerIdForBook(bookUrl: String?, ownsService: () -> Boolean): String? =
        current?.takeIf {
            !revoked && ownsService() && !bookUrl.isNullOrBlank() && it.position.bookUrl == bookUrl
        }?.id
}
