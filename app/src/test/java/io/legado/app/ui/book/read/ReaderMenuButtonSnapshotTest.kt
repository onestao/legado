package io.legado.app.ui.book.read

import io.legado.app.data.entities.ReadMenuCustomButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ReaderMenuButtonSnapshotTest {
    private val builtin = ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SEARCH)
    private val custom = ReadMenuButtonConfig.ButtonRef(
        type = ReadMenuButtonConfig.TYPE_CUSTOM, id = "41",
        titleOverride = "Explicit title", iconPath = "/synthetic/day.png",
        nightIconPath = "/synthetic/night.svg",
    )
    private val layout = ReadMenuButtonConfig.ButtonLayout(listOf(builtin, custom), emptyList())

    @Test fun attachmentAndLatestRequestOwnPublication() {
        val owner = ReaderMenuButtonSnapshotOwner()
        assertNull(owner.begin())
        assertFalse(owner.accepts(null))
        owner.attach()
        val first = checkNotNull(owner.begin())
        assertTrue(owner.accepts(first))
        val next = checkNotNull(owner.begin())
        assertFalse(owner.accepts(first))
        assertTrue(owner.accepts(next))
        val foreign = ReaderMenuButtonSnapshotOwner().apply { attach() }.begin()
        assertFalse(owner.accepts(foreign))
        owner.detach()
        assertFalse(owner.accepts(next))
        assertNull(owner.begin())
        owner.attach()
        val replacement = checkNotNull(owner.begin())
        assertTrue(owner.accepts(replacement))
        assertFalse(owner.accepts(next))
    }

    @Test fun onlyCurrentCustomExecutionAndActualPublishedRefsAreAdmitted() {
        val owner = ReaderMenuButtonSnapshotOwner().apply { attach() }
        val prior = checkNotNull(owner.begin())
        val snapshot = ReaderMenuButtonSnapshot(layout, emptyMap(), true)
        assertTrue(owner.allows(snapshot, prior, builtin))
        assertTrue(owner.allows(snapshot, prior, custom))
        assertFalse(owner.allows(null, prior, custom))
        assertFalse(owner.allows(snapshot, prior, custom.copy(iconPath = "/unexpected")))
        val current = checkNotNull(owner.begin())
        assertTrue(owner.allows(snapshot, prior, builtin))
        assertFalse(owner.allows(snapshot, prior, custom))
        assertTrue(owner.allows(snapshot, current, custom))
        val replaced = ReaderMenuButtonSnapshot(layout.copy(firstRow = listOf(builtin)), emptyMap(), true)
        assertFalse(owner.allows(replaced, current, custom))
        owner.detach()
        assertFalse(owner.allows(snapshot, current, builtin))
        assertFalse(owner.allows(snapshot, current, custom))
    }

    @Test fun layoutAndDaoReadOnExactIoWorkerAndRetainOnlyConfiguredRecords() {
        val caller = Thread.currentThread()
        val worker = AtomicReference<Thread>()
        Executors.newSingleThreadExecutor { work ->
            Thread(work, "reader-menu-metadata-test").also(worker::set)
        }.asCoroutineDispatcher().use { io ->
            val row = ReadMenuCustomButton(id = 41, name = "Configured", iconPath = "/synthetic/source.png",
                updateTime = 99L)
            val unrelated = ReadMenuCustomButton(id = 42, name = "Not configured")
            val missing = custom.copy(id = "999")
            val savedLayout = layout.copy(secondRow = listOf(missing))
            var reads = 0
            val result = runBlocking {
                readReaderMenuButtonSnapshot(
                    readLayout = {
                        assertSame(worker.get(), Thread.currentThread())
                        assertNotSame(caller, Thread.currentThread())
                        savedLayout
                    },
                    readCustomButtons = {
                        assertSame(worker.get(), Thread.currentThread())
                        assertNotSame(caller, Thread.currentThread())
                        reads++
                        listOf(row, unrelated)
                    },
                    io = io,
                )
            }
            assertSame(caller, Thread.currentThread())
            assertEquals(1, reads)
            assertEquals(savedLayout, result.layout)
            assertEquals(setOf(41L), result.customButtons.keys)
            assertEquals(row, result.customButtons[41L])
            assertNotSame(row, result.customButtons[41L])
            row.name = "Changed after publication"
            assertEquals("Configured", result.customButtons[41L]?.name)
            assertEquals("Explicit title", result.layout.firstRow[1].titleOverride)
            assertEquals("/synthetic/day.png", result.layout.firstRow[1].iconPath)
            assertEquals("/synthetic/night.svg", result.layout.firstRow[1].nightIconPath)
            assertTrue(result.metadataAvailable)
        }
    }

    @Test fun builtinOnlyAndInvalidCustomIdNeverQueryDao() {
        val malformed = custom.copy(id = "not-an-id")
        val layouts = listOf(
            layout.copy(firstRow = listOf(builtin)),
            layout.copy(firstRow = listOf(builtin, malformed)),
        )
        layouts.forEach { savedLayout ->
            val result = runBlocking {
                readReaderMenuButtonSnapshot(
                    readLayout = { savedLayout },
                    readCustomButtons = { error("No valid configured custom ID") },
                )
            }
            assertEquals(savedLayout, result.layout)
            assertTrue(result.customButtons.isEmpty())
            assertTrue(result.metadataAvailable)
        }
    }

    @Test fun daoFailurePreservesExactLayoutAndReportsMissingMetadata() {
        val failure = IllegalStateException("synthetic database error")
        val received = AtomicReference<Exception>()
        val result = runBlocking {
            readReaderMenuButtonSnapshot(
                readLayout = { layout },
                readCustomButtons = { throw failure },
                onMetadataFailure = received::set,
            )
        }
        assertSame(failure, received.get())
        assertEquals(layout, result.layout)
        assertTrue(result.customButtons.isEmpty())
        assertFalse(result.metadataAvailable)
    }

    @Test fun cancellationIsNeverReportedAsMetadataSuccessOrFailureFallback() {
        val received = AtomicReference<Exception>()
        try {
            runBlocking {
                readReaderMenuButtonSnapshot(
                    readLayout = { layout },
                    readCustomButtons = { throw CancellationException("synthetic cancelled") },
                    onMetadataFailure = received::set,
                )
            }
            fail("Cancellation must escape")
        } catch (_: CancellationException) { }
        assertNull(received.get())
    }

    @Test fun cancelledBlockingDaoResultCannotPublishIntoNewAttachment() {
        val owner = ReaderMenuButtonSnapshotOwner().apply { attach() }
        val old = checkNotNull(owner.begin())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            runBlocking {
                val deferred = async(start = CoroutineStart.UNDISPATCHED) {
                    readReaderMenuButtonSnapshot(
                        readLayout = { layout },
                        readCustomButtons = {
                            entered.countDown()
                            check(release.await(5, TimeUnit.SECONDS))
                            listOf(ReadMenuCustomButton(id = 41))
                        },
                        io = io,
                    )
                }
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    owner.detach()
                    owner.attach()
                    val latest = checkNotNull(owner.begin())
                    deferred.cancel()
                    assertFalse(owner.accepts(old))
                    assertTrue(owner.accepts(latest))
                } finally { release.countDown() }
                try {
                    deferred.await()
                    fail("Cancelled IO result must not escape the dispatcher boundary")
                } catch (_: CancellationException) { }
            }
        }
    }

    @Test fun layoutReadFailureNeverInventsDefaultOrReadsDao() {
        val failure = IllegalStateException("synthetic preference error")
        try {
            runBlocking {
                readReaderMenuButtonSnapshot(
                    readLayout = { throw failure },
                    readCustomButtons = { error("Must not read DAO without known layout") },
                )
            }
            fail("Must not invent a replacement layout")
        } catch (error: IllegalStateException) {
            // Coroutine debug stacktrace recovery may clone the thrown
            // IllegalStateException, retaining the exact original as cause.
            assertTrue(error === failure || error.cause === failure)
        }
    }
}
