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
import io.legado.app.help.readaloud.plugin.file.android.FileTtsReadCancellation
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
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
 * Formal JVM regression suite covering all four G3B-R3 remediation groups with deterministic barriers.
 */
class FileTtsG3bR3RegressionTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun manifest(
        pluginId: String,
        path: String = "/v1/synthesize",
        targetOrigin: String = "https://127.0.0.1:8443",
        version: String = "1.0.0"
    ): String = g3bRegressionManifest("R3", pluginId, path, targetOrigin, version)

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

    // ---- Group 1: Toggle vs Rebind/Unbind Interleaving & Concurrent Binding Transactions ----

    @Test
    fun group1_toggleDuringRebind_keepsNewDocAcrossMemoryReopenAndOldDocEdit() {
        val root = newTempRoot("g3b-r3-toggle-rebind-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AToggleRebind"
        val baseFs = DefaultFileTtsStoragePort()
        val blockBindingWrite = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val proxyPort = bindingStorageProxy(
            baseFs,
            onBeforeBindingWrite = {
                if (blockBindingWrite.compareAndSet(true, false)) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
            }
        )

        val idA: FilePluginId
        val genV1: Long
        val v1Json = manifest("demo.r3.tr", path = "/v1/synthesize")
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", v1Json)
            gw.replaceSecrets(gw.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to "sec-tr"))
            genV1 = gw.getPluginState(idA)!!.generation

            val a2Bytes = v1Json.toByteArray(Charsets.UTF_8)
            docs.putTreeChild(treeUri, FileTtsChildDocument("a2", "a.json", "application/json", 2L, a2Bytes.size.toLong(), false), a2Bytes)
            val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "a2", true, idA, null, idA)
            assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, preview.preflightReport.kind)

            val exec = Executors.newFixedThreadPool(2)
            blockBindingWrite.set(true)
            val rebindFuture = exec.submit { gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            val toggleThread = AtomicReference<Thread>()
            val toggleStarted = CountDownLatch(1)
            val toggleFuture = exec.submit {
                toggleThread.set(Thread.currentThread())
                toggleStarted.countDown()
                gw.devWatcher.setAutoReloadEnabled(idA, false)
            }
            assertTrue(toggleStarted.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Toggle must queue behind bindingPersistLock",
                waitUntilBlockedInMethod(toggleThread.get(), "commitBindingMutation")
            )

            release.countDown()
            rebindFuture.get(5, TimeUnit.SECONDS)
            toggleFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            // Immediately after unlock: memory MUST point to a2 with autoReloadEnabled=false.
            val liveAfter = gw.devWatcher.getBinding(idA)!!
            assertEquals("a2", liveAfter.documentId)
            assertFalse(liveAfter.autoReloadEnabled)

            // Re-enable before reopen, edit ONLY old unbound doc `a` to /v2/, refresh -> 0 effect!
            gw.devWatcher.setAutoReloadEnabled(idA, true)
            docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r3.tr", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertEquals(genV1, gw.getPluginState(idA)!!.generation)
            assertEquals("a2", gw.devWatcher.getBinding(idA)!!.documentId)

            val provider = gw.getProvider(idA)!!
            provider.synthesize(
                TtsSynthesisRequest("check-v1", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertEquals(1, transport.requests.size)
            assertTrue(transport.requests.last().url.contains("/v1/"))

            // Edit bound `a2` to /v3/ -> upgrades cleanly.
            docs.replaceTreeChildBytes(treeUri, "a2", manifest("demo.r3.tr", path = "/v3/synthesize").toByteArray(Charsets.UTF_8))
            gw.devWatcher.refreshNow(idA)
            assertTrue(gw.getPluginState(idA)!!.generation > genV1)
            provider.synthesize(
                TtsSynthesisRequest("check-v3", provider.descriptor.engineCode, provider.builtInSpeakers().first().code, text = "hi"),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.last().url.contains("/v3/"))
        }

        // Reopen confirms a2 persisted.
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            val disk = gw2.devWatcher.getBinding(idA)!!
            assertEquals("a2", disk.documentId)
            assertTrue(disk.autoReloadEnabled)
        }
    }

    @Test
    fun group1_toggleDuringUnbind_neverResurrectsDeletedBinding() {
        val root = newTempRoot("g3b-r3-toggle-unbind-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AToggleUnbind"
        val baseFs = DefaultFileTtsStoragePort()
        val blockBindingWrite = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val proxyPort = bindingStorageProxy(
            baseFs,
            onBeforeBindingWrite = {
                if (blockBindingWrite.compareAndSet(true, false)) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
            }
        )

        val idA: FilePluginId
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r3.tu"))

            val exec = Executors.newFixedThreadPool(2)
            blockBindingWrite.set(true)
            val unbindFuture = exec.submit<Boolean> { gw.devWatcher.unbind(idA) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            val toggleThread = AtomicReference<Thread>()
            val toggleStarted = CountDownLatch(1)
            val toggleError = AtomicReference<Throwable?>()
            val toggleFuture = exec.submit {
                toggleThread.set(Thread.currentThread())
                toggleStarted.countDown()
                try {
                    gw.devWatcher.setAutoReloadEnabled(idA, false)
                } catch (t: Throwable) {
                    toggleError.set(t)
                }
            }
            assertTrue(toggleStarted.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Toggle must queue behind bindingPersistLock",
                waitUntilBlockedInMethod(toggleThread.get(), "commitBindingMutation")
            )

            release.countDown()
            assertTrue(unbindFuture.get(5, TimeUnit.SECONDS))
            toggleFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            val err = toggleError.get() as? FileTtsAdapterException
            assertEquals(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT, err?.errorCode)
            assertNull("Deleted binding must NOT be resurrected in memory", gw.devWatcher.getBinding(idA))
        }

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertNull("Deleted binding must NOT be resurrected on disk", gw2.devWatcher.getBinding(idA))
        }
    }

    @Test
    fun group1_concurrentTwoPluginToggles_andWriteFailurePause_preserveConsistency() {
        val root = newTempRoot("g3b-r3-two-plugins-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATwoPlugins"
        val baseFs = DefaultFileTtsStoragePort()
        val blockOnce = AtomicBoolean(false)
        val failWrite = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val proxyPort = bindingStorageProxy(
            baseFs,
            onBeforeBindingWrite = {
                if (blockOnce.compareAndSet(true, false)) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
            },
            shouldFailBindingWrite = { failWrite.get() }
        )

        val idA: FilePluginId
        val idB: FilePluginId
        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
            idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r3.two.a"))
            idB = bindDev(gw, docs, treeUri, "b", "b.json", manifest("demo.r3.two.b"))

            val exec = Executors.newFixedThreadPool(2)
            blockOnce.set(true)
            val fa = exec.submit { gw.devWatcher.setAutoReloadEnabled(idA, false) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val threadB = AtomicReference<Thread>()
            val startedB = CountDownLatch(1)
            val fb = exec.submit {
                threadB.set(Thread.currentThread())
                startedB.countDown()
                gw.devWatcher.setAutoReloadEnabled(idB, false)
            }
            assertTrue(startedB.await(5, TimeUnit.SECONDS))
            assertTrue(waitUntilBlockedInMethod(threadB.get(), "commitBindingMutation"))
            release.countDown()
            fa.get(5, TimeUnit.SECONDS)
            fb.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            assertFalse(gw.devWatcher.getBinding(idA)!!.autoReloadEnabled)
            assertFalse(gw.devWatcher.getBinding(idB)!!.autoReloadEnabled)

            // Inject persistence failure on re-enable -> must conservatively pause & record diagnostic.
            failWrite.set(true)
            try {
                gw.devWatcher.setAutoReloadEnabled(idA, true)
                fail("Expected FileTtsBindingPersistenceException")
            } catch (_: FileTtsBindingPersistenceException) {
                // expected
            } finally {
                failWrite.set(false)
            }
            val pausedA = gw.devWatcher.getBinding(idA)!!
            assertFalse(pausedA.autoReloadEnabled)
            assertEquals(DevBindingPauseReason.BINDING_PERSISTENCE_FAILED, pausedA.pausedReason)
            assertTrue(gw.devWatcher.recentBindingDiagnostics().isNotEmpty())
        }

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
            assertFalse(gw2.devWatcher.getBinding(idA)!!.autoReloadEnabled)
            assertFalse(gw2.devWatcher.getBinding(idB)!!.autoReloadEnabled)
        }
    }

    // ---- Group 2: Confirming B keeps same-tree grant while A unbinds; failure & host-owned cleanup ----

    @Test
    fun group2_confirmingBWhileUnbindingA_keepsGrant_andFailureReleases_andHostOwnedUntouched() {
        fun createLockedDocs(base: G3bFakeDocumentAccess, ownsGrant: Boolean): Triple<FileTtsDocumentAccess, AtomicBoolean, AtomicInteger> {
            val held = AtomicBoolean(false)
            val releases = AtomicInteger(0)
            val access = object : FileTtsDocumentAccess by base {
                override fun acquireDirectoryPermission(
                    treeRef: FileTtsTreeRef,
                    persistableRequested: Boolean
                ): FileTtsDirectoryPermissionGrant {
                    val becameOwner = held.compareAndSet(false, true)
                    return FileTtsDirectoryPermissionGrant(
                        treeRef,
                        DevPermissionMode.PERSISTABLE,
                        ownsPersistableGrant = ownsGrant && becameOwner
                    )
                }

                override fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean =
                    held.get()

                override fun checkDirectoryReadPermission(
                    treeRef: FileTtsTreeRef,
                    expectedMode: DevPermissionMode
                ): DirectoryPermissionCheckResult =
                    if (held.get()) DirectoryPermissionCheckResult.GRANTED else DirectoryPermissionCheckResult.REVOKED

                override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) {
                    held.set(false)
                    releases.incrementAndGet()
                }
            }
            return Triple(access, held, releases)
        }

        // Case 1: B succeeds while A unbinds during B's staging read.
        run {
            val root = newTempRoot("g3b-r3-confirmb-ok-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val (docs, held, releases) = createLockedDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AConfirmBOk"
            val baseFs = DefaultFileTtsStoragePort()
            val blockStaged = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val proxyPort = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(FileTtsStoragePort::class.java)
            ) { _, method, args ->
                val target = args?.getOrNull(0) as? File
                if (blockStaged.get() && method.name == "readBytes" && target?.parentFile?.name == "staging") {
                    blockStaged.set(false)
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                try {
                    method.invoke(baseFs, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            } as FileTtsStoragePort

            val idB: FilePluginId
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
                val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r3.cb.a"))
                val bBytes = manifest("demo.r3.cb.b").toByteArray(Charsets.UTF_8)
                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
                val previewB = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)

                blockStaged.set(true)
                val exec = Executors.newFixedThreadPool(2)
                val confirmFuture = exec.submit<FilePluginId> {
                    gw.devWatcher.confirmBind(previewB.previewToken, autoReloadEnabled = true).pluginId
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                // Unbind A concurrently while B is in confirmBind!
                assertTrue(gw.devWatcher.unbind(idA))
                assertEquals("A must NOT release grant while B is confirming", 0, releases.get())
                assertTrue(held.get())

                release.countDown()
                idB = confirmFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                gw.devWatcher.refreshNow(idB)
                assertNull(gw.devWatcher.getBinding(idB)?.pausedReason)
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                gw2.devWatcher.refreshNow(idB)
                assertNull(gw2.devWatcher.getBinding(idB)?.pausedReason)
                assertTrue(gw2.devWatcher.unbind(idB))
                assertEquals(1, releases.get())
                assertFalse(held.get())
            }
        }

        // Case 2: B fails after A unbound -> exclusive grant MUST be released cleanly once B exits.
        run {
            val root = newTempRoot("g3b-r3-confirmb-fail-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val (docs, held, releases) = createLockedDocs(baseDocs, ownsGrant = true)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AConfirmBFail"
            val baseFs = DefaultFileTtsStoragePort()
            val blockAndFailStaged = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val proxyPort = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(FileTtsStoragePort::class.java)
            ) { _, method, args ->
                val target = args?.getOrNull(0) as? File
                if (blockAndFailStaged.get() && method.name == "readBytes" && target?.parentFile?.name == "staging") {
                    blockAndFailStaged.set(false)
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                    throw IOException("injected staging read failure")
                }
                try {
                    method.invoke(baseFs, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            } as FileTtsStoragePort

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
                val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r3.cbf.a"))
                val bBytes = manifest("demo.r3.cbf.b").toByteArray(Charsets.UTF_8)
                baseDocs.putTreeChild(treeUri, FileTtsChildDocument("b", "b.json", "application/json", 1L, bBytes.size.toLong(), false), bBytes)
                val previewB = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "b", true)

                blockAndFailStaged.set(true)
                val exec = Executors.newFixedThreadPool(2)
                val confirmErr = AtomicReference<Throwable?>()
                val confirmFuture = exec.submit {
                    try {
                        gw.devWatcher.confirmBind(previewB.previewToken, autoReloadEnabled = true)
                    } catch (t: Throwable) {
                        confirmErr.set(t)
                    }
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                assertTrue(gw.devWatcher.unbind(idA))
                assertEquals(0, releases.get())

                release.countDown()
                confirmFuture.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertTrue(confirmErr.get() != null)
                assertEquals("Grant must be released after failed B exits", 1, releases.get())
                assertFalse(held.get())
            }
        }

        // Case 3: Host-owned grant (ownsPersistableGrant = false) MUST NEVER be released.
        run {
            val root = newTempRoot("g3b-r3-host-owned-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val (docs, held, releases) = createLockedDocs(baseDocs, ownsGrant = false)
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AHostOwned"

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw ->
                val idA = bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r3.ho.a"))
                assertTrue(gw.devWatcher.unbind(idA))
                assertEquals(0, releases.get())
                assertTrue(held.get())
            }
        }
    }

    // ---- Group 3: Ledger Read Stop, Toggle During Ledger Read, Post-Commit Normal & Failure ----

    @Test
    fun group3_stopDuringLedgerRead_abortsBeforeCommit_forAutoAndManual_andCanRestart() {
        for (manual in listOf(false, true)) {
            val root = newTempRoot("g3b-r3-ledger-$manual-")
            val kp = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val scheduler = G3bManualScheduler()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALedgerStop"
            val baseFs = DefaultFileTtsStoragePort()
            val commits = AtomicInteger(0)
            val blockLedger = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)

            val proxyPort = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(FileTtsStoragePort::class.java)
            ) { _, method, args ->
                val target = args?.getOrNull(0) as? File
                if (method.name == "commitIndexAtomic") {
                    commits.incrementAndGet()
                }
                if (blockLedger.get() && method.name == "readBytes" && target?.name == "commit-ledger.json") {
                    blockLedger.set(false)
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
                idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r3.ls", path = "/v1/synthesize"))
                genV1 = gw.getPluginState(idA)!!.generation
                val cacheV1 = gw.currentCacheIdentity(idA)!!
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r3.ls", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                gw.devWatcher.start()
                val commitsBefore = commits.get()
                blockLedger.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val future = exec.submit {
                    if (manual) gw.devWatcher.refreshNow(idA) else scheduler.runPendingSubmitted()
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                val eventsAtStop = events.size
                gw.devWatcher.stop()
                assertEquals(commitsBefore, commits.get())

                release.countDown()
                future.get(5, TimeUnit.SECONDS)
                exec.shutdownNow()

                assertEquals("Stop during ledger read must not call commitIndexAtomic (manual=$manual)", commitsBefore, commits.get())
                assertEquals(genV1, gw.getPluginState(idA)!!.generation)
                assertEquals(genV1, gw.devWatcher.getBinding(idA)!!.appliedGeneration)
                assertEquals(cacheV1, gw.currentCacheIdentity(idA))
                assertNull(gw.devWatcher.getPendingConfirmation(idA))
                assertEquals("Late events must be 0 (manual=$manual)", eventsAtStop, events.size)

                // Immediately restart watching and confirm next valid refresh succeeds!
                gw.devWatcher.start()
                scheduler.runPendingSubmitted()
                assertTrue(gw.getPluginState(idA)!!.generation > genV1)
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertTrue(gw2.getPluginState(idA)!!.generation > genV1)
            }
        }
    }

    @Test
    fun group3_toggleDisabledDuringLedgerRead_abortsBeforeCommit() {
        val root = newTempRoot("g3b-r3-ledger-toggle-")
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALedgerToggle"
        val baseFs = DefaultFileTtsStoragePort()
        val commits = AtomicInteger(0)
        val blockLedger = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val proxyPort = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FileTtsStoragePort::class.java)
        ) { _, method, args ->
            val target = args?.getOrNull(0) as? File
            if (method.name == "commitIndexAtomic") commits.incrementAndGet()
            if (blockLedger.get() && method.name == "readBytes" && target?.name == "commit-ledger.json") {
                blockLedger.set(false)
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            try {
                method.invoke(baseFs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        } as FileTtsStoragePort

        FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, storage = proxyPort).use { gw ->
            val idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r3.lt", path = "/v1/synthesize"))
            val genV1 = gw.getPluginState(idA)!!.generation
            docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r3.lt", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))

            val commitsBefore = commits.get()
            blockLedger.set(true)
            val exec = Executors.newFixedThreadPool(2)
            val refreshFuture = exec.submit { gw.devWatcher.refreshNow(idA) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            gw.devWatcher.setAutoReloadEnabled(idA, false)
            release.countDown()
            refreshFuture.get(5, TimeUnit.SECONDS)
            exec.shutdownNow()

            assertEquals(commitsBefore, commits.get())
            assertEquals(genV1, gw.getPluginState(idA)!!.generation)
            assertFalse(gw.devWatcher.getBinding(idA)!!.autoReloadEnabled)
        }
    }

    @Test
    fun group3_stopAfterDurableCommit_normalAndBindingFailure_suppressLateEventsAndKeepDiagnostics() {
        for (failBindingWrite in listOf(false, true)) {
            val root = newTempRoot("g3b-r3-postcommit-$failBindingWrite-")
            val kp = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APostCommit"
            val baseFs = DefaultFileTtsStoragePort()
            val blockAfterCommit = AtomicBoolean(false)
            val failBind = AtomicBoolean(false)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)

            val proxyPort = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(FileTtsStoragePort::class.java)
            ) { _, method, args ->
                val target = args?.getOrNull(0) as? File
                if (failBind.get() && target?.parentFile?.name == "dev-bindings" && method.name == "writeAtomic") {
                    throw IOException("injected post-commit binding write failure")
                }
                val result = try {
                    method.invoke(baseFs, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
                if (method.name == "commitIndexAtomic" && blockAfterCommit.compareAndSet(true, false)) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                result
            } as FileTtsStoragePort

            val idA: FilePluginId
            val genV1: Long
            val genV2: Long
            val scheduler = G3bManualScheduler()
            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals, scheduler = scheduler, storage = proxyPort).use { gw ->
                idA = bindDev(gw, docs, treeUri, "a", "a.json", manifest("demo.r3.pc", path = "/v1/synthesize"))
                genV1 = gw.getPluginState(idA)!!.generation
                val events = CopyOnWriteArrayList<FileTtsDevEvent>()
                gw.devWatcher.addEventListener { events.add(it) }

                docs.replaceTreeChildBytes(treeUri, "a", manifest("demo.r3.pc", path = "/v2/synthesize").toByteArray(Charsets.UTF_8))
                gw.devWatcher.start()
                blockAfterCommit.set(true)

                val exec = Executors.newSingleThreadExecutor()
                val future = exec.submit { gw.devWatcher.refreshNow(idA) }
                assertTrue(entered.await(5, TimeUnit.SECONDS))

                val eventsAtStop = events.size
                gw.devWatcher.stop()
                failBind.set(failBindingWrite)
                release.countDown()
                future.get(5, TimeUnit.SECONDS)
                failBind.set(false)
                exec.shutdownNow()

                genV2 = gw.getPluginState(idA)!!.generation
                assertTrue("Durable commit must yield V2", genV2 > genV1)
                assertEquals(
                    "Late UI events must be suppressed after stop (failBinding=$failBindingWrite)",
                    eventsAtStop,
                    events.size
                )
                if (failBindingWrite) {
                    val live = gw.devWatcher.getBinding(idA)!!
                    assertFalse(live.autoReloadEnabled)
                    assertEquals(DevBindingPauseReason.BINDING_PERSISTENCE_FAILED, live.pausedReason)
                    assertTrue("Diagnostics must record failure even when UI event suppressed", gw.devWatcher.recentBindingDiagnostics().isNotEmpty())
                } else {
                    assertEquals(genV2, gw.devWatcher.getBinding(idA)!!.appliedGeneration)
                    assertNull(gw.devWatcher.getBinding(idA)!!.pausedReason)
                }
            }

            FileTtsHostGateway.openForTest(root, transport, kp, docs, signals).use { gw2 ->
                assertEquals(genV2, gw2.getPluginState(idA)!!.generation)
                val disk = gw2.devWatcher.getBinding(idA)!!
                if (failBindingWrite) {
                    assertEquals(genV1, disk.appliedGeneration)
                    assertEquals(DevBindingPauseReason.REPO_STATE_MISMATCH, disk.pausedReason)
                } else {
                    assertEquals(genV2, disk.appliedGeneration)
                    assertNull(disk.pausedReason)
                }
            }
        }
    }

    // ---- Group 4: Async Off-Caller-Thread Cancel Dispatch & Stream Isolation ----

    @Test
    fun group4_mainThreadStopAndClose_dispatchSlowCancelListenerOffCallerThread_andIsolateStreams() {
        for (importer in listOf(false, true)) {
            val root = newTempRoot("g3b-r3-cancel-$importer-")
            val kp = G3bTestKeyProvider()
            val baseDocs = G3bFakeDocumentAccess()
            val signals = G3bFakeChangeSignalFactory()
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ACancelDispatch"
            val slowUri = "content://example.docs/slow-cancel"
            val coopUri = "content://example.docs/coop-sibling"

            val queryEntered = CountDownLatch(1)
            val queryRelease = CountDownLatch(1)
            val cancelEntered = CountDownLatch(1)
            val cancelRelease = CountDownLatch(1)
            val coopStreamClosed = CountDownLatch(1)
            val coopStreamEntered = CountDownLatch(1)
            val armBlock = AtomicBoolean(false)
            val lifecycleThread = AtomicReference<Thread?>(null)
            val listenerThread = AtomicReference<Thread?>(null)
            val onMain = AtomicBoolean(false)

            val docs = object : FileTtsDocumentAccess by baseDocs {
                override fun listDirectChildren(
                    treeRef: FileTtsTreeRef,
                    maxChildren: Int,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsDirectoryListing {
                    if (!importer && armBlock.compareAndSet(true, false) && cancellation != null) {
                        cancellation.setOnCancelListener {
                            listenerThread.set(Thread.currentThread())
                            cancelEntered.countDown()
                            cancelRelease.await(5, TimeUnit.SECONDS)
                        }
                        queryEntered.countDown()
                        queryRelease.await(5, TimeUnit.SECONDS)
                        if (cancellation.isCancelled()) {
                            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "cancelled")
                        }
                    }
                    return baseDocs.listDirectChildren(treeRef, maxChildren, cancellation)
                }

                override fun openDocumentForImport(
                    ref: FileTtsDocumentRef,
                    cancellation: FileTtsReadCancellation?
                ): FileTtsOpenedDocument {
                    if (ref.rawUri == slowUri && armBlock.compareAndSet(true, false)) {
                        cancellation?.setOnCancelListener {
                            listenerThread.set(Thread.currentThread())
                            cancelEntered.countDown()
                            cancelRelease.await(5, TimeUnit.SECONDS)
                        }
                        queryEntered.countDown()
                        queryRelease.await(5, TimeUnit.SECONDS)
                        if (cancellation?.isCancelled() == true) {
                            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "cancelled")
                        }
                    }
                    return baseDocs.openDocumentForImport(ref, cancellation)
                }
            }

            if (importer) {
                baseDocs.putImportDoc(slowUri, "slow.json", manifest("demo.r3.slow").toByteArray(Charsets.UTF_8))
                baseDocs.putImportDoc(coopUri, "coop.json", manifest("demo.r3.coop").toByteArray(Charsets.UTF_8)) {
                    object : InputStream() {
                        private val closedSignal = CountDownLatch(1)
                        override fun read(): Int = read(ByteArray(1), 0, 1)
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            coopStreamEntered.countDown()
                            closedSignal.await(5, TimeUnit.SECONDS)
                            throw IOException("closed")
                        }
                        override fun close() {
                            coopStreamClosed.countDown()
                            closedSignal.countDown()
                        }
                    }
                }
            }

            val gw = FileTtsHostGateway.openForTest(
                root,
                transport,
                kp,
                docs,
                signals,
                isMainThread = { onMain.get() && Thread.currentThread() === lifecycleThread.get() }
            )
            val idA = if (!importer) bindDev(gw, baseDocs, treeUri, "a", "a.json", manifest("demo.r3.devc")) else null
            val genBefore = idA?.let { gw.getPluginState(it)?.generation }
            val devEvents = CopyOnWriteArrayList<FileTtsDevEvent>()
            if (!importer) {
                gw.devWatcher.addEventListener { devEvents.add(it) }
            }

            val exec = Executors.newFixedThreadPool(3)
            val coopFuture = if (importer) {
                exec.submit<String> {
                    try {
                        gw.manualImporter.beginImport(FileTtsDocumentRef(coopUri))
                        "ACCEPTED"
                    } catch (e: FileTtsAdapterException) {
                        e.errorCode.name
                    }
                }
            } else null

            if (importer) {
                assertTrue(coopStreamEntered.await(5, TimeUnit.SECONDS))
            }
            armBlock.set(true)

            val readerFuture = exec.submit<String> {
                try {
                    if (importer) {
                        gw.manualImporter.beginImport(FileTtsDocumentRef(slowUri))
                    } else {
                        gw.devWatcher.refreshNow(idA)
                    }
                    "OK"
                } catch (e: FileTtsAdapterException) {
                    e.errorCode.name
                }
            }
            assertTrue(queryEntered.await(5, TimeUnit.SECONDS))

            val callerThreadSeen = AtomicReference<Thread>()
            val lifecycleReturned = CountDownLatch(1)
            val lifecycleFuture = exec.submit {
                lifecycleThread.set(Thread.currentThread())
                callerThreadSeen.set(Thread.currentThread())
                onMain.set(true)
                try {
                    if (importer) gw.close() else gw.devWatcher.stop()
                    lifecycleReturned.countDown()
                } finally {
                    onMain.set(false)
                    lifecycleThread.set(null)
                }
            }

            assertTrue("Cancel listener must be dispatched", cancelEntered.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Main-thread lifecycle call must return while cancel listener is blocked (importer=$importer)",
                lifecycleReturned.await(500, TimeUnit.MILLISECONDS)
            )
            assertNotSame(
                "Cancel listener MUST NOT execute on caller thread (importer=$importer)",
                callerThreadSeen.get(),
                listenerThread.get()
            )
            if (importer) {
                assertTrue(
                    "Slow cancel listener on stream 1 must NOT block closing sibling cooperative stream 2",
                    coopStreamClosed.await(2, TimeUnit.SECONDS)
                )
            }

            cancelRelease.countDown()
            queryRelease.countDown()
            lifecycleFuture.get(5, TimeUnit.SECONDS)
            val slowOutcome = readerFuture.get(5, TimeUnit.SECONDS)
            if (importer) {
                assertEquals("CLOSED", slowOutcome)
                assertEquals("CLOSED", coopFuture!!.get(5, TimeUnit.SECONDS))
                assertTrue(gw.awaitClosed(5_000L))
            } else {
                assertEquals("OK", slowOutcome)
                assertEquals(genBefore, gw.getPluginState(idA!!)?.generation)
                assertEquals(0, devEvents.size)
                assertNull(gw.devWatcher.getBinding(idA)?.pausedReason)
                assertNull(gw.devWatcher.getPendingConfirmation(idA))
                gw.close()
            }
            exec.shutdownNow()

            // Verify clean reopen after stalled cancel finished.
            FileTtsHostGateway.openForTest(root, transport, kp, baseDocs, signals).use { gw2 ->
                if (importer) {
                    assertNull(gw2.getPluginState(FilePluginId(FilePluginSource.IMPORTED, "demo.r3.slow")))
                    assertNull(gw2.getPluginState(FilePluginId(FilePluginSource.IMPORTED, "demo.r3.coop")))
                } else {
                    assertTrue(gw2.devWatcher.getBinding(idA!!) != null)
                }
            }
        }
    }

    @Test
    fun group4_lateCancelListenerRegistration_notifiedImmediately_andOnlyOnce() {
        val token = FileTtsReadCancellation()
        val firstCount = AtomicInteger(0)
        token.setOnCancelListener { firstCount.incrementAndGet() }
        token.cancel()
        token.cancel()
        assertEquals(1, firstCount.get())

        val lateCount = AtomicInteger(0)
        token.setOnCancelListener { lateCount.incrementAndGet() }
        assertEquals(1, lateCount.get())
    }
}
