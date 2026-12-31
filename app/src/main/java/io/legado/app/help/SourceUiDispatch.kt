package io.legado.app.help

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** Optional source action's real UI admission. Null is the existing legacy
 * behavior, with no dispatcher or timing changes. An Explore receipt must
 * only be evaluated at the actual main-thread destination. */
internal fun sourceUiCommit(admission: (() -> Boolean)?, action: () -> Unit): Boolean {
    if (admission != null && !admission()) return false
    action()
    return true
}

internal fun dispatchSourceUi(admission: (() -> Boolean)?, action: () -> Unit) =
    dispatchSourceUiWith(admission, { Looper.myLooper() == Looper.getMainLooper() },
        { Handler(Looper.getMainLooper()).post(it) }, action)

internal fun dispatchSourceUiWith(
    admission: (() -> Boolean)?, isMain: () -> Boolean, post: (Runnable) -> Boolean,
    action: () -> Unit,
) {
    if (admission == null) {
        action()
    } else if (isMain()) {
        sourceUiCommit(admission, action)
    } else {
        post { sourceUiCommit(admission, action) }
    }
}

/** Only for existing synchronous source APIs which return a real result or
 * require proof that a verifier was launched before the worker parks.
 * Never wait on Main; denied admission cannot fabricate a launch/result. */
internal fun <T> requireSourceUiDispatch(admission: (() -> Boolean)?, action: () -> T): T =
    requireSourceUiDispatchWith(admission, { Looper.myLooper() == Looper.getMainLooper() },
        { Handler(Looper.getMainLooper()).post(it) }, action)

internal fun <T> requireSourceUiDispatchWith(
    admission: (() -> Boolean)?, isMain: () -> Boolean, post: (Runnable) -> Boolean,
    action: () -> T,
): T {
    if (admission == null) return action()
    fun commit(): T {
        if (!admission()) throw CancellationException("Source UI owner revoked")
        return action()
    }
    if (isMain()) return commit()
    val task = FutureTask<T> { commit() }
    if (!post(task)) throw CancellationException("Main UI unavailable")
    try {
        return task.get()
    } catch (e: InterruptedException) {
        task.cancel(false)
        Thread.currentThread().interrupt()
        throw CancellationException("Source UI dispatch interrupted").apply { initCause(e) }
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}
