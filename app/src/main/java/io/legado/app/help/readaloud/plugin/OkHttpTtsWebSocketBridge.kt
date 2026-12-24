package io.legado.app.help.readaloud.plugin

import io.legado.app.help.http.mediaHttpClient
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsWebSocketBridge
import io.legado.tts.plugin.api.TtsWebSocketListener
import io.legado.tts.plugin.api.TtsWebSocketRequest
import io.legado.tts.plugin.api.TtsWebSocketSession
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

class OkHttpTtsWebSocketBridge internal constructor(
    private val baseClient: () -> OkHttpClient,
    private val openWebSocket: (OkHttpClient, Request, WebSocketListener) -> WebSocket =
        { client, request, listener -> client.newWebSocket(request, listener) }
) : TtsWebSocketBridge {

    constructor() : this({ mediaHttpClient })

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

        val client = buildWebSocketClient(baseClient(), request)

        // A dispatcher can deliver onOpen/onFailure before newWebSocket returns.
        // Create one session first and bind the callback's socket before dispatching
        // to the plugin, so immediate sends/cancellation never see an uninitialised session.
        val session = OkHttpWebSocketSession()
        cancellation?.setOnCancelListener { session.cancel() }
        cancellation?.throwIfCancelled()

        val okListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                session.bind(webSocket)
                listener.onOpen(session)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                session.bind(webSocket)
                listener.onTextMessage(session, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                session.bind(webSocket)
                listener.onBinaryMessage(session, bytes.toByteArray())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                session.bind(webSocket)
                listener.onClosing(session, code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                session.bind(webSocket)
                listener.onClosed(session, code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                session.bind(webSocket)
                // Read at most one available chunk, up to the byte cap, before
                // decoding. Do not wait for a slow/chunked body to reach the cap or
                // consume the original source; OkHttp owns the failure response.
                val bodyPreview = runCatching {
                    response?.body?.let { body ->
                        val buffer = Buffer()
                        body.source().peek().read(buffer, MAX_ERROR_BODY_BYTES)
                        buffer.readByteArray().toResponseBody(body.contentType()).use {
                            it.string().take(MAX_ERROR_BODY_CHARS)
                        }
                    }
                }.getOrNull()
                listener.onFailure(session, t, response?.code, bodyPreview)
            }
        }

        session.bind(openWebSocket(client, okRequest, okListener))
        return session
    }

    private class OkHttpWebSocketSession : TtsWebSocketSession {
        private val lock = Any()
        @Volatile private var socket: WebSocket? = null
        @Volatile private var cancelled = false

        fun bind(webSocket: WebSocket) {
            val cancelOnBind = synchronized(lock) {
                if (socket != null) return
                socket = webSocket
                cancelled
            }
            // Never invoke socket operations or plugin callbacks while holding the lock.
            if (cancelOnBind) webSocket.cancel()
        }

        override fun sendText(text: String): Boolean =
            !cancelled && socket?.send(text) == true

        override fun sendBinary(bytes: ByteArray): Boolean =
            !cancelled && socket?.send(bytes.toByteString(0, bytes.size)) == true

        override fun close(code: Int, reason: String): Boolean =
            !cancelled && socket?.close(code, reason) == true

        override fun cancel() {
            val toCancel = synchronized(lock) {
                if (cancelled) return
                cancelled = true
                socket
            }
            toCancel?.cancel()
        }
    }

    companion object {
        private const val MAX_ERROR_BODY_CHARS = 2_048
        private const val MAX_ERROR_BODY_BYTES = 8_192L

        internal fun buildWebSocketClient(base: OkHttpClient, request: TtsWebSocketRequest): OkHttpClient =
            base.newBuilder()
                .apply {
                    // HTTP interceptors can corrupt the 101 socket handoff. Keep the
                    // inherited MEDIA DNS, TLS configuration, proxy, dispatcher and pool.
                    interceptors().clear()
                    networkInterceptors().clear()
                }
                .protocols(listOf(Protocol.HTTP_1_1))
                .callTimeout(0L, TimeUnit.MILLISECONDS)
                .connectTimeout(request.connectTimeoutMs.coerceIn(1_000, 120_000).toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(request.readTimeoutMs.coerceIn(1_000, 300_000).toLong(), TimeUnit.MILLISECONDS)
                .pingInterval(
                    if (request.pingIntervalMs > 0) request.pingIntervalMs.coerceIn(1_000, 120_000).toLong() else 0L,
                    TimeUnit.MILLISECONDS
                )
                .build()
    }
}
