package io.legado.app.help.readaloud.plugin

import io.legado.app.help.readaloud.plugin.file.FilePluginHttpRequest
import io.legado.app.help.readaloud.plugin.file.FilePluginHttpResponse
import io.legado.app.help.readaloud.plugin.file.FilePluginHttpTransport
import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryListing
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretKeyProvider
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginCancelledException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class FileTtsHostRegistryTest {
    private val code = "file:imported:example.http.tts/standard"
    private val manifestA = requireNotNull(javaClass.classLoader?.getResourceAsStream("tts-file/example-post-v1.json"))
        .use { it.readBytes().decodeToString() }
    private val manifestB = manifestA.replace("示例 HTTP 语音", "更新 B 音源").replace("旁白 A", "旁白 B")

    @Test fun reservedNamespaceNeverFallsThroughAliases() {
        for (raw in listOf(code, code.uppercase(), " file:malformed", "file:dev:example.http.tts/standard")) {
            assertTrue(FileTtsHostIdentity.reserved(raw))
        }
        assertNotNull(FileTtsHostIdentity.imported(code))
        assertNull(FileTtsHostIdentity.imported(code.uppercase()))
        assertNull(FileTtsHostIdentity.imported(" $code"))
        assertNull(FileTtsHostIdentity.imported("file:dev:example.http.tts/standard"))
        assertFalse(FileTtsHostIdentity.reserved("cloud_speech"))
        assertTrue(FileTtsHostIdentity.exactSpeaker(code, "$code#Narrator_A"))
        assertFalse(FileTtsHostIdentity.exactSpeaker(code, "Narrator_A"))
        assertFalse(FileTtsHostIdentity.exactSpeaker(code, "file:imported:other.tts/main#Narrator_A"))
    }

    @Test fun initializationSnapshotDistinguishesUnopenedFromRecoveredEmptyWithoutSideEffects() = runBlocking {
        Fixture().use { f ->
            val unopened = FileTtsHostRegistry.InitializationSnapshot(false, 0)
            assertEquals(unopened, f.registry.initializationSnapshot())
            assertEquals(unopened, f.registry.initializationSnapshot())
            assertEquals(0, f.gatewayOpens.get())
            assertEquals(0, f.catalogNotifications.get())

            f.registry.ensureReady()
            val readyEmpty = FileTtsHostRegistry.InitializationSnapshot(true, 0)
            assertEquals(readyEmpty, f.registry.initializationSnapshot())
            assertEquals(readyEmpty, f.registry.initializationSnapshot())
            assertEquals(1, f.gatewayOpens.get())
            assertEquals(1, f.catalogNotifications.get())

            f.importA()
            val readyOne = FileTtsHostRegistry.InitializationSnapshot(true, 1)
            assertEquals(readyOne, f.registry.initializationSnapshot())
            assertEquals(readyOne, f.registry.initializationSnapshot())
            assertEquals(1, f.gatewayOpens.get())
            assertEquals(2, f.catalogNotifications.get())
            assertEquals(1, f.docs.opens.get())
            assertEquals(0, f.transport.calls.get())
        }
    }

    @Test fun readinessManagedConfigAndRealUpdateRollbackIdentity() = runBlocking {
        Fixture().use { f ->
            f.importA()
            assertNull(f.registry.cacheIdentity(code))
            assertTrue(f.registry.warning(code)!!.contains("配置"))
            assertEquals(setOf("profile"), f.registry.managementList { true }.single().second)
            val missing = f.registry.listPluginStates().single()
            f.registry.mutate({true}, missing, FileTtsHostRegistry.Mutation.REPLACE_SECRETS, mapOf("apiKey" to "fixture-key-not-real"))
            val a = f.registry.cacheIdentity(code)!!
            val epochA = f.registry.publicationEpoch(code)!!
            assertTrue(f.registry.containsSpeaker(code, "$code#narrator_a"))
            assertFalse(f.registry.containsSpeaker(code, "$code#NARRATOR_A"))
            assertFalse(f.registry.containsSpeaker(code, "narrator_a"))
            assertTrue(f.registry.isCurrent(code, a, epochA))
            f.docs.bytes = manifestB
            val b = f.registry.beginManualImport(f.owner, {true}, f.uri)
            f.registry.confirmManualImport(f.owner, {true}, b.token, false)
            assertFalse(f.registry.isCurrent(code, a, epochA))
            assertNull(f.registry.publishIfCurrent(code, a, epochA) { fail("stale A published"); true })
            val bIdentity = f.registry.cacheIdentity(code)!!
            assertNotEquals(a, bIdentity)
            f.docs.bytes = "{broken"
            assertTrue(runCatching { f.registry.beginManualImport(f.owner, {true}, f.uri) }.isFailure)
            assertEquals(bIdentity, f.registry.cacheIdentity(code))
            val current = f.registry.listPluginStates().single()
            f.registry.mutate({true}, current, FileTtsHostRegistry.Mutation.ROLLBACK)
            val rolledBack = f.registry.cacheIdentity(code)!!
            assertEquals(a.contentSha256, rolledBack.contentSha256)
            assertNotEquals(a.generation, rolledBack.generation)
            assertNotEquals(bIdentity, rolledBack)
            assertEquals(0, f.transport.calls.get())
        }
    }

    @Test fun ownerCancellationIsExactAndRevokedOwnerCannotCommit() = runBlocking {
        Fixture().use { f ->
            val live = AtomicBoolean(true)
            val a = f.registry.beginManualImport(f.owner, live::get, f.uri)
            assertFalse(f.registry.cancelManualImport(Any(), a.token))
            live.set(false)
            assertTrue(runCatching { f.registry.confirmManualImport(f.owner, live::get, a.token, false) }.isFailure)
            assertTrue(f.registry.listPluginStates().isEmpty())
            assertFalse(f.registry.cancelManualImport(f.owner, a.token))
            val replacement = Any()
            val b = f.registry.beginManualImport(replacement, {true}, f.uri)
            assertTrue(f.registry.cancelManualImport(replacement, b.token))
            assertFalse(f.registry.cancelManualImport(replacement, b.token))
            assertEquals(0, f.transport.calls.get())
            assertEquals(0, f.mutationNotifications.get())
        }
    }

    @Test fun disableEnableAbaRejectsOldReceiptAndOldUiRecord() = runBlocking {
        Fixture().use { f ->
            f.importA()
            f.registry.mutate({true}, f.registry.listPluginStates().single(), FileTtsHostRegistry.Mutation.REPLACE_SECRETS, mapOf("apiKey" to "fixture-key"))
            val oldRecord = f.registry.listPluginStates().single()
            val oldEntry = f.registry.entry(code)!!
            val signal = TtsCancellationSignal()
            val admitted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val attempt = async(Dispatchers.IO) {
                runCatching {
                    f.registry.withAttempt(oldEntry, signal) {
                        admitted.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        "late"
                    }
                }
            }
            assertTrue(admitted.await(10, TimeUnit.SECONDS))
            try {
                f.registry.mutate({true}, oldRecord, FileTtsHostRegistry.Mutation.DISABLE)
                assertTrue(signal.isCancelled)
                assertNull(f.registry.cacheIdentity(code))
                f.registry.mutate({true}, f.registry.listPluginStates().single(), FileTtsHostRegistry.Mutation.ENABLE)
                assertEquals(oldEntry.record.cacheIdentity, f.registry.cacheIdentity(code))
                assertNotEquals(oldEntry.epoch, f.registry.publicationEpoch(code))
                assertFalse(f.registry.isCurrent(code, oldEntry.record.cacheIdentity, oldEntry.epoch))
                assertNull(f.registry.publishIfCurrent(code, oldEntry.record.cacheIdentity, oldEntry.epoch) { true })
                assertTrue(runCatching {
                    f.registry.mutate({true}, oldRecord, FileTtsHostRegistry.Mutation.DELETE)
                }.isFailure)
                assertEquals(1, f.registry.listPluginStates().size)
            } finally {
                release.countDown()
            }
            assertTrue(attempt.await().exceptionOrNull() is TtsPluginCancelledException)
            assertEquals(0, f.transport.calls.get())
        }
    }

    @Test fun revokedPendingImportCannotSupersedeNewOwnerOrReadTwice() = runBlocking {
        Fixture().use { f ->
            val live = AtomicBoolean(true)
            val old = f.registry.beginManualImport(f.owner, live::get, f.uri)
            assertEquals(1, f.docs.opens.get())
            live.set(false)
            val nextOwner = Any()
            val fresh = f.registry.beginManualImport(nextOwner, {true}, f.uri)
            assertFalse(f.registry.cancelManualImport(f.owner, old.token))
            f.registry.confirmManualImport(nextOwner, {true}, fresh.token, false)
            assertEquals(2, f.docs.opens.get())
            assertEquals(1, f.registry.listPluginStates().size)
            assertFalse(f.registry.cancelManualImport(nextOwner, fresh.token))
        }
    }

    @Test fun stalePreflightAfterConfigMutationDoesNotCancelCurrentIdentity() = runBlocking {
        Fixture().use { f ->
            f.importA()
            f.registry.mutate({true}, f.registry.listPluginStates().single(), FileTtsHostRegistry.Mutation.REPLACE_SECRETS, mapOf("apiKey" to "fixture-key"))
            f.docs.bytes = manifestB
            val oldPreview = f.registry.beginManualImport(f.owner, {true}, f.uri)
            val currentRow = f.registry.listPluginStates().single()
            f.registry.mutate({true}, currentRow, FileTtsHostRegistry.Mutation.REPLACE_CONFIG, mapOf("profile" to "fixture-profile"))
            val current = f.registry.cacheIdentity(code)!!
            val epoch = f.registry.publicationEpoch(code)!!
            val notifications = f.mutationNotifications.get()
            assertTrue(runCatching { f.registry.confirmManualImport(f.owner, {true}, oldPreview.token, false) }.isFailure)
            assertTrue(f.registry.isCurrent(code, current, epoch))
            assertEquals(notifications, f.mutationNotifications.get())
            assertEquals(0, f.transport.calls.get())
        }
    }

    private inner class Fixture : AutoCloseable {
        val root = Files.createTempDirectory("host-file-tts-test").toFile()
        val docs = Documents(manifestA)
        val transport = NeverSend()
        val owner = Any()
        val uri = FileTtsDocumentRef("content://fixture/plugin.json")
        val gatewayOpens = AtomicInteger()
        val catalogNotifications = AtomicInteger()
        val mutationNotifications = AtomicInteger()
        private val keyProvider = object : FileTtsSecretKeyProvider {
            private var stored = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
            override fun getKey(createIfMissing: Boolean): SecretKey = stored
            override fun recreateKeyAfterInvalidation(): SecretKey =
                KeyGenerator.getInstance("AES").apply { init(128) }.generateKey().also { stored = it }
        }
        private val gateway = FileTtsManualHostGateway.openForTest(root, transport, keyProvider, docs)
        val registry = FileTtsHostRegistry({
            gatewayOpens.incrementAndGet()
            gateway
        }) {
            catalogNotifications.incrementAndGet()
            if (it) mutationNotifications.incrementAndGet()
        }
        suspend fun importA() {
            val session = registry.beginManualImport(owner, {true}, uri)
            registry.confirmManualImport(owner, {true}, session.token, false)
        }
        override fun close() { gateway.close(); root.deleteRecursively() }
    }

    private class Documents(var bytes: String) : FileTtsDocumentAccess {
        val opens = AtomicInteger()
        override fun openDocumentForImport(ref: FileTtsDocumentRef): FileTtsOpenedDocument {
            opens.incrementAndGet()
            val data = bytes.encodeToByteArray()
            return FileTtsOpenedDocument("fixture.json", data.size.toLong(), ByteArrayInputStream(data))
        }
        override fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean = error("DEV not allowed")
        override fun acquireDirectoryPermission(treeRef: FileTtsTreeRef, persistableRequested: Boolean): FileTtsDirectoryPermissionGrant = error("DEV not allowed")
        override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef): Unit = error("DEV not allowed")
        override fun listDirectChildren(treeRef: FileTtsTreeRef, maxChildren: Int): FileTtsDirectoryListing = error("DEV not allowed")
        override fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String): FileTtsOpenedDocument = error("DEV not allowed")
    }
    private class NeverSend : FilePluginHttpTransport {
        val calls = AtomicInteger()
        override val enforcesNoRedirects = true
        override val enforcesStreamingResponseLimit = true
        override val enforcesSingleAttempt = true
        override val enforcesStrictHttps = true
        override fun execute(request: FilePluginHttpRequest, maxResponseBytes: Int, cancellation: TtsCancellationSignal): FilePluginHttpResponse {
            calls.incrementAndGet()
            error("No transport on host admission / lifecycle tests")
        }
    }
}
