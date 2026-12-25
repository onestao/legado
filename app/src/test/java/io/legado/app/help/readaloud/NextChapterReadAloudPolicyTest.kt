package io.legado.app.help.readaloud

import io.legado.app.help.readaloud.speech.AtomicSpeakCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class NextChapterReadAloudPolicyTest {
    @Test fun onlyNaturalAdjacentHandoffMatchesOriginalOwner() {
        val owner = NextChapterReadAloudOwner("book-a", 3, 4, 17)
        assertTrue(owner.sourceMatches("book-a", 3, 17, true))
        assertFalse(owner.sourceMatches("book-a", 3, 17, false))
        assertFalse(owner.sourceMatches("book-b", 3, 17, true))
        assertFalse(owner.sourceMatches("book-a", 3, 18, true))
        assertFalse(owner.sourceMatches("book-a", 4, 17, true))
        assertTrue(owner.entryMatches("book-a", 4, true, true))
        assertFalse(owner.entryMatches("book-a", 4, true, false))
        assertFalse(owner.entryMatches("book-a", 5, true, true))
        assertFalse(owner.entryMatches("book-a", 4, false, true))
        assertFalse(owner.entryMatches("book-b", 4, true, true))
    }

    @Test fun existingContentSkipsRetryAndMissingContentRetriesExactlyOnce() = runBlocking {
        var value: String? = "existing"
        var waits = 0
        var retries = 0
        suspend fun read() = awaitNextReadAloudChapter({ true }, { value }, { waits++ }, { retries++ })
        assertEquals("existing", read())
        assertEquals(0, waits)
        assertEquals(0, retries)
        value = null
        assertNull(read())
        assertEquals(1, waits)
        assertEquals(1, retries)
        assertEquals("refreshed", awaitNextReadAloudChapter({ true }, { value }, {}, { retries++; value = "refreshed" }))
        assertEquals(2, retries)
    }

    @Test fun staleOwnerAndCancellationNeverRetryOrReturnCandidate() = runBlocking {
        var active = true
        var retries = 0
        assertNull(awaitNextReadAloudChapter({ active }, { null as String? }, { active = false }, { retries++ }))
        assertEquals(0, retries)
        active = true
        val cancelled = runCatching {
            awaitNextReadAloudChapter({ active }, { null as String? }, { throw CancellationException("fixture") }, { retries++ })
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(0, retries)
        assertNull(awaitNextReadAloudChapter({ active }, { if (active) null else "stale" }, {}, { active = false }))
    }

    @Test fun readerFailurePayloadNeverEntersSpeculativeAiOrSpeech() {
        listOf("", "获取正文失败\n网络错误", "加载正文失败\n没有书源", "Load content canceled\nbook changed")
            .forEach { assertTrue(isReadAloudContentFailure(it)) }
        assertFalse(isReadAloudContentFailure("这是测试章节正文。"))
    }

    @Test fun exactPrefetchCacheReusedAndFailedProducerNeverPromotesPrimarySilence() = runBlocking {
        val dir = Files.createTempDirectory("role-prefetch-cache").toFile()
        try {
            val primary = readAloudSpeakFileKey("fixture chapter", "engine", "voice", "1.0", "synthetic cue")
            val current = readAloudSpeakFileKey("fixture chapter", "engine", "voice", "1.0", "synthetic cue")
            val differentVoice = readAloudSpeakFileKey("fixture chapter", "engine", "voice-2", "1.0", "synthetic cue")
            val differentRate = readAloudSpeakFileKey("fixture chapter", "engine", "voice", "1.2", "synthetic cue")
            assertEquals(primary, current)
            assertNotEquals(primary, differentVoice)
            assertNotEquals(primary, differentRate)
            val target = dir.resolve(primary)
            assertFalse(AtomicSpeakCache.write(target) { it.writeText("partial"); false })
            assertFalse(target.exists())
            val effects = ReadAloudSynthesisEffects(prefetch = true)
            assertFalse(effects.permitErrorSilence); assertFalse(effects.learnLoudness); assertFalse(effects.markInvalidRoute)
            assertTrue(AtomicSpeakCache.write(target) { it.writeText("fixture synthetic result"); true })
            var repeats = 0
            assertTrue(AtomicSpeakCache.write(dir.resolve(current)) { repeats++; false })
            assertEquals(0, repeats)
            assertEquals("fixture synthetic result", dir.resolve(current).readText())
            assertFalse(dir.resolve(differentVoice).exists())
            assertFalse(dir.resolve(differentRate).exists())
            val normal = ReadAloudSynthesisEffects(prefetch = false)
            assertTrue(normal.permitErrorSilence); assertTrue(normal.learnLoudness); assertTrue(normal.markInvalidRoute)
        } finally { dir.deleteRecursively() }
    }
}
