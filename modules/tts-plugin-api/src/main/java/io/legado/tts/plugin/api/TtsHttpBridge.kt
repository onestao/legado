package io.legado.tts.plugin.api

/**
 * Host-provided HTTP bridge so plugins reuse Legado's networking stack without bundling OkHttp.
 */
data class TtsHttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val contentType: String? = null,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsHttpRequest) return false
        return url == other.url &&
            method == other.method &&
            headers == other.headers &&
            (body contentEquals other.body) &&
            contentType == other.contentType &&
            connectTimeoutMs == other.connectTimeoutMs &&
            readTimeoutMs == other.readTimeoutMs
    }

    override fun hashCode(): Int {
        var result = url.hashCode()
        result = 31 * result + method.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (body?.contentHashCode() ?: 0)
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + connectTimeoutMs
        result = 31 * result + readTimeoutMs
        return result
    }
}

data class TtsHttpResponse(
    val code: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
    val contentType: String?
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsHttpResponse) return false
        return code == other.code &&
            headers == other.headers &&
            body.contentEquals(other.body) &&
            contentType == other.contentType
    }

    override fun hashCode(): Int {
        var result = code
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        return result
    }
}

data class TtsHttpOptions(
    val followRedirects: Boolean = true,
    val maxResponseBytes: Int = 16 * 1024 * 1024
)

data class TtsHttpMultiResponse(
    val code: Int,
    val headers: Map<String, List<String>>,
    val body: ByteArray,
    val contentType: String?
) {
    fun headerValues(name: String): List<String> {
        return headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            .orEmpty()
    }

    fun firstHeader(name: String): String? {
        return headerValues(name).firstOrNull()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsHttpMultiResponse) return false
        return code == other.code &&
            headers == other.headers &&
            body.contentEquals(other.body) &&
            contentType == other.contentType
    }

    override fun hashCode(): Int {
        var result = code
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        return result
    }
}

interface TtsHttpBridge {
    fun execute(
        request: TtsHttpRequest,
        cancellation: TtsCancellationSignal? = null
    ): TtsHttpResponse

    fun executeDetailed(
        request: TtsHttpRequest,
        options: TtsHttpOptions = TtsHttpOptions(),
        cancellation: TtsCancellationSignal? = null
    ): TtsHttpMultiResponse {
        val legacy = execute(request, cancellation)
        return TtsHttpMultiResponse(
            code = legacy.code,
            headers = legacy.headers.mapValues { listOf(it.value) },
            body = legacy.body,
            contentType = legacy.contentType
        )
    }
}
