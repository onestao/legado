package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.CancellationException
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** A new HTTP request must not conceal a second possibly billable wire attempt. */
internal class HttpTtsSingleWireAttemptExceededException :
    IOException("自动离线切换：该次音频请求可能已发送，未自动重复请求")

/**
 * One ownership gate per guarded AnalyzeUrl, not one per OkHttp client/exchange.
 * A claimed attempt is never refunded: once the chain starts we cannot know
 * whether the provider received or charged it, even if the response is lost.
 * The playback owner remains responsible for suppressing a second logical
 * cue invocation across newly created AnalyzeUrl instances.
 */
internal class ReadAloudAutoWireAdmission(
    private val onGuardedCallCreated: ((Call) -> Unit)? = null,
    private val requireCurrent: () -> Unit
) {
    private val claimed = AtomicBoolean(false)

    internal fun checkCurrent() {
        try {
            requireCurrent()
        } catch (cancelled: CancellationException) {
            // Preserve the typed cause for HttpTtsSingleRequestExecutor while
            // respecting OkHttp's interceptor contract (IOException).
            throw IOException("朗读网络策略已变化", cancelled)
        }
    }

    internal fun claimNetworkAttempt() {
        checkCurrent()
        if (!claimed.compareAndSet(false, true)) throw HttpTtsSingleWireAttemptExceededException()
        // Cancellation after claim is conservatively consumed, never reopened.
        checkCurrent()
    }

    /** Only used with the guarded AUTO client after removing Cronet. */
    fun installOn(builder: OkHttpClient.Builder) = with(builder) {
        retryOnConnectionFailure(false)
        followRedirects(false)
        followSslRedirects(false)
        authenticator(Authenticator.NONE)
        proxyAuthenticator(Authenticator.NONE)
        // Lead the application chain, before any inherited transport interceptor.
        interceptors().add(0, Interceptor { chain ->
            val call = chain.call()
            try {
                checkCurrent()
                onGuardedCallCreated?.invoke(call)
                checkCurrent()
            } catch (cancelled: CancellationException) {
                call.cancel()
                throw IOException("朗读网络策略已变化", cancelled)
            } catch (failure: IOException) {
                call.cancel()
                throw failure
            }
            chain.proceed(chain.request())
        })
        // Final network interceptor, immediately before the HTTP exchange;
        // this also rejects any follow-up not covered by OkHttp switches.
        addNetworkInterceptor { chain ->
            claimNetworkAttempt()
            chain.proceed(chain.request())
        }
    }
}
