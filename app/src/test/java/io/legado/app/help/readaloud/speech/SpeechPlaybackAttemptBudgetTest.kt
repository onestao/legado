package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeechPlaybackAttemptBudgetTest {
    private fun http(id: String, tone: String = "voice") =
        SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = id, toneID = tone)

    @Test fun aThenBThenAStopsWithoutSecondAdmission() = runBlocking {
        val a = http("1")
        val b = http("2")
        val calls = mutableListOf<SpeechRoute>()
        val result = boundedSpeechRoutePlayback<String>(a) { route, _ ->
            calls += route
            SpeechRouteAttemptOutcome(fallback = if (route == a) b else a)
        }
        assertNull(result)
        assertEquals(listOf(a, b), calls)
    }

    @Test fun thirdDistinctRouteIsNotAnImplicitRetry() = runBlocking {
        val a = http("1")
        val b = http("2")
        val c = http("3")
        val calls = mutableListOf<SpeechRoute>()
        assertNull(boundedSpeechRoutePlayback<String>(a) { route, _ ->
            calls += route
            SpeechRouteAttemptOutcome(fallback = if (route == a) b else c)
        })
        assertEquals(listOf(a, b), calls)
    }

    @Test fun exactRouteIdentityRejectsAliasesButRetainsDistinctVoice() {
        val a = http("01")
        val start = SpeechPlaybackAttemptBudget.start()
        val admitted = checkNotNull(start.admit(a))
        assertTrue(start.canAdmit(a)) // Immutable, fresh explicit owner.
        assertFalse(admitted.canAdmit(http("1").copy(speakerName = "Renamed", source = "manual")))
        assertTrue(admitted.canAdmit(http("1", "different")))
        val plugin = SpeechRoute(engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = "Pack.Engine", toneID = "v")
        val pluginBudget = checkNotNull(start.admit(plugin))
        assertFalse(pluginBudget.canAdmit(plugin.copy(engineValue = "pack.engine")))
    }

    @Test fun cancellationAfterAttemptCannotPublishSuccessOrAdmitFallback() = runBlocking {
        val a = http("1")
        val b = http("2")
        val calls = mutableListOf<SpeechRoute>()
        var published = false
        val cancelled = launch {
            boundedSpeechRoutePlayback<String>(a) { route, _ ->
                calls += route
                currentCoroutineContext().cancel()
                SpeechRouteAttemptOutcome(value = "stale", fallback = b)
            }
            published = true
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertFalse(published)
        assertEquals(listOf(a), calls)
    }

    @Test fun newExplicitPlaybackHasIndependentBudgetAndSuccessIsTerminal() = runBlocking {
        val a = http("1")
        val b = http("2")
        val calls = mutableListOf<SpeechRoute>()
        repeat(2) {
            val result = boundedSpeechRoutePlayback<String>(a) { route, _ ->
                calls += route
                SpeechRouteAttemptOutcome(value = "local fixture", fallback = b)
            }
            assertEquals("local fixture", result)
        }
        assertEquals(listOf(a, a), calls)
    }
}
