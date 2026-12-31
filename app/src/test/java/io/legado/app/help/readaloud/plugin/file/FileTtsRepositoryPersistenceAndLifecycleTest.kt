package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class FileTtsRepositoryPersistenceAndLifecycleTest {

    private val origin = "https://127.0.0.1:8443"
    private val altOrigin = "https://127.0.0.1:9443"

    private class FakeCountingTransport(
        private val responder: (FilePluginHttpRequest, TtsCancellationSignal) -> FilePluginHttpResponse
    ) : FilePluginHttpTransport {
        override val enforcesNoRedirects: Boolean = true
        override val enforcesStreamingResponseLimit: Boolean = true
        override val enforcesSingleAttempt: Boolean = true
        override val enforcesStrictHttps: Boolean = true

        val calls = AtomicInteger(0)
        @Volatile var lastRequest: FilePluginHttpRequest? = null

        override fun execute(
            request: FilePluginHttpRequest,
            maxResponseBytes: Int,
            cancellation: TtsCancellationSignal
        ): FilePluginHttpResponse {
            calls.incrementAndGet()
            lastRequest = request
            cancellation.throwIfCancelled()
            return responder(request, cancellation)
        }
    }

    private class OneShotInputStream(private val data: ByteArray) : InputStream() {
        private var pos = 0
        private var closed = false
        var readCalls = 0
        var resetAttempts = 0

        override fun read(): Int {
            check(!closed) { "stream already closed" }
            readCalls++
            return if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            check(!closed) { "stream already closed" }
            readCalls++
            if (pos >= data.size) return -1
            val count = minOf(len, data.size - pos)
            data.copyInto(b, off, pos, pos + count)
            pos += count
            return count
        }

        override fun markSupported(): Boolean = false

        override fun reset() {
            resetAttempts++
            throw IllegalStateException("one-shot stream cannot be reset")
        }

        override fun close() {
            closed = true
        }
    }

    private class FaultInjectingStoragePort(
        private val delegate: FileTtsStoragePort = DefaultFileTtsStoragePort()
    ) : FileTtsStoragePort by delegate {
        @Volatile var onWriteAtomic: ((File, ByteArray, String) -> Unit)? = null
        @Volatile var onCommitIndexAtomic: ((File, File, File, ByteArray, String, ByteArray, String) -> Unit)? = null

        override fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String) {
            onWriteAtomic?.invoke(target, bytes, expectedSha256)
            delegate.writeAtomic(target, bytes, expectedSha256)
        }

        override fun commitIndexAtomic(
            indexFile: File,
            mirrorFile: File,
            ledgerFile: File,
            indexBytes: ByteArray,
            indexSha256: String,
            ledgerBytes: ByteArray,
            ledgerSha256: String
        ) {
            onCommitIndexAtomic?.invoke(indexFile, mirrorFile, ledgerFile, indexBytes, indexSha256, ledgerBytes, ledgerSha256)
            delegate.commitIndexAtomic(indexFile, mirrorFile, ledgerFile, indexBytes, indexSha256, ledgerBytes, ledgerSha256)
        }
    }

    private fun expectedPcm(wav: ByteArray): ByteArray =
        (FileTtsAudioValidator.validateResponse(
            FilePluginHttpResponse(200, emptyMap(), wav, "audio/wav"),
            FileTtsResponseSpec("audio/wav", 65536),
            emptyList()
        ) as TtsAudioData.Pcm16Mono).bytes

    private fun v1Json(
        pluginId: String = "example.http.tts",
        engineId: String = "standard",
        version: String = "1.0.0",
        targetOrigin: String = origin,
        allowedTargets: List<String> = listOf(origin),
        path: String = "/v1/synthesize",
        headerVersion: String = "v1",
        model: String = "example-tts-v1",
        includeHeroSpeaker: Boolean = true,
        configFieldsJson: String? = null,
        secretHeaderName: String = "Authorization",
        secretHeaderValue: String = "Bearer {{config.apiKey}}",
        includeSecretHeader: Boolean = true
    ): String {
        val allowedJson = allowedTargets.joinToString(",") { "\"$it\"" }
        val speakers = buildList {
            add(
                """
                {
                  "id": "narrator_a",
                  "name": "旁白 A",
                  "param": "voice_a",
                  "locale": "zh-CN",
                  "sampleRate": 24000
                }
                """.trimIndent()
            )
            if (includeHeroSpeaker) {
                add(
                    """
                    {
                      "id": "hero_b",
                      "name": "主角 B",
                      "param": "voice_b",
                      "locale": "zh-CN",
                      "sampleRate": 24000
                    }
                    """.trimIndent()
                )
            }
        }.joinToString(",")
        val cfgJson = configFieldsJson ?: """
            [
              { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
              { "key": "profile", "label": "合成档案", "type": "TEXT", "defaultValue": "v1-default" }
            ]
        """.trimIndent()
        val secretHeader = if (includeSecretHeader) {
            "\"$secretHeaderName\": \"$secretHeaderValue\","
        } else {
            ""
        }
        return """
        {
          "schemaVersion": "legado.tts/v1",
          "runtime": "http-template",
          "pluginId": "$pluginId",
          "name": "测试 HTTP TTS",
          "version": "$version",
          "capabilities": ["http_synthesis"],
          "engine": {
            "id": "$engineId",
            "displayName": "测试语音",
            "mode": "online",
            "maxConcurrency": 2
          },
          "network": {
            "allowedTargets": [$allowedJson]
          },
          "configFields": $cfgJson,
          "speakers": [$speakers],
          "request": {
            "method": "POST",
            "url": "$targetOrigin$path",
            "connectTimeoutMs": 5000,
            "readTimeoutMs": 15000,
            "headers": {
              $secretHeader
              "X-Template-Version": "$headerVersion"
            },
            "jsonBody": {
              "model": "$model",
              "voice": "{{speaker.param}}",
              "text": "{{request.text}}",
              "speed": "{{request.speed}}"
            }
          },
          "response": {
            "format": "audio/wav",
            "maxBytes": 1048576
          }
        }
        """.trimIndent()
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("tts-file-g3a-").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertThrowsPluginException(messageHint: String? = null, block: () -> Unit): FileTtsPluginException {
        try {
            block()
            fail("Expected FileTtsPluginException${if (messageHint != null) " containing '$messageHint'" else ""}")
        } catch (e: FileTtsPluginException) {
            if (messageHint != null) {
                assertTrue(
                    "Expected message containing '$messageHint' but was: ${e.message}",
                    e.message?.contains(messageHint) == true
                )
            }
            return e
        }
        throw AssertionError("Unreachable")
    }

    @Test
    fun crossFormatJsonToLtpSameVersionUpdateBrokenV3RestartRollbackAndMonotonicGeneration() = withTempDir { dir ->
        val wavA = FileTtsTestFixtures.taggedWav(1111)
        val wavB = FileTtsTestFixtures.taggedWav(2222)
        val pcmA = expectedPcm(wavA)
        val pcmB = expectedPcm(wavB)
        val secretStore = InMemoryFileTtsSecretStore()

        val transport = FakeCountingTransport { req, _ ->
            val body = if (req.headers["X-Template-Version"] == "v2") wavB else wavA
            FilePluginHttpResponse(200, emptyMap(), body, "audio/wav")
        }

        val repo1 = FileTtsPluginRepository(dir, transport, secretStore)
        val v1Bytes = v1Json(version = "1.0.0", path = "/v1/synthesize", headerVersion = "v1").toByteArray(Charsets.UTF_8)
        val preflight1 = repo1.preflightImport(FilePluginSource.IMPORTED, "plugin-v1.json", ByteArrayInputStream(v1Bytes))
        assertEquals(FileTtsPreflightKind.FIRST_INSTALL, preflight1.kind)
        assertEquals(0, transport.calls.get())
        assertNull(repo1.getProvider(preflight1.pluginId))

        val state1 = repo1.applyImport(preflight1.createConfirmation())
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, state1.status)
        assertFalse(state1.hasPreviousVersion)
        val pluginId = state1.pluginId
        val engineCode = state1.engineId.canonicalEngineCode
        val speakerA = state1.speakerCodes.first { it.endsWith("#narrator_a") }
        val genV1 = state1.generation
        val shaV1 = state1.contentSha256

        repo1.putSecret(pluginId, "apiKey", "tok-alpha-1")
        val res1 = repo1.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "r-1", engineCode = engineCode, speakerCode = speakerA, text = "第一句"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmA, (res1.audio as TtsAudioData.Pcm16Mono).bytes)
        assertEquals(genV1, res1.cacheIdentity.generation)
        assertEquals(shaV1, res1.cacheIdentity.contentSha256)

        // Same pluginId, SAME version ("1.0.0"), switched from .json to .ltp with different template.
        val v2Ltp = FileTtsTestFixtures.buildSingleManifestLtp(
            v1Json(version = "1.0.0", path = "/v2/synthesize", headerVersion = "v2", model = "example-tts-v2")
        )
        val preflight2 = repo1.preflightImport(FilePluginSource.IMPORTED, "plugin-v2.ltp", ByteArrayInputStream(v2Ltp))
        assertEquals(FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE, preflight2.kind)
        assertEquals(genV1, preflight2.expectedGeneration)
        assertNotEquals(shaV1, preflight2.contentSha256)
        assertEquals(1, transport.calls.get())

        val state2 = repo1.applyImport(preflight2.createConfirmation())
        assertTrue(state2.hasPreviousVersion)
        assertEquals(PackageContainerKind.LTP_ARCHIVE, state2.containerKind)
        assertTrue(state2.generation > genV1)
        val genV2 = state2.generation
        val shaV2 = state2.contentSha256

        val res2 = repo1.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "r-2", engineCode = engineCode, speakerCode = speakerA, text = "第二句"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmB, (res2.audio as TtsAudioData.Pcm16Mono).bytes)
        assertEquals(genV2, res2.cacheIdentity.generation)
        assertEquals(shaV2, res2.cacheIdentity.contentSha256)

        // Broken V3 must fail in preflight without touching live B.
        val brokenV3 = FileTtsTestFixtures.loadResourceText("example-broken-v3.json").toByteArray(Charsets.UTF_8)
        assertThrowsPluginException {
            repo1.preflightImport(FilePluginSource.IMPORTED, "broken-v3.json", ByteArrayInputStream(brokenV3))
        }
        assertEquals(genV2, repo1.getPluginState(pluginId)!!.generation)
        assertEquals(2, transport.calls.get())

        // Simulated process restart: new repository instance on same directory.
        val repo2 = FileTtsPluginRepository(dir, transport, secretStore)
        val restartedState = repo2.getPluginState(pluginId)!!
        assertEquals(genV2, restartedState.generation)
        assertEquals(shaV2, restartedState.contentSha256)
        assertTrue(restartedState.hasPreviousVersion)
        assertEquals(speakerA, restartedState.speakerCodes.first { it.endsWith("#narrator_a") })

        val resRestartB = repo2.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "r-3", engineCode = engineCode, speakerCode = speakerA, text = "重启后"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmB, (resRestartB.audio as TtsAudioData.Pcm16Mono).bytes)
        assertEquals(genV2, resRestartB.cacheIdentity.generation)

        // Rollback to A allocates strictly higher monotonic generation.
        val rolledBack = repo2.rollback(pluginId, expectedGeneration = genV2)
        assertTrue(rolledBack.generation > genV2)
        assertFalse(rolledBack.hasPreviousVersion)
        assertEquals(shaV1, rolledBack.contentSha256)
        assertEquals(PackageContainerKind.SINGLE_JSON, rolledBack.containerKind)
        val genRollback = rolledBack.generation

        val resRollbackA = repo2.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "r-4", engineCode = engineCode, speakerCode = speakerA, text = "回滚后"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmA, (resRollbackA.audio as TtsAudioData.Pcm16Mono).bytes)
        assertEquals(genRollback, resRollbackA.cacheIdentity.generation)
        assertEquals(shaV1, resRollbackA.cacheIdentity.contentSha256)

        // Restart again: still A with monotonic genRollback and no previous version.
        val repo3 = FileTtsPluginRepository(dir, transport, secretStore)
        val afterRollbackRestart = repo3.getPluginState(pluginId)!!
        assertEquals(genRollback, afterRollbackRestart.generation)
        assertEquals(shaV1, afterRollbackRestart.contentSha256)
        assertFalse(afterRollbackRestart.hasPreviousVersion)
        assertThrowsPluginException("没有可回滚") {
            repo3.rollback(pluginId, genRollback)
        }
    }

    @Test
    fun preflightOneShotStreamZeroNetworkAndAllClassifications() = withTempDir { dir ->
        val transport = FakeCountingTransport { _, _ ->
            FilePluginHttpResponse(200, emptyMap(), FileTtsTestFixtures.taggedWav(999), "audio/wav")
        }
        val repo = FileTtsPluginRepository(dir, transport, InMemoryFileTtsSecretStore())
        val rawV1 = v1Json(version = "1.0.0").toByteArray(Charsets.UTF_8)

        val oneShot = OneShotInputStream(rawV1)
        val first = repo.preflightImport(FilePluginSource.LOCAL, "one-shot.json", oneShot)
        assertEquals(FileTtsPreflightKind.FIRST_INSTALL, first.kind)
        assertEquals(0, oneShot.resetAttempts)
        assertEquals(0, transport.calls.get())
        assertTrue(repo.listPluginStates().isEmpty())
        val applied = repo.applyImport(first.createConfirmation())
        assertEquals(1, repo.listPluginStates().size)

        // Duplicate exact content -> NO_OP_SAME_CONTENT (cannot apply)
        val dup = repo.preflightImport(FilePluginSource.LOCAL, "one-shot.json", ByteArrayInputStream(rawV1))
        assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, dup.kind)
        assertFalse(dup.canApply)
        assertThrowsPluginException { dup.createConfirmation() }

        // Same pluginId from different source -> CROSS_SOURCE_SAME_PLUGIN_ID (independent identity)
        val cross = repo.preflightImport(FilePluginSource.IMPORTED, "same-id.json", ByteArrayInputStream(rawV1))
        assertEquals(FileTtsPreflightKind.CROSS_SOURCE_SAME_PLUGIN_ID, cross.kind)
        assertTrue(cross.samePluginIdOtherSources.contains(FilePluginSource.LOCAL))
        val crossState = repo.applyImport(cross.createConfirmation())
        assertNotEquals(applied.pluginId, crossState.pluginId)
        assertEquals(2, repo.listPluginStates().size)

        // Version bumped compatible update -> COMPATIBLE_UPDATE
        val rawV2 = v1Json(version = "1.1.0", path = "/v2/synth", headerVersion = "v2").toByteArray(Charsets.UTF_8)
        val compat = repo.preflightImport(FilePluginSource.LOCAL, "v2.json", ByteArrayInputStream(rawV2))
        assertEquals(FileTtsPreflightKind.COMPATIBLE_UPDATE, compat.kind)
        repo.discardPreflight(compat.token)

        // Mismatched expected pluginId / engineId
        val wrongPlugin = repo.preflightImport(
            FilePluginSource.LOCAL,
            "v2.json",
            ByteArrayInputStream(rawV2),
            expectedPluginId = FilePluginId(FilePluginSource.LOCAL, "other.plugin")
        )
        assertEquals(FileTtsPreflightKind.PLUGIN_ID_MISMATCH, wrongPlugin.kind)
        assertFalse(wrongPlugin.canApply)

        val wrongEngine = repo.preflightImport(
            FilePluginSource.LOCAL,
            "v2.json",
            ByteArrayInputStream(rawV2),
            expectedEngineId = FileEngineId(applied.pluginId, "other_engine")
        )
        assertEquals(FileTtsPreflightKind.ENGINE_ID_MISMATCH, wrongEngine.kind)
        assertFalse(wrongEngine.canApply)

        assertEquals(0, transport.calls.get())
    }

    @Test
    fun confirmationBindingsStaleTokenAndSingleUseAreStrictlyEnforced() = withTempDir { dir ->
        val transport = FakeCountingTransport { _, _ ->
            FilePluginHttpResponse(200, emptyMap(), FileTtsTestFixtures.taggedWav(500), "audio/wav")
        }
        val repo = FileTtsPluginRepository(dir, transport, InMemoryFileTtsSecretStore())
        val rawV1 = v1Json(version = "1.0.0").toByteArray(Charsets.UTF_8)
        val p1 = repo.preflightImport(FilePluginSource.IMPORTED, "v1.json", ByteArrayInputStream(rawV1))
        val valid = p1.createConfirmation()

        // Tamper packageSha256 (consumes token -> rejected)
        val tamperedSha = FileTtsImportConfirmation(
            token = valid.token,
            source = valid.source,
            pluginId = valid.pluginId,
            engineId = valid.engineId,
            packageSha256 = "0".repeat(64),
            contentSha256 = valid.contentSha256,
            targetOrigin = valid.targetOrigin,
            allowedTargetOrigins = valid.allowedTargetOrigins,
            secretKeys = valid.secretKeys,
            secretHeaderBindings = valid.secretHeaderBindings,
            expectedGeneration = valid.expectedGeneration,
            allowReauthorization = false
        )
        assertThrowsPluginException("绑定信息") { repo.applyImport(tamperedSha) }
        // Replaying the same single-use token fails.
        assertThrowsPluginException("已被使用") { repo.applyImport(valid) }

        // Install V1 cleanly.
        val p1b = repo.preflightImport(FilePluginSource.IMPORTED, "v1.json", ByteArrayInputStream(rawV1))
        val s1 = repo.applyImport(p1b.createConfirmation())

        // Create TWO preflights against V1; apply first (V2), second becomes stale.
        val rawV2 = v1Json(version = "1.0.0", path = "/v2/s", headerVersion = "v2").toByteArray(Charsets.UTF_8)
        val rawV3 = v1Json(version = "1.0.0", path = "/v3/s", headerVersion = "v3").toByteArray(Charsets.UTF_8)
        val staleP = repo.preflightImport(FilePluginSource.IMPORTED, "v3.json", ByteArrayInputStream(rawV3))
        val winnerP = repo.preflightImport(FilePluginSource.IMPORTED, "v2.json", ByteArrayInputStream(rawV2))
        val s2 = repo.applyImport(winnerP.createConfirmation())
        assertTrue(s2.generation > s1.generation)
        assertThrowsPluginException("代次已变更") { repo.applyImport(staleP.createConfirmation()) }
        assertEquals(s2.contentSha256, repo.getPluginState(s1.pluginId)!!.contentSha256)

        // Tampering targetOrigin / allowedTargetOrigins / secretHeaderBindings / source rejected.
        val rawV4 = v1Json(version = "1.0.0", path = "/v4/s", headerVersion = "v4").toByteArray(Charsets.UTF_8)
        val p4 = repo.preflightImport(FilePluginSource.IMPORTED, "v4.json", ByteArrayInputStream(rawV4))
        val c4 = p4.createConfirmation()
        val badOrigin = FileTtsImportConfirmation(
            token = c4.token,
            source = c4.source,
            pluginId = c4.pluginId,
            engineId = c4.engineId,
            packageSha256 = c4.packageSha256,
            contentSha256 = c4.contentSha256,
            targetOrigin = FileTtsOrigin("https", "127.0.0.1", 9999),
            allowedTargetOrigins = c4.allowedTargetOrigins,
            secretKeys = c4.secretKeys,
            secretHeaderBindings = c4.secretHeaderBindings,
            expectedGeneration = c4.expectedGeneration,
            allowReauthorization = false
        )
        assertThrowsPluginException("绑定信息") { repo.applyImport(badOrigin) }
    }

    @Test
    fun storageFaultInjectionNoPublishBeforeCommitBackupFallbackAndCorruptionRecovery() = withTempDir { dir ->
        val wavA = FileTtsTestFixtures.taggedWav(1200)
        val wavB = FileTtsTestFixtures.taggedWav(2400)
        val pcmA = expectedPcm(wavA)
        val pcmB = expectedPcm(wavB)
        val secretStore = InMemoryFileTtsSecretStore()
        val transport = FakeCountingTransport { req, _ ->
            val body = if (req.headers["X-Template-Version"] == "v2") wavB else wavA
            FilePluginHttpResponse(200, emptyMap(), body, "audio/wav")
        }

        val storage = FaultInjectingStoragePort()
        val repo = FileTtsPluginRepository(dir, transport, secretStore, storage = storage)
        val rawV1 = v1Json(version = "1.0.0", headerVersion = "v1").toByteArray(Charsets.UTF_8)
        val p1 = repo.preflightImport(FilePluginSource.IMPORTED, "v1.json", ByteArrayInputStream(rawV1))
        val s1 = repo.applyImport(p1.createConfirmation())
        val pluginId = s1.pluginId
        val engineCode = s1.engineId.canonicalEngineCode
        val speakerA = s1.speakerCodes.first { it.endsWith("#narrator_a") }
        repo.putSecret(pluginId, "apiKey", "tok-fault-1")

        // 1. Blob write failure -> V1 remains live & persisted.
        val rawV2 = v1Json(version = "1.0.0", path = "/v2/s", headerVersion = "v2").toByteArray(Charsets.UTF_8)
        val p2FailBlob = repo.preflightImport(FilePluginSource.IMPORTED, "v2.json", ByteArrayInputStream(rawV2))
        storage.onWriteAtomic = { target, _, _ ->
            if (target.parentFile?.parentFile?.name == "blobs") {
                throw FileTtsPluginException("注入磁盘写失败")
            }
        }
        assertThrowsPluginException("注入磁盘写失败") {
            repo.applyImport(p2FailBlob.createConfirmation())
        }
        storage.onWriteAtomic = null
        assertEquals(s1.generation, repo.getPluginState(pluginId)!!.generation)
        val stillA1 = repo.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "f-1", engineCode = engineCode, speakerCode = speakerA, text = "仍为 V1"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmA, (stillA1.audio as TtsAudioData.Pcm16Mono).bytes)

        // 2. Index commit failure AFTER blob write succeeded -> live MUST stay V1 (no publish-then-patch-back).
        val p2FailIdx = repo.preflightImport(FilePluginSource.IMPORTED, "v2.json", ByteArrayInputStream(rawV2))
        storage.onCommitIndexAtomic = { _, _, _, _, _, _, _ ->
            throw FileTtsPluginException("注入索引提交失败")
        }
        assertThrowsPluginException("注入索引提交失败") {
            repo.applyImport(p2FailIdx.createConfirmation())
        }
        storage.onCommitIndexAtomic = null
        assertEquals(s1.generation, repo.getPluginState(pluginId)!!.generation)
        assertEquals(s1.contentSha256, repo.getPluginState(pluginId)!!.contentSha256)
        val stillA2 = repo.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "f-2", engineCode = engineCode, speakerCode = speakerA, text = "索引失败后仍为 V1"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmA, (stillA2.audio as TtsAudioData.Pcm16Mono).bytes)

        // 3. Commit V2 cleanly so mirror + commit-ledger + primary index all match V2 epoch.
        val p2Ok = repo.preflightImport(FilePluginSource.IMPORTED, "v2.json", ByteArrayInputStream(rawV2))
        val s2 = repo.applyImport(p2Ok.createConfirmation())
        assertTrue(s2.hasPreviousVersion)
        assertTrue(File(dir, FileTtsPluginStore.INDEX_MIRROR_FILE_NAME).isFile)
        assertTrue(File(dir, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME).isFile)

        // 4. Truncate primary index.json -> restart recovers exact committed V2 epoch via ledger + mirror.
        val indexFile = File(dir, FileTtsPluginStore.INDEX_FILE_NAME)
        indexFile.writeText("{truncated", Charsets.UTF_8)
        val recoveredFromMirror = FileTtsPluginRepository(dir, transport, secretStore)
        assertTrue(recoveredFromMirror.lastRecoveryEvents().any { it.contains("index.mirror.json") })
        val recoveredState = recoveredFromMirror.getPluginState(pluginId)!!
        assertEquals(s2.generation, recoveredState.generation)
        assertEquals(s2.contentSha256, recoveredState.contentSha256)
        val genBeforeCorrupt = recoveredState.generation

        // 5. Corrupt ACTIVE V2 blob on disk -> restart auto-recovers compatible V1 previous with new monotonic gen.
        val pluginBlobDir = File(dir, "blobs").listFiles()!!.first { it.isDirectory }
        val v2Blob = File(pluginBlobDir, "${recoveredState.packageSha256}.json")
        assertTrue(v2Blob.isFile)
        v2Blob.writeText("CORRUPTED_BLOB", Charsets.UTF_8)

        val repoAutoRecover = FileTtsPluginRepository(dir, transport, secretStore)
        val recState = repoAutoRecover.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recState.status)
        assertEquals(s1.contentSha256, recState.contentSha256)
        assertTrue(recState.generation > genBeforeCorrupt)
        assertFalse(recState.hasPreviousVersion)
        val recoveredAudio = repoAutoRecover.getProvider(pluginId)!!.synthesizeWithMetadata(
            TtsSynthesisRequest(requestId = "f-3", engineCode = engineCode, speakerCode = speakerA, text = "自动恢复"),
            TtsCancellationSignal()
        )
        assertArrayEquals(pcmA, (recoveredAudio.audio as TtsAudioData.Pcm16Mono).bytes)

        // 6. Corrupt remaining single blob (no previous) -> CORRUPTED_DISABLED with explicit reason.
        val v1Blob = File(pluginBlobDir, "${recState.packageSha256}.json")
        v1Blob.writeText("ALSO_CORRUPTED", Charsets.UTF_8)
        val repoBroken = FileTtsPluginRepository(dir, transport, secretStore)
        val brokenState = repoBroken.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, brokenState.status)
        assertNotNull(brokenState.disabledReason)
        assertNull(repoBroken.getProvider(pluginId))
        assertThrowsPluginException { repoBroken.enable(pluginId) }
        assertNotEquals(pcmB.size, 0)

        // 7. Incompatible-grant previous blob must NOT be implicitly promoted on restart.
        val compatRaw = v1Json(
            pluginId = "compat.grant",
            version = "1.0.0",
            targetOrigin = origin,
            allowedTargets = listOf(origin)
        ).toByteArray(Charsets.UTF_8)
        val compatV2Raw = v1Json(
            pluginId = "compat.grant",
            version = "1.1.0",
            targetOrigin = origin,
            allowedTargets = listOf(origin),
            path = "/v2/synth",
            headerVersion = "v2"
        ).toByteArray(Charsets.UTF_8)
        val expandedRaw = v1Json(
            pluginId = "compat.grant",
            version = "1.0.0",
            targetOrigin = origin,
            allowedTargets = listOf(origin, altOrigin)
        ).toByteArray(Charsets.UTF_8)
        val gDir = Files.createTempDirectory("tts-file-g3a-incompat-").toFile()
        try {
            val gRepo = FileTtsPluginRepository(gDir, transport, InMemoryFileTtsSecretStore())
            val gp1 = gRepo.preflightImport(FilePluginSource.IMPORTED, "g1.json", ByteArrayInputStream(compatRaw))
            val gs1 = gRepo.applyImport(gp1.createConfirmation())
            val gp2 = gRepo.preflightImport(FilePluginSource.IMPORTED, "g2.json", ByteArrayInputStream(compatV2Raw))
            val gs2 = gRepo.applyImport(gp2.createConfirmation())
            val gBlobDir = File(gDir, "blobs").listFiles()!!.first { it.isDirectory }
            val gV2Blob = File(gBlobDir, "${gs2.packageSha256}.json")
            val gV1Blob = File(gBlobDir, "${gs1.packageSha256}.json")
            val expandedSha = FileTtsIdentity.sha256Hex(expandedRaw)
            gV1Blob.writeBytes(expandedRaw)
            gV2Blob.writeText("CORRUPT_CURRENT", Charsets.UTF_8)
            val gStore = FileTtsPluginStore(gDir, FileTtsPackageLoader(), DefaultFileTtsStoragePort())
            val loadedIdx = gStore.loadAndVerifyCommittedState().index
            val patchedPlugins = loadedIdx.plugins.map { entry ->
                if (entry.pluginId == gs2.pluginId) {
                    entry.copy(
                        previous = entry.previous?.copy(
                            packageSha256 = expandedSha,
                            contentSha256 = expandedSha
                        )
                    )
                } else {
                    entry
                }
            }
            val patchedArtifacts = gStore.serializeCommitArtifacts(
                loadedIdx.copy(commitEpoch = loadedIdx.commitEpoch + 1L, plugins = patchedPlugins)
            )
            gStore.commitArtifacts(patchedArtifacts)
            val targetPrev = File(gBlobDir, "$expandedSha.json")
            gV1Blob.copyTo(targetPrev, overwrite = true)

            val gRestart = FileTtsPluginRepository(gDir, transport, InMemoryFileTtsSecretStore())
            val gState = gRestart.getPluginState(gs2.pluginId)!!
            assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, gState.status)
            assertNull(gRestart.getProvider(gs2.pluginId))
        } finally {
            gDir.deleteRecursively()
        }
    }

    @Test
    fun storageQuotasAndPluginLimitAreEnforced() = withTempDir { dir ->
        val transport = FakeCountingTransport { _, _ ->
            FilePluginHttpResponse(200, emptyMap(), FileTtsTestFixtures.taggedWav(300), "audio/wav")
        }
        val repo = FileTtsPluginRepository(
            dir,
            transport,
            InMemoryFileTtsSecretStore(),
            limits = FileTtsManagedPluginLimits(
                maxPlugins = 1,
                maxTotalPersistedBytes = 64 * 1024,
                maxStagingEntries = 1,
                maxStagingBytes = 8 * 1024
            )
        )
        val p1 = repo.preflightImport(
            FilePluginSource.IMPORTED,
            "a.json",
            ByteArrayInputStream(v1Json(pluginId = "alpha.tts").toByteArray(Charsets.UTF_8))
        )
        // Staging count limit = 1
        assertThrowsPluginException("暂存预检数量") {
            repo.preflightImport(
                FilePluginSource.IMPORTED,
                "b.json",
                ByteArrayInputStream(v1Json(pluginId = "beta.tts").toByteArray(Charsets.UTF_8))
            )
        }
        repo.applyImport(p1.createConfirmation())

        // Plugin count limit = 1
        val p2 = repo.preflightImport(
            FilePluginSource.IMPORTED,
            "b.json",
            ByteArrayInputStream(v1Json(pluginId = "beta.tts").toByteArray(Charsets.UTF_8))
        )
        assertThrowsPluginException("数量达到上限") {
            repo.applyImport(p2.createConfirmation())
        }
    }

    @Test
    fun removedSpeakerFailsReauthRulesRetiredKeysAndZeroSecretLeakage() = withTempDir { dir ->
        val secretMarker = "zk-g3a-ultra-secret-value-9876"
        val secretStore = InMemoryFileTtsSecretStore()
        val transport = FakeCountingTransport { _, _ ->
            FilePluginHttpResponse(200, emptyMap(), FileTtsTestFixtures.taggedWav(777), "audio/wav")
        }
        val repo = FileTtsPluginRepository(dir, transport, secretStore)
        val rawV1 = v1Json(
            version = "1.0.0",
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "TEXT", "defaultValue": "v1-default" },
                  { "key": "legacyTag", "label": "旧标签", "type": "TEXT", "defaultValue": "old" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val p1 = repo.preflightImport(FilePluginSource.IMPORTED, "v1.json", ByteArrayInputStream(rawV1))
        val s1 = repo.applyImport(p1.createConfirmation())
        val pluginId = s1.pluginId
        val engineCode = s1.engineId.canonicalEngineCode
        val speakerA = s1.speakerCodes.first { it.endsWith("#narrator_a") }
        val speakerB = s1.speakerCodes.first { it.endsWith("#hero_b") }

        // Missing required secret -> 0 transport calls.
        assertThrowsPluginException("缺少必填配置项") {
            repo.getProvider(pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "s-0", engineCode = engineCode, speakerCode = speakerA, text = "无密钥"),
                TtsCancellationSignal()
            )
        }
        assertEquals(0, transport.calls.get())

        // updateNonSecretConfig rejects SECRET and unknown keys.
        assertThrowsPluginException("凭据键") {
            repo.updateNonSecretConfig(pluginId, mapOf("apiKey" to secretMarker))
        }
        assertThrowsPluginException("未声明") {
            repo.updateNonSecretConfig(pluginId, mapOf("unknownKey" to "val"))
        }

        // Update non-secret config and secret config; both advance configRevision monotonically.
        val afterNonSecret = repo.updateNonSecretConfig(pluginId, mapOf("profile" to "custom-v1"))
        assertTrue(afterNonSecret.configRevision > s1.configRevision)
        val afterSecret = repo.putSecret(pluginId, "apiKey", secretMarker)
        assertTrue(afterSecret.configRevision > afterNonSecret.configRevision)

        // Ensure secret marker NEVER appears anywhere on disk, cacheIdentity, or health output.
        val health = repo.getProvider(pluginId)!!.checkHealth(emptyMap(), null, TtsCancellationSignal())
        assertTrue(health.ok)
        assertFalse(health.toString().contains(secretMarker))
        assertFalse(afterSecret.cacheIdentity.cacheKeyPrefix.contains(secretMarker))
        assertFalse(secretStore.toString().contains(secretMarker))
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val content = f.readBytes().toString(Charsets.UTF_8)
            assertFalse("Secret leaked into ${f.name}", content.contains(secretMarker))
        }

        // V2 removes speaker hero_b AND removes legacyTag (retires legacyTag).
        val rawV2 = v1Json(
            version = "1.1.0",
            includeHeroSpeaker = false,
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "TEXT", "defaultValue": "v2-default" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val p2 = repo.preflightImport(FilePluginSource.IMPORTED, "v2.json", ByteArrayInputStream(rawV2))
        assertEquals(FileTtsPreflightKind.COMPATIBLE_UPDATE, p2.kind)
        assertTrue("hero_b" in p2.removedSpeakers)
        assertTrue("legacyTag" in p2.removedConfigKeys)
        val s2 = repo.applyImport(p2.createConfirmation())

        // Removed speaker fails with 0 transport calls (no silent fallback to narrator_a).
        assertThrowsPluginException("hero_b") {
            repo.getProvider(pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "s-removed", engineCode = engineCode, speakerCode = speakerB, text = "已移除音色"),
                TtsCancellationSignal()
            )
        }
        assertEquals(0, transport.calls.get())

        // Retired key survives restart and blocks updateNonSecretConfig + reload bypass.
        val repoRestarted = FileTtsPluginRepository(dir, transport, secretStore)
        assertTrue("legacyTag" in repoRestarted.getPluginState(pluginId)!!.retiredConfigKeys)
        assertThrowsPluginException("已退役") {
            repoRestarted.updateNonSecretConfig(pluginId, mapOf("legacyTag" to "x"))
        }

        // All reauth triggers:
        // 1) RETIRED_CONFIG_KEY_REINTRODUCED
        val pRetired = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "retired.json", ByteArrayInputStream(rawV1))
        assertEquals(FileTtsPreflightKind.REAUTH_REQUIRED, pRetired.kind)
        assertTrue(FileTtsReauthReason.RETIRED_CONFIG_KEY_REINTRODUCED in pRetired.reauthReasons)
        assertThrowsPluginException("重新授权") { pRetired.createConfirmation(allowReauthorization = false) }
        repoRestarted.discardPreflight(pRetired.token)

        // 2) CONFIG_FIELD_TYPE_CHANGED
        val rawTypeChange = v1Json(
            version = "1.2.0",
            includeHeroSpeaker = false,
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "NUMBER", "defaultValue": "1" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val pType = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "type.json", ByteArrayInputStream(rawTypeChange))
        assertTrue(FileTtsReauthReason.CONFIG_FIELD_TYPE_CHANGED in pType.reauthReasons)
        repoRestarted.discardPreflight(pType.token)

        // 3) ALLOWED_TARGETS_EXPANDED
        val rawExpand = v1Json(
            version = "1.2.0",
            includeHeroSpeaker = false,
            allowedTargets = listOf(origin, altOrigin),
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "TEXT" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val pExpand = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "expand.json", ByteArrayInputStream(rawExpand))
        assertTrue(FileTtsReauthReason.ALLOWED_TARGETS_EXPANDED in pExpand.reauthReasons)
        repoRestarted.discardPreflight(pExpand.token)

        // 4) SECRET_KEYS_CHANGED
        val rawSecretChange = v1Json(
            version = "1.2.0",
            includeHeroSpeaker = false,
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "extraToken", "label": "Extra Token", "type": "SECRET", "required": false },
                  { "key": "profile", "label": "合成档案", "type": "TEXT" }
                ]
            """.trimIndent(),
            secretHeaderValue = "Bearer {{config.apiKey}}"
        ).toByteArray(Charsets.UTF_8)
        val pSec = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "sec.json", ByteArrayInputStream(rawSecretChange))
        assertTrue(FileTtsReauthReason.SECRET_KEYS_CHANGED in pSec.reauthReasons)
        repoRestarted.discardPreflight(pSec.token)

        // 5) SECRET_HEADER_BINDING_CHANGED
        val rawHeaderChange = v1Json(
            version = "1.2.0",
            includeHeroSpeaker = false,
            secretHeaderName = "X-Api-Key",
            secretHeaderValue = "{{config.apiKey}}",
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "TEXT" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val pHdr = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "hdr.json", ByteArrayInputStream(rawHeaderChange))
        assertTrue(FileTtsReauthReason.SECRET_HEADER_BINDING_CHANGED in pHdr.reauthReasons)
        repoRestarted.discardPreflight(pHdr.token)

        // 6) TARGET_ORIGIN_CHANGED -> explicit reauthorization purges old secrets and drops previous history.
        val rawSwitchTarget = v1Json(
            version = "2.0.0",
            includeHeroSpeaker = false,
            targetOrigin = altOrigin,
            allowedTargets = listOf(altOrigin),
            configFieldsJson = """
                [
                  { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true },
                  { "key": "profile", "label": "合成档案", "type": "TEXT" }
                ]
            """.trimIndent()
        ).toByteArray(Charsets.UTF_8)
        val pTarget = repoRestarted.preflightImport(FilePluginSource.IMPORTED, "target.json", ByteArrayInputStream(rawSwitchTarget))
        assertEquals(FileTtsPreflightKind.REAUTH_REQUIRED, pTarget.kind)
        assertTrue(FileTtsReauthReason.TARGET_ORIGIN_CHANGED in pTarget.reauthReasons)
        assertTrue(FileTtsReauthReason.ALLOWED_TARGETS_EXPANDED in pTarget.reauthReasons)

        val reauthed = repoRestarted.applyImport(pTarget.createConfirmation(allowReauthorization = true))
        assertFalse(reauthed.hasPreviousVersion)
        assertTrue(reauthed.generation > s2.generation)
        assertFalse(reauthed.hasConfiguredSecrets)
        assertNotEquals(s2.authInstanceId, reauthed.authInstanceId)

        // Must fail with 0 transport calls until new secret is explicitly configured.
        assertThrowsPluginException("缺少必填配置项") {
            repoRestarted.getProvider(pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "s-after-reauth", engineCode = engineCode, speakerCode = speakerA, text = "未重填密钥"),
                TtsCancellationSignal()
            )
        }
        assertEquals(0, transport.calls.get())
    }

    @Test
    fun inFlightPinnedIdentityDisableRemoveIsolationAndRemoveReinstallMonotonic() = withTempDir { dir ->
        val wavA1 = FileTtsTestFixtures.taggedWav(1001)
        val wavA2 = FileTtsTestFixtures.taggedWav(2002)
        val wavB = FileTtsTestFixtures.taggedWav(3003)
        val pcmA1 = expectedPcm(wavA1)
        val pcmA2 = expectedPcm(wavA2)
        val pcmB = expectedPcm(wavB)

        val aEnteredRef = AtomicReference(CountDownLatch(1))
        val releaseARef = AtomicReference(CountDownLatch(1))
        val blockA = AtomicBoolean(true)

        val transport = FakeCountingTransport { req, cancel ->
            when {
                req.url.contains("/a/") && blockA.get() -> {
                    aEnteredRef.get().countDown()
                    releaseARef.get().await(5, TimeUnit.SECONDS)
                    cancel.throwIfCancelled()
                    FilePluginHttpResponse(200, emptyMap(), wavA1, "audio/wav")
                }
                req.url.contains("/a/v2") -> FilePluginHttpResponse(200, emptyMap(), wavA2, "audio/wav")
                req.url.contains("/b/") -> FilePluginHttpResponse(200, emptyMap(), wavB, "audio/wav")
                else -> FilePluginHttpResponse(200, emptyMap(), wavA1, "audio/wav")
            }
        }

        val secretStore = InMemoryFileTtsSecretStore()
        val repo = FileTtsPluginRepository(dir, transport, secretStore)

        val pA1 = repo.preflightImport(
            FilePluginSource.IMPORTED,
            "a-v1.json",
            ByteArrayInputStream(v1Json(pluginId = "plugin.alpha", path = "/a/v1", headerVersion = "v1").toByteArray(Charsets.UTF_8))
        )
        val sA1 = repo.applyImport(pA1.createConfirmation())
        repo.putSecret(sA1.pluginId, "apiKey", "tok-a")

        val pB1 = repo.preflightImport(
            FilePluginSource.IMPORTED,
            "b-v1.json",
            ByteArrayInputStream(v1Json(pluginId = "plugin.beta", path = "/b/v1", headerVersion = "v1").toByteArray(Charsets.UTF_8))
        )
        val sB1 = repo.applyImport(pB1.createConfirmation())
        repo.putSecret(sB1.pluginId, "apiKey", "tok-b")

        val speakerA = sA1.speakerCodes.first { it.endsWith("#narrator_a") }
        val speakerB = sB1.speakerCodes.first { it.endsWith("#narrator_a") }

        val pool = Executors.newFixedThreadPool(2)
        try {
            // 1. In-flight A1 request starts, V2 commits while A1 is blocked, A1 finishes with V1 identity.
            val oldResRef = AtomicReference<FileTtsSynthesisResult>()
            val oldErrRef = AtomicReference<Throwable>()
            val futA = pool.submit {
                try {
                    oldResRef.set(
                        repo.getProvider(sA1.pluginId)!!.synthesizeWithMetadata(
                            TtsSynthesisRequest(requestId = "a-inflight-1", engineCode = sA1.engineId.canonicalEngineCode, speakerCode = speakerA, text = "旧请求"),
                            TtsCancellationSignal()
                        )
                    )
                } catch (t: Throwable) {
                    oldErrRef.set(t)
                }
            }
            assertTrue(aEnteredRef.get().await(5, TimeUnit.SECONDS))

            val pA2 = repo.preflightImport(
                FilePluginSource.IMPORTED,
                "a-v2.json",
                ByteArrayInputStream(v1Json(pluginId = "plugin.alpha", path = "/a/v2", headerVersion = "v2").toByteArray(Charsets.UTF_8))
            )
            val sA2 = repo.applyImport(pA2.createConfirmation())
            assertTrue(sA2.generation > sA1.generation)

            releaseARef.get().countDown()
            futA.get(5, TimeUnit.SECONDS)
            assertNull(oldErrRef.get())
            val oldRes = oldResRef.get()!!
            assertArrayEquals(pcmA1, (oldRes.audio as TtsAudioData.Pcm16Mono).bytes)
            assertEquals(sA1.generation, oldRes.cacheIdentity.generation)
            assertEquals(sA1.contentSha256, oldRes.cacheIdentity.contentSha256)

            blockA.set(false)
            val newRes = repo.getProvider(sA1.pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "a-after-v2", engineCode = sA2.engineId.canonicalEngineCode, speakerCode = speakerA, text = "新请求"),
                TtsCancellationSignal()
            )
            assertArrayEquals(pcmA2, (newRes.audio as TtsAudioData.Pcm16Mono).bytes)
            assertEquals(sA2.generation, newRes.cacheIdentity.generation)
            assertNotEquals(oldRes.cacheIdentity.cacheKeyPrefix, newRes.cacheIdentity.cacheKeyPrefix)

            // 2. Disable A cancels ONLY A's active request while B succeeds.
            val aDisEntered = CountDownLatch(1)
            val aDisRelease = CountDownLatch(1)
            aEnteredRef.set(aDisEntered)
            releaseARef.set(aDisRelease)
            val disableErrRef = AtomicReference<Throwable>()
            blockA.set(true)
            val futADis = pool.submit {
                try {
                    repo.getProvider(sA1.pluginId)!!.synthesizeWithMetadata(
                        TtsSynthesisRequest(requestId = "a-disable", engineCode = sA2.engineId.canonicalEngineCode, speakerCode = speakerA, text = "将被禁用取消"),
                        TtsCancellationSignal()
                    )
                } catch (t: Throwable) {
                    disableErrRef.set(t)
                }
            }
            assertTrue("Plugin A did not enter transport before disable", aDisEntered.await(5, TimeUnit.SECONDS))
            repo.disable(sA1.pluginId, "测试禁用")
            aDisRelease.countDown()
            futADis.get(5, TimeUnit.SECONDS)
            assertTrue(
                "Expected cancelled exception but got: ${disableErrRef.get()}",
                disableErrRef.get() is TtsPluginCancelledException
            )

            val callsAfterDisable = transport.calls.get()
            assertThrowsPluginException("已禁用") {
                repo.getProvider(sA1.pluginId)!!.synthesizeWithMetadata(
                    TtsSynthesisRequest(requestId = "a-while-disabled", engineCode = sA2.engineId.canonicalEngineCode, speakerCode = speakerA, text = "禁用期"),
                    TtsCancellationSignal()
                )
            }
            assertEquals(callsAfterDisable, transport.calls.get())

            // B is completely unaffected!
            val bRes = repo.getProvider(sB1.pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "b-ok", engineCode = sB1.engineId.canonicalEngineCode, speakerCode = speakerB, text = "B正常"),
                TtsCancellationSignal()
            )
            assertArrayEquals(pcmB, (bRes.audio as TtsAudioData.Pcm16Mono).bytes)

            // Re-enable A verifies integrity and succeeds.
            val reEnabled = repo.enable(sA1.pluginId)
            assertEquals(FileTtsPluginRecordStatus.ACTIVE, reEnabled.status)

            // 3. Remove A, restart, reinstall A -> generation & configRevision strictly higher than before!
            val genBeforeRemove = reEnabled.generation
            val cfgBeforeRemove = reEnabled.configRevision
            assertTrue(repo.remove(sA1.pluginId))
            assertNull(repo.getProvider(sA1.pluginId))
            assertTrue(secretStore.listSlotRefs().none { it.startsWith(sA1.authInstanceId) })
            assertNotNull(repo.getProvider(sB1.pluginId))

            val restarted = FileTtsPluginRepository(dir, transport, secretStore)
            assertNull(restarted.getPluginState(sA1.pluginId))
            assertNotNull(restarted.getPluginState(sB1.pluginId))

            val pAReinstall = restarted.preflightImport(
                FilePluginSource.IMPORTED,
                "a-v1.json",
                ByteArrayInputStream(v1Json(pluginId = "plugin.alpha", path = "/a/v1", headerVersion = "v1").toByteArray(Charsets.UTF_8))
            )
            assertEquals(FileTtsPreflightKind.FIRST_INSTALL, pAReinstall.kind)
            val sAReinstall = restarted.applyImport(pAReinstall.createConfirmation())
            assertTrue(sAReinstall.generation > genBeforeRemove)
            assertTrue(sAReinstall.configRevision > cfgBeforeRemove)
        } finally {
            releaseARef.get().countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentBlobWriteBarrierOnPluginADoesNotBlockPluginB() = withTempDir { dir ->
        val wavB = FileTtsTestFixtures.taggedWav(4444)
        val pcmB = expectedPcm(wavB)
        val blobAEntered = CountDownLatch(1)
        val releaseBlobA = CountDownLatch(1)
        val aBlobShaRef = AtomicReference<String>()

        val storage = FaultInjectingStoragePort()
        storage.onWriteAtomic = { target, _, _ ->
            val sha = aBlobShaRef.get()
            if (sha != null && target.name == "$sha.json" && target.parentFile?.parentFile?.name == "blobs") {
                blobAEntered.countDown()
                if (!releaseBlobA.await(5, TimeUnit.SECONDS)) {
                    throw AssertionError("Barrier timed out waiting to release Plugin A blob write")
                }
            }
        }

        val transport = FakeCountingTransport { _, _ ->
            FilePluginHttpResponse(200, emptyMap(), wavB, "audio/wav")
        }
        val repo = FileTtsPluginRepository(dir, transport, InMemoryFileTtsSecretStore(), storage = storage)

        val rawA = v1Json(pluginId = "plugin.alpha", path = "/a/v1").toByteArray(Charsets.UTF_8)
        val rawB = v1Json(pluginId = "plugin.beta", path = "/b/v1").toByteArray(Charsets.UTF_8)
        val pA = repo.preflightImport(FilePluginSource.IMPORTED, "a.json", ByteArrayInputStream(rawA))
        aBlobShaRef.set(pA.packageSha256)

        val pool = Executors.newSingleThreadExecutor()
        try {
            val futA = pool.submit<FileTtsPluginRecordState> {
                repo.applyImport(pA.createConfirmation())
            }
            assertTrue("Plugin A did not reach blob write barrier", blobAEntered.await(5, TimeUnit.SECONDS))

            // While Plugin A is blocked inside writeAtomic, Plugin B MUST preflight, apply, and synthesize!
            val pB = repo.preflightImport(FilePluginSource.IMPORTED, "b.json", ByteArrayInputStream(rawB))
            val sB = repo.applyImport(pB.createConfirmation())
            repo.putSecret(sB.pluginId, "apiKey", "tok-b-concurrent")
            val speakerB = sB.speakerCodes.first { it.endsWith("#narrator_a") }
            val resB = repo.getProvider(sB.pluginId)!!.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "b-concurrent", engineCode = sB.engineId.canonicalEngineCode, speakerCode = speakerB, text = "并发通过"),
                TtsCancellationSignal()
            )
            assertArrayEquals(pcmB, (resB.audio as TtsAudioData.Pcm16Mono).bytes)

            // Release Plugin A and confirm it also commits cleanly.
            releaseBlobA.countDown()
            val sA = futA.get(5, TimeUnit.SECONDS)
            assertEquals(FileTtsPluginRecordStatus.ACTIVE, sA.status)
            assertNotNull(repo.getProvider(sA.pluginId))
            assertNotEquals(sA.generation, sB.generation)
        } finally {
            releaseBlobA.countDown()
            pool.shutdownNow()
        }
    }
}
