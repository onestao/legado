package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevBindingPauseReason
import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsBindingPersistenceException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEvent
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEventType
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryListing
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretHealthStatus
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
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
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Formal JVM regression suite covering all 6 G3B-R1 review findings plus both normal controls
 * (remove+reinstall with stale scan discard, and rollback hold across reopen).
 */
class FileTtsG3bR1RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String = "demo.r1.a",
        version: String = "1.0.0",
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        secondSecret: Boolean = false
    ): String {
        val extraField = if (secondSecret) {
            """, { "key": "secondKey", "label": "Second Key", "type": "SECRET", "required": false }"""
        } else {
            ""
        }
        return """
            {
              "schemaVersion": "legado.tts/v1",
              "runtime": "http-template",
              "pluginId": "$pluginId",
              "name": "R1 Plugin $pluginId",
              "version": "$version",
              "description": "G3B-R1 regression manifest",
              "capabilities": ["http_synthesis"],
              "engine": {
                "id": "main",
                "displayName": "R1 Engine",
                "mode": "online",
                "maxConcurrency": 2
              },
              "network": {
                "allowedTargets": ["$targetOrigin"]
              },
              "configFields": [
                { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true }$extraField
              ],
              "speakers": [
                { "id": "s1", "name": "Speaker 1", "param": "s1", "sampleRate": 16000 }
              ],
              "request": {
                "method": "POST",
                "url": "$targetOrigin$path",
                "headers": { "Authorization": "Bearer {{config.apiKey}}" },
                "jsonBody": { "text": "{{request.text}}" }
              },
              "response": {
                "format": "audio/wav",
                "maxBytes": 1048576
              }
            }
        """.trimIndent()
    }

    private fun synth(gw: FileTtsHostGateway, pluginId: FilePluginId): String {
        val provider = gw.getProvider(pluginId) ?: return "NO_PROVIDER"
        val req = TtsSynthesisRequest(
            requestId = "r1-probe",
            engineCode = provider.descriptor.engineCode,
            speakerCode = provider.builtInSpeakers().first().code,
            text = "sample"
        )
        return try {
            provider.synthesizeWithMetadata(req, TtsCancellationSignal())
            "OK"
        } catch (e: FileTtsPluginException) {
            "FAIL:${e.message}"
        }
    }

    private fun assertAdapterError(expected: FileTtsAdapterErrorCode, block: () -> Unit): FileTtsAdapterException {
        try {
            block()
            fail("Expected FileTtsAdapterException($expected)")
        } catch (e: FileTtsAdapterException) {
            assertEquals("Unexpected code: ${e.errorCode} (${e.message})", expected, e.errorCode)
            return e
        }
        throw AssertionError("unreachable")
    }

    private fun bindDev(
        gw: FileTtsHostGateway,
        docs: G3bFakeDocumentAccess,
        treeUri: String,
        docId: String,
        fileName: String,
        json: String
    ): FilePluginId {
        val bytes = json.toByteArray(Charsets.UTF_8)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docId, fileName, "application/json", 1L, bytes.size.toLong(), false), bytes)
        val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId, persistablePermissionRequested = true)
        return gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true).pluginId
    }

    // ---- Group 1: Atomic auth-bound secret replacement & serialized key reset ----

    @Test
    fun group1_failedSecretReplaceAndInvalidSecondKey_preserveOldSlotAndCacheIdentity() {
        val root = newTempRoot("g3b-r1-sec-fail-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AG1"

        val idA: FilePluginId
        val idB: FilePluginId
        val cacheABefore: FileTtsCacheIdentity
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.a", secondSecret = true))
            idB = bindDev(gw, docs, treeUri, "b", "b.json", manifest("demo.r1.b"))
            val stateA = gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "secret-a-orig"))
            gw.replaceSecrets(gw.getPluginState(idB)!!.toSecretWriteExpectation(), mapOf("apiKey" to "secret-b-orig"))
            assertEquals("OK", synth(gw, idA))
            cacheABefore = gw.currentCacheIdentity(idA)!!

            // Invalid second key must fail atomically without touching existing slot.
            try {
                gw.replaceSecrets(stateA.toSecretWriteExpectation(), mapOf("apiKey" to "new-a", "secondKey" to "   "))
                fail("Expected invalid second key rejection")
            } catch (_: FileTtsPluginException) {
                // expected
            }
            assertEquals(cacheABefore, gw.currentCacheIdentity(idA))
            assertEquals(2, gw.secretSlotCount())

            // Transient key unavailability during replace must keep A intact with both slots intact.
            kp.throwUnavailable = true
            assertAdapterError(FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE) {
                gw.replaceSecrets(stateA.toSecretWriteExpectation(), mapOf("apiKey" to "replacement"))
            }
            kp.throwUnavailable = false
        }

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertTrue(gw2.getPluginState(idA)!!.hasConfiguredSecrets)
            assertEquals(cacheABefore, gw2.currentCacheIdentity(idA))
            assertEquals("OK", synth(gw2, idA))
            assertEquals("OK", synth(gw2, idB))
            assertEquals(2, gw2.secretSlotCount())
        }
    }

    @Test
    fun group1_staleSecretFormAfterReauth_neverSendsOldSecretToNewTarget() {
        val root = newTempRoot("g3b-r1-oldform-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AForm"

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.form"))
            val saved = gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "old-secret"))
            val oldExpectation = saved.toSecretWriteExpectation()
            val oldAuth = saved.authInstanceId

            val events = CopyOnWriteArrayList<FileTtsDevEvent>()
            gw.devWatcher.addEventListener { events.add(it) }
            docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r1.form", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            val reauthToken = events.last { it.eventType == FileTtsDevEventType.REAUTH_REQUIRED }.pendingConfirmationToken!!

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val blockingMap = object : LinkedHashMap<String, String>() {
                override val entries: MutableSet<MutableMap.MutableEntry<String, String>>
                    get() {
                        entered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        return super.entries
                    }
            }
            blockingMap["apiKey"] = "stale-form-secret"

            val exec = Executors.newSingleThreadExecutor()
            val future = exec.submit<String> {
                try {
                    gw.replaceSecrets(oldExpectation, blockingMap)
                    "ACCEPTED"
                } catch (e: FileTtsPluginException) {
                    "REJECTED"
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            val reauthed = gw.devWatcher.confirmPendingDevUpdate(idA, reauthToken, allowReauthorization = true)
            assertNotEquals(oldAuth, reauthed.authInstanceId)
            assertFalse(reauthed.hasConfiguredSecrets)

            release.countDown()
            assertEquals("REJECTED", future.get(5, TimeUnit.SECONDS))
            exec.shutdownNow()

            assertTrue(synth(gw, idA).startsWith("FAIL:"))
            assertEquals(0, transport.callCount.get())
            assertFalse(gw.getPluginState(idA)!!.hasConfiguredSecrets)
        }
    }

    @Test
    fun group1_staleKeyResetTokenAndHealthyKeyReset_refuseToDestroyHealthySharedKey() {
        val root = newTempRoot("g3b-r1-reset-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AReset"

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.ra"))
            val idB = bindDev(gw, docs, treeUri, "b", "b.json", manifest("demo.r1.rb"))
            gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "orig-a"))
            gw.replaceSecrets(gw.getPluginState(idB)!!.toSecretWriteExpectation(), mapOf("apiKey" to "orig-b"))

            // Transient unavailability must NOT claim KEY_INVALIDATED or issue reset token.
            kp.throwUnavailable = true
            val transientDiag = gw.diagnoseSecretHealth(idA)
            assertEquals(FileTtsSecretHealthStatus.KEY_UNAVAILABLE, transientDiag.status)
            assertFalse(transientDiag.requiresKeyReset)
            assertNull(transientDiag.keyResetToken)
            kp.throwUnavailable = false

            // Permanent invalidation -> both A and B diagnose KEY_INVALIDATED with same key generation token.
            kp.throwInvalidated = true
            val diagA = gw.diagnoseSecretHealth(idA)
            val diagB = gw.diagnoseSecretHealth(idB)
            assertEquals(FileTtsSecretHealthStatus.KEY_INVALIDATED, diagA.status)
            assertEquals(FileTtsSecretHealthStatus.KEY_INVALIDATED, diagB.status)
            assertNotNull(diagA.keyResetToken)
            assertEquals(diagA.keyResetToken, diagB.keyResetToken)

            // First recovery resets the key and reconfigures A.
            gw.resetInvalidatedSecretKey(diagA.keyResetToken!!)
            gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "new-a"))
            assertEquals("OK", synth(gw, idA))

            // Second stale recovery confirmation MUST fail and leave A healthy!
            assertAdapterError(FileTtsAdapterErrorCode.STALE_KEY_RESET) {
                gw.resetInvalidatedSecretKey(diagB.keyResetToken!!)
            }
            assertEquals("OK", synth(gw, idA))

            // Even with a fresh token, resetting a currently healthy key MUST fail!
            val freshToken = io.legado.app.help.readaloud.plugin.file.android.FileTtsKeyResetToken(diagA.keyResetToken.keyGeneration + 1L)
            assertAdapterError(FileTtsAdapterErrorCode.KEY_NOT_INVALIDATED) {
                gw.resetInvalidatedSecretKey(freshToken)
            }
            assertEquals("OK", synth(gw, idA))

            // Reconfigure B with new key without resetting again.
            gw.replaceSecrets(gw.getPluginState(idB)!!.toSecretWriteExpectation(), mapOf("apiKey" to "new-b"))
            assertEquals("OK", synth(gw, idB))
        }
    }

    // ---- Group 2: Close holds root writer lease until in-flight commit exits ----

    @Test
    fun group2_inFlightCommitDuringClose_holdsLeaseAndPreventsSplitBrainReopen() {
        val root = newTempRoot("g3b-r1-close-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AClose"
        val baseFs = DefaultFileTtsStoragePort()
        val blockCommit = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val proxyPort = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FileTtsStoragePort::class.java)
        ) { _, method, args ->
            if (blockCommit.get() && method.name == "commitIndexAtomic") {
                blockCommit.set(false)
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            try {
                method.invoke(baseFs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        } as FileTtsStoragePort

        val gw = FileTtsHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = kp,
            documentAccess = docs,
            changeSignalFactory = signals,
            storage = proxyPort,
            closeDrainTimeoutMs = 100L
        )
        val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.close"))
        val initialGen = gw.getPluginState(idA)!!.generation

        blockCommit.set(true)
        val exec = Executors.newSingleThreadExecutor()
        val disableFuture = exec.submit<FileTtsPluginRecordState> { gw.disable(idA, "shutdown-test") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        // Close while commit is blocked: must return cleanly (bounded wait), remain NOT fully closed,
        // and refuse any second writer until the in-flight commit exits.
        gw.close()
        assertTrue(gw.isClosed())
        assertFalse(gw.isFullyClosed())
        assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals)
        }
        assertAdapterError(FileTtsAdapterErrorCode.CLOSED) {
            gw.enable(idA)
        }

        // Release blocked commit -> finishes cleanly and releases lease.
        release.countDown()
        val disabledState = disableFuture.get(5, TimeUnit.SECONDS)
        exec.shutdownNow()
        assertTrue(gw.awaitClosed(5_000L))
        assertTrue(gw.isFullyClosed())

        // Reopen sees the exact committed DISABLED state and generation.
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            val reopened = gw2.getPluginState(idA)!!
            assertEquals(FileTtsPluginRecordStatus.DISABLED, reopened.status)
            assertEquals(disabledState.generation, reopened.generation)
            assertEquals(initialGen, reopened.generation)
        }
    }

    // ---- Group 3: Binding write failure never reports success; load failure never overwrites ----

    @Test
    fun group3_unbindWriteFailureAndLoadFailure_preserveBindingsAndAllowRetry() {
        val root = newTempRoot("g3b-r1-bindio-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABindIo"
        val baseFs = DefaultFileTtsStoragePort()
        val failWrite = AtomicBoolean(false)
        val failRead = AtomicBoolean(false)

        val proxyPort = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FileTtsStoragePort::class.java)
        ) { _, method, args ->
            val target = args?.getOrNull(0) as? File
            if (target?.parentFile?.name == "dev-bindings") {
                if (failWrite.get() && method.name == "writeAtomic") {
                    throw IllegalStateException("simulated write failure")
                }
                if (failRead.get() && method.name == "readBytes") {
                    throw IllegalStateException("simulated read failure")
                }
            }
            try {
                method.invoke(baseFs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        } as FileTtsStoragePort

        docs.treePersistedByHost[treeUri] = true
        val idA: FilePluginId
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.binda"))
            val events = CopyOnWriteArrayList<FileTtsDevEvent>()
            gw.devWatcher.addEventListener { events.add(it) }

            // Unbind write failure must throw, keep binding paused, emit NO UNBOUND, and release NO grant.
            failWrite.set(true)
            assertAdapterError(FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED) {
                gw.devWatcher.unbind(idA)
            }
            assertNotNull(gw.devWatcher.getBinding(idA))
            assertEquals(DevBindingPauseReason.BINDING_PERSISTENCE_FAILED, gw.devWatcher.getBinding(idA)?.pausedReason)
            assertFalse(events.any { it.eventType == FileTtsDevEventType.UNBOUND })
            assertTrue(docs.releasedPermissions.isEmpty())
            failWrite.set(false)
        }

        // Transient load failure must NOT treat store as empty or allow overwriting A.
        failRead.set(true)
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw2 ->
            assertFalse(gw2.devWatcher.isBindingStoreReady())
            assertAdapterError(FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED) {
                gw2.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a")
            }
            failRead.set(false)
            assertTrue(gw2.devWatcher.reloadBindings())
            assertNotNull(gw2.devWatcher.getBinding(idA))
            assertTrue(gw2.devWatcher.unbind(idA))
        }

        // After successful unbind + restart, binding stays gone.
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw3 ->
            assertNull(gw3.devWatcher.getBinding(idA))
        }
    }

    // ---- Group 4: Same-content rebind & pending confirmation invalidation ----

    @Test
    fun group4_sameContentRebind_andStablePendingTokenRevokedOnRevertOrPermissionLoss() {
        val root = newTempRoot("g3b-r1-rebind-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARebind"
        val v1 = manifest("demo.r1.rebind", path = "/v1/synthesize")
        val v2 = manifest("demo.r1.rebind", path = "/v2/synthesize")
        val target = manifest("demo.r1.rebind", targetOrigin = "https://127.0.0.1:9443")

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", v1)
            val saved = gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "keep-me"))
            val genV1 = saved.generation

            // Replace doc with different documentId but EXACT same content.
            docs.removeTreeChild(treeUri, "a")
            docs.putTreeChild(treeUri, FileTtsChildDocument("new-doc", "a.json", "application/json", 2L, v1.length.toLong(), false), v1.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertEquals(DevBindingPauseReason.DOCUMENT_IDENTITY_CHANGED, gw.devWatcher.getBinding(idA)?.pausedReason)

            // Same-content rebind MUST succeed without bumping generation or clearing secrets.
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "new-doc", true, idA, null, idA)
            assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, preview.preflightReport.kind)
            val rebound = gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
            assertEquals("new-doc", rebound.documentId)
            assertNull(rebound.pausedReason)
            assertEquals(genV1, gw.getPluginState(idA)!!.generation)
            assertTrue(gw.getPluginState(idA)!!.hasConfiguredSecrets)

            // Next compatible update auto-reloads cleanly.
            docs.replaceTreeChildBytes(treeUri, "new-doc", v2.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            val genV2 = gw.getPluginState(idA)!!.generation
            assertTrue(genV2 > genV1)

            // Repeated scans of the same reauth candidate keep ONE stable token.
            val events = CopyOnWriteArrayList<FileTtsDevEvent>()
            gw.devWatcher.addEventListener { events.add(it) }
            docs.replaceTreeChildBytes(treeUri, "new-doc", target.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            val token1 = events.last { it.eventType == FileTtsDevEventType.REAUTH_REQUIRED }.pendingConfirmationToken!!
            gw.devWatcher.refreshNow(idA)
            val token2 = events.last { it.eventType == FileTtsDevEventType.REAUTH_REQUIRED }.pendingConfirmationToken!!
            assertEquals(token1, token2)
            assertNotNull(gw.devWatcher.getPendingConfirmation(idA))

            // Reverting source back to V2 MUST invalidate old reauth token.
            docs.replaceTreeChildBytes(treeUri, "new-doc", v2.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertNull(gw.devWatcher.getPendingConfirmation(idA))
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.devWatcher.confirmPendingDevUpdate(idA, token1, allowReauthorization = true)
            }
            assertEquals(genV2, gw.getPluginState(idA)!!.generation)

            // Permission loss while confirmation pending MUST revoke old confirmation.
            docs.replaceTreeChildBytes(treeUri, "new-doc", target.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            val pendingBeforeRevoke = gw.devWatcher.getPendingConfirmation(idA)!!.token
            docs.treeReadable[treeUri] = false
            gw.devWatcher.refreshNow(idA)
            assertEquals(DevBindingPauseReason.PERMISSION_LOST, gw.devWatcher.getBinding(idA)?.pausedReason)
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.devWatcher.confirmPendingDevUpdate(idA, pendingBeforeRevoke, allowReauthorization = true)
            }
            assertEquals(genV2, gw.getPluginState(idA)!!.generation)
        }
    }

    // ---- Group 5: Stop invalidates BOTH auto and manual scans & closes active streams ----

    @Test
    fun group5_stopClosesStreamAndInvalidatesBothAutoAndManualRefresh() {
        for (manual in listOf(false, true)) {
            val root = newTempRoot("g3b-r1-stop-$manual-")
            val kp = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val scheduler = G3bManualScheduler()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AStop"
            val v1 = manifest("demo.r1.stop", path = "/v1/synthesize")
            val v2 = manifest("demo.r1.stop", path = "/v2/synthesize")

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler).use { gw ->
                val idA = bindDev(gw, docs, treeUri, "a", "a.json", v1)
                val genV1 = gw.getPluginState(idA)!!.generation
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                docs.replaceTreeChildBytes(treeUri, "a", v2.toByteArray(Charsets.UTF_8))
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val closedFlag = AtomicBoolean(false)
                val blockOnce = AtomicBoolean(true)
                docs.childStreamInterceptor = { _, _, bytes ->
                    if (blockOnce.compareAndSet(true, false)) {
                        object : InputStream() {
                            private val inner = ByteArrayInputStream(bytes)
                            override fun read(): Int = inner.read()
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                entered.countDown()
                                release.await(5, TimeUnit.SECONDS)
                                return inner.read(b, off, len)
                            }
                            override fun close() {
                                closedFlag.set(true)
                                inner.close()
                            }
                        }
                    } else {
                        ByteArrayInputStream(bytes)
                    }
                }

                gw.devWatcher.start()
                val exec = Executors.newSingleThreadExecutor()
                val future = exec.submit {
                    if (manual) gw.devWatcher.refreshNow(idA) else scheduler.runPendingSubmitted()
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                val eventsBeforeStop = events.size
                gw.devWatcher.stop()
                assertTrue("Stream must be closed during stop (manual=$manual)", closedFlag.get())

                release.countDown()
                future.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals("Stopped scan must not apply V2 (manual=$manual)", genV1, gw.getPluginState(idA)!!.generation)
                assertEquals("Stopped scan must not emit late events (manual=$manual)", eventsBeforeStop, events.size)
            }
        }
    }

    // ---- Group 6: Directory-level grant ownership across restart & preview cancel ----

    @Test
    fun group6_directoryGrantOwnershipAcrossRestart_andPreviewCancelReleasesExclusiveGrant() {
        val root = newTempRoot("g3b-r1-grant-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AGrants"

        val idA: FilePluginId
        val idB: FilePluginId
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.ga"))
            idB = bindDev(gw, docs, treeUri, "b", "b.json", manifest("demo.r1.gb"))
            assertTrue(gw.devWatcher.unbind(idA))
            // Still referenced by B -> MUST NOT release!
            assertTrue(docs.releasedPermissions.isEmpty())
        }

        // After restart, unbinding B (the last binding on the directory) MUST release once!
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertTrue(gw2.devWatcher.unbind(idB))
            assertEquals(listOf(treeUri), docs.releasedPermissions)
        }

        // Preview-only then stop releases exclusive grant immediately.
        val root2 = newTempRoot("g3b-r1-grant-prev-")
        val docs2 = G3bFakeDocumentAccess()
        FileTtsHostGateway.openForTest(root2, transport, kp, docs2, signals).use { gw ->
            val bytes = manifest("demo.r1.gp").toByteArray(Charsets.UTF_8)
            docs2.putTreeChild(treeUri, FileTtsChildDocument("p", "p.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
            docs2.putTreeChild(treeUri, FileTtsChildDocument("tmp", "p.json.tmp", "application/octet-stream", 1L, bytes.size.toLong(), false), bytes)
            docs2.putTreeChild(treeUri, FileTtsChildDocument("sub", "nested", null, 1L, null, true), ByteArray(0))

            // Direct previewBind must reject temp files, subdirectories, and unknown docs (releasing exclusive grant).
            assertAdapterError(FileTtsAdapterErrorCode.INVALID_CANDIDATE) {
                gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "tmp", true)
            }
            assertAdapterError(FileTtsAdapterErrorCode.INVALID_CANDIDATE) {
                gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "sub", true)
            }
            assertAdapterError(FileTtsAdapterErrorCode.INVALID_CANDIDATE) {
                gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "non-direct-id", true)
            }

            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "p", true)
            val releasedBeforeStop = docs2.releasedPermissions.size
            gw.devWatcher.stop()
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.devWatcher.confirmBind(preview.previewToken, true)
            }
            assertEquals(releasedBeforeStop + 1, docs2.releasedPermissions.size)
        }
    }

    @Test
    fun group6_transientPermissionCheckError_doesNotPermanentlyPauseBinding() {
        val root = newTempRoot("g3b-r1-perm-transient-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATransientPerm"
        val transientPerm = AtomicBoolean(false)
        val wrappedDocs = object : FileTtsDocumentAccess by docs {
            override fun checkDirectoryReadPermission(
                treeRef: FileTtsTreeRef,
                expectedMode: DevPermissionMode
            ): DirectoryPermissionCheckResult =
                if (transientPerm.get()) DirectoryPermissionCheckResult.TRANSIENT_ERROR
                else docs.checkDirectoryReadPermission(treeRef, expectedMode)
        }

        FileTtsHostGateway.openForTest(root, transport, kp, wrappedDocs, signals).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r1.tp"))
            val events = CopyOnWriteArrayList<FileTtsDevEvent>()
            gw.devWatcher.addEventListener { events.add(it) }

            transientPerm.set(true)
            gw.devWatcher.refreshNow(idA)
            assertNull(gw.devWatcher.getBinding(idA)?.pausedReason)
            assertTrue(events.any { it.eventType == FileTtsDevEventType.READ_ERROR_KEPT_PREVIOUS })
            assertFalse(events.any { it.eventType == FileTtsDevEventType.PERMISSION_REVOKED })
        }
    }

    // ---- Normal controls: remove+reinstall with stale scan discard & rollback hold across reopen ----

    @Test
    fun normalControl_removeAndReinstallDiscardsStaleScan_andRollbackHoldPersistsAcrossReopen() {
        val root = newTempRoot("g3b-r1-ctrl-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ACtrl"
        val v1 = manifest("demo.r1.ctrl", path = "/v1/synthesize")
        val v2 = manifest("demo.r1.ctrl", path = "/v2/synthesize")

        val idA: FilePluginId
        val rolledBackGen: Long
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", v1)
            val oldAuth = gw.getPluginState(idA)!!.authInstanceId

            // Start slow scan on V2, remove + reinstall V1 while blocked.
            docs.replaceTreeChildBytes(treeUri, "a", v2.toByteArray(Charsets.UTF_8))
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val once = AtomicBoolean(true)
            docs.childStreamInterceptor = { _, _, bytes ->
                if (once.compareAndSet(true, false)) {
                    object : InputStream() {
                        private val inner = ByteArrayInputStream(bytes)
                        override fun read(): Int = inner.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            entered.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            return inner.read(b, off, len)
                        }
                    }
                } else {
                    ByteArrayInputStream(bytes)
                }
            }

            val exec = Executors.newSingleThreadExecutor()
            val f = exec.submit { gw.devWatcher.refreshNow(idA) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            assertTrue(gw.remove(idA))
            docs.replaceTreeChildBytes(treeUri, "a", v1.toByteArray(Charsets.UTF_8))
            val freshPreview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
            gw.devWatcher.confirmBind(freshPreview.previewToken, autoReloadEnabled = true)
            val freshGen = gw.getPluginState(idA)!!.generation
            assertNotEquals(oldAuth, gw.getPluginState(idA)!!.authInstanceId)

            release.countDown()
            f.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()
            assertEquals(freshGen, gw.getPluginState(idA)!!.generation)

            // Upgrade to V2, rollback to V1.
            docs.childStreamInterceptor = null
            docs.replaceTreeChildBytes(treeUri, "a", v2.toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            val v2Gen = gw.getPluginState(idA)!!.generation
            assertTrue(v2Gen > freshGen)
            rolledBackGen = gw.rollback(idA, v2Gen).generation
        }

        val scheduler2 = G3bManualScheduler()
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler2).use { gw2 ->
            gw2.devWatcher.start()
            scheduler2.runDueOnce()
            gw2.devWatcher.refreshNow(idA)
            assertEquals(DevBindingPauseReason.ROLLED_BACK_HOLD, gw2.devWatcher.getBinding(idA)?.pausedReason)
            assertEquals(rolledBackGen, gw2.getPluginState(idA)!!.generation)

            gw2.devWatcher.resumeTracking(idA)
            gw2.devWatcher.refreshNow(idA)
            assertTrue(gw2.getPluginState(idA)!!.generation > rolledBackGen)
        }
    }
}
