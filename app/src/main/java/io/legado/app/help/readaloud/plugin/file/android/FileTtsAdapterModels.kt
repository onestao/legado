package io.legado.app.help.readaloud.plugin.file.android

import io.legado.app.help.readaloud.plugin.file.FileTtsIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginException
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.FileTtsStoragePort
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Typed error codes surfaced by the G3B Android adapter layer.
 * Never include raw URIs, authorization tokens, manifest bodies, or credential values in messages.
 */
enum class FileTtsAdapterErrorCode {
    CLOSED,
    MAIN_THREAD_FORBIDDEN,
    WRITER_LOCK_CONFLICT,
    CANCELLED,
    PERMISSION_DENIED,
    PROVIDER_UNAVAILABLE,
    EMPTY_RESULT,
    INVALID_URI,
    UNSUPPORTED_EXTENSION,
    EXPIRED_PREFLIGHT,
    SECRET_KEY_UNAVAILABLE,
    SECRET_KEY_INVALIDATED,
    SECRET_SLOT_MISSING,
    SECRET_SLOT_ALREADY_EXISTS,
    SECRET_CIPHERTEXT_CORRUPTED,
    SECRET_QUOTA_EXCEEDED,
    INVALID_SLOT_REF,
    STALE_SECRET_EXPECTATION,
    STALE_KEY_RESET,
    KEY_NOT_INVALIDATED,
    INVALID_CANDIDATE,
    BINDING_PERSISTENCE_FAILED,
    PERMISSION_REVOKED,
    DOCUMENT_IDENTITY_CHANGED,
    ROLLED_BACK_HOLD,
    UNSUPPORTED_SOURCE
}

/**
 * Sanitized adapter exception. Deliberately drops raw platform causes (`cause = null`) so
 * stack-chained URI strings, keystore internals, or provider payloads cannot leak.
 */
open class FileTtsAdapterException(
    val errorCode: FileTtsAdapterErrorCode,
    message: String,
    retryable: Boolean = false
) : FileTtsPluginException(message, cause = null, retryable = retryable)

/**
 * Raised when binding persistence fails. When [committedPluginState] is non-null, the plugin
 * repository commit already succeeded while the dev binding file did not; callers must reflect
 * both states accurately and keep auto-reload paused.
 */
class FileTtsBindingPersistenceException(
    val committedPluginState: FileTtsPluginRecordState?,
    message: String
) : FileTtsAdapterException(FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED, message)

/**
 * One-shot generation-bound token issued only when a plugin diagnosis confirms the shared
 * Android Keystore key is permanently invalidated. Prevents a stale confirmation from resetting
 * a key that was already restored by another plugin recovery.
 */
data class FileTtsKeyResetToken(val keyGeneration: Long) {
    override fun toString(): String = "FileTtsKeyResetToken(keyGeneration=$keyGeneration)"
}

enum class DirectoryPermissionCheckResult {
    GRANTED,
    REVOKED,
    TRANSIENT_ERROR
}

object FileTtsSanitizer {
    private val URI_SCHEME_REGEX = Regex("""(?i)\b(?:content|file|https?|ftp)://\S+""")
    private val BEARER_REGEX = Regex("""(?i)\bbearer\s+\S+""")
    private val QUERY_SECRET_REGEX = Regex("""(?i)(?:token|key|secret|password|auth|sig|signature)=[^&\s]+""")
    private val CONTROL_CHARS_REGEX = Regex("""[\u0000-\u001F\u007F]""")
    private val TEMP_SUFFIXES = listOf(".tmp", ".swp", ".swo", ".bak", ".part", ".crdownload", "~")

    private const val MAX_DISPLAY_NAME_LENGTH = 128

    /**
     * Extracts a safe basename suitable only for display and extension validation.
     * Never use the returned string to construct a local filesystem path.
     */
    fun sanitizeDisplayName(rawName: String?): String {
        if (rawName.isNullOrBlank()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.EMPTY_RESULT,
                "外部文档缺少有效文件名"
            )
        }
        val strippedQuery = rawName.substringBefore('?').substringBefore('#')
        val normalizedSlashes = strippedQuery.replace('\\', '/')
        val basename = normalizedSlashes.substringAfterLast('/').trim()
        val cleaned = CONTROL_CHARS_REGEX.replace(basename, "").trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.UNSUPPORTED_EXTENSION,
                "外部文档名称无效"
            )
        }
        if (cleaned.length > MAX_DISPLAY_NAME_LENGTH) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.UNSUPPORTED_EXTENSION,
                "外部文档名称过长（上限 $MAX_DISPLAY_NAME_LENGTH 字符）"
            )
        }
        val lower = cleaned.lowercase()
        if (!lower.endsWith(".json") && !lower.endsWith(".ltp")) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.UNSUPPORTED_EXTENSION,
                "仅支持导入 .json 或 .ltp 文件插件"
            )
        }
        return cleaned
    }

    /**
     * Best-effort sanitization of display name without enforcing extension (used for directory scan UI/comparison).
     */
    fun sanitizeDisplayNameOrNull(rawName: String?): String? {
        if (rawName.isNullOrBlank()) return null
        val strippedQuery = rawName.substringBefore('?').substringBefore('#')
        val basename = strippedQuery.replace('\\', '/').substringAfterLast('/').trim()
        val cleaned = CONTROL_CHARS_REGEX.replace(basename, "").trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == ".." || cleaned.length > MAX_DISPLAY_NAME_LENGTH) {
            return null
        }
        return cleaned
    }

    fun isEditorTempOrHiddenFile(name: String): Boolean {
        if (name.startsWith('.')) return true
        val lower = name.lowercase()
        return TEMP_SUFFIXES.any { lower.endsWith(it) }
    }

    fun redactSensitive(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var result = URI_SCHEME_REGEX.replace(text, "<uri>")
        result = BEARER_REGEX.replace(result, "Bearer [REDACTED]")
        result = QUERY_SECRET_REGEX.replace(result, "[REDACTED_PARAM]")
        result = CONTROL_CHARS_REGEX.replace(result, " ")
        return result.trim()
    }

    /**
     * Classifies a G2/G3A [FileTtsPluginException] into a closed whitelist of fixed safe messages
     * so untrusted manifest key names, template fragments, or parser payloads can never leak
     * through exception messages, diagnostics, or stack traces.
     */
    fun sanitizePluginException(
        e: FileTtsPluginException,
        fallback: String
    ): FileTtsPluginException {
        if (e is FileTtsAdapterException) return e
        val raw = e.message.orEmpty()
        val fixedLocation = when {
            raw.contains("request.headers") -> "request.headers"
            raw.contains("request.jsonBody") -> "request.jsonBody"
            raw.contains("request.query") -> "request.query"
            raw.contains("request.url") -> "request.url"
            raw.contains("network.allowedTargets") -> "network.allowedTargets"
            raw.contains("configFields") -> "configFields"
            raw.contains("speakers") -> "speakers"
            raw.contains("response") -> "response"
            raw.contains("engine") -> "engine"
            else -> null
        }
        val classified = when {
            raw.contains("重复键") -> "清单 JSON 存在重复键"
            raw.contains("语法非法") || raw.contains("结构非法") ||
                raw.contains("嵌套深度") || raw.contains("非有限数值") ||
                raw.contains("尾部") || raw.contains("顶层") -> "清单 JSON 格式非法"
            raw.contains("未知字段") || raw.contains("未支持的字段") ->
                if (fixedLocation != null) "$fixedLocation 包含未支持的字段" else "清单包含未支持的字段"
            raw.contains("仅允许在 request.headers 中引用") ->
                "凭据配置项仅允许在 request.headers 中引用"
            raw.contains("模板变量") || raw.contains("占位符") ->
                if (fixedLocation != null) "$fixedLocation 包含未授权或未知的模板变量" else "清单模板包含未授权或未知的变量"
            raw.contains("未在 configFields 声明") ->
                if (fixedLocation != null) "$fixedLocation 引用了未声明的配置项" else "清单引用了未声明的配置项"
            raw.contains("allowedTargets") || raw.contains("HTTPS") || raw.contains("目标") ||
                raw.contains("origin", ignoreCase = true) -> "清单网络目标配置非法"
            raw.contains("response.format") || raw.contains("PCM16 WAV") ->
                "清单响应格式不受支持（仅支持 PCM16 WAV）"
            raw.contains("schemaVersion") || raw.contains("runtime") ->
                "清单协议版本或运行时不受支持"
            raw.contains("pluginId") || raw.contains("engine") ->
                "清单插件或引擎标识非法"
            raw.contains("speaker", ignoreCase = true) || raw.contains("音色") ->
                "清单音色配置非法"
            raw.contains("configField", ignoreCase = true) || raw.contains("defaultValue") ||
                raw.contains("SECRET") -> "清单配置字段定义非法"
            raw.contains("上限") || raw.contains("ZIP") || raw.contains(".ltp") ||
                raw.contains("超过") || raw.contains("嵌套压缩") -> "插件包结构或大小超出安全限制"
            raw.contains("重新授权") -> "此次导入需要明确重新授权"
            raw.contains("预检令牌") || raw.contains("令牌不存在") -> "预检令牌无效或已过期"
            raw.contains("仓库已关闭") -> "文件插件仓库已关闭"
            else -> fallback
        }
        return FileTtsPluginException(classified, cause = null, retryable = e.retryable)
    }

    fun hashOpaqueRef(raw: String): String =
        FileTtsIdentity.sha256Hex(raw.toByteArray(Charsets.UTF_8)).take(12)

    fun requireOffMainThread(isMainThread: () -> Boolean, operation: String) {
        if (isMainThread()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.MAIN_THREAD_FORBIDDEN,
                "禁止在主线程执行 $operation"
            )
        }
    }
}

/**
 * Isolated private directory layout under the app's no-backup directory.
 * Each domain (`repo`, `secrets`, `dev-bindings`) owns its own cleanup scope.
 */
class FileTtsStorageLayout(val baseRootDir: File) {
    val writerLockFile: File = File(baseRootDir, WRITER_LOCK_FILE_NAME)
    val repoDir: File = File(baseRootDir, REPO_DIR_NAME)
    val secretsDir: File = File(baseRootDir, SECRETS_DIR_NAME)
    val devBindingsDir: File = File(baseRootDir, DEV_BINDINGS_DIR_NAME)

    companion object {
        const val DEFAULT_NO_BACKUP_SUBDIR = "legado-tts-file-v1"
        const val WRITER_LOCK_FILE_NAME = "writer.lock"
        const val REPO_DIR_NAME = "repo"
        const val SECRETS_DIR_NAME = "secrets"
        const val DEV_BINDINGS_DIR_NAME = "dev-bindings"
    }
}

/**
 * Enforces a single active writer per canonical private root directory across both threads in
 * the same process and separate OS processes. Must be acquired BEFORE creating repository,
 * secret store, or dev binding store so a conflicting instance never clears another's staging or files.
 */
class FileTtsRootWriterLease private constructor(
    private val canonicalKey: String,
    private val lockFileHandle: RandomAccessFile,
    private val channel: FileChannel,
    private val fileLock: FileLock
) : Closeable {
    private val released = AtomicBoolean(false)

    fun isReleased(): Boolean = released.get()

    override fun close() {
        release()
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        try {
            runCatching { beforeReleaseHookForTest?.invoke() }
            runCatching {
                if (fileLock.isValid) {
                    fileLock.release()
                }
            }
            runCatching { channel.close() }
            runCatching { lockFileHandle.close() }
        } finally {
            ACTIVE_ROOT_KEYS.remove(canonicalKey, this)
        }
    }

    override fun toString(): String =
        "FileTtsRootWriterLease(rootHash=${FileTtsSanitizer.hashOpaqueRef(canonicalKey)}, released=${released.get()})"

    companion object {
        private val ACTIVE_ROOT_KEYS = ConcurrentHashMap<String, FileTtsRootWriterLease>()
        @Volatile internal var beforeReleaseHookForTest: (() -> Unit)? = null

        fun acquire(baseRootDir: File): FileTtsRootWriterLease {
            if (!baseRootDir.exists() && !baseRootDir.mkdirs() && !baseRootDir.isDirectory) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "无法创建插件私有根目录"
                )
            }
            if (!baseRootDir.isDirectory) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "插件私有根目录路径不是目录"
                )
            }
            val canonicalRoot = try {
                baseRootDir.canonicalFile
            } catch (_: IOException) {
                baseRootDir.absoluteFile
            }
            val key = canonicalRoot.absolutePath
            val lockFile = File(canonicalRoot, FileTtsStorageLayout.WRITER_LOCK_FILE_NAME)

            val raf: RandomAccessFile
            val channel: FileChannel
            val fileLock: FileLock
            synchronized(ACTIVE_ROOT_KEYS) {
                if (ACTIVE_ROOT_KEYS.containsKey(key)) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT,
                        "同一私有根目录已有活动写入者，拒绝重复打开"
                    )
                }
                raf = try {
                    RandomAccessFile(lockFile, "rw")
                } catch (_: IOException) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT,
                        "无法打开根目录写锁文件"
                    )
                }
                channel = raf.channel
                fileLock = try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    runCatching { channel.close() }
                    runCatching { raf.close() }
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT,
                        "同一私有根目录写锁已被占用"
                    )
                } catch (_: IOException) {
                    runCatching { channel.close() }
                    runCatching { raf.close() }
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT,
                        "获取根目录写锁失败"
                    )
                } ?: run {
                    runCatching { channel.close() }
                    runCatching { raf.close() }
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.WRITER_LOCK_CONFLICT,
                        "另一进程已持有该私有根目录的写锁"
                    )
                }
                val lease = FileTtsRootWriterLease(key, raf, channel, fileLock)
                ACTIVE_ROOT_KEYS[key] = lease
                return lease
            }
        }
    }
}

/**
 * Coordinates graceful close and guarantees [lease] is never released while any guarded write or
 * storage commit is still executing. Reentrant on the same thread so nested calls (e.g., repository
 * -> storage port) do not self-deadlock or double-count against closing.
 */
internal class FileTtsWriterGate(private val lease: FileTtsRootWriterLease) {
    private val closed = AtomicBoolean(false)
    private val releasePending = AtomicBoolean(false)
    private val leaseReleaseStarted = AtomicBoolean(false)
    private val leaseReleased = AtomicBoolean(false)
    private val activeWriters = AtomicInteger(0)
    private val threadDepth = ThreadLocal<Int>()
    private val cleanupTicketDepth = ThreadLocal<Int>()
    private val cleanupNestedWriteDepth = ThreadLocal<Int>()
    private val drainLock = ReentrantLock()
    private val drainCondition = drainLock.newCondition()
    private val beforeLeaseReleaseHook = AtomicReference<(() -> Unit)?>(null)

    fun setBeforeLeaseReleaseHook(hook: () -> Unit) {
        beforeLeaseReleaseHook.set(hook)
    }

    internal class CleanupTicket internal constructor(private val gate: FileTtsWriterGate) {
        private val released = AtomicBoolean(false)

        inline fun <T> useForCleanup(block: () -> T): T {
            check(!released.get()) { "CleanupTicket already released" }
            gate.enterCleanupScope()
            try {
                return block()
            } finally {
                gate.exitCleanupScope()
            }
        }

        fun release() {
            if (released.compareAndSet(false, true)) {
                gate.decrementActiveAndMaybeRelease()
            }
        }
    }

    internal fun enterCleanupScope() {
        cleanupTicketDepth.set((cleanupTicketDepth.get() ?: 0) + 1)
    }

    internal fun exitCleanupScope() {
        val next = (cleanupTicketDepth.get() ?: 0) - 1
        if (next <= 0) {
            cleanupTicketDepth.remove()
        } else {
            cleanupTicketDepth.set(next)
        }
    }

    fun isClosed(): Boolean = closed.get()

    fun isLeaseReleased(): Boolean = leaseReleased.get()

    /**
     * Immediately rejects new guarded writes without releasing [lease].
     */
    fun markClosing() {
        closed.set(true)
    }

    /**
     * Acquires a hold preventing [lease] release for async cleanup started while open.
     * Returns `null` if the gate is already closing/closed.
     */
    fun acquireCleanupTicketIfOpen(): CleanupTicket? {
        if (closed.get()) return null
        activeWriters.incrementAndGet()
        if (closed.get()) {
            decrementActiveAndMaybeRelease()
            return null
        }
        return CleanupTicket(this)
    }

    /**
     * Acquires a hold unconditionally during close orchestration (before [beginClose]) so async
     * close cleanup running off the main thread keeps [lease] held until finished.
     */
    fun acquireCloseCleanupTicket(): CleanupTicket {
        activeWriters.incrementAndGet()
        return CleanupTicket(this)
    }

    inline fun <T> withWriteGuard(operation: String, block: () -> T): T {
        enterWrite(operation)
        try {
            return block()
        } finally {
            exitWrite()
        }
    }

    fun enterWrite(operation: String) {
        val currentDepth = threadDepth.get() ?: 0
        if (currentDepth > 0) {
            threadDepth.set(currentDepth + 1)
            return
        }
        // A thread holding an active CleanupTicket is already counted in activeWriters so the
        // lease cannot be released while cleanup persists binding ownership updates.
        if ((cleanupTicketDepth.get() ?: 0) > 0) {
            cleanupNestedWriteDepth.set((cleanupNestedWriteDepth.get() ?: 0) + 1)
            return
        }
        if (closed.get()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CLOSED,
                "文件插件网关已关闭，拒绝$operation"
            )
        }
        activeWriters.incrementAndGet()
        if (closed.get()) {
            decrementActiveAndMaybeRelease()
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CLOSED,
                "文件插件网关已关闭，拒绝$operation"
            )
        }
        threadDepth.set(1)
    }

    fun exitWrite() {
        val currentDepth = threadDepth.get() ?: 0
        if (currentDepth > 0) {
            if (currentDepth <= 1) {
                threadDepth.remove()
                decrementActiveAndMaybeRelease()
            } else {
                threadDepth.set(currentDepth - 1)
            }
            return
        }
        val nestedCleanup = cleanupNestedWriteDepth.get() ?: 0
        if (nestedCleanup <= 1) {
            cleanupNestedWriteDepth.remove()
        } else {
            cleanupNestedWriteDepth.set(nestedCleanup - 1)
        }
    }

    /**
     * Marks the gate permanently closed and waits up to [drainTimeoutMs] for in-flight writers
     * and the actual [lease] release to finish when safe to do so (off main thread and not
     * invoked reentrantly from inside a writer).
     *
     * If a writer is still blocked when timeout expires (or called on main thread / reentrantly),
     * returns WITHOUT releasing [lease]; the last exiting writer releases [lease] automatically.
     */
    fun beginClose(drainTimeoutMs: Long, isMainThread: Boolean) {
        closed.set(true)
        releasePending.set(true)
        val insideWriter = (threadDepth.get() ?: 0) > 0 || (cleanupTicketDepth.get() ?: 0) > 0
        if (activeWriters.get() == 0) {
            tryReleaseLease()
            if (leaseReleased.get() || isMainThread || insideWriter || drainTimeoutMs <= 0L) {
                return
            }
            awaitLeaseReleased(drainTimeoutMs)
            return
        }
        if (isMainThread || insideWriter || drainTimeoutMs <= 0L) {
            return
        }
        var remainingNs = drainTimeoutMs * 1_000_000L
        drainLock.withLock {
            while ((activeWriters.get() > 0 || !leaseReleased.get()) && remainingNs > 0L) {
                if (activeWriters.get() == 0 && !leaseReleaseStarted.get()) {
                    break
                }
                try {
                    remainingNs = drainCondition.awaitNanos(remainingNs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        if (activeWriters.get() == 0) {
            tryReleaseLease()
        }
        if (!leaseReleased.get() && remainingNs > 0L) {
            drainLock.withLock {
                while (!leaseReleased.get() && remainingNs > 0L) {
                    try {
                        remainingNs = drainCondition.awaitNanos(remainingNs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
        }
    }

    fun awaitLeaseReleased(timeoutMs: Long): Boolean {
        if (leaseReleased.get()) return true
        var remainingNs = timeoutMs.coerceAtLeast(0L) * 1_000_000L
        drainLock.withLock {
            while (!leaseReleased.get() && remainingNs > 0L) {
                try {
                    remainingNs = drainCondition.awaitNanos(remainingNs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return leaseReleased.get()
                }
            }
        }
        return leaseReleased.get()
    }

    private fun decrementActiveAndMaybeRelease() {
        val remaining = activeWriters.decrementAndGet()
        if (remaining == 0) {
            if (releasePending.get()) {
                tryReleaseLease()
            }
            drainLock.withLock {
                drainCondition.signalAll()
            }
        }
    }

    private fun tryReleaseLease() {
        if (activeWriters.get() != 0) return
        if (leaseReleaseStarted.compareAndSet(false, true)) {
            try {
                runCatching { beforeLeaseReleaseHook.getAndSet(null)?.invoke() }
                lease.release()
            } finally {
                // Only publish leaseReleased AFTER fileLock release and ACTIVE_ROOT_KEYS removal.
                leaseReleased.set(true)
                drainLock.withLock {
                    drainCondition.signalAll()
                }
            }
        }
    }
}

/**
 * Thread-safe cooperative cancellation token for SAF queries and document stream reads.
 */
class FileTtsReadCancellation {
    private val cancelled = AtomicBoolean(false)
    private val lock = Any()
    private val listeners = ArrayList<() -> Unit>()

    fun isCancelled(): Boolean = cancelled.get()

    internal fun markCancelledAndTakeListeners(): List<() -> Unit> =
        synchronized(lock) {
            if (!cancelled.compareAndSet(false, true)) return emptyList()
            val snapshot = listeners.toList()
            listeners.clear()
            snapshot
        }

    fun cancel() {
        val snapshot = markCancelledAndTakeListeners()
        for (listener in snapshot) {
            runCatching { listener() }
        }
    }

    fun setOnCancelListener(listener: () -> Unit) {
        val invokeNow = synchronized(lock) {
            if (cancelled.get()) {
                true
            } else {
                listeners.add(listener)
                false
            }
        }
        if (invokeNow) {
            runCatching { listener() }
        }
    }
}

/**
 * Strictly bounded off-thread dispatcher separating provider cancel callbacks from cooperative
 * stream closes. Reserves global queue permits BEFORE starting external reads so accepted
 * operations never drop cleanup tasks under cross-instance backpressure, and coalesces queued
 * stream-close tasks once the reading thread finishes closing on its own.
 */
internal class BoundedCancelDispatcher(
    val maxCancelThreads: Int = DEFAULT_MAX_CANCEL_THREADS,
    val cancelQueueCapacity: Int = DEFAULT_MAX_CANCEL_QUEUE_CAPACITY,
    val maxStreamCloseThreads: Int = DEFAULT_MAX_STREAM_CLOSE_THREADS,
    val streamCloseQueueCapacity: Int = DEFAULT_MAX_STREAM_CLOSE_QUEUE_CAPACITY
) {
    private val cancelThreadSeq = AtomicInteger(0)
    private val closeThreadSeq = AtomicInteger(0)
    private val rejectedCount = AtomicLong(0L)
    // Semaphore capacities strictly equal queue capacities (<= threads + queue) so reserved tasks
    // stay within pool bounds and are released only after execution finishes or removal succeeds.
    private val cancelPermits = Semaphore(cancelQueueCapacity)
    private val streamClosePermits = Semaphore(streamCloseQueueCapacity)

    private val cancelExecutor = ThreadPoolExecutor(
        maxCancelThreads,
        maxCancelThreads,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(cancelQueueCapacity),
        { runnable ->
            Thread(runnable, "file-tts-cancel-${cancelThreadSeq.incrementAndGet()}").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    private val streamCloseExecutor = ThreadPoolExecutor(
        maxStreamCloseThreads,
        maxStreamCloseThreads,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(streamCloseQueueCapacity),
        { runnable ->
            Thread(runnable, "file-tts-stream-close-${closeThreadSeq.incrementAndGet()}").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    fun rejectedDispatchCount(): Long = rejectedCount.get()

    fun availableCancelPermits(): Int = cancelPermits.availablePermits()

    fun availableStreamClosePermits(): Int = streamClosePermits.availablePermits()

    /**
     * Atomically reserves one cancel slot and one stream-close slot from the global dispatcher
     * before an operation opens any external provider resource. Returns `null` when saturated.
     */
    fun tryReserveOperation(): OperationCleanupReservation? {
        if (!cancelPermits.tryAcquire()) return null
        if (!streamClosePermits.tryAcquire()) {
            cancelPermits.release()
            return null
        }
        return OperationCleanupReservation(this)
    }

    fun dispatchCancel(cancellation: FileTtsReadCancellation): Boolean {
        val listeners = cancellation.markCancelledAndTakeListeners()
        return dispatchListeners(listeners)
    }

    fun dispatchListeners(listeners: List<() -> Unit>): Boolean {
        if (listeners.isEmpty()) return true
        var allAccepted = true
        for (listener in listeners) {
            if (!cancelPermits.tryAcquire()) {
                rejectedCount.incrementAndGet()
                allAccepted = false
                continue
            }
            try {
                cancelExecutor.execute {
                    try {
                        runCatching { listener() }
                    } finally {
                        cancelPermits.release()
                    }
                }
            } catch (_: RejectedExecutionException) {
                cancelPermits.release()
                rejectedCount.incrementAndGet()
                allAccepted = false
            }
        }
        return allAccepted
    }

    fun dispatchStreamClose(task: () -> Unit): Boolean {
        if (!streamClosePermits.tryAcquire()) {
            rejectedCount.incrementAndGet()
            return false
        }
        return try {
            streamCloseExecutor.execute {
                try {
                    runCatching { task() }
                } finally {
                    streamClosePermits.release()
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            streamClosePermits.release()
            rejectedCount.incrementAndGet()
            false
        }
    }

    internal fun shutdownNowForTest() {
        cancelExecutor.shutdownNow()
        streamCloseExecutor.shutdownNow()
    }

    /**
     * Pre-reserved single-use cleanup capacity owned by one in-flight SAF import/preview/scan.
     */
    internal class OperationCleanupReservation internal constructor(
        private val owner: BoundedCancelDispatcher
    ) {
        private val cancelSubmitted = AtomicBoolean(false)
        private val cancelPermitReleased = AtomicBoolean(false)
        private val closeSubmitted = AtomicBoolean(false)
        private val closePermitReleased = AtomicBoolean(false)
        private val closeAlreadyCompleted = AtomicBoolean(false)
        private val queuedCloseRunnable = AtomicReference<Runnable?>(null)

        private fun releaseCancelPermitOnce() {
            if (cancelPermitReleased.compareAndSet(false, true)) {
                owner.cancelPermits.release()
            }
        }

        private fun releaseClosePermitOnce() {
            if (closePermitReleased.compareAndSet(false, true)) {
                owner.streamClosePermits.release()
            }
        }

        fun dispatchCancel(cancellation: FileTtsReadCancellation): Boolean {
            if (!cancelSubmitted.compareAndSet(false, true)) return true
            val listeners = cancellation.markCancelledAndTakeListeners()
            if (listeners.isEmpty()) {
                releaseCancelPermitOnce()
                return true
            }
            return try {
                owner.cancelExecutor.execute {
                    try {
                        for (listener in listeners) {
                            runCatching { listener() }
                        }
                    } finally {
                        releaseCancelPermitOnce()
                    }
                }
                true
            } catch (_: RejectedExecutionException) {
                owner.rejectedCount.incrementAndGet()
                releaseCancelPermitOnce()
                false
            }
        }

        fun dispatchStreamClose(closeAction: () -> Unit): Boolean {
            if (!closeSubmitted.compareAndSet(false, true)) return true
            if (closeAlreadyCompleted.get()) {
                releaseClosePermitOnce()
                return true
            }
            val task = Runnable {
                try {
                    if (!closeAlreadyCompleted.get()) {
                        runCatching { closeAction() }
                    }
                } finally {
                    queuedCloseRunnable.set(null)
                    releaseClosePermitOnce()
                }
            }
            queuedCloseRunnable.set(task)
            return try {
                owner.streamCloseExecutor.execute(task)
                // Coalesce immediately if the reading thread finished closing during enqueue.
                if (closeAlreadyCompleted.get() && owner.streamCloseExecutor.remove(task)) {
                    queuedCloseRunnable.compareAndSet(task, null)
                    releaseClosePermitOnce()
                }
                true
            } catch (_: RejectedExecutionException) {
                queuedCloseRunnable.compareAndSet(task, null)
                owner.rejectedCount.incrementAndGet()
                releaseClosePermitOnce()
                false
            }
        }

        fun onStreamClosedOnCallerThread() {
            closeAlreadyCompleted.set(true)
            val queued = queuedCloseRunnable.get()
            if (queued != null && owner.streamCloseExecutor.remove(queued)) {
                queuedCloseRunnable.compareAndSet(queued, null)
                releaseClosePermitOnce()
                return
            }
            if (closeSubmitted.compareAndSet(false, true)) {
                releaseClosePermitOnce()
            }
        }

        fun releaseUnused() {
            if (cancelSubmitted.compareAndSet(false, true)) {
                releaseCancelPermitOnce()
            }
            onStreamClosedOnCallerThread()
        }
    }

    companion object {
        const val DEFAULT_MAX_CANCEL_THREADS = 8
        const val DEFAULT_MAX_CANCEL_QUEUE_CAPACITY = 128
        const val DEFAULT_MAX_STREAM_CLOSE_THREADS = 4
        const val DEFAULT_MAX_STREAM_CLOSE_QUEUE_CAPACITY = 64
    }
}

internal object FileTtsCancelDispatcher {
    const val MAX_CANCEL_THREADS = BoundedCancelDispatcher.DEFAULT_MAX_CANCEL_THREADS
    const val MAX_CANCEL_QUEUE_CAPACITY = BoundedCancelDispatcher.DEFAULT_MAX_CANCEL_QUEUE_CAPACITY
    const val MAX_STREAM_CLOSE_THREADS = BoundedCancelDispatcher.DEFAULT_MAX_STREAM_CLOSE_THREADS
    const val MAX_STREAM_CLOSE_QUEUE_CAPACITY = BoundedCancelDispatcher.DEFAULT_MAX_STREAM_CLOSE_QUEUE_CAPACITY

    private val defaultDelegate = BoundedCancelDispatcher()
    @Volatile private var activeDelegate: BoundedCancelDispatcher = defaultDelegate

    internal fun withDelegateForTest(custom: BoundedCancelDispatcher, block: () -> Unit) {
        val prev = activeDelegate
        activeDelegate = custom
        try {
            block()
        } finally {
            activeDelegate = prev
            custom.shutdownNowForTest()
        }
    }

    fun rejectedDispatchCount(): Long = activeDelegate.rejectedDispatchCount()

    fun tryReserveOperation(): BoundedCancelDispatcher.OperationCleanupReservation? =
        activeDelegate.tryReserveOperation()

    fun dispatchCancel(cancellation: FileTtsReadCancellation): Boolean =
        activeDelegate.dispatchCancel(cancellation)

    fun dispatchListeners(listeners: List<() -> Unit>): Boolean =
        activeDelegate.dispatchListeners(listeners)

    fun dispatchStreamClose(task: () -> Unit): Boolean =
        activeDelegate.dispatchStreamClose(task)

    fun dispatch(task: () -> Unit): Boolean = dispatchStreamClose(task)
}

/**
 * Wraps [FileTtsStoragePort] so every mutating filesystem call runs inside [gate].
 * Guarantees no late repository/secret/binding write can touch disk after close, and keeps the
 * root writer lease held while any already-entered commit is in flight.
 */
internal class FencedFileTtsStoragePort(
    private val delegate: FileTtsStoragePort,
    private val gate: FileTtsWriterGate,
    stagingDir: File? = null
) : FileTtsStoragePort {

    private val trackedStagingDir: File? = stagingDir?.absoluteFile
    private val liveStagingFiles = ConcurrentHashMap.newKeySet<File>()

    private fun isOwnedStagingPkg(file: File): Boolean =
        trackedStagingDir != null &&
            file.parentFile?.absoluteFile == trackedStagingDir &&
            file.name.endsWith(".pkg")

    override fun ensureDir(dir: File) {
        if (dir.isDirectory) return
        gate.withWriteGuard("创建目录") { delegate.ensureDir(dir) }
    }

    override fun readBytes(file: File, maxBytes: Int): ByteArray =
        delegate.readBytes(file, maxBytes)

    override fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String) {
        gate.withWriteGuard("原子写入文件") {
            delegate.writeAtomic(target, bytes, expectedSha256)
            if (isOwnedStagingPkg(target)) {
                val normalized = target.absoluteFile
                liveStagingFiles.add(normalized)
                // Dekker barrier with gate.markClosing(): if close() already started while this
                // staging write was in flight, delete the staged .pkg immediately while this thread
                // still holds the write guard (and thus the root writer lease).
                if (gate.isClosed()) {
                    liveStagingFiles.remove(normalized)
                    runCatching { delegate.deleteIfExists(normalized) }
                }
            }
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
    ) {
        gate.withWriteGuard("提交索引") {
            delegate.commitIndexAtomic(
                indexFile,
                mirrorFile,
                ledgerFile,
                indexBytes,
                indexSha256,
                ledgerBytes,
                ledgerSha256
            )
        }
    }

    override fun deleteIfExists(file: File) {
        gate.withWriteGuard("删除文件") {
            delegate.deleteIfExists(file)
            if (isOwnedStagingPkg(file)) {
                liveStagingFiles.remove(file.absoluteFile)
            }
        }
    }

    /**
     * Best-effort deletion of all owned `.pkg` files written by this instance into `stagingDir`.
     * Must only be invoked off-main-thread while holding a valid close cleanup ticket.
     */
    fun deleteTrackedStagingFiles() {
        for (file in liveStagingFiles.toList()) {
            if (liveStagingFiles.remove(file)) {
                runCatching { delegate.deleteIfExists(file) }
            }
        }
    }

    override fun deleteDirRecursively(dir: File) {
        gate.withWriteGuard("删除目录") { delegate.deleteDirRecursively(dir) }
    }

    override fun listFiles(dir: File): List<File> =
        delegate.listFiles(dir)
}

interface FileTtsClock {
    fun nowMs(): Long
}

class SystemFileTtsClock : FileTtsClock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

interface FileTtsCancellable {
    fun cancel()
}

interface FileTtsTaskScheduler {
    fun schedule(delayMs: Long, task: Runnable): FileTtsCancellable
    fun submit(task: Runnable): FileTtsCancellable
    fun shutdown()
}

/**
 * Opaque wrapper for a user-selected `content://` document URI.
 * `toString()` never reveals the underlying URI.
 */
class FileTtsDocumentRef(val rawUri: String) {
    init {
        if (rawUri.isBlank()) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "文档引用不能为空")
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is FileTtsDocumentRef && rawUri == other.rawUri)

    override fun hashCode(): Int = rawUri.hashCode()

    override fun toString(): String =
        "FileTtsDocumentRef(hash=${FileTtsSanitizer.hashOpaqueRef(rawUri)})"
}

/**
 * Opaque wrapper for a user-selected SAF directory tree URI.
 * `toString()` never reveals the underlying URI.
 */
class FileTtsTreeRef(val rawTreeUri: String) {
    init {
        if (rawTreeUri.isBlank()) {
            throw FileTtsAdapterException(FileTtsAdapterErrorCode.INVALID_URI, "目录引用不能为空")
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is FileTtsTreeRef && rawTreeUri == other.rawTreeUri)

    override fun hashCode(): Int = rawTreeUri.hashCode()

    override fun toString(): String =
        "FileTtsTreeRef(hash=${FileTtsSanitizer.hashOpaqueRef(rawTreeUri)})"
}

enum class DevPermissionMode {
    PERSISTABLE,
    TEMPORARY
}

data class FileTtsDirectoryPermissionGrant(
    val treeRef: FileTtsTreeRef,
    val mode: DevPermissionMode,
    val ownsPersistableGrant: Boolean
) {
    override fun toString(): String =
        "FileTtsDirectoryPermissionGrant(tree=${treeRef}, mode=$mode, owns=$ownsPersistableGrant)"
}

class FileTtsOpenedDocument(
    val displayName: String,
    val reportedSizeBytes: Long?,
    val inputStream: InputStream
) : Closeable {
    override fun close() {
        runCatching { inputStream.close() }
    }

    override fun toString(): String =
        "FileTtsOpenedDocument(name=$displayName, reportedSizeBytes=$reportedSizeBytes)"
}

data class FileTtsChildDocument(
    val documentId: String,
    val displayName: String,
    val mimeType: String?,
    val lastModifiedMs: Long?,
    val reportedSizeBytes: Long?,
    val isDirectory: Boolean
) {
    override fun toString(): String =
        "FileTtsChildDocument(idHash=${FileTtsSanitizer.hashOpaqueRef(documentId)}, name=$displayName, dir=$isDirectory, size=$reportedSizeBytes)"
}

data class FileTtsDirectoryListing(
    val children: List<FileTtsChildDocument>,
    val truncated: Boolean
)

/**
 * Injectable document/SAF boundary separating real Android `ContentResolver` operations from JVM tests.
 */
interface FileTtsDocumentAccess {
    fun openDocumentForImport(ref: FileTtsDocumentRef): FileTtsOpenedDocument
    fun openDocumentForImport(
        ref: FileTtsDocumentRef,
        cancellation: FileTtsReadCancellation?
    ): FileTtsOpenedDocument = openDocumentForImport(ref)
    fun hasDirectoryReadPermission(treeRef: FileTtsTreeRef, expectedMode: DevPermissionMode): Boolean
    fun checkDirectoryReadPermission(
        treeRef: FileTtsTreeRef,
        expectedMode: DevPermissionMode
    ): DirectoryPermissionCheckResult =
        try {
            if (hasDirectoryReadPermission(treeRef, expectedMode)) {
                DirectoryPermissionCheckResult.GRANTED
            } else {
                DirectoryPermissionCheckResult.REVOKED
            }
        } catch (_: SecurityException) {
            DirectoryPermissionCheckResult.REVOKED
        } catch (e: FileTtsAdapterException) {
            if (e.errorCode == FileTtsAdapterErrorCode.PERMISSION_DENIED ||
                e.errorCode == FileTtsAdapterErrorCode.PERMISSION_REVOKED
            ) {
                DirectoryPermissionCheckResult.REVOKED
            } else {
                DirectoryPermissionCheckResult.TRANSIENT_ERROR
            }
        } catch (_: Throwable) {
            DirectoryPermissionCheckResult.TRANSIENT_ERROR
        }

    fun acquireDirectoryPermission(
        treeRef: FileTtsTreeRef,
        persistableRequested: Boolean
    ): FileTtsDirectoryPermissionGrant
    fun releaseDirectoryPermission(treeRef: FileTtsTreeRef)
    fun listDirectChildren(treeRef: FileTtsTreeRef, maxChildren: Int): FileTtsDirectoryListing
    fun listDirectChildren(
        treeRef: FileTtsTreeRef,
        maxChildren: Int,
        cancellation: FileTtsReadCancellation?
    ): FileTtsDirectoryListing = listDirectChildren(treeRef, maxChildren)
    fun openChildDocument(treeRef: FileTtsTreeRef, documentId: String): FileTtsOpenedDocument
    fun openChildDocument(
        treeRef: FileTtsTreeRef,
        documentId: String,
        cancellation: FileTtsReadCancellation?
    ): FileTtsOpenedDocument = openChildDocument(treeRef, documentId)
}

interface FileTtsDevChangeSignal : Closeable {
    override fun close()
}

interface FileTtsDevChangeSignalFactory {
    fun observeTree(treeRef: FileTtsTreeRef, onChanged: () -> Unit): FileTtsDevChangeSignal
    fun shutdown() {}
}
