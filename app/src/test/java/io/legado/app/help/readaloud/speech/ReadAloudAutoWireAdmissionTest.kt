package io.legado.app.help.readaloud.speech

import kotlinx.coroutines.CancellationException
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ReadAloudAutoWireAdmissionTest {
    @Test fun claimIsNeverRefunded() {
        val guard = ReadAloudAutoWireAdmission {}
        guard.claimNetworkAttempt()
        assertTrue(runCatching { guard.claimNetworkAttempt() }.exceptionOrNull()
            is HttpTtsSingleWireAttemptExceededException)
    }

    @Test fun cancellationPreservesTypedCauseAndDoesNotAdmit() {
        var current = false
        val guard = ReadAloudAutoWireAdmission { if (!current) throw CancellationException("revoked") }
        val denied = runCatching { guard.claimNetworkAttempt() }.exceptionOrNull()
        assertTrue(denied is IOException)
        assertTrue(denied?.cause is CancellationException)
        current = true
        guard.claimNetworkAttempt()
        current = false
        val revoked = runCatching { guard.claimNetworkAttempt() }.exceptionOrNull()
        assertTrue(revoked?.cause is CancellationException)
    }

    @Test fun cancellationAfterClaimDoesNotRefund() {
        var calls = 0
        val guard = ReadAloudAutoWireAdmission { if (++calls == 2) throw CancellationException("revoked after claim") }
        assertTrue(runCatching { guard.claimNetworkAttempt() }.exceptionOrNull()?.cause is CancellationException)
        assertTrue(runCatching { guard.claimNetworkAttempt() }.exceptionOrNull() is HttpTtsSingleWireAttemptExceededException)
    }

    @Test fun racingAttemptsHaveOneWinner() {
        val guard = ReadAloudAutoWireAdmission {}
        val start = CountDownLatch(1)
        val winners = AtomicInteger()
        val denied = AtomicInteger()
        val workers = List(8) {
            thread {
                start.await()
                when (val error = runCatching { guard.claimNetworkAttempt() }.exceptionOrNull()) {
                    null -> winners.incrementAndGet()
                    is HttpTtsSingleWireAttemptExceededException -> denied.incrementAndGet()
                    else -> throw AssertionError("unexpected", error)
                }
            }
        }
        start.countDown()
        workers.forEach { it.join(3000); assertFalse(it.isAlive) }
        assertEquals(1, winners.get())
        assertEquals(7, denied.get())
    }

    @Test fun cloneOnlyGuardedBuilderAndKeepInterceptorOrdering() {
        val originalApp = Interceptor { throw AssertionError("No real network in fixture") }
        val originalNetwork = Interceptor { throw AssertionError("No real network in fixture") }
        val legacy = OkHttpClient.Builder()
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(originalApp).addNetworkInterceptor(originalNetwork)
            .build()
        val guarded = legacy.newBuilder().also { ReadAloudAutoWireAdmission {}.installOn(it) }.build()
        assertTrue(legacy.retryOnConnectionFailure)
        assertTrue(legacy.followRedirects)
        assertTrue(legacy.followSslRedirects)
        assertFalse(guarded.retryOnConnectionFailure)
        assertFalse(guarded.followRedirects)
        assertFalse(guarded.followSslRedirects)
        assertSame(Authenticator.NONE, guarded.authenticator)
        assertSame(Authenticator.NONE, guarded.proxyAuthenticator)
        assertSame(originalApp, guarded.interceptors[1])
        assertSame(originalNetwork, guarded.networkInterceptors[0])
        assertEquals(2, guarded.interceptors.size)
        assertEquals(2, guarded.networkInterceptors.size)
    }

    /** Exercise actual interceptor callback with a fake chain; no Call.execute/enqueue. */
    private class FakeChain(val ownedCall: Call) : Interceptor.Chain {
        var proceeded = 0
        override fun request(): Request = ownedCall.request()
        override fun proceed(request: Request): Response {
            proceeded++
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("synthetic").build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = ownedCall
        override fun connectTimeoutMillis(): Int = 1
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 1
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 1
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    @Test fun exactCallIsPublishedBeforeProceedWithoutRealIo() {
        var published: Call? = null
        val builder = OkHttpClient.Builder()
        ReadAloudAutoWireAdmission(onGuardedCallCreated = { published = it }) {}.installOn(builder)
        val client = builder.build()
        val call = client.newCall(Request.Builder().url("http://127.0.0.1:12345/unused").build())
        val chain = FakeChain(call)
        client.interceptors.first().intercept(chain)
        assertSame(call, published)
        assertEquals(1, chain.proceeded)
        assertFalse(call.isExecuted())
    }

    @Test fun revokedCallAtPublicationIsCanceledBeforeProceed() {
        val builder = OkHttpClient.Builder()
        ReadAloudAutoWireAdmission(onGuardedCallCreated = { throw CancellationException("owner revoked") }) {}
            .installOn(builder)
        val client = builder.build()
        val call = client.newCall(Request.Builder().url("http://127.0.0.1:12345/unused").build())
        val chain = FakeChain(call)
        val failure = runCatching { client.interceptors.first().intercept(chain) }.exceptionOrNull()
        assertTrue(failure?.cause is CancellationException)
        assertTrue(call.isCanceled())
        assertFalse(call.isExecuted())
        assertEquals(0, chain.proceeded)
    }
}
