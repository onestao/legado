package io.legado.app.ui.book.cache

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WebDavTaskQueueTest {
    private fun pending(key: String, name: String = key, type: WebDavTaskType = WebDavTaskType.CACHE_UPLOAD) =
        WebDavTaskState(key, name, type, WebDavTaskStatus.PENDING, "queued")
    private suspend fun WebDavTaskQueue.await(key: String, status: WebDavTaskStatus) =
        withTimeout(5_000) { states.first { it[key]?.status == status }.getValue(key) }
    private fun fixture(test: suspend (WebDavTaskQueue, AtomicInteger) -> Unit) = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) { starts.incrementAndGet() }
        try { withTimeout(10_000) { test(queue, starts) } }
        finally { scope.cancel(); dispatcher.close() }
    }

    @Test fun concurrentAdmissionAllowsOnlyOneJob() = fixture { queue, starts ->
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val hits = AtomicInteger()
        try {
            val results = coroutineScope {
                (1..32).map { async(Dispatchers.Default) {
                    queue.enqueue(pending("same"), "running", "done") {
                        hits.incrementAndGet(); entered.complete(Unit); release.await()
                    }
                } }.awaitAll()
            }
            assertEquals(1, results.count { it })
            queue.await("same", WebDavTaskStatus.RUNNING)
            entered.await()
            assertEquals(1, starts.get())
            assertEquals(1, hits.get())
            assertTrue(queue.states.value.getValue("same").active)
            release.complete(Unit)
            assertFalse(queue.await("same", WebDavTaskStatus.COMPLETED).active)
        } finally { release.complete(Unit) }
    }

    private fun cancelledReplacement(oldThrows: Boolean) = fixture { queue, starts ->
        val oldEntered = CompletableDeferred<Unit>()
        val oldRelease = CompletableDeferred<Unit>()
        val replacementEntered = CompletableDeferred<Unit>()
        val replacementRelease = CompletableDeferred<Unit>()
        val queuedOldHits = AtomicInteger()
        try {
            assertTrue(queue.enqueue(pending("same", "A"), "running A", "done A") {
                withContext(NonCancellable) {
                    oldEntered.complete(Unit)
                    oldRelease.await()
                    if (oldThrows) error("A failed late")
                }
            })
            oldEntered.await()
            assertTrue(queue.enqueue(pending("old-other"), "running", "done") { queuedOldHits.incrementAndGet() })
            queue.cancelAll()
            assertEquals(WebDavTaskStatus.CANCELLED, queue.states.value.getValue("same").status)
            assertFalse(queue.states.value.getValue("old-other").active)
            assertTrue(queue.enqueue(pending("same", "B", WebDavTaskType.CACHE_DOWNLOAD), "running B", "done B") {
                replacementEntered.complete(Unit); replacementRelease.await()
            })
            assertEquals(WebDavTaskStatus.PENDING, queue.states.value.getValue("same").status)
            assertFalse(replacementEntered.isCompleted)
            assertFalse(queue.enqueue(pending("same", "duplicate"), "running", "done") { fail("duplicate") })
            oldRelease.complete(Unit)
            replacementEntered.await()
            val current = queue.states.value.getValue("same")
            assertEquals("B", current.bookName)
            assertEquals(WebDavTaskType.CACHE_DOWNLOAD, current.type)
            assertEquals(WebDavTaskStatus.RUNNING, current.status)
            assertTrue(current.active)
            assertFalse(queue.enqueue(pending("same"), "running", "done") { fail("old cleanup removed B") })
            assertEquals(0, queuedOldHits.get())
            assertEquals(3, starts.get())
            queue.cancelAll()
            val cancelled = queue.states.value.getValue("same")
            assertEquals("B", cancelled.bookName)
            assertEquals(WebDavTaskStatus.CANCELLED, cancelled.status)
            assertFalse(cancelled.active)
        } finally { oldRelease.complete(Unit); replacementRelease.complete(Unit) }
    }
    @Test fun lateCancelledSuccessCannotPoisonReplacement() = cancelledReplacement(false)
    @Test fun lateCancelledFailureCannotPoisonReplacement() = cancelledReplacement(true)

    @Test fun cancelledBeforeWorkerStartsNeverExecutes() = runBlocking {
        val worker = Executors.newSingleThreadExecutor()
        val dispatcher = worker.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val entered = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {}
        val oldHits = AtomicInteger()
        val newHits = AtomicInteger()
        worker.execute { entered.countDown(); releaseWorker.await(5, TimeUnit.SECONDS) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(queue.enqueue(pending("k", "A"), "running", "done") { oldHits.incrementAndGet() })
            queue.cancelAll()
            assertTrue(queue.enqueue(pending("k", "B"), "running", "done B") { newHits.incrementAndGet() })
            releaseWorker.countDown()
            val result = queue.await("k", WebDavTaskStatus.COMPLETED)
            assertEquals("B", result.bookName)
            assertEquals("done B", result.message)
            assertEquals(0, oldHits.get()); assertEquals(1, newHits.get())
        } finally { releaseWorker.countDown(); scope.cancel(); dispatcher.close() }
    }

    @Test fun serviceStartFailureLeavesNoGhostAndAllowsRetry() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val hits = AtomicInteger()
        lateinit var queue: WebDavTaskQueue
        queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {
            assertEquals(WebDavTaskStatus.PENDING, queue.states.value.getValue("k").status)
            assertTrue(queue.states.value.getValue("k").active)
            if (starts.incrementAndGet() == 1) error("service blocked")
        }
        try {
            val thrown = runCatching { queue.enqueue(pending("k", "A"), "run", "done") { hits.incrementAndGet() } }.exceptionOrNull()
            assertEquals("service blocked", thrown?.message)
            val failed = queue.states.value.getValue("k")
            assertEquals(WebDavTaskStatus.FAILED, failed.status)
            assertFalse(failed.active)
            assertEquals(0, hits.get())
            assertTrue(queue.enqueue(pending("k", "B"), "run", "done") { hits.incrementAndGet() })
            assertEquals("B", queue.await("k", WebDavTaskStatus.COMPLETED).bookName)
            assertEquals(1, hits.get())
        } finally { scope.cancel(); dispatcher.close() }
    }

    @Test fun normalFailureCompletionAndFifoDoNotPoisonQueue() = fixture { queue, starts ->
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>() // only accessed on the single worker until terminal receipt
        try {
            assertTrue(queue.enqueue(pending("1"), "run1", "done1") { order += "1"; release.await() })
            queue.await("1", WebDavTaskStatus.RUNNING)
            assertTrue(queue.enqueue(pending("2", type = WebDavTaskType.THEME_PACKAGE_UPLOAD), "run2", "done2") { order += "2"; error("two") })
            assertTrue(queue.enqueue(pending("3", type = WebDavTaskType.BUBBLE_PACKAGE_UPLOAD), "run3", "done3") { order += "3" })
            release.complete(Unit)
            queue.await("3", WebDavTaskStatus.COMPLETED)
            assertEquals(listOf("1", "2", "3"), order)
            assertEquals("two", queue.states.value.getValue("2").message)
            assertFalse(queue.states.value.getValue("2").active)
            assertEquals(WebDavTaskStatus.FAILED, queue.states.value.getValue("2").status)
            assertTrue(queue.enqueue(pending("2", "second attempt"), "run", "done") { })
            assertEquals("second attempt", queue.await("2", WebDavTaskStatus.COMPLETED).bookName)
            assertEquals(4, starts.get())
        } finally { release.complete(Unit) }
    }

    @Test fun reentrantCancellationBeforeLazyStartRetiresOnlyOldOwner() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val oldHits = AtomicInteger()
        val newHits = AtomicInteger()
        lateinit var queue: WebDavTaskQueue
        queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {
            if (starts.incrementAndGet() == 1) {
                queue.cancelAll()
                assertTrue(queue.enqueue(pending("k", "B"), "run B", "done B") { newHits.incrementAndGet() })
            }
        }
        try {
            assertFalse(queue.enqueue(pending("k", "A"), "run A", "done A") { oldHits.incrementAndGet() })
            val done = queue.await("k", WebDavTaskStatus.COMPLETED)
            assertEquals("B", done.bookName)
            assertEquals("done B", done.message)
            assertEquals(0, oldHits.get())
            assertEquals(1, newHits.get())
            assertEquals(2, starts.get())
        } finally { scope.cancel(); dispatcher.close() }
    }

    @Test fun serviceFailureAfterReentrantReplacementCannotMarkReplacementFailed() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val newHits = AtomicInteger()
        lateinit var queue: WebDavTaskQueue
        queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {
            if (starts.incrementAndGet() == 1) {
                queue.cancelAll()
                assertTrue(queue.enqueue(pending("k", "B"), "run B", "done B") { newHits.incrementAndGet() })
                error("old A start failure")
            }
        }
        try {
            val thrown = runCatching { queue.enqueue(pending("k", "A"), "run A", "done A") { fail("A must not launch") } }.exceptionOrNull()
            assertEquals("old A start failure", thrown?.message)
            assertEquals("B", queue.await("k", WebDavTaskStatus.COMPLETED).bookName)
            assertEquals(1, newHits.get())
            assertEquals(2, starts.get())
        } finally { scope.cancel(); dispatcher.close() }
    }

    @Test fun cancelAllLeavesAlreadyTerminalAndAdmitsUnrelatedFreshKey() = fixture { queue, _ ->
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            assertTrue(queue.enqueue(pending("done"), "run", "done") {})
            val terminal = queue.await("done", WebDavTaskStatus.COMPLETED)
            assertTrue(queue.enqueue(pending("old"), "run", "done") {
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
            })
            entered.await()
            queue.cancelAll()
            assertEquals(terminal, queue.states.value.getValue("done"))
            assertTrue(queue.enqueue(pending("fresh"), "run", "good") {})
            assertEquals(WebDavTaskStatus.PENDING, queue.states.value.getValue("fresh").status)
            release.complete(Unit)
            assertEquals("good", queue.await("fresh", WebDavTaskStatus.COMPLETED).message)
            assertEquals(WebDavTaskStatus.CANCELLED, queue.states.value.getValue("old").status)
        } finally { release.complete(Unit) }
    }

    @Test fun cancelledScopeBeforeAdmissionDoesNotStartServiceOrLeaveGhost() {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val hits = AtomicInteger()
        val queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) { starts.incrementAndGet() }
        scope.cancel()
        try {
            assertFalse(queue.enqueue(pending("k"), "run", "done") { hits.incrementAndGet() })
            assertFalse(queue.states.value.getValue("k").active)
            assertEquals(WebDavTaskStatus.CANCELLED, queue.states.value.getValue("k").status)
            assertEquals(0, starts.get())
            assertEquals(0, hits.get())
        } finally { dispatcher.close() }
    }

    @Test fun cancellationCallbackAdmissionIsNotInRetiredSnapshot() = fixture { queue, _ ->
        val oldEntered = CompletableDeferred<Unit>()
        val admitted = CompletableDeferred<Boolean>()
        val oldOtherHits = AtomicInteger()
        val bHits = AtomicInteger()
        assertTrue(queue.enqueue(pending("same", "A"), "run A", "done A") {
            suspendCancellableCoroutine<Unit> { continuation ->
                continuation.invokeOnCancellation {
                    admitted.complete(queue.enqueue(pending("same", "B"), "run B", "done B") { bHits.incrementAndGet() })
                }
                oldEntered.complete(Unit)
            }
        })
        oldEntered.await()
        assertTrue(queue.enqueue(pending("old-other"), "run", "done") { oldOtherHits.incrementAndGet() })
        queue.cancelAll()
        assertTrue(admitted.await())
        val b = queue.await("same", WebDavTaskStatus.COMPLETED)
        assertEquals("B", b.bookName)
        assertEquals(1, bHits.get())
        assertEquals(0, oldOtherHits.get())
        assertEquals(WebDavTaskStatus.CANCELLED, queue.states.value.getValue("old-other").status)
    }

    @Test fun rejectedWorkerDispatchDoesNotLeaveActiveState() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {}
        val hits = AtomicInteger()
        dispatcher.close()
        try {
            queue.enqueue(pending("k"), "run", "done") { hits.incrementAndGet() }
            val terminal = withTimeout(5_000) { queue.states.first { it["k"]?.active == false }.getValue("k") }
            assertTrue(terminal.status == WebDavTaskStatus.CANCELLED || terminal.status == WebDavTaskStatus.FAILED)
            assertEquals(0, hits.get())
            queue.enqueue(pending("k", "retry"), "run", "done") { hits.incrementAndGet() }
            val retry = withTimeout(5_000) {
                queue.states.first { it["k"]?.bookName == "retry" && it["k"]?.active == false }.getValue("k")
            }
            assertTrue(retry.status == WebDavTaskStatus.CANCELLED || retry.status == WebDavTaskStatus.FAILED)
            assertEquals(0, hits.get())
        } finally { scope.cancel() }
    }

    @Test fun reentrantDifferentKeyCannotOvertakeEarlierAdmission() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val order = mutableListOf<String>()
        lateinit var queue: WebDavTaskQueue
        queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {
            if (starts.incrementAndGet() == 1) {
                assertTrue(queue.enqueue(pending("later"), "run later", "done later") { order += "later" })
            }
        }
        try {
            assertTrue(queue.enqueue(pending("first"), "run first", "done first") { order += "first" })
            queue.await("later", WebDavTaskStatus.COMPLETED)
            assertEquals(listOf("first", "later"), order)
            assertEquals(WebDavTaskStatus.COMPLETED, queue.states.value.getValue("first").status)
        } finally { scope.cancel(); dispatcher.close() }
    }

    @Test fun failedEarlierServiceStartReleasesReentrantDifferentKey() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val starts = AtomicInteger()
        val hits = AtomicInteger()
        lateinit var queue: WebDavTaskQueue
        queue = WebDavTaskQueue(scope, { "cancelled" }, { "error" }) {
            if (starts.incrementAndGet() == 1) {
                assertTrue(queue.enqueue(pending("later"), "run later", "done later") { hits.incrementAndGet() })
                error("first service failure")
            }
        }
        try {
            val thrown = runCatching { queue.enqueue(pending("first"), "run", "done") { fail("failed start") } }.exceptionOrNull()
            assertEquals("first service failure", thrown?.message)
            assertEquals(WebDavTaskStatus.FAILED, queue.states.value.getValue("first").status)
            assertEquals("done later", queue.await("later", WebDavTaskStatus.COMPLETED).message)
            assertEquals(1, hits.get())
        } finally { scope.cancel(); dispatcher.close() }
    }
}
