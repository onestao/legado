package io.legado.app.help.readaloud.plugin.file

import io.legado.app.help.readaloud.plugin.file.android.DevPermissionMode
import io.legado.app.help.readaloud.plugin.file.android.DirectoryPermissionCheckResult
import io.legado.app.help.readaloud.plugin.file.android.FileTtsChildDocument
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDirectoryPermissionGrant
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentAccess
import io.legado.app.help.readaloud.plugin.file.android.FileTtsHostGateway
import io.legado.app.help.readaloud.plugin.file.android.FileTtsTreeRef
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared test helpers for G3B R2–R6 regression classes.
 * Contains zero `@Test` methods so JUnit XML suite counts stay unchanged.
 */
internal fun g3bRegressionManifest(
    roundLabel: String,
    pluginId: String,
    path: String = "/v1/synthesize",
    targetOrigin: String = "https://127.0.0.1:8443",
    version: String = "1.0.0"
): String = """
    {
      "schemaVersion": "legado.tts/v1",
      "runtime": "http-template",
      "pluginId": "$pluginId",
      "name": "$roundLabel $pluginId",
      "version": "$version",
      "description": "G3B-$roundLabel regression",
      "capabilities": ["http_synthesis"],
      "engine": {
        "id": "main",
        "displayName": "$roundLabel Engine",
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
        { "id": "s1", "name": "Speaker 1", "param": "s1", "sampleRate": 16000 }
      ],
      "request": {
        "method": "POST",
        "url": "$targetOrigin$path",
        "headers": { "Authorization": "Bearer {{config.apiKey}}" },
        "jsonBody": { "text": "{{request.text}}" }
      },
      "response": {
        "format": "audio/wav",
        "maxBytes": 1048576
      }
    }
""".trimIndent()

internal fun g3bBindDev(
    gw: FileTtsHostGateway,
    docs: G3bFakeDocumentAccess,
    treeUri: String,
    docId: String,
    fileName: String,
    json: String
): FilePluginId {
    val bytes = json.toByteArray(Charsets.UTF_8)
    docs.putTreeChild(
        treeUri,
        FileTtsChildDocument(docId, fileName, "application/json", 1L, bytes.size.toLong(), false),
        bytes
    )
    val preview = gw.devWatcher.previewBind(FileTtsTreeRef(treeUri), docId, true)
    return gw.devWatcher.confirmBind(preview.previewToken, autoReloadEnabled = true).pluginId
}

internal fun g3bWaitUntilBlockedInMethod(
    thread: Thread,
    methodFragment: String,
    timeoutMs: Long = 3_000L
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
        if (thread.state == Thread.State.BLOCKED &&
            thread.stackTrace.any { it.methodName.contains(methodFragment) }
        ) {
            return true
        }
        Thread.yield()
    }
    return false
}

internal fun g3bBindingStorageProxy(
    baseFs: FileTtsStoragePort,
    onBeforeBindingWrite: () -> Unit = {},
    shouldFailBindingWrite: () -> Boolean = { false }
): FileTtsStoragePort = Proxy.newProxyInstance(
    FileTtsStoragePort::class.java.classLoader,
    arrayOf(FileTtsStoragePort::class.java)
) { _, method, args ->
    val target = args?.getOrNull(0) as? File
    if (target?.parentFile?.name == "dev-bindings" && method.name == "writeAtomic") {
        onBeforeBindingWrite()
        if (shouldFailBindingWrite()) {
            throw IOException("injected dev-bindings write failure")
        }
    }
    try {
        method.invoke(baseFs, *(args ?: emptyArray()))
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e
    }
} as FileTtsStoragePort

internal class G3bTrackedGrantDocs(
    private val base: G3bFakeDocumentAccess,
    private val ownsGrant: Boolean = true,
    private val temporaryMode: Boolean = false
) : FileTtsDocumentAccess by base {
    val held = AtomicBoolean(false)
    val releases = AtomicInteger(0)
    val blockRelease = AtomicBoolean(false)
    val releaseEntered = AtomicReference(CountDownLatch(1))
    val releaseGo = AtomicReference(CountDownLatch(1))

    fun armReleaseBarrier(): Pair<CountDownLatch, CountDownLatch> {
        val entered = CountDownLatch(1)
        val go = CountDownLatch(1)
        releaseEntered.set(entered)
        releaseGo.set(go)
        blockRelease.set(true)
        return entered to go
    }

    override fun acquireDirectoryPermission(
        treeRef: FileTtsTreeRef,
        persistableRequested: Boolean
    ): FileTtsDirectoryPermissionGrant {
        if (temporaryMode) {
            held.set(true)
            return FileTtsDirectoryPermissionGrant(treeRef, DevPermissionMode.TEMPORARY, ownsPersistableGrant = false)
        }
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
        if (blockRelease.compareAndSet(true, false)) {
            releaseEntered.get().countDown()
            releaseGo.get().await(5, TimeUnit.SECONDS)
        }
        held.set(false)
        releases.incrementAndGet()
    }
}
