package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.io.path.createTempDirectory

class AtomicSpeakCacheTest {
    @Test fun partialFailureAndCancellationCannotPublishOrPoisonReopen() = runBlocking {
        val root = createTempDirectory("cue_atomic").toFile()
        val target = File(root, "rate3.mp3")
        try {
            assertFalse(AtomicSpeakCache.write(target) { temp ->
                temp.writeText("partial")
                assertFalse(target.exists())
                false
            })
            assertFalse(target.exists())
            val cancelled = launch {
                AtomicSpeakCache.write(target) { temp ->
                    temp.writeText("partial cancellation")
                    currentCoroutineContext().cancel()
                    true
                }
            }
            cancelled.join()
            assertTrue(cancelled.isCancelled)
            assertFalse(target.exists())
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertTrue(AtomicSpeakCache.write(target) { temp ->
                temp.writeText("complete")
                assertFalse(target.exists())
                true
            })
            assertEquals("complete",target.readText())
            assertTrue(AtomicSpeakCache.write(target) { error("completed file must be reused") })
            assertEquals(listOf(target),root.listFiles().orEmpty().toList())

            val streamTarget = File(root, "stream.mp3")
            var opens = 0
            assertFalse(AtomicSpeakCache.writeStream(streamTarget) { opens++; null })
            assertEquals(1, opens)
            assertFalse(streamTarget.exists())
            val payload = byteArrayOf(0, 1, -1, 127, -128)
            var closed = false
            assertTrue(AtomicSpeakCache.writeStream(streamTarget) {
                opens++
                object : ByteArrayInputStream(payload) {
                    override fun close() { closed = true; super.close() }
                }
            })
            assertTrue(closed)
            assertArrayEquals(payload, streamTarget.readBytes())
            assertTrue(AtomicSpeakCache.writeStream(streamTarget) {
                error("exact completed FILE hit must not open stream")
            })
            assertEquals(2, opens)
            val failed = File(root, "failed.mp3")
            var failedClosed = false
            try {
                AtomicSpeakCache.writeStream(failed) {
                    object : java.io.InputStream() {
                        override fun read(): Int = throw IOException("synthetic stream error")
                        override fun close() { failedClosed = true }
                    }
                }
                fail("stream error should propagate")
            } catch (_: IOException) { }
            assertTrue(failedClosed)
            assertFalse(failed.exists())
            assertEquals(setOf(target, streamTarget), root.listFiles().orEmpty().toSet())

            val guarded = File(root, "guarded.wav")
            var promotions = 0
            assertTrue(AtomicSpeakCache.writeStreamGuarded(guarded, beforePromote = {
                promotions++
                assertFalse(guarded.exists())
            }, mayDeleteOwnedTemp = { true }) { ByteArrayInputStream(payload) })
            assertEquals(1, promotions)
            assertArrayEquals(payload, guarded.readBytes())
            assertTrue(AtomicSpeakCache.writeStreamGuarded(guarded,
                beforePromote = { error("cache hit must not promote") },
                mayDeleteOwnedTemp = { error("cache hit has no temporary file") }) {
                error("cache hit must not open producer")
            })
            val blocked = File(root, "blocked.wav")
            try {
                AtomicSpeakCache.writeStreamGuarded(blocked,
                    beforePromote = { throw IOException("fixture promotion blocked") },
                    mayDeleteOwnedTemp = { true }) { ByteArrayInputStream(payload) }
                fail("promotion guard must fail closed")
            } catch (_: IOException) { }
            assertFalse(blocked.exists())
            assertEquals(setOf(target, streamTarget, guarded), root.listFiles().orEmpty().toSet())

            // If an external ownership lease changed, abandon the private
            // temporary rather than deleting from a now-foreign directory.
            try {
                AtomicSpeakCache.writeStreamGuarded(blocked,
                    beforePromote = { throw IOException("fixture owner changed") },
                    mayDeleteOwnedTemp = { false }) { ByteArrayInputStream(payload) }
                fail("foreign owner must fail closed")
            } catch (_: IOException) { }
            assertFalse(blocked.exists())
            val abandoned = root.listFiles().orEmpty().filter { it.name.endsWith(".part") }
            assertEquals(1, abandoned.size)
            assertArrayEquals(payload, abandoned.single().readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
