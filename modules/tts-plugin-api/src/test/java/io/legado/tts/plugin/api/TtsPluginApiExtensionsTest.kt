package io.legado.tts.plugin.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPluginApiExtensionsTest {

    @Test
    fun httpMultiResponsePreservesMultiValueHeadersCaseInsensitively() {
        val response = TtsHttpMultiResponse(
            code = 200,
            headers = mapOf(
                "Set-Cookie" to listOf("a=1", "b=2"),
                "Content-Type" to listOf("audio/mpeg")
            ),
            body = byteArrayOf(1, 2, 3),
            contentType = "audio/mpeg"
        )
        assertEquals(listOf("a=1", "b=2"), response.headerValues("set-cookie"))
        assertEquals("a=1", response.firstHeader("SET-COOKIE"))
        assertEquals("audio/mpeg", response.firstHeader("content-type"))
        assertNull(response.firstHeader("X-Missing"))
        assertEquals(
            response,
            TtsHttpMultiResponse(
                code = 200,
                headers = mapOf(
                    "Set-Cookie" to listOf("a=1", "b=2"),
                    "Content-Type" to listOf("audio/mpeg")
                ),
                body = byteArrayOf(1, 2, 3),
                contentType = "audio/mpeg"
            )
        )
    }

    @Test
    fun executeDetailedDefaultsToLegacyExecute() {
        val bridge = object : TtsHttpBridge {
            override fun execute(
                request: TtsHttpRequest,
                cancellation: TtsCancellationSignal?
            ): TtsHttpResponse {
                return TtsHttpResponse(
                    code = 201,
                    headers = mapOf("X-Test" to "ok"),
                    body = byteArrayOf(9, 8),
                    contentType = "audio/wav"
                )
            }
        }
        val detailed = bridge.executeDetailed(TtsHttpRequest("https://example.com/tts"))
        assertEquals(201, detailed.code)
        assertEquals(listOf("ok"), detailed.headerValues("x-test"))
        assertArrayEquals(byteArrayOf(9, 8), detailed.body)
        assertEquals("audio/wav", detailed.contentType)
    }

    @Test
    fun extensionModelsHaveCompatibleDefaults() {
        assertEquals(1, TtsPluginContract.API_VERSION)
        assertEquals(1, TtsPluginContract.API_MINOR_VERSION)

        val ws = TtsWebSocketRequest(url = "wss://example.com/ws")
        assertEquals(15_000, ws.connectTimeoutMs)
        assertEquals(30_000, ws.readTimeoutMs)
        assertEquals(0, ws.pingIntervalMs)

        val field = TtsRichConfigField(key = "mode", label = "模式")
        assertEquals(TtsConfigInputType.TEXT, field.type)
        assertTrue(field.options.isEmpty())

        val health = TtsEngineHealth(ok = true, message = "ok")
        assertEquals(-1L, health.latencyMs)
        assertTrue(health.details.isEmpty())
    }
}
