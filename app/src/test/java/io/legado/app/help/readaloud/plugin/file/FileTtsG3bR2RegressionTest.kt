package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEvent
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEventType
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevScanConfig
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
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
import java.util.concurrent.atomic.AtomicReference

/**
 * Formal JVM regression suite covering all four G3B-R2 findings with deterministic barriers.
 */
class FileTtsG3bR2RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String,
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = g3bRegressionManifest("R2", pluginId, path, targetOrigin, version)

    private fun bindDev(
        gw: FileTtsHostGateway,
        docs: G3bFakeDocumentAccess,
        treeUri: String,
        docId: String,
        fileName: String,
        json: String
    ): FilePluginId = g3bBindDev(gw, docs, treeUri, docId, fileName, json)

    private fun assertAdapterError(expected: FileTtsAdapterErrorCode, block: () -> Unit) {
        try {
            block()
            fail("Expected FileTtsAdapterException($expected)")
        } catch (e: FileTtsAdapterException) {
            assertEquals("Unexpected error code: ${e.errorCode} (${e.message})", expected, e.errorCode)
        }
    }

    // ---- Group 1: Stale batch scan must never publish unbound document onto rebound binding ----

    @Test
    fun group1_staleBatchAfterSameContentRebind_ignoresOldFileV2_missing_andReauth() {
        val root = newTempRoot("g3b-r2-batch-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABatch"

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r2.a"))
            val idB = bindDev(gw, docs, treeUri, "b", "b.json", manifest("demo.r2.b"))
            gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "sec-a"))
            gw.replaceSecrets(gw.getPluginState(idB)!!.toSecretWriteExpectation(), mapOf("apiKey" to "sec-b"))

            val firstDoc = AtomicReference<String?>(null)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val blockOnce = AtomicBoolean(true)
            docs.childStreamInterceptor = { _, docId, bytes ->
                if (blockOnce.compareAndSet(true, false)) {
                    firstDoc.set(docId)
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
            val scanFuture = exec.submit { gw.devWatcher.refreshNow(null) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            val blocked = firstDoc.get()!!
            val otherId = if (blocked == "a") idB else idA
            val oldDocId = if (blocked == "a") "b" else "a"
            val newDocId = "${oldDocId}2"
            val oldFileName = "$oldDocId.json"
            val initialJson = manifest(otherId.pluginId, path = "/v1/synthesize")
            val oldGen = gw.getPluginState(otherId)!!.generation
            val oldCache = gw.currentCacheIdentity(otherId)!!

            // Rebind otherId to same-content newDocId while batch scan is blocked on first doc.
            docs.putTreeChild(
                treeUri,
                FileTtsChildDocument(newDocId, oldFileName, "application/json", 2L, initialJson.length.toLong(), false),
                initialJson.toByteArray(Charsets.UTF_8)
            )
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), newDocId, true, otherId, null, otherId)
            assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, preview.preflightReport.kind)
            gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)

            // Mutate OLD unbound document to /v2/ while newDocId stays /v1/.
            docs.replaceTreeChildBytes(
                treeUri,
                oldDocId,
                manifest(otherId.pluginId, path = "/v2/synthesize").toByteArray(Charsets.UTF_8)
            )

            release.countDown()
            scanFuture.get(5, TimeUnit.SECONDS)

            // New binding MUST stay untouched on /v1/ with exact same generation & cache identity!
            assertEquals(newDocId, gw.devWatcher.getBinding(otherId)?.documentId)
            assertEquals(oldGen, gw.getPluginState(otherId)!!.generation)
            assertEquals(oldCache, gw.currentCacheIdentity(otherId))
            assertNull(gw.devWatcher.getBinding(otherId)?.pausedReason)
            assertNull(gw.devWatcher.getPendingConfirmation(otherId))

            val provider = gw.getProvider(otherId)!!
            provider.synthesize(
                TtsSynthesisRequest("b-check", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.contains("/v1/"))

            // Repeat 1: block first doc again, remove old unbound doc while batch scan is blocked -> must NOT pause or emit missing on newDocId.
            val missingEntered = CountDownLatch(1)
            val missingRelease = CountDownLatch(1)
            val missingBlockOnce = AtomicBoolean(true)
            val missingFirstDoc = AtomicReference<String?>(null)
            val missingEvents = CopyOnWriteArrayList<FileTtsDevEvent>()
            gw.devWatcher.addEventListener { missingEvents.add(it) }
            docs.childStreamInterceptor = { _, docId, bytes ->
                if (missingBlockOnce.compareAndSet(true, false)) {
                    missingFirstDoc.set(docId)
                    object : InputStream() {
                        private val inner = ByteArrayInputStream(bytes)
                        override fun read(): Int = inner.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            missingEntered.countDown()
                            missingRelease.await(5, TimeUnit.SECONDS)
                            return inner.read(b, off, len)
                        }
                    }
                } else {
                    ByteArrayInputStream(bytes)
                }
            }
            val missingFuture = exec.submit { gw.devWatcher.refreshNow(null) }
            assertTrue(missingEntered.await(5, TimeUnit.SECONDS))
            val missingOtherId = if (missingFirstDoc.get() == "a") idB else idA
            val missingOldDocId = if (missingFirstDoc.get() == "a") "b" else "a"
            val missingNewDocId = "${missingOldDocId}2"
            val missingTargetJson = manifest(missingOtherId.pluginId, path = "/v1/synthesize")
            docs.putTreeChild(
                treeUri,
                FileTtsChildDocument(missingNewDocId, "$missingOldDocId.json", "application/json", 3L, missingTargetJson.length.toLong(), false),
                missingTargetJson.toByteArray(Charsets.UTF_8)
            )
            if (gw.devWatcher.getBinding(missingOtherId)?.documentId != missingNewDocId) {
                val pMissing = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), missingNewDocId, true, missingOtherId, null, missingOtherId)
                gw.devWatcher.confirmBind(pMissing.previewToken, autoReloadEnabled = true)
            }
            val missingGenBefore = gw.getPluginState(missingOtherId)!!.generation
            docs.removeTreeChild(treeUri, missingOldDocId)
            missingRelease.countDown()
            missingFuture.get(5, TimeUnit.SECONDS)
            assertNull(gw.devWatcher.getBinding(missingOtherId)?.pausedReason)
            assertEquals(missingGenBefore, gw.getPluginState(missingOtherId)!!.generation)
            assertTrue(
                "Old missing doc must not emit SOURCE_MISSING for rebound binding",
                missingEvents.none { it.pluginId == missingOtherId && it.eventType == FileTtsDevEventType.SOURCE_MISSING_KEPT_PREVIOUS }
            )

            // Repeat 2: restore old unbound doc, block first doc again, mutate old doc to reauth target (:9443) -> must NOT create pending confirmation.
            val reauthEntered = CountDownLatch(1)
            val reauthRelease = CountDownLatch(1)
            val reauthBlockOnce = AtomicBoolean(true)
            val reauthFirstDoc = AtomicReference<String?>(null)
            docs.putTreeChild(
                treeUri,
                FileTtsChildDocument(oldDocId, oldFileName, "application/json", 4L, initialJson.length.toLong(), false),
                initialJson.toByteArray(Charsets.UTF_8)
            )
            docs.childStreamInterceptor = { _, docId, bytes ->
                if (reauthBlockOnce.compareAndSet(true, false)) {
                    reauthFirstDoc.set(docId)
                    object : InputStream() {
                        private val inner = ByteArrayInputStream(bytes)
                        override fun read(): Int = inner.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            reauthEntered.countDown()
                            reauthRelease.await(5, TimeUnit.SECONDS)
                            return inner.read(b, off, len)
                        }
                    }
                } else {
                    ByteArrayInputStream(bytes)
                }
            }
            val reauthFuture = exec.submit { gw.devWatcher.refreshNow(null) }
            assertTrue(reauthEntered.await(5, TimeUnit.SECONDS))
            val reauthOtherId = if (reauthFirstDoc.get() == "a") idB else idA
            val reauthOldDocId = if (reauthFirstDoc.get() == "a") "b" else "a"
            val reauthNewDocId = "${reauthOldDocId}2"
            val reauthBaseJson = manifest(reauthOtherId.pluginId, path = "/v1/synthesize")
            docs.putTreeChild(
                treeUri,
                FileTtsChildDocument(reauthNewDocId, "$reauthOldDocId.json", "application/json", 5L, reauthBaseJson.length.toLong(), false),
                reauthBaseJson.toByteArray(Charsets.UTF_8)
            )
            if (gw.devWatcher.getBinding(reauthOtherId)?.documentId != reauthNewDocId) {
                val pReauth = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), reauthNewDocId, true, reauthOtherId, null, reauthOtherId)
                gw.devWatcher.confirmBind(pReauth.previewToken, autoReloadEnabled = true)
            }
            val reauthGenBefore = gw.getPluginState(reauthOtherId)!!.generation
            docs.replaceTreeChildBytes(
                treeUri,
                reauthOldDocId,
                manifest(reauthOtherId.pluginId, path = "/v1/synthesize", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8)
            )
            reauthRelease.countDown()
            reauthFuture.get(5, TimeUnit.SECONDS)
            assertNull(gw.devWatcher.getBinding(reauthOtherId)?.pausedReason)
            assertNull(gw.devWatcher.getPendingConfirmation(reauthOtherId))
            assertEquals(reauthGenBefore, gw.getPluginState(reauthOtherId)!!.generation)

            // Now edit the bound newDocId itself to /v3/ and confirm normal refresh upgrades cleanly.
            docs.replaceTreeChildBytes(
                treeUri,
                newDocId,
                manifest(otherId.pluginId, path = "/v3/synthesize").toByteArray(Charsets.UTF_8)
            )
            docs.childStreamInterceptor = null
            gw.devWatcher.refreshNow(otherId)
            assertTrue(gw.getPluginState(otherId)!!.generation > oldGen)
            provider.synthesize(
                TtsSynthesisRequest("b-check-v3", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.contains("/v3/"))
            exec.shutdownNow()
        }
    }

    // ---- Group 2: Stop during pre-commit staging read keeps V1 for BOTH auto & manual scans ----

    @Test
    fun group2_stopDuringPreCommitStagingRead_keepsV1AcrossReopenAndZeroLateEvents() {
        for (manual in listOf(false, true)) {
            val root = newTempRoot("g3b-r2-precommit-$manual-")
            val kp = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val scheduler = G3bManualScheduler()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APreCommit"
            val baseFs = DefaultFileTtsStoragePort()
            val blockStagedRead = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)

            val proxyPort = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(FileTtsStoragePort::class.java)
            ) { _, method, args ->
                val target = args?.getOrNull(0) as? File
                if (blockStagedRead.get() && method.name == "readBytes" && target?.parentFile?.name == "staging") {
                    blockStagedRead.set(false)
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                try {
                    method.invoke(baseFs, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            } as FileTtsStoragePort

            val idA: FilePluginId
            val genV1: Long
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxyPort).use { gw ->
                idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r2.pc", path = "/v1/synthesize"))
                genV1 = gw.getPluginState(idA)!!.generation
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r2.pc", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                gw.devWatcher.start()
                blockStagedRead.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val future = exec.submit {
                    if (manual) gw.devWatcher.refreshNow(idA) else scheduler.runPendingSubmitted()
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                val eventsAtStop = events.size
                gw.devWatcher.stop()
                assertEquals(genV1, gw.getPluginState(idA)!!.generation)

                release.countDown()
                future.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals("Pre-commit stop must keep V1 (manual=$manual)", genV1, gw.getPluginState(idA)!!.generation)
                assertEquals("Pre-commit stop must keep binding V1 (manual=$manual)", genV1, gw.devWatcher.getBinding(idA)?.appliedGeneration)
                assertEquals("Pre-commit stop must emit 0 late events (manual=$manual)", eventsAtStop, events.size)
            }

            // Reopen confirms V1 persisted cleanly; subsequent valid refresh succeeds.
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertEquals(genV1, gw2.getPluginState(idA)!!.generation)
                gw2.devWatcher.refreshNow(idA)
                assertTrue(gw2.getPluginState(idA)!!.generation > genV1)
            }
        }
    }

    // ---- Group 3: Concurrent release vs acquire on same tree serializes cleanly ----

    @Test
    fun group3_concurrentGrantReleaseAndAcquire_neverRevokesNewBindingAuthorization() {
        val root = newTempRoot("g3b-r2-grantrace-")
        val kp = G3bTestKeyProvider()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AGrantRace"
        val baseDocs = G3bFakeDocumentAccess()

        val held = AtomicBoolean(false)
        val releases = AtomicInteger(0)
        val blockRelease = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)

        val lockedDocs = object : FileTtsDocumentAccess by baseDocs {
            override fun acquireDirectoryPermission(
                treeRef: FileTtsTreeRef,
                persistableRequested: Boolean
            ): FileTtsDirectoryPermissionGrant {
                val owner = held.compareAndSet(false, true)
                return FileTtsDirectoryPermissionGrant(treeRef, DevPermissionMode.PERSISTABLE, ownsPersistableGrant = owner)
            }

            override fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean =
                held.get()

            override fun checkDirectoryReadPermission(
                treeRef: FileTtsTreeRef,
                expectedMode: DevPermissionMode
            ): io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult =
                if (held.get()) {
                    io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult.GRANTED
                } else {
                    io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult.REVOKED
                }

            override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) {
                if (blockRelease.compareAndSet(true, false)) {
                    entered.countDown()
                    releaseGate.await(5, TimeUnit.SECONDS)
                }
                held.set(false)
                releases.incrementAndGet()
            }
        }

        val idA: FilePluginId
        val idB: FilePluginId
        FileTtsHostGateway.openForTest(root, transport, kp, lockedDocs, signals).use { gw ->
            idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r2.ga"))
            val bBytes = manifest("demo.r2.gb").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)

            blockRelease.set(true)
            val exec = Executors.newFixedThreadPool(2)
            val unbindFuture = exec.submit { gw.devWatcher.unbind(idA) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            // Start binding B on a separate thread concurrently on the same tree while A's release is blocked.
            val bindStarted = CountDownLatch(1)
            val bindFuture = exec.submit<FilePluginId> {
                bindStarted.countDown()
                val p = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)
                gw.devWatcher.confirmBind(p.previewToken, autoReloadEnabled = true).pluginId
            }
            assertTrue(bindStarted.await(5, TimeUnit.SECONDS))
            // Confirm B is actually waiting/in-flight while release is still blocked (not serialized by a single-thread executor).
            assertFalse("B must not finish acquiring before A's blocked release completes", bindFuture.isDone)

            // Release the blocked releaseDirectoryPermission -> B completes acquiring/binding with valid permission.
            releaseGate.countDown()
            unbindFuture.get(5, TimeUnit.SECONDS)
            idB = bindFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            assertTrue("Directory permission must stay held for B", held.get())
            gw.devWatcher.refreshNow(idB)
            assertNull(gw.devWatcher.getBinding(idB)?.pausedReason)
        }

        // After restart, B still works and final unbind releases the exclusive grant once.
        FileTtsHostGateway.openForTest(root, transport, kp, lockedDocs, signals).use { gw2 ->
            val beforeFinalRelease = releases.get()
            assertTrue(gw2.devWatcher.unbind(idB))
            assertFalse(held.get())
            assertEquals(beforeFinalRelease + 1, releases.get())
        }
    }

    // ---- Group 4: Non-blocking main-thread lifecycle + cooperative manual import stream close ----

    @Test
    fun group4_stopDuringBlockedBindingWrite_andMainThreadCancelPreview_neverBlockOrDoMainThreadIO() {
        val root = newTempRoot("g3b-r2-main-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMain"
        val baseFs = DefaultFileTtsStoragePort()
        val onMain = AtomicBoolean(false)
        val mainThreadRef = AtomicReference<Thread?>(null)
        val blockWrite = AtomicBoolean(false)
        val writeOnMain = AtomicBoolean(false)
        val releaseOnMain = AtomicBoolean(false)
        val releaseDone = CountDownLatch(1)
        val releasedTrees = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val proxyPort = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FileTtsStoragePort::class.java)
        ) { _, method, args ->
            val target = args?.getOrNull(0) as? File
            if (target?.parentFile?.name == "dev-bindings" && method.name == "writeAtomic") {
                if (Thread.currentThread() === mainThreadRef.get()) writeOnMain.set(true)
                if (blockWrite.compareAndSet(true, false)) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                method.invoke(baseFs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        } as FileTtsStoragePort

        val wrappedDocs = object : FileTtsDocumentAccess by docs {
            override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) {
                if (Thread.currentThread() === mainThreadRef.get()) releaseOnMain.set(true)
                docs.releaseDirectoryPermission(treeRef)
                releasedTrees.add(treeRef.rawTreeUri)
                releaseDone.countDown()
            }
        }

        val clock = G3bFakeClock()
        FileTtsHostGateway.openForTest(
            root, transport, kp, wrappedDocs, signals,
            clock = clock,
            isMainThread = { onMain.get() && Thread.currentThread() === mainThreadRef.get() },
            storage = proxyPort,
            scanConfig = FileTtsDevScanConfig(previewTtlMs = 1_000L)
        ).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r2.main"))

            // Create a real pending confirmation (reauth target change) so main-thread expiry sweep has real work.
            docs.replaceTreeChildBytes(
                treeUri,
                "a",
                manifest("demo.r2.main", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8)
            )
            gw.devWatcher.refreshNow(idA)
            assertTrue(gw.devWatcher.getPendingConfirmation(idA) != null)

            // Block background setAutoReloadEnabled inside bindingStore.saveSnapshot.
            blockWrite.set(true)
            val exec = Executors.newFixedThreadPool(2)
            val editFuture = exec.submit { gw.devWatcher.setAutoReloadEnabled(idA, false) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            // Main-thread stop() MUST return immediately without blocking on bindingPersistLock!
            val stopReturned = CountDownLatch(1)
            val stopFuture = exec.submit {
                mainThreadRef.set(Thread.currentThread())
                onMain.set(true)
                try {
                    gw.devWatcher.stop()
                    stopReturned.countDown()
                } finally {
                    onMain.set(false)
                    mainThreadRef.set(null)
                }
            }
            assertTrue("Main-thread stop() must not block on disk write", stopReturned.await(1, TimeUnit.SECONDS))
            release.countDown()
            stopFuture.get(5, TimeUnit.SECONDS)
            editFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            // Re-establish a real pending confirmation and preview on an EXCLUSIVE tree.
            gw.devWatcher.setAutoReloadEnabled(idA, true)
            gw.devWatcher.refreshNow(idA)
            assertTrue(gw.devWatcher.getPendingConfirmation(idA) != null)

            val exclusiveTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AExclusiveCancel"
            val pBytes = manifest("demo.r2.cancel").toByteArray(Charsets.UTF_8)
            docs.putTreeChild(exclusiveTreeUri, FileTtsChildDocument("p", "p.json", "application/json", 1L, pBytes.size.toLong(), false), pBytes)
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(exclusiveTreeUri), "p", true)

            // Main-thread cancelPreview + expired pending confirmation sweep MUST perform zero I/O on caller thread.
            mainThreadRef.set(Thread.currentThread())
            onMain.set(true)
            try {
                assertTrue(gw.devWatcher.cancelPreview(preview.previewToken))
                clock.advanceBy(2_000L)
                assertNull(gw.devWatcher.getPendingConfirmation(idA))
            } finally {
                onMain.set(false)
                mainThreadRef.set(null)
            }
            assertTrue("Async exclusive tree release must complete off main thread", releaseDone.await(5, TimeUnit.SECONDS))
            assertTrue(releasedTrees.contains(exclusiveTreeUri))
            assertFalse("No binding write allowed on main thread", writeOnMain.get())
            assertFalse("No permission release allowed on main thread", releaseOnMain.get())
        }
    }

    @Test
    fun group4_closeDuringCooperativeManualImport_exitsWithoutExternalUnblockAndReopensCleanly() {
        val root = newTempRoot("g3b-r2-manualclose-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val uri = "content://com.example.docs/coop-import"

        val entered = CountDownLatch(1)
        val wokeByClose = CountDownLatch(1)
        val closedFlag = AtomicBoolean(false)

        docs.putImportDoc(uri, "coop.json", manifest("demo.r2.coop").toByteArray(Charsets.UTF_8)) {
            object : InputStream() {
                override fun read(): Int = read(ByteArray(1), 0, 1)
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    entered.countDown()
                    try {
                        wokeByClose.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        throw IOException("interrupted")
                    }
                    throw IOException("stream closed")
                }
                override fun close() {
                    closedFlag.set(true)
                    wokeByClose.countDown()
                }
            }
        }

        val gw = FileTtsHostGateway.openForTest(root, transport, kp, docs, signals)
        val exec = Executors.newSingleThreadExecutor()
        val importFuture = exec.submit<String> {
            try {
                gw.manualImporter.beginImport(FileTtsDocumentRef(uri))
                "ACCEPTED"
            } catch (e: FileTtsAdapterException) {
                e.errorCode.name
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        // Close WITHOUT any external unblock: cooperative stream close wakes read() immediately!
        gw.close()
        assertTrue("Cooperative import stream must be closed", closedFlag.get())
        assertEquals("CLOSED", importFuture.get(5, TimeUnit.SECONDS))
        assertTrue(gw.awaitClosed(5_000L))
        assertTrue(gw.isFullyClosed())
        exec.shutdownNow()

        // Same root reopens cleanly immediately after close!
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertNull(gw2.getPluginState(FilePluginId(FilePluginSource.IMPORTED, "demo.r2.coop")))
        }
    }
}
