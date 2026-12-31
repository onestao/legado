package io.legado.app.help.readaloud.plugin.file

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
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive JVM regression suite for Codex G3A-R1 findings (R1–R4).
 * Uses only private temp directories, fake secret stores, synthetic tokens, and fake HTTP transport.
 */
class FileTtsG3aR1RegressionTest {

    private val keyName = "apiKey"
    private val markerA = "synthetic-r1-a"
    private val markerB = "synthetic-r1-b"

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
                body = FileTtsTestFixtures.taggedWav(43, 64, 24_000),
                contentType = "audio/wav"
            )
        }

        fun hasBearer(value: String): Boolean =
            seen?.headers?.values?.any { it == "Bearer $value" } == true
    }

    private class FaultySlotVault : FileTtsSecretStore {
        private val delegate = InMemoryFileTtsSecretStore()
        @Volatile var failDelete = false
        val blockNextRead = AtomicBoolean(false)
        val readEntered = CountDownLatch(1)
        val readRelease = CountDownLatch(1)

        override fun readSlot(slotRef: String): Map<String, String> {
            if (blockNextRead.compareAndSet(true, false)) {
                readEntered.countDown()
                if (!readRelease.await(8, TimeUnit.SECONDS)) {
                    throw AssertionError("vault read barrier timed out")
                }
            }
            return delegate.readSlot(slotRef)
        }

        override fun writeSlot(slotRef: String, secrets: Map<String, String>) {
            delegate.writeSlot(slotRef, secrets)
        }

        override fun deleteSlot(slotRef: String) {
            if (failDelete) throw IllegalStateException("synthetic slot delete fault")
            delegate.deleteSlot(slotRef)
        }

        override fun listSlotRefs(): Set<String> = delegate.listSlotRefs()
    }

    private class DelegatingStoragePort(
        private val delegate: FileTtsStoragePort = DefaultFileTtsStoragePort()
    ) : FileTtsStoragePort by delegate {
        @Volatile var onCommitIndexAtomic: (() -> Unit)? = null
        @Volatile var onDeleteIfExists: ((File) -> Unit)? = null
        @Volatile var onDeleteDir: ((File) -> Unit)? = null
        @Volatile var onWriteAtomic: ((File, ByteArray, String) -> Unit)? = null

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
            onCommitIndexAtomic?.invoke()
            writeAtomic(mirrorFile, indexBytes, indexSha256)
            writeAtomic(ledgerFile, ledgerBytes, ledgerSha256)
            try {
                writeAtomic(indexFile, indexBytes, indexSha256)
            } catch (t: Throwable) {
                throw PrimarySyncDelayedException("主索引同步延迟：'${indexFile.name}'", t)
            }
        }

        override fun deleteIfExists(file: File) {
            onDeleteIfExists?.invoke(file)
            delegate.deleteIfExists(file)
        }

        override fun deleteDirRecursively(dir: File) {
            onDeleteDir?.invoke(dir)
            delegate.deleteDirRecursively(dir)
        }
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("tts-file-g3a-r1-").toFile()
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
        requestConfig: Map<String, String> = emptyMap(),
        requestId: String = "r1-req"
    ): FileTtsCacheIdentity {
        val provider = repo.getProvider(pluginId) ?: throw AssertionError("provider missing for $pluginId")
        val req = TtsSynthesisRequest(
            requestId = requestId,
            engineCode = provider.descriptor.engineCode,
            speakerCode = provider.builtInSpeakers().first().code,
            text = "测试句子",
            engineConfig = requestConfig
        )
        return provider.synthesizeWithMetadata(req, TtsCancellationSignal()).cacheIdentity
    }

    @Test
    fun r1_reauthAndRemoveDeleteFaultNeverLeakOldSecretToNewTargetAfterRestart() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)

        // Fault during slot retirement on explicit reauth must NOT fail commit or leak old secret.
        vault.failDelete = true
        val reauthed = install(repo1, changedTarget, allowReauth = true)
        assertNotEquals(s1.authInstanceId, reauthed.authInstanceId)
        assertFalse(reauthed.hasConfiguredSecrets)
        assertTrue(repo1.recentDiagnostics().isNotEmpty())

        val callsBefore = wire.calls.get()
        try {
            synth(repo1, pluginId)
            fail("Expected missing secret failure after reauth")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(callsBefore, wire.calls.get())

        // Restart while old orphan slot still existed -> GC clears orphan, new target still gets 0 calls.
        vault.failDelete = false
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        assertTrue(vault.listSlotRefs().isEmpty())
        try {
            synth(repo2, pluginId)
            fail("Expected missing secret failure after restart")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(callsBefore, wire.calls.get())

        // Re-fill secret on new target, then remove with delete fault and reinstall.
        repo2.putSecret(pluginId, keyName, markerB)
        vault.failDelete = true
        assertTrue(repo2.remove(pluginId))
        vault.failDelete = false

        val repo3 = FileTtsPluginRepository(dir, wire, vault)
        val reinstalled = install(repo3, changedTarget)
        assertFalse(reinstalled.hasConfiguredSecrets)
        assertTrue(vault.listSlotRefs().isEmpty())
        try {
            synth(repo3, pluginId)
            fail("Expected reinstalled plugin to start with empty secret slot")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(callsBefore, wire.calls.get())
    }

    @Test
    fun r1_managedModeRejectsExternalRequestEngineConfigAndHealthConfig() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo, v1)
        val pluginId = s1.pluginId
        repo.putSecret(pluginId, keyName, markerA)
        install(repo, changedTarget, allowReauth = true)

        val callsBefore = wire.calls.get()
        try {
            synth(repo, pluginId, requestConfig = mapOf(keyName to markerA))
            fail("Expected managed mode to reject non-empty request.engineConfig")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        assertEquals(callsBefore, wire.calls.get())
        assertFalse(wire.hasBearer(markerA))

        val health = repo.getProvider(pluginId)!!.checkHealth(mapOf(keyName to markerA), null, TtsCancellationSignal())
        assertFalse(health.ok)
    }

    @Test
    fun r1_inFlightRequestPinsSecretVersionAndNeverMixesNewSecretWithOldConfigRevision() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo, v1)
        val pluginId = s1.pluginId
        repo.putSecret(pluginId, keyName, markerA)

        vault.blockNextRead.set(true)
        val queued = CompletableFuture.supplyAsync { synth(repo, pluginId, requestId = "inflight-secret") }
        assertTrue(vault.readEntered.await(4, TimeUnit.SECONDS))
        val updated = repo.putSecret(pluginId, keyName, markerB)
        // Old slot must still be retained while in-flight reader pins it!
        assertTrue("Old slot must be retained until pinned reader exits", vault.listSlotRefs().size == 2)
        vault.readRelease.countDown()

        val returnedIdentity = queued.get(5, TimeUnit.SECONDS)
        assertTrue("Pinned request must send old secret", wire.hasBearer(markerA))
        assertFalse("Pinned request must not send new secret", wire.hasBearer(markerB))
        assertTrue(returnedIdentity.configRevision < updated.configRevision)
        // After pinned reader exits, deferred retirement deletes old slot leaving only current slot.
        assertEquals(1, vault.listSlotRefs().size)
    }

    @Test
    fun r2_manualDisableSurvivesTruncationAndReauthPreservesManualDisable() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)
        repo1.disable(pluginId, "manual")

        // Truncate primary index.json -> ledger + mirror preserve exact DISABLED status.
        File(dir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{", Charsets.UTF_8)
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        val state = repo2.getPluginState(pluginId)!!
        assertEquals(FileTtsPluginRecordStatus.DISABLED, state.status)
        try {
            synth(repo2, pluginId)
        } catch (_: Exception) {
            // Expected while disabled
        }
        assertEquals(0, wire.calls.get())

        // Explicit reauth on a manually DISABLED plugin must preserve DISABLED status.
        val reauthed = install(repo2, changedTarget, allowReauth = true)
        assertEquals(FileTtsPluginRecordStatus.DISABLED, reauthed.status)
        assertEquals("manual", reauthed.disabledReason)
    }

    @Test
    fun r2_removeRevokeAndLedgerCorruptionFailClosedWithoutResurrectingOldState() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)
        repo1.clearSecrets(pluginId)

        // Truncate primary after secret revocation -> restarted state has NO secret and 0 calls.
        File(dir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{", Charsets.UTF_8)
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        assertFalse(repo2.getPluginState(pluginId)!!.hasConfiguredSecrets)
        assertTrue(vault.listSlotRefs().isEmpty())

        // Remove plugin + truncate primary -> plugin remains removed.
        assertTrue(repo2.remove(pluginId))
        File(dir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{", Charsets.UTF_8)
        val repo3 = FileTtsPluginRepository(dir, wire, vault)
        assertNull(repo3.getPluginState(pluginId))

        // Ledger corrupted + mirror diverged from primary -> fail-closed CORRUPTED_DISABLED.
        val isoDir = Files.createTempDirectory("tts-file-g3a-r1-iso-").toFile()
        try {
            val iRepo1 = FileTtsPluginRepository(isoDir, Wire(), FaultySlotVault())
            val is1 = install(iRepo1, v1)
            install(iRepo1, v2, allowReauth = false)
            File(isoDir, FileTtsPluginStore.COMMIT_LEDGER_FILE_NAME).writeText("{bad", Charsets.UTF_8)
            File(isoDir, FileTtsPluginStore.INDEX_MIRROR_FILE_NAME).writeText("{bad", Charsets.UTF_8)
            val iRepo2 = FileTtsPluginRepository(isoDir, Wire(), FaultySlotVault())
            assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, iRepo2.getPluginState(is1.pluginId)!!.status)
            assertNull(iRepo2.getProvider(is1.pluginId))
        } finally {
            isoDir.deleteRecursively()
        }

        // Both primary and mirror corrupted while ledger valid -> fail-closed isolation preserving high-water marks.
        val ledDir = Files.createTempDirectory("tts-file-g3a-r1-led-").toFile()
        try {
            val lRepo1 = FileTtsPluginRepository(ledDir, Wire(), FaultySlotVault())
            val ls1 = install(lRepo1, v1)
            File(ledDir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{bad", Charsets.UTF_8)
            File(ledDir, FileTtsPluginStore.INDEX_MIRROR_FILE_NAME).writeText("{bad", Charsets.UTF_8)
            val lRepo2 = FileTtsPluginRepository(ledDir, Wire(), FaultySlotVault())
            val isolated = lRepo2.getPluginState(ls1.pluginId)!!
            assertEquals(FileTtsPluginRecordStatus.CORRUPTED_DISABLED, isolated.status)
            assertNull(lRepo2.getProvider(ls1.pluginId))
            assertFalse(isolated.hasConfiguredSecrets)
        } finally {
            ledDir.deleteRecursively()
        }
    }

    @Test
    fun r2_generationAndConfigRevisionNeverRepeatAfterPrimaryIndexTruncation() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)

        val firstV2 = install(repo1, v2, allowReauth = false).cacheIdentity
        File(dir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{", Charsets.UTF_8)
        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        val restored = repo2.currentCacheIdentity(pluginId)!!
        assertEquals(firstV2, restored)

        val cfgDir = Files.createTempDirectory("tts-file-g3a-r1-cfg-").toFile()
        try {
            val cRepo1 = FileTtsPluginRepository(cfgDir, Wire(), FaultySlotVault())
            val cs1 = install(cRepo1, v1)
            cRepo1.putSecret(cs1.pluginId, keyName, markerA)
            val cfgA = cRepo1.updateNonSecretConfig(cs1.pluginId, mapOf("profile" to "sample-A"))
            File(cfgDir, FileTtsPluginStore.INDEX_FILE_NAME).writeText("{", Charsets.UTF_8)
            val cRepo2 = FileTtsPluginRepository(cfgDir, Wire(), FaultySlotVault())
            val cfgB = cRepo2.updateNonSecretConfig(cs1.pluginId, mapOf("profile" to "sample-B"))
            assertNotEquals(cfgA.cacheIdentity, cfgB.cacheIdentity)
            assertTrue(cfgB.configRevision > cfgA.configRevision)
        } finally {
            cfgDir.deleteRecursively()
        }
    }

    @Test
    fun r3_managedModeRejectsOnConfigChangedBypassEvenEmptyMap() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo, v1)
        val pluginId = s1.pluginId
        repo.putSecret(pluginId, keyName, markerA)

        val before = synth(repo, pluginId, requestId = "cfg-before")
        try {
            repo.getProvider(pluginId)!!.onConfigChanged(mapOf("profile" to "bypass-change"))
            fail("Expected managed mode to reject onConfigChanged")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        try {
            repo.getProvider(pluginId)!!.onConfigChanged(emptyMap())
            fail("Expected managed mode to reject empty onConfigChanged")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        val after = synth(repo, pluginId, requestId = "cfg-after")
        assertFalse(String(wire.seen!!.body ?: ByteArray(0), Charsets.UTF_8).contains("bypass-change"))
        assertEquals(before, after)
    }

    @Test
    fun r3_staleFirstInstallAndDisableTokensRejectedWithoutFalseCrossPluginInvalidation() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo = FileTtsPluginRepository(dir, wire, vault)

        val staleFirstInstall = preflight(repo, changedTarget)
        val installedA = install(repo, v1)
        assertTrue(repo.remove(installedA.pluginId))

        try {
            repo.applyImport(staleFirstInstall.createConfirmation(false))
            fail("Expected stale first-install token to be rejected after install + remove")
        } catch (_: FileTtsPluginException) {
            // Expected
        }

        // Re-install A, create preflight against ACTIVE A, disable A -> stale token rejected.
        val aActive = install(repo, v1)
        val staleBeforeDisable = preflight(repo, v2)
        // Mutating unrelated Plugin B must NOT invalidate Plugin A's pending token!
        val pB = preflight(repo, v1.replace("example.http.tts", "plugin.b"))
        val pAOther = preflight(repo, v2)
        repo.applyImport(pB.createConfirmation(false))
        val appliedA = repo.applyImport(pAOther.createConfirmation(false))
        assertEquals(FileTtsPluginRecordStatus.ACTIVE, appliedA.status)

        repo.disable(aActive.pluginId, "manual")
        try {
            repo.applyImport(staleBeforeDisable.createConfirmation(false))
            fail("Expected stale token captured before update/disable to be rejected")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
    }

    @Test
    fun r3_rollbackAndCorruptionRecoveryRetireRemovedConfigKeysAcrossRestart() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val repo1 = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(repo1, v1)
        val pluginId = s1.pluginId
        repo1.putSecret(pluginId, keyName, markerA)

        val extra = v1.replace(
            "\"configFields\": [",
            "\"configFields\": [{\"key\":\"auditExtra\",\"label\":\"Extra\",\"type\":\"TEXT\"},"
        )
        val added = install(repo1, extra, allowReauth = false)
        repo1.updateNonSecretConfig(pluginId, mapOf("auditExtra" to "first"))
        val rolledBack = repo1.rollback(pluginId, added.generation)
        assertTrue(rolledBack.retiredConfigKeys.contains("auditExtra"))

        val repo2 = FileTtsPluginRepository(dir, wire, vault)
        val changedType = extra.replace("\"type\":\"TEXT\"", "\"type\":\"MULTILINE\"")
        val report = preflight(repo2, changedType)
        assertEquals(FileTtsPreflightKind.REAUTH_REQUIRED, report.kind)
        assertTrue(report.reauthReasons.contains(FileTtsReauthReason.RETIRED_CONFIG_KEY_REINTRODUCED))

        // Corruption auto-recovery from V2(extra) to V1(no extra) must also retire auditExtra!
        val recDir = Files.createTempDirectory("tts-file-g3a-r1-rec-").toFile()
        try {
            val rRepo1 = FileTtsPluginRepository(recDir, Wire(), FaultySlotVault())
            install(rRepo1, v1)
            val rAdded = install(rRepo1, extra, allowReauth = false)
            val blobDir = File(recDir, "blobs").listFiles()!!.first { it.isDirectory }
            File(blobDir, "${rAdded.packageSha256}.json").writeText("CORRUPT", Charsets.UTF_8)
            val rRepo2 = FileTtsPluginRepository(recDir, Wire(), FaultySlotVault())
            assertTrue(rRepo2.getPluginState(rAdded.pluginId)!!.retiredConfigKeys.contains("auditExtra"))
        } finally {
            recDir.deleteRecursively()
        }
    }

    @Test
    fun r4_postCommitCleanupFailureDoesNotFailApplyRollbackOrRemoveAndRetriesCleanly() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val baseRepo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(baseRepo, v1)
        val pluginId = s1.pluginId
        baseRepo.putSecret(pluginId, keyName, markerA)

        val failCleanup = AtomicBoolean(true)
        val storage = DelegatingStoragePort()
        storage.onDeleteIfExists = { file ->
            if (failCleanup.get() && (file.name.endsWith(".pkg") || file.name.endsWith(".json"))) {
                throw IllegalStateException("synthetic cleanup failure")
            }
        }
        storage.onDeleteDir = { d ->
            if (failCleanup.get() && d.parentFile?.name == "blobs") {
                throw IllegalStateException("synthetic blob dir cleanup failure")
            }
        }
        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        val p2 = preflight(repo, v2)
        val s2 = repo.applyImport(p2.createConfirmation(false))
        assertEquals(p2.contentSha256, s2.contentSha256)
        assertTrue(repo.recentDiagnostics().isNotEmpty())

        val rolled = repo.rollback(pluginId, s2.generation)
        assertEquals(s1.contentSha256, rolled.contentSha256)

        assertTrue(repo.remove(pluginId))
        failCleanup.set(false)
        repo.retryPendingCleanup()
        assertFalse(File(dir, "staging").listFiles().orEmpty().any { it.name.endsWith(".pkg") })
    }

    @Test
    fun r4_primarySyncDelayedAfterLedgerCommitKeepsEpochConsistent() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val baseRepo = FileTtsPluginRepository(dir, wire, vault)
        val s1 = install(baseRepo, v1)
        val pluginId = s1.pluginId

        val storage = DelegatingStoragePort()
        storage.onWriteAtomic = { target, _, _ ->
            if (target.name == FileTtsPluginStore.INDEX_FILE_NAME) {
                throw IllegalStateException("simulated primary sync failure after ledger commit")
            }
        }
        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)
        val p2 = preflight(repo, v2)
        val s2 = repo.applyImport(p2.createConfirmation(false))
        assertEquals(p2.contentSha256, s2.contentSha256)
        assertTrue(repo.recentDiagnostics().any { it.contains("主索引") })

        // Restart repairs primary index.json to committed V2 epoch without losing V2.
        val restarted = FileTtsPluginRepository(dir, wire, vault)
        assertEquals(s2.generation, restarted.getPluginState(pluginId)!!.generation)
        assertEquals(s2.contentSha256, restarted.getPluginState(pluginId)!!.contentSha256)
    }

    @Test
    fun r4_quotaEnforcedOnNonSecretConfigAndConcurrentWritesNeverOversubscribe() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val limit = 8_192L
        val repo = FileTtsPluginRepository(
            dir,
            wire,
            vault,
            limits = FileTtsManagedPluginLimits(
                maxPlugins = 4,
                maxTotalPersistedBytes = limit,
                maxStagingEntries = 4,
                maxStagingBytes = 8_192L
            )
        )
        val s1 = install(repo, v1)
        repo.putSecret(s1.pluginId, keyName, markerA)
        try {
            repo.updateNonSecretConfig(s1.pluginId, mapOf("profile" to "p".repeat(6_000)))
            fail("Expected updateNonSecretConfig exceeding total quota to be rejected")
        } catch (_: FileTtsPluginException) {
            // Expected
        }
        val actualBytes = Files.walk(dir.toPath()).use { stream ->
            stream.filter(Files::isRegularFile).mapToLong { it.toFile().length() }.sum()
        }
        assertTrue("Total persisted bytes ($actualBytes) must stay <= $limit", actualBytes <= limit)

        // Two concurrent writes that fit individually but exceed quota together -> at most one succeeds.
        val concDir = Files.createTempDirectory("tts-file-g3a-r1-qconc-").toFile()
        try {
            val cLimit = 16_384L
            val cRepo = FileTtsPluginRepository(
                concDir,
                Wire(),
                FaultySlotVault(),
                limits = FileTtsManagedPluginLimits(
                    maxPlugins = 4,
                    maxTotalPersistedBytes = cLimit,
                    maxStagingEntries = 4,
                    maxStagingBytes = cLimit
                )
            )
            val a = install(cRepo, v1).pluginId
            val b = install(cRepo, v1.replace("example.http.tts", "plugin.b")).pluginId
            val baseDisk = Files.walk(concDir.toPath()).use { s -> s.filter(Files::isRegularFile).mapToLong { it.toFile().length() }.sum() }
            // Each write grows index + mirror by ~2 * len plus temp peak; pick len fitting once but not twice.
            val headroom = (cLimit - baseDisk).coerceAtLeast(1_000L)
            val singlePayloadLen = (headroom / 4L).toInt().coerceAtLeast(100)
            val barrier = CountDownLatch(2)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val f1 = pool.submit<Boolean> {
                    barrier.countDown(); barrier.await(3, TimeUnit.SECONDS)
                    runCatching { cRepo.updateNonSecretConfig(a, mapOf("profile" to "x".repeat(singlePayloadLen))) }.isSuccess
                }
                val f2 = pool.submit<Boolean> {
                    barrier.countDown(); barrier.await(3, TimeUnit.SECONDS)
                    runCatching { cRepo.updateNonSecretConfig(b, mapOf("profile" to "y".repeat(singlePayloadLen))) }.isSuccess
                }
                val okCount = listOf(f1.get(5, TimeUnit.SECONDS), f2.get(5, TimeUnit.SECONDS)).count { it }
                assertTrue("Expected at most 1 oversized concurrent config update to succeed, got $okCount", okCount <= 1)
                val disk = Files.walk(concDir.toPath()).use { s -> s.filter(Files::isRegularFile).mapToLong { it.toFile().length() }.sum() }
                assertTrue("Disk usage ($disk) must stay <= $cLimit", disk <= cLimit)
            } finally {
                pool.shutdownNow()
            }
        } finally {
            concDir.deleteRecursively()
        }
    }

    @Test
    fun r4_lockFreeReadsDuringCommitBarrierAndConcurrentCommitsLoseZeroUpdates() = withTempDir { dir ->
        val wire = Wire()
        val vault = FaultySlotVault()
        val initRepo = FileTtsPluginRepository(dir, wire, vault)
        val a = install(initRepo, v1).pluginId
        val b = install(initRepo, v1.replace("example.http.tts", "plugin.b")).pluginId
        initRepo.putSecret(b, keyName, markerB)

        val inCommit = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val storage = DelegatingStoragePort()
        storage.onCommitIndexAtomic = {
            inCommit.countDown()
            if (!releaseCommit.await(6, TimeUnit.SECONDS)) {
                throw AssertionError("commit barrier timed out")
            }
        }
        val repo = FileTtsPluginRepository(dir, wire, vault, storage = storage)

        val writerTask = FutureTask { repo.disable(a, "off") }
        val writerThread = Thread(writerTask, "g3a-r1-writer")
        writerThread.start()
        assertTrue(inCommit.await(2, TimeUnit.SECONDS))

        val readerTask = FutureTask {
            val provB = repo.getProvider(b)!!
            val stateA = repo.getPluginState(a)!!
            val idB = synth(repo, b, requestId = "read-while-commit")
            Triple(provB, stateA.status, idB)
        }
        val readerThread = Thread(readerTask, "g3a-r1-reader")
        readerThread.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            var blockedByWriter = false
            @Suppress("DEPRECATION") val readerTid = readerThread.id
            @Suppress("DEPRECATION") val writerTid = writerThread.id
            while (!readerTask.isDone && System.nanoTime() < deadline) {
                val ownerId = findLockOwnerIdIfBlocked(readerTid)
                if (ownerId == writerTid) {
                    blockedByWriter = true
                    break
                }
                Thread.sleep(5)
            }
            assertFalse("getProvider(B) must not block on writer holding commitLock", blockedByWriter)
            assertTrue("getProvider(B) and synthesis must complete before commit barrier releases", readerTask.isDone)
            val (provB, statusAWhileCommitting, _) = readerTask.get(1, TimeUnit.SECONDS)
            assertNotNull(provB)
            assertEquals("Before commit finishes, reader must still observe old ACTIVE state", FileTtsPluginRecordStatus.ACTIVE, statusAWhileCommitting)
        } finally {
            releaseCommit.countDown()
        }
        writerTask.get(2, TimeUnit.SECONDS)
        assertEquals(FileTtsPluginRecordStatus.DISABLED, repo.getPluginState(a)!!.status)

        // Concurrent commits across A and B lose zero updates.
        storage.onCommitIndexAtomic = null
        repo.enable(a)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit<FileTtsPluginRecordState> { repo.updateNonSecretConfig(a, mapOf("profile" to "final-a")) }
            val f2 = pool.submit<FileTtsPluginRecordState> { repo.updateNonSecretConfig(b, mapOf("profile" to "final-b")) }
            val sA = f1.get(5, TimeUnit.SECONDS)
            val sB = f2.get(5, TimeUnit.SECONDS)
            assertNotEquals(sA.configRevision, sB.configRevision)
            val restarted = FileTtsPluginRepository(dir, wire, vault)
            assertEquals(sA.configRevision, restarted.getPluginState(a)!!.configRevision)
            assertEquals(sB.configRevision, restarted.getPluginState(b)!!.configRevision)
        } finally {
            pool.shutdownNow()
        }
    }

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
}
