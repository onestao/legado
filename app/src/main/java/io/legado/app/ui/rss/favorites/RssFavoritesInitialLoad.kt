package io.legado.app.ui.rss.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Room's invalidation Flow can remain silent (not emit, complete or throw),
 * e.g. after its real database is closed. A missing first accepted value is
 * a load failure, not empty favorites. Keep one normal continuous subscription;
 * do not perform an independent query/reopen the database or guess from isOpen.
 * This helper is called only from the lifecycle-owned Main collector.
 */
internal suspend fun <T> Flow<T>.collectFavoritesWithInitialResult(
    onValue: (T) -> Boolean,
    onFailure: (Exception) -> Unit
) = coroutineScope {
    val first = CompletableDeferred<Unit>()
    val collector = launch {
        try {
            collect { value ->
                currentCoroutineContext().ensureActive()
                if (onValue(value)) first.complete(Unit)
            }
            currentCoroutineContext().ensureActive()
            // A Room observation is continuous. Unexpected normal completion
            // is also unavailable data, not a successful empty snapshot.
            onFailure(IOException("RSS favorites observation ended"))
            first.complete(Unit)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            onFailure(error)
            first.complete(Unit)
        }
    }
    if (withTimeoutOrNull(INITIAL_RESULT_TIMEOUT_MS) { first.await(); true } != true &&
        !first.isCompleted) {
        // Cancel the silent subscription before exposing retry; a late result
        // must never replace the explicit failed state. Parent cancellation
        // (STOP/recreate/retry) is not an error and propagates normally.
        currentCoroutineContext().ensureActive()
        collector.cancel()
        onFailure(IOException("RSS favorites initial result timed out"))
    }
    collector.join()
}

// Six seconds for first publication only. Slow devices can explicitly retry;
// never mark unknown/slow data Empty and never time out normal ongoing changes.
private const val INITIAL_RESULT_TIMEOUT_MS = 6_000L
