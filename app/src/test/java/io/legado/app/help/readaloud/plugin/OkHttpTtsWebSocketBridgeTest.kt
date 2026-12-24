package io.legado.app.help.readaloud.plugin

import io.legado.app.help.http.isWebSocketUpgradeRequest
import io.legado.app.help.http.withDefaultHttpHeaders
import io.legado.app.lib.cronet.CronetCoroutineInterceptor
import io.legado.app.lib.cronet.CronetInterceptor
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsWebSocketListener
import io.legado.tts.plugin.api.TtsWebSocketRequest
import io.legado.tts.plugin.api.TtsWebSocketSession
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ByteString
import okio.Source
import okio.Timeout
import okio.buffer
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class OkHttpTtsWebSocketBridgeTest {

    @Test fun buildWebSocketClientStripsInterceptorsAndPreservesDnsAndTransport() {
        val customDns = Dns { listOf(InetAddress.getLoopbackAddress()) }
        val dummy = Interceptor { chain -> chain.proceed(chain.request()) }
        val base = OkHttpClient.Builder()
            .dns(customDns)
            .proxy(Proxy.NO_PROXY)
            .callTimeout(60, TimeUnit.SECONDS)
            .pingInterval(60, TimeUnit.SECONDS)
            .addInterceptor(dummy)
            .addNetworkInterceptor(dummy)
            .build()
        val wsClient = OkHttpTtsWebSocketBridge.buildWebSocketClient(
            base,
            TtsWebSocketRequest("ws://127.0.0.1/tts",
                connectTimeoutMs = 12_000, readTimeoutMs = 45_000, pingIntervalMs = 20_000)
        )
        assertTrue(wsClient.interceptors.isEmpty())
        assertTrue(wsClient.networkInterceptors.isEmpty())
        assertEquals(listOf(Protocol.HTTP_1_1), wsClient.protocols)
        assertEquals(0, wsClient.callTimeoutMillis)
        assertEquals(12_000, wsClient.connectTimeoutMillis)
        assertEquals(45_000, wsClient.readTimeoutMillis)
        assertEquals(20_000, wsClient.pingIntervalMillis)
        assertSame(customDns, wsClient.dns)
        assertSame(base.dispatcher, wsClient.dispatcher)
        assertSame(base.connectionPool, wsClient.connectionPool)
        assertSame(base.proxy, wsClient.proxy)
        assertSame(base.proxySelector, wsClient.proxySelector)
        assertSame(base.proxyAuthenticator, wsClient.proxyAuthenticator)
        assertSame(base.sslSocketFactory, wsClient.sslSocketFactory)
        assertSame(base.hostnameVerifier, wsClient.hostnameVerifier)
        assertSame(base.certificatePinner, wsClient.certificatePinner)
        assertEquals(base.connectionSpecs, wsClient.connectionSpecs)
        assertEquals(base.writeTimeoutMillis, wsClient.writeTimeoutMillis)
        // The shared HTTP client is not mutated.
        assertEquals(listOf(dummy), base.interceptors)
        assertEquals(listOf(dummy), base.networkInterceptors)
        assertEquals(60_000, base.callTimeoutMillis)

        val low = OkHttpTtsWebSocketBridge.buildWebSocketClient(
            base, TtsWebSocketRequest("ws://127.0.0.1/tts",
                connectTimeoutMs = -1, readTimeoutMs = 0, pingIntervalMs = 0)
        )
        assertEquals(1_000, low.connectTimeoutMillis)
        assertEquals(1_000, low.readTimeoutMillis)
        assertEquals(0, low.pingIntervalMillis)
        val high = OkHttpTtsWebSocketBridge.buildWebSocketClient(
            base, TtsWebSocketRequest("ws://127.0.0.1/tts",
                connectTimeoutMs = Int.MAX_VALUE, readTimeoutMs = Int.MAX_VALUE, pingIntervalMs = Int.MAX_VALUE)
        )
        assertEquals(120_000, high.connectTimeoutMillis)
        assertEquals(300_000, high.readTimeoutMillis)
        assertEquals(120_000, high.pingIntervalMillis)
        val negativePing = OkHttpTtsWebSocketBridge.buildWebSocketClient(
            base, TtsWebSocketRequest("ws://127.0.0.1/tts", pingIntervalMs = -1)
        )
        assertEquals(0, negativePing.pingIntervalMillis)
    }

    /** MockWebServer has a real upgraded socket; both text and binary frames go over it. */
    @Test fun hostBridgeUpgrades101AndEchoesTextAndBinaryWithInheritedBadInterceptor() {
        val base = badBase()
        MockWebServer().use { server ->
            val peer = echoPeer()
            server.enqueue(MockResponse().withWebSocketUpgrade(peer))
            server.start()
            val opened = CountDownLatch(1)
            val textReceived = CountDownLatch(1)
            val binary = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val sessionRef = AtomicReference<TtsWebSocketSession>()
            val failure = AtomicReference<Throwable>()
            val textValue = AtomicReference<String>()
            val binaryValue = AtomicReference<ByteArray>()
            val closeCode = AtomicReference<Int>()
            val outbound = byteArrayOf(0, 1, 127, -1)
            val session = OkHttpTtsWebSocketBridge(baseClient = { base }).connect(
                TtsWebSocketRequest(server.url("/tts").toString(),
                    headers = mapOf("X-Plugin-Test" to "passthrough")),
                object : TtsWebSocketListener {
                    override fun onOpen(session: TtsWebSocketSession) {
                        sessionRef.set(session)
                        if (!session.sendText("hello") || !session.sendBinary(outbound)) {
                            failure.set(AssertionError("Initial sends from onOpen failed"))
                        }
                        opened.countDown()
                    }
                    override fun onTextMessage(session: TtsWebSocketSession, text: String) {
                        textValue.set(text); textReceived.countDown()
                    }
                    override fun onBinaryMessage(session: TtsWebSocketSession, bytes: ByteArray) {
                        binaryValue.set(bytes); binary.countDown()
                    }
                    override fun onClosed(session: TtsWebSocketSession, code: Int, reason: String) {
                        closeCode.set(code); closed.countDown()
                    }
                    override fun onFailure(session: TtsWebSocketSession, error: Throwable,
                        responseCode: Int?, responseBody: String?) {
                        failure.set(error); opened.countDown(); textReceived.countDown(); binary.countDown(); closed.countDown()
                    }
                }, null
            )
            try {
                await(opened, "101 open")
                assertNull(failure.get())
                assertSame(session, sessionRef.get())
                await(textReceived, "echo text")
                await(binary, "echo binary")
                assertEquals("hello", textValue.get())
                assertArrayEquals(outbound, binaryValue.get())
                val handshake = requireNotNull(server.takeRequest(8, TimeUnit.SECONDS))
                assertEquals(listOf("Upgrade"), handshake.headers.values("Connection"))
                assertEquals("websocket", handshake.getHeader("Upgrade"))
                assertNull(handshake.getHeader("Keep-Alive"))
                assertEquals("passthrough", handshake.getHeader("X-Plugin-Test"))
                assertTrue(session.close(1000, "done"))
                await(closed, "close handshake")
                assertEquals(1000, closeCode.get())
                assertNull(failure.get())
            } finally {
                session.cancel()
                dispose(base)
            }
        }
    }

    /** A permissive peer can accept both Connection headers; send a valid 101 manually
     * because MockWebServer's withWebSocketUpgrade requires the last value to be Upgrade. */
    @Test fun unfilteredBadClientReproducesSocketMissingOnValid101() {
        val base = badBase()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val key = requireNotNull(request.getHeader("Sec-WebSocket-Key"))
                    val accept = (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                        .encodeUtf8().sha1().base64()
                    return MockResponse().setResponseCode(101)
                        .setHeader("Connection", "Upgrade")
                        .setHeader("Upgrade", "websocket")
                        .setHeader("Sec-WebSocket-Accept", accept)
                }
            }
            server.start()
            val failed = CountDownLatch(1)
            val error = AtomicReference<Throwable>()
            val code = AtomicReference<Int>()
            val ws = base.newWebSocket(Request.Builder().url(server.url("/tts")).build(),
                object : WebSocketListener() {
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        error.set(t); code.set(response?.code); failed.countDown()
                    }
                })
            try {
                await(failed, "unfiltered 101 failure")
                val handshake = requireNotNull(server.takeRequest(8, TimeUnit.SECONDS))
                assertEquals(listOf("Upgrade", "Keep-Alive"), handshake.headers.values("Connection"))
                assertEquals(101, code.get())
                assertTrue(error.get() is ProtocolException)
                assertEquals("Web Socket socket missing: bad interceptor?", error.get().message)
            } finally {
                ws.cancel()
                dispose(base)
            }
        }
    }

    @Test fun defaultHeadersPreserveUpgradeAndOrdinaryHttpBehavior() {
        val upgrade = Request.Builder().url("http://127.0.0.1/tts")
            .header("Upgrade", "WebSocket")
            .header("Connection", "Upgrade")
            .build()
        val withUpgradeHeaders = withDefaultHttpHeaders(upgrade) { "test-agent" }
        assertTrue(upgrade.isWebSocketUpgradeRequest())
        assertEquals(listOf("Upgrade"), withUpgradeHeaders.headers("Connection"))
        assertNull(withUpgradeHeaders.header("Keep-Alive"))
        assertEquals("test-agent", withUpgradeHeaders.header("User-Agent"))

        val keyOnly = Request.Builder().url("http://127.0.0.1/tts")
            .header("Sec-WebSocket-Key", "test-key").build()
        assertTrue(keyOnly.isWebSocketUpgradeRequest())
        assertNull(withDefaultHttpHeaders(keyOnly) { "test-agent" }.header("Connection"))
        assertTrue(upgrade.newBuilder().header("Upgrade", "h2c, websocket").build().isWebSocketUpgradeRequest())

        val ordinary = Request.Builder().url("http://127.0.0.1/tts").build()
        assertFalse(ordinary.isWebSocketUpgradeRequest())
        val ordinaryHeaders = withDefaultHttpHeaders(ordinary) { "test-agent" }
        assertEquals("300", ordinaryHeaders.header("Keep-Alive"))
        assertEquals("Keep-Alive", ordinaryHeaders.header("Connection"))
        assertEquals("no-cache", ordinaryHeaders.header("Cache-Control"))
        assertEquals("test-agent", ordinaryHeaders.header("User-Agent"))
        val explicit = ordinary.newBuilder().header("User-Agent", "existing").build()
        assertEquals("existing", withDefaultHttpHeaders(explicit) { error("must not fetch UA") }.header("User-Agent"))
        val removed = ordinary.newBuilder().header("User-Agent", "null").build()
        assertNull(withDefaultHttpHeaders(removed) { error("must not fetch UA") }.header("User-Agent"))
    }

    /** Exercise actual Cronet interceptor methods, before any Cronet runtime initialization. */
    @Test fun bothCronetInterceptorsBypassUpgradeOnUnfilteredClient() {
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .addInterceptor { chain -> chain.proceed(withDefaultHttpHeaders(chain.request()) { "test-agent" }) }
            .addInterceptor(CronetInterceptor(CookieJar.NO_COOKIES))
            .addInterceptor(CronetCoroutineInterceptor(CookieJar.NO_COOKIES))
            .build()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(echoPeer()))
            server.start()
            val open = CountDownLatch(1)
            val close = CountDownLatch(1)
            val status = AtomicReference<Int>()
            val failure = AtomicReference<Throwable>()
            val socket = client.newWebSocket(Request.Builder().url(server.url("/tts")).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        status.set(response.code)
                        open.countDown()
                        webSocket.close(1000, "done")
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        close.countDown()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        failure.set(t); open.countDown(); close.countDown()
                    }
                })
            try {
                await(open, "Cronet bypass 101")
                await(close, "Cronet bypass close")
                assertEquals(101, status.get())
                assertNull(failure.get())
                val handshake = requireNotNull(server.takeRequest(8, TimeUnit.SECONDS))
                assertEquals(listOf("Upgrade"), handshake.headers.values("Connection"))
                assertNull(handshake.getHeader("Keep-Alive"))
            } finally {
                socket.cancel()
                dispose(client)
            }
        }
    }

    @Test fun immediateFailureBeforeFactoryReturnsBindsSameSessionAndHonorsCancellation() {
        val base = OkHttpClient()
        val cancellation = TtsCancellationSignal()
        val expected = IOException("synthetic early failure")
        val observed = AtomicReference<TtsWebSocketSession>()
        val socket = FakeSocket()
        val bridge = OkHttpTtsWebSocketBridge(baseClient = { base }, openWebSocket = { _, _, listener ->
            cancellation.cancel() // before the socket is returned or bound
            listener.onFailure(socket, expected, null)
            socket
        })
        val result = bridge.connect(TtsWebSocketRequest("ws://127.0.0.1/tts"),
            object : TtsWebSocketListener {
                override fun onOpen(session: TtsWebSocketSession) = error("unexpected open")
                override fun onFailure(session: TtsWebSocketSession, error: Throwable,
                    responseCode: Int?, responseBody: String?) {
                    assertSame(expected, error)
                    assertFalse(session.sendText("cancelled"))
                    observed.set(session)
                }
            }, cancellation)
        assertSame(result, observed.get())
        assertEquals(1, socket.cancelCount)
        result.cancel()
        assertEquals(1, socket.cancelCount)
    }

    @Test fun immediateOpenBeforeFactoryReturnsCanSendUsingSameSession() {
        val base = OkHttpClient()
        val socket = FakeSocket()
        val observed = AtomicReference<TtsWebSocketSession>()
        val bridge = OkHttpTtsWebSocketBridge(baseClient = { base }, openWebSocket = { _, request, listener ->
            listener.onOpen(socket, Response.Builder().request(request)
                .protocol(Protocol.HTTP_1_1).code(101).message("Switching Protocols").build())
            socket
        })
        val session = bridge.connect(TtsWebSocketRequest("ws://127.0.0.1/tts"),
            object : TtsWebSocketListener {
                override fun onOpen(session: TtsWebSocketSession) {
                    observed.set(session)
                    assertTrue(session.sendText("ready"))
                }
                override fun onFailure(session: TtsWebSocketSession, error: Throwable,
                    responseCode: Int?, responseBody: String?) = throw AssertionError(error)
            }, null)
        assertSame(session, observed.get())
        assertEquals("ready", socket.sent)
        assertTrue(session.close(1000, "done"))
        assertEquals(1000, socket.closed)
    }

    @Test fun httpFailureIncludesBoundedErrorPreview() {
        val base = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("x".repeat(16_384)))
            server.start()
            val failed = CountDownLatch(1)
            val code = AtomicReference<Int>()
            val preview = AtomicReference<String>()
            val session = OkHttpTtsWebSocketBridge(baseClient = { base }).connect(
                TtsWebSocketRequest(server.url("/tts").toString()),
                object : TtsWebSocketListener {
                    override fun onOpen(session: TtsWebSocketSession) = error("unexpected open")
                    override fun onFailure(session: TtsWebSocketSession, error: Throwable,
                        responseCode: Int?, responseBody: String?) {
                        code.set(responseCode); preview.set(responseBody); failed.countDown()
                    }
                }, null)
            try {
                await(failed, "HTTP rejection")
                assertEquals(403, code.get())
                val prefix = requireNotNull(preview.get())
                assertTrue(prefix.isNotEmpty() && prefix.length <= 2048)
                assertEquals("x".repeat(prefix.length), prefix)
            } finally {
                session.cancel()
                dispose(base)
            }
        }
    }

    @Test fun errorPreviewDoesNotWaitForAnotherBodyChunk() {
        val base = OkHttpClient()
        val socket = FakeSocket()
        var reads = 0
        val chunkSource = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                check(++reads == 1) { "Must not wait for another chunk" }
                sink.writeUtf8("partial")
                return 7L
            }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = -1
            override fun source() = chunkSource
        }
        val observed = AtomicReference<String>()
        val bridge = OkHttpTtsWebSocketBridge(baseClient = { base }, openWebSocket = { _, request, listener ->
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(403).message("Rejected").body(body).build().use {
                    listener.onFailure(socket, IOException("rejected"), it)
                }
            socket
        })
        bridge.connect(TtsWebSocketRequest("ws://127.0.0.1/tts"),
            object : TtsWebSocketListener {
                override fun onOpen(session: TtsWebSocketSession) = error("unexpected open")
                override fun onFailure(session: TtsWebSocketSession, error: Throwable,
                    responseCode: Int?, responseBody: String?) {
                    assertEquals(403, responseCode)
                    observed.set(responseBody)
                }
            }, null)
        assertEquals("partial", observed.get())
        assertEquals(1, reads)
    }

    private fun badBase(): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder()
            .addHeader("Keep-Alive", "300").addHeader("Connection", "Keep-Alive").build()) }
        .build()

    private fun echoPeer() = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) { webSocket.send(text) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { webSocket.send(bytes) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }
    }

    private fun await(latch: CountDownLatch, label: String) {
        assertTrue("Timed out waiting for " + label, latch.await(8, TimeUnit.SECONDS))
    }

    private fun dispose(client: OkHttpClient) {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdownNow()
    }

    private class FakeSocket : WebSocket {
        var cancelCount = 0
        var sent: String? = null
        var closed: Int? = null
        override fun request(): Request = Request.Builder().url("http://127.0.0.1/tts").build()
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean { sent = text; return true }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean { closed = code; return true }
        override fun cancel() { cancelCount++ }
    }
}
