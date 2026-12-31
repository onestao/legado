package io.legado.app.help

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SourceUiDispatchTest {
    @Test fun legacyNullAdmissionDoesNotScheduleOrCheckThread() {
        var calls = 0
        dispatchSourceUiWith(null, { error("no thread change") }, { error("no post") }) { calls++ }
        assertEquals(7, requireSourceUiDispatchWith(null, { error("no thread change") }, { error("no post") }) { 7 })
        assertEquals(1, calls)
    }

    @Test fun asynchronousReceiptCheckedOnlyAtFinalDispatchAndNeverBorrowed() {
        val main = Thread.currentThread()
        val jobs = LinkedBlockingQueue<Runnable>()
        var generation = 1
        var checks = 0
        var calls = 0
        val admitted = { assertSame(main, Thread.currentThread()); checks++; generation == 1 }
        val worker = thread {
            dispatchSourceUiWith(admitted, { false }, jobs::offer) { calls++ }
        }
        worker.join()
        assertEquals(0, checks)
        generation = 2
        jobs.poll(2, TimeUnit.SECONDS)!!.run()
        assertEquals(1, checks)
        assertEquals(0, calls)
        dispatchSourceUiWith({ generation == 2 }, { true }, { error("Main should not post") }) { calls++ }
        assertEquals(1, calls)
    }

    @Test fun synchronousWorkerWaiterRetainedAndDeniedNeverLaunches() {
        val main = Thread.currentThread()
        val jobs = LinkedBlockingQueue<Runnable>()
        val launchedWaiter = AtomicReference<Thread>()
        val waitingResult = AtomicReference<String>()
        var allowed = false
        val workerError = AtomicReference<Throwable>()
        val denied = thread {
            try {
                val caller = Thread.currentThread()
                requireSourceUiDispatchWith({ assertSame(main, Thread.currentThread()); allowed },
                    { false }, jobs::offer) { launchedWaiter.set(caller); "launched" }
                error("denied receipt returned success")
            } catch (e: Throwable) { workerError.set(e) }
        }
        jobs.poll(2, TimeUnit.SECONDS)!!.run()
        denied.join(2000)
        assertFalse(denied.isAlive)
        assertTrue(workerError.get() is CancellationException)
        assertNull(launchedWaiter.get())

        allowed = true
        val accepted = thread {
            val caller = Thread.currentThread()
            waitingResult.set(requireSourceUiDispatchWith({ assertSame(main, Thread.currentThread()); allowed },
                { false }, jobs::offer) { launchedWaiter.set(caller); "real-result" })
        }
        jobs.poll(2, TimeUnit.SECONDS)!!.run()
        accepted.join(2000)
        assertFalse(accepted.isAlive)
        assertSame(accepted, launchedWaiter.get())
        assertEquals("real-result", waitingResult.get())
    }

    @Test fun mainAwaitIsInlineAndRejectedReceiptThrowsBeforeAction() {
        var launched = false
        assertEquals(4, requireSourceUiDispatchWith({ true }, { true }, { error("no Main wait") }) { 4 })
        try {
            requireSourceUiDispatchWith({ false }, { true }, { error("no Main wait") }) { launched = true }
            fail("revoked receipt")
        } catch (_: CancellationException) {}
        assertFalse(launched)
    }
}
