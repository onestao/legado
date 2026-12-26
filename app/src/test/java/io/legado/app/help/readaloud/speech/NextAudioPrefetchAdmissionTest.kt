package io.legado.app.help.readaloud.speech

import org.junit.Assert.*
import org.junit.Test

class NextAudioPrefetchAdmissionTest {
    @Test fun queueOwnerRejectsBookSourceSessionAndGenerationReplacement() {
        val owner = NextAudioQueueOwner("synthetic-a", 7, 20L, 21L)
        assertTrue(owner.matches("synthetic-a", 7, 20L, 21L))
        assertFalse(owner.matches("synthetic-b", 7, 20L, 21L))
        assertFalse(owner.matches("synthetic-a", 8, 20L, 21L))
        assertFalse(owner.matches("synthetic-a", 7, 22L, 21L))
        assertFalse(owner.matches("synthetic-a", 7, 20L, 23L))
        assertFalse(owner.matches(null, 7, 20L, 21L))
    }

    @Test fun sameOwnerResumeAdoptsReadyFirstAndNeverRedispatchesAmbiguousKey() {
        val admission = NextAudioPrefetchAdmission()
        val original = listOf("first", "second", "third")
        assertTrue(admission.bind(original))
        assertEquals(NextAudioPrefetchAdmission.Decision.START, admission.decide("first", false))
        // Paused before second admitted; first finished and cache is independently revalidated.
        assertTrue(admission.bind(original))
        assertEquals(NextAudioPrefetchAdmission.Decision.READY, admission.decide("first", true))
        assertEquals(NextAudioPrefetchAdmission.Decision.START, admission.decide("second", false))
        // If cancelled or failed after admission, no speculative duplicate on resume.
        assertTrue(admission.bind(original))
        assertEquals(NextAudioPrefetchAdmission.Decision.STOP, admission.decide("second", false))
        // If exact bytes subsequently visible, they may be adopted, not synthesized again.
        assertEquals(NextAudioPrefetchAdmission.Decision.READY, admission.decide("second", true))
        assertEquals(NextAudioPrefetchAdmission.Decision.START, admission.decide("third", false))
    }

    @Test fun finitePlanCannotExpandReorderOrRearmAfterTerminal() {
        val admission = NextAudioPrefetchAdmission()
        assertFalse(admission.bind(emptyList()))
        assertFalse(admission.bind(listOf("first", "first")))
        assertTrue(admission.bind(listOf("first", "second")))
        assertFalse(admission.bind(listOf("first", "second", "foreign")))
        assertFalse(admission.bind(listOf("second", "first")))
        assertEquals(NextAudioPrefetchAdmission.Decision.STOP, admission.decide("foreign", false))
        assertEquals(NextAudioPrefetchAdmission.Decision.STOP, admission.decide("foreign", true))
        admission.finish()
        assertTrue(admission.finished)
        assertFalse(admission.bind(listOf("first", "second")))
        assertEquals(NextAudioPrefetchAdmission.Decision.STOP, admission.decide("first", true))
    }

    @Test fun fileWarmRetainsOriginalDistinctChapterBudgetButStreamStillCapped() {
        val requests = listOf("0", "0") + (1..20).map(Int::toString)
        val file = orderedNextChapterAudioRequests(requests, fileMode = true) { it }
        val stream = orderedNextChapterAudioRequests(requests, fileMode = false) { it }
        assertEquals((0..20).map(Int::toString), file)
        assertEquals(file.take(8), stream)
        val admission = NextAudioPrefetchAdmission()
        assertTrue(admission.bind(file))
        assertEquals(file.size, file.count { admission.decide(it, false) == NextAudioPrefetchAdmission.Decision.START })
        assertTrue(file.all { admission.decide(it, false) == NextAudioPrefetchAdmission.Decision.STOP })
        assertEquals(NextAudioPrefetchAdmission.Decision.STOP, admission.decide("new", false))
    }
}
