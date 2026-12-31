package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.BoundedCancelDispatcher
import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsCancelDispatcher
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEvent
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevEventType
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryListing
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
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Formal JVM regression suite covering all four G3B-R5 remediation items with deterministic barriers.
 */
class FileTtsG3bR5RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String,
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = g3bRegressionManifest("R5", pluginId, path, targetOrigin, version)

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
        ownsGrant: Boolean = true
    ): G3bTrackedGrantDocs = G3bTrackedGrantDocs(base, ownsGrant = ownsGrant)

    // ---- Group 1: Live reloadBindings() & direct devWatcher.close() grant protection ----

    @Test
    fun group1_liveReloadWithPendingPreview_preservesGrantAndConfirmBSucceeds() {
        val root = newTempRoot("g3b-r5-livereload-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALiveReload"

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
            val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.lr.a"))
            val bBytes = manifest("demo.r5.lr.b").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
            val previewB = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)
            assertTrue(gw.devWatcher.unbind(idA))
            assertTrue(docs.held.get())
            assertEquals(0, docs.releases.get())

            // Live reload while B still holds a pending preview MUST NOT revoke the grant.
            assertTrue(gw.devWatcher.reloadBindings())
            assertTrue(docs.held.get())
            assertEquals(0, docs.releases.get())

            val idB = gw.devWatcher.confirmBind(previewB.previewToken, autoReloadEnabled = true).pluginId
            gw.devWatcher.refreshNow(idB)
            assertNull(gw.devWatcher.getBinding(idB)?.pausedReason)
            assertTrue(gw.devWatcher.unbind(idB))
            assertEquals(1, docs.releases.get())
            assertFalse(docs.held.get())
        }
    }

    @Test
    fun group1_liveReloadDuringConfirmCommit_preservesGrantAndNextV2UpdateWorks() {
        val root = newTempRoot("g3b-r5-confirm-reload-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AConfirmReload"
        val baseFs = DefaultFileTtsStoragePort()
        val blockCommit = AtomicBoolean(false)
        val commitEntered = CountDownLatch(1)
        val commitGo = CountDownLatch(1)
        val proxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FileTtsStoragePort::class.java)
        ) { _, method, args ->
            if (method.name == "commitIndexAtomic" && blockCommit.compareAndSet(true, false)) {
                commitEntered.countDown()
                assertTrue(commitGo.await(5, TimeUnit.SECONDS))
            }
            try {
                method.invoke(baseFs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        } as FileTtsStoragePort

        val idB: FilePluginId
        val genV1: Long
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxy).use { gw ->
            val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.cr.a"))
            val bBytes = manifest("demo.r5.cr.b", path = "/v1/synthesize").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
            val previewB = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)
            assertTrue(gw.devWatcher.unbind(idA))
            assertEquals(0, docs.releases.get())

            blockCommit.set(true)
            val exec = Executors.newSingleThreadExecutor()
            val confirmFuture = exec.submit<FilePluginId> {
                gw.devWatcher.confirmBind(previewB.previewToken, autoReloadEnabled = true).pluginId
            }
            assertTrue(commitEntered.await(5, TimeUnit.SECONDS))

            try {
                assertTrue(gw.devWatcher.reloadBindings())
                assertEquals(0, docs.releases.get())
                assertTrue(docs.held.get())
            } finally {
                commitGo.countDown()
            }

            idB = confirmFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()
            genV1 = gw.getPluginState(idB)!!.generation

            gw.devWatcher.refreshNow(idB)
            assertNull(gw.devWatcher.getBinding(idB)?.pausedReason)
        }

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertNull(gw2.devWatcher.getBinding(idB)?.pausedReason)
            baseDocs.replaceTreeChildBytes(treeUri, "b", manifest("demo.r5.cr.b", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
            gw2.devWatcher.refreshNow(idB)
            assertTrue(gw2.getPluginState(idB)!!.generation > genV1)
        }
    }

    @Test
    fun group1_orphanReloadAndDirectWatcherClose_holdRootLeaseUntilRevokeCompletes() {
        for (mode in listOf("reload-orphan", "watcher-close-bg", "watcher-close-ui")) {
            val root = newTempRoot("g3b-r5-blocked-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABlockedRevoke"
            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)

            val oldGw = if (mode == "reload-orphan") {
                // Leave a truly orphaned persisted exclusive tree (0 bindings, 0 previews) on disk.
                val failWrite = AtomicBoolean(false)
                val baseFs = DefaultFileTtsStoragePort()
                val proxy = Proxy.newProxyInstance(
                    javaClass.classLoader,
                    arrayOf(FileTtsStoragePort::class.java)
                ) { _, method, args ->
                    val target = args?.getOrNull(0) as? File
                    if (failWrite.get() && target?.parentFile?.name == "dev-bindings" && method.name == "writeAtomic") {
                        throw IOException("leave orphan owned tree")
                    }
                    try {
                        method.invoke(baseFs, *(args ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.cause ?: e
                    }
                } as FileTtsStoragePort
                val gwSetup = FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxy)
                val idA = bindDev(gwSetup, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.br.setup"))
                val bBytes = manifest("demo.r5.br.tmp").toByteArray(Charsets.UTF_8)
                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("tmp", "tmp.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
                gwSetup.devWatcher.previewBind(FileTtsTreeRef(treeUri), "tmp", true)
                assertTrue(gwSetup.devWatcher.unbind(idA))
                failWrite.set(true)
                gwSetup.close()
                assertTrue(gwSetup.awaitClosed(3_000))
                assertTrue(docs.held.get())
                failWrite.set(false)
                // Reopen with a storage proxy that skips startup orphan cleanup so we can trigger via reloadBindings().
                val failOnceOnLoad = AtomicBoolean(true)
                val loadProxy = Proxy.newProxyInstance(
                    javaClass.classLoader,
                    arrayOf(FileTtsStoragePort::class.java)
                ) { _, method, args ->
                    val target = args?.getOrNull(0) as? File
                    if (target?.parentFile?.name == "dev-bindings" && method.name == "readBytes" && failOnceOnLoad.compareAndSet(true, false)) {
                        throw IOException("defer initial load so reloadBindings runs orphan reclaim")
                    }
                    try {
                        method.invoke(baseFs, *(args ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.cause ?: e
                    }
                } as FileTtsStoragePort
                FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = loadProxy, closeDrainTimeoutMs = 0L)
            } else {
                val gwDirect = FileTtsHostGateway.openForTest(
                    root, transport, kp, docs, signals,
                    isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() },
                    closeDrainTimeoutMs = 0L
                )
                val aBytes = manifest("demo.r5.br.a").toByteArray(Charsets.UTF_8)
                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, aBytes.size.toLong(), false), aBytes)
                gwDirect.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                gwDirect
            }

            val (entered, go) = docs.armReleaseBarrier()
            val exec = Executors.newSingleThreadExecutor()
            val bgFuture = exec.submit {
                if (mode == "watcher-close-ui") {
                    uiThread.set(Thread.currentThread())
                    onMain.set(true)
                }
                try {
                    if (mode == "reload-orphan") oldGw.devWatcher.reloadBindings() else oldGw.devWatcher.close()
                } finally {
                    onMain.set(false)
                    uiThread.set(null)
                }
            }
            assertTrue("Expected revoke barrier for $mode", entered.await(5, TimeUnit.SECONDS))

            oldGw.close()
            assertTrue(oldGw.isClosed())
            assertFalse(oldGw.isFullyClosed())
            assertFalse("Gateway MUST keep lease held while $mode revokes", oldGw.awaitClosed(0L))
            try {
                FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).close()
                fail("Expected WRITER_LOCK_CONFLICT while $mode revokes")
            } catch (e: FileTtsAdapterException) {
                assertEquals(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT, e.errorCode)
            }

            go.countDown()
            bgFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()
            assertTrue(oldGw.awaitClosed(3_000))
            assertEquals(1, docs.releases.get())

            val idB: FilePluginId
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                idB = bindDev(gw2, baseDocs, treeUri, "b", "b.json", manifest("demo.r5.br.b"))
                gw2.devWatcher.refreshNow(idB)
                assertNull(gw2.devWatcher.getBinding(idB)?.pausedReason)
            }
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw3 ->
                gw3.devWatcher.refreshNow(idB)
                assertNull(gw3.devWatcher.getBinding(idB)?.pausedReason)
            }
        }
    }

    @Test
    fun group1_hostOwnedGrantAndOutOfOrderClose_neverRevokeOrDoubleClose() {
        val root = newTempRoot("g3b-r5-host-order-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val docs = TrackedGrantDocs(baseDocs, ownsGrant = false)
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AHostOrder"

        val gw = FileTtsHostGateway.openForTest(root, transport, kp, docs, signals)
        val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.ho"))
        assertTrue(gw.devWatcher.reloadBindings())
        assertEquals(0, docs.releases.get())
        assertTrue(docs.held.get())
        assertTrue(gw.devWatcher.unbind(idA))
        assertEquals(0, docs.releases.get())

        // Out-of-order close: gateway closes first, direct watcher.close() afterwards is a safe no-op.
        gw.close()
        assertTrue(gw.awaitClosed(3_000))
        gw.devWatcher.close()
        assertEquals(0, docs.releases.get())
    }

    // ---- Group 2: Throttled refresh must NOT invalidate already-accepted scans or keep stale reauth ----

    @Test
    fun group2_overLimitNinthManualRefresh_doesNotInvalidateInFlightScansOrKeepStaleReauth() {
        for (withNinth in listOf(false, true)) {
            val root = newTempRoot("g3b-r5-overlimit-$withNinth-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AOverLimit"
            val readStarted = Semaphore(0)
            val go = CountDownLatch(1)
            val holdOpens = AtomicBoolean(false)
            val openedCount = AtomicInteger(0)

            val docs = object : FileTtsDocumentAccess by baseDocs {
                override fun openChildDocument(
                    treeRef: FileTtsTreeRef,
                    documentId: String,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    if (holdOpens.get()) {
                        openedCount.incrementAndGet()
                        readStarted.release()
                        assertTrue(go.await(5, TimeUnit.SECONDS))
                    }
                    return baseDocs.openChildDocument(treeRef, documentId, cancellation)
                }
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
                val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.ol", path = "/v1/synthesize"))
                val genV1 = gw.getPluginState(idA)!!.generation
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                // Produce a pending reauth confirmation pointing to :9443.
                baseDocs.replaceTreeChildBytes(
                    treeUri,
                    "a",
                    manifest("demo.r5.ol", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8)
                )
                gw.devWatcher.refreshNow(idA)
                val staleToken = events.lastOrNull { it.pendingConfirmationToken != null }?.pendingConfirmationToken
                assertNotNull(staleToken)

                // Revert document back to V1 and occupy all 8 SAF slots before openChildDocument returns.
                baseDocs.replaceTreeChildBytes(
                    treeUri,
                    "a",
                    manifest("demo.r5.ol", path = "/v1/synthesize").toByteArray(Charsets.UTF_8)
                )
                holdOpens.set(true)
                val pool = Executors.newFixedThreadPool(8)
                val futures = ArrayList<java.util.concurrent.Future<*>>(8)
                for (i in 0 until 8) {
                    futures.add(pool.submit { gw.devWatcher.refreshNow(idA) })
                    assertTrue("Expected scan $i to enter openChildDocument", readStarted.tryAcquire(5, TimeUnit.SECONDS))
                }

                if (withNinth) {
                    try {
                        gw.devWatcher.refreshNow(idA)
                        fail("Expected retryable PROVIDER_UNAVAILABLE for 9th concurrent manual refresh")
                    } catch (e: FileTtsAdapterException) {
                        assertEquals(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, e.errorCode)
                        assertTrue(e.retryable)
                    }
                }
                assertEquals("Throttled refresh must NOT open external document", 8, openedCount.get())

                go.countDown()
                futures.forEach { it.get(5, TimeUnit.SECONDS) }
                holdOpens.set(false)
                pool.shutdownNow()

                assertNull("Stale reauth candidate MUST be cleared (ninth=$withNinth)", gw.devWatcher.getPendingConfirmation(idA))
                try {
                    gw.devWatcher.confirmPendingDevUpdate(idA, staleToken!!, allowReauthorization = true)
                    fail("Expected EXPIRED_PREFLIGHT for stale reauth token (ninth=$withNinth)")
                } catch (e: FileTtsAdapterException) {
                    assertEquals(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT, e.errorCode)
                }
                assertEquals(genV1, gw.getPluginState(idA)!!.generation)

                // Compatible V2 update succeeds on next manual refresh.
                baseDocs.replaceTreeChildBytes(
                    treeUri,
                    "a",
                    manifest("demo.r5.ol", path = "/v2/synthesize").toByteArray(Charsets.UTF_8)
                )
                gw.devWatcher.refreshNow(idA)
                assertTrue(gw.getPluginState(idA)!!.generation > genV1)
            }
        }
    }

    @Test
    fun group2_periodicScanWhenBusy_skipsSilentlyWithoutStalling() {
        val root = newTempRoot("g3b-r5-periodic-busy-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val scheduler = G3bManualScheduler()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APeriodicBusy"
        val readStarted = Semaphore(0)
        val go = CountDownLatch(1)
        val holdOpens = AtomicBoolean(false)

        val docs = object : FileTtsDocumentAccess by baseDocs {
            override fun openChildDocument(
                treeRef: FileTtsTreeRef,
                documentId: String,
                cancellation: FileTtsReadCancellation?
            ): FileTtsOpenedDocument {
                if (holdOpens.get()) {
                    readStarted.release()
                    assertTrue(go.await(5, TimeUnit.SECONDS))
                }
                return baseDocs.openChildDocument(treeRef, documentId, cancellation)
            }
        }

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler).use { gw ->
            val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r5.pb", path = "/v1/synthesize"))
            val genV1 = gw.getPluginState(idA)!!.generation
            holdOpens.set(true)
            val pool = Executors.newFixedThreadPool(8)
            val futures = ArrayList<java.util.concurrent.Future<*>>(8)
            for (i in 0 until 8) {
                futures.add(pool.submit { gw.devWatcher.refreshNow(idA) })
                assertTrue("Expected scan $i to enter openChildDocument", readStarted.tryAcquire(5, TimeUnit.SECONDS))
            }

            // Triggering periodic/background start scan while saturated returns silently without throwing.
            gw.devWatcher.start()
            scheduler.runPendingSubmitted()

            go.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            holdOpens.set(false)
            pool.shutdownNow()

            baseDocs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r5.pb", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertTrue(gw.getPluginState(idA)!!.generation > genV1)
        }
    }

    // ---- Group 3: previewBind read-time abort & external I/O error sanitization ----

    @Test
    fun group3_previewBindReadAbortedByStopOrClose_neverLeaksRawUri_andReleasesGrant() {
        val privateMarker = "fixture-doc-private-9527"
        for (closing in listOf(false, true)) {
            val root = newTempRoot("g3b-r5-cancelread-$closing-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docsBase = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ACancelRead"
            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)
            val firstRead = CountDownLatch(1)
            val closeSignal = CountDownLatch(1)
            val closeCount = AtomicInteger(0)

            val docs = object : FileTtsDocumentAccess by docsBase {
                override fun openChildDocument(
                    treeRef: FileTtsTreeRef,
                    documentId: String,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    val stream = object : InputStream() {
                        override fun read(): Int {
                            firstRead.countDown()
                            closeSignal.await(5, TimeUnit.SECONDS)
                            throw IOException("content://private.fixture/$privateMarker")
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                        override fun close() {
                            closeCount.incrementAndGet()
                            closeSignal.countDown()
                        }
                    }
                    return FileTtsOpenedDocument("a.json", null, stream)
                }
            }

            val bytes = manifest("demo.r5.cr").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
            val gw = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
            )

            val exec = Executors.newSingleThreadExecutor()
            val caughtRef = AtomicReference<Throwable?>()
            val previewFuture = exec.submit {
                try {
                    gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                } catch (t: Throwable) {
                    caughtRef.set(t)
                }
            }
            assertTrue(firstRead.await(5, TimeUnit.SECONDS))

            uiThread.set(Thread.currentThread())
            onMain.set(true)
            try {
                if (closing) gw.close() else gw.devWatcher.stop()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }

            previewFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()
            if (closing) {
                assertTrue(gw.awaitClosed(3_000))
            } else {
                gw.close()
                assertTrue(gw.awaitClosed(3_000))
            }

            val err = caughtRef.get() as? FileTtsAdapterException
            assertNotNull("Expected sanitized FileTtsAdapterException", err)
            assertEquals(
                if (closing) FileTtsAdapterErrorCode.CLOSED else FileTtsAdapterErrorCode.CANCELLED,
                err!!.errorCode
            )
            assertNull(err.cause)
            assertFalse("Stack trace MUST NOT contain private URI marker", fullStackTrace(err).contains(privateMarker))
            assertEquals(1, closeCount.get())
            assertFalse(docsBase.held.get())
        }
    }

    @Test
    fun group3_previewBindExternalErrors_sanitizedAndReleaseGrant() {
        val privateMarker = "fixture-err-private-8841"
        for (kind in listOf("io", "security", "bad-json")) {
            val root = newTempRoot("g3b-r5-ext-$kind-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docsBase = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AExtErr"
            val closeCount = AtomicInteger(0)

            val docs = object : FileTtsDocumentAccess by docsBase {
                override fun openChildDocument(
                    treeRef: FileTtsTreeRef,
                    documentId: String,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    val stream = when (kind) {
                        "io" -> object : InputStream() {
                            override fun read(): Int = throw IOException("content://private.fixture/$privateMarker")
                            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                            override fun close() { closeCount.incrementAndGet() }
                        }
                        "security" -> object : InputStream() {
                            override fun read(): Int = throw SecurityException("content://private.fixture/$privateMarker")
                            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                            override fun close() { closeCount.incrementAndGet() }
                        }
                        else -> object : InputStream() {
                            private val inner = ByteArrayInputStream("{broken json".toByteArray(Charsets.UTF_8))
                            override fun read(): Int = inner.read()
                            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
                            override fun close() { closeCount.incrementAndGet() }
                        }
                    }
                    return FileTtsOpenedDocument("a.json", null, stream)
                }
            }

            val bytes = manifest("demo.r5.ee").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
                try {
                    gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                    fail("Expected error for $kind")
                } catch (t: Throwable) {
                    assertFalse("Stack trace leaked private marker for $kind", fullStackTrace(t).contains(privateMarker))
                    assertNull("Cause must be dropped for $kind", t.cause)
                    when (kind) {
                        "io" -> {
                            val e = t as FileTtsAdapterException
                            assertEquals(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, e.errorCode)
                            assertTrue(e.retryable)
                        }
                        "security" -> {
                            val e = t as FileTtsAdapterException
                            assertEquals(FileTtsAdapterErrorCode.PERMISSION_DENIED, e.errorCode)
                        }
                        else -> assertTrue(t is FileTtsPluginException)
                    }
                }
                assertEquals(1, closeCount.get())
                assertFalse(docsBase.held.get())
            }
        }
    }

    // ---- Group 4: Global bounded reservation, cross-instance backpressure, task coalescing ----

    @Test
    fun group4_crossInstanceSmallPool_rejectsBeforeExternalOpen_andDrainsCleanly() {
        val custom = BoundedCancelDispatcher(
            maxCancelThreads = 2,
            cancelQueueCapacity = 2,
            maxStreamCloseThreads = 2,
            streamCloseQueueCapacity = 2
        )
        FileTtsCancelDispatcher.withDelegateForTest(custom) {
            val root1 = newTempRoot("g3b-r5-bp-1-")
            val root2 = newTempRoot("g3b-r5-bp-2-")
            val kp = G3bTestKeyProvider()
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val holdClose = CountDownLatch(1)
            val closesEntered = CountDownLatch(2)
            val secondOpens = AtomicInteger(0)
            val docs1 = G3bFakeDocumentAccess()
            val docs2 = object : FileTtsDocumentAccess by G3bFakeDocumentAccess() {
                override fun openDocumentForImport(
                    ref: FileTtsDocumentRef,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    secondOpens.incrementAndGet()
                    throw AssertionError("Must not open external import doc when cleanup pool is saturated")
                }

                override fun acquireDirectoryPermission(
                    treeRef: FileTtsTreeRef,
                    persistableRequested: Boolean
                ): FileTtsDirectoryPermissionGrant {
                    secondOpens.incrementAndGet()
                    throw AssertionError("Must not acquire permission when cleanup pool is saturated")
                }
            }
            val bytes = manifest("demo.r5.bp").toByteArray(Charsets.UTF_8)
            for (i in 0 until 2) {
                val uri = "content://example.docs/bp-$i"
                docs1.putImportDoc(uri, "bp-$i.json", bytes) {
                    object : InputStream() {
                        private val readDone = CountDownLatch(1)
                        override fun read(): Int {
                            readDone.await(5, TimeUnit.SECONDS)
                            throw IOException("closed")
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                        override fun close() {
                            closesEntered.countDown()
                            holdClose.await(5, TimeUnit.SECONDS)
                            readDone.countDown()
                        }
                    }
                }
            }

            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)
            val gw1 = FileTtsHostGateway.openForTest(
                root1, transport, kp, docs1, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
            )
            val exec = Executors.newFixedThreadPool(2)
            val f0 = exec.submit { runCatching { gw1.manualImporter.beginImport(FileTtsDocumentRef("content://example.docs/bp-0")) } }
            val f1 = exec.submit { runCatching { gw1.manualImporter.beginImport(FileTtsDocumentRef("content://example.docs/bp-1")) } }

            // Wait until both imports have opened their streams before triggering main-thread close.
            val gw2 = FileTtsHostGateway.openForTest(root2, transport, kp, docs2, signals)
            val waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (custom.availableStreamClosePermits() > 0 && System.nanoTime() < waitDeadline) {
                Thread.yield()
            }
            assertEquals(0, custom.availableStreamClosePermits())

            // While global permits are exhausted by gw1, gw2 rejects BEFORE touching external provider.
            try {
                gw2.manualImporter.beginImport(FileTtsDocumentRef("content://example.docs/bp-new"))
                fail("Expected PROVIDER_UNAVAILABLE from gw2 when global pool is saturated")
            } catch (e: FileTtsAdapterException) {
                assertEquals(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, e.errorCode)
                assertTrue(e.retryable)
            }
            try {
                gw2.devWatcher.previewBind(FileTtsTreeRef("content://com.android.externalstorage.documents/tree/primary%3ABP"), "a", true)
                fail("Expected PROVIDER_UNAVAILABLE from gw2 preview when global pool is saturated")
            } catch (e: FileTtsAdapterException) {
                assertEquals(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, e.errorCode)
                assertTrue(e.retryable)
            }
            assertEquals(0, secondOpens.get())

            // Main-thread close dispatches both pre-reserved close tasks onto the 2-thread pool.
            uiThread.set(Thread.currentThread())
            onMain.set(true)
            try {
                gw1.close()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }
            assertTrue(closesEntered.await(5, TimeUnit.SECONDS))
            holdClose.countDown()
            f0.get(5, TimeUnit.SECONDS)
            f1.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            assertTrue(gw1.awaitClosed(5_000))
            assertEquals(0L, custom.rejectedDispatchCount())
            val reopenDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (custom.availableStreamClosePermits() < 2 && System.nanoTime() < reopenDeadline) {
                Thread.yield()
            }
            assertEquals(2, custom.availableStreamClosePermits())
            assertEquals(2, custom.availableCancelPermits())
            gw2.close()
            assertTrue(gw2.awaitClosed(3_000))
            FileTtsHostGateway.openForTest(root1, transport, kp, docs1, signals).close()
        }
    }

    @Test
    fun group4_directPoolRejection_neverSpawnsOverflowOrRunsOnCallerThread() {
        val custom = BoundedCancelDispatcher(
            maxCancelThreads = 1,
            cancelQueueCapacity = 1,
            maxStreamCloseThreads = 1,
            streamCloseQueueCapacity = 1
        )
        FileTtsCancelDispatcher.withDelegateForTest(custom) {
            val caller = Thread.currentThread()
            val ranOnCaller = AtomicBoolean(false)
            val overflowSeen = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)

            val accepted1 = FileTtsCancelDispatcher.dispatchStreamClose {
                if (Thread.currentThread() === caller) ranOnCaller.set(true)
                if (Thread.currentThread().name.contains("overflow")) overflowSeen.set(true)
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            assertTrue(accepted1)
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            // Queue capacity is 1 (occupied by running task) -> second direct dispatch rejects cleanly.
            val accepted2 = FileTtsCancelDispatcher.dispatchStreamClose {
                if (Thread.currentThread() === caller) ranOnCaller.set(true)
            }
            assertFalse(accepted2)
            assertEquals(1L, custom.rejectedDispatchCount())
            assertFalse(ranOnCaller.get())
            assertFalse(overflowSeen.get())

            release.countDown()
        }
    }

    @Test
    fun group4_repeatedCrossGatewayManualImportsWithStalledCloses_coalescesTasksAndClosesPreview() {
        val root = newTempRoot("g3b-r5-coalesce-")
        val kp = G3bTestKeyProvider()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val holdCloses = CountDownLatch(1)
        val closingFirst4 = CountDownLatch(4)
        val closeCount = AtomicInteger(0)
        val onMain = AtomicBoolean(false)
        val uiThread = AtomicReference<Thread?>(null)
        val enteredImports = AtomicReference(CountDownLatch(4))
        val readGate = AtomicReference(CountDownLatch(1))
        val holdCloseFlag = AtomicBoolean(false)
        val delayOpen = AtomicBoolean(false)
        val previewReadEntered = CountDownLatch(1)
        val previewClosed = AtomicBoolean(false)
        val previewCloseSignal = CountDownLatch(1)

        val baseDocs = G3bFakeDocumentAccess()
        val docs = object : FileTtsDocumentAccess by baseDocs {
            override fun openDocumentForImport(
                ref: FileTtsDocumentRef,
                cancellation: FileTtsReadCancellation?
            ): FileTtsOpenedDocument {
                val gate = readGate.get()
                val entered = enteredImports.get()
                val slow = holdCloseFlag.get()
                return FileTtsOpenedDocument(
                    "a.json",
                    null,
                    object : InputStream() {
                        override fun read(): Int {
                            entered.countDown()
                            gate.await(5, TimeUnit.SECONDS)
                            throw IOException("fixture")
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                        override fun close() {
                            if (slow) {
                                closingFirst4.countDown()
                                holdCloses.await(5, TimeUnit.SECONDS)
                            }
                            closeCount.incrementAndGet()
                            gate.countDown()
                        }
                    }
                )
            }

            override fun openChildDocument(
                treeRef: FileTtsTreeRef,
                documentId: String,
                cancellation: FileTtsReadCancellation?
            ): FileTtsOpenedDocument {
                if (delayOpen.get()) {
                    return FileTtsOpenedDocument(
                        "a.json",
                        null,
                        object : InputStream() {
                            override fun read(): Int {
                                previewReadEntered.countDown()
                                previewCloseSignal.await(5, TimeUnit.SECONDS)
                                throw IOException("closed")
                            }
                            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                            override fun close() {
                                previewClosed.set(true)
                                previewCloseSignal.countDown()
                            }
                        }
                    )
                }
                return baseDocs.openChildDocument(treeRef, documentId, cancellation)
            }
        }

        val workers = Executors.newFixedThreadPool(4)
        val rejectedBefore = FileTtsCancelDispatcher.rejectedDispatchCount()
        try {
            for (round in 0 until 17) {
                readGate.set(CountDownLatch(1))
                enteredImports.set(CountDownLatch(4))
                holdCloseFlag.set(round == 0)

                val gw = FileTtsHostGateway.openForTest(
                    root, transport, kp, docs, signals,
                    isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
                )
                val active = (0 until 4).map {
                    workers.submit<String> {
                        try {
                            gw.manualImporter.beginImport(FileTtsDocumentRef("content://fixture/doc-$round-$it"))
                            "OK"
                        } catch (e: FileTtsAdapterException) {
                            e.errorCode.name
                        }
                    }
                }
                assertTrue(enteredImports.get().await(5, TimeUnit.SECONDS))
                uiThread.set(Thread.currentThread())
                onMain.set(true)
                try {
                    gw.close()
                } finally {
                    onMain.set(false)
                    uiThread.set(null)
                }
                if (round == 0) {
                    assertTrue(closingFirst4.await(5, TimeUnit.SECONDS))
                }
                assertTrue(gw.awaitClosed(3_000))
                readGate.get().countDown()
                active.forEach { assertEquals("CLOSED", it.get(5, TimeUnit.SECONDS)) }
            }

            // Now start a new gateway and preview reading a cooperative stream while the first 4 closes are still blocked.
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ACoalesce"
            val aBytes = manifest("demo.r5.coal").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, aBytes.size.toLong(), false), aBytes)
            val gwLast = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
            )
            delayOpen.set(true)
            val previewFuture = workers.submit<String> {
                try {
                    gwLast.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                    "OK"
                } catch (e: FileTtsAdapterException) {
                    e.errorCode.name
                }
            }
            assertTrue(previewReadEntered.await(5, TimeUnit.SECONDS))

            uiThread.set(Thread.currentThread())
            onMain.set(true)
            try {
                gwLast.close()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }

            // Release the first 4 stalled closes -> queued preview close task MUST run automatically with ZERO external rescue.
            holdCloses.countDown()
            assertEquals("CLOSED", previewFuture.get(5, TimeUnit.SECONDS))
            assertTrue(previewClosed.get())
            assertTrue(gwLast.awaitClosed(5_000))
            assertEquals(rejectedBefore, FileTtsCancelDispatcher.rejectedDispatchCount())

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).close()
        } finally {
            holdCloses.countDown()
            previewCloseSignal.countDown()
            workers.shutdownNow()
        }
    }
}
