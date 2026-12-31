package io.legado.app.data.dao

/** Immutable exact book position and persistent local proof captured by one
 * DAO statement. Rowid remains supplemental; nonce and revision cannot be
 * inferred from any mutable Book object or restored archive. */
data class BookProgressDurableSnapshot(
    val rowId: Long,
    val bookUrl: String,
    val origin: String,
    val originName: String,
    val name: String,
    val author: String,
    val tocUrl: String,
    val latestChapterTitle: String?,
    val latestChapterTime: Long,
    val totalChapterNum: Int,
    val durChapterTitle: String?,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTime: Long,
    val durVolumeIndex: Int,
    val chapterInVolumeIndex: Int,
    val syncTime: Long,
    val databaseNonce: String,
    val revision: Long,
)

data class BookProgressLocalPosition(
    val title: String?,
    val chapterIndex: Int,
    val chapterPos: Int,
    val chapterTime: Long,
)

/** Actual immutable chapter row and its book incarnation, captured by one DAO query.
 * No content hash or remote edition identity is inferred from DB metadata. */
data class BookProgressTargetChapter(
    val bookUrl: String,
    val chapterIndex: Int,
    val rawUrl: String,
    val rawTitle: String,
    val baseUrl: String,
    val isVolume: Boolean,
    val isVip: Boolean,
    val isPay: Boolean,
    val resourceUrl: String?,
    val tag: String?,
    val start: Long?,
    val end: Long?,
    val startFragmentId: String?,
    val endFragmentId: String?,
    val variable: String?,
    val origin: String,
    val tocUrl: String,
    val databaseNonce: String,
    val revision: Long,
)

enum class BookProgressPositionKind { TEXT_OFFSET, MANGA_PAGE_INDEX }

/** Caller-proven actual rendered local edition/title mapping and inclusive position
 * bound. Never derive the bound from wordCount, chapter count or byte offsets.
 * Missing content/edition or title mapping evidence means no proof/no Apply.
 * Do not log chapter payload/variables. These values are local only. */
data class BookProgressTargetChapterProof(
    val chapter: BookProgressTargetChapter,
    val validatedProgressTitle: String,
    val positionKind: BookProgressPositionKind,
    val maxPositionInclusive: Int,
)

internal fun BookProgressTargetChapterProof.matches(
    expected: BookProgressDurableSnapshot,
    position: BookProgressLocalPosition,
): Boolean = with(chapter) {
    bookUrl == expected.bookUrl && origin == expected.origin && tocUrl == expected.tocUrl &&
        databaseNonce == expected.databaseNonce && revision == expected.revision &&
        chapterIndex == position.chapterIndex && chapterIndex in 0 until expected.totalChapterNum &&
        rawUrl.isNotBlank() && rawTitle.isNotBlank() && !isVolume &&
        (start == null || start >= 0) && (end == null || end >= 0) &&
        (start == null || end == null || start <= end) &&
        validatedProgressTitle.isNotBlank() && validatedProgressTitle == position.title &&
        maxPositionInclusive >= 0 && position.chapterPos in 0..maxPositionInclusive
}

internal enum class BookProgressPullIntent {
    AUTOMATIC_ADVANCE,
    USER_CONFIRMED_REPLACE,
}

internal sealed interface BookProgressLocalMutation {
    val newSyncTime: Long

    data class Apply(
        val position: BookProgressLocalPosition,
        override val newSyncTime: Long,
        val intent: BookProgressPullIntent,
        val targetProof: BookProgressTargetChapterProof,
    ) : BookProgressLocalMutation

    /** Caller must hold a verified exact upload receipt. No receipt is minted here. */
    data class Ack(override val newSyncTime: Long) : BookProgressLocalMutation
}

internal fun BookProgressDurableSnapshot.isUsableProgressSnapshot(): Boolean =
    databaseNonce.length == 32 && databaseNonce.all { it in '0'..'9' || it in 'a'..'f' } &&
        revision >= 0 && revision < Long.MAX_VALUE && rowId > 0 && bookUrl.isNotBlank() && origin.isNotBlank() && name.isNotBlank() &&
        latestChapterTime >= 0 && totalChapterNum >= 0 && durChapterIndex >= 0 && durChapterPos >= 0 &&
        durChapterTime >= 0 && syncTime >= 0 && durVolumeIndex >= 0 &&
        chapterInVolumeIndex >= 0 &&
        (totalChapterNum == 0 || durChapterIndex < totalChapterNum)

/** Local position policy only. Transport/edition/chapter identity is not established
 * here. Immutable local chapter proof is required; caller still verifies actual content/edition, title mapping, bound and receipt provenance. */
internal fun permitsLocalProgressMutation(
    expected: BookProgressDurableSnapshot,
    mutation: BookProgressLocalMutation,
): Boolean {
    if (!expected.isUsableProgressSnapshot() || mutation.newSyncTime <= 0 ||
        mutation.newSyncTime < expected.syncTime) return false
    return when (mutation) {
        is BookProgressLocalMutation.Ack -> true
        is BookProgressLocalMutation.Apply -> {
            val p = mutation.position
            if (p.chapterIndex !in 0 until expected.totalChapterNum ||
                p.chapterPos < 0 || p.chapterTime < 0 || !mutation.targetProof.matches(expected, p)) return false
            mutation.intent == BookProgressPullIntent.USER_CONFIRMED_REPLACE ||
                p.chapterIndex > expected.durChapterIndex ||
                (p.chapterIndex == expected.durChapterIndex && p.chapterPos > expected.durChapterPos)
        }
    }
}

internal enum class BookProgressPublicationAdmission {
    STALE_OR_REPLAYED,
    INVALID_POSITION_OR_CLOCK,
    STALE_DURABLE_SNAPSHOT,
    LOCAL_STORE_UNAVAILABLE,
    // Means exact one local durable write, NOT a remote receipt or wire success.
    LOCAL_APPLIED,
}

/** One Activity/reader/bulk-request owner, not a global current-book singleton.
 * Opening a route or capturing a newer request supersedes previous grants,
 * even for the same URL. Revoke the exact scope on close/local seek/retarget.
 * No network under this monitor; final durable publication runs a single
 * short local statement under the same owner monitor (owner -> database).
 * Never acquire this monitor while holding a Room transaction. */
internal class BookProgressLocalOwner {
    internal class Scope internal constructor(val bookUrl: String)
    internal class Lease internal constructor(
        internal val owner: BookProgressLocalOwner,
        internal val scope: Scope,
        val expected: BookProgressDurableSnapshot,
    )

    private val monitor = Any()
    private var activeScope: Scope? = null
    private var activeLease: Lease? = null

    fun open(bookUrl: String): Scope = synchronized(monitor) {
        require(bookUrl.isNotBlank())
        Scope(bookUrl).also {
            activeScope = it
            activeLease = null
        }
    }

    fun capture(scope: Scope, expected: BookProgressDurableSnapshot): Lease? = synchronized(monitor) {
        if (activeScope !== scope) return@synchronized null
        // A new request on this exact owner supersedes the old request even
        // when its snapshot turns out invalid. A stale other owner cannot revoke us.
        activeLease = null
        if (scope.bookUrl != expected.bookUrl || !expected.isUsableProgressSnapshot()) {
            return@synchronized null
        }
        Lease(this, scope, expected).also { activeLease = it }
    }

    fun isCurrent(lease: Lease): Boolean = synchronized(monitor) {
        lease.owner === this && activeScope === lease.scope && activeLease === lease
    }

    fun revoke(scope: Scope) = synchronized(monitor) {
        if (activeScope === scope) {
            activeScope = null
            activeLease = null
        }
    }

    /** Scoped production entry point: only actual durable BookDao statements.
     * Caller must hold verified remote receipt and chapter mapping; invoke on
     * IO outside an existing Room transaction or network lock. */
    fun commitLocalProgress(
        lease: Lease,
        mutation: BookProgressLocalMutation,
        dao: BookDao,
    ): BookProgressPublicationAdmission = commitWith(lease, mutation) { expected, change ->
        when (change) {
            is BookProgressLocalMutation.Apply -> dao.applyBookProgressIfCurrent(
                expected, change.position, change.newSyncTime, change.targetProof
            )
            is BookProgressLocalMutation.Ack -> dao.ackBookProgressIfCurrent(
                expected, change.newSyncTime
            )
        }
    }

    /**
     * Publication-only final guard seam. Caller must already hold the exact
     * captured configuration authority fence and run off the UI thread.
     * The synchronous guard is invoked under this original owner monitor,
     * BEFORE lease consumption and DAO CAS. It must not suspend or perform
     * network I/O. This does not establish that the Android configuration
     * lock/Room/UI lock order is safe; no ordinary caller is activated.
     */
    fun commitLocalProgressForPublication(
        lease: Lease,
        mutation: BookProgressLocalMutation,
        dao: BookDao,
        requireCurrent: () -> Unit,
    ): BookProgressPublicationAdmission = synchronized(monitor) {
        if (lease.owner !== this || activeScope !== lease.scope || activeLease !== lease) {
            return@synchronized BookProgressPublicationAdmission.STALE_OR_REPLAYED
        }
        if (!permitsLocalProgressMutation(lease.expected, mutation)) {
            activeLease = null
            return@synchronized BookProgressPublicationAdmission.INVALID_POSITION_OR_CLOCK
        }
        try {
            requireCurrent()
        } catch (failure: Throwable) {
            // The guard can throw cancellation/revocation or even reenter
            // the owner. Retire only the exact original grant; never B.
            if (activeScope === lease.scope && activeLease === lease) activeLease = null
            throw failure
        }
        // The shared existing commit repeats exact lease/mutation admission
        // under this same reentrant monitor and only then consumes the lease.
        // Reentrant replacement during the guard cannot spend the new owner.
        commitLocalProgress(lease, mutation, dao)
    }

    /** Private one-shot admission; exactly one affected row is local receipt,
     * never an inferred transport success. */
    private fun commitWith(
        lease: Lease,
        mutation: BookProgressLocalMutation,
        durableWrite: (BookProgressDurableSnapshot, BookProgressLocalMutation) -> Int,
    ): BookProgressPublicationAdmission = synchronized(monitor) {
        if (lease.owner !== this || activeScope !== lease.scope || activeLease !== lease) {
            return@synchronized BookProgressPublicationAdmission.STALE_OR_REPLAYED
        }
        activeLease = null
        if (!permitsLocalProgressMutation(lease.expected, mutation)) {
            return@synchronized BookProgressPublicationAdmission.INVALID_POSITION_OR_CLOCK
        }
        try {
            when (durableWrite(lease.expected, mutation)) {
                1 -> BookProgressPublicationAdmission.LOCAL_APPLIED
                0 -> BookProgressPublicationAdmission.STALE_DURABLE_SNAPSHOT
                // Impossible for an exact primary-key UPDATE. Never claim success.
                else -> BookProgressPublicationAdmission.LOCAL_STORE_UNAVAILABLE
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A query/commit failure must not be presented as local success.
            BookProgressPublicationAdmission.LOCAL_STORE_UNAVAILABLE
        }
    }
}
