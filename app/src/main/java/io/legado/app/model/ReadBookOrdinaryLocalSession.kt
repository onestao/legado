package io.legado.app.model

import io.legado.app.data.dao.BookDao
import io.legado.app.data.dao.BookProgressDurableSnapshot
import io.legado.app.data.dao.BookProgressLocalOwner
import io.legado.app.data.dao.BookProgressLocalPosition
import io.legado.app.data.dao.BookProgressLocalWriter
import io.legado.app.data.dao.OrdinaryProgressIdentity

/** Bridges the existing ReadBook runtime to its one ordinary save owner.
 * No new cloud entry: unverified/legacy runtime is local-only. Short
 * synchronization covers immutable intent capture/admission, never DB/JS/IO.
 * Existing global executor supplies one ordered local write lane.
 */
internal class ReadBookOrdinaryLocalSession {
    internal class Epoch internal constructor(val book: Any, val identity: OrdinaryProgressIdentity)
    internal class Intent internal constructor(
        val epoch: Epoch,
        val position: BookProgressLocalPosition,
        val lastCheckCount: Int,
    )
    internal class Reservation internal constructor(
        val intent: Intent,
        val resolved: BookProgressLocalPosition,
        internal val durableRuntime: BookProgressLocalWriter.Runtime?,
    )
    private val lock = Any()
    private val owner = BookProgressLocalOwner()
    private val writer = BookProgressLocalWriter(owner)
    private var current: Epoch? = null
    private var durable: BookProgressLocalWriter.Runtime? = null
    private var latest: Intent? = null
    private var hasCaptured = false
    private var busy: Reservation? = null
    private var attaching: Epoch? = null

    /** Every real assignment/reopen, even same URL or object, is a new epoch.
     * An old reservation already admitted before the change may finish its
     * exact old write, but cannot publish into the new reader runtime. */
    fun replace(book: Any?, identity: OrdinaryProgressIdentity?): Epoch? = synchronized(lock) {
        durable?.let(writer::detach)
        durable = null
        latest = null
        hasCaptured = false
        current = if (book != null && identity != null) Epoch(book, identity) else null
        current
    }

    fun epoch(book: Any, identity: OrdinaryProgressIdentity): Epoch? = synchronized(lock) {
        current?.takeIf { it.book === book && it.identity == identity }
    }

    /** IO only, before any local event of this epoch was captured. Actual
     * reader opening must already possess the matching durable snapshot.
     * No later read is allowed to authorize an old queued intent. */
    fun attachDurable(epoch: Epoch, expected: BookProgressDurableSnapshot): Boolean {
        if (!epoch.identity.matches(expected)) return false
        synchronized(lock) {
            if (current !== epoch || hasCaptured || latest != null || busy != null || durable != null || attaching != null) return false
            attaching = epoch
        }
        // Existing owner opening remains outside the UI capture lock.
        val scope = owner.open(epoch.identity.bookUrl)
        val attached = synchronized(lock) {
            attaching = null
            if (current !== epoch || hasCaptured || latest != null || busy != null || durable != null) false
            else {
                val actual = writer.attach(scope, epoch.identity, expected)
                if (actual != null && writer.mode(actual) == BookProgressLocalWriter.Mode.DURABLE) {
                    durable = actual
                    true
                } else {
                    actual?.let(writer::detach)
                    false
                }
            }
        }
        if (!attached) owner.revoke(scope)
        return attached
    }

    /** Capture the actual cursor before executor and title/source processing. */
    fun capture(epoch: Epoch, p: BookProgressLocalPosition, lastCheckCount: Int): Intent? =
        synchronized(lock) {
            if (current !== epoch) return@synchronized null
            hasCaptured = true
            if (p.chapterIndex < 0 || p.chapterPos < 0 || p.chapterTime < 0 || lastCheckCount < 0) {
                latest = null
                return@synchronized null
            }
            Intent(epoch, p, lastCheckCount).also { latest = it }
        }

    fun isLatest(intent: Intent): Boolean = synchronized(lock) {
        current === intent.epoch && latest === intent
    }

    /** Only already-captured intent may supply IO-resolved title, never a
     * new global book/position. Reserve once; subsequent event comes after it. */
    fun reserve(intent: Intent, resolvedTitle: String?): Reservation? = synchronized(lock) {
        if (current !== intent.epoch || latest !== intent || busy != null) return@synchronized null
        val resolved = intent.position.copy(title = resolvedTitle)
        val actual = durable
        if (actual != null && writer.captureLocal(actual, resolved, intent.lastCheckCount)
            !is BookProgressLocalWriter.Capture.Queued) return@synchronized null
        latest = null // consume exact immutable event
        Reservation(intent, resolved, actual).also { busy = it }
    }

    /** Invoked on existing local IO writer. Legacy is the explicit no-proof
     * path for unopened/unsupported/old-sync runtime; never use it after a
     * durable writer conflict. Caller must verify same actual row identity and
     * use targeted DB transaction, not write a retained whole Book. */
    fun commit(reservation: Reservation, dao: BookDao, localOnlyWrite: () -> Boolean): Boolean {
        val actual = reservation.durableRuntime
        val admitted = synchronized(lock) { busy === reservation && current === reservation.intent.epoch }
        var written = false
        try {
            if (admitted) {
                written = if (actual == null) localOnlyWrite()
                else writer.drainLatest(actual, dao) is BookProgressLocalWriter.Drain.Committed
            }
        } finally {
            synchronized(lock) {
                if (busy === reservation) busy = null
            }
        }
        // The write may have been validly ordered before a new cursor; recent/
        // widget projection must not resurrect stale runtime or newer intent.
        return written && synchronized(lock) {
            current === reservation.intent.epoch && latest == null && busy == null
        }
    }

    /** Intentional revision/content change (e.g. charset commit). Retire
     * precisely this epoch, not a newly opened reader. Catalog reload opens
     * the fresh durable scope. No conflict-triggered downgrade. */
    fun renewAfterIntentionalChange(epoch: Epoch): Epoch? = synchronized(lock) {
        if (current !== epoch) return@synchronized null
        durable?.let(writer::detach)
        durable = null
        latest = null
        hasCaptured = false
        Epoch(epoch.book, epoch.identity).also { current = it }
    }

    /** Exact epoch for non-progress settings/recent actions; no cloud proof. */
    fun isCurrent(epoch: Epoch): Boolean = synchronized(lock) { current === epoch }
}
