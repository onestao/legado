package io.legado.app.help.progress

import io.legado.app.data.entities.BookProgress
import io.legado.app.lib.cloud.DefaultProgressFailure
import io.legado.app.lib.cloud.DefaultProgressSession
import io.legado.app.lib.cloud.DefaultProgressWrite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Immutable identity of the local edition, not the legacy remote name/author key. */
internal data class DefaultProgressBookIdentity(
    val bookUrl: String,
    val origin: String,
    val tocUrl: String,
    val name: String,
    val author: String,
) {
    fun matchesWire(progress: BookProgress): Boolean = name == progress.name && author == progress.author
}

/** The integrating port must bind this exact snapshot to the one existing durable
 * BookProgressLocalOwner.Lease; no second/global owner may be invented here. */
internal data class DefaultProgressConsumerSnapshot(
    val book: DefaultProgressBookIdentity,
    val position: BookProgress,
    val chapterCount: Int,
) {
    fun validWire(position: BookProgress): Boolean =
        book.matchesWire(position) && position.durChapterIndex >= 0 &&
            position.durChapterPos >= 0 && position.durChapterTime >= 0

    fun localChapterExists(position: BookProgress): Boolean =
        validWire(position) && chapterCount > 0 && position.durChapterIndex < chapterCount
}

internal enum class DefaultProgressConsumerMode {
    /** Foreground PLUS: remote ahead prompts only if a live host can present it. */
    PLUS_FOREGROUND,
    /** Explicit bidirectional sync menu; unlike automatic PLUS this action
     * does not require the Plus setting to be enabled. */
    FOREGROUND_SYNC,
    /** Exit/background PLUS: no prompt or autoapply to retired activity. */
    PLUS_BACKGROUND,
    /** Explicit menu pull: newer autoapplies only with exact local chapter proof,
     * older requires a separate one-shot user confirmation. */
    MANUAL_PULL,
    /** Ordinary initial read-only pull, no rollback dialog and no upload. */
    INITIAL_PULL,
    /** Explicit "cover cloud" command, bound at user action. */
    MANUAL_COVER,
    PERIODIC,
    EXIT_UPLOAD,
    READ_ALOUD_UPLOAD,
}
internal enum class DefaultProgressConsumerGate { CURRENT, REVOKED, STALE, OFFLINE, PROOF_MISSING, UNAVAILABLE }
internal enum class DefaultProgressConsumerIntent { AUTOMATIC_ADVANCE, USER_CONFIRMED_REPLACE }
internal enum class DefaultProgressLocalAdmission { APPLIED, STALE, REVOKED, INVALID, UNSUPPORTED, UNAVAILABLE }

/** Proposed consumer-side publication seam, not an implementation of Room or
 * 065. The adapter must bind each observation/ack to the captured remote
 * authority, the exact durable lease, and the final chapter/content proof.
 * Missing fence or incomplete proof MUST return UNSUPPORTED; do not fall
 * through to the old setProgress()/whole-row save. */
internal sealed interface DefaultProgressLocalPublication {
    data class Apply(
        val observation: DefaultProgressSession.Observation.Found,
        val intent: DefaultProgressConsumerIntent,
    ) : DefaultProgressLocalPublication
    data class Ack(
        val observation: DefaultProgressSession.Observation,
        val acknowledgment: DefaultProgressWrite.Ack,
    ) : DefaultProgressLocalPublication
}

/** Internal integration contract (intentionally not wired to app consumers).
 * All methods are scoped to the exact same original book/source/incarnation,
 * durable snapshot, DEFAULT authority and session. Gate may not recapture
 * the current global book. No UI mutation or raw transport write from this API.
 * checkComparison must validate meaningful comparable coordinates, not assume
 * same title/authors means the same edition. checkUploadPosition must prove
 * local content range, not use a guessed word count. publish is the ONLY
 * local atomic publication boundary; it must refuse if no trusted shared
 * authority/local CAS fence exists. No HTTP under that fence. */
internal interface DefaultProgressConsumerPort {
    val snapshot: DefaultProgressConsumerSnapshot
    suspend fun checkCurrent(): DefaultProgressConsumerGate
    suspend fun checkComparison(remote: BookProgress): DefaultProgressConsumerGate
    suspend fun checkUploadPosition(): DefaultProgressConsumerGate
    suspend fun read(): DefaultProgressSession.Observation
    suspend fun write(observation: DefaultProgressSession.Observation, progress: BookProgress): DefaultProgressWrite
    suspend fun publish(publication: DefaultProgressLocalPublication): DefaultProgressLocalAdmission
}

internal sealed interface DefaultProgressConsumerResult {
    data object Equal : DefaultProgressConsumerResult
    data object NoRemoteProgress : DefaultProgressConsumerResult
    data object LocalAhead : DefaultProgressConsumerResult
    data object ConfirmationUnavailable : DefaultProgressConsumerResult
    data class RemoteAhead(val progress: BookProgress) : DefaultProgressConsumerResult
    data class ConfirmationRequired(val grant: DefaultProgressConsumerCoordinator.Confirmation) : DefaultProgressConsumerResult
    /** Exact local durable publication only; not permission to update global UI
     * or resume a retired view. UI needs its own current-owner receipt check. */
    data object DownloadApplied : DefaultProgressConsumerResult
    data object UploadAcknowledgedAndRecorded : DefaultProgressConsumerResult
    data class GateRejected(val reason: DefaultProgressConsumerGate) : DefaultProgressConsumerResult
    data class RemoteFailure(val reason: DefaultProgressFailure) : DefaultProgressConsumerResult
    data object RemoteConflict : DefaultProgressConsumerResult
    data class LocalRejected(val reason: DefaultProgressLocalAdmission) : DefaultProgressConsumerResult
    /** Wire ACK may already have changed the remote object; no false local success
     * and no retry/rollback claim after stale/revoked/failed local publication. */
    data class RemoteAcknowledgedLocalHeld(val reason: DefaultProgressLocalAdmission) : DefaultProgressConsumerResult
    data object StaleOrConsumed : DefaultProgressConsumerResult
}

/** One operation per captured owner lease/session. A confirmation object is
 * opaque, single-use and retained only by the original coordinator. Never
 * changes a caller's global owner or read progress. */
internal class DefaultProgressConsumerCoordinator(
    private val port: DefaultProgressConsumerPort,
    private val mode: DefaultProgressConsumerMode,
) {
    class Confirmation internal constructor(
        val preview: BookProgress,
        val direction: Direction,
    ) {
        enum class Direction { CLOUD_AHEAD, CLOUD_BEHIND }
    }
    private data class Pending(
        val grant: Confirmation,
        val observation: DefaultProgressSession.Observation.Found,
    )
    private val mutex = Mutex()
    private val local = port.snapshot
    private var started = false
    private var pending: Pending? = null

    private suspend fun gate(): DefaultProgressConsumerGate {
        currentCoroutineContext().ensureActive()
        return try { port.checkCurrent().also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DefaultProgressConsumerGate.UNAVAILABLE }
    }
    private suspend fun comparison(remote: BookProgress): DefaultProgressConsumerGate =
        try { currentCoroutineContext().ensureActive(); port.checkComparison(remote).also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DefaultProgressConsumerGate.UNAVAILABLE }

    suspend fun start(canPresentConfirmation: Boolean = false): DefaultProgressConsumerResult = mutex.withLock {
        if (started) return@withLock DefaultProgressConsumerResult.StaleOrConsumed
        started = true
        if (local.book.bookUrl.isBlank() || !local.localChapterExists(local.position))
            return@withLock DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING)
        val before = gate()
        if (before != DefaultProgressConsumerGate.CURRENT)
            return@withLock DefaultProgressConsumerResult.GateRejected(before)
        val observed = try { currentCoroutineContext().ensureActive(); port.read().also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return@withLock DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.NETWORK) }
        val after = gate()
        if (after != DefaultProgressConsumerGate.CURRENT)
            return@withLock DefaultProgressConsumerResult.GateRejected(after)

        when (observed) {
            is DefaultProgressSession.Observation.Failure ->
                DefaultProgressConsumerResult.RemoteFailure(observed.reason)
            is DefaultProgressSession.Observation.Absent ->
                if (mode == DefaultProgressConsumerMode.MANUAL_PULL || mode == DefaultProgressConsumerMode.INITIAL_PULL) DefaultProgressConsumerResult.NoRemoteProgress
                else upload(observed)
            is DefaultProgressSession.Observation.Found -> {
                val remote = observed.progress
                if (!local.validWire(remote))
                    return@withLock DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.INVALID)
                // Explicit user-selected cover need not infer ordering from a
                // different source's legacy coordinates, but remains conditional.
                if (mode == DefaultProgressConsumerMode.MANUAL_COVER)
                    return@withLock upload(observed)
                val comparable = comparison(remote)
                if (comparable != DefaultProgressConsumerGate.CURRENT)
                    return@withLock DefaultProgressConsumerResult.GateRejected(comparable)
                val current = gate()
                if (current != DefaultProgressConsumerGate.CURRENT)
                    return@withLock DefaultProgressConsumerResult.GateRejected(current)
                val order = comparePosition(remote, local.position)
                when {
                    order == 0 -> DefaultProgressConsumerResult.Equal
                    (mode == DefaultProgressConsumerMode.MANUAL_PULL || mode == DefaultProgressConsumerMode.INITIAL_PULL) && order > 0 ->
                        download(observed, DefaultProgressConsumerIntent.AUTOMATIC_ADVANCE)
                    mode == DefaultProgressConsumerMode.MANUAL_PULL && order < 0 ->
                        if (canPresentConfirmation) ask(observed, Confirmation.Direction.CLOUD_BEHIND)
                        else DefaultProgressConsumerResult.ConfirmationUnavailable
                    mode == DefaultProgressConsumerMode.INITIAL_PULL && order < 0 -> DefaultProgressConsumerResult.LocalAhead
                    order < 0 -> upload(observed)
                    (mode == DefaultProgressConsumerMode.PLUS_FOREGROUND || mode == DefaultProgressConsumerMode.FOREGROUND_SYNC) && canPresentConfirmation ->
                        ask(observed, Confirmation.Direction.CLOUD_AHEAD)
                    else -> DefaultProgressConsumerResult.RemoteAhead(remote)
                }
            }
        }
    }

    private fun ask(observation: DefaultProgressSession.Observation.Found,
        direction: Confirmation.Direction): DefaultProgressConsumerResult {
        if (!local.localChapterExists(observation.progress))
            return DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING)
        val grant = Confirmation(observation.progress, direction)
        pending = Pending(grant, observation)
        return DefaultProgressConsumerResult.ConfirmationRequired(grant)
    }
    /** Dismissal serializes with confirmation; an already-started commit is
     * not retroactively recalled. Host destruction must revoke the real owner
     * synchronously, not wait for this suspending method. */
    suspend fun dismiss(grant: Confirmation) = mutex.withLock {
        if (pending?.grant === grant) pending = null
    }
    suspend fun confirm(grant: Confirmation): DefaultProgressConsumerResult = mutex.withLock {
        val old = pending
        if (old == null || old.grant !== grant) return@withLock DefaultProgressConsumerResult.StaleOrConsumed
        pending = null
        val current = gate()
        if (current != DefaultProgressConsumerGate.CURRENT)
            return@withLock DefaultProgressConsumerResult.GateRejected(current)
        val comparable = comparison(old.observation.progress)
        if (comparable != DefaultProgressConsumerGate.CURRENT)
            return@withLock DefaultProgressConsumerResult.GateRejected(comparable)
        // Do not recapture/read a different session at click time. The actual
        // shared publication adapter must authenticate this exact observation
        // and lease at commit. A missing fence is a visible local HOLD.
        download(old.observation, DefaultProgressConsumerIntent.USER_CONFIRMED_REPLACE)
    }

    private suspend fun download(observation: DefaultProgressSession.Observation.Found,
        intent: DefaultProgressConsumerIntent): DefaultProgressConsumerResult {
        if (!local.localChapterExists(observation.progress))
            return DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING)
        val current = gate()
        if (current != DefaultProgressConsumerGate.CURRENT)
            return DefaultProgressConsumerResult.GateRejected(current)
        val result = publish(DefaultProgressLocalPublication.Apply(observation, intent))
        return if (result == DefaultProgressLocalAdmission.APPLIED) DefaultProgressConsumerResult.DownloadApplied
            else DefaultProgressConsumerResult.LocalRejected(result)
    }

    private suspend fun upload(observation: DefaultProgressSession.Observation): DefaultProgressConsumerResult {
        val proof = try { currentCoroutineContext().ensureActive(); port.checkUploadPosition().also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DefaultProgressConsumerGate.UNAVAILABLE }
        if (proof != DefaultProgressConsumerGate.CURRENT)
            return DefaultProgressConsumerResult.GateRejected(proof)
        val before = gate()
        if (before != DefaultProgressConsumerGate.CURRENT)
            return DefaultProgressConsumerResult.GateRejected(before)
        val result = try { currentCoroutineContext().ensureActive(); port.write(observation, local.position).also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.NETWORK) }
        return when (result) {
            is DefaultProgressWrite.Failure -> DefaultProgressConsumerResult.RemoteFailure(result.reason)
            DefaultProgressWrite.Conflict -> DefaultProgressConsumerResult.RemoteConflict
            DefaultProgressWrite.Ack -> {
                val after = gate()
                if (after != DefaultProgressConsumerGate.CURRENT)
                    return DefaultProgressConsumerResult.RemoteAcknowledgedLocalHeld(
                        when(after) {
                            DefaultProgressConsumerGate.STALE -> DefaultProgressLocalAdmission.STALE
                            DefaultProgressConsumerGate.REVOKED, DefaultProgressConsumerGate.OFFLINE -> DefaultProgressLocalAdmission.REVOKED
                            DefaultProgressConsumerGate.PROOF_MISSING -> DefaultProgressLocalAdmission.UNSUPPORTED
                            else -> DefaultProgressLocalAdmission.UNAVAILABLE
                        })
                val admission = publish(DefaultProgressLocalPublication.Ack(observation, DefaultProgressWrite.Ack))
                if (admission == DefaultProgressLocalAdmission.APPLIED)
                    DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded
                else DefaultProgressConsumerResult.RemoteAcknowledgedLocalHeld(admission)
            }
        }
    }

    private suspend fun publish(publication: DefaultProgressLocalPublication): DefaultProgressLocalAdmission =
        try { currentCoroutineContext().ensureActive(); port.publish(publication).also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DefaultProgressLocalAdmission.UNAVAILABLE }
}

/** Legacy ordering used only after the port established coordinate comparability.
 * Compare chapter first, never subtract or compare positions across chapters. */
internal fun comparePosition(a: BookProgress, b: BookProgress): Int =
    a.durChapterIndex.compareTo(b.durChapterIndex).takeIf { it != 0 }
        ?: a.durChapterPos.compareTo(b.durChapterPos)
