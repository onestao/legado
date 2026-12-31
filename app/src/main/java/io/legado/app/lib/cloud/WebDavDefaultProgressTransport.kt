package io.legado.app.lib.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Response
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Narrow request/response seam; tests use synthetic replies without a socket. */
internal data class WebDavProgressReply(
    val status: Int,
    val eTags: List<String> = emptyList(),
    val body: ByteArray? = null,
)

internal fun interface WebDavProgressExecutor {
    suspend fun execute(request: Request, guard: () -> Unit): WebDavProgressReply
}

private class ProgressTooLarge : IOException("Progress payload exceeds limit")
private class ProgressInvalid : IOException("Invalid progress response")

/** A permit is tied to one request and actual network exchange, not its logical URL. */
internal class WebDavProgressWirePermit(
    private val original: Request,
    private val guard: () -> Unit,
) {
    private val used = AtomicBoolean()
    fun wasUsed(): Boolean = used.get()
    fun admit(actual: Request) {
        // OkHttp transport interceptors must throw IOException rather than
        // leak a revocation/cancellation runtime exception onto its callback thread.
        try { guard() } catch (_: Exception) { throw IOException("Progress dispatch revoked") }
        if (original.url != actual.url || original.method != actual.method ||
            original.headers("Authorization") != actual.headers("Authorization") ||
            original.headers("If-Match") != actual.headers("If-Match") ||
            original.headers("If-None-Match") != actual.headers("If-None-Match") ||
            !used.compareAndSet(false, true)
        ) throw IOException("Progress request is not authorized for replay")
    }
}

internal fun interface WebDavProgressResponseConsumer {
    suspend fun consume(call: Call, guard: () -> Unit, parse: (Response) -> WebDavProgressReply): WebDavProgressReply
}

/** New isolated scope intentionally does not inherit the app's permissive
 * hostname verifier/trust manager, mutable interceptors or Cronet settings.
 * System TLS/DNS/proxy defaults apply; custom-DNS dependence is not proven. */
internal fun webDavDefaultProgressExecutor(): WebDavProgressExecutor =
    scopedWebDavDefaultProgressExecutor(OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build(),
        WebDavProgressResponseConsumer { call, guard, parse ->
            consumePrivateBackupResponse(call, guard, parse)
        })

/** Actual scoped client and parser; only response consumption is injectable
 * for isolated JVM loopback tests without Android preference infrastructure.
 * Production always enters with a fresh system-TLS OkHttp client (no Cronet). */
internal fun scopedWebDavDefaultProgressExecutor(
    base: OkHttpClient, consumer: WebDavProgressResponseConsumer,
): WebDavProgressExecutor {
    val client = base.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .cache(null)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val permit = request.tag(WebDavProgressWirePermit::class.java)
                ?: throw IOException("Missing progress dispatch permit")
            permit.admit(request)
            chain.proceed(request)
        }.build()
    return WebDavProgressExecutor { original, guard ->
        val permit = WebDavProgressWirePermit(original, guard)
        val request = original.newBuilder()
            .tag(WebDavProgressWirePermit::class.java, permit)
            .build()
        consumer.consume(client.newCall(request), guard) { response ->
            guard()
            if (!permit.wasUsed() || response.networkResponse == null || response.cacheResponse != null ||
                response.priorResponse != null || response.request.url != original.url || response.request.method != original.method)
                throw IOException("Progress response route unavailable")
            // Error bodies may include credentials or arbitrary provider data;
            // never read them or turn them into a success/missing classification.
            val bytes = if (request.method == "GET" && response.code == 200) {
                if (response.header("Content-Encoding")?.equals("identity", true) == false)
                    throw ProgressInvalid()
                val limit = DEFAULT_PROGRESS_MAX_BYTES
                val length = response.body.contentLength()
                if (length > limit) throw ProgressTooLarge()
                val source = response.body.source()
                if (source.request(limit + 1)) throw ProgressTooLarge()
                guard()
                val payload = source.readByteArray()
                if (length >= 0 && payload.size.toLong() != length) throw ProgressInvalid()
                payload
            } else null
            guard()
            WebDavProgressReply(response.code, response.headers("ETag"), bytes)
        }
    }
}

internal object UnsupportedWebDavProgressTransport : DefaultProgressTransport {
    override suspend fun fetch(path: String): DefaultProgressRead {
        currentCoroutineContext().ensureActive()
        return DefaultProgressRead.Failure(DefaultProgressFailure.UNSUPPORTED)
    }

    override suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite {
        currentCoroutineContext().ensureActive()
        return DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
    }
}

internal class WebDavDefaultProgressTransport(
    private val root: HttpUrl,
    private val authorization: String,
    private val verify: () -> Unit,
    private val requireUrl: (HttpUrl) -> Unit,
    private val executor: WebDavProgressExecutor,
) : DefaultProgressTransport {
    private fun guard() {
        try {
            verify()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw DefaultProgressRevokedException()
        }
    }

    private fun request(path: String): Request.Builder? {
        if (!isDefaultProgressPath(path) || !path.startsWith("bookProgress/")) return null
        val filename = path.removePrefix("bookProgress/")
        if (filename.isEmpty() || filename.contains('/')) return null
        // Existing AppCloudStorage produces an encoded, normalized filename.
        // Preserve percent encoding exactly once (not a raw nested path).
        val url = root.newBuilder().addPathSegment("bookProgress")
            .addEncodedPathSegment(filename).build()
        val parts = url.pathSegments
        val prefix = root.pathSegments.dropLast(1)
        if (parts.size != prefix.size + 2 || parts.take(prefix.size) != prefix ||
            parts[prefix.size] != "bookProgress" ||
            parts.last().let { it.isEmpty() || it == "." || it == ".." ||
                it.any { ch -> ch == '/' || ch == '\\' || ch.isISOControl() } }
        ) return null
        guard()
        requireUrl(url)
        return Request.Builder().url(url).header("Authorization", authorization)
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache, no-store")
    }

    private fun error(status: Int): DefaultProgressFailure = when (status) {
        401, 403 -> DefaultProgressFailure.AUTHORIZATION
        405, 501 -> DefaultProgressFailure.UNSUPPORTED
        else -> DefaultProgressFailure.HTTP
    }

    private fun failure(error: Exception): DefaultProgressFailure = when (error) {
        is DefaultProgressRevokedException -> DefaultProgressFailure.REVOKED
        is ProgressTooLarge -> DefaultProgressFailure.TOO_LARGE
        is ProgressInvalid, is IllegalArgumentException -> DefaultProgressFailure.INVALID
        else -> DefaultProgressFailure.NETWORK
    }

    override suspend fun fetch(path: String): DefaultProgressRead {
        val context = currentCoroutineContext()
        fun current() { context.ensureActive(); guard() }
        return try {
            current()
            val request = request(path)?.get()?.build()
                ?: return DefaultProgressRead.Failure(DefaultProgressFailure.INVALID)
            val response = executor.execute(request, ::current)
            current()
            when (response.status) {
                404 -> DefaultProgressRead.Absent
                200 -> {
                    val bytes = response.body ?: return DefaultProgressRead.Failure(DefaultProgressFailure.INVALID)
                    if (bytes.size > DEFAULT_PROGRESS_MAX_BYTES)
                        return DefaultProgressRead.Failure(DefaultProgressFailure.TOO_LARGE)
                    val eTag = response.eTags.singleOrNull()
                    if (eTag == null || !isStrongProgressETag(eTag))
                        return DefaultProgressRead.Failure(DefaultProgressFailure.UNSUPPORTED)
                    DefaultProgressRead.Found(bytes.copyOf(), eTag)
                }
                else -> DefaultProgressRead.Failure(error(response.status))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            context.ensureActive()
            try { current() } catch (revoked: DefaultProgressRevokedException) {
                return DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED)
            }
            DefaultProgressRead.Failure(failure(problem))
        }
    }

    override suspend fun conditionalWrite(
        path: String, bytes: ByteArray, expected: DefaultProgressVersion,
    ): DefaultProgressWrite {
        val context = currentCoroutineContext()
        fun current() { context.ensureActive(); guard() }
        return try {
            current()
            if (bytes.isEmpty()) return DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID)
            if (bytes.size > DEFAULT_PROGRESS_MAX_BYTES)
                return DefaultProgressWrite.Failure(DefaultProgressFailure.TOO_LARGE)
            val builder = request(path) ?: return DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID)
            when (expected) {
                DefaultProgressVersion.Absent -> builder.header("If-None-Match", "*")
                is DefaultProgressVersion.Match -> {
                    if (!isStrongProgressETag(expected.eTag))
                        return DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED)
                    builder.header("If-Match", expected.eTag)
                }
            }
            val payload = bytes.copyOf()
            val body = object : RequestBody() {
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength(): Long = payload.size.toLong()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    fun wireGuard() {
                        try { current() } catch (_: Exception) { throw IOException("Progress write revoked") }
                    }
                    var offset = 0
                    while (offset < payload.size) {
                        wireGuard()
                        val count = minOf(8192, payload.size - offset)
                        sink.write(payload, offset, count)
                        offset += count
                    }
                    wireGuard()
                }
            }
            val response = executor.execute(builder.put(body).build(), ::current)
            current()
            when (response.status) {
                200, 201, 204 -> DefaultProgressWrite.Ack
                409, 412 -> DefaultProgressWrite.Conflict
                else -> DefaultProgressWrite.Failure(error(response.status))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            context.ensureActive()
            try { current() } catch (revoked: DefaultProgressRevokedException) {
                return DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED)
            }
            DefaultProgressWrite.Failure(failure(problem))
        }
    }
}
