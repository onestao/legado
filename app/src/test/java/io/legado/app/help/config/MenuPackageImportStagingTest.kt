package io.legado.app.help.config

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class MenuPackageImportStagingTest {
    private fun archive(vararg files: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for ((name, bytes) in files) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun fixture() = archive("navigation.json" to "{}".toByteArray(), "icons/one.svg" to "<svg/>".toByteArray())

    private fun withRoot(body: (File) -> Unit) {
        val root = Files.createTempDirectory("menu-staging-test-").toFile()
        try {
            val untouched = File(root, "unrelated.keep").apply { writeText("unchanged") }
            body(root)
            assertEquals(listOf("unrelated.keep"), root.list()!!.sorted())
            assertEquals("unchanged", untouched.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun rejected(root: File, bytes: ByteArray, limits: MenuPackageImportLimits = MenuPackageImportLimits()) {
        var called = false
        try {
            runBlocking {
                stageMenuPackage({ root }, { ByteArrayInputStream(bytes) }, "missing", limits) {
                    called = true
                }
            }
            fail("Expected invalid archive rejection")
        } catch (_: IOException) { }
        assertFalse(called)
    }

    @Test fun validArchiveCopiesExactBytesOnIoAndCleansOwnStage() = withRoot { root ->
        val input = fixture()
        val caller = Thread.currentThread()
        var staged: File? = null
        runBlocking {
            val result = importMenuPackageStaged({
                assertNotSame(caller, Thread.currentThread()); root
            }, {
                assertNotSame(caller, Thread.currentThread()); ByteArrayInputStream(input)
            }, "missing") { file ->
                assertNotSame(caller, Thread.currentThread())
                staged = file
                assertTrue(file.name.endsWith(".zip"))
                assertArrayEquals(input, file.readBytes())
                42
            }
            assertEquals(42, result)
        }
        assertFalse(staged!!.exists())
    }

    @Test fun redWrapperPreservesOriginalBytesAndValidatesPayload() = withRoot { root ->
        val original = byteArrayOf(0x52, 0x45, 0x44, 0) + fixture()
        runBlocking { importMenuPackageStaged({ root }, { ByteArrayInputStream(original) }, "missing") {
            assertArrayEquals(original, it.readBytes())
        } }
    }

    @Test fun missingAndEmptyInputDoNotReachImporter() = withRoot { root ->
        var called = false
        try {
            runBlocking { importMenuPackageStaged({ root }, { null }, "source missing") { called = true } }
            fail()
        } catch (e: IOException) { assertEquals("source missing", e.message) }
        assertFalse(called)
        rejected(root, byteArrayOf())
    }

    @Test fun compressedAndExpandedBoundsRejectBeforeImporter() = withRoot { root ->
        val bytes = archive("payload" to ByteArray(4096))
        rejected(root, bytes, MenuPackageImportLimits(archiveBytes = bytes.size - 1L))
        rejected(root, bytes, MenuPackageImportLimits(entryBytes = 4095L))
        val two = archive("one" to ByteArray(1024), "two" to ByteArray(1024))
        rejected(root, two, MenuPackageImportLimits(entryBytes = 1024L, expandedBytes = 2047L))
        rejected(root, two, MenuPackageImportLimits(entries = 1))
    }

    @Test fun rejectsTraversalCaseCollisionAndFileParentConflict() = withRoot { root ->
        rejected(root, archive("../escape" to byteArrayOf(1)))
        rejected(root, archive("/escape" to byteArrayOf(1)))
        rejected(root, archive("A" to byteArrayOf(1), "a" to byteArrayOf(2)))
        rejected(root, archive("a" to byteArrayOf(1), "a/child" to byteArrayOf(2)))
        rejected(root, archive("a\\child" to byteArrayOf(2)))
    }

    @Test fun rejectsInvalidZipAndCentralLocalDisagreement() = withRoot { root ->
        rejected(root, "fake content".toByteArray())
        val original = archive("name" to byteArrayOf(1))
        val localOnly = original.copyOf().apply { this[30] = 'x'.code.toByte() }
        rejected(root, localOnly)
        rejected(root, original.copyOf(original.size - 15))
    }


    @Test fun rejectsStoredMemberCorruptionEvenWhenCentralCrcUnchanged() = withRoot { root ->
        val payload = byteArrayOf(40, 41, 42)
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                val entry = ZipEntry("name").apply {
                    method = ZipEntry.STORED
                    size = payload.size.toLong()
                    compressedSize = size
                    crc = CRC32().also { it.update(payload) }.value
                }
                zip.putNextEntry(entry)
                zip.write(payload)
                zip.closeEntry()
            }
        }.toByteArray()
        // Local header 30 bytes + exact name length (no extra fields).
        val offset = 30 + (bytes[26].toInt() and 255) + ((bytes[27].toInt() and 255) shl 8) +
            (bytes[28].toInt() and 255) + ((bytes[29].toInt() and 255) shl 8)
        assertEquals(payload[0], bytes[offset])
        bytes[offset] = (bytes[offset] + 1).toByte()
        rejected(root, bytes)
    }

    @Test fun validExplicitDirectoryAndExactByteCeiling() = withRoot { root ->
        val zip = archive("icons/" to byteArrayOf(), "icons/one" to byteArrayOf(1, 2, 3))
        runBlocking {
            stageMenuPackage({ root }, { ByteArrayInputStream(zip) }, "missing",
                MenuPackageImportLimits(archiveBytes = zip.size.toLong(), entryBytes = 3, expandedBytes = 3, entries = 2)) {
                assertArrayEquals(zip, it.readBytes())
            }
        }
    }

    @Test fun importExceptionStillCleansStaging() = withRoot { root ->
        val expected = IllegalStateException("domain failure")
        try {
            runBlocking { importMenuPackageStaged({ root }, { ByteArrayInputStream(fixture()) }, "missing") {
                throw expected
            } }
            fail()
        } catch (e: IllegalStateException) {
            // Coroutine debug stacktrace recovery may copy this exception,
            // but the original domain failure must still be the actual cause.
            assertTrue("importer failure identity or recovered original cause", e === expected || e.cause === expected)
        }
    }

    @Test fun cancelDuringCopyClosesSourceDoesNotCallImporterAndCleans() = withRoot { root ->
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val imported = AtomicBoolean(false)
        val input = object : InputStream() {
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                b[off] = 1
                return 1
            }
            override fun close() { closed.set(true) }
        }
        runBlocking {
            val job = async {
                importMenuPackageStaged({ root }, { input }, "missing") { imported.set(true) }
            }
            entered.await()
            job.cancel()
            release.countDown()
            job.join()
        }
        assertTrue(closed.get())
        assertFalse(imported.get())
    }

    @Test fun twoStageCallsSerializeAndUseDistinctDirectories() = withRoot { root ->
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val paths = mutableListOf<String>()
        runBlocking {
            val first = async {
                importMenuPackageStaged({ root }, { ByteArrayInputStream(fixture()) }, "missing") {
                    val simultaneous = active.incrementAndGet(); peak.updateAndGet { old -> maxOf(old, simultaneous) }
                    synchronized(paths) { paths.add(it.parent!!) }
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    active.decrementAndGet()
                }
            }
            entered.await()
            val second = async {
                importMenuPackageStaged({ root }, { ByteArrayInputStream(fixture()) }, "missing") {
                    val simultaneous = active.incrementAndGet()
                    peak.updateAndGet { old -> maxOf(old, simultaneous) }
                    synchronized(paths) { paths.add(it.parent!!) }
                    active.decrementAndGet()
                }
            }
            delay(30)
            release.countDown()
            first.await()
            second.await()
        }
        assertEquals(1, peak.get())
        assertEquals(2, paths.distinct().size)
    }
}
