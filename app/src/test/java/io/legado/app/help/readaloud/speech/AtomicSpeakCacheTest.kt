package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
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
        } finally {
            root.deleteRecursively()
        }
    }
}
