package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class AtomicSpeakCacheFenceTest {
    private class Publication {
        private var epoch = 1L
        @Synchronized fun mutate() { epoch++ }
        @Synchronized fun capture(): Long = epoch
        @Synchronized fun gate(expected: Long, action: () -> Boolean): Boolean {
            if (epoch != expected) throw CancellationException("retired publication")
            return action()
        }
    }

    @Test fun delayedOldBytesCannotPublishDuringUpdateOrDeleteCurrent() = runBlocking {
        val root = createTempDirectory("file-generation-write").toFile()
        try {
            val publication = Publication()
            val a = publication.capture()
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val old = File(root, "a.mp3")
            val new = File(root, "b.mp3")
            val late = async {
                runCatching {
                    AtomicSpeakCache.writeFenced(old, { publication.gate(a, it) }) { temp ->
                        temp.writeText("A")
                        ready.complete(Unit)
                        release.await()
                        true
                    }
                }.exceptionOrNull()
            }
            ready.await()
            publication.mutate()
            val b = publication.capture()
            assertTrue(AtomicSpeakCache.writeFenced(new, { publication.gate(b, it) }) { temp ->
                temp.writeText("B"); true
            })
            release.complete(Unit)
            assertTrue(late.await() is CancellationException)
            assertFalse(old.exists())
            assertEquals("B", new.readText())
            assertEquals(listOf(new), root.listFiles().orEmpty().toList())
        } finally { root.deleteRecursively() }
    }

    @Test fun disableEnableAbaDoesNotPermitOldInflightSameKeyToOverwrite() = runBlocking {
        val root = createTempDirectory("file-epoch-aba").toFile()
        try {
            val publication = Publication()
            val aEpoch = publication.capture()
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val target = File(root, "same-identity.mp3")
            val late = async {
                runCatching {
                    AtomicSpeakCache.writeFenced(target, { publication.gate(aEpoch, it) }) { temp ->
                        temp.writeText("old")
                        ready.complete(Unit)
                        release.await()
                        true
                    }
                }.exceptionOrNull()
            }
            ready.await()
            publication.mutate() // disabled
            publication.mutate() // enabled; stable persistent cache identity but distinct publication epoch
            val bEpoch = publication.capture()
            assertTrue(AtomicSpeakCache.writeFenced(target, { publication.gate(bEpoch, it) }) { temp ->
                temp.writeText("new"); true
            })
            release.complete(Unit)
            assertTrue(late.await() is CancellationException)
            assertEquals("new", target.readText())
            assertEquals(listOf(target), root.listFiles().orEmpty().toList())
        } finally { root.deleteRecursively() }
    }

    @Test fun retiredHitNeverOpensProducerAndCannotEraseNewOwner() = runBlocking {
        val root = createTempDirectory("file-hit-fence").toFile()
        try {
            val publication = Publication()
            val epoch = publication.capture()
            val target = File(root, "completed.mp3").apply { writeText("complete") }
            publication.mutate()
            assertTrue(runCatching {
                AtomicSpeakCache.writeFenced(target, { publication.gate(epoch, it) }) { error("retired hit cannot produce") }
            }.exceptionOrNull() is CancellationException)
            val current = publication.capture()
            assertTrue(AtomicSpeakCache.writeFenced(target, { publication.gate(current, it) }) { error("valid hit cannot produce") })
            assertEquals("complete", target.readText())
        } finally { root.deleteRecursively() }
    }
}
