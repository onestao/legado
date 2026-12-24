package io.legado.tts.plugin.api

import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A host-side fixture emulating the forwarding methods produced by D8 on minSdk 21. */
class LegacyTtsPluginAbiTest {
    @Test
    fun oldFactoryAndProviderForwardersResolveWithoutRecursion() {
        val provider = object : TtsEngineProvider {
            override val descriptor = TtsEngineDescriptor("test", "Test")
            override fun supportsEngine(engineCode: String): Boolean = `$default$supportsEngine`(this, engineCode)
            override fun builtInSpeakers(): List<TtsSpeakerDescriptor> = `$default$builtInSpeakers`(this)
            override fun validatePack(packDir: File): Boolean = `$default$validatePack`(this, packDir)
            override fun cancel(requestId: String) = `$default$cancel`(this, requestId)
            override fun release() = `$default$release`(this)
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData = error("not invoked")
        }
        val factory = object : TtsPluginFactory {
            override val pluginId = "old.plugin"
            override val displayName = "Independent plugin"
            override val apiVersion get() = `$default$getApiVersion`(this)
            override fun createProviders(host: TtsPluginHost) = listOf(provider)
            override fun createPackImporters(host: TtsPluginHost) = `$default$createPackImporters`(this, host)
        }
        assertEquals(TtsPluginContract.API_VERSION, factory.apiVersion)
        assertTrue(provider.supportsEngine("TEST"))
        assertFalse(provider.supportsEngine("unrelated"))
        assertTrue(provider.builtInSpeakers().isEmpty())
        assertTrue(provider.validatePack(File("unused")))
        provider.cancel("unused")
        provider.release()
    }

    @Test
    fun oldHttpDefaultBodyAndArgumentMaskPreserveBehavior() {
        val bridge = object : TtsHttpBridge {
            override fun execute(request: TtsHttpRequest, cancellation: TtsCancellationSignal?): TtsHttpResponse {
                assertNull(cancellation)
                return TtsHttpResponse(202, mapOf("X-Test" to "one"), byteArrayOf(3, 4), "audio/wav")
            }
            override fun executeDetailed(request: TtsHttpRequest, options: TtsHttpOptions, cancellation: TtsCancellationSignal?): TtsHttpMultiResponse =
                `$default$executeDetailed`(this, request, options, cancellation)
        }
        val response = `executeDetailed$default`(bridge, TtsHttpRequest("https://example.invalid"), null, null, 6, null)
        assertEquals(202, response.code)
        assertEquals(listOf("one"), response.headerValues("x-test"))
        assertArrayEquals(byteArrayOf(3, 4), response.body)
        assertEquals("audio/wav", response.contentType)
    }

    @Test
    fun streamAndWebSocketMaskDefaultsAndMarkerException() {
        val headers = mutableListOf<Triple<String, Int, Boolean>>()
        val chunks = mutableListOf<Pair<Int, Int>>()
        val sink = object : TtsAudioStreamSink {
            override fun onAudioHeader(mimeType: String, sampleRate: Int, isRawPcm16Mono: Boolean) { headers += Triple(mimeType, sampleRate, isRawPcm16Mono) }
            override fun onAudioChunk(bytes: ByteArray, offset: Int, length: Int) { chunks += offset to length }
            override fun onComplete() = Unit
        }
        `onAudioHeader$default`(sink, "audio/wav", 0, true, 6, null)
        `onAudioChunk$default`(sink, byteArrayOf(1, 2, 3), -1, -1, 6, null)
        assertEquals(listOf(Triple("audio/wav", 24000, false)), headers)
        assertEquals(listOf(0 to 3), chunks)
        val session = object : TtsWebSocketSession {
            override fun sendText(text: String) = false
            override fun sendBinary(bytes: ByteArray) = false
            override fun close(code: Int, reason: String): Boolean { assertEquals(1000, code); assertEquals("", reason); return true }
            override fun cancel() = Unit
        }
        assertTrue(`close$default`(session, 0, null, 3, null))
        try {
            `close$default`(session, 0, null, 3, Any())
            fail("A non-null default marker must reject super calls")
        } catch (expected: UnsupportedOperationException) {
            assertTrue(expected.message!!.endsWith("function: close"))
        }
    }

    @Test
    fun allEightLegacyDexCompanionNamesExistInHost() {
        val expected = mapOf(
            "TtsPluginFactory" to 4,
            "TtsEngineProvider" to 10,
            "TtsPluginHost" to 7,
            "TtsHttpBridge" to 4,
            "TtsAudioStreamSink" to 2,
            "TtsWebSocketBridge" to 1,
            "TtsWebSocketListener" to 9,
            "TtsWebSocketSession" to 1
        )
        expected.forEach { (iface, methodCount) ->
            val companion = Class.forName("io.legado.tts.plugin.api.$iface\$-CC")
            val staticMethods = companion.declaredMethods.filter { Modifier.isStatic(it.modifiers) }
            assertEquals(iface, methodCount, staticMethods.size)
        }
    }
}
