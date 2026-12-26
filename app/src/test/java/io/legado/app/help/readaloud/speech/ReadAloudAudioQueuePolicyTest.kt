package io.legado.app.help.readaloud.speech

import org.junit.Assert.*
import org.junit.Test

class ReadAloudAudioQueuePolicyTest {
    private val configured = SpeechRoute(SpeechRoute.ENGINE_HTTP, "fictional-http", speakerName = "narrator")
    private val actor = SpeechRoute(SpeechRoute.ENGINE_PLUGIN, "fictional-offline", toneID = "actor", emotionTag = "calm")

    @Test fun configuredNarratorAndUnassignedRoutesAgreeBetweenNextAndActive() {
        for (role in listOf(null, "narrator", "character", "thought")) {
            assertEquals(configured, preferredChapterAudioRoute(configured, true, role, null, provisional = true))
            assertEquals(configured, preferredChapterAudioRoute(configured, true, role, null))
            assertEquals(configured, preferredChapterAudioRoute(configured, false, role, actor) { error("no role lookup") })
        }
        assertNull(preferredChapterAudioRoute(null, true, "narrator", null))
    }

    @Test fun committedAssignmentsAreFreshAndNeverLockedToProvisionalIdentity() {
        val changedVoice = actor.copy(toneID = "different", emotionTag = "tense")
        for (role in listOf("character", "thought")) {
            val prefetch = preferredChapterAudioRoute(configured, true, role, actor, provisional = true) {
                error("a projected character must not require a committed mapping")
            }
            assertEquals(actor, prefetch)
            assertEquals(prefetch, preferredChapterAudioRoute(configured, true, role, actor) { actor })
            assertNotEquals(prefetch, preferredChapterAudioRoute(configured, true, role, actor) { changedVoice })
            assertEquals(configured, preferredChapterAudioRoute(configured, true, role, actor) { null })
        }
        assertEquals(actor, preferredChapterAudioRoute(configured, true, "narrator", actor) {
            error("narrator must not use character lookup")
        })
    }

    private data class Cue(val index: Int, val key: String)

    @Test fun prefetchPrefixPrioritizesFirstUniqueKeysAndHasFixedBudget() {
        val requests = listOf(Cue(0, "a"), Cue(1, "a"), Cue(2, "b")) +
            (3..20).map { Cue(it, "$it") }
        val prefix = nextChapterAudioPrefix(requests) { it.key }
        assertEquals(8, prefix.size)
        assertEquals(listOf(0, 2, 3, 4, 5, 6, 7, 8), prefix.map { it.index })
        assertEquals(emptyList<Cue>(), nextChapterAudioPrefix(emptyList<Cue>()) { it.key })
    }

    @Test fun exactCachedFirstCueCanQueueBeforeLaterAndDoesNotRepeatSameFile() {
        val chunk = listOf(Cue(0, "first"), Cue(1, "slow"), Cue(2, "first"), Cue(3, "later"))
        val split = checkNotNull(cachedStartupBatch(chunk, true, { it.key == "first" }, { it.key }))
        assertEquals(chunk.first(), split.first)
        assertEquals(chunk.drop(1), split.remaining)
        assertEquals(listOf(chunk[1], chunk[3]), split.remainingToPrepare)
        assertNull(cachedStartupBatch(chunk, true, { false }, { it.key }))
        assertNull(cachedStartupBatch(chunk, false, { true }, { it.key }))
        assertNull(cachedStartupBatch(listOf(chunk.first()), true, { true }, { it.key }))
    }
}
