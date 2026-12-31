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
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsReadCancellation
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PrintWriter
import java.io.StringWriter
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
 * Formal JVM regression suite covering all three G3B-R6 remediation groups with deterministic barriers.
 */
class FileTtsG3bR6RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String,
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = g3bRegressionManifest("R6", pluginId, path, targetOrigin, version)

    private fun bindDev(
        gw: FileTtsHostGateway,
        docs: G3bFakeDocumentAccess,
        treeUri: String,
        docId: String,
        fileName: String,
        json: String
    ): FilePluginId = g3bBindDev(gw, docs, treeUri, docId, fileName, json)

    private fun fullStackTrace(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    private fun TrackedGrantDocs(
        base: G3bFakeDocumentAccess,
        ownsGrant: Boolean = true,
        temporaryMode: Boolean = false
    ): G3bTrackedGrantDocs = G3bTrackedGrantDocs(base, ownsGrant = ownsGrant, temporaryMode = temporaryMode)

    private fun storageProxy(
        baseFs: FileTtsStoragePort,
        commits: AtomicInteger = AtomicInteger(0),
        blockLedger: AtomicBoolean = AtomicBoolean(false),
        blockAfterCommit: AtomicBoolean = AtomicBoolean(false),
        failBindingWrite: AtomicBoolean = AtomicBoolean(false),
        entered: AtomicReference<CountDownLatch> = AtomicReference(CountDownLatch(1)),
        go: AtomicReference<CountDownLatch> = AtomicReference(CountDownLatch(1))
    ): FileTtsStoragePort = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(FileTtsStoragePort::class.java)
    ) { _, method, args ->
        val target = args?.getOrNull(0) as? File
        if (failBindingWrite.get() && target?.parentFile?.name == "dev-bindings" && method.name == "writeAtomic") {
            throw IOException("injected dev-bindings write failure")
        }
        if (method.name == "commitIndexAtomic") {
            commits.incrementAndGet()
        }
        if (method.name == "readBytes" && target?.name == "commit-ledger.json" && blockLedger.compareAndSet(true, false)) {
            entered.get().countDown()
            assertTrue(go.get().await(5, TimeUnit.SECONDS))
        }
        val result = try {
            method.invoke(baseFs, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
        if (method.name == "commitIndexAtomic" && blockAfterCommit.compareAndSet(true, false)) {
            entered.get().countDown()
            assertTrue(go.get().await(5, TimeUnit.SECONDS))
        }
        result
    } as FileTtsStoragePort

    // ---- Group 1: In-flight confirmation invalidation before commit & late event suppression ----

    @Test
    fun group1_confirmPendingDevUpdate_invalidatedBeforeCommitByBackNextOrStop_keepsV1AndSecrets() {
        for (mode in listOf("control", "back", "next", "stop")) {
            val root = newTempRoot("g3b-r6-confirm-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AConfirm"
            val commits = AtomicInteger(0)
            val blockLedger = AtomicBoolean(false)
            val entered = AtomicReference(CountDownLatch(1))
            val go = AtomicReference(CountDownLatch(1))
            val proxy = storageProxy(
                DefaultFileTtsStoragePort(),
                commits = commits,
                blockLedger = blockLedger,
                entered = entered,
                go = go
            )

            val idA: FilePluginId
            val genV1: Long
            val v1Json = manifest("demo.r6.cp", path = "/v1/synthesize", targetOrigin = "https://127.0.0.1:8443")
            val target9443 = manifest("demo.r6.cp", path = "/v1/synthesize", targetOrigin = "https://127.0.0.1:9443")
            val target9555 = manifest("demo.r6.cp", path = "/v1/synthesize", targetOrigin = "https://127.0.0.1:9555")

            val scheduler = G3bManualScheduler()
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxy).use { gw ->
                idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", v1Json)
                gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "fixture-a"))
                genV1 = gw.getPluginState(idA)!!.generation
                val cacheV1 = gw.currentCacheIdentity(idA)!!

                baseDocs.replaceTreeChildBytes(treeUri, "a", target9443.toByteArray(Charsets.UTF_8))
                gw.devWatcher.refreshNow(idA)
                val token9443 = gw.devWatcher.getPendingConfirmation(idA)!!.token

                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }
                gw.devWatcher.start()

                val commitsBefore = commits.get()
                entered.set(CountDownLatch(1))
                go.set(CountDownLatch(1))
                blockLedger.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val confirmFuture = exec.submit<String> {
                    try {
                        gw.devWatcher.confirmPendingDevUpdate(idA, token9443, allowReauthorization = true)
                        "OK"
                    } catch (e: FileTtsAdapterException) {
                        e.errorCode.name
                    }
                }
                assertTrue("Expected ledger barrier for $mode", entered.get().await(5, TimeUnit.SECONDS))
                assertEquals(commitsBefore, commits.get())

                var token9555: String? = null
                try {
                    when (mode) {
                        "back" -> {
                            baseDocs.replaceTreeChildBytes(treeUri, "a", v1Json.toByteArray(Charsets.UTF_8))
                            gw.devWatcher.refreshNow(idA)
                        }
                        "next" -> {
                            baseDocs.replaceTreeChildBytes(treeUri, "a", target9555.toByteArray(Charsets.UTF_8))
                            gw.devWatcher.refreshNow(idA)
                            token9555 = gw.devWatcher.getPendingConfirmation(idA)?.token
                            assertNotNull("Expected new :9555 candidate", token9555)
                        }
                        "stop" -> gw.devWatcher.stop()
                    }
                } finally {
                    val eventsBeforeRelease = events.size
                    go.get().countDown()
                    val outcome = confirmFuture.get(5, TimeUnit.SECONDS)
                    exec.shutdownNow()

                    if (mode == "control") {
                        assertEquals("OK", outcome)
                        assertEquals(commitsBefore + 1, commits.get())
                        assertTrue(gw.getPluginState(idA)!!.generation > genV1)
                        assertNull(gw.devWatcher.getPendingConfirmation(idA))
                    } else {
                        val expectedCode = if (mode == "stop") {
                            FileTtsAdapterErrorCode.CANCELLED.name
                        } else {
                            FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT.name
                        }
                        assertEquals("Unexpected outcome for $mode", expectedCode, outcome)
                        assertEquals("No commit allowed for $mode", commitsBefore, commits.get())
                        assertEquals(genV1, gw.getPluginState(idA)!!.generation)
                        assertEquals(cacheV1, gw.currentCacheIdentity(idA))
                        assertTrue("Original secrets must remain intact for $mode", gw.getPluginState(idA)!!.hasConfiguredSecrets)
                        assertEquals("Zero late events allowed for $mode", eventsBeforeRelease, events.size)
                        if (mode == "next") {
                            assertEquals(token9555, gw.devWatcher.getPendingConfirmation(idA)?.token)
                            val applied = gw.devWatcher.confirmPendingDevUpdate(idA, token9555!!, allowReauthorization = true)
                            assertTrue(applied.generation > genV1)
                            assertEquals(
                                FileTtsIdentity.sha256Hex(target9555.toByteArray(Charsets.UTF_8)),
                                applied.contentSha256
                            )
                        }
                        if (mode == "stop") {
                            // Immediate restart + refresh still works cleanly.
                            gw.devWatcher.start()
                            baseDocs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r6.cp", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                            gw.devWatcher.refreshNow(idA)
                            assertTrue(gw.getPluginState(idA)!!.generation > genV1)
                        }
                    }
                    assertEquals(0, transport.requests.size)
                }
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                if (mode == "back") {
                    assertEquals(genV1, gw2.getPluginState(idA)!!.generation)
                    assertTrue(gw2.getPluginState(idA)!!.hasConfiguredSecrets)
                } else {
                    assertTrue(gw2.getPluginState(idA)!!.generation > genV1)
                }
            }
        }
    }

    @Test
    fun group1_confirmPendingDevUpdate_sameRescanAndStopAfterDurableCommit() {
        for (mode in listOf("same", "after")) {
            val root = newTempRoot("g3b-r6-sameafter-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ASameAfter"
            val commits = AtomicInteger(0)
            val blockLedger = AtomicBoolean(false)
            val blockAfterCommit = AtomicBoolean(false)
            val entered = AtomicReference(CountDownLatch(1))
            val go = AtomicReference(CountDownLatch(1))
            val proxy = storageProxy(
                DefaultFileTtsStoragePort(),
                commits = commits,
                blockLedger = blockLedger,
                blockAfterCommit = blockAfterCommit,
                entered = entered,
                go = go
            )

            val idA: FilePluginId
            val genV1: Long
            val v1Json = manifest("demo.r6.sa", targetOrigin = "https://127.0.0.1:8443")
            val target9443 = manifest("demo.r6.sa", targetOrigin = "https://127.0.0.1:9443")

            val scheduler = G3bManualScheduler()
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxy).use { gw ->
                idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", v1Json)
                genV1 = gw.getPluginState(idA)!!.generation
                baseDocs.replaceTreeChildBytes(treeUri, "a", target9443.toByteArray(Charsets.UTF_8))
                gw.devWatcher.refreshNow(idA)
                val token9443 = gw.devWatcher.getPendingConfirmation(idA)!!.token

                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }
                val commitsBefore = commits.get()
                entered.set(CountDownLatch(1))
                go.set(CountDownLatch(1))
                if (mode == "after") blockAfterCommit.set(true) else blockLedger.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val confirmFuture = exec.submit<String> {
                    try {
                        gw.devWatcher.confirmPendingDevUpdate(idA, token9443, allowReauthorization = true)
                        "OK"
                    } catch (e: FileTtsAdapterException) {
                        e.errorCode.name
                    }
                }
                assertTrue(entered.get().await(5, TimeUnit.SECONDS))

                val eventsBeforeRelease: Int
                if (mode == "same") {
                    gw.devWatcher.refreshNow(idA)
                    eventsBeforeRelease = events.size
                } else {
                    gw.devWatcher.stop()
                    eventsBeforeRelease = events.size
                }
                go.get().countDown()
                val outcome = confirmFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals("OK", outcome)
                assertEquals(commitsBefore + 1, commits.get())
                assertTrue(gw.getPluginState(idA)!!.generation > genV1)
                assertNull("No stale pending confirmation should remain ($mode)", gw.devWatcher.getPendingConfirmation(idA))
                if (mode == "after") {
                    assertEquals("Zero late events allowed after durable commit + stop", eventsBeforeRelease, events.size)
                } else {
                    try {
                        gw.devWatcher.confirmPendingDevUpdate(idA, token9443, allowReauthorization = true)
                        fail("Duplicate confirmation must fail")
                    } catch (e: FileTtsAdapterException) {
                        assertEquals(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT, e.errorCode)
                    }
                }
            }
        }
    }

    @Test
    fun group1_confirmBind_stoppedOrClosedBeforeCommit_abortsAndReleasesLastGrant() {
        for (mode in listOf("update-stop", "update-close", "first-stop-release")) {
            val root = newTempRoot("g3b-r6-bindstop-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABindStop"
            val commits = AtomicInteger(0)
            val blockLedger = AtomicBoolean(false)
            val entered = AtomicReference(CountDownLatch(1))
            val go = AtomicReference(CountDownLatch(1))
            val proxy = storageProxy(
                DefaultFileTtsStoragePort(),
                commits = commits,
                blockLedger = blockLedger,
                entered = entered,
                go = go
            )

            val idA: FilePluginId?
            val genBefore: Long
            val scheduler = G3bManualScheduler()
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxy).use { gw ->
                if (mode.startsWith("update")) {
                    idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r6.bs", path = "/v1/synthesize"))
                    genBefore = gw.getPluginState(idA)!!.generation
                    baseDocs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r6.bs", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                } else {
                    idA = null
                    genBefore = 0L
                    val bytes = manifest("demo.r6.bs.first").toByteArray(Charsets.UTF_8)
                    baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
                }
                val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                val commitsBefore = commits.get()
                entered.set(CountDownLatch(1))
                go.set(CountDownLatch(1))
                blockLedger.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val bindFuture = exec.submit<String> {
                    try {
                        gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
                        "OK"
                    } catch (e: FileTtsAdapterException) {
                        e.errorCode.name
                    }
                }
                assertTrue(entered.get().await(5, TimeUnit.SECONDS))
                assertEquals(commitsBefore, commits.get())

                if (mode == "update-close") gw.devWatcher.close() else gw.devWatcher.stop()
                val eventsAfterStop = events.size
                go.get().countDown()
                val outcome = bindFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals(
                    if (mode == "update-close") FileTtsAdapterErrorCode.CLOSED.name else FileTtsAdapterErrorCode.CANCELLED.name,
                    outcome
                )
                assertEquals(commitsBefore, commits.get())
                assertEquals(eventsAfterStop, events.size)
                if (mode == "first-stop-release") {
                    assertFalse("Exclusive grant must be released after failed first bind", docs.held.get())
                    assertEquals(1, docs.releases.get())
                }
            }

            if (mode.startsWith("update")) {
                FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                    assertEquals(genBefore, gw2.getPluginState(idA!!)!!.generation)
                    assertEquals(genBefore, gw2.devWatcher.getBinding(idA)!!.appliedGeneration)
                }
            }
        }
    }

    // ---- Group 2: Whitelist error classification prevents echoing untrusted manifest contents ----

    @Test
    fun group2_malformedManifestsWithMarker_bothPreviewAndManualImport_neverLeakMarkerOrCause() {
        val marker = "synth-private-marker-7741"
        val valid = manifest("demo.r6.redact")
        val cases = listOf(
            "broken-json" to "{broken $marker",
            "body-template" to valid.replace("{{request.text}}", "{{$marker}}"),
            "auth-template" to valid.replace("Bearer {{config.apiKey}}", "Bearer {{$marker}}"),
            "duplicate-key" to """{"$marker":1,"$marker":2}""",
            "bad-target" to valid.replace("https://127.0.0.1:8443", "content://test/$marker")
        )

        for (manual in listOf(false, true)) {
            for ((name, payload) in cases) {
                val root = newTempRoot("g3b-r6-redact-$manual-$name-")
                val kp = G3bTestKeyProvider()
                val baseDocs = G3bFakeDocumentAccess()
                val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
                val signals = G3bFakeChangeSignalFactory()
                val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
                val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARedact"
                val payloadBytes = payload.toByteArray(Charsets.UTF_8)
                val closeCount = AtomicInteger(0)

                val access = object : FileTtsDocumentAccess by docs {
                    override fun openChildDocument(
                        treeRef: FileTtsTreeRef,
                        documentId: String,
                        cancellation: FileTtsReadCancellation?
                    ): FileTtsOpenedDocument = FileTtsOpenedDocument(
                        "bad.json",
                        payloadBytes.size.toLong(),
                        object : InputStream() {
                            private val inner = ByteArrayInputStream(payloadBytes)
                            override fun read(): Int = inner.read()
                            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
                            override fun close() { closeCount.incrementAndGet() }
                        }
                    )

                    override fun openDocumentForImport(
                        ref: FileTtsDocumentRef,
                        cancellation: FileTtsReadCancellation?
                    ): FileTtsOpenedDocument = openChildDocument(FileTtsTreeRef(treeUri), "a", cancellation)
                }

                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "bad.json", "application/json", 1L, payloadBytes.size.toLong(), false), payloadBytes)
                FileTtsHostGateway.openForTest(root, transport, kp, access, signals).use { gw ->
                    try {
                        if (manual) {
                            gw.manualImporter.beginImport(FileTtsDocumentRef("content://fixture/import"))
                        } else {
                            gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                        }
                        fail("Invalid manifest $name (manual=$manual) must be rejected")
                    } catch (e: FileTtsPluginException) {
                        val trace = fullStackTrace(e).lowercase()
                        assertFalse("Leaked marker in $name (manual=$manual): ${e.message}", trace.contains(marker))
                        assertNull("Cause must be stripped for $name (manual=$manual)", e.cause)
                        assertEquals("Suppressed must be empty for $name (manual=$manual)", 0, e.suppressed.size)
                        assertTrue(
                            "Diagnostics must not leak marker",
                            gw.devWatcher.recentBindingDiagnostics().none { it.lowercase().contains(marker) }
                        )
                    }
                    assertEquals(1, closeCount.get())
                    assertEquals(0, gw.manualImporter.pendingSessionCount())
                    if (!manual) {
                        assertFalse("Exclusive grant must be released after invalid preview $name", docs.held.get())
                    }
                }
            }
        }
    }

    // ---- Group 3: Initial confirmBind write failure grant cleanup; live reload TEMPORARY grant handling ----

    @Test
    fun group3_initialConfirmBindPersistenceFailure_directCloseAndRetry_handleOwnershipProperly() {
        for (mode in listOf("bg-close", "ui-close", "watcher-close", "retry-resume")) {
            val root = newTempRoot("g3b-r6-failbind-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AFailBind"
            val failBind = AtomicBoolean(false)
            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)
            val proxy = storageProxy(DefaultFileTtsStoragePort(), failBindingWrite = failBind)

            val gw = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() },
                storage = proxy
            )
            val bytes = manifest("demo.r6.fb").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
            val idA = preview.preflightReport.pluginId

            failBind.set(true)
            val ex: FileTtsBindingPersistenceException = try {
                gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
                throw AssertionError("Expected FileTtsBindingPersistenceException")
            } catch (e: FileTtsBindingPersistenceException) {
                e
            } finally {
                failBind.set(false)
            }
            assertNotNull(ex.committedPluginState)
            assertEquals(DevBindingPauseReason.BINDING_PERSISTENCE_FAILED, gw.devWatcher.getBinding(idA)?.pausedReason)

            when (mode) {
                "bg-close" -> {
                    gw.close()
                    assertTrue(gw.awaitClosed(3_000))
                }
                "ui-close" -> {
                    uiThread.set(Thread.currentThread())
                    onMain.set(true)
                    try {
                        gw.close()
                    } finally {
                        onMain.set(false)
                        uiThread.set(null)
                    }
                    assertTrue(gw.awaitClosed(3_000))
                }
                "watcher-close" -> {
                    gw.devWatcher.close()
                    gw.close()
                    assertTrue(gw.awaitClosed(3_000))
                }
                "retry-resume" -> {
                    val resumed = gw.devWatcher.resumeTracking(idA)
                    assertNull(resumed.pausedReason)
                    assertTrue(docs.held.get())
                    assertEquals(0, docs.releases.get())
                    gw.close()
                    assertTrue(gw.awaitClosed(3_000))
                }
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertEquals(1L, gw2.getPluginState(idA)!!.generation)
                if (mode == "retry-resume") {
                    assertEquals(1, gw2.devWatcher.listBindings().size)
                    assertTrue(docs.held.get())
                    gw2.devWatcher.refreshNow(idA)
                    assertNull(gw2.devWatcher.getBinding(idA)?.pausedReason)
                    assertTrue(gw2.devWatcher.unbind(idA))
                    assertEquals(1, docs.releases.get())
                    assertFalse(docs.held.get())
                } else {
                    assertEquals(0, gw2.devWatcher.listBindings().size)
                    assertFalse("Unpersisted exclusive grant must be released on close ($mode)", docs.held.get())
                    assertEquals(1, docs.releases.get())
                }
            }
        }
    }

    @Test
    fun group3_temporaryGrant_liveReloadPreservesWhenGranted_pausesOnRevokeAndNewInstance() {
        val root = newTempRoot("g3b-r6-tempgrant-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val docs = TrackedGrantDocs(baseDocs, ownsGrant = false, temporaryMode = true)
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATempGrant"

        val idA: FilePluginId
        val genV1: Long
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r6.tg", path = "/v1/synthesize"))
            genV1 = gw.getPluginState(idA)!!.generation

            // Same-session reload while TEMPORARY grant is still GRANTED keeps binding active.
            assertTrue(gw.devWatcher.reloadBindings())
            assertNull(gw.devWatcher.getBinding(idA)?.pausedReason)
            baseDocs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r6.tg", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertTrue(gw.getPluginState(idA)!!.generation > genV1)

            // Same-session real revoke followed by reloadBindings pauses binding as PERMISSION_LOST.
            docs.held.set(false)
            assertTrue(gw.devWatcher.reloadBindings())
            assertEquals(DevBindingPauseReason.PERMISSION_LOST, gw.devWatcher.getBinding(idA)?.pausedReason)
        }

        // Subcase B: Reopen from an active, unpaused TEMPORARY binding while provider still reports GRANTED.
        // New instance MUST conservatively pause as PERMISSION_LOST and refuse to advance version.
        val rootReopen = newTempRoot("g3b-r6-tempgrant-reopen-")
        val baseDocsReopen = G3bFakeDocumentAccess()
        val docsReopen = TrackedGrantDocs(baseDocsReopen, ownsGrant = false, temporaryMode = true)
        val idB: FilePluginId
        val genBeforeReopen: Long
        FileTtsHostGateway.openForTest(rootReopen, transport, kp, docsReopen, signals).use { gwActive ->
            idB = bindDev(gwActive, baseDocsReopen, treeUri, "b", "b.json", manifest("demo.r6.tg.reopen", path = "/v1/synthesize"))
            assertNull(gwActive.devWatcher.getBinding(idB)?.pausedReason)
            genBeforeReopen = gwActive.getPluginState(idB)!!.generation
            gwActive.close()
            assertTrue(gwActive.awaitClosed(3_000))
        }
        docsReopen.held.set(true)
        FileTtsHostGateway.openForTest(rootReopen, transport, kp, docsReopen, signals).use { gw2 ->
            assertEquals(DevBindingPauseReason.PERMISSION_LOST, gw2.devWatcher.getBinding(idB)?.pausedReason)
            baseDocsReopen.replaceTreeChildBytes(
                treeUri,
                "b",
                manifest("demo.r6.tg.reopen", path = "/v2/synthesize").toByteArray(Charsets.UTF_8)
            )
            gw2.devWatcher.refreshNow(idB)
            assertEquals(genBeforeReopen, gw2.getPluginState(idB)!!.generation)
            assertEquals(DevBindingPauseReason.PERMISSION_LOST, gw2.devWatcher.getBinding(idB)?.pausedReason)
        }
    }
}
