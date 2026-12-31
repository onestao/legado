package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.EncryptedFileTtsSecretStore
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretHealthStatus
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretStoreLimits
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class FileTtsG3bEncryptedSecretStoreTest {

    private fun newTempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun newSlotRef(): String =
        "auth-${UUID.randomUUID()}/slot-${UUID.randomUUID()}"

    private fun manifestWithSecret(
        pluginId: String = "demo.g3b.secret",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = """
        {
          "schemaVersion": "legado.tts/v1",
          "runtime": "http-template",
          "pluginId": "$pluginId",
          "name": "Secret Demo",
          "version": "$version",
          "description": "Encrypted secret store test",
          "capabilities": ["http_synthesis"],
          "engine": {
            "id": "main",
            "displayName": "Secret Engine",
            "mode": "online",
            "maxConcurrency": 2
          },
          "network": {
            "allowedTargets": ["$targetOrigin"]
          },
          "configFields": [
            { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true }
          ],
          "speakers": [
            { "id": "s1", "name": "Speaker 1", "param": "s1", "sampleRate": 16000 }
          ],
          "request": {
            "method": "POST",
            "url": "$targetOrigin/speak",
            "headers": { "Authorization": "Bearer {{config.apiKey}}" },
            "jsonBody": { "t": "{{request.text}}" }
          },
          "response": {
            "format": "audio/wav",
            "maxBytes": 1048576
          }
        }
    """.trimIndent()

    @Test
    fun encryptWrite_reopenRead_noOverwrite_invalidRef_quotas_andZeroPlaintextOnDisk() {
        val dir = newTempDir("legado-g3b-sec-")
        val key = G3bTestKeyProvider.generateAes256()
        val keyProvider = G3bTestKeyProvider(key)
        val secretMarker = "SYNTH_SECRET_PLAIN_MARKER_9F8E7D6C"
        val slotA = newSlotRef()
        val slotB = newSlotRef()

        val store1 = EncryptedFileTtsSecretStore(
            secretsDir = dir,
            keyProvider = keyProvider,
            limits = FileTtsSecretStoreLimits(maxTotalSlots = 2)
        )
        store1.writeSlot(slotA, mapOf("apiKey" to secretMarker))
        assertEquals(setOf(slotA), store1.listSlotRefs())

        // Write-once immutability
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_SLOT_ALREADY_EXISTS) {
            store1.writeSlot(slotA, mapOf("apiKey" to "OTHER_VAL"))
        }
        // Invalid path-traversal slot ref rejected
        assertAdapterError(FileTtsAdapterErrorCode.INVALID_SLOT_REF) {
            store1.writeSlot("../escape/slot", mapOf("apiKey" to "x"))
        }
        assertAdapterError(FileTtsAdapterErrorCode.INVALID_SLOT_REF) {
            store1.readSlot("auth-not-uuid/slot-bad")
        }

        // Write second slot then hit quota
        store1.writeSlot(slotB, mapOf("apiKey" to "SECOND_SECRET_VALUE"))
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED) {
            store1.writeSlot(newSlotRef(), mapOf("apiKey" to "THIRD_VALUE"))
        }

        // Reconstruct store object with same key (simulating process restart)
        val store2 = EncryptedFileTtsSecretStore(dir, G3bTestKeyProvider(key))
        assertEquals(mapOf("apiKey" to secretMarker), store2.readSlot(slotA))
        assertEquals(setOf(slotA, slotB), store2.listSlotRefs())
        assertFalse(store2.toString().contains(secretMarker))

        // Verify zero plaintext on disk anywhere under secretsDir
        assertNoPlaintextInDir(dir, secretMarker)
        assertNoPlaintextInDir(dir, "SECOND_SECRET_VALUE")
    }

    @Test
    fun crossSlotSwap_truncation_bitFlip_missingKeyNeverCreates_andInvalidatedKey() {
        val dir = newTempDir("legado-g3b-sec-tamper-")
        val key = G3bTestKeyProvider.generateAes256()
        val kp = G3bTestKeyProvider(key)
        val store = EncryptedFileTtsSecretStore(dir, kp)
        val slotA = newSlotRef()
        val slotB = newSlotRef()
        val markerA = "MARKER_SLOT_A_112233"
        val markerB = "MARKER_SLOT_B_445566"

        store.writeSlot(slotA, mapOf("apiKey" to markerA))
        store.writeSlot(slotB, mapOf("apiKey" to markerB))

        val files = dir.listFiles()!!.filter { it.name.endsWith(".enc") }.sortedBy { it.name }
        assertEquals(2, files.size)
        val fileA = files.first { it.name.contains(slotA.substringAfter("slot-")) }
        val fileB = files.first { it.name.contains(slotB.substringAfter("slot-")) }
        val origA = fileA.readBytes()
        val origB = fileB.readBytes()

        // Cross-slot swap must fail AAD authentication and NEVER leak markerB or delete either slot.
        fileA.writeBytes(origB)
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED) {
            store.readSlot(slotA)
        }
        assertTrue(fileA.exists() && fileB.exists())

        // Truncated ciphertext
        fileA.writeBytes(origA.copyOf(16))
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED) {
            store.readSlot(slotA)
        }

        // Single bit flip in ciphertext
        val flipped = origA.clone()
        flipped[flipped.lastIndex] = (flipped[flipped.lastIndex].toInt() xor 0x01).toByte()
        fileA.writeBytes(flipped)
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED) {
            store.readSlot(slotA)
        }

        // Restore valid ciphertext; read with missing key MUST NOT create a new key!
        fileA.writeBytes(origA)
        val emptyKeyProvider = G3bTestKeyProvider(initialKey = null)
        val readOnlyStore = EncryptedFileTtsSecretStore(dir, emptyKeyProvider)
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE) {
            readOnlyStore.readSlot(slotA)
        }
        assertEquals(0, emptyKeyProvider.createRequests.get())
        assertTrue(fileA.exists() && fileB.exists())

        // Unavailable / invalidated key states
        kp.throwUnavailable = true
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE) {
            store.readSlot(slotA)
        }
        kp.throwUnavailable = false
        kp.throwInvalidated = true
        assertAdapterError(FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED) {
            store.readSlot(slotA)
        }
        assertTrue(fileA.exists() && fileB.exists())
        assertEquals(setOf(slotA, slotB), store.listSlotRefs())
    }

    @Test
    fun gatewayIntegration_updateClearReauth_keyInvalidatedBlocksSynthesis_andReconfigureRecovers() {
        val root = newTempDir("legado-g3b-sec-gw-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val secret1 = "SYNTH_KEY_ONE_AABBCC"
        val secret2 = "SYNTH_KEY_TWO_DDEEFF"
        val secret3 = "SYNTH_KEY_THREE_GGHHII"

        val uriV1 = "content://com.example.docs/sec-v1"
        val uriV2 = "content://com.example.docs/sec-v2"
        docs.putImportDoc(uriV1, "sec.json", manifestWithSecret().toByteArray(Charsets.UTF_8))
        docs.putImportDoc(uriV2, "sec.json", manifestWithSecret(targetOrigin = "https://127.0.0.1:9443", version = "2.0.0").toByteArray(Charsets.UTF_8))

        val pluginId = FilePluginId(FilePluginSource.IMPORTED, "demo.g3b.secret")
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val s1 = gw.manualImporter.beginImport(FileTtsDocumentRef(uriV1))
            val installed = gw.manualImporter.confirmImport(s1.token)
            val saved1 = gw.replaceSecrets(installed.toSecretWriteExpectation(), mapOf("apiKey" to secret1))

            // Update secret -> rotates slot and still synthesizes with new value
            gw.replaceSecrets(saved1.toSecretWriteExpectation(), mapOf("apiKey" to secret2))
            val provider = gw.getProvider(pluginId)!!
            provider.synthesize(
                TtsSynthesisRequest(requestId = "r1", engineCode = installed.engineId.canonicalEngineCode, speakerCode = installed.speakerCodes.first(), text = "hi"),
                TtsCancellationSignal()
            )
            assertEquals("Bearer $secret2", transport.requests.last().headers["Authorization"])

            // Invalidate key -> synthesis MUST fail with 0 additional transport calls
            val beforeCalls = transport.callCount.get()
            kp.throwInvalidated = true
            val health = gw.diagnoseSecretHealth(pluginId)
            assertEquals(FileTtsSecretHealthStatus.KEY_INVALIDATED, health.status)
            assertTrue(health.requiresKeyReset)
            try {
                provider.synthesize(
                    TtsSynthesisRequest(requestId = "r2", engineCode = installed.engineId.canonicalEngineCode, speakerCode = installed.speakerCodes.first(), text = "hi"),
                    TtsCancellationSignal()
                )
                fail("Expected synthesis rejection when key invalidated")
            } catch (e: FileTtsPluginException) {
                assertFalse(e.message.orEmpty().contains(secret2))
            }
            assertEquals(beforeCalls, transport.callCount.get())

            // Reconfigure resets invalidated key via issued token and writes fresh slot atomically
            val resetToken = health.keyResetToken!!
            gw.resetInvalidatedSecretKey(resetToken)
            gw.replaceSecrets(gw.getPluginState(pluginId)!!.toSecretWriteExpectation(), mapOf("apiKey" to secret3))
            assertEquals(FileTtsSecretHealthStatus.HEALTHY, gw.diagnoseSecretHealth(pluginId).status)
            provider.synthesize(
                TtsSynthesisRequest(requestId = "r3", engineCode = installed.engineId.canonicalEngineCode, speakerCode = installed.speakerCodes.first(), text = "hi"),
                TtsCancellationSignal()
            )
            assertEquals("Bearer $secret3", transport.requests.last().headers["Authorization"])

            // Re-auth allocates brand-new empty slot; old secret3 must NOT leak into new target origin
            val s2 = gw.manualImporter.beginImport(FileTtsDocumentRef(uriV2))
            assertTrue(s2.report.requiresExplicitReauth)
            val reauthed = gw.manualImporter.confirmImport(s2.token, allowReauthorization = true)
            assertFalse(reauthed.hasConfiguredSecrets)
            val callsBeforeReauthSynth = transport.callCount.get()
            try {
                provider.synthesize(
                    TtsSynthesisRequest(requestId = "r4", engineCode = reauthed.engineId.canonicalEngineCode, speakerCode = reauthed.speakerCodes.first(), text = "hi"),
                    TtsCancellationSignal()
                )
                fail("Expected missing secret rejection after reauth")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
            assertEquals(callsBeforeReauthSynth, transport.callCount.get())

            // Full plaintext scan across the entire root directory + diagnostics
            assertNoPlaintextInDir(root, secret1)
            assertNoPlaintextInDir(root, secret2)
            assertNoPlaintextInDir(root, secret3)
            for (diag in gw.recentDiagnostics()) {
                assertFalse(diag.contains(secret1))
                assertFalse(diag.contains(secret2))
                assertFalse(diag.contains(secret3))
            }
        }
    }

    @Test
    fun concurrentWritesAndOldReaderDeferredRetirement_succeedCleanly() {
        val root = newTempDir("legado-g3b-sec-conc-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val oldSecret = "CONC_OLD_SECRET_111"
        val newSecret = "CONC_NEW_SECRET_222"
        val inFlightEntered = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val transport = G3bRecordingTransport { req, idx ->
            if (idx == 1) {
                inFlightEntered.countDown()
                allowFinish.await(5, TimeUnit.SECONDS)
            }
            G3bRecordingTransport.wavResponse(req.headers["Authorization"] ?: "NONE")
        }
        val uri = "content://com.example.docs/conc"
        docs.putImportDoc(uri, "conc.json", manifestWithSecret(pluginId = "demo.g3b.conc").toByteArray(Charsets.UTF_8))

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val session = gw.manualImporter.beginImport(FileTtsDocumentRef(uri))
            val state = gw.manualImporter.confirmImport(session.token)
            val saved1 = gw.replaceSecrets(state.toSecretWriteExpectation(), mapOf("apiKey" to oldSecret))
            val provider = gw.getProvider(state.pluginId)!!

            val pool = Executors.newSingleThreadExecutor()
            val readerErr = AtomicReference<Throwable?>(null)
            val future = pool.submit {
                try {
                    provider.synthesize(
                        TtsSynthesisRequest(requestId = "old", engineCode = state.engineId.canonicalEngineCode, speakerCode = state.speakerCodes.first(), text = "hi"),
                        TtsCancellationSignal()
                    )
                } catch (t: Throwable) {
                    readerErr.set(t)
                }
            }
            assertTrue(inFlightEntered.await(5, TimeUnit.SECONDS))

            // Rotate secret while old reader is in flight; old slot stays readable until reader exits.
            gw.replaceSecrets(saved1.toSecretWriteExpectation(), mapOf("apiKey" to newSecret))
            assertEquals(2, gw.secretSlotCount())

            allowFinish.countDown()
            future.get(5, TimeUnit.SECONDS)
            pool.shutdownNow()
            assertEquals(null, readerErr.get())
            // Old slot retired after reader exited.
            assertEquals(1, gw.secretSlotCount())

            assertNoPlaintextInDir(root, oldSecret)
            assertNoPlaintextInDir(root, newSecret)
        }
    }

    private fun assertNoPlaintextInDir(dir: File, marker: String) {
        dir.walkTopDown()
            .filter { it.isFile && it.name != "writer.lock" }
            .forEach { file ->
                val content = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Plaintext secret leaked in ${file.name}", content.contains(marker))
            }
    }

    private fun assertAdapterError(expected: FileTtsAdapterErrorCode, block: () -> Unit): FileTtsAdapterException {
        try {
            block()
            fail("Expected FileTtsAdapterException($expected)")
        } catch (e: FileTtsAdapterException) {
            assertEquals("Unexpected error code: ${e.errorCode} (${e.message})", expected, e.errorCode)
            return e
        }
        throw AssertionError("unreachable")
    }
}
