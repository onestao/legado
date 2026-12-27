package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One logical chat playback only. An immutable, conservative route admission receipt.
 * A new user play creates a new budget; fallback never does. No persistence or billing claim.
 * The existing transport's own retry policy is outside this guard. */
internal class SpeechPlaybackAttemptBudget private constructor(
    private val admittedKeys: Set<String>
) {
    val hasRemaining: Boolean get() = admittedKeys.size < MAX_ROUTES

    fun canAdmit(route: SpeechRoute): Boolean =
        hasRemaining && SpeechVoiceAssigner.stableRouteKey(route) !in admittedKeys

    fun admit(route: SpeechRoute): SpeechPlaybackAttemptBudget? {
        if (!canAdmit(route)) return null
        return SpeechPlaybackAttemptBudget(admittedKeys + SpeechVoiceAssigner.stableRouteKey(route))
    }

    companion object {
        // At most one alternative after the initial route, even if there are many engines.
        private const val MAX_ROUTES = 2
        fun start(): SpeechPlaybackAttemptBudget = SpeechPlaybackAttemptBudget(emptySet())
    }
}

internal data class SpeechRouteAttemptOutcome<T : Any>(
    val value: T? = null,
    val fallback: SpeechRoute? = null
)

/** The actual chat fallback loop, also exercisable with purely local synthetic attempts.
 * Cancellation after an attempt is observed before success publication or another admission. */
internal suspend fun <T : Any> boundedSpeechRoutePlayback(
    initial: SpeechRoute,
    attempt: suspend (SpeechRoute, SpeechPlaybackAttemptBudget) -> SpeechRouteAttemptOutcome<T>
): T? {
    var budget = SpeechPlaybackAttemptBudget.start()
    var next = initial
    while (true) {
        currentCoroutineContext().ensureActive()
        budget = budget.admit(next) ?: return null
        val result = attempt(next, budget)
        currentCoroutineContext().ensureActive()
        result.value?.let { return it }
        next = result.fallback ?: return null
    }
}
