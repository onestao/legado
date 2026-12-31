package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Exercise the real SDK XML parser instead of AGP's mockable android.jar.
// The bounded raster/decoder seams and actual executor assertions remain intact.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [28])
class MenuIconAssetStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
    private val bounds = MenuIconAssetStore.RasterBounds(3, 4, "image/png")
    private val ioWorker = AtomicReference<Thread>()
    private lateinit var callerThread: Thread

    private fun assertIoWorker() {
        // Coroutine debugging can decorate Thread.name. Object identity proves
        // the work ran on the injected executor, not merely a similarly named thread.
        val expected = ioWorker.get()
        assertNotNull("Injected IO worker has been created", expected)
        assertSame(expected, Thread.currentThread())
        assertNotSame(callerThread, Thread.currentThread())
    }

    private fun fixture(
        maxBytes: Long = 256,
        probe: (File) -> MenuIconAssetStore.RasterBounds? = { bounds },
        validate: suspend (File, String, String) -> Boolean = { _, _, _ -> true },
        block: suspend (MenuIconAssetStore, File) -> Unit,
    ) {
        callerThread = Thread.currentThread()
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "asset-test-io").also { ioWorker.set(it) }
        }.asCoroutineDispatcher().use { io ->
            val directory = temporary.newFolder()
            val store = MenuIconAssetStore(directory, { error("URI not needed in storage seam") },
                { file ->
                    assertIoWorker()
                    probe(file)
                },
                { file, mime, revision ->
                    assertIoWorker()
                    validate(file, mime, revision)
                }, io, maxBytes)
            runBlocking { block(store, directory) }
        }
    }

    private suspend fun MenuIconAssetStore.store(bytes: ByteArray = png): MenuIconStoredAsset =
        saveStream {
            assertIoWorker()
            object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    assertIoWorker()
                    return super.read(b, off, len)
                }
                override fun close() {
                    assertIoWorker()
                    super.close()
                }
            }
        }

    private suspend inline fun <reified T : Throwable> expectFailure(crossinline block: suspend () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.name}")
        } catch (e: Throwable) {
            if (e !is T) throw e
        }
    }

    @Test fun contentAddressAndDuplicateAndIdentity() = fixture { store, dir ->
        val one = store.store()
        val two = store.store()
        assertEquals(one, two)
        assertEquals(one, store.snapshot(one.path))
        assertTrue(File(one.path).name.matches(Regex("menu-icon-[a-f0-9]{64}\\.png")))
        assertEquals(listOf(File(one.path)), dir.listFiles()!!.toList())
        assertArrayEquals(png, File(one.path).readBytes())
    }

    @Test fun changedLegacyBytesWithSameSizeAndTimestamp() = fixture { store, dir ->
        val legacy = File(dir, "legacy.ico").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val one = store.snapshot(legacy.path)!!
        val lastModified = legacy.lastModified()
        legacy.writeBytes(byteArrayOf(3, 2, 1))
        assertTrue(legacy.setLastModified(lastModified))
        val two = store.snapshot(legacy.path)!!
        assertNotEquals(one.revision, two.revision)
        assertEquals(one.path, two.path)
        assertNull(store.snapshot(dir.path))
        assertNull(store.snapshot(File(dir, "missing").path))
        assertNull(store.snapshot(""))
    }

    @Test fun copyErrorAndOverLimitAndEmptyClearOnlyStaging() = fixture { store, dir ->
        val foreign = File(dir, "foreign").apply { writeText("untouched") }
        expectFailure<IllegalArgumentException> { store.store(ByteArray(257)) }
        expectFailure<IllegalArgumentException> { store.store(byteArrayOf()) }
        expectFailure<IOException> {
            store.saveStream { object : InputStream() {
                override fun read(): Int = throw IOException("broken stream")
            } }
        }
        assertEquals(listOf(foreign), dir.listFiles()!!.toList())
        assertEquals("untouched", foreign.readText())
    }

    @Test fun magicAndBoundsAreInsufficientWithoutDecodeValidation() = fixture(
        validate = { _, mime, _ -> assertEquals("image/png", mime); false }
    ) { store, dir ->
        expectFailure<IllegalArgumentException> { store.store() }
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun oversizedRasterMetadataRejectsBeforeDecode() = fixture(
        probe = { MenuIconAssetStore.RasterBounds(9000, 1, "image/png") },
        validate = { _, _, _ -> error("Must not invoke decoder on oversize") }
    ) { store, dir ->
        expectFailure<IllegalArgumentException> { store.store() }
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun formatMismatchRejectsBeforeDecode() = fixture(
        probe = { MenuIconAssetStore.RasterBounds(10, 10, "image/jpeg") },
        validate = { _, _, _ -> error("Must not invoke decoder on mismatched type") }
    ) { store, dir ->
        expectFailure<IllegalArgumentException> { store.store() }
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun svgStructureValidationAndForeignXmlRejection() = fixture { store, dir ->
        val svg = store.store("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><path d="M0 0"/></svg>""".toByteArray())
        assertTrue(svg.path.endsWith(".svg"))
        expectFailure<IllegalArgumentException> { store.store("<other/>".toByteArray()) }
        expectFailure<IllegalArgumentException> { store.store("<svg><path></svg>".toByteArray()) }
        expectFailure<IllegalArgumentException> { store.store("""<!DOCTYPE svg [<!ENTITY x SYSTEM "file:///etc/passwd">]><svg>&x;</svg>""".toByteArray()) }
        expectFailure<IllegalArgumentException> { store.store("""<svg viewBox="0 0 -1 10"/>""".toByteArray()) }
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun cancellationDuringValidationDoesNotPublish() {
        val entered = CompletableDeferred<Unit>()
        fixture(validate = { _, _, _ -> entered.complete(Unit); kotlinx.coroutines.awaitCancellation() }) { store, dir ->
            kotlinx.coroutines.coroutineScope {
                val job = launch { store.store() }
                entered.await()
                job.cancelAndJoin()
            }
            assertEquals(0, dir.listFiles()!!.size)
        }
    }

    @Test fun cleanupRequiresCommitAndNoStillReferencesAndManagedContent() = fixture { store, dir ->
        val asset = store.store()
        val path = asset.path
        assertFalse(store.cleanupAfterCommit(path, false, emptySet()))
        assertFalse(store.cleanupAfterCommit(path, true, setOf(path)))
        assertFalse(store.cleanupAfterCommit(path, true, setOf(File(dir, "./"+File(path).name).path)))
        val foreign = File(dir, "icon_123.png").apply { writeBytes(png) }
        assertFalse(store.cleanupAfterCommit(foreign.path, true, emptySet()))
        val other = temporary.newFile(File(path).name).apply { writeBytes(png) }
        assertFalse(store.cleanupAfterCommit(other.path, true, emptySet()))
        assertTrue(File(path).isFile)
        assertTrue(store.cleanupAfterCommit(path, true, emptySet()))
        assertFalse(File(path).exists())
        assertTrue(foreign.isFile)
        assertTrue(other.isFile)
    }

    @Test fun damagedContentAddressIsNeverOverwrittenOrDeleted() = fixture { store, _ ->
        val asset = store.store()
        val file = File(asset.path)
        val damaged = byteArrayOf(7,8,9)
        file.writeBytes(damaged)
        expectFailure<IllegalStateException> { store.store() }
        assertFalse(store.cleanupAfterCommit(asset.path, true, emptySet()))
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun modifiedDuringDecoderValidationFailsWithoutPublication() = fixture(
        validate = { file, _, _ -> file.appendBytes(byteArrayOf(4)); true }
    ) { store, dir ->
        expectFailure<IllegalStateException> { store.store() }
        assertEquals(0, dir.listFiles()!!.size)
    }
}
