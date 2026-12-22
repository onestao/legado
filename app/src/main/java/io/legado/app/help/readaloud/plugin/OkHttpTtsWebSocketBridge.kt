package io.legado.app.help.readaloud.plugin

import io.legado.app.help.http.mediaHttpClient
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsWebSocketBridge
import io.legado.tts.plugin.api.TtsWebSocketListener
import io.legado.tts.plugin.api.TtsWebSocketRequest
import io.legado.tts.plugin.api.TtsWebSocketSession
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

class OkHttpTtsWebSocketBridge : TtsWebSocketBridge {

    override fun connect(
        request: TtsWebSocketRequest,
        listener: TtsWebSocketListener,
        cancellation: TtsCancellationSignal?
    ): TtsWebSocketSession {
        cancellation?.throwIfCancelled()
        val okRequest = try {
            Request.Builder().url(request.url).apply {
                request.headers.forEach { (k, v) -> addHeader(k, v) }
            }.build()
        } catch (e: IllegalArgumentException) {
            throw TtsPluginException(e.message ?: "Invalid WebSocket request", e, retryable = false)
        }

        val clientBuilder = mediaHttpClient.newBuilder()
            .connectTimeout(request.connectTimeoutMs.coerceIn(1_000, 120_000).toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(request.readTimeoutMs.coerceIn(1_000, 300_000).toLong(), TimeUnit.MILLISECONDS)
        if (request.pingIntervalMs > 0) {
            clientBuilder.pingInterval(
                request.pingIntervalMs.coerceIn(1_000, 120_000).toLong(),
                TimeUnit.MILLISECONDS
            )
        }
        val client = clientBuilder.build()

        lateinit var session: OkHttpWebSocketSession
        val okListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                listener.onOpen(session)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                listener.onTextMessage(session, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                listener.onBinaryMessage(session, bytes.toByteArray())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosing(session, code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosed(session, code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val bodyPreview = runCatching { response?.body?.string()?.take(MAX_ERROR_BODY_CHARS) }.getOrNull()
                listener.onFailure(session, t, response?.code, bodyPreview)
            }
        }

        val ws = client.newWebSocket(okRequest, okListener)
        session = OkHttpWebSocketSession(ws)
        cancellation?.setOnCancelListener { ws.cancel() }
        return session
    }

    private class OkHttpWebSocketSession(
        private val ws: WebSocket
    ) : TtsWebSocketSession {
        override fun sendText(text: String): Boolean = ws.send(text)

        override fun sendBinary(bytes: ByteArray): Boolean = ws.send(bytes.toByteString(0, bytes.size))

        override fun close(code: Int, reason: String): Boolean = ws.close(code, reason)

        override fun cancel() {
            ws.cancel()
        }
    }

    companion object {
        private const val MAX_ERROR_BODY_CHARS = 2_048
    }
}
