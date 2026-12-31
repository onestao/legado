package io.legado.app.lib.cloud

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.data.entities.BookProgress
import io.legado.app.data.dao.BookProgressLocalOwner
import io.legado.app.utils.UrlUtil
import io.legado.app.utils.normalizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal sealed interface DefaultProgressCapture {
    data class Captured(val session: DefaultProgressSession) : DefaultProgressCapture
    data class Failure(val reason: DefaultProgressFailure) : DefaultProgressCapture
}

/** One logical operation on a captured owner and an exact legacy path.
 * Not connected to ordinary reader calls until the owner, conditional-capability
 * and local publication/CAS contracts have been integrated and verified. */
internal class DefaultProgressSession(
    private val path: String,
    private val name: String,
    private val author: String,
    private val transport: DefaultProgressTransport,
    private val guard: () -> Unit,
    /** Must be affirmative verified service support, not inferred from GET ETag. */
    private val conditionalWritesVerified: Boolean,
    /** Future typed capture must bind the original local owner lease. Existing
     * factory calls leave this null, so local publication remains unavailable. */
    private val publicationLease: BookProgressLocalOwner.Lease? = null,
) {
    internal sealed interface Observation {
        data class Found(val progress: BookProgress) : Observation
        class Absent internal constructor() : Observation
        data class Failure(val reason: DefaultProgressFailure) : Observation
    }
    /** Opaque session-local token. Only object identity registered by this
     * session is accepted; a caller-created token cannot authorize publication. */
    internal class PublicationProof internal constructor()

    internal sealed interface PublicationCandidate {
        val progress: BookProgress
        data class Read(override val progress: BookProgress) : PublicationCandidate
        data class UploadAck(override val progress: BookProgress) : PublicationCandidate
    }

    internal data class PublicationWrite(
        val result: DefaultProgressWrite,
        val proof: PublicationProof? = null,
        /** Known transport ACK is preserved even if local publication is revoked. */
        val publicationFailure: DefaultProgressFailure? = null,
    )

    internal enum class PublicationAdmission {
        APPLIED, STALE_OR_REPLAYED, REVOKED, FENCE_UNAVAILABLE, FENCE_REJECTED
    }

    private data class PublicationRecord(
        val proof: PublicationProof,
        val candidate: PublicationCandidate,
    )

    private val mutex = Mutex()
    private var latest: Pair<Observation, DefaultProgressVersion>? = null
    private var latestPublication: PublicationRecord? = null

    private fun publicationLeaseIsCurrent(): Boolean =
        publicationLease?.let {
            it.expected.name == name && it.expected.author == author && it.owner.isCurrent(it)
        } == true

    private fun mintPublication(candidate: PublicationCandidate): PublicationProof? =
        if (publicationLeaseIsCurrent()) PublicationProof().also {
            latestPublication = PublicationRecord(it, candidate)
        } else null

    private suspend fun verify() {
        currentCoroutineContext().ensureActive()
        guard()
    }
    private suspend fun reason(e: Exception): DefaultProgressFailure {
        if (e is CancellationException) throw e
        currentCoroutineContext().ensureActive()
        return if (e is DefaultProgressRevokedException) DefaultProgressFailure.REVOKED
        else DefaultProgressFailure.NETWORK
    }

    suspend fun read(): Observation = mutex.withLock {
        latest = null
        latestPublication = null
        if (!isDefaultProgressPath(path) ||
            path != "bookProgress/" + UrlUtil.replaceReservedChar("${name}_${author}".normalizeFileName()) + ".json")
            return@withLock Observation.Failure(DefaultProgressFailure.INVALID)
        try {
            verify()
            val result = transport.fetch(path)
            verify()
            when (result) {
                is DefaultProgressRead.Failure -> Observation.Failure(result.reason)
                DefaultProgressRead.Absent -> Observation.Absent().also {
                    latest = it to DefaultProgressVersion.Absent
                }
                is DefaultProgressRead.Found -> {
                    if (result.bytes.size.toLong() > DEFAULT_PROGRESS_MAX_BYTES)
                        return@withLock Observation.Failure(DefaultProgressFailure.TOO_LARGE)
                    if (!isStrongProgressETag(result.eTag))
                        return@withLock Observation.Failure(DefaultProgressFailure.UNSUPPORTED)
                    val progress = decodeProgress(result.bytes, name, author)
                        ?: return@withLock Observation.Failure(DefaultProgressFailure.INVALID)
                    verify()
                    Observation.Found(progress).also {
                        latest = it to DefaultProgressVersion.Match(result.eTag)
                        mintPublication(PublicationCandidate.Read(progress))
                    }
                }
            }
        } catch (e: Exception) {
            Observation.Failure(reason(e))
        }
    }

    /** Read proof is available only for the latest actual successful read.
     * This proves transport observation, not edition/coordinate applicability. */
    suspend fun readPublicationProof(observation: Observation): PublicationProof? = mutex.withLock {
        if (observation !is Observation.Found || latest?.first !== observation) return@withLock null
        val record = latestPublication ?: return@withLock null
        if (record.candidate !is PublicationCandidate.Read) return@withLock null
        try {
            verify()
            if (!publicationLeaseIsCurrent()) {
                latestPublication = null
                null
            } else record.proof
        } catch (e: Exception) {
            latest = null
            latestPublication = null
            reason(e)
            null
        }
    }

    /** Legacy wire-only API unchanged; no local ACK proof escapes from it. */
    suspend fun write(observation: Observation, bytes: ByteArray): DefaultProgressWrite = mutex.withLock {
        writeLocked(observation, bytes, issuePublication = false).result
    }

    /** Only the most recent successful observation from this exact session is
     * eligible. Consume it before dispatch; a lost acknowledgement is not a retry grant.
     * Only a verified transport ACK after the final guard mints a local proof. */
    suspend fun writeForPublication(observation: Observation, bytes: ByteArray): PublicationWrite = mutex.withLock {
        writeLocked(observation, bytes, issuePublication = true)
    }

    private suspend fun writeLocked(
        observation: Observation,
        bytes: ByteArray,
        issuePublication: Boolean,
    ): PublicationWrite {
        fun failure(reason: DefaultProgressFailure) = PublicationWrite(DefaultProgressWrite.Failure(reason))
        val prior = latest
        if (prior == null || prior.first !== observation) return failure(DefaultProgressFailure.INVALID)
        latest = null
        latestPublication = null
        if (!conditionalWritesVerified) return failure(DefaultProgressFailure.UNSUPPORTED)
        if (bytes.size.toLong() > DEFAULT_PROGRESS_MAX_BYTES) return failure(DefaultProgressFailure.TOO_LARGE)
        val payload = bytes.copyOf()
        val progress = decodeProgress(payload, name, author) ?: return failure(DefaultProgressFailure.INVALID)
        if (issuePublication && publicationLease == null) return failure(DefaultProgressFailure.UNSUPPORTED)
        if (issuePublication && !publicationLeaseIsCurrent()) return failure(DefaultProgressFailure.REVOKED)
        if (issuePublication) {
            val expected = requireNotNull(publicationLease).expected
            if (progress.name != expected.name || progress.author != expected.author ||
                progress.durChapterTitle != expected.durChapterTitle ||
                progress.durChapterIndex != expected.durChapterIndex ||
                progress.durChapterPos != expected.durChapterPos ||
                progress.durChapterTime != expected.durChapterTime)
                return failure(DefaultProgressFailure.INVALID)
        }
        val result = try {
            verify()
            if (issuePublication && !publicationLeaseIsCurrent()) return failure(DefaultProgressFailure.REVOKED)
            transport.conditionalWrite(path, payload, prior.second)
        } catch (e: Exception) {
            return failure(reason(e))
        }
        // The actual wire receipt, if affirmative, is a fact independent of local
        // publication authority. A late revoke cannot revoke the remote ACK.
        fun lateFailure(reason: DefaultProgressFailure): PublicationWrite =
            if (issuePublication && result == DefaultProgressWrite.Ack)
                PublicationWrite(result, publicationFailure = reason) else failure(reason)
        return try {
            verify()
            if (issuePublication && !publicationLeaseIsCurrent()) return lateFailure(DefaultProgressFailure.REVOKED)
            val proof = if (issuePublication && result == DefaultProgressWrite.Ack)
                mintPublication(PublicationCandidate.UploadAck(progress)) else null
            if (issuePublication && result == DefaultProgressWrite.Ack && proof == null)
                return lateFailure(DefaultProgressFailure.REVOKED)
            PublicationWrite(result, proof)
        } catch (e: Exception) {
            lateFailure(reason(e))
        }
    }

    /** Consume the exact latest proof before any local publication. There is no
     * fallback, retry, or proof escape. The non-suspending trusted fence MUST
     * acquire the actual configuration writer lock and local owner/Room CAS
     * in the agreed lock order, call requireCurrent inside that linearization
     * and hold authority through the exact local commit. No HTTP/await or
     * owner/transaction inversion. A guard alone is not an atomic fence. If
     * the caller cannot establish that real contract it MUST pass null.
     *
     * No post-commit guard: revocation after a correctly fenced commit does not
     * undo it. The callback returns true only for an affirmative durable local
     * receipt; a thrown/ambiguous callback never reports APPLIED.
     */
    suspend fun publish(
        proof: PublicationProof,
        lease: BookProgressLocalOwner.Lease,
        fence: ((PublicationCandidate, requireCurrent: () -> Unit) -> Boolean)?,
    ): PublicationAdmission = mutex.withLock {
        val record = latestPublication
        if (record == null || record.proof !== proof || lease !== publicationLease)
            return@withLock PublicationAdmission.STALE_OR_REPLAYED
        latestPublication = null
        latest = null
        if (fence == null) return@withLock PublicationAdmission.FENCE_UNAVAILABLE
        if (!publicationLeaseIsCurrent()) return@withLock PublicationAdmission.REVOKED
        val job = currentCoroutineContext()[Job]
        job?.ensureActive()
        val fenceThread = Thread.currentThread()
        var active = true
        var verified = false
        var violated = false
        try {
            val applied = fence(record.candidate) {
                if (Thread.currentThread() !== fenceThread) {
                    throw IllegalStateException("Progress fence guard cannot escape its synchronous worker")
                }
                if (!active || verified || violated) {
                    violated = true
                    throw IllegalStateException("Progress fence guard used outside its one-shot admission")
                }
                job?.ensureActive()
                guard()
                if (!publicationLeaseIsCurrent()) throw DefaultProgressRevokedException()
                verified = true
            }
            if (applied && verified && !violated) PublicationAdmission.APPLIED
            else PublicationAdmission.FENCE_REJECTED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DefaultProgressRevokedException) {
            PublicationAdmission.REVOKED
        } catch (_: Exception) {
            PublicationAdmission.FENCE_REJECTED
        } finally {
            active = false
        }
    }

}

/** Parse the actual legacy BookProgress wire shape strictly. Do not let Gson
 * defaults turn missing numbers or wrong identities into valid progress.
 * No duplicate keys; unknown fields may be skipped for forward compatibility. */
internal fun decodeProgress(bytes: ByteArray, name: String, author: String): BookProgress? {
    if (bytes.isEmpty() || bytes.size.toLong() > DEFAULT_PROGRESS_MAX_BYTES) return null
    return try {
        val json = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        JsonReader(StringReader(json)).use { r ->
            r.strictness = Strictness.STRICT
            val seen = HashSet<String>()
            var actualName: String? = null
            var actualAuthor: String? = null
            var chapter: Int? = null
            var pos: Int? = null
            var time: Long? = null
            var title: String? = null
            fun text(): String {
                require(r.peek() == JsonToken.STRING)
                return r.nextString()
            }
            fun integer(): Long {
                require(r.peek() == JsonToken.NUMBER)
                val raw = r.nextString()
                require(raw.matches(Regex("0|[1-9][0-9]*")))
                return raw.toLong()
            }
            fun int(): Int = integer().also { require(it <= Int.MAX_VALUE) }.toInt()
            r.beginObject()
            while (r.hasNext()) {
                val key = r.nextName()
                require(seen.add(key))
                when (key) {
                    "name" -> actualName = text()
                    "author" -> actualAuthor = text()
                    "durChapterIndex" -> chapter = int()
                    "durChapterPos" -> pos = int()
                    "durChapterTime" -> time = integer()
                    "durChapterTitle" -> if (r.peek() == JsonToken.NULL) r.nextNull() else title = text()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            require(r.peek() == JsonToken.END_DOCUMENT && actualName == name && actualAuthor == author)
            BookProgress(name, author, requireNotNull(chapter), requireNotNull(pos), requireNotNull(time), title)
        }
    } catch (_: Exception) { null }
}
