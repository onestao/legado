package io.legado.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Deterministic actual shared service countdown, no real-minute wait,
 * synthetic clock signals only. No Android services, media or provider calls. */
class PlaybackSleepTimerTest {
    @Test fun disabledTimerDoesNotScheduleAndNotificationCycleNormalizesLegacyValues() = runBlocking {
        val values = mutableListOf<Pair<Int, Boolean>>()
        var waited = 0
        var stopped = 0
        val timer = PlaybackSleepTimer(this, { false }, { minute, expiry -> values += minute to expiry },
            { stopped++ }, { waited++; error("Disabled countdown must not wait") })
        timer.replace(0)
        timer.replace(-1)
        yield()
        check(values == listOf(0 to false, 0 to false))
        check(waited == 0 && stopped == 0 && !timer.hasPendingCountdown)
        check(PlaybackSleepTimer.normalize(Int.MIN_VALUE) == 0)
        check(PlaybackSleepTimer.normalize(Int.MAX_VALUE) == 180)
        check(PlaybackSleepTimer.nextMinute(-1) == 10)
        check(PlaybackSleepTimer.nextMinute(0) == 10)
        check(PlaybackSleepTimer.nextMinute(175) == 180)
        check(PlaybackSleepTimer.nextMinute(180) == 0)
    }

    @Test fun activeCountdownExpiresOnlyFromOneAndPausedTicksPreserveRemaining() = runBlocking {
        val requests = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
        val values = mutableListOf<Pair<Int, Boolean>>()
        val expired = CompletableDeferred<Unit>()
        var paused = false
        val timer = PlaybackSleepTimer(this, { paused }, { minute, expiry -> values += minute to expiry },
            { check(expired.complete(Unit)) }, {
                val release = CompletableDeferred<Unit>()
                requests.send(release)
                release.await()
            })
        try {
            withTimeout(5000) {
                timer.replace(2)
                val first = requests.receive()
                paused = true
                first.complete(Unit)
                val second = requests.receive()
                check(values == listOf(2 to false, 2 to false))
                check(!expired.isCompleted && timer.hasPendingCountdown)
                paused = false
                second.complete(Unit)
                val third = requests.receive()
                check(values.last() == (1 to false) && !expired.isCompleted)
                third.complete(Unit)
                expired.await()
                check(values == listOf(2 to false, 2 to false, 1 to false, 0 to true))
                check(!timer.hasPendingCountdown)
            }
        } finally { timer.cancel() }
    }

    @Test fun replacementAndOffRejectLateCanceledTick() = runBlocking {
        // Noncooperative suspension deliberately models a tick already queued
        // when cancellation/replacement occurs. Both continuations are released
        // exactly once; no delay-based race or test retry.
        val requests = Channel<Continuation<Unit>>(Channel.UNLIMITED)
        val pending = mutableSetOf<Continuation<Unit>>()
        val values = mutableListOf<Pair<Int, Boolean>>()
        var stopped = 0
        val timer = PlaybackSleepTimer(this, { false }, { minute, expiry -> values += minute to expiry },
            { stopped++ }, {
                suspendCoroutine<Unit> { continuation ->
                    pending += continuation
                    check(requests.trySend(continuation).isSuccess)
                }
            })
        fun release(continuation: Continuation<Unit>) {
            check(pending.remove(continuation))
            continuation.resume(Unit)
        }
        try {
            withTimeout(5000) {
                timer.replace(1)
                val old = requests.receive()
                timer.replace(2)
                val latest = requests.receive()
                release(old)
                yield()
                check(values == listOf(1 to false, 2 to false))
                check(stopped == 0 && timer.hasPendingCountdown)
                timer.replace(0)
                release(latest)
                yield()
                check(values == listOf(1 to false, 2 to false, 0 to false))
                check(stopped == 0 && !timer.hasPendingCountdown)
            }
        } finally {
            timer.cancel()
            pending.toList().forEach(::release)
        }
    }

    @Test fun reentrantOffAtExpiryPreventsStaleStop() = runBlocking {
        val requests = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
        val values = mutableListOf<Pair<Int, Boolean>>()
        val canceledAtExpiry = CompletableDeferred<Unit>()
        var stopped = 0
        lateinit var timer: PlaybackSleepTimer
        timer = PlaybackSleepTimer(this, { false }, { minute, expiry ->
            values += minute to expiry
            if (expiry) {
                timer.replace(0)
                canceledAtExpiry.complete(Unit)
            }
        }, { stopped++ }, {
            val release = CompletableDeferred<Unit>()
            requests.send(release)
            release.await()
        })
        try {
            withTimeout(5000) {
                timer.replace(1)
                requests.receive().complete(Unit)
                canceledAtExpiry.await()
                check(values == listOf(1 to false, 0 to true, 0 to false))
                check(stopped == 0 && !timer.hasPendingCountdown)
            }
        } finally { timer.cancel() }
    }
}
