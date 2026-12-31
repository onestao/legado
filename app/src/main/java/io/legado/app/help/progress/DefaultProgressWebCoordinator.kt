package io.legado.app.help.progress

import io.legado.app.data.entities.BookProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Proposed versioned server admission shape. This is not a change to the
 * existing HTTP/ReaderProvider/relay protocol or a trusted token by itself. */
internal sealed interface DefaultProgressWebCommand {
    data class Legacy(val progress: BookProgress) : DefaultProgressWebCommand
    data class Exact(
        val book: DefaultProgressBookIdentity,
        val chapterUrl: String,
        val progress: BookProgress,
        /** Opaque server-issued proof tying edition/owner/revision and actual
         * local coordinate mapping to the authenticated request. */
        val proofToken: String,
    ) : DefaultProgressWebCommand {
        override fun toString() = "DefaultProgressWebCommand.Exact"
    }
}

/** Opaque receipt type implemented by the real local CAS adapter. */
internal interface DefaultProgressWebCommitReceipt
internal sealed interface DefaultProgressWebLocalCommit {
    /** Receipt is issued only by the final exact local CAS adapter; the remote
     * step must use this commit's fresh captured snapshot, not global latest. */
    data class Applied(val receipt: DefaultProgressWebCommitReceipt) : DefaultProgressWebLocalCommit
    data class Rejected(val reason: DefaultProgressLocalAdmission) : DefaultProgressWebLocalCommit
}
internal sealed interface DefaultProgressWebCloudResult {
    data object NotRequested : DefaultProgressWebCloudResult
    data class Attempted(val result: DefaultProgressConsumerResult) : DefaultProgressWebCloudResult
    data object Unavailable : DefaultProgressWebCloudResult
}
internal sealed interface DefaultProgressWebResult {
    data object LegacyProofRequired : DefaultProgressWebResult
    data object Invalid : DefaultProgressWebResult
    data class LocalRejected(val reason: DefaultProgressLocalAdmission) : DefaultProgressWebResult
    /** Local save and cloud outcome are separately observable. */
    data class LocalSaved(val cloud: DefaultProgressWebCloudResult) : DefaultProgressWebResult
}

/** Only the real authenticated adapter may resolve the opaque proof and commit;
 * no equality/name matching or "token present" is authentication. If actual
 * web↔native coordinate proof is unavailable, reject. Full saveBook editing
 * is a separate existing feature, deliberately not reimplemented here. */
internal interface DefaultProgressWebPort {
    suspend fun verifyAndCommit(command: DefaultProgressWebCommand.Exact): DefaultProgressWebLocalCommit
    suspend fun syncCommitted(receipt: DefaultProgressWebLocalCommit.Applied): DefaultProgressWebCloudResult
}
internal class DefaultProgressWebCoordinator(private val port: DefaultProgressWebPort) {
    suspend fun save(command: DefaultProgressWebCommand): DefaultProgressWebResult {
        currentCoroutineContext().ensureActive()
        if (command is DefaultProgressWebCommand.Legacy) return DefaultProgressWebResult.LegacyProofRequired
        command as DefaultProgressWebCommand.Exact
        if (command.book.bookUrl.isBlank() || command.chapterUrl.isBlank() || command.proofToken.isBlank() ||
            !command.book.matchesWire(command.progress) || command.progress.durChapterIndex < 0 ||
            command.progress.durChapterPos < 0 || command.progress.durChapterTime < 0)
            return DefaultProgressWebResult.Invalid
        val local = try { currentCoroutineContext().ensureActive(); port.verifyAndCommit(command).also { currentCoroutineContext().ensureActive() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return DefaultProgressWebResult.LocalRejected(DefaultProgressLocalAdmission.UNAVAILABLE) }
        return when (local) {
            is DefaultProgressWebLocalCommit.Rejected -> DefaultProgressWebResult.LocalRejected(local.reason)
            is DefaultProgressWebLocalCommit.Applied -> {
                val cloud = try { currentCoroutineContext().ensureActive(); port.syncCommitted(local).also { currentCoroutineContext().ensureActive() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DefaultProgressWebCloudResult.Unavailable }
                DefaultProgressWebResult.LocalSaved(cloud)
            }
        }
    }
}
