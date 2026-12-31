package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevBindingPauseReason
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEvent
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEventType
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevScanConfig
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsCancellationSignal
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class FileTtsG3bDevAutoReloadTest {

    private fun newTempRoot(): File =
        Files.createTempDirectory("legado-g3b-dev-").toFile()

    private fun devManifest(
        pluginId: String = "demo.g3b.dev",
        version: String = "1.0.0",
        pathTag: String = "v1",
        targetOrigin: String = "https://127.0.0.1:8443",
        includeSecondSpeaker: Boolean = false
    ): String {
        val extraSpeaker = if (includeSecondSpeaker) {
            """, { "id": "voice-b", "name": "Voice B", "param": "vb", "sampleRate": 16000 }"""
        } else {
            ""
        }
        return """
            {
              "schemaVersion": "legado.tts/v1",
              "runtime": "http-template",
              "pluginId": "$pluginId",
              "name": "Dev Plugin $pathTag",
              "version": "$version",
              "description": "G3B dev auto reload $pathTag",
              "capabilities": ["http_synthesis"],
              "engine": {
                "id": "main",
                "displayName": "Dev Engine $pathTag",
                "mode": "online",
                "maxConcurrency": 2
              },
              "network": {
                "allowedTargets": ["$targetOrigin"]
              },
              "configFields": [
                { "key": "token", "label": "Token", "type": "SECRET", "required": true }
              ],
              "speakers": [
                { "id": "voice-a", "name": "Voice A", "param": "va", "sampleRate": 16000 }$extraSpeaker
              ],
              "request": {
                "method": "POST",
                "url": "$targetOrigin/dev/$pathTag",
                "headers": { "X-Dev-Token": "{{config.token}}" },
                "jsonBody": { "text": "{{request.text}}", "voice": "{{speaker.param}}" }
              },
              "response": {
                "format": "audio/wav",
                "maxBytes": 1048576
              }
            }
        """.trimIndent()
    }

    @Test
    fun devLifecycle_v1_sameVersionSameLenSameTimeV2_badV3_reopen_rollbackStaysV1UntilResumed() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val scheduler = G3bManualScheduler()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATtsDev"
        val docId = "primary:TtsDev/dev.json"
        val fixedMtime = 1_700_000_000_123L
        val v1Bytes = devManifest(version = "1.0.0", pathTag = "v1").toByteArray(Charsets.UTF_8)
        val v2Bytes = devManifest(version = "1.0.0", pathTag = "v2").toByteArray(Charsets.UTF_8)
        assertEquals("V1 and V2 must share exact byte length", v1Bytes.size, v2Bytes.size)
        docs.putTreeChild(
            treeUri,
            FileTtsChildDocument(docId, "dev.json", "application/json", fixedMtime, v1Bytes.size.toLong(), false),
            v1Bytes
        )
        // Also put editor temp & subdirectory to prove filtering ignores them.
        docs.putTreeChild(
            treeUri,
            FileTtsChildDocument("tmp-1", "dev.json.tmp", "application/octet-stream", fixedMtime, 10L, false),
            "{bad".toByteArray(Charsets.UTF_8)
        )
        docs.putTreeChild(
            treeUri,
            FileTtsChildDocument("dir-1", "subdir", null, fixedMtime, null, true),
            ByteArray(0)
        )

        val transport = G3bRecordingTransport { req, _ ->
            val tag = if (req.url.contains("/dev/v2")) "WAV_V2" else "WAV_V1"
            G3bRecordingTransport.wavResponse(tag)
        }
        val events = CopyOnWriteArrayList<FileTtsDevEvent>()
        val pluginId = FilePluginId(FilePluginSource.DEV, "demo.g3b.dev")
        var v2Gen = 0L
        var v1SpeakerCode = ""
        var v1EngineCode = ""
        var secretVal = "DEV_SECRET_SYNTH_01"

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler).use { gw ->
            gw.devWatcher.addEventListener { events.add(it) }
            // Default OFF
            assertFalse(gw.devWatcher.isRunning())

            val candidates = gw.devWatcher.listBindableCandidates(FileTtsTreeRef(treeUri))
            assertEquals(listOf("dev.json"), candidates.map { it.displayName })

            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId, persistablePermissionRequested = true)
            assertEquals(FileTtsPreflightKind.FIRST_INSTALL, preview.preflightReport.kind)
            val binding = gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
            assertTrue(binding.autoReloadEnabled)
            assertNull(binding.pausedReason)

            gw.replaceSecrets(gw.getPluginState(pluginId)!!.toSecretWriteExpectation(), mapOf("token" to secretVal))
            val provider = gw.getProvider(pluginId)!!
            val s1 = gw.getPluginState(pluginId)!!
            v1SpeakerCode = s1.speakerCodes.single()
            v1EngineCode = s1.engineId.canonicalEngineCode

            val r1 = provider.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "d1", engineCode = v1EngineCode, speakerCode = v1SpeakerCode, text = "hello"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.endsWith("/dev/v1"))
            val r1Audio = r1.audio as io.legado.tts.plugin.api.TtsAudioData.Pcm16Mono
            assertArrayEquals("WAV_V1".toByteArray(Charsets.US_ASCII), r1Audio.bytes)

            gw.devWatcher.start()
            scheduler.runPendingSubmitted()

            // Save V2 with SAME pluginId, SAME version, SAME byte length, SAME mtime, NO change signal -> periodic check picks it up!
            docs.replaceTreeChildBytes(treeUri, docId, v2Bytes, lastModifiedMs = fixedMtime, reportedSizeBytes = v2Bytes.size.toLong())
            scheduler.runPendingScheduled()

            val s2 = gw.getPluginState(pluginId)!!
            v2Gen = s2.generation
            assertTrue(s2.generation > s1.generation)
            assertEquals(v1SpeakerCode, s2.speakerCodes.single())
            val r2 = provider.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "d2", engineCode = v1EngineCode, speakerCode = v1SpeakerCode, text = "hello"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.endsWith("/dev/v2"))
            val r2Audio = r2.audio as io.legado.tts.plugin.api.TtsAudioData.Pcm16Mono
            assertArrayEquals("WAV_V2".toByteArray(Charsets.US_ASCII), r2Audio.bytes)
            assertNotEquals(r1.cacheIdentity.cacheKeyPrefix, r2.cacheIdentity.cacheKeyPrefix)
            assertTrue(events.any { it.eventType == FileTtsDevEventType.AUTO_RELOADED && it.previousCacheIdentity == r1.cacheIdentity && it.currentCacheIdentity == r2.cacheIdentity })

            // Save broken V3 -> must keep V2 active without bumping generation.
            docs.replaceTreeChildBytes(treeUri, docId, "{broken-json".toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(pluginId)
            val sAfterBad = gw.getPluginState(pluginId)!!
            assertEquals(v2Gen, sAfterBad.generation)
            assertTrue(events.any { it.eventType == FileTtsDevEventType.INVALID_CANDIDATE_KEPT_PREVIOUS })

            // Put V2 back on disk before reopen.
            docs.replaceTreeChildBytes(treeUri, docId, v2Bytes, lastModifiedMs = fixedMtime, reportedSizeBytes = v2Bytes.size.toLong())
            // Event log must never leak secret or raw tree URI.
            for (ev in events) {
                assertFalse(ev.toString().contains(secretVal))
                assertFalse(ev.toString().contains("content://"))
            }
        }

        // Reopen gateway -> rolls back to V1 while V2 is still sitting on disk!
        val scheduler2 = G3bManualScheduler()
        val events2 = CopyOnWriteArrayList<FileTtsDevEvent>()
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler2).use { gw2 ->
            gw2.devWatcher.addEventListener { events2.add(it) }
            val rolledBack = gw2.rollback(pluginId, v2Gen)
            assertTrue(rolledBack.generation > v2Gen)
            assertEquals(DevBindingPauseReason.ROLLED_BACK_HOLD, gw2.devWatcher.getBinding(pluginId)?.pausedReason)

            gw2.devWatcher.start()
            // Repeated manual + scheduled scans MUST NOT re-upgrade back to V2!
            repeat(3) {
                gw2.devWatcher.refreshNow(pluginId)
                scheduler2.runDueOnce()
            }
            val stillV1 = gw2.getPluginState(pluginId)!!
            assertEquals(rolledBack.generation, stillV1.generation)
            val provider2 = gw2.getProvider(pluginId)!!
            provider2.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "d3", engineCode = v1EngineCode, speakerCode = v1SpeakerCode, text = "hello"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.endsWith("/dev/v1"))

            // Explicit resume tracking re-enables auto-reload and upgrades to V2.
            gw2.devWatcher.resumeTracking(pluginId)
            gw2.devWatcher.refreshNow(pluginId)
            val resumedState = gw2.getPluginState(pluginId)!!
            assertTrue(resumedState.generation > rolledBack.generation)
            provider2.synthesizeWithMetadata(
                TtsSynthesisRequest(requestId = "d4", engineCode = v1EngineCode, speakerCode = v1SpeakerCode, text = "hello"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.endsWith("/dev/v2"))
        }
    }

    @Test
    fun targetOriginChange_neverAutoApplies_zeroTransportCalls_andRemovedSpeakerRequiresManualConfirm() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AReauth"
        val docId = "doc-reauth"
        val v1 = devManifest(pluginId = "demo.g3b.reauth", includeSecondSpeaker = true).toByteArray(Charsets.UTF_8)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docId, "reauth.json", "application/json", 1L, v1.size.toLong(), false), v1)

        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val events = CopyOnWriteArrayList<FileTtsDevEvent>()
        val pluginId = FilePluginId(FilePluginSource.DEV, "demo.g3b.reauth")

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            gw.devWatcher.addEventListener { events.add(it) }
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId)
            gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
            val v1Gen = gw.getPluginState(pluginId)!!.generation

            // Change target origin -> REAUTH_REQUIRED, 0 transport calls, binding stays V1.
            val newTarget = devManifest(
                pluginId = "demo.g3b.reauth",
                version = "2.0.0",
                pathTag = "new",
                targetOrigin = "https://127.0.0.1:9443",
                includeSecondSpeaker = true
            ).toByteArray(Charsets.UTF_8)
            docs.replaceTreeChildBytes(treeUri, docId, newTarget)
            gw.devWatcher.refreshNow(pluginId)

            assertEquals(0, transport.callCount.get())
            assertEquals(v1Gen, gw.getPluginState(pluginId)!!.generation)
            assertTrue(events.any { it.eventType == FileTtsDevEventType.REAUTH_REQUIRED })

            // Remove speaker (same origin) -> MANUAL_CONFIRMATION_REQUIRED, NOT auto-applied.
            val removedSp = devManifest(
                pluginId = "demo.g3b.reauth",
                version = "1.1.0",
                pathTag = "rmsp",
                includeSecondSpeaker = false
            ).toByteArray(Charsets.UTF_8)
            docs.replaceTreeChildBytes(treeUri, docId, removedSp)
            gw.devWatcher.refreshNow(pluginId)

            assertEquals(v1Gen, gw.getPluginState(pluginId)!!.generation)
            val manualEvent = events.last { it.eventType == FileTtsDevEventType.MANUAL_CONFIRMATION_REQUIRED }
            assertEquals(setOf("voice-b"), manualEvent.removedSpeakers)
            assertNotNull(manualEvent.pendingConfirmationToken)

            // Confirming manually applies the speaker-removal update.
            val applied = gw.devWatcher.confirmPendingDevUpdate(pluginId, manualEvent.pendingConfirmationToken!!, allowReauthorization = false)
            assertEquals("1.1.0", applied.version)
        }
    }

    @Test
    fun duplicateHints_documentReplacement_permissionRevoke_sharedGrantProtection_andStopInvalidation() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val scheduler = G3bManualScheduler()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AShared"
        docs.treePersistedByHost[treeUri] = true // Host already owns this grant -> we must NOT release it!
        val docA = "doc-a"
        val docB = "doc-b"
        val bytesA = devManifest(pluginId = "demo.g3b.shareda").toByteArray(Charsets.UTF_8)
        val bytesB = devManifest(pluginId = "demo.g3b.sharedb").toByteArray(Charsets.UTF_8)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docA, "a.json", "application/json", 1L, bytesA.size.toLong(), false), bytesA)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docB, "b.json", "application/json", 1L, bytesB.size.toLong(), false), bytesB)

        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val events = CopyOnWriteArrayList<FileTtsDevEvent>()
        val idA = FilePluginId(FilePluginSource.DEV, "demo.g3b.shareda")

        FileTtsHostGateway.openForTest(
            root, transport, kp, docs, signals,
            scheduler = scheduler,
            scanConfig = FileTtsDevScanConfig(debounceMs = 200L, periodicCheckIntervalMs = 5_000L)
        ).use { gw ->
            gw.devWatcher.addEventListener { events.add(it) }
            val pa = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docA, persistablePermissionRequested = true)
            val ba = gw.devWatcher.confirmBind(pa.previewToken, autoReloadEnabled = true)
            assertFalse(ba.ownsPersistableGrant)

            // Duplicate change hints coalesce via debounce cancellation.
            gw.devWatcher.start()
            scheduler.runPendingSubmitted()
            val beforeDebounces = scheduler.scheduled.size
            signals.emitChange(treeUri)
            signals.emitChange(treeUri)
            signals.emitChange(treeUri)
            val added = scheduler.scheduled.subList(beforeDebounces, scheduler.scheduled.size)
            assertEquals(3, added.size)
            assertTrue(added[0].cancelled.get())
            assertTrue(added[1].cancelled.get())
            assertFalse(added[2].cancelled.get())

            // Stop cancels pending timers & observers.
            gw.devWatcher.stop()
            assertEquals(0, signals.activeObserverCount.get())
            assertTrue(added[2].cancelled.get())

            // Replace docA with a DIFFERENT documentId having the same displayName -> DOCUMENT_IDENTITY_CHANGED.
            docs.removeTreeChild(treeUri, docA)
            docs.putTreeChild(treeUri, FileTtsChildDocument("doc-a-replaced", "a.json", "application/json", 2L, bytesA.size.toLong(), false), bytesA)
            gw.devWatcher.refreshNow(idA)
            assertEquals(DevBindingPauseReason.DOCUMENT_IDENTITY_CHANGED, gw.devWatcher.getBinding(idA)?.pausedReason)
            assertTrue(events.any { it.eventType == FileTtsDevEventType.DOCUMENT_IDENTITY_CHANGED })

            // Unbinding must NOT release a host-owned persistable permission.
            assertTrue(gw.devWatcher.unbind(idA))
            assertTrue(docs.releasedPermissions.isEmpty())
        }
    }

    @Test
    fun slowOldScanBarrier_cannotOverwriteNewerSave() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARace"
        val docId = "doc-race"
        val v1 = devManifest(pluginId = "demo.g3b.race", version = "1.0.0", pathTag = "v1").toByteArray(Charsets.UTF_8)
        val v2 = devManifest(pluginId = "demo.g3b.race", version = "1.0.0", pathTag = "v2").toByteArray(Charsets.UTF_8)
        val v3 = devManifest(pluginId = "demo.g3b.race", version = "1.0.0", pathTag = "v3").toByteArray(Charsets.UTF_8)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docId, "race.json", "application/json", 1L, v1.size.toLong(), false), v1)

        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val pluginId = FilePluginId(FilePluginSource.DEV, "demo.g3b.race")

        val slowEntered = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val slowOnce = AtomicBoolean(true)

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId)
            gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)

            // Intercept first refresh stream (V2) and block it until newer save (V3) completes.
            docs.replaceTreeChildBytes(treeUri, docId, v2)
            docs.childStreamInterceptor = { _, _, bytes ->
                if (slowOnce.compareAndSet(true, false)) {
                    object : InputStream() {
                        private val inner = ByteArrayInputStream(bytes)
                        private var paused = false
                        override fun read(): Int = inner.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (!paused) {
                                paused = true
                                slowEntered.countDown()
                                releaseSlow.await(5, TimeUnit.SECONDS)
                            }
                            return inner.read(b, off, len)
                        }
                    }
                } else {
                    ByteArrayInputStream(bytes)
                }
            }

            val pool = Executors.newSingleThreadExecutor()
            val slowFuture = pool.submit {
                gw.devWatcher.refreshNow(pluginId)
            }
            assertTrue(slowEntered.await(5, TimeUnit.SECONDS))

            // Newer save V3 runs and commits while slow V2 read is paused.
            docs.replaceTreeChildBytes(treeUri, docId, v3)
            gw.devWatcher.refreshNow(pluginId)
            val v3Sha = FileTtsIdentity.sha256Hex(v3)
            assertEquals(v3Sha, gw.getPluginState(pluginId)!!.contentSha256)

            // Release slow V2 read -> MUST be discarded as stale, leaving V3 active!
            releaseSlow.countDown()
            slowFuture.get(5, TimeUnit.SECONDS)
            pool.shutdownNow()

            assertEquals(v3Sha, gw.getPluginState(pluginId)!!.contentSha256)
            assertEquals(v3Sha, gw.devWatcher.getBinding(pluginId)!!.appliedContentSha256)
        }
    }

    @Test
    fun moreThan16ConsecutiveUnchangedOrBadDevScans_andRemoveReinstall_doNotBlockUpdates() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALoop"
        val docId = "doc-loop"
        val v1 = devManifest(pluginId = "demo.g3b.loop", version = "1.0.0", pathTag = "v1").toByteArray(Charsets.UTF_8)
        val v2 = devManifest(pluginId = "demo.g3b.loop", version = "1.0.0", pathTag = "v2").toByteArray(Charsets.UTF_8)
        docs.putTreeChild(treeUri, FileTtsChildDocument(docId, "loop.json", "application/json", 1L, v1.size.toLong(), false), v1)
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val pluginId = FilePluginId(FilePluginSource.DEV, "demo.g3b.loop")

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId)
            gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
            val v1Gen = gw.getPluginState(pluginId)!!.generation

            // 20 unchanged scans do not bump generation or exhaust staging slots.
            repeat(20) { gw.devWatcher.refreshNow(pluginId) }
            assertEquals(v1Gen, gw.getPluginState(pluginId)!!.generation)

            // 20 bad scans do not exhaust staging slots.
            docs.replaceTreeChildBytes(treeUri, docId, "{bad".toByteArray(Charsets.UTF_8))
            repeat(20) { gw.devWatcher.refreshNow(pluginId) }
            assertEquals(v1Gen, gw.getPluginState(pluginId)!!.generation)

            // Valid V2 still applies cleanly!
            docs.replaceTreeChildBytes(treeUri, docId, v2)
            gw.devWatcher.refreshNow(pluginId)
            assertEquals(FileTtsIdentity.sha256Hex(v2), gw.getPluginState(pluginId)!!.contentSha256)

            // Remove plugin -> binding pauses; manual re-bind required to resume.
            assertTrue(gw.remove(pluginId))
            assertEquals(DevBindingPauseReason.PLUGIN_DISABLED_OR_REMOVED, gw.devWatcher.getBinding(pluginId)?.pausedReason)
        }
    }
}
