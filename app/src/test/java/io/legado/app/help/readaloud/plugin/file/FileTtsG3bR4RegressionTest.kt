package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevBindingPauseReason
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
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualImporter
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsReadCancellation
import io.legado.app.help.readaloud.plugin.file.android.FileTtsRootWriterLease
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
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Formal JVM regression suite covering all three G3B-R4 remediation groups with deterministic barriers.
 */
class FileTtsG3bR4RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String,
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = g3bRegressionManifest("R4", pluginId, path, targetOrigin, version)

    private fun bindDev(
        gw: FileTtsHostGateway,
        docs: G3bFakeDocumentAccess,
        treeUri: String,
        docId: String,
        fileName: String,
        json: String
    ): FilePluginId = g3bBindDev(gw, docs, treeUri, docId, fileName, json)

    private fun waitUntilBlockedInMethod(thread: Thread, methodFragment: String, timeoutMs: Long = 3_000L): Boolean =
        g3bWaitUntilBlockedInMethod(thread, methodFragment, timeoutMs)

    private fun bindingStorageProxy(
        baseFs: FileTtsStoragePort,
        onBeforeBindingWrite: () -> Unit = {},
        shouldFailBindingWrite: () -> Boolean = { false }
    ): FileTtsStoragePort = g3bBindingStorageProxy(baseFs, onBeforeBindingWrite, shouldFailBindingWrite)

    private fun TrackedGrantDocs(
        base: G3bFakeDocumentAccess,
        ownsGrant: Boolean = true
    ): G3bTrackedGrantDocs = G3bTrackedGrantDocs(base, ownsGrant = ownsGrant)

    // ---- Group 1: Cleanup tickets across gateways, closeLastPreview + reopen orphan cleanup, lease release barrier ----

    @Test
    fun group1_delayedRevokeViaCancelAndStop_bothBgAndUi_blocksNewGatewayUntilRevokeDone() {
        val cases = listOf(
            true to false,
            false to false,
            true to true,
            false to true
        )
        for ((viaCancel, uiCleanup) in cases) {
            val root = newTempRoot("g3b-r4-revoke-$viaCancel-$uiCleanup-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADelayedRevoke"
            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)

            val oldGw = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() },
                closeDrainTimeoutMs = 0L
            )
            val aBytes = manifest("demo.r4.da").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, aBytes.size.toLong(), false), aBytes)
            val previewA = oldGw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
            val (entered, go) = docs.armReleaseBarrier()

            val exec = Executors.newSingleThreadExecutor()
            val cleanupFuture = exec.submit {
                if (uiCleanup) {
                    uiThread.set(Thread.currentThread())
                    onMain.set(true)
                }
                try {
                    if (viaCancel) oldGw.devWatcher.cancelPreview(previewA.previewToken) else oldGw.devWatcher.stop()
                } finally {
                    if (uiCleanup) {
                        onMain.set(false)
                        uiThread.set(null)
                    }
                }
            }
            assertTrue("Expected release barrier (cancel=$viaCancel, ui=$uiCleanup)", entered.await(5, TimeUnit.SECONDS))

            // Close old gateway while cleanup revocation is stalled -> MUST keep lease held!
            oldGw.close()
            assertTrue(oldGw.isClosed())
            assertFalse(oldGw.isFullyClosed())
            assertFalse(
                "Gateway must NOT report closed while cleanup revocation is blocked (cancel=$viaCancel, ui=$uiCleanup)",
                oldGw.awaitClosed(0L)
            )
            try {
                FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).close()
                fail("Expected WRITER_LOCK_CONFLICT while old revocation holds root lease")
            } catch (e: FileTtsAdapterException) {
                assertEquals(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT, e.errorCode)
            }

            go.countDown()
            cleanupFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()
            assertTrue("Old gateway must finish closing after revocation exits", oldGw.awaitClosed(2_000))
            assertEquals(1, docs.releases.get())
            assertFalse(docs.held.get())

            // Reopen and bind B on the exact same directory -> must stay healthy across refresh & reopen.
            val idB: FilePluginId
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                idB = bindDev(gw2, baseDocs, treeUri, "b", "b.json", manifest("demo.r4.db"))
                gw2.devWatcher.refreshNow(idB)
                assertTrue(docs.held.get())
                assertNull(gw2.devWatcher.getBinding(idB)?.pausedReason)
            }
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw3 ->
                gw3.devWatcher.refreshNow(idB)
                assertTrue(docs.held.get())
                assertNull(gw3.devWatcher.getBinding(idB)?.pausedReason)
            }
        }
    }

    @Test
    fun group1_closeLastPreviewWithoutStop_bgAndMain_releasesOwnedGrant_andReopenCleansOrphanOwnedGrant() {
        for ((onUi, stopFirst) in listOf(false to false, true to false, false to true)) {
            val root = newTempRoot("g3b-r4-lastprev-$onUi-$stopFirst-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val scheduler = G3bManualScheduler()
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALastPreview"
            val onMain = AtomicBoolean(false)
            val uiThread = AtomicReference<Thread?>(null)

            val gw = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                scheduler = scheduler,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
            )
            val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r4.lp.a"))
            val bBytes = manifest("demo.r4.lp.b").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
            gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)
            assertTrue(gw.devWatcher.unbind(idA))
            assertTrue(docs.held.get())
            assertEquals(0, docs.releases.get())

            if (stopFirst) gw.devWatcher.stop()
            if (onUi) {
                uiThread.set(Thread.currentThread())
                onMain.set(true)
            }
            try {
                gw.close()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }
            assertTrue(gw.awaitClosed(3_000))
            assertFalse("Owned grant must be released on close (ui=$onUi, stopFirst=$stopFirst)", docs.held.get())
            assertEquals(1, docs.releases.get())

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = G3bManualScheduler()).use { gw2 ->
                gw2.devWatcher.start()
                assertEquals(0, gw2.devWatcher.listBindings().size)
                assertFalse(docs.held.get())
                assertEquals(1, docs.releases.get())
            }
        }

        // Orphan persisted owned tree left behind when close-time binding snapshot save fails -> cleaned on reopen!
        run {
            val root = newTempRoot("g3b-r4-orphan-reopen-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AOrphanReopen"
            val failCloseWrite = AtomicBoolean(false)
            val proxy = bindingStorageProxy(DefaultFileTtsStoragePort(), shouldFailBindingWrite = { failCloseWrite.get() })

            val gw = FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxy)
            val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r4.or.a"))
            val bBytes = manifest("demo.r4.or.b").toByteArray(Charsets.UTF_8)
            baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
            gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)
            assertTrue(gw.devWatcher.unbind(idA))
            assertTrue(docs.held.get())

            failCloseWrite.set(true)
            gw.close()
            assertTrue(gw.awaitClosed(3_000))
            // Close persistence failed so grant was conservatively kept on disk until next safe reopen.
            assertTrue(docs.held.get())
            assertEquals(0, docs.releases.get())

            failCloseWrite.set(false)
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertEquals(0, gw2.devWatcher.listBindings().size)
                assertFalse("Reopen must reclaim orphaned exclusive owned tree", docs.held.get())
                assertEquals(1, docs.releases.get())
            }
        }
    }

    @Test
    fun group1_writerLeaseReleaseBarrier_neverReportsClosedBeforeUnlock_andImmediateReopenZeroConflicts() {
        val root = newTempRoot("g3b-r4-lease-barrier-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val onMain = AtomicBoolean(false)
        val uiThread = AtomicReference<Thread?>(null)

        val gw = FileTtsHostGateway.openForTest(
            root, transport, kp, docs, signals,
            isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
        )

        val entered = CountDownLatch(1)
        val go = CountDownLatch(1)
        val hookArmed = AtomicBoolean(true)
        FileTtsRootWriterLease.beforeReleaseHookForTest = {
            if (hookArmed.compareAndSet(true, false)) {
                entered.countDown()
                go.await(5, TimeUnit.SECONDS)
            }
        }
        try {
            uiThread.set(Thread.currentThread())
            onMain.set(true)
            try {
                gw.close()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse("isFullyClosed must be false while release() is still executing", gw.isFullyClosed())
            assertFalse("awaitClosed must return false while release() is still executing", gw.awaitClosed(100))

            go.countDown()
            assertTrue("awaitClosed must succeed once release() returns", gw.awaitClosed(2_000))
            assertTrue(gw.isFullyClosed())
        } finally {
            FileTtsRootWriterLease.beforeReleaseHookForTest = null
        }

        // 24 consecutive main-thread close -> awaitClosed -> immediate reopen trials MUST have 0 conflicts.
        for (i in 0 until 24) {
            val next = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                isMainThread = { onMain.get() && Thread.currentThread() === uiThread.get() }
            )
            uiThread.set(Thread.currentThread())
            onMain.set(true)
            try {
                next.close()
            } finally {
                onMain.set(false)
                uiThread.set(null)
            }
            assertTrue("Trial $i awaitClosed failed", next.awaitClosed(3_000))
            assertTrue("Trial $i isFullyClosed must be true", next.isFullyClosed())
        }
        // Final open right after loop succeeds immediately.
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).close()
    }

    // ---- Group 2: Stale queued pause never pauses valid binding or drops newer candidate; SecurityException suppression ----

    @Test
    fun group2_stalePendingPause_afterRestartOrNewerHealthyScan_neverPausesValidBindingOrDiscardsCandidate() {
        for (restart in listOf(true, false)) {
            val root = newTempRoot("g3b-r4-stalepause-$restart-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docs = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val scheduler = G3bManualScheduler()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AStalePause"
            val blockBinding = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val go = CountDownLatch(1)
            val proxy = bindingStorageProxy(
                DefaultFileTtsStoragePort(),
                onBeforeBindingWrite = {
                    if (blockBinding.compareAndSet(true, false)) {
                        entered.countDown()
                        assertTrue(go.await(5, TimeUnit.SECONDS))
                    }
                }
            )

            val idA: FilePluginId
            val idB: FilePluginId
            val genV1: Long
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxy).use { gw ->
                idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r4.sp.a", path = "/v1/synthesize"))
                idB = bindDev(gw, baseDocs, treeUri, "b", "b.json", manifest("demo.r4.sp.b", path = "/v1/synthesize"))
                genV1 = gw.getPluginState(idA)!!.generation
                gw.devWatcher.start()
                scheduler.runPendingSubmitted()

                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                val exec = Executors.newFixedThreadPool(2)
                blockBinding.set(true)
                val otherFuture = exec.submit { gw.devWatcher.setAutoReloadEnabled(idB, false) }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                // Make A see REVOKED and queue behind B's bindingPersistLock.
                docs.held.set(false)
                val staleThread = AtomicReference<Thread>()
                val staleStarted = CountDownLatch(1)
                val staleFuture = exec.submit {
                    staleThread.set(Thread.currentThread())
                    staleStarted.countDown()
                    gw.devWatcher.refreshNow(idA)
                }
                assertTrue(staleStarted.await(5, TimeUnit.SECONDS))
                assertTrue(
                    "Stale pause must queue inside commitBindingMutation",
                    waitUntilBlockedInMethod(staleThread.get(), "commitBindingMutation")
                )

                // Recover permission and either restart or run a newer healthy scan that produces a reauth candidate.
                if (restart) {
                    gw.devWatcher.stop()
                }
                docs.held.set(true)
                baseDocs.replaceTreeChildBytes(
                    treeUri,
                    "a",
                    manifest("demo.r4.sp.a", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8)
                )
                if (restart) {
                    gw.devWatcher.start()
                    scheduler.runPendingSubmitted()
                } else {
                    gw.devWatcher.refreshNow(idA)
                }
                val candToken = gw.devWatcher.getPendingConfirmation(idA)?.token
                assertNotNull("Newer healthy scan should register fresh reauth candidate", candToken)
                val eventsBeforeUnlock = events.size

                go.countDown()
                otherFuture.get(5, TimeUnit.SECONDS)
                staleFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertNull("Stale pause must NOT pause A (restart=$restart)", gw.devWatcher.getBinding(idA)?.pausedReason)
                assertEquals(
                    "Stale scan must NOT discard newer candidate (restart=$restart)",
                    candToken,
                    gw.devWatcher.getPendingConfirmation(idA)?.token
                )
                assertEquals("Zero late events from stale pause (restart=$restart)", eventsBeforeUnlock, events.size)
            }

            // Reopen and edit A to compatible V2 -> must still auto-upgrade cleanly!
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertNull(gw2.devWatcher.getBinding(idA)?.pausedReason)
                baseDocs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r4.sp.a", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                gw2.devWatcher.refreshNow(idA)
                assertTrue("A must still upgrade to V2 after reopen (restart=$restart)", gw2.getPluginState(idA)!!.generation > genV1)
            }
        }
    }

    @Test
    fun group2_securityExceptionDuringListOrOpen_pausedAfterStop_emitsZeroLateEvents() {
        for (kind in 0..2) {
            val root = newTempRoot("g3b-r4-secfault-$kind-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val scheduler = G3bManualScheduler()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ASecFault"
            val throwOnList = AtomicBoolean(false)
            val throwOnOpen = AtomicBoolean(false)
            val revoked = AtomicBoolean(false)

            val docs = object : FileTtsDocumentAccess by baseDocs {
                override fun checkDirectoryReadPermission(
                    treeRef: FileTtsTreeRef,
                    expectedMode: DevPermissionMode
                ): DirectoryPermissionCheckResult =
                    if (revoked.get()) DirectoryPermissionCheckResult.REVOKED else DirectoryPermissionCheckResult.GRANTED

                override fun listDirectChildren(
                    treeRef: FileTtsTreeRef,
                    maxChildren: Int,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsDirectoryListing {
                    if (throwOnList.get()) throw SecurityException("injected list SecurityException")
                    return baseDocs.listDirectChildren(treeRef, maxChildren, cancellation)
                }

                override fun openChildDocument(
                    treeRef: FileTtsTreeRef,
                    documentId: String,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    if (throwOnOpen.get()) throw SecurityException("injected open SecurityException")
                    return baseDocs.openChildDocument(treeRef, documentId, cancellation)
                }
            }

            val blockBinding = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val go = CountDownLatch(1)
            val proxy = bindingStorageProxy(
                DefaultFileTtsStoragePort(),
                onBeforeBindingWrite = {
                    if (blockBinding.compareAndSet(true, false)) {
                        entered.countDown()
                        assertTrue(go.await(5, TimeUnit.SECONDS))
                    }
                }
            )

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxy).use { gw ->
                val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r4.sf"))
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                gw.devWatcher.start()
                blockBinding.set(true)
                when (kind) {
                    0 -> revoked.set(true)
                    1 -> throwOnList.set(true)
                    else -> throwOnOpen.set(true)
                }
                val exec = Executors.newSingleThreadExecutor()
                val scanFuture = exec.submit { scheduler.runPendingSubmitted() }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                val beforeStop = events.size
                gw.devWatcher.stop()
                go.countDown()
                scanFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals(DevBindingPauseReason.PERMISSION_LOST, gw.devWatcher.getBinding(idA)?.pausedReason)
                assertEquals("Zero late events allowed after stop (kind=$kind)", beforeStop, events.size)
            }
        }
    }

    // ---- Group 3: Late-opened stream zero-read close; strictly bounded cancel dispatcher ----

    @Test
    fun group3_lateOpenedStreamAfterStopRestartOrClose_neverReads_closesOnce_andReleasesGrant() {
        for (mode in listOf("preview-stop", "preview-restart", "preview-close", "scan-stop")) {
            val isPreview = mode.startsWith("preview")
            val isRestart = mode == "preview-restart"
            val isClose = mode == "preview-close"
            val root = newTempRoot("g3b-r4-lateopen-$mode-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val docsBase = TrackedGrantDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALateOpen"
            val delayOpen = AtomicBoolean(false)
            val openEntered = CountDownLatch(1)
            val openGo = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val closeCount = AtomicInteger(0)
            val cancelledOnReturn = AtomicBoolean(false)

            val docs = object : FileTtsDocumentAccess by docsBase {
                override fun openChildDocument(
                    treeRef: FileTtsTreeRef,
                    documentId: String,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    if (delayOpen.compareAndSet(true, false)) {
                        openEntered.countDown()
                        assertTrue(openGo.await(5, TimeUnit.SECONDS))
                        cancelledOnReturn.set(cancellation?.isCancelled() == true)
                        val bytes = manifest("demo.r4.lo").toByteArray(Charsets.UTF_8)
                        val stream = object : InputStream() {
                            private val inner = ByteArrayInputStream(bytes)
                            override fun read(): Int {
                                readCount.incrementAndGet()
                                return inner.read()
                            }
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                readCount.incrementAndGet()
                                return inner.read(b, off, len)
                            }
                            override fun close() {
                                closeCount.incrementAndGet()
                            }
                        }
                        return FileTtsOpenedDocument("a.json", bytes.size.toLong(), stream)
                    }
                    return docsBase.openChildDocument(treeRef, documentId, cancellation)
                }
            }

            val gw = FileTtsHostGateway.openForTest(
                root, transport, kp, docs, signals,
                closeDrainTimeoutMs = if (isClose) 0L else FileTtsHostGateway.DEFAULT_CLOSE_DRAIN_TIMEOUT_MS
            )
            val idA = if (!isPreview) bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r4.lo")) else null
            if (isPreview) {
                val bytes = manifest("demo.r4.lo").toByteArray(Charsets.UTF_8)
                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("a", "a.json", "application/json", 1L, bytes.size.toLong(), false), bytes)
            }

            val exec = Executors.newSingleThreadExecutor()
            delayOpen.set(true)
            val opFuture = exec.submit<String> {
                try {
                    if (isPreview) {
                        gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a", true)
                        "PREVIEW_OK"
                    } else {
                        gw.devWatcher.refreshNow(idA)
                        "SCAN_OK"
                    }
                } catch (e: FileTtsAdapterException) {
                    e.errorCode.name
                }
            }
            assertTrue(openEntered.await(5, TimeUnit.SECONDS))

            when {
                isClose -> gw.close()
                isRestart -> {
                    gw.devWatcher.stop()
                    gw.devWatcher.start()
                }
                else -> gw.devWatcher.stop()
            }

            openGo.countDown()
            val outcome = opFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            assertTrue("Cancellation must be flipped before stream delivery ($mode)", cancelledOnReturn.get())
            assertEquals("Late-opened stream must never be read ($mode)", 0, readCount.get())
            assertEquals("Late-opened stream must be closed once ($mode)", 1, closeCount.get())
            if (isPreview) {
                assertTrue(
                    "Unexpected preview outcome ($mode): $outcome",
                    outcome == FileTtsAdapterErrorCode.CANCELLED.name || outcome == FileTtsAdapterErrorCode.CLOSED.name
                )
                assertFalse("Exclusive grant must be released after cancelled preview ($mode)", docsBase.held.get())
            } else {
                assertEquals("SCAN_OK", outcome)
                assertNull(gw.devWatcher.getPendingConfirmation(idA!!))
            }
            if (!isClose) {
                gw.close()
            }
            assertTrue(gw.awaitClosed(3_000))
        }
    }

    @Test
    fun group3_boundedCancelDispatcher_capsThreadsZeroOverflow_andIsolatesStreamClose() {
        val total = 20
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(total)
        val workers = ConcurrentHashMap.newKeySet<Thread>()
        val invocations = AtomicInteger(0)

        val token = FileTtsReadCancellation()
        for (i in 0 until total) {
            token.setOnCancelListener {
                workers.add(Thread.currentThread())
                invocations.incrementAndGet()
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                finished.countDown()
            }
        }

        val accepted = FileTtsCancelDispatcher.dispatchCancel(token)
        assertTrue("20 listeners should fit within bounded queue", accepted)
        assertTrue(started.await(5, TimeUnit.SECONDS))

        // Wait until pool saturates at MAX_CANCEL_THREADS without exceeding it or spawning overflow threads.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        while (workers.size < FileTtsCancelDispatcher.MAX_CANCEL_THREADS && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertTrue(
            "Active cancel worker threads must be <= ${FileTtsCancelDispatcher.MAX_CANCEL_THREADS}, got ${workers.size}",
            workers.size <= FileTtsCancelDispatcher.MAX_CANCEL_THREADS
        )
        assertTrue(
            "No overflow threads allowed",
            workers.none { it.name.contains("overflow") }
        )

        // Independent stream-close pool MUST complete immediately even while all cancel threads are blocked!
        val closeRan = CountDownLatch(1)
        assertTrue(FileTtsCancelDispatcher.dispatchStreamClose { closeRan.countDown() })
        assertTrue("Stream close must not be starved by blocked cancel workers", closeRan.await(2, TimeUnit.SECONDS))

        release.countDown()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals("Every listener must execute exactly once", total, invocations.get())
    }

    @Test
    fun group3_manualImporter_capsConcurrentImports() {
        val root = newTempRoot("g3b-r4-importcap-")
        val kp = G3bTestKeyProvider()
        val baseDocs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val max = FileTtsManualImporter.MAX_CONCURRENT_IMPORTS
        val allEntered = CountDownLatch(max)
        val release = CountDownLatch(1)
        val jsonBytes = manifest("demo.r4.cap").toByteArray(Charsets.UTF_8)

        for (i in 0..max) {
            val uri = "content://example.docs/cap-$i"
            baseDocs.putImportDoc(uri, "cap-$i.json", jsonBytes) {
                object : InputStream() {
                    private val inner = ByteArrayInputStream(jsonBytes)
                    override fun read(): Int = read(ByteArray(1), 0, 1)
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        allEntered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        return inner.read(b, off, len)
                    }
                    override fun close() {
                        release.countDown()
                    }
                }
            }
        }

        FileTtsHostGateway.openForTest(root, transport, kp, baseDocs, signals).use { gw ->
            val exec = Executors.newFixedThreadPool(max)
            val futures = (0 until max).map { idx ->
                exec.submit {
                    try {
                        gw.manualImporter.beginImport(FileTtsDocumentRef("content://example.docs/cap-$idx"))
                    } catch (_: Throwable) {
                    }
                }
            }
            assertTrue(allEntered.await(5, TimeUnit.SECONDS))
            try {
                gw.manualImporter.beginImport(FileTtsDocumentRef("content://example.docs/cap-$max"))
                fail("Expected PROVIDER_UNAVAILABLE when concurrent imports exceed $max")
            } catch (e: FileTtsAdapterException) {
                assertEquals(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, e.errorCode)
            } finally {
                release.countDown()
            }
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            exec.shutdownNow()
        }
    }
}
