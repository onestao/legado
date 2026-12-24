package io.legado.tts.plugin.api

/**
 * Host-provided WebSocket bridge so plugins can reuse Legado's OkHttp stack for
 * streaming online TTS protocols without bundling network libraries.
 */
data class TtsWebSocketRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
    val pingIntervalMs: Int = 0
)

interface TtsWebSocketSession {
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int = 1000, reason: String = ""): Boolean
    fun cancel()
}

interface TtsWebSocketListener {
    fun onOpen(session: TtsWebSocketSession)
    fun onTextMessage(session: TtsWebSocketSession, text: String) = Unit
    fun onBinaryMessage(session: TtsWebSocketSession, bytes: ByteArray) = Unit
    fun onClosing(session: TtsWebSocketSession, code: Int, reason: String) = Unit
    fun onClosed(session: TtsWebSocketSession, code: Int, reason: String) = Unit
    fun onFailure(
        session: TtsWebSocketSession,
        error: Throwable,
        responseCode: Int? = null,
        responseBody: String? = null
    )
}

interface TtsWebSocketBridge {
    fun connect(
        request: TtsWebSocketRequest,
        listener: TtsWebSocketListener,
        cancellation: TtsCancellationSignal? = null
    ): TtsWebSocketSession
}
