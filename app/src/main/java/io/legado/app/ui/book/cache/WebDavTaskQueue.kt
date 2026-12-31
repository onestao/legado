package io.legado.app.ui.book.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serial execution and identity-scoped ownership for all cache/package tasks. */
internal class WebDavTaskQueue(
    private val taskScope: CoroutineScope,
    private val cancelledMessage: () -> String,
    private val errorMessage: () -> String,
    private val startService: () -> Unit
) {
    private class Owner {
        lateinit var job: Job
        var readyToStart = false
        var startRequested = false
        var startAccepted: Boolean? = null
    }
    private val lock = Any()
    private val taskMutex = Mutex()
    private val owners = linkedMapOf<String, Owner>()
    private var drainingStarts = false
    private val _states = MutableStateFlow<Map<String, WebDavTaskState>>(emptyMap())
    val states: StateFlow<Map<String, WebDavTaskState>> = _states.asStateFlow()

    fun enqueue(
        pending: WebDavTaskState,
        runningMessage: String,
        successMessage: String,
        block: suspend () -> Unit
    ): Boolean = synchronized(lock) {
        val key = pending.key
        if (owners.containsKey(key)) return@synchronized false
        val owner = Owner()
        owner.job = taskScope.launch(start = CoroutineStart.LAZY) {
            try {
                taskMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!markRunning(key, owner, runningMessage)) return@withLock
                    currentCoroutineContext().ensureActive()
                    block()
                    currentCoroutineContext().ensureActive()
                    finish(key, owner, WebDavTaskStatus.COMPLETED, successMessage)
                }
            } catch (e: CancellationException) {
                finish(key, owner, WebDavTaskStatus.CANCELLED, cancelledMessage())
            } catch (e: Throwable) {
                finish(key, owner, WebDavTaskStatus.FAILED, e.localizedMessage ?: errorMessage())
            }
        }
        owners[key] = owner
        setState(key, pending)
        // A lazy job cancelled before its body starts never reaches catch/finally.
        owner.job.invokeOnCompletion { cause ->
            if (cause != null) {
                val cancelled = cause is CancellationException
                finish(key, owner,
                    if (cancelled) WebDavTaskStatus.CANCELLED else WebDavTaskStatus.FAILED,
                    if (cancelled) cancelledMessage() else cause.localizedMessage ?: errorMessage())
            }
        }
        if (owners[key] !== owner) return@synchronized false
        try {
            startService()
        } catch (e: Throwable) {
            finish(key, owner, WebDavTaskStatus.FAILED, e.localizedMessage ?: errorMessage())
            owner.job.cancel()
            throw e
        }
        if (owners[key] !== owner) return@synchronized false
        owner.readyToStart = true
        drainReadyStarts()
        // A reentrant later admission can be accepted but still await an
        // earlier owner's service-start result. It must not overtake it.
        owner.startAccepted != false
    }

    fun cancelAll() {
        val message = cancelledMessage()
        val jobs = synchronized(lock) {
            val retired = owners.values.map { it.job }
            owners.clear()
            _states.value = _states.value.mapValues { (_, state) ->
                if (state.active) state.copy(
                    status = WebDavTaskStatus.CANCELLED, active = false, message = message
                ) else state
            }
            retired
        }
        // Cancel only the retired snapshot; an admitted replacement owns its own Job.
        jobs.forEach { it.cancel(CancellationException(message)) }
    }

    private fun markRunning(key: String, owner: Owner, message: String): Boolean = synchronized(lock) {
        if (owners[key] !== owner) return@synchronized false
        val current = _states.value[key] ?: return@synchronized false
        setState(key, current.copy(status = WebDavTaskStatus.RUNNING, message = message, active = true))
        owners[key] === owner
    }

    private fun finish(key: String, owner: Owner, status: WebDavTaskStatus, message: String) = synchronized(lock) {
        if (owners[key] !== owner) return@synchronized
        val current = _states.value[key] ?: return@synchronized
        owners.remove(key)
        setState(key, current.copy(status = status, message = message, active = false))
        drainReadyStarts()
    }

    // Only call inside lock. The ordered owner map is the admission order.
    // A StateFlow observer or the Android start-service callback can reenter
    // enqueue; do not start a later lazy job until earlier starts are resolved.
    private fun drainReadyStarts() {
        if (drainingStarts) return
        drainingStarts = true
        try {
            while (true) {
                val next = owners.entries.firstOrNull { !it.value.startRequested } ?: return
                val key = next.key
                val owner = next.value
                if (!owner.readyToStart) return
                owner.startRequested = true
                val started = try {
                    owner.job.start()
                } catch (e: Throwable) {
                    finish(key, owner, WebDavTaskStatus.FAILED, e.localizedMessage ?: errorMessage())
                    owner.job.cancel()
                    false
                }
                owner.startAccepted = started
                if (!started) finish(key, owner, WebDavTaskStatus.CANCELLED, cancelledMessage())
            }
        } finally {
            drainingStarts = false
        }
    }

    // All map mutations occur under lock; readers observe complete immutable snapshots.
    private fun setState(key: String, state: WebDavTaskState) {
        _states.value = _states.value + (key to state)
    }
}

enum class WebDavTaskType {
    CACHE_UPLOAD,
    CACHE_DOWNLOAD,
    THEME_PACKAGE_UPLOAD,
    NAVIGATION_BAR_PACKAGE_UPLOAD,
    TOP_BAR_PACKAGE_UPLOAD,
    BUBBLE_PACKAGE_UPLOAD
}

enum class WebDavTaskStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED
}

data class WebDavTaskState(
    val key: String,
    val bookName: String,
    val type: WebDavTaskType,
    val status: WebDavTaskStatus,
    val message: String,
    val active: Boolean = true
)
