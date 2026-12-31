package io.legado.app.help.progress

import io.legado.app.data.dao.BookProgressLocalMutation
import io.legado.app.data.dao.BookProgressLocalOwner
import io.legado.app.data.dao.BookProgressLocalPosition
import io.legado.app.data.dao.BookProgressPositionKind
import io.legado.app.data.dao.BookProgressPublicationAdmission
import io.legado.app.data.dao.BookProgressPullIntent
import io.legado.app.data.dao.BookProgressTargetChapterProof
import io.legado.app.data.dao.matches
import io.legado.app.data.dao.permitsLocalProgressMutation
import io.legado.app.lib.cloud.DefaultProgressSession
import io.legado.app.lib.cloud.DefaultProgressRevokedException
import java.util.concurrent.CancellationException

/**
 * Unactivated integration seam. This is NOT a new reader or configuration owner.
 *
 * An actual adapter must run the callback synchronously on its calling worker,
 * within the same exclusive authority fence used by ALL relevant configuration
 * writers, and keep it until the single durable CAS has returned. It must not
 * perform HTTP or wait for a suspended continuation inside that fence. No
 * callback may run after returning. If it cannot prove lock order, worker
 * admission, bounded local transaction, and UI-nonblocking invalidation,
 * it must not expose this fence. A second independent mutex is not sufficient.
 *
 * In particular, the existing blocking BackupConfigurationOwner monitor and
 * BookProgressLocalOwner monitor do not by themselves prove safe Room/UI
 * integration. The actual Android adapter remains HOLD.
 */
internal fun interface DefaultProgressExclusivePublication {
    fun tryRunOnWorker(action: () -> Unit)
}

/**
 * Bind once to the original local lease, not a recaptured global Book.
 * Bind to the same session holding this exact lease. Only the opaque session
 * publication proof is accepted; the callback is private so a fabricated
 * candidate/no-op guard cannot bypass the session. A separate session must
 * not be recaptured here.
 *
 * chapterProof must resolve the current actual edition/coordinate bound and
 * checked title while inside the same fence; a DB chapter row alone is not
 * proof. commit must call the exact lease owner's synchronous DAO CAS, not
 * update the singleton Book, retry, or run a whole-row update. It MUST invoke
 * its supplied finalGuard synchronously inside the original owner monitor,
 * immediately before the DAO CAS, before lease consumption. The narrow
 * new owner hook has this order; actual Android authority wiring is still
 * unavailable. The real
 * ACK SQL also does not check a target chapter row; this shim cannot certify
 * that missing local-content or chapter revision proof.
 */
internal class DefaultProgressLocalPublicationFence(
    private val session: DefaultProgressSession,
    private val lease: BookProgressLocalOwner.Lease,
    private val positionKind: BookProgressPositionKind,
    private val pullIntent: BookProgressPullIntent,
    private val exclusive: DefaultProgressExclusivePublication?,
    private val workerAdmitted: () -> Boolean,
    private val chapterProof: (BookProgressLocalPosition) -> BookProgressTargetChapterProof?,
    private val clock: () -> Long?,
    private val commit: (BookProgressLocalOwner.Lease, BookProgressLocalMutation, finalGuard: () -> Unit) -> BookProgressPublicationAdmission,
) {
    suspend fun publish(proof: DefaultProgressSession.PublicationProof): DefaultProgressSession.PublicationAdmission =
        session.publish(proof, lease, ::publishCandidate)

    private fun publishCandidate(candidate: DefaultProgressSession.PublicationCandidate, requireCurrent: () -> Unit): Boolean {
        val lock = exclusive ?: return false
        if (!workerAdmitted()) return false
        val caller = Thread.currentThread()
        var open = true
        var entered = false
        var applied = false
        try {
            lock.tryRunOnWorker {
                if (Thread.currentThread() !== caller || !open || entered) return@tryRunOnWorker
                entered = true
                if (!workerAdmitted() || !lease.owner.isCurrent(lease)) return@tryRunOnWorker
                val expected = lease.expected
                val observed = candidate.progress
                if (observed.name != expected.name || observed.author != expected.author)
                    return@tryRunOnWorker
                val pos = BookProgressLocalPosition(
                    observed.durChapterTitle, observed.durChapterIndex, observed.durChapterPos,
                    observed.durChapterTime
                )
                val proof = chapterProof(pos) ?: return@tryRunOnWorker
                if (proof.positionKind != positionKind || !proof.matches(expected, pos))
                    return@tryRunOnWorker
                val now = clock() ?: return@tryRunOnWorker
                val mutation = when (candidate) {
                    is DefaultProgressSession.PublicationCandidate.Read ->
                        BookProgressLocalMutation.Apply(pos, now, pullIntent, proof)
                    is DefaultProgressSession.PublicationCandidate.UploadAck -> {
                        // ACK applies ONLY to the original actual local upload
                        // coordinates and title/time, not merely a matching name.
                        if (pos != BookProgressLocalPosition(expected.durChapterTitle,
                                expected.durChapterIndex, expected.durChapterPos, expected.durChapterTime))
                            return@tryRunOnWorker
                        BookProgressLocalMutation.Ack(now)
                    }
                }
                if (!permitsLocalProgressMutation(expected, mutation)) return@tryRunOnWorker
                // The adapter must invoke this guard INSIDE actual owner admission,
                // not before a potentially blocking attempt to obtain its monitor.
                // No post-commit guard: subsequent revocation cannot undo a
                // proven local durable write.
                var guardInvoked = false
                var guardVerified = false
                var guardFailed: Exception? = null
                val admission = commit(lease, mutation) {
                    check(Thread.currentThread() === caller && open && !guardInvoked)
                    guardInvoked = true
                    try {
                        requireCurrent()
                        guardVerified = true
                    } catch (e: Exception) {
                        guardFailed = e
                        throw e
                    }
                }
                applied = guardVerified && admission == BookProgressPublicationAdmission.LOCAL_APPLIED
                // Existing local owner catches some exceptions from its DAO;
                // preserve a known session revocation instead of masking it.
                guardFailed?.let { throw it }
            }
        } catch (revoked: DefaultProgressRevokedException) {
            if (!applied) throw revoked
        } catch (cancelled: CancellationException) {
            if (!applied) throw cancelled
        } catch (_: Exception) {
            // A thrown DAO call can have ambiguous effects. Never retry/present
            // no-execution. A known successful commit remains successful even
            // if the outer lock adapter fails during teardown.
        } finally {
            open = false
        }
        return applied
    }
}
