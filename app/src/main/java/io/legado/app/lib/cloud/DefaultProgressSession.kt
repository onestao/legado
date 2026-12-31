package io.legado.app.lib.cloud

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.data.entities.BookProgress
import io.legado.app.utils.UrlUtil
import io.legado.app.utils.normalizeFileName
import kotlinx.coroutines.CancellationException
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
    private val conditionalWritesVerified: Boolean
) {
    internal sealed interface Observation {
        data class Found(val progress: BookProgress) : Observation
        class Absent internal constructor() : Observation
        data class Failure(val reason: DefaultProgressFailure) : Observation
    }
    private val mutex = Mutex()
    private var latest: Pair<Observation, DefaultProgressVersion>? = null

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
                    Observation.Found(progress).also { latest = it to DefaultProgressVersion.Match(result.eTag) }
                }
            }
        } catch (e: Exception) {
            Observation.Failure(reason(e))
        }
    }

    /** Only the most recent successful observation from this exact session is
     * eligible. Consume it before dispatch; a lost acknowledgement is not a retry grant. */
    suspend fun write(observation: Observation, bytes: ByteArray): DefaultProgressWrite = mutex.withLock {
        val prior = latest
        if (prior == null || prior.first !== observation)
            return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID)
        latest = null
        if (!conditionalWritesVerified)
            return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
        if (bytes.size.toLong() > DEFAULT_PROGRESS_MAX_BYTES)
            return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.TOO_LARGE)
        val payload = bytes.copyOf()
        if (decodeProgress(payload, name, author) == null)
            return@withLock DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID)
        try {
            verify()
            val result = transport.conditionalWrite(path, payload, prior.second)
            verify()
            result
        } catch (e: Exception) {
            DefaultProgressWrite.Failure(reason(e))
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
