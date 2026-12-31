package io.legado.app.data.dao

/** Ordinary local positions are not remote coordinate proof. In particular,
 * a legitimate local simulation can go beyond the currently stored TOC count. */
internal fun isOrdinaryProgressIdentityUsable(s: BookProgressDurableSnapshot): Boolean =
    s.rowId > 0 && s.bookUrl.isNotBlank() && s.origin.isNotBlank() &&
        s.databaseNonce.length == 32 && s.databaseNonce.all { it in '0'..'9' || it in 'a'..'f' } &&
        s.revision >= 0 && s.revision < Long.MAX_VALUE - 1

internal fun isOrdinaryProgressPositionUsable(p: BookProgressLocalPosition, lastCheckCount: Int): Boolean =
    p.chapterIndex >= 0 && p.chapterPos >= 0 && p.chapterTime >= 0 && lastCheckCount >= 0

/** Produced by BookDao's compare + verified postimage in one Room transaction. */
@ConsistentCopyVisibility
data class BookProgressOrdinaryReceipt internal constructor(
    val before: BookProgressDurableSnapshot,
    val position: BookProgressLocalPosition,
    val lastCheckCount: Int,
    val after: BookProgressDurableSnapshot,
) {
    internal fun hasExactPostimage(): Boolean =
        isOrdinaryProgressIdentityUsable(before) &&
            isOrdinaryProgressPositionUsable(position, lastCheckCount) &&
            after.revision > before.revision && after.revision < Long.MAX_VALUE &&
            after == before.copy(
                durChapterTitle = position.title, durChapterIndex = position.chapterIndex,
                durChapterPos = position.chapterPos, durChapterTime = position.chapterTime,
                revision = after.revision,
            )
}

/** Exact identity of the opened local renderer, not a name/author lookup. */
internal data class OrdinaryProgressIdentity(
    val bookUrl: String,
    val origin: String,
    val originName: String,
    val tocUrl: String,
    val name: String,
    val author: String,
) {
    fun matches(s: BookProgressDurableSnapshot) =
        bookUrl == s.bookUrl && origin == s.origin && originName == s.originName &&
            tocUrl == s.tocUrl && name == s.name && author == s.author
}

/** Unactivated common writer admission for a caller's EXISTING local owner.
 *
 * No monitor spans IO or a suspend call. Main may synchronously enqueue or
 * invalidate; IO reserves one short operation then performs actual DAO work
 * outside the monitor. Once reserved, that operation is ordered before any
 * subsequent local event. Subsequent events invalidate render adoption and
 * follow only the actual committed postimage (never freshly sampled state).
 *
 * Lock order for future cloud integration: authority -> brief reserveCloud()
 * -> existing owner -> Room. The actor never takes authority and never takes
 * existing owner while its own monitor is held. The caller must exclusively
 * use this admission for the attached scope, including before all cloud commits.
 * The caller's existing owner open/revoke/capture stays on IO, and no DB work
 * is performed while holding a Room transaction from outside.
 */
internal class BookProgressLocalWriter(private val owner: BookProgressLocalOwner) {
    internal class Runtime internal constructor(
        val scope: BookProgressLocalOwner.Scope,
        val identity: OrdinaryProgressIdentity,
    )
    internal class Intent internal constructor(
        val runtime: Runtime,
        val position: BookProgressLocalPosition,
        val lastCheckCount: Int,
        internal val eventEpoch: Any,
    )

    enum class Mode { DURABLE, LOCAL_ONLY_REQUIRED, HOLD }
    sealed interface Capture {
        data class Queued(val intent: Intent) : Capture
        data object LocalOnlyRequired : Capture
        data object Rejected : Capture
    }
    sealed interface Drain {
        data object Stale : Drain
        data object Busy : Drain
        data object NothingQueued : Drain
        data object LocalOnlyRequired : Drain
        data object Held : Drain
        data class Committed(val intent: Intent, val receipt: BookProgressOrdinaryReceipt) : Drain
    }

    internal class CloudCapture internal constructor(
        val runtime: Runtime, val expected: BookProgressDurableSnapshot,
        internal val eventEpoch: Any,
    )
    internal class CloudGrant internal constructor(
        internal val capture: CloudCapture,
        val lease: BookProgressLocalOwner.Lease,
    )
    internal class CloudReservation internal constructor(
        internal val grant: CloudGrant, internal val mutation: BookProgressLocalMutation,
    )
    /** KnownNoWrite requires affirmative pre-DB rejection (e.g. authority denied);
     * stale/failed/uncertain DB outcome is not KnownNoWrite. Committed requires
     * the actual same-transaction receipt, not a later re-read. */
    sealed interface CloudCompletion {
        data object KnownNoWrite : CloudCompletion
        data object Indeterminate : CloudCompletion
        data class Committed(val postimage: BookProgressDurableSnapshot) : CloudCompletion
    }
    internal class CloudAdoption internal constructor(
        internal val runtime: Runtime, val postimage: BookProgressDurableSnapshot,
    )

    private class LocalReservation(
        val intent: Intent, val expected: BookProgressDurableSnapshot,
    )
    private val lock = Any()
    private var runtime: Runtime? = null
    private val attachedScopes = java.util.WeakHashMap<BookProgressLocalOwner.Scope, Boolean>()
    private var eventEpoch = Any()
    private var unflushedLocal = false
    private var mode = Mode.HOLD
    private var baseline: BookProgressDurableSnapshot? = null
    private var pending: Intent? = null
    private var localBusy: LocalReservation? = null
    private var creatingCloud: CloudCapture? = null
    private var usableCapture: CloudCapture? = null
    private var cloudGrant: CloudGrant? = null
    private var cloudBusy: CloudReservation? = null
    private var adoption: CloudAdoption? = null

    /** Attach once per actual existing owner scope. Caller must have captured
     * the snapshot from this opened runtime on IO, before accepting events.
     * Reopening same URL requires a new actual scope. Ordinary local-only mode
     * needs verified allocator-unavailable at initial admission, no automatic
     * downgrade for a missing row, conflict or unknown exception. */
    fun attach(
        scope: BookProgressLocalOwner.Scope,
        identity: OrdinaryProgressIdentity,
        snapshot: BookProgressDurableSnapshot?,
        allocatorUnavailable: Boolean = false,
    ): Runtime? = synchronized(lock) {
        if (scope.bookUrl != identity.bookUrl || identity.bookUrl.isBlank() ||
            identity.origin.isBlank() || attachedScopes.containsKey(scope)) return@synchronized null
        Runtime(scope, identity).also {
            attachedScopes[scope] = true
            invalidateQueuedLocked()
            eventEpoch = Any()
            unflushedLocal = false
            runtime = it
            baseline = snapshot?.takeIf { s ->
                identity.matches(s) && isOrdinaryProgressIdentityUsable(s)
            }
            mode = when {
                baseline != null && !allocatorUnavailable -> Mode.DURABLE
                allocatorUnavailable && (snapshot == null || identity.matches(snapshot)) ->
                    Mode.LOCAL_ONLY_REQUIRED
                else -> Mode.HOLD
            }
            if (mode != Mode.DURABLE) baseline = null
        }
    }

    fun mode(runtime: Runtime): Mode = synchronized(lock) {
        if (this.runtime === runtime) mode else Mode.HOLD
    }

    /** Synchronous UI invalidation before replacing renderer/source/config or
     * initiating book switch. Retired in-flight result cannot adopt into new scope.
     * Actual BookProgressLocalOwner revocation remains caller-owned on IO. */
    fun detach(runtime: Runtime) = synchronized(lock) {
        if (this.runtime === runtime) {
            invalidateQueuedLocked()
            this.runtime = null
            baseline = null
            mode = Mode.HOLD
        }
    }

    private fun invalidateQueuedLocked() {
        pending = null
        invalidateCloudLocked()
    }
    private fun invalidateCloudLocked() {
        usableCapture = null
        cloudGrant = null
        adoption = null
    }
    private fun holdLocked() {
        mode = Mode.HOLD
        baseline = null
        invalidateQueuedLocked()
    }
    private fun busyLocked(): Boolean =
        localBusy != null || creatingCloud != null || cloudBusy != null

    /** Must happen at actual event time, before async processing/dispatch.
     * Latest immutable intent identity is the sequence; no wrapping counter. */
    fun captureLocal(
        runtime: Runtime, position: BookProgressLocalPosition, lastCheckCount: Int = 0,
    ): Capture = synchronized(lock) {
        if (this.runtime !== runtime) return@synchronized Capture.Rejected
        invalidateCloudLocked()
        eventEpoch = Any()
        unflushedLocal = true
        if (mode == Mode.LOCAL_ONLY_REQUIRED) return@synchronized Capture.LocalOnlyRequired
        if (mode != Mode.DURABLE || !isOrdinaryProgressPositionUsable(position, lastCheckCount)) {
            // Invalid/unknown cursor supersedes earlier intent, not a reason to save old page.
            pending = null
            return@synchronized Capture.Rejected
        }
        Intent(runtime, position, lastCheckCount, eventEpoch).also { pending = it }.let(Capture::Queued)
    }

    /** True if caller should schedule/re-schedule a drain after a busy operation. */
    fun hasQueued(runtime: Runtime): Boolean = synchronized(lock) {
        this.runtime === runtime && pending != null
    }

    /** Real DAO transaction, invoke on IO. At most the latest captured intent;
     * an old runnable cannot sample a new global Book or another runtime.
     * BUSY leaves pending intact; caller must drain again after completion. */
    fun drainLatest(runtime: Runtime, dao: BookDao): Drain {
        val reservation = synchronized(lock) {
            if (this.runtime !== runtime) return Drain.Stale
            if (mode == Mode.LOCAL_ONLY_REQUIRED) return Drain.LocalOnlyRequired
            if (mode != Mode.DURABLE) return Drain.Held
            if (busyLocked()) return Drain.Busy
            val intent = pending ?: return Drain.NothingQueued
            val expected = baseline ?: return Drain.Held
            if (!isOrdinaryProgressIdentityUsable(expected)) {
                holdLocked()
                return Drain.Held
            }
            pending = null
            invalidateCloudLocked()
            LocalReservation(intent, expected).also { localBusy = it }
        }
        val receipt = try {
            dao.commitOrdinaryLocalProgress(
                reservation.expected, reservation.intent.position, reservation.intent.lastCheckCount
            )
        } catch (cancelled: java.util.concurrent.CancellationException) {
            finishLocal(reservation, null)
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return finishLocal(reservation, receipt)
    }

    private fun finishLocal(r: LocalReservation, receipt: BookProgressOrdinaryReceipt?): Drain =
        synchronized(lock) {
            if (localBusy !== r) return@synchronized Drain.Held
            localBusy = null
            if (runtime !== r.intent.runtime) return@synchronized Drain.Stale
            if (receipt == null || receipt.before != r.expected ||
                receipt.position != r.intent.position || receipt.lastCheckCount != r.intent.lastCheckCount ||
                !receipt.hasExactPostimage()
            ) {
                holdLocked()
                return@synchronized Drain.Held
            }
            baseline = receipt.after
            if (eventEpoch === r.intent.eventEpoch && pending == null) unflushedLocal = false
            if (!isOrdinaryProgressIdentityUsable(receipt.after)) {
                // An externally exhausted counter demands new explicit local-only
                // admission; the completed durable write itself remains a receipt.
                holdLocked()
            }
            Drain.Committed(r.intent, receipt)
        }

    /** Begin only after the own local queue drained; caller performs owner.capture
     * on IO outside monitor, then completes with that exact lease. */
    fun beginCloudCapture(runtime: Runtime): CloudCapture? = synchronized(lock) {
        if (this.runtime !== runtime || mode != Mode.DURABLE || busyLocked() || pending != null || unflushedLocal) {
            return@synchronized null
        }
        val expected = baseline?.takeIf { it.isUsableProgressSnapshot() } ?: return@synchronized null
        invalidateCloudLocked()
        CloudCapture(runtime, expected, eventEpoch).also { creatingCloud = it; usableCapture = it }
    }

    /** Always complete/cancel this token, including on owner failure. */
    fun finishCloudCapture(capture: CloudCapture, lease: BookProgressLocalOwner.Lease?): CloudGrant? =
        synchronized(lock) {
            if (creatingCloud !== capture) return@synchronized null
            creatingCloud = null
            val valid = usableCapture === capture
            usableCapture = null
            if (!valid || runtime !== capture.runtime || baseline != capture.expected ||
                mode != Mode.DURABLE || pending != null || unflushedLocal || eventEpoch !== capture.eventEpoch ||
                lease == null ||
                lease.owner !== owner || lease.scope !== capture.runtime.scope ||
                lease.expected != capture.expected
            ) return@synchronized null
            CloudGrant(capture, lease).also { cloudGrant = it }
        }

    /** Non-consuming actor gate for transport/confirmation stages. Does not
     * certify current database, existing owner or remote authority; caller
     * verifies all of those separately without IO under this monitor. */
    fun isCloudGrantCurrent(grant: CloudGrant): Boolean = synchronized(lock) {
        isCloudGrantCurrentLocked(grant)
    }

    private fun isCloudGrantCurrentLocked(grant: CloudGrant): Boolean =
        cloudGrant === grant && runtime === grant.capture.runtime && mode == Mode.DURABLE &&
            !busyLocked() && pending == null && !unflushedLocal && eventEpoch === grant.capture.eventEpoch &&
            baseline == grant.capture.expected

    /** Final admission must be inside peer authority's no-HTTP publication
     * gate, immediately before existing owner's actual scoped commit.
     * A later local event is ordered AFTER this reserved publication, not
     * retroactively before a potentially already-committed statement. */
    fun reserveCloud(grant: CloudGrant, mutation: BookProgressLocalMutation): CloudReservation? =
        synchronized(lock) {
            if (!isCloudGrantCurrentLocked(grant)) return@synchronized null
            invalidateCloudLocked()
            if (!permitsLocalProgressMutation(grant.capture.expected, mutation)) return@synchronized null
            CloudReservation(grant, mutation).also { cloudBusy = it }
        }

    /** No actual cloud path activated here. The shared publication owner must
     * provide exact transaction postimage, else Indeterminate and reload HOLD.
     * New pending intent can chain only this admitted actual receipt. */
    fun finishCloud(reservation: CloudReservation, completion: CloudCompletion): CloudAdoption? =
        synchronized(lock) {
            if (cloudBusy !== reservation) return@synchronized null
            cloudBusy = null
            if (runtime !== reservation.grant.capture.runtime) return@synchronized null
            when (completion) {
                CloudCompletion.KnownNoWrite -> null
                CloudCompletion.Indeterminate -> { holdLocked(); null }
                is CloudCompletion.Committed -> {
                    val expected = reservation.grant.capture.expected
                    val after = completion.postimage
                    val post = when (val change = reservation.mutation) {
                        is BookProgressLocalMutation.Ack ->
                            expected.copy(syncTime = change.newSyncTime, revision = after.revision)
                        is BookProgressLocalMutation.Apply -> expected.copy(
                            durChapterTitle = change.position.title, durChapterIndex = change.position.chapterIndex,
                            durChapterPos = change.position.chapterPos, durChapterTime = change.position.chapterTime,
                            syncTime = change.newSyncTime, revision = after.revision,
                        )
                    }
                    if (after.revision <= expected.revision || after != post ||
                        !isOrdinaryProgressIdentityUsable(after)
                    ) { holdLocked(); return@synchronized null }
                    baseline = after
                    // Even a newer rejected cursor invalidates older render adoption.
                    if (pending != null || unflushedLocal ||
                        eventEpoch !== reservation.grant.capture.eventEpoch ||
                        reservation.mutation is BookProgressLocalMutation.Ack
                    ) return@synchronized null
                    CloudAdoption(reservation.grant.capture.runtime, after).also { adoption = it }
                }
            }
        }

    /** Must recheck on the actual renderer owner at callback time; no saveRead. */
    fun canAdoptCloud(result: CloudAdoption): Boolean = synchronized(lock) {
        adoption === result && runtime === result.runtime &&
            baseline == result.postimage && mode == Mode.DURABLE && pending == null && !unflushedLocal
    }
}
