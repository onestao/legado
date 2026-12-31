package io.legado.app.ui.book.read.config

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.legado.app.help.readaloud.plugin.file.*
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualImportSession
import kotlinx.coroutines.*

/** Application-owned adapter must serialize exact-record check + mutation with ALL writers.
 * All operations except exact-token cancellation must recheck owner.active at entry under
 * the application lock. Begin must serialize revoked owner cleanup before a new begin;
 * cancel is scoped to owner+token, valid after revoke. No gateway lifecycle, URI reopening, credentials read or DEV access belongs to this UI. */
internal class FileTtsManagementOwner {
    private val live = java.util.concurrent.atomic.AtomicBoolean(true)
    val active: Boolean get() = live.get()
    fun revoke() { live.set(false) }
}

internal interface FileTtsManagementPort {
    suspend fun list(owner: FileTtsManagementOwner): List<FileTtsManagementRow>
    // Must deliver token even if caller is cancelled after native I/O finishes.
    suspend fun begin(owner: FileTtsManagementOwner, uri: String, expectedPluginId: FilePluginId?): FileTtsManualImportSession
    suspend fun confirm(owner: FileTtsManagementOwner, token: String, reauthorized: Boolean): FileTtsPluginRecordState
    suspend fun cancel(owner: FileTtsManagementOwner, token: String)
    suspend fun mutate(owner: FileTtsManagementOwner, expected: FileTtsPluginRecordState, operation: FileTtsManagementOperation, values: Map<String,String> = emptyMap())
}

internal class FileTtsManagementRow(val record: FileTtsPluginRecordState, configKeys: Set<String>) {
    val configKeys: Set<String> = java.util.Collections.unmodifiableSet(
        LinkedHashSet(configKeys - record.securityGrant.secretKeys - record.retiredConfigKeys)
    )
}

internal enum class FileTtsManagementOperation { ENABLE, DISABLE, DELETE, ROLLBACK, REPLACE_CONFIG, REPLACE_SECRETS, CLEAR_SECRETS }

internal class FileTtsManagementController(
    private val port: FileTtsManagementPort,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    var records by mutableStateOf<List<FileTtsManagementRow>>(emptyList())
        private set
    var pending by mutableStateOf<FileTtsManualImportSession?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var choosing by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    private var requestedId: FilePluginId? = null
    private val owner = FileTtsManagementOwner()
    private var closed = false
    private var generation = 0L
    private fun active(g: Long) = !closed && generation == g
    private fun available() = !closed && !busy && !choosing && pending == null
    private suspend fun reload(g: Long) {
        if (!active(g)) return
        val result = port.list(owner).filter { it.record.pluginId.source == FilePluginSource.IMPORTED }
        if (active(g)) records = java.util.Collections.unmodifiableList(result.toList())
    }
    fun refresh() {
        if (!available()) return
        execute { g -> reload(g) }
    }
    // Neither owner nor attempt identity survives recreation or enters SavedState.
    val pickerRegistrationKey = java.util.UUID.randomUUID().toString()
    var pickerAttempt by mutableStateOf<String?>(null)
        private set
    private var pickerLaunched = false
    fun choose(expected: FilePluginId?) {
        if (!available() || expected?.source?.let { it != FilePluginSource.IMPORTED } == true) return
        choosing = true
        requestedId = expected
        pickerLaunched = false
        pickerAttempt = java.util.UUID.randomUUID().toString()
    }
    fun launchPicker(attempt: String, launch: () -> Unit) {
        if (closed || !choosing || pickerAttempt != attempt || pickerLaunched) return
        pickerLaunched = true
        try { launch() } catch (_: Exception) {
            choosing = false; requestedId = null; pickerAttempt = null
            status = "无法打开文件选择器"
        }
    }
    fun selected(attempt: String, uri: String?) {
        if (closed || !choosing || !pickerLaunched || pickerAttempt != attempt) return
        choosing = false
        pickerAttempt = null
        val expected = requestedId
        requestedId = null
        if (uri == null) return
        if (!uri.startsWith("content://")) { status = "请选择系统文件选择器中的文件"; return }
        execute { g ->
            // A returned token must be reclaimed after close/disposal, even when the
            // composition scope has cancelled. This does NOT cancel other imports.
            withContext(NonCancellable + io) {
                if (!owner.active) return@withContext
                val receipt = port.begin(owner, uri, expected)
                withContext(main) {
                    if (!active(g) || receipt.report.source != FilePluginSource.IMPORTED ||
                        (expected != null && receipt.report.pluginId != expected)) {
                        withContext(io) { port.cancel(owner, receipt.token) }
                    } else pending = receipt
                }
            }
        }
    }
    fun cancel(receipt: FileTtsManualImportSession) {
        if (closed || busy || pending !== receipt) return
        pending = null
        execute { withContext(NonCancellable + io) { port.cancel(owner, receipt.token) } }
    }
    fun confirm(receipt: FileTtsManualImportSession, allowReauthorization: Boolean) {
        if (pending === receipt && nowMs() >= receipt.expiresAtMs) { cancel(receipt); return }
        if (closed || busy || pending !== receipt || !receipt.report.canApply ||
            (receipt.report.requiresExplicitReauth && !allowReauthorization)) return
        pending = null
        execute { g ->
            // Confirmation is already authorized. A close suppresses receipts; it
            // does not falsely claim an already-started atomic commit was undone.
            withContext(NonCancellable + io) {
                try { if (owner.active && nowMs() < receipt.expiresAtMs) port.confirm(owner, receipt.token, allowReauthorization)
                    else if (owner.active) throw IllegalStateException("预检已过期") }
                finally { port.cancel(owner, receipt.token) }
            }
            reload(g)
            if (active(g)) status = "已应用文件插件"
        }
    }
    fun mutate(expected: FileTtsPluginRecordState, op: FileTtsManagementOperation, values: Map<String,String> = emptyMap()) {
        if (!available() || records.none { it.record === expected }) return
        val snapshot = java.util.Collections.unmodifiableMap(LinkedHashMap(values))
        if (op == FileTtsManagementOperation.ROLLBACK && !expected.hasPreviousVersion) return
        if (op in listOf(FileTtsManagementOperation.REPLACE_CONFIG,FileTtsManagementOperation.REPLACE_SECRETS)) {
            val keys = if (op == FileTtsManagementOperation.REPLACE_CONFIG) records.first { it.record === expected }.configKeys else expected.securityGrant.secretKeys
            if (snapshot.isEmpty() || !keys.containsAll(snapshot.keys) ||
                (op == FileTtsManagementOperation.REPLACE_SECRETS && (snapshot.keys != keys || snapshot.values.any { it.isBlank() }))) return
        } else if (snapshot.isNotEmpty()) return
        execute { g ->
            if (owner.active) port.mutate(owner, expected, op, snapshot)
            reload(g)
            if (active(g)) status = "操作完成"
        }
    }
    private fun execute(block: suspend (Long)->Unit) {
        busy = true
        status = ""
        val g = ++generation
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { if (active(g)) block(g) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (active(g)) status = "操作未完成，请刷新状态后重试" }
            finally { if (active(g)) busy = false }
        }
    }
    fun close() {
        if (closed) return
        closed = true
        owner.revoke()
        generation++
        choosing = false
        pickerAttempt = null
        requestedId = null
        val receipt = pending
        pending = null
        if (receipt != null) {
            // UNDISTPATCHED enters NonCancellable before a disposed Compose scope
            // can suppress the only cleanup of this exact token.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable + io) {
                    try { port.cancel(owner, receipt.token) } catch (_: Exception) { /* adapter owns expiry cleanup */ }
                }
            }
        }
    }
}
