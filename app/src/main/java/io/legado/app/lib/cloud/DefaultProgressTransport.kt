package io.legado.app.lib.cloud

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val DEFAULT_PROGRESS_MAX_BYTES = 256L * 1024
internal enum class DefaultProgressFailure { REVOKED, INVALID, AUTHORIZATION, NETWORK, UNSUPPORTED, HTTP, TOO_LARGE }
internal class DefaultProgressRevokedException : IllegalStateException("Progress authority revoked")

internal sealed interface DefaultProgressRead {
    data class Found(val bytes: ByteArray, val eTag: String) : DefaultProgressRead
    data object Absent : DefaultProgressRead
    data class Failure(val reason: DefaultProgressFailure) : DefaultProgressRead
}
internal sealed interface DefaultProgressVersion {
    data class Match(val eTag: String) : DefaultProgressVersion
    data object Absent : DefaultProgressVersion
}
internal sealed interface DefaultProgressWrite {
    data object Ack : DefaultProgressWrite
    data object Conflict : DefaultProgressWrite
    data class Failure(val reason: DefaultProgressFailure) : DefaultProgressWrite
}
/** Already captured physical/default route. No ordinary fallback or re-resolution. */
internal interface DefaultProgressTransport {
    suspend fun fetch(path: String): DefaultProgressRead
    suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite
}

/** Legacy progress key is one URL-escaped filename. Never allow another scope or
 * file/collection traversal. A literal percent from the old codec is %25. */
internal fun isDefaultProgressPath(path: String): Boolean {
    if (!path.startsWith("bookProgress/")) return false
    val name = path.removePrefix("bookProgress/")
    if (name.length <= 5 || !name.endsWith(".json") || name.length > 4096) return false
    var i = 0
    while (i < name.length) {
        val c = name[i++]
        if (c <= ' ' || c == '\u007f' || c in "/\\?#") return false
        if (c == '%') {
            if (i + 1 >= name.length) return false
            val hex = name.substring(i, i + 2)
            if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return false
            val decoded = hex.toInt(16)
            if (decoded < 32 || decoded == 127 || decoded == 47 || decoded == 92) return false
            i += 2
        }
    }
    return true
}

/** Strong quoted validator only; refuse wildcard, weak, combined or malformed values. */
internal fun isStrongProgressETag(value: String): Boolean =
    value.length in 3..1024 && value.first() == '"' && value.last() == '"' &&
        value.substring(1, value.lastIndex).all { it == '!' || it in '#'..'~' }

internal fun unsupportedDefaultProgressTransport(): DefaultProgressTransport = object : DefaultProgressTransport {
    override suspend fun fetch(path: String): DefaultProgressRead {
        currentCoroutineContext().ensureActive()
        return DefaultProgressRead.Failure(DefaultProgressFailure.UNSUPPORTED)
    }
    override suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite {
        currentCoroutineContext().ensureActive()
        return DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
    }
}
