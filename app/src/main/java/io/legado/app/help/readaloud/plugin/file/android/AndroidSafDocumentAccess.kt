package io.legado.app.help.readaloud.plugin.file.android

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object AndroidMainThreadChecker {
    fun isMainThread(): Boolean =
        Looper.getMainLooper()?.thread === Thread.currentThread()
}

/**
 * Bounded background scheduler separating delayed timer dispatch from blocking SAF/file reads
 * so a slow read never starves debounce or periodic check callbacks.
 */
class DefaultFileTtsTaskScheduler(
    workerThreads: Int = 2
) : FileTtsTaskScheduler {
    private val seq = AtomicInteger(0)
    private val timerExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "file-tts-timer").apply { isDaemon = true }
        }
    private val workerExecutor =
        Executors.newFixedThreadPool(workerThreads.coerceAtLeast(1)) { runnable ->
            Thread(runnable, "file-tts-worker-${seq.incrementAndGet()}").apply { isDaemon = true }
        }
    private val shutdownFlag = AtomicBoolean(false)

    override fun schedule(delayMs: Long, task: Runnable): FileTtsCancellable {
        if (shutdownFlag.get()) return NoOpCancellable
        val cancelled = AtomicBoolean(false)
        val future = runCatching {
            timerExecutor.schedule({
                if (!cancelled.get() && !shutdownFlag.get()) {
                    runCatching {
                        workerExecutor.execute {
                            if (!cancelled.get() && !shutdownFlag.get()) {
                                task.run()
                            }
                        }
                    }
                }
            }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        }.getOrNull() ?: return NoOpCancellable
        return object : FileTtsCancellable {
            override fun cancel() {
                cancelled.set(true)
                future.cancel(false)
            }
        }
    }

    override fun submit(task: Runnable): FileTtsCancellable {
        if (shutdownFlag.get()) return NoOpCancellable
        val cancelled = AtomicBoolean(false)
        val future = runCatching {
            workerExecutor.submit {
                if (!cancelled.get() && !shutdownFlag.get()) {
                    task.run()
                }
            }
        }.getOrNull() ?: return NoOpCancellable
        return object : FileTtsCancellable {
            override fun cancel() {
                cancelled.set(true)
                future.cancel(false)
            }
        }
    }

    override fun shutdown() {
        if (!shutdownFlag.compareAndSet(false, true)) return
        timerExecutor.shutdownNow()
        workerExecutor.shutdownNow()
    }

    private object NoOpCancellable : FileTtsCancellable {
        override fun cancel() {}
    }
}

/**
 * Production Android SAF implementation of [FileTtsDocumentAccess].
 *
 * Security & privacy invariants:
 * - Single-document import accepts only `content://` URIs, never takes persistent permission, and
 *   never resolves filesystem paths.
 * - All cursors and streams are strictly closed on every path.
 * - Exception messages never expose raw URIs, provider payloads, or tokens.
 */
class AndroidSafDocumentAccess(context: Context) : FileTtsDocumentAccess {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    override fun openDocumentForImport(ref: FileTtsDocumentRef): FileTtsOpenedDocument =
        openDocumentForImport(ref, cancellation = null)

    override fun openDocumentForImport(
        ref: FileTtsDocumentRef,
        cancellation: FileTtsReadCancellation?
    ): FileTtsOpenedDocument {
        val uri = parseContentUri(ref.rawUri)
        val signal = toAndroidSignal(cancellation)
        val meta = queryOpenableMetadata(uri, signal)
        if (cancellation?.isCancelled() == true) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "外部文档读取已取消")
        }
        val safeName = FileTtsSanitizer.sanitizeDisplayName(meta.displayName)
        val stream = try {
            resolver.openInputStream(uri)
        } catch (_: OperationCanceledException) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "打开选定文档已取消")
        } catch (_: SecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "无权读取选定文档"
            )
        } catch (_: FileNotFoundException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "文档提供方未找到选定文件"
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "打开选定文档失败",
                retryable = true
            )
        } ?: throw FileTtsAdapterException(
            FileTtsAdapterErrorCode.EMPTY_RESULT,
            "文档提供方返回空输入流"
        )
        if (cancellation?.isCancelled() == true) {
            runCatching { stream.close() }
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "外部文档读取已取消")
        }
        return FileTtsOpenedDocument(safeName, meta.reportedSizeBytes, stream)
    }

    override fun acquireDirectoryPermission(
        treeRef: FileTtsTreeRef,
        persistableRequested: Boolean
    ): FileTtsDirectoryPermissionGrant {
        val treeUri = parseTreeUri(treeRef.rawTreeUri)
        val alreadyPersisted = hasPersistedReadGrantChecked(treeUri)
        if (alreadyPersisted == true) {
            verifyDirectoryReadable(treeUri)
            return FileTtsDirectoryPermissionGrant(
                treeRef = treeRef,
                mode = DevPermissionMode.PERSISTABLE,
                ownsPersistableGrant = false
            )
        }
        if (alreadyPersisted == null) {
            // Ownership query failed transiently: do not take or claim ownership of an unknown grant.
            verifyDirectoryReadable(treeUri)
            return FileTtsDirectoryPermissionGrant(
                treeRef = treeRef,
                mode = DevPermissionMode.TEMPORARY,
                ownsPersistableGrant = false
            )
        }
        if (persistableRequested) {
            val tookNew = try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: Throwable) {
                false
            }
            try {
                verifyDirectoryReadable(treeUri)
            } catch (t: Throwable) {
                if (tookNew) {
                    runCatching {
                        resolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                throw t
            }
            return FileTtsDirectoryPermissionGrant(
                treeRef = treeRef,
                mode = if (tookNew) DevPermissionMode.PERSISTABLE else DevPermissionMode.TEMPORARY,
                ownsPersistableGrant = tookNew
            )
        }
        verifyDirectoryReadable(treeUri)
        return FileTtsDirectoryPermissionGrant(
            treeRef = treeRef,
            mode = DevPermissionMode.TEMPORARY,
            ownsPersistableGrant = false
        )
    }

    override fun hasDirectoryReadPermission(
        treeRef: FileTtsTreeRef,
        expectedMode: DevPermissionMode
    ): Boolean = checkDirectoryReadPermission(treeRef, expectedMode) == DirectoryPermissionCheckResult.GRANTED

    override fun checkDirectoryReadPermission(
        treeRef: FileTtsTreeRef,
        expectedMode: DevPermissionMode
    ): DirectoryPermissionCheckResult {
        val treeUri = runCatching { parseTreeUri(treeRef.rawTreeUri) }.getOrNull()
            ?: return DirectoryPermissionCheckResult.REVOKED
        if (expectedMode == DevPermissionMode.PERSISTABLE) {
            when (hasPersistedReadGrantChecked(treeUri)) {
                false -> return DirectoryPermissionCheckResult.REVOKED
                null -> return DirectoryPermissionCheckResult.TRANSIENT_ERROR
                true -> Unit
            }
        }
        return try {
            verifyDirectoryReadable(treeUri)
            DirectoryPermissionCheckResult.GRANTED
        } catch (e: FileTtsAdapterException) {
            if (e.errorCode == FileTtsAdapterErrorCode.PERMISSION_DENIED ||
                e.errorCode == FileTtsAdapterErrorCode.PERMISSION_REVOKED
            ) {
                DirectoryPermissionCheckResult.REVOKED
            } else {
                DirectoryPermissionCheckResult.TRANSIENT_ERROR
            }
        } catch (_: SecurityException) {
            DirectoryPermissionCheckResult.REVOKED
        } catch (_: Throwable) {
            DirectoryPermissionCheckResult.TRANSIENT_ERROR
        }
    }

    override fun releaseDirectoryPermission(treeRef: FileTtsTreeRef) {
        val treeUri = runCatching { parseTreeUri(treeRef.rawTreeUri) }.getOrNull() ?: return
        runCatching {
            resolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun listDirectChildren(
        treeRef: FileTtsTreeRef,
        maxChildren: Int
    ): FileTtsDirectoryListing = listDirectChildren(treeRef, maxChildren, cancellation = null)

    override fun listDirectChildren(
        treeRef: FileTtsTreeRef,
        maxChildren: Int,
        cancellation: FileTtsReadCancellation?
    ): FileTtsDirectoryListing {
        val safeMax = maxChildren.coerceAtLeast(1)
        val treeUri = parseTreeUri(treeRef.rawTreeUri)
        val childrenUri = buildChildrenUri(treeUri)
        val signal = toAndroidSignal(cancellation)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val results = ArrayList<FileTtsChildDocument>()
        var truncated = false
        try {
            resolver.query(childrenUri, projection, null, null, null, signal)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    if (cancellation?.isCancelled() == true) {
                        throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "枚举目录已取消")
                    }
                    if (results.size >= safeMax) {
                        truncated = true
                        break
                    }
                    val docId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getString(idIdx) else continue
                    if (docId.isNullOrBlank()) continue
                    val rawName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else ""
                    val mime = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) cursor.getString(mimeIdx) else null
                    val lastMod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    results.add(
                        FileTtsChildDocument(
                            documentId = docId,
                            displayName = rawName,
                            mimeType = mime,
                            lastModifiedMs = lastMod,
                            reportedSizeBytes = size,
                            isDirectory = isDir
                        )
                    )
                }
            } ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "目录提供方返回空查询结果",
                retryable = true
            )
        } catch (e: FileTtsAdapterException) {
            throw e
        } catch (_: OperationCanceledException) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "枚举绑定目录已取消")
        } catch (_: SecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "无权读取绑定目录内容"
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "枚举绑定目录失败",
                retryable = true
            )
        }
        return FileTtsDirectoryListing(results, truncated)
    }

    override fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String): FileTtsOpenedDocument =
        openChildDocument(treeRef, documentId, cancellation = null)

    override fun openChildDocument(
        treeRef: FileTtsTreeRef,
        documentId: String,
        cancellation: FileTtsReadCancellation?
    ): FileTtsOpenedDocument {
        if (documentId.isBlank()) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "子文档标识不能为空")
        }
        val treeUri = parseTreeUri(treeRef.rawTreeUri)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val signal = toAndroidSignal(cancellation)
        val meta = queryOpenableMetadata(docUri, signal)
        if (cancellation?.isCancelled() == true) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "打开绑定文档已取消")
        }
        val safeName = FileTtsSanitizer.sanitizeDisplayName(meta.displayName)
        val stream = try {
            resolver.openInputStream(docUri)
        } catch (_: OperationCanceledException) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "打开绑定文档已取消")
        } catch (_: SecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "无权读取绑定目录中的文档"
            )
        } catch (_: FileNotFoundException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "绑定目录中未找到目标文档"
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "打开绑定文档失败",
                retryable = true
            )
        } ?: throw FileTtsAdapterException(
            FileTtsAdapterErrorCode.EMPTY_RESULT,
            "文档提供方返回空输入流"
        )
        if (cancellation?.isCancelled() == true) {
            runCatching { stream.close() }
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "打开绑定文档已取消")
        }
        return FileTtsOpenedDocument(safeName, meta.reportedSizeBytes, stream)
    }

    private fun parseContentUri(rawUri: String): Uri {
        val uri = try {
            Uri.parse(rawUri)
        } catch (_: Throwable) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "文档 URI 格式非法")
        }
        if (uri == null || uri.scheme != "content") {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "仅接受 content:// 文档引用")
        }
        return uri
    }

    private fun parseTreeUri(rawTreeUri: String): Uri {
        val uri = parseContentUri(rawTreeUri)
        val isTree = try {
            DocumentsContract.isTreeUri(uri)
        } catch (_: Throwable) {
            false
        }
        if (!isTree) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "仅接受 SAF 目录树 URI")
        }
        return uri
    }

    private fun buildChildrenUri(treeUri: Uri): Uri =
        DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )

    /**
     * Returns `true` if persisted read grant exists, `false` if definitely absent, or `null` if
     * querying the system failed transiently (so ownership must be treated as unknown).
     */
    private fun hasPersistedReadGrantChecked(treeUri: Uri): Boolean? =
        try {
            resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
        } catch (_: Throwable) {
            null
        }

    private fun verifyDirectoryReadable(treeUri: Uri) {
        val childrenUri = buildChildrenUri(treeUri)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        try {
            resolver.query(childrenUri, projection, null, null, null)?.use { _ ->
                return
            } ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "目录提供方返回空结果",
                retryable = true
            )
        } catch (e: FileTtsAdapterException) {
            throw e
        } catch (_: SecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "目录读取权限已失效"
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "目录暂不可读",
                retryable = true
            )
        }
    }

    private fun queryOpenableMetadata(uri: Uri, signal: CancellationSignal?): OpenableMeta {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return try {
            resolver.query(uri, projection, null, null, null, signal)?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.EMPTY_RESULT,
                        "文档提供方返回空元数据"
                    )
                }
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                OpenableMeta(name, size)
            } ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.EMPTY_RESULT,
                "无法查询文档元数据"
            )
        } catch (e: FileTtsAdapterException) {
            throw e
        } catch (_: OperationCanceledException) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.CANCELLED, "查询文档元数据已取消")
        } catch (_: SecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PERMISSION_DENIED,
                "无权查询文档元数据"
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "查询文档元数据失败",
                retryable = true
            )
        }
    }

    private fun toAndroidSignal(cancellation: FileTtsReadCancellation?): CancellationSignal? {
        if (cancellation == null) return null
        val signal = CancellationSignal()
        cancellation.setOnCancelListener { signal.cancel() }
        return signal
    }

    private data class OpenableMeta(
        val displayName: String?,
        val reportedSizeBytes: Long?
    )
}

/**
 * Registers foreground-only `ContentObserver` hints for SAF directory trees.
 * Hints never directly mutate plugin state; the watcher always debounces and re-reads/digests.
 */
class AndroidSafChangeSignalFactory(context: Context) : FileTtsDevChangeSignalFactory {
    private val resolver = context.applicationContext.contentResolver
    private val lock = Any()
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var activeCount = 0

    override fun observeTree(treeRef: FileTtsTreeRef, onChanged: () -> Unit): FileTtsDevChangeSignal {
        val treeUri = Uri.parse(treeRef.rawTreeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val targetHandler = synchronized(lock) {
            val thread = handlerThread ?: HandlerThread("file-tts-saf-observer").also {
                it.isDaemon = true
                it.start()
                handlerThread = it
                handler = Handler(it.looper)
            }
            activeCount++
            handler ?: Handler(thread.looper).also { handler = it }
        }
        val closed = AtomicBoolean(false)
        val observer = object : ContentObserver(targetHandler) {
            override fun onChange(selfChange: Boolean) {
                if (!closed.get()) {
                    onChanged()
                }
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (!closed.get()) {
                    onChanged()
                }
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(childrenUri, false, observer)
            true
        }.getOrDefault(false)
        return object : FileTtsDevChangeSignal {
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                if (registered) {
                    runCatching { resolver.unregisterContentObserver(observer) }
                }
                synchronized(lock) {
                    activeCount = (activeCount - 1).coerceAtLeast(0)
                    if (activeCount == 0) {
                        handlerThread?.quitSafely()
                        handlerThread = null
                        handler = null
                    }
                }
            }
        }
    }

    override fun shutdown() {
        synchronized(lock) {
            activeCount = 0
            handlerThread?.quitSafely()
            handlerThread = null
            handler = null
        }
    }
}
