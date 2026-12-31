package io.legado.app.help.readaloud.plugin.file

import com.google.gson.JsonParser
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsSynthesisRequest
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files
import java.util.AbstractMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class FileTtsEndToEndAndHotReloadTest {

    @Test
    fun singleJsonAndLtpHotReloadV1ToV2ToBrokenV3ToNoEocdArchiveToValidLtpPreservesBinding() {
        val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
        val tempDir = Files.createTempDirectory("tts-file-g2").toFile()
        try {
            val origin = "https://127.0.0.1:${server.port}"
            val v1Json = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-post-v1.json"),
                origin
            )
            val v2Json = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-post-v2.json"),
                origin
            )
            val brokenV3Json = FileTtsTestFixtures.loadResourceText("example-broken-v3.json")

            val pluginJsonFile = tempDir.resolve("plugin.json")
            val pluginLtpFile = tempDir.resolve("plugin.ltp")
            val badLtpFile = tempDir.resolve("truncated.ltp")
            pluginJsonFile.writeText(v1Json, Charsets.UTF_8)

            val wavA = FileTtsTestFixtures.taggedWav(1111)
            val wavB = FileTtsTestFixtures.taggedWav(2222)
            val wavLtp = FileTtsTestFixtures.taggedWav(3333)
            val pcmA = (FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), wavA, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            ) as TtsAudioData.Pcm16Mono).bytes
            val pcmB = (FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), wavB, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            ) as TtsAudioData.Pcm16Mono).bytes
            val pcmLtp = (FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), wavLtp, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            ) as TtsAudioData.Pcm16Mono).bytes

            val runtime = FileTtsPluginRuntime(transport)
            val provider = runtime.registerFromFile(FilePluginSource.LOCAL, pluginJsonFile)
            val pluginId = provider.currentSnapshot().pluginId
            val engineCode = provider.currentSnapshot().engineId.canonicalEngineCode
            val speakerCode = provider.builtInSpeakers().first().code
            val digestV1 = provider.currentSnapshot().contentSha256

            // Save user config ONCE; must survive hot reloads.
            provider.onConfigChanged(mapOf("apiKey" to "sk-saved-secret", "profile" to "custom-profile"))

            // 1. Synthesize V1 from disk file.
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wavA)))
            val req = TtsSynthesisRequest(
                requestId = "reload-1",
                engineCode = engineCode,
                speakerCode = speakerCode,
                text = "第一段测试",
                speed = 1.1f
            )
            val out1 = provider.synthesize(req, TtsCancellationSignal()) as TtsAudioData.Pcm16Mono
            assertArrayEquals(pcmA, out1.bytes)
            val rec1 = server.takeRequest()
            assertEquals("/v1/synthesize", rec1.path)
            assertEquals("v1", rec1.getHeader("X-Template-Version"))
            assertEquals("Bearer sk-saved-secret", rec1.getHeader("Authorization"))
            val body1 = JsonParser.parseString(rec1.body.readUtf8()).asJsonObject
            assertEquals("example-tts-v1", body1.get("model").asString)
            assertEquals("custom-profile", body1.get("profile").asString)

            // 2. Overwrite SAME file on disk with same pluginId & same version V2 -> new request/audio, same binding & config.
            pluginJsonFile.writeText(v2Json, Charsets.UTF_8)
            val snapV2 = runtime.reloadFromFile(pluginId, pluginJsonFile)
            assertEquals(2L, snapV2.revision)
            assertEquals("1.0.0", snapV2.manifest.version)
            assertNotEquals(digestV1, snapV2.contentSha256)
            assertEquals(speakerCode, provider.builtInSpeakers().first().code)

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wavB)))
            val out2 = provider.synthesize(req.copy(requestId = "reload-2"), TtsCancellationSignal()) as TtsAudioData.Pcm16Mono
            assertArrayEquals(pcmB, out2.bytes)
            val rec2 = server.takeRequest()
            assertEquals("/v2/synthesize", rec2.path)
            assertEquals("v2", rec2.getHeader("X-Template-Version"))
            assertEquals("Bearer sk-saved-secret", rec2.getHeader("Authorization"))
            val body2 = JsonParser.parseString(rec2.body.readUtf8()).asJsonObject
            assertEquals("example-tts-v2", body2.get("model").asString)
            assertEquals("custom-profile", body2.get("profile").asString)
            assertEquals("第一段测试", body2.getAsJsonObject("input").get("text").asString)

            // 3. Overwrite SAME file on disk with broken V3 -> fails explicitly, keeps V2 snapshot & audio B & saved config intact.
            pluginJsonFile.writeText(brokenV3Json, Charsets.UTF_8)
            try {
                runtime.reloadFromFile(pluginId, pluginJsonFile)
                fail("Expected broken V3 reload to fail")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(2L, provider.currentSnapshot().revision)
            assertEquals(snapV2.contentSha256, provider.currentSnapshot().contentSha256)

            // 3b. R3: Different-content .ltp missing 22-byte EOCD MUST be rejected; V2 stays active.
            val v2bJson = v2Json.replace("/v2/synthesize", "/v2b/synthesize")
            val validV2bLtp = FileTtsTestFixtures.buildSingleManifestLtp(v2bJson)
            badLtpFile.writeBytes(validV2bLtp.copyOfRange(0, validV2bLtp.size - 22))
            try {
                runtime.reloadFromFile(pluginId, badLtpFile)
                fail("Expected truncated no-EOCD .ltp reload to fail")
            } catch (expected: FileTtsPluginException) {
                assertTrue(expected.message!!.contains("EOCD"))
            }
            assertEquals(2L, provider.currentSnapshot().revision)
            assertEquals(snapV2.contentSha256, provider.currentSnapshot().contentSha256)

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wavB)))
            val out3 = provider.synthesize(req.copy(requestId = "reload-3"), TtsCancellationSignal()) as TtsAudioData.Pcm16Mono
            assertArrayEquals(pcmB, out3.bytes)
            val rec3 = server.takeRequest()
            assertEquals("/v2/synthesize", rec3.path)
            assertEquals("v2", rec3.getHeader("X-Template-Version"))

            // 4. Write real .ltp archive on disk -> reload yields identical digest and speaker ID and synthesizes cleanly.
            pluginLtpFile.writeBytes(FileTtsTestFixtures.buildSingleManifestLtp(v2Json))
            val snapLtp = runtime.reloadFromFile(pluginId, pluginLtpFile)
            assertEquals(PackageContainerKind.LTP_ARCHIVE, snapLtp.containerKind)
            assertEquals(snapV2.contentSha256, snapLtp.contentSha256)
            assertEquals(speakerCode, provider.builtInSpeakers().first().code)

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wavLtp)))
            val out4 = provider.synthesize(req.copy(requestId = "reload-4"), TtsCancellationSignal()) as TtsAudioData.Pcm16Mono
            assertArrayEquals(pcmLtp, out4.bytes)
        } finally {
            tempDir.deleteRecursively()
            server.shutdown()
        }
    }

    @Test
    fun snapshotAndManifestCollectionsAreDeeplyFrozenAndConcurrentReloadPinsSnapshots() {
        val v1 = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val v2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")

        val enteredV1 = CountDownLatch(1)
        val releaseV1 = CountDownLatch(1)
        val urls = java.util.Collections.synchronizedList(ArrayList<String>())
        val headerCounts = java.util.Collections.synchronizedList(ArrayList<Int>())
        val fakeTransport = object : FilePluginHttpTransport {
            override val enforcesNoRedirects = true
            override val enforcesStreamingResponseLimit = true
            override val enforcesSingleAttempt = true
            override val enforcesStrictHttps = true
            override fun execute(
                request: FilePluginHttpRequest,
                maxResponseBytes: Int,
                cancellation: TtsCancellationSignal
            ): FilePluginHttpResponse {
                urls.add(request.url)
                headerCounts.add(request.headers.size)
                if (request.url.contains("/v1/")) {
                    enteredV1.countDown()
                    awaitLatch(releaseV1)
                }
                return FilePluginHttpResponse(200, emptyMap(), FileTtsTestFixtures.taggedWav(555), "audio/wav")
            }
        }

        val runtime = FileTtsPluginRuntime(fakeTransport)
        val provider = runtime.registerFromBytes(FilePluginSource.LOCAL, "freeze.json", v1.toByteArray(Charsets.UTF_8))
        val snap = provider.currentSnapshot()

        @Suppress("UNCHECKED_CAST")
        val mutationAttempts: List<() -> Unit> = listOf(
            { (snap.manifest.request.headers as MutableMap<String, CompiledTemplate>).clear() },
            { (snap.manifest.request.query as MutableMap<String, CompiledTemplate>).clear() },
            { ((snap.manifest.request.jsonBody as JsonTemplateNode.ObjectNode).entries as MutableMap<String, JsonTemplateNode>).clear() },
            { (snap.manifest.request.headers.values.first().segments as MutableList<TemplateSegment>).clear() },
            { (snap.manifest.allowedTargets as MutableList<FileTtsAllowedTarget>).clear() },
            { (snap.manifest.configFields as MutableList<FileTtsConfigFieldSpec>).clear() },
            { (snap.manifest.speakers as MutableList<FileTtsSpeakerSpec>).clear() },
            { (snap.descriptor.configFields as MutableList<Any>).clear() },
            { (provider.richConfigFields() as MutableList<Any>).clear() },
            { (provider.builtInSpeakers() as MutableList<Any>).clear() },
            { (provider.builtInSpeakers().first().tags as MutableList<String>).clear() },
            { (runtime.listSnapshots() as MutableList<FileTtsPluginSnapshot>).clear() }
        )
        for (attempt in mutationAttempts) {
            try {
                attempt()
                fail("Expected UnsupportedOperationException when mutating published snapshot")
            } catch (_: UnsupportedOperationException) {
                // expected
            }
        }

        // Concurrent V1 request pinned in transport continues on /v1/ while reload switches to /v2/.
        val pool = Executors.newFixedThreadPool(1)
        try {
            val fOld = pool.submit {
                provider.synthesize(
                    TtsSynthesisRequest("old-v1", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "v1", engineConfig = mapOf("apiKey" to "k")),
                    TtsCancellationSignal()
                )
            }
            awaitLatch(enteredV1)
            runtime.reloadFromBytes(snap.pluginId, "v2.json", v2.toByteArray(Charsets.UTF_8))
            provider.synthesize(
                TtsSynthesisRequest("new-v2", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "v2", engineConfig = mapOf("apiKey" to "k")),
                TtsCancellationSignal()
            )
            releaseV1.countDown()
            fOld.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        assertEquals(2, headerCounts.size)
        assertTrue(headerCounts.all { it == 2 })
        assertTrue(urls.any { it.contains("/v1/") })
        assertTrue(urls.any { it.contains("/v2/") })
        assertEquals(2L, provider.currentSnapshot().revision)
    }

    @Test
    fun getQuerySynthesisOverHttpsReturnsWav() {
        val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
        try {
            val origin = "https://127.0.0.1:${server.port}"
            val getJson = FileTtsTestFixtures.rewriteTargetOrigin(
                FileTtsTestFixtures.loadResourceText("example-get-v1.json"),
                origin
            )
            val wav = FileTtsTestFixtures.taggedWav(2345, frames = 64, sampleRate = 24_000)
            val expectedPcm = (FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), wav, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            ) as TtsAudioData.Pcm16Mono).bytes

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wav)))

            val runtime = FileTtsPluginRuntime(transport)
            val provider = runtime.registerFromBytes(FilePluginSource.SAMPLE, "get.json", getJson.toByteArray(Charsets.UTF_8))
            val audio = provider.synthesize(
                TtsSynthesisRequest(
                    requestId = "get-1",
                    engineCode = provider.currentSnapshot().engineId.canonicalEngineCode,
                    speakerCode = provider.builtInSpeakers().first().code,
                    text = "你好 & 世界? {{config.token}}",
                    speed = 1.2f,
                    emotionTag = "calm",
                    engineConfig = mapOf("token" to "tok-secret")
                ),
                TtsCancellationSignal()
            ) as TtsAudioData.Pcm16Mono

            assertEquals(24_000, audio.sampleRate)
            assertArrayEquals(expectedPcm, audio.bytes)
            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("tok-secret", recorded.getHeader("X-Auth-Token"))
            assertFalse("Secret must not appear in URL", recorded.path!!.contains("tok-secret"))
            assertEquals("你好 & 世界? {{config.token}}", recorded.requestUrl!!.queryParameter("text"))
            assertEquals("1.2", recorded.requestUrl!!.queryParameter("speed"))
            assertEquals("calm", recorded.requestUrl!!.queryParameter("emotion"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellationDuringConfigReadAndInFlightAndRetryIsolation() {
        val rawJson = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val wavA = FileTtsTestFixtures.taggedWav(111)
        val wavB = FileTtsTestFixtures.taggedWav(222)
        val wavRetry = FileTtsTestFixtures.taggedWav(444)

        val aEntered = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val bEntered = CountDownLatch(1)
        val releaseB = CountDownLatch(1)
        val attempt1SignalRef = AtomicReference<TtsCancellationSignal?>()
        val transportCalls = AtomicInteger(0)

        val fakeTransport = object : FilePluginHttpTransport {
            override val enforcesNoRedirects = true
            override val enforcesStreamingResponseLimit = true
            override val enforcesSingleAttempt = true
            override val enforcesStrictHttps = true
            override fun execute(
                request: FilePluginHttpRequest,
                maxResponseBytes: Int,
                cancellation: TtsCancellationSignal
            ): FilePluginHttpResponse {
                val n = transportCalls.incrementAndGet()
                val bodyStr = request.body?.toString(Charsets.UTF_8).orEmpty()
                return when {
                    bodyStr.contains("REQ_A") -> {
                        aEntered.countDown()
                        awaitLatch(releaseA)
                        cancellation.throwIfCancelled()
                        FilePluginHttpResponse(200, emptyMap(), wavA, "audio/wav")
                    }
                    bodyStr.contains("REQ_B") -> {
                        bEntered.countDown()
                        awaitLatch(releaseB)
                        cancellation.throwIfCancelled()
                        FilePluginHttpResponse(200, emptyMap(), wavB, "audio/wav")
                    }
                    bodyStr.contains("REQ_RETRY") -> {
                        if (n == 3) {
                            attempt1SignalRef.set(cancellation)
                            FilePluginHttpResponse(500, emptyMap(), "temp error".toByteArray(), "text/plain")
                        } else {
                            assertFalse(cancellation.isCancelled)
                            FilePluginHttpResponse(200, emptyMap(), wavRetry, "audio/wav")
                        }
                    }
                    else -> error("unexpected payload: $bodyStr")
                }
            }
        }

        val runtime = FileTtsPluginRuntime(fakeTransport)
        val provider = runtime.registerFromBytes(FilePluginSource.LOCAL, "iso.json", rawJson.toByteArray(Charsets.UTF_8))
        val engineCode = provider.currentSnapshot().engineId.canonicalEngineCode
        val speakerCode = provider.builtInSpeakers().first().code
        val cfg = mapOf("apiKey" to "sk-test")

        // 0. R4 / G2Audit: cancel(requestId) fired while traversing request.engineConfig MUST result in 0 transport calls,
        // without affecting a concurrent request B.
        val cfgEnteredA = CountDownLatch(1)
        val cfgReleaseA = CountDownLatch(1)
        val poolCfg = Executors.newFixedThreadPool(2)
        try {
            val lazyCfgA = object : AbstractMap<String, String>() {
                override val entries: MutableSet<MutableMap.MutableEntry<String, String>>
                    get() {
                        cfgEnteredA.countDown()
                        awaitLatch(cfgReleaseA)
                        return mutableSetOf()
                    }
            }
            val fCfgA = poolCfg.submit<Throwable?> {
                try {
                    provider.synthesize(
                        TtsSynthesisRequest("cfg-a", engineCode, speakerCode, text = "REQ_CFG_A", engineConfig = lazyCfgA),
                        TtsCancellationSignal()
                    )
                    null
                } catch (t: Throwable) {
                    t
                }
            }
            awaitLatch(cfgEnteredA)
            provider.cancel("cfg-a")
            cfgReleaseA.countDown()
            assertTrue(fCfgA.get(5, TimeUnit.SECONDS) is TtsPluginCancelledException)
            assertEquals("Cancel during config read must make 0 transport calls", 0, transportCalls.get())
        } finally {
            poolCfg.shutdownNow()
        }

        // 1. Pre-cancelled signal makes 0 transport calls.
        val preSig = TtsCancellationSignal().apply { cancel() }
        try {
            provider.synthesize(
                TtsSynthesisRequest("pre", engineCode, speakerCode, text = "REQ_PRE", engineConfig = cfg),
                preSig
            )
            fail("Expected pre-cancelled exception")
        } catch (_: TtsPluginCancelledException) {
            // expected
        }
        assertEquals(0, transportCalls.get())

        // 2. Cancelling in-flight A does NOT cancel concurrent B.
        val pool = Executors.newFixedThreadPool(2)
        try {
            val sigA = TtsCancellationSignal()
            val sigB = TtsCancellationSignal()
            val fA = pool.submit<Throwable?> {
                try {
                    provider.synthesize(
                        TtsSynthesisRequest("req-A", engineCode, speakerCode, text = "REQ_A", engineConfig = cfg),
                        sigA
                    )
                    null
                } catch (t: Throwable) {
                    t
                }
            }
            val fB = pool.submit<TtsAudioData> {
                provider.synthesize(
                    TtsSynthesisRequest("req-B", engineCode, speakerCode, text = "REQ_B", engineConfig = cfg),
                    sigB
                )
            }
            awaitLatch(aEntered)
            awaitLatch(bEntered)

            provider.cancel("req-A")
            releaseA.countDown()
            releaseB.countDown()

            assertTrue(fA.get(5, TimeUnit.SECONDS) is TtsPluginCancelledException)
            val audioB = fB.get(5, TimeUnit.SECONDS) as TtsAudioData.Pcm16Mono
            val expectedB = (FileTtsAudioValidator.validateResponse(
                FilePluginHttpResponse(200, emptyMap(), wavB, "audio/wav"),
                FileTtsResponseSpec("audio/wav", 65536),
                emptyList()
            ) as TtsAudioData.Pcm16Mono).bytes
            assertArrayEquals(expectedB, audioB.bytes)
        } finally {
            pool.shutdownNow()
        }

        // 3. Same requestId retry: attempt 1 makes exactly 1 call (no hidden retry); attempt 2 succeeds isolated.
        val sharedReq = TtsSynthesisRequest("same-id", engineCode, speakerCode, text = "REQ_RETRY", engineConfig = cfg)
        val sharedSig = TtsCancellationSignal()
        try {
            provider.synthesize(sharedReq, sharedSig)
            fail("Expected retryable HTTP 500")
        } catch (expected: TtsPluginException) {
            assertTrue(expected.retryable)
        }
        assertEquals(3, transportCalls.get())
        attempt1SignalRef.get()!!.cancel()
        val retryAudio = provider.synthesize(sharedReq, sharedSig) as TtsAudioData.Pcm16Mono
        val expectedRetry = (FileTtsAudioValidator.validateResponse(
            FilePluginHttpResponse(200, emptyMap(), wavRetry, "audio/wav"),
            FileTtsResponseSpec("audio/wav", 65536),
            emptyList()
        ) as TtsAudioData.Pcm16Mono).bytes
        assertArrayEquals(expectedRetry, retryAudio.bytes)
        assertEquals(4, transportCalls.get())
    }

    @Test
    fun postResponseCancelAndRealOkHttpCancelAndReleaseIsolation() {
        val rawJson = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val wavOk = FileTtsTestFixtures.taggedWav(777)
        val calls = AtomicInteger(0)
        val providerRef = AtomicReference<FileTtsEngineProvider?>()

        // 1. Post-response / pre-return cancel.
        val postCancelTransport = object : FilePluginHttpTransport {
            override val enforcesNoRedirects = true
            override val enforcesStreamingResponseLimit = true
            override val enforcesSingleAttempt = true
            override val enforcesStrictHttps = true
            override fun execute(
                request: FilePluginHttpRequest,
                maxResponseBytes: Int,
                cancellation: TtsCancellationSignal
            ): FilePluginHttpResponse {
                calls.incrementAndGet()
                providerRef.get()!!.cancel("post-cancel")
                return FilePluginHttpResponse(200, emptyMap(), wavOk, "audio/wav")
            }
        }
        val postCancelProvider = FileTtsPluginRuntime(postCancelTransport)
            .registerFromBytes(FilePluginSource.LOCAL, "post.json", rawJson.toByteArray(Charsets.UTF_8))
        providerRef.set(postCancelProvider)
        val postEngine = postCancelProvider.currentSnapshot().engineId.canonicalEngineCode
        val postSpeaker = postCancelProvider.builtInSpeakers().first().code
        try {
            postCancelProvider.synthesize(
                TtsSynthesisRequest("post-cancel", postEngine, postSpeaker, text = "hello", engineConfig = mapOf("apiKey" to "sk-post")),
                TtsCancellationSignal()
            )
            fail("Expected TtsPluginCancelledException when cancelled after transport returned 200")
        } catch (_: TtsPluginCancelledException) {
            // expected
        }
        assertEquals(1, calls.get())

        // 2. release() rejects further calls with 0 transport invocations and reports unhealthy.
        postCancelProvider.release()
        assertFalse(postCancelProvider.checkHealth(mapOf("apiKey" to "sk-post"), null, TtsCancellationSignal()).ok)
        try {
            postCancelProvider.synthesize(
                TtsSynthesisRequest("after-release", postEngine, postSpeaker, text = "hello", engineConfig = mapOf("apiKey" to "sk-post")),
                TtsCancellationSignal()
            )
            fail("Expected TtsPluginCancelledException after release")
        } catch (_: TtsPluginCancelledException) {
            // expected
        }
        assertEquals(1, calls.get())

        // 3. Real OkHttp in-flight cancel aborts delayed request A promptly while concurrent B succeeds.
        val (server, transport) = FileTtsTestFixtures.createHttpsMockServer()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val origin = "https://127.0.0.1:${server.port}"
            val localJson = FileTtsTestFixtures.rewriteTargetOrigin(rawJson, origin)
            val provider = FileTtsPluginRuntime(transport)
                .registerFromBytes(FilePluginSource.LOCAL, "okhttp-cancel.json", localJson.toByteArray(Charsets.UTF_8))
            val engineCode = provider.currentSnapshot().engineId.canonicalEngineCode
            val speakerCode = provider.builtInSpeakers().first().code
            val cfg = mapOf("apiKey" to "sk-live")

            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val body = request.body.readUtf8()
                    return if (body.contains("SLOW_REQ_A")) {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "audio/wav")
                            .setBodyDelay(5, TimeUnit.SECONDS)
                            .setBody(Buffer().write(wavOk))
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "audio/wav")
                            .setBody(Buffer().write(wavOk))
                    }
                }
            }

            val startNs = System.nanoTime()
            val fA = pool.submit<Throwable?> {
                try {
                    provider.synthesize(
                        TtsSynthesisRequest("ok-cancel-a", engineCode, speakerCode, text = "SLOW_REQ_A", engineConfig = cfg),
                        TtsCancellationSignal()
                    )
                    null
                } catch (t: Throwable) {
                    t
                }
            }
            val fB = pool.submit<TtsAudioData> {
                provider.synthesize(
                    TtsSynthesisRequest("ok-fast-b", engineCode, speakerCode, text = "FAST_REQ_B", engineConfig = cfg),
                    TtsCancellationSignal()
                )
            }
            Thread.sleep(150)
            provider.cancel("ok-cancel-a")

            val resultA = fA.get(3, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertTrue("Expected TtsPluginCancelledException for slow A, got: $resultA", resultA is TtsPluginCancelledException)
            assertTrue("OkHttp cancel should abort well before 5s delay (took ${elapsedMs}ms)", elapsedMs < 3_000L)
            assertTrue(fB.get(3, TimeUnit.SECONDS) is TtsAudioData.Pcm16Mono)
        } finally {
            pool.shutdownNow()
            server.shutdown()
        }
    }

    private fun awaitLatch(latch: CountDownLatch) {
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw AssertionError("Timed out waiting for synchronization barrier")
        }
    }
}
