package io.legado.app.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One countdown owner per playback service. Zero is disabled, never expiry.
 * The services retain their independent displayed/current timer and preferences.
 * The tick boundary is injectable for deterministic coroutine lifecycle tests. */
internal class PlaybackSleepTimer(
    private val scope: CoroutineScope,
    private val isPaused: () -> Boolean,
    private val onRemaining: (minute: Int, expired: Boolean) -> Unit,
    private val onExpired: () -> Unit,
    private val waitMinute: suspend () -> Unit = { delay(60_000L) }
) {
    private var generation = 0L
    private var dsJob: Job? = null

    @Synchronized
    fun replace(minute: Int) {
        cancel()
        val owner = generation
        var remaining = normalize(minute)
        onRemaining(remaining, false)
        // A callback could synchronously replace/cancel this owner.
        if (remaining == 0 || owner != generation) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            while (isActive) {
                waitMinute()
                val done = synchronized(this@PlaybackSleepTimer) {
                    if (!isActive || owner != generation) return@launch
                    if (!isPaused()) remaining--
                    val expired = remaining == 0
                    if (expired) dsJob = null
                    onRemaining(remaining, expired)
                    // Never deliver a stale expiry after a synchronous reentrant
                    // replacement or a late completion from a canceled timer.
                    if (expired && owner == generation && isActive) onExpired()
                    expired || owner != generation
                }
                if (done) break
            }
        }
        dsJob = job
        job.start()
    }

    /** Service destruction or replacement retires ownership without updating
     * a different service instance's shared displayed timer. */
    @Synchronized
    fun cancel() {
        generation++
        dsJob?.cancel()
        dsJob = null
    }

    @get:Synchronized
    internal val hasPendingCountdown: Boolean get() = dsJob?.isActive == true

    companion object {
        fun normalize(minute: Int): Int = minute.coerceIn(0, 180)

        fun nextMinute(minute: Int): Int {
            val current = normalize(minute)
            return if (current == 180) 0 else (current + 10).coerceAtMost(180)
        }
    }
}
