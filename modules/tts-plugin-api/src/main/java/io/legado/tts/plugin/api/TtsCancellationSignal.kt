package io.legado.tts.plugin.api

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe cancellation token shared between Legado and a plugin synthesis call.
 */
class TtsCancellationSignal {
    private val cancelled = AtomicBoolean(false)
    private val lock = Any()
    private val listeners = ArrayList<() -> Unit>()

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        val snapshot: List<() -> Unit>
        synchronized(lock) {
            if (!cancelled.compareAndSet(false, true)) return
            snapshot = listeners.toList()
            listeners.clear()
        }
        snapshot.forEach { listener ->
            try {
                listener()
            } catch (_: Throwable) {
                // Cancellation callbacks must not abort sibling cleanup.
            }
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
            try {
                listener()
            } catch (_: Throwable) {
                // Ignore listener cleanup errors.
            }
        }
    }

    @Throws(TtsPluginCancelledException::class)
    fun throwIfCancelled() {
        if (cancelled.get()) {
            throw TtsPluginCancelledException()
        }
    }
}
