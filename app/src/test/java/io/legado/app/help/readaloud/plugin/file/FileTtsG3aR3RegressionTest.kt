package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertArrayEquals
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
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Targeted JVM regression suite for Codex G3A-R3 findings (1–4).
 * Uses only private temp directories, fake secret stores, synthetic tokens, and fake HTTP transport.
 */
class FileTtsG3aR3RegressionTest {

    private val keyName = "apiKey"
    private val markerA = "synthetic-r3-a"
    private val markerB = "synthetic-r3-b"

    private val v1: String = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
    private val v2: String = FileTtsTestFixtures.loadResourceText("example-post-v2.json")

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
                body = FileTtsTestFixtures.taggedWav(53, 64, 24_000),
                contentType = "audio/wav"
            )
        }

        fun bodyText(): String = String(seen?.body ?: ByteArray(0), Charsets.UTF_8)

        fun hasBearer(value: String): Boolean =
            seen?.headers?.values?.any { it == "Bearer $value" } == true
    }

    private class DelegatingStoragePort(
        private val delegate: FileTtsStoragePort = DefaultFileTtsStoragePort()
    ) : FileTtsStoragePort by delegate {
        @Volatile var onReadBytes: ((File, Int) -> Unit)? = null
        @Volatile var onWriteAtomic: ((File, ByteArray, String) -> Unit)? = null
        @Volatile var onCommitIndexAtomic: ((File, File, File, ByteArray, String, ByteArray, String) -> Unit)? = null
        @Volatile var onListFiles: ((File) -> Unit)? = null
        @Volatile var afterCommitIndexAtomic: (() -> Unit)? = null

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
            } else {
                writeAtomic(mirrorFile, indexBytes, indexSha256)
                writeAtomic(ledgerFile, ledgerBytes, ledgerSha256)
                try {
                    writeAtomic(indexFile, indexBytes, indexSha256)
                } catch (t: Throwable) {
                    throw PrimarySyncDelayedException("主索引同步延迟：'${indexFile.name}'", t)
                }
            }
            afterCommitIndexAtomic?.invoke()
        }

        override fun listFiles(dir: File): List<File> {
            onListFiles?.invoke(dir)
            return delegate.listFiles(dir)
        }
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("tts-file-g3a-r3-").toFile()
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
        requestId: String = "r3-req"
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
    fun r3_1_missingLedgerCannotRebuildProtectsConsistentReplicasFromOverwrite() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val initRepo = FileTtsPluginRepository(dir, wire, vault)
        val idA = install(initRepo, v1).pluginId
        initRepo.putSecret(idA, keyName, markerA)
        initRepo.updateNonSecretConfig(idA, mapOf("profile" to "committed-a"))
        val idB = install(initRepo, v1.replace("example.http.tts", "plugin.b")).pluginId
        initRepo.putSecret(idB, keyName, markerB)
        val originalA = initRepo.currentCacheIdentity(idA)!!

        val ledgerFile = File(dir, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME)
        val mirrorFile = File(dir, FileTtsPluginStore.INDEX_MIRROR_FILE_NAME)
        val indexFile = File(dir, FileTtsPluginStore.INDEX_FILE_NAME)
        val snapMirror = mirrorFile.readBytes()
        val snapIndex = indexFile.readBytes()
        assertArrayEquals(snapMirror, snapIndex)

        // Delete ledger and persistently fail every write to ledger.
        assertTrue(ledgerFile.delete())
        val defaultPort = DefaultFileTtsStoragePort()
        val blockLedger = AtomicBoolean(true)
        val storage = DelegatingStoragePort(defaultPort)
        storage.onWriteAtomic = { target, _, _ ->
            if (blockLedger.get() && target.canonicalPath == ledgerFile.canonicalPath) {
                throw IllegalStateException("cannot write ledger")
            }
        }
        storage.onCommitIndexAtomic = { _, mFile, _, iBytes, iSha, _, _ ->
            defaultPort.writeAtomic(mFile, iBytes, iSha)
            throw IllegalStateException("cannot write ledger")
        }

        // Open and/or write MUST fail without overwriting the consistent dual replicas.
        var opened = false
        try {
            val degraded = FileTtsPluginRepository(dir, wire, vault, storage = storage)
            opened = true
            degraded.updateNonSecretConfig(idA, mapOf("profile" to "not-committed"))
            fail("Expected write to fail when ledger is missing and cannot be rebuilt")
        } catch (_: Exception) {
            // Either rejected on open or rejected on write before modifying mirror/index.
        }
        assertArrayEquals("Mirror must stay intact when ledger cannot be rebuilt (opened=$opened)", snapMirror, mirrorFile.readBytes())
        assertArrayEquals("Primary index must stay intact when ledger cannot be rebuilt", snapIndex, indexFile.readBytes())
        assertEquals(2, vault.listSlotRefs().size)

        // Runtime ledger deletion after healthy open must also refuse writes before touching mirror.
        blockLedger.set(false)
        val healthyRepo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        assertTrue(ledgerFile.delete())
        blockLedger.set(true)
        try {
            healthyRepo.updateNonSecretConfig(idA, mapOf("profile" to "runtime-blocked"))
            fail("Expected runtime write with missing unwritable ledger to fail")
        } catch (_: Exception) {
            // Expected
        }
        try {
            healthyRepo.remove(idA)
            fail("Expected runtime remove with missing unwritable ledger to fail")
        } catch (_: Exception) {
            // Expected
        }
        assertArrayEquals(snapMirror, mirrorFile.readBytes())
        assertArrayEquals(snapIndex, indexFile.readBytes())
        assertEquals(2, vault.listSlotRefs().size)

        // Fault cleared -> restart recovers BOTH A and B with original identities, secrets, and writes succeed!
        blockLedger.set(false)
        val recovered = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recovered.getPluginState(idA)!!.status)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recovered.getPluginState(idB)!!.status)
        assertEquals(originalA, recovered.currentCacheIdentity(idA))
        assertEquals(2, vault.listSlotRefs().size)
        synth(recovered, idA, "r3-1-a")
        assertTrue(wire.bodyText().contains("committed-a"))
        assertTrue(wire.hasBearer(markerA))
        synth(recovered, idB, "r3-1-b")
        assertTrue(wire.hasBearer(markerB))
        val updated = recovered.updateNonSecretConfig(idA, mapOf("profile" to "after-recover"))
        assertTrue(updated.configRevision > originalA.configRevision)

        // Control: brand-new empty directory first install succeeds.
        val freshDir = Files.createTempDirectory("tts-file-g3a-r3-fresh-").toFile()
        try {
            val freshRepo = FileTtsPluginRepository(freshDir, wire, InMemoryFileTtsSecretStore())
            val first = install(freshRepo, v1)
            assertEquals(FileTtsPluginRecordStatus.ACTIVE, first.status)
        } finally {
            freshDir.deleteRecursively()
        }

        // Control: contradictory primary/mirror with missing ledger still fail-closed isolates.
        val conflictDir = Files.createTempDirectory("tts-file-g3a-r3-conflict-").toFile()
        try {
            val cRepo = FileTtsPluginRepository(conflictDir, wire, InMemoryFileTtsSecretStore())
            val cA = install(cRepo, v1).pluginId
            cRepo.updateNonSecretConfig(cA, mapOf("profile" to "v1-old"))
            val stalePrimary = File(conflictDir, FileTtsPluginStore.INDEX_FILE_NAME).readBytes()
            cRepo.updateNonSecretConfig(cA, mapOf("profile" to "v1-new"))
            File(conflictDir, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME).delete()
            File(conflictDir, FileTtsPluginStore.INDEX_FILE_NAME).writeBytes(stalePrimary)
            val afterConflict = FileTtsPluginRepository(conflictDir, wire, InMemoryFileTtsSecretStore())
            assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, afterConflict.getPluginState(cA)!!.status)
            assertNull(afterConflict.getProvider(cA))
        } finally {
            conflictDir.deleteRecursively()
        }
    }

    @Test
    fun r3_2_wrappedPluginExceptionTransientReadFaultNeverPurgesSecretsOrHistory() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()

        // Case A: Single-version plugin with one-shot and persistent wrapped FileTtsPluginException read fault.
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)
        val v1Blob = firstBlob(dir)
        val v1Bytes = v1Blob.readBytes()
        val v1Id = repo1.currentCacheIdentity(pluginId)!!

        val failOnce = AtomicBoolean(true)
        val portOnce = DelegatingStoragePort().apply {
            onReadBytes = { file, _ ->
                if (file.canonicalPath == v1Blob.canonicalPath && failOnce.compareAndSet(true, false)) {
                    throw FileTtsPluginException("temporary read unavailable", IOException("simulated I/O"), true)
                }
            }
        }
        try {
            FileTtsPluginRepository(dir, wire, vault, storage = portOnce)
            fail("Expected wrapped transient FileTtsPluginException read fault to reject open")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertArrayEquals(v1Bytes, v1Blob.readBytes())
        assertEquals(1, vault.listSlotRefs().size)

        // Persistent fault across two opens still preserves disk & secret slot.
        val portAlways = DelegatingStoragePort().apply {
            onReadBytes = { file, _ ->
                if (file.canonicalPath == v1Blob.canonicalPath) {
                    throw FileTtsPluginException("temporary read unavailable", IOException("simulated I/O"), true)
                }
            }
        }
        repeat(2) {
            try {
                FileTtsPluginRepository(dir, wire, vault, storage = portAlways)
                fail("Expected persistent wrapped transient read fault to reject open")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
        }
        assertEquals(1, vault.listSlotRefs().size)

        // Fault cleared -> exact ACTIVE state, identity, secret, and synthesis restored.
        val recoveredSingle = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recoveredSingle.getPluginState(pluginId)!!.status)
        assertEquals(v1Id, recoveredSingle.currentCacheIdentity(pluginId))
        synth(recoveredSingle, pluginId, "r3-2-single")
        assertTrue(wire.hasBearer(markerA))

        // Case B: Healthy V2/V1 pair — sustained wrapped transient read faults (2 consecutive opens each)
        // on V2 and on V1 must leave ALL disk bytes and secret slots untouched, then recover exact identity + rollback.
        val s2 = install(recoveredSingle, v2, allowReauth = false)
        assertTrue(s2.hasPreviousVersion)
        val v2Blob = File(v1Blob.parentFile!!, "${s2.packageSha256}.json")
        val s2Id = recoveredSingle.currentCacheIdentity(pluginId)!!

        fun snapshotDiskBytes(): Map<String, String> =
            dir.walkTopDown().filter { it.isFile }.associate { f ->
                f.relativeTo(dir).path to FileTtsIdentity.sha256Hex(f.readBytes())
            }

        for (targetBlob in listOf(v2Blob, v1Blob)) {
            val beforeBytes = snapshotDiskBytes()
            val beforeSlots = vault.listSlotRefs()
            val hits = AtomicInteger(0)
            val port = DelegatingStoragePort().apply {
                onReadBytes = { file, _ ->
                    if (file.canonicalPath == targetBlob.canonicalPath) {
                        hits.incrementAndGet()
                        throw FileTtsPluginException("temporary read unavailable", IOException("EIO"), true)
                    }
                }
            }
            repeat(2) {
                try {
                    FileTtsPluginRepository(dir, wire, vault, storage = port)
                    fail("Expected sustained wrapped transient read fault on ${targetBlob.name} to reject open")
                } catch (_: FileTtsPluginException) {
                    // Expected
                }
                assertEquals("Disk contents must remain unchanged after failed open on ${targetBlob.name}", beforeBytes, snapshotDiskBytes())
                assertEquals("Secret slots must remain unchanged after failed open on ${targetBlob.name}", beforeSlots, vault.listSlotRefs())
            }
            assertEquals(2, hits.get())
        }

        val recoveredPair = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, recoveredPair.getPluginState(pluginId)!!.status)
        assertEquals(s2Id, recoveredPair.currentCacheIdentity(pluginId))
        assertTrue(recoveredPair.getPluginState(pluginId)!!.hasPreviousVersion)
        assertEquals(s2Id, synth(recoveredPair, pluginId, "r3-2-pair-v2"))
        assertTrue(wire.bodyText().contains("example-tts-v2"))
        assertTrue(wire.hasBearer(markerA))

        // Case C: Real corruption of V2 WITH transient read error on previous V1 must NOT mark CORRUPTED_DISABLED!
        val v2Original = v2Blob.readBytes()
        v2Blob.writeText("{", Charsets.UTF_8)
        val prevFault = DelegatingStoragePort().apply {
            onReadBytes = { file, _ ->
                if (file.canonicalPath == v1Blob.canonicalPath) {
                    throw FileTtsPluginException("temporary previous read unavailable", IOException("EIO"), true)
                }
            }
        }
        try {
            FileTtsPluginRepository(dir, wire, vault, storage = prevFault)
            fail("Expected transient read error on previous blob during fallback to reject open")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(1, vault.listSlotRefs().size)
        // Restore V2 so real rollback check runs cleanly.
        v2Blob.writeBytes(v2Original)
        val afterRestore = FileTtsPluginRepository(dir, wire, vault)
        val rolled = afterRestore.rollback(pluginId, s2.generation)
        assertEquals(s1.contentSha256, rolled.contentSha256)
        synth(afterRestore, pluginId, "r3-2-rollback")
        assertTrue(wire.bodyText().contains("example-tts-v1"))
        assertTrue(wire.hasBearer(markerA))
    }

    @Test
    fun r3_3_sameDigestInProcessRepairPreservesRealPreviousHistory() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)

        // Case A (no history): V1 only -> truncate in-process -> repair V1 -> still hasPreviousVersion == false.
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)
        val v1Blob = firstBlob(dir)
        v1Blob.writeText("{", Charsets.UTF_8)
        val repairedV1 = install(repo1, v1, allowReauth = false)
        assertFalse("Same-digest repair with no prior history must not fabricate self-history", repairedV1.hasPreviousVersion)
        assertEquals(v1, v1Blob.readText(Charsets.UTF_8))

        // Case B (with history): V1 -> same-version V2 -> truncate V2 in-process -> repair V2 -> V1 preserved!
        val s2 = install(repo1, v2, allowReauth = false)
        assertTrue(s2.hasPreviousVersion)
        val v2Blob = File(v1Blob.parentFile!!, "${s2.packageSha256}.json")
        assertTrue(v1Blob.isFile && v2Blob.isFile)

        // Healthy identical V2 still returns NO_OP_SAME_CONTENT.
        val noop = preflight(repo1, v2)
        assertEquals(FileTtsPreflightKind.NO_OP_SAME_CONTENT, noop.kind)
        assertFalse(noop.canApply)

        // Truncate V2 blob in-process and re-import intact V2.
        v2Blob.writeText("{", Charsets.UTF_8)
        val repairedV2 = install(repo1, v2, allowReauth = false)
        assertEquals(v2, v2Blob.readText(Charsets.UTF_8))
        assertTrue("True previous V1 blob must remain on disk after repairing V2", v1Blob.isFile)
        assertTrue("Real previous history must be preserved after repairing V2", repairedV2.hasPreviousVersion)
        assertEquals(s1.contentSha256, repairedV2.previousContentSha256)

        // Restart -> rollback to V1 must actually serve V1 body and keep secret.
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        assertTrue(repo2.getPluginState(pluginId)!!.hasPreviousVersion)
        val rolledBack = repo2.rollback(pluginId, repairedV2.generation)
        assertEquals(s1.contentSha256, rolledBack.contentSha256)
        assertNotEquals(s2.contentSha256, rolledBack.contentSha256)
        synth(repo2, pluginId, "r3-3-rolled-v1")
        assertTrue(wire.bodyText().contains("example-tts-v1"))
        assertTrue(wire.hasBearer(markerA))

        // Case C: Re-apply V2, truncate V2 again, repair V2, THEN corrupt V2 again -> restart auto-recovers V1!
        val s2Again = install(repo2, v2, allowReauth = false)
        v2Blob.writeText("{", Charsets.UTF_8)
        val repairedAgain = install(repo2, v2, allowReauth = false)
        assertTrue(repairedAgain.hasPreviousVersion)
        v2Blob.writeText("{", Charsets.UTF_8)
        val autoRecovered = FileTtsPluginRepository(dir, wire, vault)
        val autoState = autoRecovered.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, autoState.status)
        assertEquals(s1.contentSha256, autoState.contentSha256)
        assertTrue(autoState.generation > s2Again.generation)
        synth(autoRecovered, pluginId, "r3-3-auto-v1")
        assertTrue(wire.bodyText().contains("example-tts-v1"))
    }

    @Test
    fun r3_4_postCommitPruneListFilesFailureDoesNotFailCommittedApplyOrRollback() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val baseRepo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(baseRepo, v1)
        val pluginId = s1.pluginId
        baseRepo.putSecret(pluginId, keyName, markerA)
        val beforeId = baseRepo.currentCacheIdentity(pluginId)!!
        val blobDir = firstBlob(dir).parentFile!!

        val committed = AtomicBoolean(false)
        val failNextList = AtomicBoolean(false)
        val hitListFault = AtomicBoolean(false)
        val storage = DelegatingStoragePort().apply {
            afterCommitIndexAtomic = {
                committed.set(true)
            }
            onListFiles = { target ->
                if (target.canonicalPath == blobDir.canonicalPath &&
                    committed.get() &&
                    failNextList.get() &&
                    hitListFault.compareAndSet(false, true)
                ) {
                    throw IllegalStateException("simulated postcommit list failure")
                }
            }
        }

        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        val v3 = v2.replace("example-tts-v2", "example-tts-v3").replace("/v2/synthesize", "/v3/synthesize")
        val s2 = install(repo, v2, allowReauth = false)

        // Upgrade V2 -> V3 with post-commit listFiles failure (V1 becomes orphan).
        committed.set(false)
        failNextList.set(true)
        hitListFault.set(false)
        val preV3 = preflight(repo, v3)
        val s3 = repo.applyImport(preV3.createConfirmation(false))
        assertTrue("Expected post-commit listFiles fault to have fired", hitListFault.get())
        assertEquals(preV3.contentSha256, s3.contentSha256)
        assertNotEquals(beforeId, s3.cacheIdentity)
        assertTrue(repo.recentDiagnostics().isNotEmpty())

        // Retry cleanup after clearing fault actually prunes obsolete V1 blob!
        failNextList.set(false)
        val v1Blob = File(blobDir, "${s1.packageSha256}.json")
        val v2Blob = File(blobDir, "${s2.packageSha256}.json")
        val v3Blob = File(blobDir, "${s3.packageSha256}.json")
        repo.retryPendingCleanup()
        assertFalse("Obsolete V1 blob should be pruned after retry", v1Blob.exists())
        assertTrue(v2Blob.isFile && v3Blob.isFile)

        // Restart matches live V3 and serves V3 body.
        val restartedAfterApply = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(s3.cacheIdentity, restartedAfterApply.currentCacheIdentity(pluginId))
        synth(restartedAfterApply, pluginId, "r3-4-v3")
        assertTrue(wire.bodyText().contains("example-tts-v3"))

        // Rollback V3 -> V2 with post-commit listFiles failure (V3 becomes orphan).
        val rbRepo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        committed.set(false)
        failNextList.set(true)
        hitListFault.set(false)
        val rolled = rbRepo.rollback(pluginId, s3.generation)
        assertTrue("Expected post-commit listFiles fault on rollback", hitListFault.get())
        assertEquals(s2.contentSha256, rolled.contentSha256)
        failNextList.set(false)
        rbRepo.retryPendingCleanup()
        assertFalse("Obsolete V3 blob should be pruned after rollback retry", v3Blob.exists())
        assertTrue(v2Blob.isFile)
        synth(rbRepo, pluginId, "r3-4-v2")
        assertTrue(wire.bodyText().contains("example-tts-v2"))

        // Control: pre-commit blob writeAtomic failure still throws and preserves V2.
        val preCommitStorage = DelegatingStoragePort().apply {
            onWriteAtomic = { target, _, _ ->
                if (target.parentFile?.canonicalPath == blobDir.canonicalPath) {
                    throw IllegalStateException("injected precommit write failure")
                }
            }
        }
        val pcRepo = FileTtsPluginRepository(dir, wire, vault, storage = preCommitStorage)
        val preFail = preflight(pcRepo, v3)
        var preFailed = false
        try {
            pcRepo.applyImport(preFail.createConfirmation(false))
        } catch (_: Exception) {
            preFailed = true
        }
        assertTrue("Pre-commit write failure must throw", preFailed)
        assertEquals(s2.contentSha256, pcRepo.getPluginState(pluginId)!!.contentSha256)
    }
}
