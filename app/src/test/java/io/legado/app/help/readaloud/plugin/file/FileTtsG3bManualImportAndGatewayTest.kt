package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevBindingPauseReason
import io.legado.app.help.readaloud.plugin.file.android.DevBindingsSnapshot
import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.DevPluginBinding
import io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterErrorCode
import io.legado.app.help.readaloud.plugin.file.android.FileTtsAdapterException
import io.legado.app.help.readaloud.plugin.file.android.FileTtsCancellable
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsClock
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevBindingStore
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevChangeSignal
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDevChangeSignalFactory
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryListing
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsOpenedDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsReadCancellation
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretHealthStatus
import io.legado.app.help.readaloud.plugin.file.android.FileTtsSecretKeyProvider
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTaskScheduler
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import io.legado.tts.plugin.api.TtsAudioData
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
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal class G3bTestKeyProvider(
    initialKey: SecretKey? = null
) : FileTtsSecretKeyProvider {
    @Volatile var currentKey: SecretKey? = initialKey
    @Volatile var throwUnavailable: Boolean = false
    @Volatile var throwInvalidated: Boolean = false
    val getKeyCalls = AtomicInteger(0)
    val createRequests = AtomicInteger(0)

    override fun getKey(createIfMissing: Boolean): SecretKey {
        getKeyCalls.incrementAndGet()
        if (createIfMissing) createRequests.incrementAndGet()
        if (throwUnavailable) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE, "test key unavailable", retryable = true)
        }
        if (throwInvalidated) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED, "test key invalidated")
        }
        val existing = currentKey
        if (existing != null) return existing
        if (!createIfMissing) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE, "key missing on read")
        }
        return generateAes256().also { currentKey = it }
    }

    override fun recreateKeyAfterInvalidation(): SecretKey {
        throwInvalidated = false
        throwUnavailable = false
        return generateAes256().also { currentKey = it }
    }

    companion object {
        fun generateAes256(): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

internal class G3bFakeClock(initialMs: Long = 1_700_000_000_000L) : FileTtsClock {
    val timeMs = AtomicLong(initialMs)
    override fun nowMs(): Long = timeMs.get()
    fun advanceBy(deltaMs: Long) {
        timeMs.addAndGet(deltaMs)
    }
}

internal class G3bManualScheduler : FileTtsTaskScheduler {
    data class Entry(
        val task: Runnable,
        val delayMs: Long,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val executed: AtomicBoolean = AtomicBoolean(false)
    )

    val scheduled = CopyOnWriteArrayList<Entry>()
    val submitted = CopyOnWriteArrayList<Entry>()
    val shutdownCalled = AtomicBoolean(false)

    override fun schedule(delayMs: Long, task: Runnable): FileTtsCancellable {
        val entry = Entry(task, delayMs)
        scheduled.add(entry)
        return object : FileTtsCancellable {
            override fun cancel() {
                entry.cancelled.set(true)
            }
        }
    }

    override fun submit(task: Runnable): FileTtsCancellable {
        val entry = Entry(task, 0L)
        submitted.add(entry)
        return object : FileTtsCancellable {
            override fun cancel() {
                entry.cancelled.set(true)
            }
        }
    }

    fun runPendingSubmitted() {
        for (e in submitted.toList()) {
            if (!e.cancelled.get() && e.executed.compareAndSet(false, true)) {
                e.task.run()
            }
        }
    }

    fun runPendingScheduled() {
        for (e in scheduled.toList()) {
            if (!e.cancelled.get() && e.executed.compareAndSet(false, true)) {
                e.task.run()
            }
        }
    }

    fun runDueOnce() {
        runPendingSubmitted()
        runPendingScheduled()
    }

    override fun shutdown() {
        shutdownCalled.set(true)
        scheduled.forEach { it.cancelled.set(true) }
        submitted.forEach { it.cancelled.set(true) }
    }
}

internal class G3bRecordingTransport(
    private val responder: (FilePluginHttpRequest, Int) -> FilePluginHttpResponse
) : FilePluginHttpTransport {
    override val enforcesNoRedirects: Boolean = true
    override val enforcesStreamingResponseLimit: Boolean = true
    override val enforcesSingleAttempt: Boolean = true
    override val enforcesStrictHttps: Boolean = true

    val requests = CopyOnWriteArrayList<FilePluginHttpRequest>()
    val callCount = AtomicInteger(0)

    override fun execute(
        request: FilePluginHttpRequest,
        maxResponseBytes: Int,
        cancellation: TtsCancellationSignal
    ): FilePluginHttpResponse {
        cancellation.throwIfCancelled()
        val idx = callCount.incrementAndGet()
        requests.add(request)
        return responder(request, idx)
    }

    companion object {
        fun wavResponse(tag: String): FilePluginHttpResponse {
            val wav = buildTaggedWav(tag)
            return FilePluginHttpResponse(
                code = 200,
                headers = mapOf("Content-Type" to listOf("audio/wav")),
                body = wav,
                contentType = "audio/wav"
            )
        }

        fun buildTaggedWav(tag: String): ByteArray {
            val pcm = tag.toByteArray(Charsets.US_ASCII)
            val dataSize = pcm.size
            val totalSize = 36 + dataSize
            val out = ByteArray(44 + dataSize)
            "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
            writeLeInt(out, 4, totalSize)
            "WAVE".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
            "fmt ".toByteArray(Charsets.US_ASCII).copyInto(out, 12)
            writeLeInt(out, 16, 16)
            writeLeShort(out, 20, 1) // PCM
            writeLeShort(out, 22, 1) // mono
            writeLeInt(out, 24, 16_000)
            writeLeInt(out, 28, 32_000)
            writeLeShort(out, 32, 2)
            writeLeShort(out, 34, 16)
            "data".toByteArray(Charsets.US_ASCII).copyInto(out, 36)
            writeLeInt(out, 40, dataSize)
            pcm.copyInto(out, 44)
            return out
        }

        private fun writeLeInt(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        private fun writeLeShort(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }
    }
}

internal class G3bFakeDocumentAccess : FileTtsDocumentAccess {
    data class DocEntry(
        var displayName: String,
        var bytes: ByteArray,
        var reportedSizeBytes: Long? = null,
        var streamFactory: (() -> InputStream)? = null,
        var openError: Throwable? = null
    )

    val importDocs = ConcurrentHashMap<String, DocEntry>()
    val importOpenCounts = ConcurrentHashMap<String, AtomicInteger>()
    val importStreamClosed = ConcurrentHashMap<String, AtomicBoolean>()

    val treeChildren = ConcurrentHashMap<String, MutableList<Pair<FileTtsChildDocument, ByteArray>>>()
    val treeReadable = ConcurrentHashMap<String, Boolean>()
    val treePersistedByHost = ConcurrentHashMap<String, Boolean>()
    val treePersistedByUs = ConcurrentHashMap<String, Boolean>()
    val releasedPermissions = CopyOnWriteArrayList<String>()
    val openChildCounts = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile var childStreamInterceptor: ((String, String, ByteArray) -> InputStream)? = null
    @Volatile var listChildrenError: Throwable? = null

    fun putImportDoc(uri: String, name: String, bytes: ByteArray, reportedSize: Long? = null, factory: (() -> InputStream)? = null) {
        importDocs[uri] = DocEntry(name, bytes, reportedSize, factory)
    }

    fun putTreeChild(treeUri: String, doc: FileTtsChildDocument, bytes: ByteArray) {
        val list = treeChildren.computeIfAbsent(treeUri) { CopyOnWriteArrayList() }
        list.removeIf { it.first.documentId == doc.documentId }
        list.add(doc to bytes)
        treeReadable.putIfAbsent(treeUri, true)
    }

    fun replaceTreeChildBytes(treeUri: String, docId: String, bytes: ByteArray, lastModifiedMs: Long? = null, reportedSizeBytes: Long? = null) {
        val list = treeChildren[treeUri] ?: error("Unknown tree")
        val idx = list.indexOfFirst { it.first.documentId == docId }
        require(idx >= 0) { "Unknown docId $docId" }
        val old = list[idx].first
        list[idx] = old.copy(
            lastModifiedMs = lastModifiedMs ?: old.lastModifiedMs,
            reportedSizeBytes = reportedSizeBytes ?: old.reportedSizeBytes
        ) to bytes
    }

    fun removeTreeChild(treeUri: String, docId: String) {
        treeChildren[treeUri]?.removeIf { it.first.documentId == docId }
    }

    override fun openDocumentForImport(ref: FileTtsDocumentRef): FileTtsOpenedDocument {
        importOpenCounts.computeIfAbsent(ref.rawUri) { AtomicInteger(0) }.incrementAndGet()
        val entry = importDocs[ref.rawUri]
            ?: throw FileTtsAdapterException(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, "provider missing")
        entry.openError?.let { throw it }
        val closedFlag = AtomicBoolean(false)
        importStreamClosed[ref.rawUri] = closedFlag
        val inner = entry.streamFactory?.invoke() ?: ByteArrayInputStream(entry.bytes)
        val tracking = object : InputStream() {
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
            override fun close() {
                closedFlag.set(true)
                inner.close()
            }
        }
        return FileTtsOpenedDocument(entry.displayName, entry.reportedSizeBytes, tracking)
    }

    override fun acquireDirectoryPermission(
        treeRef: FileTtsTreeRef,
        persistableRequested: Boolean
    ): FileTtsDirectoryPermissionGrant {
        if (treeReadable[treeRef.rawTreeUri] == false) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.PERMISSION_DENIED, "tree unreadable")
        }
        val hostHeld = treePersistedByHost[treeRef.rawTreeUri] == true
        if (persistableRequested) {
            if (hostHeld) {
                return FileTtsDirectoryPermissionGrant(treeRef, DevPermissionMode.PERSISTABLE, ownsPersistableGrant = false)
            }
            val alreadyUs = treePersistedByUs[treeRef.rawTreeUri] == true
            treePersistedByUs[treeRef.rawTreeUri] = true
            return FileTtsDirectoryPermissionGrant(treeRef, DevPermissionMode.PERSISTABLE, ownsPersistableGrant = !alreadyUs)
        }
        return FileTtsDirectoryPermissionGrant(treeRef, DevPermissionMode.TEMPORARY, ownsPersistableGrant = false)
    }

    override fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean {
        if (treeReadable[treeRef.rawTreeUri] != true) return false
        if (expectedMode == DevPermissionMode.PERSISTABLE) {
            return treePersistedByHost[treeRef.rawTreeUri] == true || treePersistedByUs[treeRef.rawTreeUri] == true
        }
        return true
    }

    override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) {
        releasedPermissions.add(treeRef.rawTreeUri)
        treePersistedByUs[treeRef.rawTreeUri] = false
    }

    override fun listDirectChildren(treeRef: FileTtsTreeRef, maxChildren: Int): FileTtsDirectoryListing {
        listChildrenError?.let { throw it }
        if (treeReadable[treeRef.rawTreeUri] == false) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.PERMISSION_DENIED, "tree denied")
        }
        val list = treeChildren[treeRef.rawTreeUri].orEmpty()
        val truncated = list.size > maxChildren
        return FileTtsDirectoryListing(list.take(maxChildren).map { it.first }, truncated)
    }

    override fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String): FileTtsOpenedDocument {
        openChildCounts.computeIfAbsent(documentId) { AtomicInteger(0) }.incrementAndGet()
        if (treeReadable[treeRef.rawTreeUri] == false) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.PERMISSION_DENIED, "tree denied")
        }
        val pair = treeChildren[treeRef.rawTreeUri]?.firstOrNull { it.first.documentId == documentId }
            ?: throw FileTtsAdapterException(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE, "child missing")
        val interceptor = childStreamInterceptor
        val stream = if (interceptor != null) interceptor(treeRef.rawTreeUri, documentId, pair.second) else ByteArrayInputStream(pair.second)
        return FileTtsOpenedDocument(pair.first.displayName, pair.first.reportedSizeBytes, stream)
    }
}

internal class G3bFakeChangeSignalFactory : FileTtsDevChangeSignalFactory {
    val callbacks = ConcurrentHashMap<String, CopyOnWriteArrayList<() -> Unit>>()
    val activeObserverCount = AtomicInteger(0)
    val shutdownCalled = AtomicBoolean(false)

    override fun observeTree(treeRef: FileTtsTreeRef, onChanged: () -> Unit): FileTtsDevChangeSignal {
        val list = callbacks.computeIfAbsent(treeRef.rawTreeUri) { CopyOnWriteArrayList() }
        list.add(onChanged)
        activeObserverCount.incrementAndGet()
        val closed = AtomicBoolean(false)
        return object : FileTtsDevChangeSignal {
            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    list.remove(onChanged)
                    activeObserverCount.decrementAndGet()
                }
            }
        }
    }

    fun emitChange(treeUri: String) {
        callbacks[treeUri]?.forEach { it() }
    }

    override fun shutdown() {
        shutdownCalled.set(true)
        callbacks.clear()
        activeObserverCount.set(0)
    }
}

class FileTtsG3bManualImportAndGatewayTest {

    private fun newTempRoot(): File =
        Files.createTempDirectory("legado-g3b-manual-").toFile()

    private fun sampleJson(
        pluginId: String = "demo.g3b.manual",
        version: String = "1.0.0",
        marker: String = "v1",
        targetOrigin: String = "https://127.0.0.1:8443"
    ): String = """
        {
          "schemaVersion": "legado.tts/v1",
          "runtime": "http-template",
          "pluginId": "$pluginId",
          "name": "Demo Manual $marker",
          "version": "$version",
          "description": "G3B manual test $marker",
          "capabilities": ["http_synthesis"],
          "engine": {
            "id": "main",
            "displayName": "Manual Engine $marker",
            "mode": "online",
            "maxConcurrency": 2
          },
          "network": {
            "allowedTargets": ["$targetOrigin"]
          },
          "configFields": [
            { "key": "apiKey", "label": "API Key", "type": "SECRET", "required": true }
          ],
          "speakers": [
            { "id": "voice-a", "name": "Voice A", "param": "va", "sampleRate": 16000 }
          ],
          "request": {
            "method": "POST",
            "url": "$targetOrigin/tts/$marker",
            "headers": { "X-Api-Key": "{{config.apiKey}}" },
            "jsonBody": { "text": "{{request.text}}", "voice": "{{speaker.param}}" }
          },
          "response": {
            "format": "audio/wav",
            "maxBytes": 1048576
          }
        }
    """.trimIndent()

    @Test
    fun singleJsonAndLtpImport_singleStreamOpen_sourceReplacedAfterSelectionAppliesConfirmedSnapshot() {
        val root = newTempRoot()
        val keyProvider = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { req, _ ->
            val tag = if (req.url.contains("/v1")) "AUDIO_V1" else "AUDIO_V2"
            G3bRecordingTransport.wavResponse(tag)
        }
        val uri = "content://com.example.docs/document/secret-token-12345"
        val v1Bytes = sampleJson(version = "1.0.0", marker = "v1").toByteArray(Charsets.UTF_8)
        docs.putImportDoc(uri, "demo.json", v1Bytes, reportedSize = -1L)

        FileTtsHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = keyProvider,
            documentAccess = docs,
            changeSignalFactory = signals
        ).use { gw ->
            val session = gw.manualImporter.beginImport(FileTtsDocumentRef(uri))
            assertEquals(FilePluginSource.IMPORTED, session.report.source)
            assertEquals(FileTtsPreflightKind.FIRST_INSTALL, session.report.kind)
            assertEquals(1, docs.importOpenCounts[uri]?.get())
            assertTrue(docs.importStreamClosed[uri]?.get() == true)

            // Replace external source AFTER selection. Confirmation MUST apply staged V1 without reopening URI.
            val v2Bytes = sampleJson(version = "2.0.0", marker = "v2").toByteArray(Charsets.UTF_8)
            docs.putImportDoc(uri, "demo.json", v2Bytes, reportedSize = v2Bytes.size.toLong())

            val installed = gw.manualImporter.confirmImport(session.token)
            assertEquals("1.0.0", installed.version)
            assertEquals(1, docs.importOpenCounts[uri]?.get())

            gw.replaceSecrets(installed.toSecretWriteExpectation(), mapOf("apiKey" to "fake-manual-secret-001"))
            val provider = gw.getProvider(installed.pluginId)!!
            val out = provider.synthesizeWithMetadata(
                TtsSynthesisRequest(
                    requestId = "req-1",
                    engineCode = installed.engineId.canonicalEngineCode,
                    speakerCode = installed.speakerCodes.first(),
                    text = "hello"
                ),
                TtsCancellationSignal()
            )
            assertTrue(transport.requests.single().url.endsWith("/tts/v1"))
            val audio = out.audio as io.legado.tts.plugin.api.TtsAudioData.Pcm16Mono
            assertArrayEquals("AUDIO_V1".toByteArray(Charsets.US_ASCII), audio.bytes)

            // Import .ltp archive update (same pluginId)
            val ltpUri = "content://com.example.docs/document/update-ltp"
            val ltpBytes = FileTtsTestFixtures.buildSingleManifestLtp(sampleJson(version = "1.1.0", marker = "v2"))
            docs.putImportDoc(ltpUri, "../evil/path/plugin.ltp", ltpBytes, reportedSize = 1L) // lying small length
            val ltpSession = gw.manualImporter.beginImport(FileTtsDocumentRef(ltpUri))
            assertEquals("plugin.ltp", ltpSession.displayName)
            assertEquals(FileTtsPreflightKind.COMPATIBLE_UPDATE, ltpSession.report.kind)
            val updated = gw.manualImporter.confirmImport(ltpSession.token)
            assertEquals("1.1.0", updated.version)
            assertEquals(1, docs.importOpenCounts[ltpUri]?.get())
        }
    }

    @Test
    fun shortReadAndUnknownLength_andSanitizedErrorsForCancelDenyProviderDownAndEmpty() {
        val root = newTempRoot()
        val keyProvider = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }

        val shortReadUri = "content://com.example.secret/doc?auth=SUPER_SECRET_TOKEN"
        val jsonBytes = sampleJson(pluginId = "demo.g3b.shortread").toByteArray(Charsets.UTF_8)
        docs.putImportDoc(shortReadUri, "short.json", jsonBytes, reportedSize = null) {
            object : InputStream() {
                private var pos = 0
                override fun read(): Int = if (pos >= jsonBytes.size) -1 else jsonBytes[pos++].toInt() and 0xFF
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= jsonBytes.size) return -1
                    val chunk = minOf(3, len, jsonBytes.size - pos)
                    System.arraycopy(jsonBytes, pos, b, off, chunk)
                    pos += chunk
                    return chunk
                }
            }
        }

        val denyUri = "content://com.example.secret/deny?token=TOKEN_NEVER_LEAK"
        docs.importDocs[denyUri] = G3bFakeDocumentAccess.DocEntry(
            "deny.json", ByteArray(0), openError = SecurityException("denied $denyUri")
        )
        val downUri = "content://com.example.secret/down?token=DOWN_TOKEN"
        docs.importDocs[downUri] = G3bFakeDocumentAccess.DocEntry(
            "down.json", ByteArray(0), openError = IOException("boom $downUri")
        )
        val emptyUri = "content://com.example.secret/empty"
        docs.putImportDoc(emptyUri, "empty.json", ByteArray(0))

        FileTtsHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = keyProvider,
            documentAccess = docs,
            changeSignalFactory = signals
        ).use { gw ->
            val ok = gw.manualImporter.beginImport(FileTtsDocumentRef(shortReadUri))
            assertEquals("short.json", ok.displayName)
            assertTrue(gw.manualImporter.cancelImport(ok.token))

            assertAdapterError(FileTtsAdapterErrorCode.CANCELLED) {
                gw.manualImporter.beginImport(null)
            }
            val denyEx = assertAdapterError(FileTtsAdapterErrorCode.PERMISSION_DENIED) {
                gw.manualImporter.beginImport(FileTtsDocumentRef(denyUri))
            }
            assertFalse(denyEx.message.orEmpty().contains("TOKEN_NEVER_LEAK"))
            assertFalse(denyEx.message.orEmpty().contains("content://"))

            val downEx = assertAdapterError(FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE) {
                gw.manualImporter.beginImport(FileTtsDocumentRef(downUri))
            }
            assertFalse(downEx.message.orEmpty().contains("DOWN_TOKEN"))
            assertFalse(downEx.message.orEmpty().contains("content://"))

            assertAdapterError(FileTtsAdapterErrorCode.INVALID_URI) {
                gw.manualImporter.beginImport(FileTtsDocumentRef("   "))
            }
            try {
                gw.manualImporter.beginImport(FileTtsDocumentRef(emptyUri))
                fail("Expected empty json rejection")
            } catch (expected: FileTtsPluginException) {
                assertFalse(expected.message.orEmpty().contains("content://"))
            }
        }
    }

    @Test
    fun mainThreadGuard_andSingleRootWriterLease_andMoreThan16DiscardedOrBadCandidatesNeverExhaustStaging() {
        val root = newTempRoot()
        val keyProvider = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val onMain = AtomicBoolean(true)

        assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) {
            FileTtsHostGateway.openForTest(
                baseRootDir = root,
                transport = transport,
                keyProvider = keyProvider,
                documentAccess = docs,
                changeSignalFactory = signals,
                isMainThread = { onMain.get() }
            )
        }

        onMain.set(false)
        val clock = G3bFakeClock()
        FileTtsHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = keyProvider,
            documentAccess = docs,
            changeSignalFactory = signals,
            clock = clock,
            preflightTtlMs = 1_000L
        ).use { gw1 ->
            // Second writer on the exact same root MUST fail closed without disturbing gw1.
            assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
                FileTtsHostGateway.openForTest(
                    baseRootDir = root,
                    transport = transport,
                    keyProvider = keyProvider,
                    documentAccess = docs,
                    changeSignalFactory = signals
                )
            }

            // 20 bad + 20 cancelled + 20 expired imports must never exhaust 16 staging slots.
            val badUri = "content://com.example.docs/bad"
            docs.putImportDoc(badUri, "bad.json", "{not-json".toByteArray(Charsets.UTF_8))
            repeat(20) {
                try {
                    gw1.manualImporter.beginImport(FileTtsDocumentRef(badUri))
                    fail("Expected bad json rejection")
                } catch (_: FileTtsPluginException) {
                    // Expected
                }
            }

            repeat(20) { idx ->
                val uri = "content://com.example.docs/cancel-$idx"
                docs.putImportDoc(uri, "c$idx.json", sampleJson(pluginId = "demo.g3b.c$idx").toByteArray(Charsets.UTF_8))
                val session = gw1.manualImporter.beginImport(FileTtsDocumentRef(uri))
                assertTrue(gw1.manualImporter.cancelImport(session.token))
            }

            repeat(20) { idx ->
                val uri = "content://com.example.docs/exp-$idx"
                docs.putImportDoc(uri, "e$idx.json", sampleJson(pluginId = "demo.g3b.e$idx").toByteArray(Charsets.UTF_8))
                val session = gw1.manualImporter.beginImport(FileTtsDocumentRef(uri))
                clock.advanceBy(1_500L)
                assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                    gw1.manualImporter.confirmImport(session.token)
                }
            }

            // 21st valid import succeeds cleanly.
            val finalUri = "content://com.example.docs/final"
            docs.putImportDoc(finalUri, "final.json", sampleJson(pluginId = "demo.g3b.final").toByteArray(Charsets.UTF_8))
            val finalSession = gw1.manualImporter.beginImport(FileTtsDocumentRef(finalUri))
            val state = gw1.manualImporter.confirmImport(finalSession.token)
            assertEquals("demo.g3b.final", state.pluginId.pluginId)
            assertEquals(0, gw1.manualImporter.pendingSessionCount())
        }

        // After close, root lease is released and gateway can be reopened.
        FileTtsHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = keyProvider,
            documentAccess = docs,
            changeSignalFactory = signals
        ).use { gw2 ->
            assertNotNull(gw2.getPluginState(FilePluginId(FilePluginSource.IMPORTED, "demo.g3b.final")))
        }
    }

    @Test
    fun manualGateway_jsonAndLtp_sameIdSameVersionV1ToV2_brokenV3_reopen_rollback_verifiesABBBASequence() {
        for (format in listOf("json", "ltp")) {
            val root = newTempRoot()
            val keyProvider = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val transport = G3bRecordingTransport { req, _ ->
                val tag = if (req.url.endsWith("/tts/a")) "AUDIO_A1" else "AUDIO_B2"
                G3bRecordingTransport.wavResponse(tag)
            }
            val rawId = "demo.manual.$format"
            val pluginId = FilePluginId(FilePluginSource.IMPORTED, rawId)
            val expectedSpeakerCode = "file:imported:$rawId/main#voice-a"

            fun encode(json: String): ByteArray =
                if (format == "json") json.toByteArray(Charsets.UTF_8) else FileTtsTestFixtures.buildSingleManifestLtp(json)

            val v1Bytes = encode(sampleJson(pluginId = rawId, version = "1.0.0", marker = "a"))
            val v2Bytes = encode(sampleJson(pluginId = rawId, version = "1.0.0", marker = "b"))
            val brokenV3Bytes = if (format == "json") {
                "{broken-v3-json".toByteArray(Charsets.UTF_8)
            } else {
                byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02)
            }

            val v1Uri = "content://com.example.docs/$format-v1"
            val v2Uri = "content://com.example.docs/$format-v2"
            val v3Uri = "content://com.example.docs/$format-v3"
            docs.putImportDoc(v1Uri, "plugin.$format", v1Bytes)
            docs.putImportDoc(v2Uri, "plugin.$format", v2Bytes)
            docs.putImportDoc(v3Uri, "plugin.$format", brokenV3Bytes)

            fun synthAndCheck(
                gw: FileTtsManualHostGateway,
                reqId: String,
                expectedUrlSuffix: String,
                expectedAudioTag: String,
                expectedCache: FileTtsCacheIdentity
            ) {
                val state = gw.getPluginState(pluginId)!!
                assertEquals(listOf(expectedSpeakerCode), state.speakerCodes)
                assertEquals(expectedCache, gw.currentCacheIdentity(pluginId))
                val provider = gw.getProvider(pluginId)!!
                val before = transport.callCount.get()
                val out = provider.synthesizeWithMetadata(
                    TtsSynthesisRequest(
                        requestId = reqId,
                        engineCode = state.engineId.canonicalEngineCode,
                        speakerCode = expectedSpeakerCode,
                        text = "hello"
                    ),
                    TtsCancellationSignal()
                )
                assertEquals(before + 1, transport.callCount.get())
                assertTrue(transport.requests.last().url.endsWith(expectedUrlSuffix))
                val audio = out.audio as TtsAudioData.Pcm16Mono
                assertArrayEquals(expectedAudioTag.toByteArray(Charsets.US_ASCII), audio.bytes)
            }

            val cacheA: FileTtsCacheIdentity
            val cacheB: FileTtsCacheIdentity
            val stateBGen: Long

            FileTtsManualHostGateway.openForTest(
                baseRootDir = root,
                transport = transport,
                keyProvider = keyProvider,
                documentAccess = docs
            ).use { gw ->
                // Step 1: V1 -> A
                val s1 = gw.manualImporter.beginImport(FileTtsDocumentRef(v1Uri))
                assertEquals(FilePluginSource.IMPORTED, s1.report.source)
                assertEquals(FileTtsPreflightKind.FIRST_INSTALL, s1.report.kind)
                val stateA = gw.manualImporter.confirmImport(s1.token)
                gw.replaceSecrets(stateA.toSecretWriteExpectation(), mapOf("apiKey" to "fake-manual-key-$format"))
                cacheA = gw.currentCacheIdentity(pluginId)!!
                synthAndCheck(gw, "r1-$format", "/tts/a", "AUDIO_A1", cacheA)

                // Step 2: same ID, same version V2 -> B
                val s2 = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
                assertEquals(FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE, s2.report.kind)
                val stateB = gw.manualImporter.confirmImport(s2.token)
                stateBGen = stateB.generation
                cacheB = gw.currentCacheIdentity(pluginId)!!
                assertNotEquals(cacheA.contentSha256, cacheB.contentSha256)
                assertTrue(cacheB.generation > cacheA.generation)
                synthAndCheck(gw, "r2-$format", "/tts/b", "AUDIO_B2", cacheB)

                // Step 3: broken V3 rejected -> B intact
                try {
                    gw.manualImporter.beginImport(FileTtsDocumentRef(v3Uri))
                    fail("Expected broken V3 ($format) rejection")
                } catch (_: FileTtsPluginException) {
                    // Expected
                }
                synthAndCheck(gw, "r3-$format", "/tts/b", "AUDIO_B2", cacheB)
                gw.close()
                assertTrue(gw.awaitClosed(3_000L))
            }

            // Step 4: reopen -> still B; Step 5: rollback -> back to A
            FileTtsManualHostGateway.openForTest(
                baseRootDir = root,
                transport = transport,
                keyProvider = keyProvider,
                documentAccess = docs
            ).use { gw2 ->
                synthAndCheck(gw2, "r4-$format", "/tts/b", "AUDIO_B2", cacheB)
                val rolledBack = gw2.rollback(pluginId, stateBGen)
                val cacheAfterRollback = gw2.currentCacheIdentity(pluginId)!!
                assertEquals(cacheA.contentSha256, cacheAfterRollback.contentSha256)
                assertTrue(rolledBack.generation > stateBGen)
                synthAndCheck(gw2, "r5-$format", "/tts/a", "AUDIO_A1", cacheAfterRollback)
            }
        }
    }

    @Test
    fun manualGateway_confirmationAndReauthorization_staleFormAndTokenRejected_zeroRequestsAndNoInputLeak() {
        val root = newTempRoot()
        val keyProvider = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val clock = G3bFakeClock()
        val transport = G3bRecordingTransport { req, _ ->
            G3bRecordingTransport.wavResponse(if (req.url.contains(":8443")) "A" else "B")
        }
        val rawId = "demo.manual.auth"
        val pluginId = FilePluginId(FilePluginSource.IMPORTED, rawId)
        val v1Uri = "content://com.example.docs/auth-v1"
        val v2Uri = "content://com.example.docs/auth-v2"
        val v1Bytes = sampleJson(pluginId = rawId, version = "1.0.0", marker = "v1", targetOrigin = "https://127.0.0.1:8443").toByteArray(Charsets.UTF_8)
        val v2Bytes = sampleJson(pluginId = rawId, version = "1.0.0", marker = "v2", targetOrigin = "https://127.0.0.1:9443").toByteArray(Charsets.UTF_8)
        docs.putImportDoc(v1Uri, "auth-v1.json", v1Bytes)
        docs.putImportDoc(v2Uri, "auth-v2.json", v2Bytes)

        val dupMarker = "LEAK_DUP_KEY_9911"
        val bodyMarker = "LEAK_BODY_VAR_8822"
        val headerMarker = "LEAK_HEADER_VAR_7733"
        val uriSecretMarker = "LEAK_URI_TOKEN_6644"
        val dupJsonUri = "content://com.example.docs/bad-dup"
        val badBodyUri = "content://com.example.docs/bad-body"
        val badHeaderUri = "content://com.example.docs/bad-header"
        val deniedUri = "content://com.example.docs/denied?token=$uriSecretMarker"
        docs.putImportDoc(
            dupJsonUri,
            "dup.json",
            sampleJson(pluginId = rawId).replace("\"name\":", "\"$dupMarker\": \"1\", \"$dupMarker\": \"2\", \"name\":").toByteArray(Charsets.UTF_8)
        )
        docs.putImportDoc(
            badBodyUri,
            "body.json",
            sampleJson(pluginId = rawId).replace("{{request.text}}", "{{request.$bodyMarker}}").toByteArray(Charsets.UTF_8)
        )
        docs.putImportDoc(
            badHeaderUri,
            "header.json",
            sampleJson(pluginId = rawId).replace("{{config.apiKey}}", "{{config.$headerMarker}}").toByteArray(Charsets.UTF_8)
        )
        docs.importDocs[deniedUri] = G3bFakeDocumentAccess.DocEntry(
            "denied.json", ByteArray(0), openError = SecurityException("denied $deniedUri")
        )

        FileTtsManualHostGateway.openForTest(
            baseRootDir = root,
            transport = transport,
            keyProvider = keyProvider,
            documentAccess = docs,
            clock = clock,
            preflightTtlMs = 2_000L
        ).use { gw ->
            // Single read + private snapshot isolation.
            val s1 = gw.manualImporter.beginImport(FileTtsDocumentRef(v1Uri))
            docs.putImportDoc(v1Uri, "auth-v1.json", v2Bytes)
            val state1 = gw.manualImporter.confirmImport(s1.token)
            assertEquals(1, docs.importOpenCounts[v1Uri]?.get())
            assertEquals("1.0.0", state1.version)
            val v1WithSecret = gw.replaceSecrets(state1.toSecretWriteExpectation(), mapOf("apiKey" to "fake-v1-secret"))

            // Consumed token cannot be replayed.
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.manualImporter.confirmImport(s1.token)
            }

            // Target origin change requires explicit reauthorization; declining keeps V1 + 0 calls.
            val callsBefore = transport.callCount.get()
            val s2 = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
            assertEquals(FileTtsPreflightKind.REAUTH_REQUIRED, s2.report.kind)
            try {
                gw.manualImporter.confirmImport(s2.token, allowReauthorization = false)
                fail("Expected reauthorization refusal")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
            assertEquals(callsBefore, transport.callCount.get())
            assertEquals(v1WithSecret.cacheIdentity, gw.currentCacheIdentity(pluginId))
            assertTrue(gw.getPluginState(pluginId)!!.hasConfiguredSecrets)

            // Superseded & cancelled & expired tokens cannot apply.
            val s2Superseded = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.manualImporter.confirmImport(s2.token, allowReauthorization = true)
            }
            val sTemp = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
            assertTrue(gw.manualImporter.cancelImport(sTemp.token))
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.manualImporter.confirmImport(s2Superseded.token, allowReauthorization = true)
            }
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.manualImporter.confirmImport(sTemp.token, allowReauthorization = true)
            }

            // Expire check.
            val sExp = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
            clock.advanceBy(2_500L)
            assertAdapterError(FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT) {
                gw.manualImporter.confirmImport(sExp.token, allowReauthorization = true)
            }
            assertEquals(callsBefore, transport.callCount.get())

            // Explicitly accept reauth -> new authInstanceId, no old secret carried over.
            val sReauth = gw.manualImporter.beginImport(FileTtsDocumentRef(v2Uri))
            val state2 = gw.manualImporter.confirmImport(sReauth.token, allowReauthorization = true)
            assertNotEquals(v1WithSecret.authInstanceId, state2.authInstanceId)
            assertFalse(state2.hasConfiguredSecrets)
            val provider = gw.getProvider(pluginId)!!
            try {
                provider.synthesizeWithMetadata(
                    TtsSynthesisRequest(
                        requestId = "no-secret-after-reauth",
                        engineCode = state2.engineId.canonicalEngineCode,
                        speakerCode = state2.speakerCodes.first(),
                        text = "hello"
                    ),
                    TtsCancellationSignal()
                )
                fail("Expected missing secret rejection after target origin change")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
            assertEquals(callsBefore, transport.callCount.get())

            // Stale secret form from V1 cannot overwrite or clear V2 state.
            try {
                gw.replaceSecrets(v1WithSecret.toSecretWriteExpectation(), mapOf("apiKey" to "stale-write"))
                fail("Expected stale replaceSecrets rejection")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
            try {
                gw.clearSecrets(v1WithSecret.toSecretWriteExpectation())
                fail("Expected stale clearSecrets rejection")
            } catch (_: FileTtsPluginException) {
                // Expected
            }
            assertFalse(gw.getPluginState(pluginId)!!.hasConfiguredSecrets)

            // Rejections with synthetic markers leak zero input and make zero requests.
            val checks = listOf(
                dupJsonUri to dupMarker,
                badBodyUri to bodyMarker,
                badHeaderUri to headerMarker,
                deniedUri to uriSecretMarker
            )
            for ((badUri, marker) in checks) {
                try {
                    gw.manualImporter.beginImport(FileTtsDocumentRef(badUri))
                    fail("Expected rejection for marker check")
                } catch (e: FileTtsPluginException) {
                    assertFalse("Marker leaked in message", e.message.orEmpty().contains(marker))
                    assertNull("Cause must be stripped", e.cause)
                    assertTrue("Suppressed must be empty", e.suppressed.isEmpty())
                }
            }
            assertEquals(callsBefore, transport.callCount.get())
            for (diag in gw.recentDiagnostics()) {
                assertFalse(diag.contains(dupMarker))
                assertFalse(diag.contains(bodyMarker))
                assertFalse(diag.contains(headerMarker))
                assertFalse(diag.contains(uriSecretMarker))
            }
        }
    }

    @Test
    fun manualGateway_devIsolation_emptyRootAndPresetDevRoot_zeroDevSideEffectsAcrossOpenUseRollbackClose() {
        val rawSharedId = "demo.shared"
        val devId = FilePluginId(FilePluginSource.DEV, rawSharedId)
        val importedId = FilePluginId(FilePluginSource.IMPORTED, rawSharedId)
        val devSecretMarker = "DEV_ONLY_SECRET_MARKER_5511"
        val importedSecretMarker = "IMP_ONLY_SECRET_MARKER_6622"

        class DevForbiddenDocumentAccess(private val delegate: G3bFakeDocumentAccess) : FileTtsDocumentAccess {
            val devCalls = AtomicInteger(0)
            private fun forbid(op: String): Nothing {
                devCalls.incrementAndGet()
                throw AssertionError("Normal mode invoked DEV operation: $op")
            }
            override fun openDocumentForImport(ref: FileTtsDocumentRef): FileTtsOpenedDocument =
                delegate.openDocumentForImport(ref)
            override fun openDocumentForImport(ref: FileTtsDocumentRef, cancellation: FileTtsReadCancellation?): FileTtsOpenedDocument =
                delegate.openDocumentForImport(ref, cancellation)
            override fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean =
                forbid("hasDirectoryReadPermission")
            override fun checkDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): DirectoryPermissionCheckResult =
                forbid("checkDirectoryReadPermission")
            override fun acquireDirectoryPermission(treeRef: FileTtsTreeRef, persistableRequested: Boolean): FileTtsDirectoryPermissionGrant =
                forbid("acquireDirectoryPermission")
            override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) =
                forbid("releaseDirectoryPermission")
            override fun listDirectChildren(treeRef: FileTtsTreeRef, maxChildren: Int): FileTtsDirectoryListing =
                forbid("listDirectChildren")
            override fun listDirectChildren(treeRef: FileTtsTreeRef, maxChildren: Int, cancellation: FileTtsReadCancellation?): FileTtsDirectoryListing =
                forbid("listDirectChildren(cancel)")
            override fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String): FileTtsOpenedDocument =
                forbid("openChildDocument")
            override fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String, cancellation: FileTtsReadCancellation?): FileTtsOpenedDocument =
                forbid("openChildDocument(cancel)")
        }

        // Case 1: Empty root never creates dev-bindings/ or invokes DEV methods.
        val emptyRoot = newTempRoot()
        val kpEmpty = G3bTestKeyProvider()
        val docsEmpty = G3bFakeDocumentAccess()
        val guardedEmpty = DevForbiddenDocumentAccess(docsEmpty)
        val transportEmpty = G3bRecordingTransport { req, _ ->
            G3bRecordingTransport.wavResponse(if (req.url.endsWith("/tts/v1")) "E1" else "E2")
        }
        val impV1Uri = "content://com.example.docs/shared-v1"
        val impV2Uri = "content://com.example.docs/shared-v2"
        docsEmpty.putImportDoc(impV1Uri, "shared.json", sampleJson(pluginId = rawSharedId, version = "1.0.0", marker = "v1").toByteArray(Charsets.UTF_8))
        docsEmpty.putImportDoc(impV2Uri, "shared.json", sampleJson(pluginId = rawSharedId, version = "1.0.0", marker = "v2").toByteArray(Charsets.UTF_8))

        val closedEmpty = FileTtsManualHostGateway.openForTest(
            baseRootDir = emptyRoot,
            transport = transportEmpty,
            keyProvider = kpEmpty,
            documentAccess = guardedEmpty
        ).let { gw ->
            val s1 = gw.manualImporter.beginImport(FileTtsDocumentRef(impV1Uri))
            val st1 = gw.manualImporter.confirmImport(s1.token)
            val s2 = gw.manualImporter.beginImport(FileTtsDocumentRef(impV2Uri))
            val st2 = gw.manualImporter.confirmImport(s2.token)
            assertEquals(st1.engineId, st2.engineId)
            gw.rollback(importedId, st2.generation)
            gw.close()
            gw.awaitClosed(3_000L)
        }
        assertTrue(closedEmpty)
        assertEquals(0, guardedEmpty.devCalls.get())
        assertFalse(File(emptyRoot, "dev-bindings").exists())

        // Case 2: Preset DEV root stays untouched while IMPORTED lifecycle runs completely isolated.
        val presetRoot = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val signals = G3bFakeChangeSignalFactory()
        val transport = G3bRecordingTransport { req, _ ->
            G3bRecordingTransport.wavResponse(if (req.url.endsWith("/tts/v1")) "V1" else "V2")
        }
        val treeUri = "content://com.example.tree/dev-dir"
        val devV1Bytes = sampleJson(pluginId = rawSharedId, version = "1.0.0", marker = "v1").toByteArray(Charsets.UTF_8)
        docs.putTreeChild(
            treeUri,
            FileTtsChildDocument("doc-dev", "dev.json", "application/json", 100L, devV1Bytes.size.toLong(), false),
            devV1Bytes
        )
        val devOriginalCache: FileTtsCacheIdentity
        val devOriginalEngineCode: String
        FileTtsHostGateway.openForTest(presetRoot, transport, kp, docs, signals).use { fullGw ->
            val preview = fullGw.devWatcher.previewBind(FileTtsTreeRef(treeUri), "doc-dev", persistablePermissionRequested = true)
            fullGw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true)
            val devState = fullGw.getPluginState(devId)!!
            fullGw.replaceSecrets(devState.toSecretWriteExpectation(), mapOf("apiKey" to devSecretMarker))
            devOriginalCache = fullGw.currentCacheIdentity(devId)!!
            devOriginalEngineCode = devState.engineId.canonicalEngineCode
            fullGw.close()
            assertTrue(fullGw.awaitClosed(3_000L))
        }

        // Inject an extra TEMPORARY binding, an unreferenced ownedPersistableTrees entry, and a leftover .tmp file.
        val bindingsDir = File(presetRoot, "dev-bindings")
        val bindingStore = FileTtsDevBindingStore(bindingsDir)
        val existingSnap = bindingStore.loadSnapshot()
        val orphanTreeUri = "content://com.example.tree/orphan-owned"
        val tempBinding = existingSnap.bindings.single().copy(
            bindingId = "temp-binding-id",
            treeUri = "content://com.example.tree/temp-dir",
            documentId = "doc-temp",
            pluginId = FilePluginId(FilePluginSource.DEV, "demo.temp.only"),
            engineId = FileEngineId(FilePluginId(FilePluginSource.DEV, "demo.temp.only"), "main"),
            permissionMode = DevPermissionMode.TEMPORARY,
            ownsPersistableGrant = false,
            pausedReason = null
        )
        bindingStore.saveSnapshot(
            DevBindingsSnapshot(
                bindings = existingSnap.bindings + tempBinding,
                ownedPersistableTrees = existingSnap.ownedPersistableTrees + orphanTreeUri
            )
        )
        val bindingsFile = File(bindingsDir, FileTtsDevBindingStore.BINDINGS_FILE_NAME)
        val bindingsBytesBefore = bindingsFile.readBytes()
        val leftoverTmp = File(bindingsDir, "leftover.tmp").apply { writeText("keep-me") }
        val releasesBefore = docs.releasedPermissions.size

        // Open normal mode against the preset DEV root.
        docs.putImportDoc(impV1Uri, "shared.json", sampleJson(pluginId = rawSharedId, version = "1.0.0", marker = "v1").toByteArray(Charsets.UTF_8))
        docs.putImportDoc(impV2Uri, "shared.json", sampleJson(pluginId = rawSharedId, version = "1.0.0", marker = "v2").toByteArray(Charsets.UTF_8))
        val guarded = DevForbiddenDocumentAccess(docs)
        FileTtsManualHostGateway.openForTest(
            baseRootDir = presetRoot,
            transport = transport,
            keyProvider = kp,
            documentAccess = guarded
        ).use { manualGw ->
            assertTrue(manualGw.listPluginStates().isEmpty())
            assertNull(manualGw.getPluginState(devId))
            assertNull(manualGw.getProvider(devId))
            assertNull(manualGw.getProviderByEngineCode(devOriginalEngineCode))
            assertNull(manualGw.currentCacheIdentity(devId))

            val fakeDevExpectation = FileTtsSecretWriteExpectation(devId, "auth-x", 1L, 1L)
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.updateNonSecretConfig(devId, emptyMap()) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.replaceSecrets(fakeDevExpectation, mapOf("apiKey" to "x")) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.clearSecrets(fakeDevExpectation) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.rollback(devId, 1L) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.disable(devId) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.enable(devId) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.remove(devId) }
            assertAdapterError(FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE) { manualGw.diagnoseSecretHealth(devId) }

            // IMPORTED lifecycle with same raw pluginId works normally.
            val s1 = manualGw.manualImporter.beginImport(FileTtsDocumentRef(impV1Uri))
            assertEquals(FileTtsPreflightKind.CROSS_SOURCE_SAME_PLUGIN_ID, s1.report.kind)
            val imp1 = manualGw.manualImporter.confirmImport(s1.token)
            manualGw.replaceSecrets(imp1.toSecretWriteExpectation(), mapOf("apiKey" to importedSecretMarker))
            val s2 = manualGw.manualImporter.beginImport(FileTtsDocumentRef(impV2Uri))
            val imp2 = manualGw.manualImporter.confirmImport(s2.token)
            val rolled = manualGw.rollback(importedId, imp2.generation)
            val disabled = manualGw.disable(importedId)
            assertEquals(FileTtsPluginRecordStatus.DISABLED, disabled.status)
            manualGw.enable(importedId)
            assertEquals(listOf(importedId), manualGw.listPluginStates().map { it.pluginId })
            assertTrue(rolled.generation > imp2.generation)
            manualGw.close()
            assertTrue(manualGw.awaitClosed(3_000L))
        }

        assertEquals(0, guarded.devCalls.get())
        assertEquals(releasesBefore, docs.releasedPermissions.size)
        assertArrayEquals(bindingsBytesBefore, bindingsFile.readBytes())
        assertTrue(leftoverTmp.exists())

        // Reopen full gateway and verify DEV record, binding, secret, and IMPORTED record all coexist intact.
        FileTtsHostGateway.openForTest(presetRoot, transport, kp, docs, signals).use { fullGw2 ->
            val devState = fullGw2.getPluginState(devId)!!
            assertEquals(FileTtsPluginRecordStatus.ACTIVE, devState.status)
            assertEquals(devOriginalCache, fullGw2.currentCacheIdentity(devId))
            assertNotNull(fullGw2.getPluginState(importedId))
            val devProvider = fullGw2.getProvider(devId)!!
            devProvider.synthesizeWithMetadata(
                TtsSynthesisRequest(
                    requestId = "dev-still-works",
                    engineCode = devState.engineId.canonicalEngineCode,
                    speakerCode = devState.speakerCodes.first(),
                    text = "ok"
                ),
                TtsCancellationSignal()
            )
            assertEquals(devSecretMarker, transport.requests.last().headers["X-Api-Key"])
            fullGw2.close()
            assertTrue(fullGw2.awaitClosed(3_000L))
        }
    }

    @Test
    fun manualGateway_lifecycleCleanup_mainThreadNonBlocking_noDualWrite_andMultiPluginSecretRecoveryIsolation() {
        val root = newTempRoot()
        val kp = G3bTestKeyProvider()
        val docs = G3bFakeDocumentAccess()
        val clock = G3bFakeClock()
        val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
        val onMain = AtomicBoolean(false)

        val deleteEntered = CountDownLatch(1)
        val allowDelete = CountDownLatch(1)
        val blockNextStagingDelete = AtomicBoolean(false)
        val commitEntered = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val blockNextCommit = AtomicBoolean(false)

        val realStorage = DefaultFileTtsStoragePort()
        val barrierStorage = object : FileTtsStoragePort {
            override fun ensureDir(dir: File) = realStorage.ensureDir(dir)
            override fun readBytes(file: File, maxBytes: Int): ByteArray = realStorage.readBytes(file, maxBytes)
            override fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String) =
                realStorage.writeAtomic(target, bytes, expectedSha256)
            override fun commitIndexAtomic(
                indexFile: File,
                mirrorFile: File,
                ledgerFile: File,
                indexBytes: ByteArray,
                indexSha256: String,
                ledgerBytes: ByteArray,
                ledgerSha256: String
            ) {
                if (blockNextCommit.compareAndSet(true, false)) {
                    commitEntered.countDown()
                    assertTrue(allowCommit.await(5, TimeUnit.SECONDS))
                }
                realStorage.commitIndexAtomic(indexFile, mirrorFile, ledgerFile, indexBytes, indexSha256, ledgerBytes, ledgerSha256)
            }
            override fun deleteIfExists(file: File) {
                if (file.parentFile?.name == "staging" && blockNextStagingDelete.compareAndSet(true, false)) {
                    deleteEntered.countDown()
                    assertTrue(allowDelete.await(5, TimeUnit.SECONDS))
                }
                realStorage.deleteIfExists(file)
            }
            override fun deleteDirRecursively(dir: File) = realStorage.deleteDirRecursively(dir)
            override fun listFiles(dir: File): List<File> = realStorage.listFiles(dir)
        }

        val uriA = "content://com.example.docs/iso-a"
        val uriB = "content://com.example.docs/iso-b"
        val uriPending = "content://com.example.docs/iso-pending"
        docs.putImportDoc(uriA, "a.json", sampleJson(pluginId = "demo.iso.a").toByteArray(Charsets.UTF_8))
        docs.putImportDoc(uriB, "b.json", sampleJson(pluginId = "demo.iso.b").toByteArray(Charsets.UTF_8))
        docs.putImportDoc(uriPending, "p.json", sampleJson(pluginId = "demo.iso.p").toByteArray(Charsets.UTF_8))
        val idA = FilePluginId(FilePluginSource.IMPORTED, "demo.iso.a")
        val idB = FilePluginId(FilePluginSource.IMPORTED, "demo.iso.b")

        val stagingDir = File(root, "repo/staging")
        val pool = Executors.newSingleThreadExecutor()
        try {
            // Part 1: Main-thread guards, non-blocking cancel/close staging cleanup, and writer lease conflict.
            val gw1 = FileTtsManualHostGateway.openForTest(
                baseRootDir = root,
                transport = transport,
                keyProvider = kp,
                documentAccess = docs,
                clock = clock,
                isMainThread = { onMain.get() },
                storage = barrierStorage
            )
            val sA = gw1.manualImporter.beginImport(FileTtsDocumentRef(uriA))
            gw1.manualImporter.confirmImport(sA.token)

            onMain.set(true)
            assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) { gw1.manualImporter.beginImport(FileTtsDocumentRef(uriB)) }
            assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) { gw1.updateNonSecretConfig(idA, emptyMap()) }
            assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) { gw1.rollback(idA, 1L) }
            assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) { gw1.diagnoseSecretHealth(idA) }
            assertAdapterError(FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN) { gw1.secretSlotCount() }
            onMain.set(false)

            // Both manual and full gateways must be rejected while gw1 holds the root lease.
            assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
                FileTtsManualHostGateway.openForTest(root, transport, kp, docs)
            }
            assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
                FileTtsHostGateway.openForTest(root, transport, kp, docs, G3bFakeChangeSignalFactory())
            }

            // Main-thread cancelImport returns immediately while disk delete is blocked off-thread.
            val sPending = gw1.manualImporter.beginImport(FileTtsDocumentRef(uriPending))
            blockNextStagingDelete.set(true)
            onMain.set(true)
            assertTrue(gw1.manualImporter.cancelImport(sPending.token))
            assertTrue(deleteEntered.await(5, TimeUnit.SECONDS))
            allowDelete.countDown()
            onMain.set(false)

            // Pending staging file on main-thread close MUST be deleted under closeTicket before lease release.
            val sCloseStaging = gw1.manualImporter.beginImport(FileTtsDocumentRef(uriPending))
            assertNotNull(sCloseStaging.token)
            val sB = gw1.manualImporter.beginImport(FileTtsDocumentRef(uriB))
            blockNextCommit.set(true)
            val commitErr = AtomicReference<Throwable?>(null)
            val confirmFuture = pool.submit {
                try {
                    gw1.manualImporter.confirmImport(sB.token)
                } catch (t: Throwable) {
                    commitErr.set(t)
                }
            }
            assertTrue(commitEntered.await(5, TimeUnit.SECONDS))
            onMain.set(true)
            gw1.close()
            onMain.set(false)
            assertFalse("Lease must stay held while commit is in flight", gw1.isFullyClosed())
            assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
                FileTtsManualHostGateway.openForTest(root, transport, kp, docs)
            }
            allowCommit.countDown()
            confirmFuture.get(5, TimeUnit.SECONDS)
            assertNull(commitErr.get())
            assertTrue(gw1.awaitClosed(5_000L))
            assertTrue(gw1.isFullyClosed())
            val remainingPkg = Files.list(stagingDir.toPath()).use { stream ->
                stream.filter { it.toString().endsWith(".pkg") }.count()
            }
            assertEquals("Staging dir must be empty after close", 0L, remainingPkg)

            // Part 2: Multi-plugin credential isolation & recovery.
            val secretA1 = "ISO_SECRET_A_111"
            val secretA2 = "ISO_SECRET_A_222"
            val secretB1 = "ISO_SECRET_B_333"
            FileTtsManualHostGateway.openForTest(root, transport, kp, docs).use { gw2 ->
                val stateA = gw2.getPluginState(idA)!!
                val stateB = gw2.getPluginState(idB)!!
                val savedA = gw2.replaceSecrets(stateA.toSecretWriteExpectation(), mapOf("apiKey" to secretA1))
                val savedB = gw2.replaceSecrets(stateB.toSecretWriteExpectation(), mapOf("apiKey" to secretB1))

                // Corrupt only A's encrypted slot file.
                val slotFiles = File(root, "secrets").listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".enc") }
                assertEquals(2, slotFiles.size)
                val fileA = slotFiles.first { it.name.contains(savedA.authInstanceId.removePrefix("auth-")) }
                fileA.writeBytes(byteArrayOf(0x01, 0x02, 0x03))

                assertEquals(FileTtsSecretHealthStatus.CIPHERTEXT_CORRUPTED, gw2.diagnoseSecretHealth(idA).status)
                assertEquals(FileTtsSecretHealthStatus.HEALTHY, gw2.diagnoseSecretHealth(idB).status)

                val callsBefore = transport.callCount.get()
                try {
                    gw2.getProvider(idA)!!.synthesizeWithMetadata(
                        TtsSynthesisRequest(
                            requestId = "fail-a",
                            engineCode = stateA.engineId.canonicalEngineCode,
                            speakerCode = stateA.speakerCodes.first(),
                            text = "hi"
                        ),
                        TtsCancellationSignal()
                    )
                    fail("Expected corrupted A secret failure")
                } catch (_: FileTtsPluginException) {
                    // Expected
                }
                assertEquals(callsBefore, transport.callCount.get())

                // B remains completely functional.
                gw2.getProvider(idB)!!.synthesizeWithMetadata(
                    TtsSynthesisRequest(
                        requestId = "ok-b",
                        engineCode = stateB.engineId.canonicalEngineCode,
                        speakerCode = stateB.speakerCodes.first(),
                        text = "hi"
                    ),
                    TtsCancellationSignal()
                )
                assertEquals(secretB1, transport.requests.last().headers["X-Api-Key"])

                // Reconfiguring A recovers A without affecting B.
                gw2.replaceSecrets(gw2.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to secretA2))
                assertEquals(FileTtsSecretHealthStatus.HEALTHY, gw2.diagnoseSecretHealth(idA).status)
                gw2.getProvider(idA)!!.synthesizeWithMetadata(
                    TtsSynthesisRequest(
                        requestId = "ok-a",
                        engineCode = stateA.engineId.canonicalEngineCode,
                        speakerCode = stateA.speakerCodes.first(),
                        text = "hi"
                    ),
                    TtsCancellationSignal()
                )
                assertEquals(secretA2, transport.requests.last().headers["X-Api-Key"])

                // Shared key invalidation recovery rejects stale token and isolates each plugin's reconfigured secret.
                kp.throwInvalidated = true
                val healthA = gw2.diagnoseSecretHealth(idA)
                assertEquals(FileTtsSecretHealthStatus.KEY_INVALIDATED, healthA.status)
                val token = healthA.keyResetToken!!
                gw2.resetInvalidatedSecretKey(token)
                assertAdapterError(FileTtsAdapterErrorCode.STALE_KEY_RESET) {
                    gw2.resetInvalidatedSecretKey(token)
                }
                gw2.replaceSecrets(gw2.getPluginState(idA)!!.toSecretWriteExpectation(), mapOf("apiKey" to secretA2))
                gw2.replaceSecrets(gw2.getPluginState(idB)!!.toSecretWriteExpectation(), mapOf("apiKey" to secretB1))
                assertEquals(FileTtsSecretHealthStatus.HEALTHY, gw2.diagnoseSecretHealth(idA).status)
                assertEquals(FileTtsSecretHealthStatus.HEALTHY, gw2.diagnoseSecretHealth(idB).status)
                assertNotNull(savedB)
                gw2.close()
                assertTrue(gw2.awaitClosed(3_000L))
            }

            // No plaintext secret anywhere under root.
            root.walkTopDown().filter { it.isFile && it.name != "writer.lock" }.forEach { f ->
                val raw = f.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Leaked secretA1 in ${f.name}", raw.contains(secretA1))
                assertFalse("Leaked secretA2 in ${f.name}", raw.contains(secretA2))
                assertFalse("Leaked secretB1 in ${f.name}", raw.contains(secretB1))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun manualGateway_closeDuringPreflightStagingWrite_cleansStagingBeforeLeaseRelease() {
        val sampleBytes = FileTtsTestFixtures.loadResourceText("example-post-v1.json").toByteArray(Charsets.UTF_8)
        for (race in listOf(false, true)) {
            val root = newTempRoot()
            val kp = G3bTestKeyProvider()
            val docs = G3bFakeDocumentAccess()
            val docUri = "content://com.example.docs/preflight-close-$race"
            docs.putImportDoc(docUri, "example.json", sampleBytes)
            val transport = G3bRecordingTransport { _, _ -> G3bRecordingTransport.wavResponse("OK") }
            val realStorage = DefaultFileTtsStoragePort()
            val entered = CountDownLatch(1)
            val go = CountDownLatch(1)
            val barrierStorage = object : FileTtsStoragePort {
                override fun ensureDir(dir: File) = realStorage.ensureDir(dir)
                override fun readBytes(file: File, maxBytes: Int): ByteArray = realStorage.readBytes(file, maxBytes)
                override fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String) {
                    realStorage.writeAtomic(target, bytes, expectedSha256)
                    if (race && target.parentFile?.name == "staging" && target.name.endsWith(".pkg")) {
                        entered.countDown()
                        assertTrue(go.await(5, TimeUnit.SECONDS))
                    }
                }
                override fun commitIndexAtomic(
                    indexFile: File,
                    mirrorFile: File,
                    ledgerFile: File,
                    indexBytes: ByteArray,
                    indexSha256: String,
                    ledgerBytes: ByteArray,
                    ledgerSha256: String
                ) = realStorage.commitIndexAtomic(indexFile, mirrorFile, ledgerFile, indexBytes, indexSha256, ledgerBytes, ledgerSha256)
                override fun deleteIfExists(file: File) = realStorage.deleteIfExists(file)
                override fun deleteDirRecursively(dir: File) = realStorage.deleteDirRecursively(dir)
                override fun listFiles(dir: File): List<File> = realStorage.listFiles(dir)
            }

            fun countStagedPkg(): Long {
                val staging = root.toPath().resolve("repo/staging")
                Files.list(staging).use { stream ->
                    return stream.filter { it.toString().endsWith(".pkg") }.count()
                }
            }

            val exec = Executors.newSingleThreadExecutor()
            try {
                val gw = FileTtsManualHostGateway.openForTest(
                    baseRootDir = root,
                    transport = transport,
                    keyProvider = kp,
                    documentAccess = docs,
                    storage = barrierStorage,
                    closeDrainTimeoutMs = 0L
                )
                val op = exec.submit<String> {
                    try {
                        gw.manualImporter.beginImport(FileTtsDocumentRef(docUri))
                        "READY"
                    } catch (e: FileTtsAdapterException) {
                        e.errorCode.name
                    }
                }
                try {
                    if (race) {
                        assertTrue("Expected staging writeAtomic barrier", entered.await(5, TimeUnit.SECONDS))
                    } else {
                        assertEquals("READY", op.get(5, TimeUnit.SECONDS))
                    }
                    gw.close()
                    if (race) {
                        assertTrue(gw.isClosed())
                        assertFalse("Lease must stay held while staging write is blocked", gw.isFullyClosed())
                        assertFalse(gw.awaitClosed(0L))
                        assertAdapterError(FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT) {
                            FileTtsManualHostGateway.openForTest(root, transport, kp, docs)
                        }
                    }
                } finally {
                    go.countDown()
                }

                val result = op.get(5, TimeUnit.SECONDS)
                assertEquals(if (race) "CLOSED" else "READY", result)
                assertTrue("Gateway must finish closing after staging write exits", gw.awaitClosed(5_000L))
                assertTrue(gw.isFullyClosed())
                assertEquals("Staged .pkg must be removed BEFORE reopen (race=$race)", 0L, countStagedPkg())

                FileTtsManualHostGateway.openForTest(root, transport, kp, docs).use { reopened ->
                    assertEquals(0L, countStagedPkg())
                    assertTrue(reopened.listPluginStates().isEmpty())
                }
            } finally {
                exec.shutdownNow()
            }
        }
    }

    private fun assertAdapterError(expected: FileTtsAdapterErrorCode, block: () -> Unit): FileTtsAdapterException {
        try {
            block()
            fail("Expected FileTtsAdapterException($expected)")
        } catch (e: FileTtsAdapterException) {
            assertEquals("Unexpected error code: ${e.errorCode} (${e.message})", expected, e.errorCode)
            return e
        }
        throw AssertionError("unreachable")
    }
}
