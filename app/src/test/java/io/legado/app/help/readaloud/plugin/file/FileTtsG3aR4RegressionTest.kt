package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Targeted JVM regression suite for Codex G3A-R4 findings (1–2).
 * Uses only private temp directories, fake secret stores, synthetic tokens, and fake HTTP transport.
 */
class FileTtsG3aR4RegressionTest {

    private val keyName = "apiKey"
    private val markerA = "synthetic-r4-a"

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
                body = FileTtsTestFixtures.taggedWav(59, 64, 24_000),
                contentType = "audio/wav"
            )
        }

        fun bodyText(): String = String(seen?.body ?: ByteArray(0), Charsets.UTF_8)
    }

    private class DelegatingStoragePort(
        private val delegate: FileTtsStoragePort = DefaultFileTtsStoragePort()
    ) : FileTtsStoragePort by delegate {
        @Volatile var onWriteAtomic: ((File, ByteArray, String) -> Unit)? = null
        @Volatile var onCommitIndexAtomic: ((File, File, File, ByteArray, String, ByteArray, String) -> Unit)? = null
        @Volatile var afterCommitIndexAtomic: (() -> Unit)? = null
        @Volatile var onListFiles: ((File) -> List<File>?)? = null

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
            val override = onListFiles?.invoke(dir)
            if (override != null) return override
            return delegate.listFiles(dir)
        }
    }

    private class NullListFile(real: File) : File(real.path) {
        @Volatile var fault = false
        val hits = AtomicInteger(0)

        override fun listFiles(): Array<File>? {
            if (!fault) return super.listFiles()
            hits.incrementAndGet()
            return null
        }
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("tts-file-g3a-r4-").toFile()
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
        requestId: String = "r4-req"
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
    fun r4_1_interruptedFirstInstallAllowsInProcessRetryAndCleanRestart() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()
        val defaultPort = DefaultFileTtsStoragePort()

        // Subcase A: Fail the FIRST user commit (containing A) right after writing mirror, BEFORE ledger.
        // Then retry A and install B IN-PROCESS without restarting.
        val dirA = File(dir, "in-process").apply { mkdirs() }
        val failOnceA = AtomicBoolean(true)
        val portA = DelegatingStoragePort(defaultPort).apply {
            onCommitIndexAtomic = { indexFile, mirrorFile, ledgerFile, indexBytes, indexSha, ledgerBytes, ledgerSha ->
                defaultPort.writeAtomic(mirrorFile, indexBytes, indexSha)
                if (failOnceA.compareAndSet(true, false)) {
                    throw IllegalStateException("first pre-ledger failure")
                }
                defaultPort.writeAtomic(ledgerFile, ledgerBytes, ledgerSha)
                defaultPort.writeAtomic(indexFile, indexBytes, indexSha)
            }
        }
        val repoA = FileTtsPluginRepository(dirA, wire, vault, storage = portA)
        val preA1 = preflight(repoA, v1)
        val idA = preA1.pluginId
        try {
            repoA.applyImport(preA1.createConfirmation(true))
            fail("Expected first pre-ledger failure")
        } catch (e: IllegalStateException) {
            assertEquals("first pre-ledger failure", e.message)
        }
        assertFalse("Fault must have fired on first user commit", failOnceA.get())
        assertEquals(0, repoA.listPluginStates().size)

        val retryPreA = preflight(repoA, v1)
        assertEquals(FileTtsPreflightKind.FIRST_INSTALL, retryPreA.kind)
        val installedA = repoA.applyImport(retryPreA.createConfirmation(false))
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, installedA.status)

        val preB = preflight(repoA, v2.replace("example.http.tts", "plugin.b"))
        assertEquals(FileTtsPreflightKind.FIRST_INSTALL, preB.kind)
        val installedB = repoA.applyImport(preB.createConfirmation(false))
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, installedB.status)

        val restartedA = FileTtsPluginRepository(dirA, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restartedA.getPluginState(idA)!!.status)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restartedA.getPluginState(installedB.pluginId)!!.status)

        // Subcase B: Immediate restart after first pre-ledger failure -> empty repo, A absent & FIRST_INSTALL.
        val dirB = File(dir, "restart-after-fail").apply { mkdirs() }
        val failOnceB = AtomicBoolean(true)
        val portB = DelegatingStoragePort(defaultPort).apply {
            onCommitIndexAtomic = { indexFile, mirrorFile, ledgerFile, indexBytes, indexSha, ledgerBytes, ledgerSha ->
                defaultPort.writeAtomic(mirrorFile, indexBytes, indexSha)
                if (failOnceB.compareAndSet(true, false)) {
                    throw IllegalStateException("first pre-ledger failure")
                }
                defaultPort.writeAtomic(ledgerFile, ledgerBytes, ledgerSha)
                defaultPort.writeAtomic(indexFile, indexBytes, indexSha)
            }
        }
        val repoB = FileTtsPluginRepository(dirB, wire, vault, storage = portB)
        val preB1 = preflight(repoB, v1)
        try {
            repoB.applyImport(preB1.createConfirmation(true))
            fail("Expected first pre-ledger failure")
        } catch (_: IllegalStateException) {
            // Expected
        }
        val restartedB = FileTtsPluginRepository(dirB, wire, vault)
        assertTrue("Uncommitted first install must not appear after restart", restartedB.listPluginStates().isEmpty())
        assertNull(restartedB.getPluginState(preB1.pluginId))
        assertNull(restartedB.getProvider(preB1.pluginId))
        assertNull(restartedB.currentCacheIdentity(preB1.pluginId))
        val rePreB = preflight(restartedB, v1)
        assertEquals(FileTtsPreflightKind.FIRST_INSTALL, rePreB.kind)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restartedB.applyImport(rePreB.createConfirmation(false)).status)

        // Subcase C: Simulated hard crash (mirror + candidate blob left on disk alongside epoch-0 baseline, no finally).
        val dirC = File(dir, "hard-crash").apply { mkdirs() }
        val seedPort = DelegatingStoragePort(defaultPort)
        val seedRepo = FileTtsPluginRepository(dirC, wire, vault, storage = seedPort)
        val preC = preflight(seedRepo, v1)
        val crashStore = FileTtsPluginStore(dirC, FileTtsPackageLoader(), defaultPort)
        val blobBytes = v1.toByteArray(Charsets.UTF_8)
        // Trigger epoch-0 baseline init via normal commit failure on writeAtomic for ledger? Instead use a clean hook:
        val failAfterMirrorNoCleanup = AtomicBoolean(true)
        val portC = DelegatingStoragePort(defaultPort).apply {
            onCommitIndexAtomic = { _, mirrorFile, _, indexBytes, indexSha, _, _ ->
                defaultPort.writeAtomic(mirrorFile, indexBytes, indexSha)
                if (failAfterMirrorNoCleanup.compareAndSet(true, false)) {
                    throw Error("simulated hard crash without finally")
                }
            }
        }
        val crashRepo = FileTtsPluginRepository(dirC, wire, vault, storage = portC)
        val rawCrashBlob = crashStore.writeAndVerifyBlob(
            preC.pluginId, preC.packageSha256, PackageContainerKind.SINGLE_JSON, blobBytes
        )
        assertTrue(rawCrashBlob.isFile)
        try {
            crashRepo.applyImport(preflight(crashRepo, v1).createConfirmation(true))
        } catch (_: Error) {
            // Simulated crash
        }
        // Re-seed candidate blob to simulate no finally cleanup ran at all.
        crashStore.writeAndVerifyBlob(preC.pluginId, preC.packageSha256, PackageContainerKind.SINGLE_JSON, blobBytes)
        val afterCrash = FileTtsPluginRepository(dirC, wire, vault)
        assertTrue(afterCrash.listPluginStates().isEmpty())
        assertFalse("Uncommitted orphan blob should be pruned on restart", rawCrashBlob.exists())

        // Subcase D: Interrupted empty baseline initialization (mirror fail once, ledger fail once) -> retry succeeds.
        val dirD = File(dir, "init-interrupted").apply { mkdirs() }
        val failMirrorOnce = AtomicBoolean(true)
        val failLedgerOnce = AtomicBoolean(true)
        val portD = DelegatingStoragePort(defaultPort).apply {
            onWriteAtomic = { target, _, _ ->
                if (target.name == FileTtsPluginStore.INDEX_MIRROR_FILE_NAME && failMirrorOnce.compareAndSet(true, false)) {
                    throw IllegalStateException("init mirror fault")
                }
                if (target.name == FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME && failLedgerOnce.compareAndSet(true, false)) {
                    throw IllegalStateException("init ledger fault")
                }
            }
        }
        val repoD = FileTtsPluginRepository(dirD, wire, vault, storage = portD)
        try {
            install(repoD, v1)
            fail("Expected init mirror fault")
        } catch (_: IllegalStateException) {
            // Expected
        }
        try {
            install(repoD, v1)
            fail("Expected init ledger fault")
        } catch (_: IllegalStateException) {
            // Expected
        }
        val afterInitRestart = FileTtsPluginRepository(dirD, wire, vault)
        assertTrue(afterInitRestart.listPluginStates().isEmpty())
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, install(afterInitRestart, v1).status)

        // Subcase E: First user commit ledger succeeded, primary sync failed -> restart recovers A as ACTIVE.
        val dirE = File(dir, "first-primary-delayed").apply { mkdirs() }
        val delayFirstPrimary = AtomicBoolean(true)
        val portE = DelegatingStoragePort(defaultPort).apply {
            onCommitIndexAtomic = { indexFile, mirrorFile, ledgerFile, indexBytes, indexSha, ledgerBytes, ledgerSha ->
                defaultPort.writeAtomic(mirrorFile, indexBytes, indexSha)
                defaultPort.writeAtomic(ledgerFile, ledgerBytes, ledgerSha)
                if (delayFirstPrimary.compareAndSet(true, false)) {
                    throw PrimarySyncDelayedException("first primary sync delayed")
                }
                defaultPort.writeAtomic(indexFile, indexBytes, indexSha)
            }
        }
        val repoE = FileTtsPluginRepository(dirE, wire, vault, storage = portE)
        val sE = install(repoE, v1)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, sE.status)
        val restartedE = FileTtsPluginRepository(dirE, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, restartedE.getPluginState(sE.pluginId)!!.status)
        assertEquals(sE.contentSha256, restartedE.getPluginState(sE.pluginId)!!.contentSha256)

        // Subcase F (control): Contradictory old repo (epoch >= 1, ledger missing) STILL fail-closed isolates.
        val dirF = File(dir, "old-conflict").apply { mkdirs() }
        val repoF = FileTtsPluginRepository(dirF, wire, vault)
        val sF = install(repoF, v1)
        repoF.updateNonSecretConfig(sF.pluginId, mapOf("profile" to "old-a"))
        val stalePrimary = File(dirF, FileTtsPluginStore.INDEX_FILE_NAME).readBytes()
        repoF.updateNonSecretConfig(sF.pluginId, mapOf("profile" to "new-b"))
        File(dirF, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME).delete()
        File(dirF, FileTtsPluginStore.INDEX_FILE_NAME).writeBytes(stalePrimary)
        val isolatedF = FileTtsPluginRepository(dirF, wire, vault)
        assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, isolatedF.getPluginState(sF.pluginId)!!.status)
        assertNull(isolatedF.getProvider(sF.pluginId))
    }

    @Test
    fun r4_2_defaultStoragePortListFilesNullRejectedInQuotaAndRetriedPostCommit() = withTempDir { dir ->
        val wire = Wire()
        val vault = InMemoryFileTtsSecretStore()

        // Subcase A: Root dir listFiles() returning null must fail quota check cleanly (no staging leak).
        val dirA = File(dir, "null-quota").apply { mkdirs() }
        val testRoot = NullListFile(dirA)
        val repoA = FileTtsPluginRepository(
            rootDir = testRoot,
            transport = wire,
            secretStore = vault,
            limits = FileTtsManagedPluginLimits(4, 8_192L, 4, 8_192L)
        )
        val occupied = File(dirA, "occupied.bin")
        occupied.writeBytes(ByteArray(8_000))
        try {
            preflight(repoA, v1)
            fail("Control preflight exceeding 8192 bytes must be rejected")
        } catch (_: FileTtsPluginException) {
            // Expected
        }

        testRoot.fault = true
        var rejectedWhenNull = false
        try {
            preflight(repoA, v1)
        } catch (_: FileTtsPluginException) {
            rejectedWhenNull = true
        }
        assertTrue("DefaultFileTtsStoragePort.listFiles()==null must reject preflight instead of counting 0 bytes", rejectedWhenNull)
        assertTrue("Expected NullListFile to be hit", testRoot.hits.get() >= 1)
        assertEquals(8_000L, occupied.length())
        assertTrue(File(dirA, "staging").listFiles().orEmpty().isEmpty())

        // Clear fault and free space -> in-process preflight + install succeed WITHOUT restart!
        testRoot.fault = false
        assertTrue(occupied.delete())
        val installedA = install(repoA, v1)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, installedA.status)

        // Subcase B: Post-commit plugin dir listFiles() returning null through DefaultFileTtsStoragePort.
        val dirB = File(dir, "null-postcommit").apply { mkdirs() }
        val defaultPort = DefaultFileTtsStoragePort()
        val repoB0 = FileTtsPluginRepository(dirB, wire, vault)
        val s1 = install(repoB0, v1)
        val pluginId = s1.pluginId
        repoB0.putSecret(pluginId, keyName, markerA)
        val obsoleteV1Blob = firstBlob(dirB)
        val s2 = install(repoB0, v2, allowReauth = false)

        val nullPluginDir = NullListFile(obsoleteV1Blob.parentFile!!)
        val portB = DelegatingStoragePort(defaultPort).apply {
            onListFiles = { target ->
                if (target.canonicalPath == nullPluginDir.canonicalPath) {
                    defaultPort.listFiles(nullPluginDir)
                } else {
                    null
                }
            }
            afterCommitIndexAtomic = {
                nullPluginDir.fault = true
            }
        }
        val repoB = FileTtsPluginRepository(dirB, wire, vault, storage = portB)
        val v3 = v2.replace("example-tts-v2", "example-tts-v3").replace("/v2/synthesize", "/v3/synthesize")
        val s3 = install(repoB, v3, allowReauth = false)
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, s3.status)
        assertTrue("Expected NullListFile hit after commit", nullPluginDir.hits.get() >= 1)
        assertTrue("Expected diagnostic recorded for null listFiles", repoB.recentDiagnostics().isNotEmpty())
        synth(repoB, pluginId, "r4-2-v3-before-retry")
        assertTrue(wire.bodyText().contains("example-tts-v3"))

        nullPluginDir.fault = false
        repoB.retryPendingCleanup()
        assertFalse("Obsolete V1 blob must be deleted once directory listing recovers", obsoleteV1Blob.exists())
        assertTrue(File(nullPluginDir, "${s2.packageSha256}.json").isFile)
        assertTrue(File(nullPluginDir, "${s3.packageSha256}.json").isFile)

        val rolled = repoB.rollback(pluginId, s3.generation)
        assertEquals(s2.contentSha256, rolled.contentSha256)
        synth(repoB, pluginId, "r4-2-v2-rollback")
        assertTrue(wire.bodyText().contains("example-tts-v2"))

        // Subcase C (control): Normal empty directory returns empty list without throwing.
        val emptyDir = File(dir, "empty-ctrl").apply { mkdirs() }
        assertTrue(defaultPort.listFiles(emptyDir).isEmpty())
    }
}
