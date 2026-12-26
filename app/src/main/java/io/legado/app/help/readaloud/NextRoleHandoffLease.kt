package io.legado.app.help.readaloud

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

/** Read-only live snapshot, with referential chapter identity, not a chapter name. */
internal data class NextRoleLivePosition(
    val book: String?,
    val index: Int,
    val session: Long,
    val mutation: Long,
    val playing: Boolean,
    val current: Any?,
    val adjacent: Any?
)

/**
 * One original speculative job, optionally moved to the exact adjacent
 * CURRENT entry. All calls are serialized by the owning service lock.
 * A dispatched request means possibly billable, never "free because cancelled".
 */
internal class NextRoleHandoffLease(
    val owner: NextChapterReadAloudOwner,
    private val sourceMutation: Long
) {
    private enum class Phase { SOURCE, HANDOFF, ENTRY, INVALIDATED }
    private var phase = Phase.SOURCE
    private var target: Any? = null
    private var targetSession = -1L
    private var targetMutation = -1L
    var dispatched: Boolean = false
        private set

    val atSource: Boolean get() = phase == Phase.SOURCE

    private fun sourceMatches(live: NextRoleLivePosition): Boolean =
        live.mutation == sourceMutation &&
            owner.sourceMatches(live.book, live.index, live.session, live.playing)

    fun permitsSource(live: NextRoleLivePosition): Boolean =
        atSource && sourceMatches(live) && (target == null || live.adjacent === target)

    fun attachTarget(chapter: Any, live: NextRoleLivePosition): Boolean {
        if (!atSource || target != null || !sourceMatches(live) || live.adjacent !== chapter) return false
        target = chapter
        return true
    }

    fun beginNaturalHandoff(live: NextRoleLivePosition): Boolean {
        val chapter = target ?: return false
        if (!atSource || !sourceMatches(live) || live.adjacent !== chapter) return false
        phase = Phase.HANDOFF
        return true
    }

    fun canEnter(live: NextRoleLivePosition): Boolean =
        phase == Phase.HANDOFF && live.playing && live.book == owner.bookUrl &&
            live.index == owner.targetIndex && live.current === target &&
            live.session == owner.session && live.mutation == sourceMutation

    fun enter(before: NextRoleLivePosition, session: Long, mutation: Long): Boolean {
        if (!canEnter(before)) return false
        targetSession = session
        targetMutation = mutation
        phase = Phase.ENTRY
        return true
    }

    fun permitsAnalysis(live: NextRoleLivePosition): Boolean {
        val chapter = target ?: return false
        if (!live.playing || live.book != owner.bookUrl) return false
        return when (phase) {
            Phase.SOURCE -> sourceMatches(live) && live.adjacent === chapter
            Phase.HANDOFF -> live.session == owner.session && live.mutation == sourceMutation &&
                ((live.index == owner.sourceIndex && live.adjacent === chapter) ||
                    // ReadBook synchronously increments index, installs exact
                    // adjacent as current, and clears adjacent in that order.
                    (live.index == owner.targetIndex && (live.current === chapter || live.adjacent === chapter)))
            Phase.ENTRY -> live.session == targetSession && live.mutation == targetMutation &&
                live.index == owner.targetIndex && live.current === chapter
            Phase.INVALIDATED -> false
        }
    }

    fun markDispatch(live: NextRoleLivePosition): Boolean {
        if (!permitsAnalysis(live)) return false
        dispatched = true
        return true
    }

    fun invalidate() { phase = Phase.INVALIDATED }
}

internal fun NextChapterReadAloudOwner.sameAdjacent(other: NextChapterReadAloudOwner): Boolean =
    bookUrl == other.bookUrl && sourceIndex == other.sourceIndex && targetIndex == other.targetIndex

/** Only permit a single same-source rearm after known zero dispatch and a
 * genuinely ready adjacent chapter. Never reset a paid-attempt marker. */
internal fun canRearmNextRole(alreadyRearmed: Boolean, priorFinished: Boolean,
                              dispatched: Boolean, hasCandidate: Boolean,
                              adjacentReady: Boolean): Boolean =
    !alreadyRearmed && priorFinished && !dispatched && !hasCandidate && adjacentReady


/** Wait for the same work's result with its original deadline. A ready result
 * needs no wait; this helper cannot create, retry or cancel a provider request. */
internal suspend fun <T> awaitNextRoleWithinDeadline(
    completed: Deferred<T?>, ready: () -> T?, deadline: Long, elapsed: () -> Long
): T? {
    ready()?.let { return it }
    val remaining = (deadline - elapsed()).coerceAtLeast(0L)
    if (remaining == 0L) return null
    return withTimeoutOrNull(remaining) { completed.await() }
}
