package io.legado.app.help.readaloud.plugin.file.android

import io.legado.app.help.readaloud.plugin.file.FileEngineId
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FilePluginSource
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginException
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRepository
import io.legado.app.help.readaloud.plugin.file.FileTtsPreflightReport
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Tracks a single manual import preflight session backed by repository private staging.
 * Confirmation always consumes this session's token and never re-opens the external source URI.
 */
data class FileTtsManualImportSession(
    val token: String,
    val displayName: String,
    val report: FileTtsPreflightReport,
    val createdAtMs: Long,
    val expiresAtMs: Long
) {
    override fun toString(): String =
        "FileTtsManualImportSession(displayName=$displayName, kind=${report.kind}, pluginId=${report.pluginId}, canApply=${report.canApply}, expiresAtMs=$expiresAtMs)"
}

/**
 * Manual `.json` / `.ltp` importer adapter for G4 UI callers.
 *
 * Guarantees:
 * - Opens the selected `content://` stream ONCE for `preflightImport` and closes it immediately.
 * - Fixed source [FilePluginSource.IMPORTED].
 * - Never re-opens the external source URI during [confirmImport].
 * - Tracks in-flight [beginImport] queries and streams so [close] aborts/closes cooperative streams
 *   immediately without holding the root writer lease across external provider reads.
 * - Releases staging slots (`discardPreflight`) on cancel, expiry, replacement, same-plugin
 *   supersede, failure, and close so repeated imports never exhaust the 16-slot staging limit.
 * - Safe to cancel/close from main thread without blocking I/O.
 */
class FileTtsManualImporter internal constructor(
    private val repository: FileTtsPluginRepository,
    private val documentAccess: FileTtsDocumentAccess,
    private val clock: FileTtsClock = SystemFileTtsClock(),
    private val isMainThread: () -> Boolean = { false },
    private val preflightTtlMs: Long = DEFAULT_PREFLIGHT_TTL_MS,
    private val writerGate: FileTtsWriterGate? = null
) {
    constructor(
        repository: FileTtsPluginRepository,
        documentAccess: FileTtsDocumentAccess,
        clock: FileTtsClock = SystemFileTtsClock(),
        isMainThread: () -> Boolean = { false },
        preflightTtlMs: Long = DEFAULT_PREFLIGHT_TTL_MS
    ) : this(repository, documentAccess, clock, isMainThread, preflightTtlMs, writerGate = null)

    init {
        require(preflightTtlMs > 0L) { "preflightTtlMs must be positive" }
    }

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val importSeq = AtomicLong(0L)
    private val inFlightPermits = Semaphore(MAX_CONCURRENT_IMPORTS)
    private val pendingSessions = LinkedHashMap<String, FileTtsManualImportSession>()
    private val inFlightImports = LinkedHashMap<Long, InFlightImport>()

    fun beginImport(
        docRef: FileTtsDocumentRef?,
        expectedPluginId: FilePluginId? = null,
        expectedEngineId: FileEngineId? = null,
        replaceToken: String? = null
    ): FileTtsManualImportSession {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "读取并预检导入文件")
        sweepExpiredSessions()
        if (!replaceToken.isNullOrBlank()) {
            cancelImport(replaceToken)
        }
        if (docRef == null) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CANCELLED,
                "已取消选择文件"
            )
        }

        if (!inFlightPermits.tryAcquire()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "并发导入请求过多，请稍后重试",
                retryable = true
            )
        }

        val cleanupReservation = FileTtsCancelDispatcher.tryReserveOperation()
        if (cleanupReservation == null) {
            inFlightPermits.release()
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                "清理队列繁忙，请稍后重试",
                retryable = true
            )
        }

        // Do NOT hold writerGate across external SAF query/stream reads so close() can abort
        // cooperative providers and reclaim the root lease immediately without external unblock.
        val readCancellation = FileTtsReadCancellation()
        val flightId = importSeq.incrementAndGet()
        val flight = InFlightImport(readCancellation, cleanupReservation)
        val registered = synchronized(lock) {
            if (closed.get() || writerGate?.isClosed() == true) {
                false
            } else {
                inFlightImports[flightId] = flight
                true
            }
        }
        if (!registered) {
            cleanupReservation.dispatchCancel(readCancellation)
            cleanupReservation.releaseUnused()
            inFlightPermits.release()
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CLOSED,
                "文件插件导入器已关闭"
            )
        }

        val now = clock.nowMs()
        try {
            val opened = try {
                documentAccess.openDocumentForImport(docRef, readCancellation)
            } catch (e: FileTtsAdapterException) {
                throw mapClosedOrRethrow(e)
            } catch (_: SecurityException) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PERMISSION_DENIED,
                    "无权读取选定文件"
                )
            } catch (_: Throwable) {
                if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
                }
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "打开选定文件失败",
                    retryable = true
                )
            }

            val trackedStream = AbortableImportStream(opened.inputStream)
            val attached = synchronized(lock) {
                if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                    false
                } else {
                    flight.attachStreamIfActive(trackedStream)
                }
            }
            if (!attached) {
                trackedStream.abortAndClose()
                throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
            }

            val safeDisplayName: String
            val report: FileTtsPreflightReport
            try {
                trackedStream.use { stream ->
                    safeDisplayName = FileTtsSanitizer.sanitizeDisplayName(opened.displayName)
                    report = repository.preflightImport(
                        source = FilePluginSource.IMPORTED,
                        fileName = safeDisplayName,
                        input = stream,
                        expectedPluginId = expectedPluginId,
                        expectedEngineId = expectedEngineId
                    )
                }
            } catch (e: FileTtsAdapterException) {
                throw mapClosedOrRethrow(e)
            } catch (e: FileTtsPluginException) {
                if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
                }
                throw sanitizePluginException(e, "导入文件预检失败")
            } catch (_: SecurityException) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PERMISSION_DENIED,
                    "读取选定文件时权限被拒绝"
                )
            } catch (_: IOException) {
                if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
                }
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "读取选定文件流失败",
                    retryable = true
                )
            } catch (_: Throwable) {
                if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
                }
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "处理选定文件失败"
                )
            }

            if (closed.get() || writerGate?.isClosed() == true || readCancellation.isCancelled()) {
                if (report.canApply) {
                    discardTokenSafe(report.token)
                }
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.CLOSED,
                    "文件插件网关已关闭"
                )
            }

            val session = FileTtsManualImportSession(
                token = report.token,
                displayName = safeDisplayName,
                report = report,
                createdAtMs = now,
                expiresAtMs = now + preflightTtlMs
            )

            if (!report.canApply) {
                return session
            }

            val supersededTokens = ArrayList<String>()
            var closedUnderLock = false
            synchronized(lock) {
                if (closed.get() || writerGate?.isClosed() == true) {
                    closedUnderLock = true
                } else {
                    val iter = pendingSessions.entries.iterator()
                    while (iter.hasNext()) {
                        val entry = iter.next()
                        if (entry.value.report.pluginId == report.pluginId) {
                            supersededTokens.add(entry.key)
                            iter.remove()
                        }
                    }
                    pendingSessions[report.token] = session
                }
            }
            if (closedUnderLock) {
                discardTokenSafe(report.token)
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.CLOSED,
                    "文件插件网关已关闭"
                )
            }
            for (oldToken in supersededTokens) {
                discardTokenSafe(oldToken)
            }
            return session
        } finally {
            synchronized(lock) {
                inFlightImports.remove(flightId)
            }
            flight.closeStreamNow()
            cleanupReservation.releaseUnused()
            inFlightPermits.release()
        }
    }

    fun confirmImport(
        token: String,
        allowReauthorization: Boolean = false
    ): FileTtsPluginRecordState {
        ensureOpen()
        FileTtsSanitizer.requireOffMainThread(isMainThread, "确认应用文件插件导入")
        return withWriteFence("确认应用文件插件导入") {
            val normalizedToken = token.trim()
            if (normalizedToken.isEmpty()) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                    "预检令牌为空或无效"
                )
            }
            val expiredTokens = collectExpiredTokens()
            var targetExpired = false
            for (exp in expiredTokens) {
                if (exp == normalizedToken) targetExpired = true
                discardTokenSafe(exp)
            }
            if (targetExpired) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                    "导入预检已过期，请重新选择文件"
                )
            }

            val session = synchronized(lock) {
                pendingSessions[normalizedToken]
            } ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.EXPIRED_PREFLIGHT,
                "导入预检不存在、已过期或已使用"
            )

            // Validate confirmation authorization BEFORE consuming the token so callers can re-prompt
            // the user for explicit reauthorization without forcing a second file pick.
            val confirmation = try {
                session.report.createConfirmation(allowReauthorization = allowReauthorization)
            } catch (e: FileTtsPluginException) {
                throw sanitizePluginException(e, "无法生成导入确认")
            }

            synchronized(lock) {
                pendingSessions.remove(normalizedToken)
            }

            try {
                repository.applyImport(confirmation) {
                    if (closed.get() || writerGate?.isClosed() == true) {
                        throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件网关已关闭")
                    }
                }
            } catch (e: FileTtsPluginException) {
                discardTokenSafe(normalizedToken)
                if (closed.get() || writerGate?.isClosed() == true) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件网关已关闭")
                }
                throw sanitizePluginException(e, "应用导入失败")
            } catch (_: Throwable) {
                discardTokenSafe(normalizedToken)
                if (closed.get() || writerGate?.isClosed() == true) {
                    throw FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件网关已关闭")
                }
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.PROVIDER_UNAVAILABLE,
                    "应用导入时发生未知错误"
                )
            }
        }
    }

    fun cancelImport(token: String): Boolean {
        val normalizedToken = token.trim()
        if (normalizedToken.isEmpty()) return false
        val onMain = isMainThread()
        if (onMain && writerGate != null) {
            val ticket = writerGate.acquireCleanupTicketIfOpen()
                ?: return synchronized(lock) { pendingSessions.containsKey(normalizedToken) }
            val had = synchronized(lock) {
                pendingSessions.remove(normalizedToken) != null
            }
            dispatchTokenDiscard(listOf(normalizedToken), ticket)
            return had
        }
        val had = synchronized(lock) {
            pendingSessions.remove(normalizedToken) != null
        }
        return if (onMain) {
            dispatchTokenDiscard(listOf(normalizedToken), ticket = null)
            had
        } else {
            discardTokenSafe(normalizedToken) || had
        }
    }

    fun pendingSessionCount(): Int {
        sweepExpiredSessions()
        return synchronized(lock) { pendingSessions.size }
    }

    fun discardAll() {
        val onMain = isMainThread()
        val ticket = if (onMain && writerGate != null) {
            writerGate.acquireCleanupTicketIfOpen() ?: return
        } else {
            null
        }
        val tokens = synchronized(lock) {
            val copy = pendingSessions.keys.toList()
            pendingSessions.clear()
            copy
        }
        if (tokens.isEmpty()) {
            ticket?.release()
            return
        }
        dispatchTokenDiscard(tokens, ticket)
    }

    /**
     * Immediately flips closed, cancels all in-flight query signals, aborts active import streams,
     * and discards pending staging sessions (dispatched off-main-thread when called on main thread).
     */
    fun close() {
        val ticket = writerGate?.acquireCleanupTicketIfOpen()
        val cleanup = beginCloseForGateway()
        dispatchRunnableWithTicket(cleanup, ticket)
    }

    internal fun beginCloseForGateway(): Runnable {
        if (!closed.compareAndSet(false, true)) return Runnable {}
        val flights: List<InFlightImport>
        val tokens: List<String>
        synchronized(lock) {
            flights = inFlightImports.values.toList()
            inFlightImports.clear()
            tokens = pendingSessions.keys.toList()
            pendingSessions.clear()
        }
        val flightsAndStreams = ArrayList<Pair<InFlightImport, AbortableImportStream>>(flights.size)
        for (flight in flights) {
            flight.markAbortedAndTakeStream()?.let { flightsAndStreams.add(flight to it) }
        }
        if (isMainThread()) {
            // Close each stream independently using its pre-reserved slot so one stalled cancel
            // callback or stream close never blocks sibling cooperative streams or drops tasks.
            for ((flight, stream) in flightsAndStreams) {
                flight.cleanupReservation.dispatchStreamClose {
                    runCatching { stream.abortAndClose() }
                }
            }
        } else {
            for ((flight, stream) in flightsAndStreams) {
                runCatching { stream.abortAndClose() }
                flight.cleanupReservation.onStreamClosedOnCallerThread()
            }
        }
        return Runnable {
            for (token in tokens) {
                discardTokenSafe(token)
            }
        }
    }

    private fun sweepExpiredSessions() {
        val onMain = isMainThread()
        val ticket = if (onMain && writerGate != null) {
            writerGate.acquireCleanupTicketIfOpen() ?: return
        } else {
            null
        }
        val expired = collectExpiredTokens()
        if (expired.isEmpty()) {
            ticket?.release()
            return
        }
        dispatchTokenDiscard(expired, ticket)
    }

    private fun dispatchTokenDiscard(
        tokens: List<String>,
        ticket: FileTtsWriterGate.CleanupTicket?
    ) {
        dispatchRunnableWithTicket(
            task = Runnable {
                for (token in tokens) {
                    discardTokenSafe(token)
                }
            },
            ticket = ticket
        )
    }

    private fun dispatchRunnableWithTicket(
        task: Runnable,
        ticket: FileTtsWriterGate.CleanupTicket?
    ) {
        if (isMainThread()) {
            CLEANUP_EXECUTOR.execute {
                try {
                    if (ticket != null) {
                        ticket.useForCleanup { task.run() }
                    } else {
                        task.run()
                    }
                } finally {
                    ticket?.release()
                }
            }
        } else {
            try {
                if (ticket != null) {
                    ticket.useForCleanup { task.run() }
                } else {
                    task.run()
                }
            } finally {
                ticket?.release()
            }
        }
    }

    private fun collectExpiredTokens(): List<String> {
        val now = clock.nowMs()
        val expired = ArrayList<String>()
        synchronized(lock) {
            val iter = pendingSessions.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (now >= entry.value.expiresAtMs) {
                    expired.add(entry.key)
                    iter.remove()
                }
            }
        }
        return expired
    }

    private fun discardTokenSafe(token: String): Boolean =
        runCatching { repository.discardPreflight(token) }.getOrDefault(false)

    private inline fun <T> withWriteFence(operation: String, block: () -> T): T {
        ensureOpen()
        val gate = writerGate
        return if (gate != null) {
            gate.withWriteGuard(operation) {
                ensureOpen()
                block()
            }
        } else {
            block()
        }
    }

    private fun mapClosedOrRethrow(e: FileTtsAdapterException): FileTtsAdapterException =
        if (closed.get() || writerGate?.isClosed() == true) {
            FileTtsAdapterException(FileTtsAdapterErrorCode.CLOSED, "文件插件导入器已关闭")
        } else {
            e
        }

    private fun ensureOpen() {
        if (closed.get() || writerGate?.isClosed() == true) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CLOSED,
                "文件插件导入器已关闭"
            )
        }
    }

    private fun sanitizePluginException(e: FileTtsPluginException, fallback: String): FileTtsPluginException =
        FileTtsSanitizer.sanitizePluginException(e, fallback)

    private class InFlightImport(
        val cancellation: FileTtsReadCancellation,
        val cleanupReservation: BoundedCancelDispatcher.OperationCleanupReservation
    ) {
        private val streamLock = Any()
        private var aborted = false
        private var stream: AbortableImportStream? = null

        fun attachStreamIfActive(incoming: AbortableImportStream): Boolean =
            synchronized(streamLock) {
                if (aborted || cancellation.isCancelled()) {
                    false
                } else {
                    stream = incoming
                    true
                }
            }

        fun markAbortedAndTakeStream(): AbortableImportStream? {
            cleanupReservation.dispatchCancel(cancellation)
            val s = synchronized(streamLock) {
                aborted = true
                stream.also { it?.markAborted() }
            }
            return s
        }

        fun closeStreamNow() {
            cleanupReservation.dispatchCancel(cancellation)
            val s = synchronized(streamLock) {
                aborted = true
                stream.also { stream = null }
            }
            s?.abortAndClose()
            cleanupReservation.onStreamClosedOnCallerThread()
        }
    }

    private class AbortableImportStream(
        private val delegate: InputStream
    ) : InputStream() {
        private val aborted = AtomicBoolean(false)
        private val closedFlag = AtomicBoolean(false)

        fun markAborted() {
            aborted.set(true)
        }

        fun abortAndClose() {
            aborted.set(true)
            if (closedFlag.compareAndSet(false, true)) {
                runCatching { delegate.close() }
            }
        }

        private fun checkAborted() {
            if (aborted.get()) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.CLOSED,
                    "文件插件导入器已关闭，已中止读取"
                )
            }
        }

        override fun read(): Int {
            checkAborted()
            val v = try {
                delegate.read()
            } catch (t: Throwable) {
                checkAborted()
                throw t
            }
            checkAborted()
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkAborted()
            val n = try {
                delegate.read(b, off, len)
            } catch (t: Throwable) {
                checkAborted()
                throw t
            }
            checkAborted()
            return n
        }

        override fun close() {
            abortAndClose()
        }
    }

    companion object {
        const val DEFAULT_PREFLIGHT_TTL_MS = 5 * 60 * 1000L
        const val MAX_CONCURRENT_IMPORTS = 4
        private val CLEANUP_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "file-tts-import-cleanup").apply { isDaemon = true }
        }
    }
}
