package io.legado.app.help.readaloud.plugin.file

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
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Targeted JVM regression suite for Codex G3A-R2 findings (1–5).
 * Uses only private temp directories, fake secret stores, synthetic tokens, and fake HTTP transport.
 */
class FileTtsG3aR2RegressionTest {

    private val keyName = "apiKey"
    private val markerA = "synthetic-r2-a"
    private val markerB = "synthetic-r2-b"

    private val v1: String = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
    private val v2: String = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
    private val changedTarget: String = v1.replace(":8443", ":8444")

    private class Wire : FilePluginHttpTransport {
        override val enforcesNoRedirects: Boolean = true
        override val enforcesStreamingResponseLimit: Boolean = true
        override val enforcesSingleAttempt: Boolean = true
        override val enforcesStrictHttps: Boolean = true

        @Volatile var seen: FilePluginHttpRequest? = null
        val calls = AtomicInteger(0)

        override fun execute(
            request: FilePluginHttpRequest,
            maxResponseBytes: Int,
            cancellation: TtsCancellationSignal
        ): FilePluginHttpResponse {
            seen = request
            calls.incrementAndGet()
            cancellation.throwIfCancelled()
            return FilePluginHttpResponse(
                code = 200,
                headers = emptyMap(),
                body = FileTtsTestFixtures.taggedWav(47, 64, 24_000),
                contentType = "audio/wav"
            )
        }

        fun bodyText(): String = String(seen?.body ?: ByteArray(0), Charsets.UTF_8)
    }

    private class DelegatingStoragePort(
        private val delegate: FileTtsStoragePort = DefaultFileTtsStoragePort()
    ) : FileTtsStoragePort by delegate {
        @Volatile var onReadBytes: ((File, Int) -> Unit)? = null
        @Volatile var onWriteAtomic: ((File, ByteArray, String) -> Unit)? = null
        @Volatile var onCommitIndexAtomic: ((File, File, File, ByteArray, String, ByteArray, String) -> Unit)? = null
        @Volatile var onDeleteDir: ((File) -> Unit)? = null
        @Volatile var onDeleteIfExists: ((File) -> Unit)? = null

        override fun readBytes(file: File, maxBytes: Int): ByteArray {
            onReadBytes?.invoke(file, maxBytes)
            return delegate.readBytes(file, maxBytes)
        }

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
            val hook = onCommitIndexAtomic
            if (hook != null) {
                hook.invoke(indexFile, mirrorFile, ledgerFile, indexBytes, indexSha256, ledgerBytes, ledgerSha256)
                return
            }
            writeAtomic(mirrorFile, indexBytes, indexSha256)
            writeAtomic(ledgerFile, ledgerBytes, ledgerSha256)
            try {
                writeAtomic(indexFile, indexBytes, indexSha256)
            } catch (t: Throwable) {
                throw PrimarySyncDelayedException("主索引同步延迟：'${indexFile.name}'", t)
            }
        }

        override fun deleteDirRecursively(dir: File) {
            onDeleteDir?.invoke(dir)
            delegate.deleteDirRecursively(dir)
        }

        override fun deleteIfExists(file: File) {
            onDeleteIfExists?.invoke(file)
            delegate.deleteIfExists(file)
        }
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("tts-file-g3a-r2-").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun preflight(repo: FileTtsPluginRepository, json: String): FileTtsPreflightReport =
        repo.preflightImport(
            source = FilePluginSource.IMPORTED,
            fileName = "example.json",
            input = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))
        )

    private fun install(repo: FileTtsPluginRepository, json: String, allowReauth: Boolean = true): FileTtsPluginRecordState =
        repo.applyImport(preflight(repo, json).createConfirmation(allowReauth))

    private fun synth(
        repo: FileTtsPluginRepository,
        pluginId: FilePluginId,
        requestId: String = "r2-req"
    ): FileTtsCacheIdentity {
        val provider = repo.getProvider(pluginId) ?: throw AssertionError("provider missing for $pluginId")
        val req = TtsSynthesisRequest(
            requestId = requestId,
            engineCode = provider.descriptor.engineCode,
            speakerCode = provider.builtInSpeakers().first().code,
            text = "测试句子"
        )
        return provider.synthesizeWithMetadata(req, TtsCancellationSignal()).cacheIdentity
    }

    private fun firstBlob(dir: File): File =
        File(dir, "blobs").walkTopDown().first { it.isFile }

    @Test
    fun r2_1_chainedCommitFailureNeverDestroysSoleCommittedReplica() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val initRepo = FileTtsPluginRepository(dir, wire, vault)
        val idA = install(initRepo, v1).pluginId
        initRepo.putSecret(idA, keyName, markerA)
        val idB = install(initRepo, v1.replace("example.http.tts", "plugin.b")).pluginId
        initRepo.putSecret(idB, keyName, markerB)

        val defaultPort = DefaultFileTtsStoragePort()
        val commitSeq = AtomicInteger(0)
        val persistentPrimaryFault = AtomicBoolean(false)
        val storage = DelegatingStoragePort(defaultPort)
        storage.onCommitIndexAtomic = { indexFile, mirrorFile, ledgerFile, indexBytes, indexSha, ledgerBytes, ledgerSha ->
            val seq = commitSeq.incrementAndGet()
            defaultPort.writeAtomic(mirrorFile, indexBytes, indexSha)
            if (seq == 2) {
                throw IllegalStateException("synthetic pre-ledger failure")
            }
            defaultPort.writeAtomic(ledgerFile, ledgerBytes, ledgerSha)
            if (seq == 1 || persistentPrimaryFault.get()) {
                throw PrimarySyncDelayedException("synthetic primary sync failure")
            }
            defaultPort.writeAtomic(indexFile, indexBytes, indexSha)
        }

        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        val committed = repo.updateNonSecretConfig(idA, mapOf("profile" to "committed-profile"))

        // Second commit MUST fail without overwriting the sole matching mirror replica!
        var secondFailed = false
        try {
            repo.updateNonSecretConfig(idA, mapOf("profile" to "uncommitted-profile"))
        } catch (_: Exception) {
            secondFailed = true
        }
        assertTrue("Second commit must fail", secondFailed)
        assertEquals(committed.cacheIdentity, repo.currentCacheIdentity(idA))
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, repo.getPluginState(idA)!!.status)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, repo.getPluginState(idB)!!.status)
        assertEquals(2, vault.listSlotRefs().size)

        // Restart must recover BOTH A (at committed-profile) and B cleanly with both secret slots!
        val restarted = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restarted.getPluginState(idA)!!.status)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restarted.getPluginState(idB)!!.status)
        assertEquals(committed.cacheIdentity, restarted.currentCacheIdentity(idA))
        assertEquals(2, vault.listSlotRefs().size)
        synth(restarted, idA, "a-after-restart")
        assertTrue(wire.bodyText().contains("committed-profile"))
        synth(restarted, idB, "b-after-restart")

        // Also test persistent primary write fault: next write rejected without touching sole matching mirror.
        val pStorage = DelegatingStoragePort(defaultPort)
        val pFail = AtomicBoolean(false)
        pStorage.onWriteAtomic = { target, _, _ ->
            if (pFail.get() && target.name == FileTtsPluginStore.INDEX_FILE_NAME) {
                throw IllegalStateException("persistent primary write fault")
            }
        }
        val repo2 = FileTtsPluginRepository(dir, wire, vault, storage = pStorage)
        pFail.set(true)
        val afterFirst = repo2.updateNonSecretConfig(idA, mapOf("profile" to "ep-keep"))
        // Now mirror + ledger hold ep-keep, primary is stale. Attempt another write while primary still fails.
        var blockedWhilePrimaryDown = false
        try {
            repo2.updateNonSecretConfig(idA, mapOf("profile" to "ep-rejected"))
        } catch (_: Exception) {
            blockedWhilePrimaryDown = true
        }
        assertTrue("Write must fail when primary cannot be repaired before overwriting mirror", blockedWhilePrimaryDown)
        // Clear fault -> restart still sees ep-keep, and subsequent write succeeds!
        pFail.set(false)
        val repo3 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(afterFirst.cacheIdentity, repo3.currentCacheIdentity(idA))
        val afterThird = repo3.updateNonSecretConfig(idA, mapOf("profile" to "ep-final"))
        assertTrue(afterThird.configRevision > afterFirst.configRevision)
    }

    @Test
    fun r2_2_staleRemoveCleanupNeverDeletesReinstalledPluginBlobs() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val baseRepo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(baseRepo, v1)
        val pluginId = s1.pluginId
        val blobFile = firstBlob(dir)
        val blobDir = blobFile.parentFile!!

        val failDelete = AtomicBoolean(true)
        val storage = DelegatingStoragePort()
        storage.onDeleteDir = { d ->
            if (failDelete.get() && d.canonicalPath == blobDir.canonicalPath) {
                throw IllegalStateException("synthetic cleanup fault")
            }
        }
        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        assertTrue(repo.remove(pluginId))

        // Reinstall SAME pluginId with SAME content V1 while old directory cleanup is still pending.
        val fresh = install(repo, v1)
        repo.putSecret(pluginId, keyName, markerB)
        assertTrue("Blob must exist before stale cleanup retries", blobFile.isFile)

        // Clear fault and trigger both manual retry AND quota-triggered cleanup.
        failDelete.set(false)
        repo.retryPendingCleanup()
        repo.updateNonSecretConfig(pluginId, mapOf("profile" to "after-cleanup"))
        assertTrue("Stale remove cleanup must NEVER delete reinstalled plugin's active blob", blobFile.isFile)
        synth(repo, pluginId, "post-cleanup-live")

        val restarted = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restarted.getPluginState(pluginId)!!.status)
        assertEquals(fresh.contentSha256, restarted.getPluginState(pluginId)!!.contentSha256)
        assertEquals(1, vault.listSlotRefs().size)

        // Concurrent reinstall with V2: old V1 orphan blob IS cleaned up, V2 survives.
        val v1BlobSha = s1.packageSha256
        failDelete.set(true)
        assertTrue(restarted.remove(pluginId))
        val cStorage = DelegatingStoragePort()
        cStorage.onDeleteDir = { d ->
            if (failDelete.get() && d.canonicalPath == blobDir.canonicalPath) {
                throw IllegalStateException("synthetic cleanup fault 2")
            }
        }
        val cRepo = FileTtsPluginRepository(dir, wire, vault, storage = cStorage)
        val c1 = install(cRepo, v1)
        assertTrue(cRepo.remove(c1.pluginId))
        val c2 = install(cRepo, v2)
        cRepo.putSecret(c2.pluginId, keyName, markerA)
        val v2Blob = File(blobDir, "${c2.packageSha256}.json")
        val oldV1Blob = File(blobDir, "$v1BlobSha.json")
        failDelete.set(false)
        cRepo.retryPendingCleanup()
        assertTrue("New V2 active blob must survive", v2Blob.isFile)
        assertFalse("Old unreferenced V1 orphan blob should be pruned", oldV1Blob.isFile)

        // Real barrier overlap: Thread A holds perPluginLock inside deleteDirRecursively after remove,
        // Thread B tries to apply preflighted reinstall of the same pluginId and must wait on Thread A
        // (zero mis-deletion, zero deadlock).
        failDelete.set(true)
        assertTrue(cRepo.remove(c2.pluginId))
        val readyReinstall = preflight(cRepo, v1).createConfirmation(true)
        val enteredDelete = CountDownLatch(1)
        val releaseDelete = CountDownLatch(1)
        val pauseDelete = AtomicBoolean(true)
        cStorage.onDeleteDir = { d ->
            if (pauseDelete.get() && d.canonicalPath == blobDir.canonicalPath) {
                enteredDelete.countDown()
                if (!releaseDelete.await(8, TimeUnit.SECONDS)) {
                    throw AssertionError("cleanup overlap barrier timed out")
                }
            }
        }
        failDelete.set(false)
        val cleanTask = java.util.concurrent.FutureTask<Unit> { cRepo.retryPendingCleanup() }
        val applyTask = java.util.concurrent.FutureTask<FileTtsPluginRecordState> { cRepo.applyImport(readyReinstall) }
        val threadA = Thread(cleanTask, "r2-2-cleaner")
        val threadB = Thread(applyTask, "r2-2-installer")
        var blockedByCleaner = false
        try {
            threadA.start()
            assertTrue("Cleaner did not reach deleteDirRecursively barrier", enteredDelete.await(4, TimeUnit.SECONDS))
            threadB.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            @Suppress("DEPRECATION") val cleanerTid = threadA.id
            @Suppress("DEPRECATION") val installerTid = threadB.id
            while (!applyTask.isDone && System.nanoTime() < deadline) {
                val ownerId = findLockOwnerIdIfBlocked(installerTid)
                if (ownerId == cleanerTid) {
                    blockedByCleaner = true
                    break
                }
                Thread.sleep(10)
            }
            assertTrue("Installer must block on cleaner's perPluginLock", blockedByCleaner)
        } finally {
            pauseDelete.set(false)
            releaseDelete.countDown()
        }
        cleanTask.get(5, TimeUnit.SECONDS)
        val freshAfterOverlap = applyTask.get(5, TimeUnit.SECONDS)
        cRepo.putSecret(freshAfterOverlap.pluginId, keyName, markerB)
        val upgradedAfterOverlap = install(cRepo, v2, allowReauth = false)
        assertTrue(upgradedAfterOverlap.hasPreviousVersion)

        val overlapRestart = FileTtsPluginRepository(dir, wire, vault)
        synth(overlapRestart, freshAfterOverlap.pluginId, "overlap-v2")
        assertTrue(wire.bodyText().contains("example-tts-v2"))
        val overlapRollback = overlapRestart.rollback(freshAfterOverlap.pluginId, upgradedAfterOverlap.generation)
        assertEquals(freshAfterOverlap.contentSha256, overlapRollback.contentSha256)
        synth(overlapRestart, freshAfterOverlap.pluginId, "overlap-v1")
        assertTrue(wire.bodyText().contains("example-tts-v1"))
        assertTrue(wire.headersOrBearerCheck(markerB))
        assertTrue(File(blobDir, "${freshAfterOverlap.packageSha256}.json").isFile)
    }

    private fun Wire.headersOrBearerCheck(secret: String): Boolean =
        seen?.headers?.values?.any { it == "Bearer $secret" } == true

    private fun findLockOwnerIdIfBlocked(threadId: Long): Long? {
        val factory = Class.forName("java.lang.management.ManagementFactory")
        val mxBeanInterface = Class.forName("java.lang.management.ThreadMXBean")
        val threadInfoClass = Class.forName("java.lang.management.ThreadInfo")
        val bean = factory.getMethod("getThreadMXBean").invoke(null)
        val info = mxBeanInterface.getMethod("getThreadInfo", Long::class.javaPrimitiveType).invoke(bean, threadId)
            ?: return null
        val state = threadInfoClass.getMethod("getThreadState").invoke(info) as Thread.State
        if (state != Thread.State.BLOCKED) return null
        return threadInfoClass.getMethod("getLockOwnerId").invoke(info) as Long
    }

    @Test
    fun r2_3_transientReadFaultNeverMarksCorruptedDisabledOrPurgesSecrets() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val initRepo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(initRepo, v1)
        val pluginId = s1.pluginId
        initRepo.putSecret(pluginId, keyName, markerA)
        val blobFile = firstBlob(dir)
        val originalBytes = blobFile.readBytes()

        // 1. One-shot arbitrary RuntimeException while reading blob.
        val failOnce = AtomicBoolean(true)
        val sRuntime = DelegatingStoragePort()
        sRuntime.onReadBytes = { file, _ ->
            if (file.canonicalPath == blobFile.canonicalPath && failOnce.compareAndSet(true, false)) {
                throw IllegalStateException("one read unavailable")
            }
        }
        var openRejected = false
        try {
            FileTtsPluginRepository(dir, wire, vault, storage = sRuntime)
        } catch (_: Exception) {
            openRejected = true
        }
        assertTrue("Transient blob read failure must reject open instead of persisting CORRUPTED_DISABLED", openRejected)
        assertArrayEquals(originalBytes, blobFile.readBytes())
        assertEquals(1, vault.listSlotRefs().size)

        // Normal reopen restores exact ACTIVE state, generation, configRevision, and secret slot.
        val recovered1 = FileTtsPluginRepository(dir, wire, vault)
        val st1 = recovered1.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, st1.status)
        assertEquals(s1.generation, st1.generation)
        assertTrue(st1.hasConfiguredSecrets)
        assertEquals(1, vault.listSlotRefs().size)

        // 2. Wrapped IOException on reading index.json / commit-ledger.json leaves disk & slots untouched.
        val idxFile = File(dir, FileTtsPluginStore.INDEX_FILE_NAME)
        val ledgerFile = File(dir, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME)
        for (targetFile in listOf(idxFile, ledgerFile)) {
            val failTarget = AtomicBoolean(true)
            val sIo = DelegatingStoragePort()
            sIo.onReadBytes = { file, _ ->
                if (file.canonicalPath == targetFile.canonicalPath && failTarget.compareAndSet(true, false)) {
                    throw TransientReadException("simulated transient I/O", IOException("EIO"))
                }
            }
            var rejected = false
            try {
                FileTtsPluginRepository(dir, wire, vault, storage = sIo)
            } catch (_: FileTtsPluginException) {
                rejected = true
            }
            assertTrue("Transient read error on ${targetFile.name} must reject open", rejected)
            assertEquals(1, vault.listSlotRefs().size)
        }
        val recovered2 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recovered2.getPluginState(pluginId)!!.status)
        assertEquals(1, vault.listSlotRefs().size)

        // 3. Real content corruption (flipped byte) MUST still isolate to CORRUPTED_DISABLED.
        val corrupted = originalBytes.clone().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0xFF).toByte() }
        blobFile.writeBytes(corrupted)
        val afterRealCorrupt = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, afterRealCorrupt.getPluginState(pluginId)!!.status)
        assertNull(afterRealCorrupt.getProvider(pluginId))
    }

    @Test
    fun r2_4_manualDisableIntentSurvivesCorruptionRepairAndReauth() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()

        // Case A: manual disable -> corrupt -> compatible V2 update (SAME_VERSION_CONTENT_UPDATE) -> stays DISABLED.
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)
        val disabled = repo1.disable(pluginId, "manual")
        assertTrue(disabled.manuallyDisabled)

        firstBlob(dir).writeText("{", Charsets.UTF_8)
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        val corruptState = repo2.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, corruptState.status)
        assertTrue(corruptState.manuallyDisabled)

        val repairedV2 = install(repo2, v2, allowReauth = false)
        assertEquals("Repairing corrupted plugin must NOT clear manual disable", FileTtsPluginRecordStatus.DISABLED, repairedV2.status)
        assertTrue(repairedV2.manuallyDisabled)
        repo2.putSecret(pluginId, keyName, markerB)

        val repo3 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.DISABLED, repo3.getPluginState(pluginId)!!.status)
        assertTrue(repo3.getPluginState(pluginId)!!.manuallyDisabled)
        try {
            synth(repo3, pluginId, "blocked-manual")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(0, wire.calls.get())

        // Case B: target-changing explicit reauth while manually DISABLED -> STILL DISABLED.
        val reauthed = install(repo3, changedTarget, allowReauth = true)
        assertEquals(FileTtsPluginRecordStatus.DISABLED, reauthed.status)
        assertTrue(reauthed.manuallyDisabled)
        repo3.putSecret(pluginId, keyName, markerA)
        try {
            synth(repo3, pluginId, "blocked-after-reauth")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(0, wire.calls.get())

        // Explicit enable re-verifies and clears manual disable -> synthesis succeeds.
        val enabled = repo3.enable(pluginId)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, enabled.status)
        assertFalse(enabled.manuallyDisabled)
        synth(repo3, pluginId, "now-enabled")
        assertEquals(1, wire.calls.get())

        // Case C: genuine remove + fresh install starts ACTIVE with manuallyDisabled = false.
        assertTrue(repo3.remove(pluginId))
        val fresh = install(repo3, v1)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, fresh.status)
        assertFalse(fresh.manuallyDisabled)
    }

    @Test
    fun r2_5_reimportRepairsSameDigestCorruptedBlobAndRejectsWriteFailure() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        val blobFile = firstBlob(dir)
        val v1Bytes = v1.toByteArray(Charsets.UTF_8)

        // 1. Truncate blob to 1 byte -> restart (CORRUPTED_DISABLED) -> re-import intact V1 -> disk repaired!
        blobFile.writeText("{", Charsets.UTF_8)
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, repo2.getPluginState(pluginId)!!.status)
        val repaired = install(repo2, v1, allowReauth = false)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, repaired.status)
        assertEquals(v1Bytes.size.toLong(), blobFile.length())
        assertEquals(s1.packageSha256, FileTtsIdentity.sha256Hex(blobFile.readBytes()))
        repo2.putSecret(pluginId, keyName, markerB)
        synth(repo2, pluginId, "after-repair")

        val repo3 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, repo3.getPluginState(pluginId)!!.status)
        assertEquals(1, vault.listSlotRefs().size)
        val repo4 = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, repo4.getPluginState(pluginId)!!.status)
        assertEquals(1, vault.listSlotRefs().size)

        // 2. Healthy identical V1 still returns NO_OP_SAME_CONTENT.
        val healthyPre = preflight(repo4, v1)
        assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, healthyPre.kind)
        assertFalse(healthyPre.canApply)

        // 3. In-process corruption (truncated, same-length flipped byte, missing) MUST NOT return NO_OP_SAME_CONTENT
        //    and MUST NOT mutate disk during preflight; applyImport repairs atomically (or fails on write error).
        val flipped = v1Bytes.clone().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        for ((label, corruptAction) in listOf<Pair<String, () -> Unit>>(
            "truncated" to { blobFile.writeText("{", Charsets.UTF_8) },
            "flipped" to { blobFile.writeBytes(flipped) },
            "missing" to { blobFile.delete() }
        )) {
            corruptAction()
            val pre = preflight(repo4, v1)
            assertNotEquals("In-process $label blob must NOT be reported as NO_OP_SAME_CONTENT", FileTtsPreflightKind.NO_OP_SAME_CONTENT, pre.kind)
            assertTrue("In-process $label blob must be repairable", pre.canApply)
            // Preflight must not silently rewrite the damaged blob.
            if (label != "missing") {
                assertNotEquals(s1.packageSha256, FileTtsIdentity.sha256Hex(blobFile.readBytes()))
            } else {
                assertFalse(blobFile.exists())
            }
            val fixed = repo4.applyImport(pre.createConfirmation(false))
            assertEquals(FileTtsPluginRecordStatus.ACTIVE, fixed.status)
            assertEquals(s1.packageSha256, FileTtsIdentity.sha256Hex(blobFile.readBytes()))
        }

        // 4. Write failure during same-digest repair must NOT report success.
        blobFile.writeText("{", Charsets.UTF_8)
        val failWrite = AtomicBoolean(true)
        val fStorage = DelegatingStoragePort()
        fStorage.onWriteAtomic = { target, _, _ ->
            if (failWrite.get() && target.canonicalPath == blobFile.canonicalPath) {
                throw IllegalStateException("injected blob repair write failure")
            }
        }
        val repoFail = FileTtsPluginRepository(dir, wire, vault, storage = fStorage)
        val preFail = preflight(repoFail, v1)
        assertTrue(preFail.canApply)
        var failed = false
        try {
            repoFail.applyImport(preFail.createConfirmation(false))
        } catch (_: Exception) {
            failed = true
        }
        assertTrue("Failed blob repair write must throw instead of reporting success", failed)
        assertNotEquals(v1Bytes.size.toLong(), blobFile.length())
    }
}
