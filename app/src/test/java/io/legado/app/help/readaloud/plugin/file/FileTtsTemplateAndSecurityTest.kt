package io.legado.app.help.readaloud.plugin.file

import com.google.gson.JsonParser
import io.legado.app.help.readaloud.plugin.OkHttpTtsHttpBridge
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsHttpBridge
import io.legado.tts.plugin.api.TtsHttpRequest
import io.legado.tts.plugin.api.TtsHttpResponse
import io.legado.tts.plugin.api.TtsSynthesisRequest
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FileTtsTemplateAndSecurityTest {

    private class RecordingTransport : FilePluginHttpTransport {
        override val enforcesNoRedirects = true
        override val enforcesStreamingResponseLimit = true
        override val enforcesSingleAttempt = true
        override val enforcesStrictHttps = true

        @Volatile var lastRequest: FilePluginHttpRequest? = null
        val calls = AtomicInteger(0)

        override fun execute(
            request: FilePluginHttpRequest,
            maxResponseBytes: Int,
            cancellation: TtsCancellationSignal
        ): FilePluginHttpResponse {
            calls.incrementAndGet()
            lastRequest = request
            return FilePluginHttpResponse(
                code = 200,
                headers = emptyMap(),
                body = FileTtsTestFixtures.taggedWav(43, frames = 64, sampleRate = 24_000),
                contentType = "audio/wav"
            )
        }
    }

    @Test
    fun unicodeQuotesNewlinesAndPlaceholdersAreNotReExpandedAndExtendParamsAreNotForwarded() {
        val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
        try {
            val origin = "https://127.0.0.1:${server.port}"
            val manifestJson = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-post-v1.json"),
                origin
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/wav")
                    .setBody(Buffer().write(FileTtsTestFixtures.taggedWav(1500)))
            )

            val runtime = FileTtsPluginRuntime(transport)
            val provider = runtime.registerFromBytes(
                FilePluginSource.LOCAL,
                "post-v1.json",
                manifestJson.toByteArray(Charsets.UTF_8)
            )
            val engineCode = provider.currentSnapshot().engineId.canonicalEngineCode
            val speakerCode = FileSpeakerId(provider.currentSnapshot().engineId, "narrator_a").canonicalSpeakerCode
            val secret = "synthetic-test-value-123456"
            val trickyText = "你好\"世界\"\\换行\n literal={{config.apiKey}} {{request.text}} 😀"

            val audio = provider.synthesize(
                TtsSynthesisRequest(
                    requestId = "r-escape",
                    engineCode = engineCode,
                    speakerCode = speakerCode,
                    text = trickyText,
                    speed = 1.25f,
                    emotionTag = "cheerful",
                    extendParams = mapOf(
                        "legado.role.name" to "PRIVATE_ROLE_NAME",
                        "book.title" to "PRIVATE_BOOK_TITLE"
                    ),
                    engineConfig = mapOf("apiKey" to secret)
                ),
                TtsCancellationSignal()
            )
            assertTrue(audio is TtsAudioData.Pcm16Mono)

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("Bearer $secret", recorded.getHeader("Authorization"))
            val bodyStr = recorded.body.readUtf8()
            assertFalse("Secret must NEVER appear in JSON body", bodyStr.contains(secret))
            assertFalse("extendParams/role must NOT be forwarded", bodyStr.contains("PRIVATE_ROLE_NAME"))
            assertFalse("book metadata must NOT be forwarded", bodyStr.contains("PRIVATE_BOOK_TITLE"))

            val jsonObj = JsonParser.parseString(bodyStr).asJsonObject
            assertEquals(trickyText, jsonObj.get("text").asString)
            assertEquals(1.25, jsonObj.get("speed").asDouble, 0.001)
            assertEquals("cheerful", jsonObj.get("emotion").asString)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsIncompatibleReloadsUnknownAndRetiredConfigKeysAndSafeToStringAndErrorScrubbing() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val v2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
        val mark = "synthetic-test-value-123456"

        fun newAudited(): Triple<RecordingTransport, FileTtsPluginRuntime, FileTtsEngineProvider> {
            val rec = RecordingTransport()
            val rt = FileTtsPluginRuntime(rec)
            val p = rt.registerFromBytes(FilePluginSource.LOCAL, "t.json", v1.toByteArray(Charsets.UTF_8))
            p.onConfigChanged(mapOf("apiKey" to mark, "profile" to "p1"))
            return Triple(rec, rt, p)
        }

        // 1. G2Audit: control valid V1 -> V2 reload succeeds.
        run {
            val (rec, rt, p) = newAudited()
            val id = p.currentSnapshot().pluginId
            val next = rt.reloadFromBytes(id, "v2.json", v2.toByteArray(Charsets.UTF_8))
            assertEquals(2L, next.revision)
            p.synthesize(
                TtsSynthesisRequest("ctrl", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertTrue(rec.lastRequest!!.url.contains("/v2/"))
            assertEquals("Bearer $mark", rec.lastRequest!!.headers["Authorization"])
            assertFalse(String(rec.lastRequest!!.body!!, Charsets.UTF_8).contains(mark))
            assertFalse("Request.toString() must not expose secrets", rec.lastRequest!!.toString().contains(mark))
        }

        // 2. G2Audit: downgrade SECRET -> TEXT and reference in body -> rejected, keeps rev=1 & old request/audio.
        run {
            val (rec, rt, p) = newAudited()
            val id = p.currentSnapshot().pluginId
            val bad = v2.replace("\"SECRET\"", "\"TEXT\"").replace("{{config.profile}}", "{{config.apiKey}}")
            try {
                rt.reloadFromBytes(id, "bad-downgrade.json", bad.toByteArray(Charsets.UTF_8))
                fail("Expected SECRET downgrade reload rejection")
            } catch (expected: FileTtsPluginException) {
                assertTrue(expected.message!!.contains("重新授权"))
            }
            assertEquals(1L, p.currentSnapshot().revision)
            p.synthesize(
                TtsSynthesisRequest("after-bad", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertEquals(1, rec.calls.get())
            assertTrue(rec.lastRequest!!.url.contains("/v1/"))
            assertFalse(String(rec.lastRequest!!.body!!, Charsets.UTF_8).contains(mark))
        }

        // 3. G2Audit: port switch 8443 -> 8444 -> rejected, rev=1, new port never called.
        run {
            val (rec, rt, p) = newAudited()
            val id = p.currentSnapshot().pluginId
            val badPort = v2.replace(":8443", ":8444")
            try {
                rt.reloadFromBytes(id, "bad-port.json", badPort.toByteArray(Charsets.UTF_8))
                fail("Expected target port change reload rejection")
            } catch (expected: FileTtsPluginException) {
                assertTrue(expected.message!!.contains("重新授权"))
            }
            assertEquals(1L, p.currentSnapshot().revision)
            p.synthesize(
                TtsSynthesisRequest("after-port", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertTrue(rec.lastRequest!!.url.contains(":8443/v1/"))
            assertFalse(rec.lastRequest!!.url.contains(":8444/"))
        }

        // 4. Expanded allowedTargets, secret rename, secret delete, and secret header migration -> all rejected.
        run {
            val (_, rt, p) = newAudited()
            val id = p.currentSnapshot().pluginId
            val cases = listOf(
                "allowedTargets expansion" to v2.replace(
                    "\"allowedTargets\": [\"https://127.0.0.1:8443\"]",
                    "\"allowedTargets\": [\"https://127.0.0.1:8443\", \"https://other.example.com\"]"
                ),
                "secret rename" to v2.replace("apiKey", "apiKeyV2"),
                "secret deletion" to v2.replace(
                    "\"Authorization\": \"Bearer {{config.apiKey}}\",",
                    ""
                ).replace(
                    Regex("\\{\\s*\"key\": \"apiKey\",.*?\\},\\s*", setOf(RegexOption.DOT_MATCHES_ALL)),
                    ""
                ),
                "secret header migration" to v2.replace("\"Authorization\":", "\"X-Other-Auth\":")
            )
            for ((label, json) in cases) {
                try {
                    rt.reloadFromBytes(id, "bad.json", json.toByteArray(Charsets.UTF_8))
                    fail("Expected rejection for $label")
                } catch (expected: FileTtsPluginException) {
                    assertTrue("Expected re-auth wording for $label, got: ${expected.message}", expected.message!!.contains("重新授权"))
                }
                assertEquals(1L, p.currentSnapshot().revision)
            }
        }

        // 5. Removing non-secret config key prunes savedConfig; re-adding it later is rejected; unknown request config rejected.
        run {
            val (rec, rt, p) = newAudited()
            val id = p.currentSnapshot().pluginId
            val withoutProfile = v2
                .replace(Regex(",\\s*\\{\\s*\"key\": \"profile\",.*?\\}\\s*", setOf(RegexOption.DOT_MATCHES_ALL)), "")
                .replace("\"profile\": \"{{config.profile}}\",", "")
            val snap2 = rt.reloadFromBytes(id, "no-profile.json", withoutProfile.toByteArray(Charsets.UTF_8))
            assertEquals(2L, snap2.revision)
            // Re-introducing retired key 'profile' must be rejected.
            try {
                rt.reloadFromBytes(id, "re-add-profile.json", v2.toByteArray(Charsets.UTF_8))
                fail("Expected retired config key re-introduction rejection")
            } catch (expected: FileTtsPluginException) {
                assertTrue(expected.message!!.contains("profile"))
            }
            assertEquals(2L, p.currentSnapshot().revision)
            // Passing stale/unknown key in request.engineConfig fails with 0 transport calls.
            try {
                p.synthesize(
                    TtsSynthesisRequest(
                        "stale-key",
                        p.descriptor.engineCode,
                        p.builtInSpeakers().first().code,
                        text = "hi",
                        engineConfig = mapOf("profile" to "stale-value")
                    ),
                    TtsCancellationSignal()
                )
                fail("Expected unknown config key rejection")
            } catch (expected: FileTtsPluginException) {
                assertFalse(expected.message!!.contains("stale-value"))
            }
            assertEquals(0, rec.calls.get())
            assertFalse(p.checkHealth(mapOf("unknownKey" to mark), null, TtsCancellationSignal()).ok)
        }

        // 6. R1: Safe toString() for RenderContext, FilePluginHttpRequest, FilePluginHttpResponse.
        run {
            val manifest = FileTtsManifestParser.parse(v1)
            val req = TtsSynthesisRequest("s1", "file:local:example.http.tts/standard", "sp", text = "hi", engineConfig = mapOf("apiKey" to mark))
            val ctx = RenderContext(req, manifest.speakers.first(), mapOf("apiKey" to mark, "profile" to "p1"))
            val rendered = FileTtsTemplateRenderer.render(manifest, ctx, listOf(mark))
            val resp = FilePluginHttpResponse(200, mapOf("X-Secret" to listOf(mark)), mark.toByteArray(), "text/plain")
            assertFalse(ctx.toString().contains(mark))
            assertFalse(rendered.toString().contains(mark))
            assertFalse(resp.toString().contains(mark))
        }

        // 7. R1: 401 echoing marker past 180-char and 1024-byte boundaries leaks NEITHER full nor partial marker.
        for (padLen in listOf(164, 1020)) {
            val echo = ("x".repeat(padLen) + mark).toByteArray(Charsets.UTF_8)
            try {
                FileTtsAudioValidator.validateResponse(
                    FilePluginHttpResponse(401, mapOf("X-Echo" to listOf(mark)), echo, "text/plain"),
                    FileTtsResponseSpec("audio/wav", 1024),
                    listOf(mark)
                )
                fail("Expected HTTP 401 failure")
            } catch (expected: FileTtsPluginException) {
                assertFalse(expected.retryable)
                assertTrue(expected.message!!.contains("401"))
                assertFalse(expected.message!!.contains(mark))
                assertFalse(expected.message!!.contains(mark.substring(0, 16)))
                assertFalse(expected.stackTraceToString().contains(mark.substring(0, 8)))
            }
        }

        // 8. R1: cause and suppressed throwables containing marker are completely stripped.
        val throwingTransport = object : FilePluginHttpTransport {
            override val enforcesNoRedirects = true
            override val enforcesStreamingResponseLimit = true
            override val enforcesSingleAttempt = true
            override val enforcesStrictHttps = true
            override fun execute(
                request: FilePluginHttpRequest,
                maxResponseBytes: Int,
                cancellation: TtsCancellationSignal
            ): FilePluginHttpResponse {
                val err = IOException("bad ${mark.substring(0, 12)}", IllegalStateException("inner $mark"))
                err.addSuppressed(RuntimeException("suppressed $mark"))
                throw err
            }
        }
        val throwingProvider = FileTtsPluginRuntime(throwingTransport)
            .registerFromBytes(FilePluginSource.LOCAL, "cause.json", v1.toByteArray(Charsets.UTF_8))
        try {
            throwingProvider.synthesize(
                TtsSynthesisRequest(
                    requestId = "r-cause",
                    engineCode = throwingProvider.descriptor.engineCode,
                    speakerCode = throwingProvider.builtInSpeakers().first().code,
                    text = "hello",
                    engineConfig = mapOf("apiKey" to mark)
                ),
                TtsCancellationSignal()
            )
            fail("Expected wrapped IOException")
        } catch (expected: FileTtsPluginException) {
            assertNull("cause must be stripped", expected.cause)
            assertTrue("suppressed must be stripped", expected.suppressed.isEmpty())
            val full = expected.stackTraceToString()
            assertFalse(full.contains(mark))
            assertFalse(full.contains(mark.substring(0, 12)))
        }
    }

    @Test
    fun enforcesSingleWireAttemptOn503And408ForGetAndPostAndStrictHttpsAndDisablesHostBridge() {
        // 1. G2Wire: 503 with Retry-After: 0 and 408 MUST produce exactly 1 wire request for both POST and GET.
        for (method in listOf("post", "get")) {
            for (status in listOf(503, 408)) {
                val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
                try {
                    val sample = FileTtsTestFixtures.loadResourceText("example-$method-v1.json")
                    val origin = "https://127.0.0.1:${server.port}"
                    val json = FileTtsTestFixtures.rewriteTargetOrigin(sample, origin)
                    val runtime = FileTtsPluginRuntime(transport)
                    val provider = runtime.registerFromBytes(
                        FilePluginSource.LOCAL,
                        "$method-$status.json",
                        json.toByteArray(Charsets.UTF_8)
                    )
                    val wav = FileTtsTestFixtures.taggedWav(123, frames = 64, sampleRate = 24_000)
                    server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "0"))
                    server.enqueue(
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "audio/wav")
                            .setBody(Buffer().write(wav))
                    )
                    val cfgKey = if (method == "post") "apiKey" else "token"
                    val req = TtsSynthesisRequest(
                        requestId = "wire-$method-$status",
                        engineCode = provider.descriptor.engineCode,
                        speakerCode = provider.builtInSpeakers().first().code,
                        text = "hello",
                        engineConfig = mapOf(cfgKey to "synthetic")
                    )

                    try {
                        provider.synthesize(req, TtsCancellationSignal())
                        fail("Expected HTTP $status failure for $method")
                    } catch (expected: FileTtsPluginException) {
                        assertTrue("$method $status must remain retryable", expected.retryable)
                        assertTrue(expected.message!!.contains(status.toString()))
                    }
                    assertEquals(
                        "$method HTTP $status with Retry-After: 0 must send EXACTLY 1 wire request",
                        1,
                        server.requestCount
                    )

                    // Explicit second synthesize() picks up the queued 200 WAV.
                    val retryOut = provider.synthesize(req, TtsCancellationSignal())
                    assertTrue(retryOut is TtsAudioData.Pcm16Mono)
                    assertEquals(2, server.requestCount)
                } finally {
                    server.shutdown()
                }
            }
        }

        // 2. Strict HTTPS: production default constructor rejects untrusted self-signed cert.
        val (selfSignedServer, _) = FileTtsTestFixtures.createHttpsMockServer()
        try {
            val origin = "https://127.0.0.1:${selfSignedServer.port}"
            val json = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-post-v1.json"),
                origin
            )
            val prodProvider = FileTtsPluginRuntime(OkHttpFilePluginHttpTransport())
                .registerFromBytes(FilePluginSource.LOCAL, "strict-ca.json", json.toByteArray(Charsets.UTF_8))
            try {
                prodProvider.synthesize(
                    TtsSynthesisRequest(
                        "ca-fail",
                        prodProvider.descriptor.engineCode,
                        prodProvider.builtInSpeakers().first().code,
                        text = "hello",
                        engineConfig = mapOf("apiKey" to "synthetic")
                    ),
                    TtsCancellationSignal()
                )
                fail("Production transport must reject self-signed cert")
            } catch (expected: FileTtsPluginException) {
                assertFalse("Expected non-retryable TLS failure, got: ${expected.message}", expected.retryable)
                assertTrue("Expected TLS message, got: ${expected.message}", expected.message!!.contains("HTTPS"))
            }
            assertEquals("No HTTP request should succeed over untrusted cert", 0, selfSignedServer.requestCount)
        } finally {
            selfSignedServer.shutdown()
        }

        // 3. Strict hostname verification: trusted CA with mismatched SAN is rejected.
        val (mismatchServer, mismatchTransport) = FileTtsTestFixtures.createMismatchedHostnameHttpsMockServer()
        try {
            val origin = "https://127.0.0.1:${mismatchServer.port}"
            val json = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-post-v1.json"),
                origin
            )
            val mismatchProvider = FileTtsPluginRuntime(mismatchTransport)
                .registerFromBytes(FilePluginSource.LOCAL, "strict-host.json", json.toByteArray(Charsets.UTF_8))
            try {
                mismatchProvider.synthesize(
                    TtsSynthesisRequest(
                        "host-fail",
                        mismatchProvider.descriptor.engineCode,
                        mismatchProvider.builtInSpeakers().first().code,
                        text = "hello",
                        engineConfig = mapOf("apiKey" to "synthetic")
                    ),
                    TtsCancellationSignal()
                )
                fail("Strict transport must reject hostname mismatch")
            } catch (expected: FileTtsPluginException) {
                assertFalse("Expected non-retryable TLS failure, got: ${expected.message}", expected.retryable)
                assertTrue("Expected TLS message, got: ${expected.message}", expected.message!!.contains("HTTPS"))
            }
            assertEquals("No HTTP request should succeed with mismatched hostname", 0, mismatchServer.requestCount)
        } finally {
            mismatchServer.shutdown()
        }

        // 4. R2: BOTH legacy TtsHttpBridge AND host OkHttpTtsHttpBridge are unconditionally refused with 0 calls.
        val base = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val legacyCalls = AtomicInteger(0)
        val legacyBridge = object : TtsHttpBridge {
            override fun execute(request: TtsHttpRequest, cancellation: TtsCancellationSignal?): TtsHttpResponse {
                legacyCalls.incrementAndGet()
                return TtsHttpResponse(200, emptyMap(), ByteArray(0), "audio/wav")
            }
        }
        for (bridge in listOf(legacyBridge, OkHttpTtsHttpBridge())) {
            val adapter = TtsHttpBridgeFileTransport(bridge)
            assertFalse(adapter.enforcesNoRedirects)
            assertFalse(adapter.enforcesStreamingResponseLimit)
            assertFalse(adapter.enforcesSingleAttempt)
            assertFalse(adapter.enforcesStrictHttps)
            val p = FileTtsPluginRuntime(adapter)
                .registerFromBytes(FilePluginSource.LOCAL, "bridge.json", base.toByteArray(Charsets.UTF_8))
            assertFalse(p.checkHealth(mapOf("apiKey" to "synthetic"), null, TtsCancellationSignal()).ok)
            try {
                p.synthesize(
                    TtsSynthesisRequest(
                        "bridge-call",
                        p.descriptor.engineCode,
                        p.builtInSpeakers().first().code,
                        text = "hi",
                        engineConfig = mapOf("apiKey" to "synthetic")
                    ),
                    TtsCancellationSignal()
                )
                fail("Expected TtsHttpBridgeFileTransport refusal for ${bridge.javaClass.simpleName}")
            } catch (expected: FileTtsPluginException) {
                assertFalse(expected.retryable)
            }
        }
        assertEquals(0, legacyCalls.get())
    }

    @Test
    fun enforcesRenderLimitsAndBlocksRedirectOversizedPseudoAudioAndNonWavFormats() {
        // 1. R6: Hard render budgets (boundary passes, +1 byte fails with 0 transport calls).
        val base = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val getBase = FileTtsTestFixtures.loadResourceText("example-get-v1.json")

        // 1a. Repeated placeholder template expansion budget (14 bytes matches longest static literal "example-tts-v1").
        run {
            val rec = RecordingTransport()
            val repeatedJson = base.replace("\"{{request.text}}\"", "\"{{request.text}}{{request.text}}\"")
            val limits = FileTtsRenderLimits(maxTemplateExpandedBytes = 14)
            val p = FileTtsPluginRuntime(rec, renderLimits = limits)
                .registerFromBytes(FilePluginSource.LOCAL, "tmpl.json", repeatedJson.toByteArray(Charsets.UTF_8))
            p.synthesize(
                TtsSynthesisRequest("ok-14", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "1234567", engineConfig = mapOf("apiKey" to "k")),
                TtsCancellationSignal()
            )
            assertEquals(1, rec.calls.get())
            try {
                p.synthesize(
                    TtsSynthesisRequest("over-16", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "12345678", engineConfig = mapOf("apiKey" to "k")),
                    TtsCancellationSignal()
                )
                fail("Expected template expansion limit failure")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(1, rec.calls.get())
        }

        // 1b. URL budget with UTF-8 percent encoding.
        run {
            val rec = RecordingTransport()
            val urlManifest = FileTtsManifestParser.parse(getBase)
            val baseReq = TtsSynthesisRequest("u-ok", "file:local:example.get.tts/lite", "sp", text = "a", speed = 1f, engineConfig = mapOf("token" to "t"))
            val exactUrl = FileTtsTemplateRenderer.render(
                urlManifest,
                RenderContext(baseReq, urlManifest.speakers.first(), mapOf("token" to "t")),
                listOf("t")
            ).url
            val exactLen = FileTtsTemplateRenderer.utf8ByteLength(exactUrl)
            val pExact = FileTtsPluginRuntime(rec, renderLimits = FileTtsRenderLimits(maxUrlBytes = exactLen))
                .registerFromBytes(FilePluginSource.LOCAL, "url-ok.json", getBase.toByteArray(Charsets.UTF_8))
            pExact.synthesize(baseReq.copy(engineCode = pExact.descriptor.engineCode, speakerCode = pExact.builtInSpeakers().first().code), TtsCancellationSignal())
            assertEquals(1, rec.calls.get())

            try {
                pExact.synthesize(
                    baseReq.copy(
                        engineCode = pExact.descriptor.engineCode,
                        speakerCode = pExact.builtInSpeakers().first().code,
                        text = "你" // 9 bytes percent-encoded (%E4%BD%A0) vs 1 byte 'a'
                    ),
                    TtsCancellationSignal()
                )
                fail("Expected URL byte limit failure")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(1, rec.calls.get())
        }

        // 1c. Cumulative header budget + dynamic illegal header value.
        run {
            val rec = RecordingTransport()
            val manifest = FileTtsManifestParser.parse(base)
            val exactHeadersBytes = manifest.request.headers.entries.sumOf { (name, _) ->
                val sampleVal = if (name == "Authorization") "Bearer k" else "v1"
                name.length + 4 + sampleVal.length
            }
            val p = FileTtsPluginRuntime(rec, renderLimits = FileTtsRenderLimits(maxTotalHeaderBytes = exactHeadersBytes))
                .registerFromBytes(FilePluginSource.LOCAL, "hdr.json", base.toByteArray(Charsets.UTF_8))
            p.synthesize(
                TtsSynthesisRequest("h-ok", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi", engineConfig = mapOf("apiKey" to "k")),
                TtsCancellationSignal()
            )
            assertEquals(1, rec.calls.get())
            try {
                p.synthesize(
                    TtsSynthesisRequest("h-over", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi", engineConfig = mapOf("apiKey" to "kk")),
                    TtsCancellationSignal()
                )
                fail("Expected cumulative header byte limit failure")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(1, rec.calls.get())

            // Dynamic CRLF / non-ASCII header value rejected with 0 calls.
            val pDyn = FileTtsPluginRuntime(RecordingTransport())
                .registerFromBytes(FilePluginSource.LOCAL, "dyn-hdr.json", base.toByteArray(Charsets.UTF_8))
            for (badKey in listOf("abc\r\nX-Evil: 1", "中文密钥")) {
                try {
                    pDyn.synthesize(
                        TtsSynthesisRequest("h-bad", pDyn.descriptor.engineCode, pDyn.builtInSpeakers().first().code, text = "hi", engineConfig = mapOf("apiKey" to badKey)),
                        TtsCancellationSignal()
                    )
                    fail("Expected dynamic illegal header rejection")
                } catch (expected: FileTtsPluginException) {
                    assertFalse(expected.message!!.contains(badKey))
                }
            }
        }

        // 1d. JSON body budget accounting for JSON escaping.
        run {
            val rec = RecordingTransport()
            val manifest = FileTtsManifestParser.parse(base)
            val baseReq = TtsSynthesisRequest("b-ok", "e", "sp", text = "a", speed = 1f, engineConfig = mapOf("apiKey" to "k"))
            val exactBodyLen = FileTtsTemplateRenderer.render(
                manifest,
                RenderContext(baseReq, manifest.speakers.first(), mapOf("apiKey" to "k", "profile" to "v1-default")),
                listOf("k")
            ).body!!.size
            val p = FileTtsPluginRuntime(rec, renderLimits = FileTtsRenderLimits(maxRequestBodyBytes = exactBodyLen))
                .registerFromBytes(FilePluginSource.LOCAL, "body.json", base.toByteArray(Charsets.UTF_8))
            p.synthesize(baseReq.copy(engineCode = p.descriptor.engineCode, speakerCode = p.builtInSpeakers().first().code), TtsCancellationSignal())
            assertEquals(1, rec.calls.get())
            try {
                // '"' escapes to '\"' (+1 byte) pushing body to exactBodyLen + 1.
                p.synthesize(
                    baseReq.copy(engineCode = p.descriptor.engineCode, speakerCode = p.builtInSpeakers().first().code, text = "\""),
                    TtsCancellationSignal()
                )
                fail("Expected JSON body byte limit failure after escaping")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(1, rec.calls.get())
        }

        // 2. HTTP redirect, empty, Content-Length & chunked oversized, HTML/JSON pseudo-audio.
        val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
        val (redirectTarget, _) = FileTtsTestFixtures.createHttpsMockServer()
        try {
            val origin = "https://127.0.0.1:${server.port}"
            val raw = FileTtsTestFixtures.rewriteTargetOrigin(base, origin)
                .replace("\"maxBytes\": 1048576", "\"maxBytes\": 1024")
            val provider = FileTtsPluginRuntime(transport)
                .registerFromBytes(FilePluginSource.LOCAL, "sec.json", raw.toByteArray(Charsets.UTF_8))
            fun invoke(id: String) = provider.synthesize(
                TtsSynthesisRequest(
                    requestId = id,
                    engineCode = provider.descriptor.engineCode,
                    speakerCode = provider.builtInSpeakers().first().code,
                    text = "test",
                    engineConfig = mapOf("apiKey" to "synthetic")
                ),
                TtsCancellationSignal()
            )

            redirectTarget.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(FileTtsTestFixtures.taggedWav(100))))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", redirectTarget.url("/steal").toString()))
            try { invoke("r-302"); fail("Expected 302 rejection") } catch (e: FileTtsPluginException) { assertFalse(e.retryable) }
            assertEquals(0, redirectTarget.requestCount)

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer()))
            try { invoke("r-empty"); fail("Expected empty body rejection") } catch (_: FileTtsPluginException) {}

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(FileTtsTestFixtures.taggedWav(500, frames = 1000))))
            try { invoke("r-big"); fail("Expected oversized body rejection") } catch (e: FileTtsPluginException) { assertFalse(e.retryable) }

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setChunkedBody(Buffer().write(ByteArray(4096) { 0x11 }), 256))
            try { invoke("r-big-chunked"); fail("Expected oversized chunked body rejection") } catch (e: FileTtsPluginException) { assertFalse(e.retryable) }

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody("<html><body>login</body></html>"))
            try { invoke("r-html"); fail("Expected HTML rejection") } catch (e: FileTtsPluginException) { assertFalse(e.message!!.contains("login")) }

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/octet-stream").setBody("""{"message":"error"}"""))
            try { invoke("r-json"); fail("Expected JSON rejection") } catch (e: FileTtsPluginException) { assertFalse(e.message!!.contains("error")) }
        } finally {
            server.shutdown()
            redirectTarget.shutdown()
        }

        // 3. R5: Header-only & non-WAV formats rejected; malformed WAV rejected; stereo PCM16 WAV downmixed.
        val headerOnlyAndNonWav = listOf(
            "audio/mpeg" to FileTtsTestFixtures.validMp3Payload().copyOf(4),
            "audio/mpeg" to FileTtsTestFixtures.validMp3Payload(),
            "audio/ogg" to FileTtsTestFixtures.validOggPayload().copyOf(27),
            "audio/ogg" to FileTtsTestFixtures.validOggPayload(),
            "audio/flac" to FileTtsTestFixtures.validFlacPayload().copyOf(42),
            "audio/flac" to FileTtsTestFixtures.validFlacPayload(),
            "audio/aac" to FileTtsTestFixtures.validAdtsAacPayload()
        )
        for ((mime, bytes) in headerOnlyAndNonWav) {
            try {
                FileTtsAudioValidator.validateResponse(
                    FilePluginHttpResponse(200, emptyMap(), bytes, mime),
                    FileTtsResponseSpec(mime, 1024),
                    emptyList()
                )
                fail("Expected non-WAV rejection for $mime (${bytes.size} bytes)")
            } catch (_: FileTtsPluginException) {
                // expected
            }
        }

        val validWav = FileTtsTestFixtures.taggedWav(500, frames = 64)
        val badWavs = listOf(
            "header-only 44B" to FileTtsTestFixtures.headerOnlyWav(),
            "truncated RIFF" to validWav.copyOf(validWav.size - 10),
            "trailing garbage" to (validWav + byteArrayOf(1, 2, 3, 4)),
            "pure silence" to FileTtsTestFixtures.silenceWav(),
            "wrong blockAlign" to validWav.copyOf().apply { this[32] = 7 },
            "wrong byteRate" to validWav.copyOf().apply { this[28] = (this[28].toInt() xor 0xFF).toByte() },
            "odd-byte unaligned data" to FileTtsTestFixtures.taggedWav(500, frames = 64).copyOf(44 + 127).apply {
                // Patch RIFF size = 36 + 127, data size = 127
                this[4] = (36 + 127).toByte(); this[5] = 0; this[6] = 0; this[7] = 0
                this[40] = 127.toByte(); this[41] = 0; this[42] = 0; this[43] = 0
            }
        )
        for ((label, wavBytes) in badWavs) {
            try {
                FileTtsAudioValidator.validateResponse(
                    FilePluginHttpResponse(200, emptyMap(), wavBytes, "audio/wav"),
                    FileTtsResponseSpec("audio/wav", 65536),
                    emptyList()
                )
                fail("Expected WAV rejection for $label")
            } catch (_: FileTtsPluginException) {
                // expected
            }
        }

        val stereo = FileTtsTestFixtures.stereoTaggedWav(1200, frames = 32, sampleRate = 24_000)
        val downmixed = FileTtsAudioValidator.validateResponse(
            FilePluginHttpResponse(200, emptyMap(), stereo, "audio/wav"),
            FileTtsResponseSpec("audio/wav", 65536),
            emptyList()
        ) as TtsAudioData.Pcm16Mono
        assertEquals(24_000, downmixed.sampleRate)
        assertEquals(32 * 2, downmixed.bytes.size)
    }

    @Test
    fun concurrentConfigUpdateAndReloadMaintainMatchedSnapshotAndConfig() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val v2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
        val rec = RecordingTransport()
        val rt = FileTtsPluginRuntime(rec)
        val p = rt.registerFromBytes(FilePluginSource.LOCAL, "conc.json", v1.toByteArray(Charsets.UTF_8))
        p.onConfigChanged(mapOf("apiKey" to "synthetic", "profile" to "p1"))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit {
                repeat(20) { i ->
                    p.onConfigChanged(mapOf("apiKey" to "synthetic", "profile" to "p$i"))
                }
            }
            val f2 = pool.submit {
                repeat(20) { i ->
                    val out = p.synthesize(
                        TtsSynthesisRequest("c-$i", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "t"),
                        TtsCancellationSignal()
                    )
                    assertTrue(out is TtsAudioData.Pcm16Mono)
                }
            }
            rt.reloadFromBytes(p.currentSnapshot().pluginId, "v2.json", v2.toByteArray(Charsets.UTF_8))
            f1.get(5, TimeUnit.SECONDS)
            f2.get(5, TimeUnit.SECONDS)
            assertEquals(2L, p.currentSnapshot().revision)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun originTupleComparisonDistinguishesIpv6TargetsAndEquivalencesAndRejectsAllowedTargetSwitch() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val v2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
        val mark = "synthetic-test-value-123456"

        fun manifestFor(base: String, hostPort: String): String =
            base.replace("127.0.0.1:8443", hostPort)

        fun parse(json: String): FileTtsPluginManifest =
            FileTtsPackageLoader().loadFromBytes(FilePluginSource.LOCAL, "origin.json", json.toByteArray(Charsets.UTF_8)).manifest

        // 1. G2R1Boundaries: [2001:db8::1]:8443 vs [2001:db8::1:8443] must be distinct tuples & display URIs.
        val ipv6WithPort = manifestFor(v1, "[2001:db8::1]:8443")
        val ipv6HostOnly = manifestFor(v2, "[2001:db8::1:8443]")
        val parsedA = parse(ipv6WithPort)
        val parsedB = parse(ipv6HostOnly)
        assertFalse(parsedA.request.targetOrigin == parsedB.request.targetOrigin)
        assertFalse(parsedA.request.normalizedOrigin == parsedB.request.normalizedOrigin)
        assertEquals("https://[2001:db8::1]:8443", parsedA.request.normalizedOrigin)
        assertEquals("https://[2001:db8::1:8443]", parsedB.request.normalizedOrigin)

        val rec = RecordingTransport()
        val rt = FileTtsPluginRuntime(rec)
        val p = rt.registerFromBytes(FilePluginSource.LOCAL, "ipv6.json", ipv6WithPort.toByteArray(Charsets.UTF_8))
        p.onConfigChanged(mapOf("apiKey" to mark, "profile" to "orig"))
        val digestA = p.currentSnapshot().contentSha256
        val speakerA = p.builtInSpeakers().first().code

        try {
            rt.reloadFromBytes(p.currentSnapshot().pluginId, "ipv6-confused.json", ipv6HostOnly.toByteArray(Charsets.UTF_8))
            fail("Expected IPv6 host/port confusion reload to be rejected")
        } catch (expected: FileTtsPluginException) {
            assertTrue(expected.message!!.contains("重新授权"))
        }
        assertEquals(1L, p.currentSnapshot().revision)
        assertEquals(digestA, p.currentSnapshot().contentSha256)
        assertEquals(speakerA, p.builtInSpeakers().first().code)
        assertEquals(0, rec.calls.get())

        val out = p.synthesize(
            TtsSynthesisRequest("ipv6-ok", p.descriptor.engineCode, speakerA, text = "hello"),
            TtsCancellationSignal()
        )
        assertTrue(out is TtsAudioData.Pcm16Mono)
        assertEquals(1, rec.calls.get())
        assertTrue(rec.lastRequest!!.url.startsWith("https://[2001:db8::1]:8443/v1/"))

        // 2. Equivalent IPv6 expanded vs compressed representation is accepted on reload and deduplicated.
        val expandedIpv6 = manifestFor(v2, "[2001:0db8:0000:0000:0000:0000:0000:0001]:8443")
        val snapEq = rt.reloadFromBytes(p.currentSnapshot().pluginId, "ipv6-eq.json", expandedIpv6.toByteArray(Charsets.UTF_8))
        assertEquals(2L, snapEq.revision)
        assertEquals(parsedA.request.targetOrigin, snapEq.manifest.request.targetOrigin)
        val dupIpv6Allowed = ipv6WithPort.replace(
            "\"allowedTargets\": [\"https://[2001:db8::1]:8443\"]",
            "\"allowedTargets\": [\"https://[2001:db8::1]:8443\", \"https://[2001:0db8:0000:0000:0000:0000:0000:0001]:8443\"]"
        )
        try {
            parse(dupIpv6Allowed)
            fail("Expected duplicate equivalent IPv6 allowedTargets rejection")
        } catch (expected: FileTtsPluginException) {
            assertTrue(expected.message!!.contains("重复"))
        }

        // 3. Explicit :443 vs implicit default port 443 are identical; non-default ports differ.
        val implicit443 = manifestFor(v1, "api.example.test")
        val explicit443 = manifestFor(v2, "api.example.test:443")
        val rec443 = RecordingTransport()
        val rt443 = FileTtsPluginRuntime(rec443)
        val p443 = rt443.registerFromBytes(FilePluginSource.LOCAL, "d443.json", implicit443.toByteArray(Charsets.UTF_8))
        assertEquals(2L, rt443.reloadFromBytes(p443.currentSnapshot().pluginId, "d443-exp.json", explicit443.toByteArray(Charsets.UTF_8)).revision)
        val dup443Allowed = implicit443.replace(
            "\"allowedTargets\": [\"https://api.example.test\"]",
            "\"allowedTargets\": [\"https://api.example.test\", \"https://API.EXAMPLE.TEST:443\"]"
        )
        try {
            parse(dup443Allowed)
            fail("Expected duplicate :443 vs default allowedTargets rejection")
        } catch (expected: FileTtsPluginException) {
            assertTrue(expected.message!!.contains("重复"))
        }

        // 4. Switching actual request target to another origin ALREADY inside initial allowedTargets must still be rejected.
        val twoAllowedV1 = v1.replace(
            "\"allowedTargets\": [\"https://127.0.0.1:8443\"]",
            "\"allowedTargets\": [\"https://127.0.0.1:8443\", \"https://backup.example.test:8444\"]"
        )
        val twoAllowedSwitchedV2 = v2
            .replace(
                "\"allowedTargets\": [\"https://127.0.0.1:8443\"]",
                "\"allowedTargets\": [\"https://127.0.0.1:8443\", \"https://backup.example.test:8444\"]"
            )
            .replace("https://127.0.0.1:8443/v2/synthesize", "https://backup.example.test:8444/v2/synthesize")
        val recTwo = RecordingTransport()
        val rtTwo = FileTtsPluginRuntime(recTwo)
        val pTwo = rtTwo.registerFromBytes(FilePluginSource.LOCAL, "two.json", twoAllowedV1.toByteArray(Charsets.UTF_8))
        try {
            rtTwo.reloadFromBytes(pTwo.currentSnapshot().pluginId, "two-switch.json", twoAllowedSwitchedV2.toByteArray(Charsets.UTF_8))
            fail("Expected request target switch inside initial allowedTargets to be rejected")
        } catch (expected: FileTtsPluginException) {
            assertTrue(expected.message!!.contains("重新授权"))
        }
        assertEquals(1L, pTwo.currentSnapshot().revision)
        assertEquals(0, recTwo.calls.get())
    }

    @Test
    fun contentTypeAndResponseMimeAndWavChunkIdNeverLeakThroughSummariesOrErrors() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val mark = "synthetic-test-value-123456"
        val prefix16 = mark.substring(0, 16)
        val upperPrefix = prefix16.uppercase()

        // 1. Parse-time rejection for templated or non-JSON / parameterized Content-Type header.
        val badContentTypeManifests = listOf(
            "secret template in Content-Type" to v1.replace("\"Authorization\": \"Bearer ", "\"Content-Type\": \"application/json; key="),
            "non-json static Content-Type" to v1.replace("\"X-Template-Version\": \"v1\"", "\"Content-Type\": \"text/plain\""),
            "extra parameter in static Content-Type" to v1.replace("\"X-Template-Version\": \"v1\"", "\"Content-Type\": \"application/json; key=custom\"")
        )
        for ((label, badJson) in badContentTypeManifests) {
            try {
                FileTtsManifestParser.parse(badJson)
                fail("Expected parse rejection for $label")
            } catch (expected: FileTtsPluginException) {
                assertFalse(expected.message!!.contains(mark))
                assertFalse(expected.message!!.contains("custom"))
            }
        }

        // Static application/json; charset=utf-8 is accepted and safe in summary.
        val validStaticCt = v1.replace("\"X-Template-Version\": \"v1\"", "\"Content-Type\": \"application/json; charset=utf-8\"")
        val staticRec = RecordingTransport()
        val staticProvider = FileTtsPluginRuntime(staticRec)
            .registerFromBytes(FilePluginSource.LOCAL, "static-ct.json", validStaticCt.toByteArray(Charsets.UTF_8))
        staticProvider.onConfigChanged(mapOf("apiKey" to mark))
        staticProvider.synthesize(
            TtsSynthesisRequest("s-ct", staticProvider.descriptor.engineCode, staticProvider.builtInSpeakers().first().code, text = "hi"),
            TtsCancellationSignal()
        )
        assertFalse(staticRec.lastRequest!!.toString().contains(mark))
        assertFalse(staticRec.lastRequest!!.toString().contains("application/json"))

        // 2. Direct object construction summaries omit contentType completely.
        val directReq = FilePluginHttpRequest(
            url = "https://[2001:db8::1]:8443/v1/synthesize?k=$mark",
            method = "POST",
            headers = mapOf("X-Tok" to mark),
            body = mark.toByteArray(Charsets.UTF_8),
            contentType = "application/json; key=$mark"
        )
        val directResp = FilePluginHttpResponse(
            code = 200,
            headers = mapOf("Content-Type" to listOf("application/$prefix16")),
            body = ByteArray(1),
            contentType = "application/$prefix16"
        )
        assertFalse(directReq.toString().contains(mark))
        assertFalse(directReq.toString().contains(prefix16))
        assertTrue(directReq.toString().contains("https://[2001:db8::1]:8443/v1/synthesize"))
        assertFalse(directResp.toString().contains(prefix16))
        assertFalse(directResp.toString().contains("application/"))

        // 3. Response MIME leaking truncated or uppercase marker never surfaces via provider exceptions.
        for (hostileMime in listOf("application/$prefix16", "APPLICATION/$upperPrefix", "text/$prefix16")) {
            val customTransport = object : FilePluginHttpTransport {
                override val enforcesNoRedirects = true
                override val enforcesStreamingResponseLimit = true
                override val enforcesSingleAttempt = true
                override val enforcesStrictHttps = true
                override fun execute(
                    request: FilePluginHttpRequest,
                    maxResponseBytes: Int,
                    cancellation: TtsCancellationSignal
                ): FilePluginHttpResponse = FilePluginHttpResponse(
                    code = 200,
                    headers = mapOf("Content-Type" to listOf(hostileMime)),
                    body = FileTtsTestFixtures.taggedWav(43),
                    contentType = hostileMime
                )
            }
            val pMime = FileTtsPluginRuntime(customTransport)
                .registerFromBytes(FilePluginSource.LOCAL, "mime.json", v1.toByteArray(Charsets.UTF_8))
            pMime.onConfigChanged(mapOf("apiKey" to mark))
            try {
                pMime.synthesize(
                    TtsSynthesisRequest("m1", pMime.descriptor.engineCode, pMime.builtInSpeakers().first().code, text = "hi"),
                    TtsCancellationSignal()
                )
                fail("Expected hostile MIME rejection for $hostileMime")
            } catch (expected: FileTtsPluginException) {
                assertNull(expected.cause)
                assertTrue(expected.suppressed.isEmpty())
                val dump = expected.stackTraceToString()
                assertFalse(dump.contains(mark))
                assertFalse(dump.contains(prefix16))
                assertFalse(dump.contains(upperPrefix))
                assertFalse(dump.lowercase().contains(prefix16.lowercase()))
            }
        }

        // 4. WAV chunk ID containing synthetic tag is omitted from validation error messages.
        val badChunkWav = FileTtsTestFixtures.taggedWav(43, frames = 64).copyOf()
        // Replace "data" chunk id with synthetic 4-byte id "M1K9" and declare oversized length.
        "M1K9".toByteArray(Charsets.US_ASCII).copyInto(badChunkWav, 36)
        badChunkWav[40] = 0xFF.toByte()
        badChunkWav[41] = 0x7F.toByte()
        try {
            FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), badChunkWav, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            )
            fail("Expected truncated WAV chunk rejection")
        } catch (expected: FileTtsPluginException) {
            assertFalse("WAV error must not echo raw chunk id", expected.message!!.contains("M1K9"))
        }
    }

    @Test
    fun retypingOrdinaryConfigFieldRejectsReloadWithoutLockingSubsequentEdits() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val v2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
        val mark = "synthetic-test-value-123456"
        val rec = RecordingTransport()
        val rt = FileTtsPluginRuntime(rec)
        val p = rt.registerFromBytes(FilePluginSource.LOCAL, "v1.json", v1.toByteArray(Charsets.UTF_8))
        val id = p.currentSnapshot().pluginId
        val digestV1 = p.currentSnapshot().contentSha256
        p.onConfigChanged(mapOf("apiKey" to mark, "profile" to "keep-me"))

        // 1. Retype ordinary field profile TEXT -> MULTILINE must be rejected and preserve V1 state.
        val retyped = v2.replace("\"TEXT\"", "\"MULTILINE\"")
        try {
            rt.reloadFromBytes(id, "retype.json", retyped.toByteArray(Charsets.UTF_8))
            fail("Expected retype reload to be rejected")
        } catch (expected: FileTtsPluginException) {
            assertTrue(expected.message!!.contains("重新授权"))
            assertTrue(expected.message!!.contains("profile"))
        }
        assertEquals(1L, p.currentSnapshot().revision)
        assertEquals(digestV1, p.currentSnapshot().contentSha256)
        p.synthesize(
            TtsSynthesisRequest("r1", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
            TtsCancellationSignal()
        )
        assertTrue(rec.lastRequest!!.url.contains("/v1/"))
        assertEquals("keep-me", JsonParser.parseString(String(rec.lastRequest!!.body!!, Charsets.UTF_8)).asJsonObject.get("profile").asString)

        // 2. Subsequent valid V2 edit (still TEXT, path /v2/) MUST succeed and keep profile config.
        val snapV2 = rt.reloadFromBytes(id, "v2.json", v2.toByteArray(Charsets.UTF_8))
        assertEquals(2L, snapV2.revision)
        assertNotEquals(digestV1, snapV2.contentSha256)
        p.synthesize(
            TtsSynthesisRequest("r2", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
            TtsCancellationSignal()
        )
        assertTrue(rec.lastRequest!!.url.contains("/v2/"))
        assertEquals("keep-me", JsonParser.parseString(String(rec.lastRequest!!.body!!, Charsets.UTF_8)).asJsonObject.get("profile").asString)

        // 3. Another valid edit V3 (path /v3/) MUST also succeed (not locked by earlier rejected retype).
        val v3 = v2.replace("/v2/", "/v3/")
        val snapV3 = rt.reloadFromBytes(id, "v3.json", v3.toByteArray(Charsets.UTF_8))
        assertEquals(3L, snapV3.revision)
        assertNotEquals(snapV2.contentSha256, snapV3.contentSha256)
        p.synthesize(
            TtsSynthesisRequest("r3", p.descriptor.engineCode, p.builtInSpeakers().first().code, text = "hi"),
            TtsCancellationSignal()
        )
        assertTrue(rec.lastRequest!!.url.contains("/v3/"))
        assertEquals("keep-me", JsonParser.parseString(String(rec.lastRequest!!.body!!, Charsets.UTF_8)).asJsonObject.get("profile").asString)
    }

    @Test
    fun singlePlaceholderNumberAndBooleanEnforceTemplateBudgetBeforeParsing() {
        val base = FileTtsTestFixtures.loadResourceText("example-post-v1.json")

        fun runCase(type: String, value: String, limits: FileTtsRenderLimits = FileTtsRenderLimits(maxTemplateExpandedBytes = 32)): Pair<Int, FilePluginHttpRequest?> {
            val rec = RecordingTransport()
            val rt = FileTtsPluginRuntime(rec, renderLimits = limits)
            val json = base.replace("\"TEXT\"", "\"$type\"")
            val p = rt.registerFromBytes(FilePluginSource.LOCAL, "budget-$type.json", json.toByteArray(Charsets.UTF_8))
            val req = TtsSynthesisRequest(
                requestId = "b-$type-${value.length}",
                engineCode = p.descriptor.engineCode,
                speakerCode = p.builtInSpeakers().first().code,
                text = "hi",
                engineConfig = mapOf("apiKey" to "dummy", "profile" to value)
            )
            try {
                p.synthesize(req, TtsCancellationSignal())
            } catch (_: FileTtsPluginException) {
                // rejected by budget
            }
            return rec.calls.get() to rec.lastRequest
        }

        // TEXT: 32 passes (1 call), 33 fails (0 calls).
        assertEquals(1, runCase("TEXT", "1".repeat(32)).first)
        assertEquals(0, runCase("TEXT", "1".repeat(33)).first)

        // NUMBER: 32 passes as JSON number, 33 fails BEFORE BigDecimal parsing (0 calls).
        val (numOkCalls, numOkReq) = runCase("NUMBER", "1".repeat(32))
        assertEquals(1, numOkCalls)
        val numNode = JsonParser.parseString(String(numOkReq!!.body!!, Charsets.UTF_8)).asJsonObject.get("profile")
        assertTrue("NUMBER field must serialize as JSON number", numNode.isJsonPrimitive && numNode.asJsonPrimitive.isNumber)
        assertEquals(0, runCase("NUMBER", "1".repeat(33)).first)

        // NUMBER exceeding 64-char legal numeric cap even under larger template budget -> rejected (0 calls).
        assertEquals(0, runCase("NUMBER", "9".repeat(65), FileTtsRenderLimits(maxTemplateExpandedBytes = 128)).first)

        // BOOLEAN with leading whitespace: 32 passes as JSON true, 33 fails BEFORE trim/lowercase (0 calls).
        val (boolOkCalls, boolOkReq) = runCase("BOOLEAN", " ".repeat(28) + "true")
        assertEquals(1, boolOkCalls)
        val boolNode = JsonParser.parseString(String(boolOkReq!!.body!!, Charsets.UTF_8)).asJsonObject.get("profile")
        assertTrue("BOOLEAN field must serialize as JSON boolean", boolNode.isJsonPrimitive && boolNode.asJsonPrimitive.isBoolean)
        assertTrue(boolNode.asBoolean)
        assertEquals(0, runCase("BOOLEAN", " ".repeat(29) + "true").first)
    }
}
