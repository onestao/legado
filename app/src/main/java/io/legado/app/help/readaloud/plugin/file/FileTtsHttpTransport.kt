package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsHttpBridge
import io.legado.tts.plugin.api.TtsPluginCancelledException
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Immutable HTTP request value passed to [FilePluginHttpTransport].
 * `toString()` deliberately omits header values, query values, and body bytes.
 */
class FilePluginHttpRequest(
    val url: String,
    val method: String,
    headers: Map<String, String> = emptyMap(),
    body: ByteArray? = null,
    val contentType: String? = null,
    val connectTimeoutMs: Int = FileTtsManifestParser.DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Int = FileTtsManifestParser.DEFAULT_READ_TIMEOUT_MS
) {
    val headers: Map<String, String> = freezeMap(headers)
    private val bodyBytes: ByteArray? = body?.copyOf()

    val body: ByteArray?
        get() = bodyBytes?.copyOf()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FilePluginHttpRequest) return false
        return url == other.url &&
            method == other.method &&
            headers == other.headers &&
            (bodyBytes contentEquals other.bodyBytes) &&
            contentType == other.contentType &&
            connectTimeoutMs == other.connectTimeoutMs &&
            readTimeoutMs == other.readTimeoutMs
    }

    override fun hashCode(): Int {
        var result = url.hashCode()
        result = 31 * result + method.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + connectTimeoutMs
        result = 31 * result + readTimeoutMs
        return result
    }

    override fun toString(): String {
        val parsed = url.toHttpUrlOrNull()
        val safeTarget = if (parsed != null) {
            "${FileTtsOrigin.fromHttpUrl(parsed).displayUri}${parsed.encodedPath}(queryCount=${parsed.querySize})"
        } else {
            "<redacted-url>"
        }
        return "FilePluginHttpRequest(method=$method, target=$safeTarget, " +
            "headerNames=${headers.keys}, bodyBytes=${bodyBytes?.size ?: 0}, " +
            "hasContentType=${contentType != null}, connectTimeoutMs=$connectTimeoutMs, readTimeoutMs=$readTimeoutMs)"
    }
}

/**
 * Immutable HTTP response value returned from [FilePluginHttpTransport].
 * `toString()` deliberately omits header values and body bytes.
 */
class FilePluginHttpResponse(
    val code: Int,
    headers: Map<String, List<String>>,
    body: ByteArray,
    val contentType: String?
) {
    val headers: Map<String, List<String>> = freezeMap(
        headers.mapValues { freezeList(it.value) }
    )
    private val bodyBytes: ByteArray = body.copyOf()

    val body: ByteArray
        get() = bodyBytes.copyOf()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FilePluginHttpResponse) return false
        return code == other.code &&
            headers == other.headers &&
            bodyBytes.contentEquals(other.bodyBytes) &&
            contentType == other.contentType
    }

    override fun hashCode(): Int {
        var result = code
        result = 31 * result + headers.hashCode()
        result = 31 * result + bodyBytes.contentHashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "FilePluginHttpResponse(code=$code, headerNames=${headers.keys}, " +
            "bodyBytes=${bodyBytes.size}, hasContentType=${contentType != null})"
}

/**
 * Constrained HTTP transport port for declarative file TTS plugins.
 * Implementations MUST explicitly guarantee no-redirect behavior, streaming response caps,
 * single wire attempt (no hidden retries), and strict HTTPS certificate/hostname verification.
 */
interface FilePluginHttpTransport {
    val enforcesNoRedirects: Boolean
    val enforcesStreamingResponseLimit: Boolean
    val enforcesSingleAttempt: Boolean
    val enforcesStrictHttps: Boolean

    fun execute(
        request: FilePluginHttpRequest,
        maxResponseBytes: Int,
        cancellation: TtsCancellationSignal
    ): FilePluginHttpResponse
}

/**
 * Standalone strict-HTTPS OkHttp transport guaranteeing:
 * - TLS-only (`MODERN_TLS`, `COMPATIBLE_TLS`; no `CLEARTEXT`) with strict CA & hostname verification.
 * - `followRedirects = false`, `followSslRedirects = false`, `retryOnConnectionFailure = false`.
 * - `CookieJar.NO_COOKIES`, `Authenticator.NONE`, `proxyAuthenticator(Authenticator.NONE)`.
 * - Per-call network wire gate preventing OkHttp's internal `RetryAndFollowUpInterceptor` from
 *   issuing a second request (e.g. on HTTP 503/408 with `Retry-After: 0`).
 * - Cancellation-aware bounded streaming read.
 */
class OkHttpFilePluginHttpTransport private constructor(
    private val baseClient: OkHttpClient
) : FilePluginHttpTransport {

    /** Production constructor using the platform's default strict CA trust store & hostname verifier. */
    constructor() : this(buildStrictHttpsClient(null, null))

    override val enforcesNoRedirects: Boolean = true
    override val enforcesStreamingResponseLimit: Boolean = true
    override val enforcesSingleAttempt: Boolean = true
    override val enforcesStrictHttps: Boolean = true

    override fun execute(
        request: FilePluginHttpRequest,
        maxResponseBytes: Int,
        cancellation: TtsCancellationSignal
    ): FilePluginHttpResponse {
        cancellation.throwIfCancelled()
        if (maxResponseBytes <= 0) {
            throw FileTtsPluginException("无效的响应大小上限：$maxResponseBytes")
        }

        val networkAttempts = AtomicInteger(0)
        val capturedEarlyResponse = AtomicReference<FilePluginHttpResponse?>(null)

        val client = baseClient.newBuilder()
            .connectTimeout(request.connectTimeoutMs.coerceIn(1_000, 60_000).toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(request.readTimeoutMs.coerceIn(1_000, 120_000).toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .addNetworkInterceptor { chain ->
                // Hard wire gate: OkHttp's RetryAndFollowUpInterceptor retries 503/408 with Retry-After: 0
                // even when retryOnConnectionFailure(false) is set. Intercept at network layer to stop at 1 call.
                if (networkAttempts.incrementAndGet() > 1) {
                    throw SingleAttemptBlockedException()
                }
                val response = chain.proceed(chain.request())
                if (response.code == 503 || response.code == 408) {
                    capturedEarlyResponse.compareAndSet(
                        null,
                        FilePluginHttpResponse(
                            code = response.code,
                            headers = response.headers.toMultimap(),
                            body = ByteArray(0),
                            contentType = response.header("Content-Type")
                        )
                    )
                    response.close()
                    throw SingleAttemptBlockedException()
                }
                response
            }
            .build()

        val method = request.method.uppercase()
        val okRequest = try {
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (k, v) -> builder.addHeader(k, v) }
            val body = when (method) {
                "POST" -> (request.body ?: ByteArray(0)).toRequestBody(request.contentType?.toMediaTypeOrNull())
                "GET" -> null
                else -> throw FileTtsPluginException("不支持的 HTTP 方法：$method")
            }
            builder.method(method, body).build()
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (_: IllegalArgumentException) {
            throw FileTtsPluginException("HTTP 请求构造失败（URL 或请求头非法）", cause = null, retryable = false)
        }

        val callActive = AtomicBoolean(true)
        val call = client.newCall(okRequest)
        cancellation.setOnCancelListener {
            if (callActive.get()) {
                call.cancel()
            }
        }

        return try {
            cancellation.throwIfCancelled()
            call.execute().use { response ->
                val contentLength = response.body.contentLength()
                if (contentLength > maxResponseBytes.toLong()) {
                    throw FileTtsPluginException(
                        "响应 Content-Length ($contentLength bytes) 超过上限 ($maxResponseBytes bytes)",
                        cause = null,
                        retryable = false
                    )
                }
                val bytes = readBounded(response.body.byteStream(), maxResponseBytes, cancellation)
                val headers = LinkedHashMap<String, List<String>>(response.headers.toMultimap())
                FilePluginHttpResponse(
                    code = response.code,
                    headers = headers,
                    body = bytes,
                    contentType = response.header("Content-Type")
                )
            }
        } catch (cancelled: TtsPluginCancelledException) {
            throw cancelled
        } catch (_: SingleAttemptBlockedException) {
            capturedEarlyResponse.get()
                ?: throw FileTtsPluginException("单次请求保护拦截了隐藏重试", cause = null, retryable = false)
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (e: IOException) {
            if (cancellation.isCancelled) {
                throw TtsPluginCancelledException("文件 TTS 请求已取消")
            }
            throw when (e) {
                is SSLException -> FileTtsPluginException(
                    "HTTPS 证书或主机名校验失败",
                    cause = null,
                    retryable = false
                )
                is SocketTimeoutException -> FileTtsPluginException(
                    "HTTP 请求超时",
                    cause = null,
                    retryable = true
                )
                is UnknownHostException -> FileTtsPluginException(
                    "域名解析失败",
                    cause = null,
                    retryable = true
                )
                else -> FileTtsPluginException(
                    "HTTP 网络传输失败（${e.javaClass.simpleName}）",
                    cause = null,
                    retryable = true
                )
            }
        } finally {
            callActive.set(false)
        }
    }

    private fun readBounded(
        input: java.io.InputStream,
        maxBytes: Int,
        cancellation: TtsCancellationSignal
    ): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            cancellation.throwIfCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            total += count.toLong()
            if (total > maxBytes.toLong()) {
                throw FileTtsPluginException(
                    "响应体读取超过上限 ($maxBytes bytes)，已立即中止",
                    cause = null,
                    retryable = false
                )
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private class SingleAttemptBlockedException : IOException("single-attempt gate")

    companion object {
        private val TLS_ONLY_SPECS = listOf(
            ConnectionSpec.MODERN_TLS,
            ConnectionSpec.COMPATIBLE_TLS
        )

        /**
         * Controlled test factory allowing loopback tests to trust an ephemeral CA while keeping
         * strict default hostname verification, TLS-only specs, no cookies, no redirects, and no retries.
         */
        internal fun forLoopbackTest(
            sslSocketFactory: SSLSocketFactory,
            trustManager: X509TrustManager
        ): OkHttpFilePluginHttpTransport =
            OkHttpFilePluginHttpTransport(buildStrictHttpsClient(sslSocketFactory, trustManager))

        private fun buildStrictHttpsClient(
            sslSocketFactory: SSLSocketFactory?,
            trustManager: X509TrustManager?
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectionSpecs(TLS_ONLY_SPECS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
            if (sslSocketFactory != null && trustManager != null) {
                builder.sslSocketFactory(sslSocketFactory, trustManager)
            }
            return builder.build()
        }
    }
}

/**
 * Disabled adapter over the host's [TtsHttpBridge].
 *
 * Host `OkHttpTtsHttpBridge` inherits `mediaHttpClient` (`HttpHelper.kt:39,43,105-107` /
 * `SSLHelper.kt:38,70`) which enables automatic retries, permissive certificate validation,
 * and permissive hostname verification. Arbitrary `TtsHttpBridge` implementations also default
 * `executeDetailed` to `execute()`. G2 rejects all calls through this adapter unconditionally.
 */
class TtsHttpBridgeFileTransport(
    private val bridge: TtsHttpBridge
) : FilePluginHttpTransport {

    override val enforcesNoRedirects: Boolean = false
    override val enforcesStreamingResponseLimit: Boolean = false
    override val enforcesSingleAttempt: Boolean = false
    override val enforcesStrictHttps: Boolean = false

    override fun execute(
        request: FilePluginHttpRequest,
        maxResponseBytes: Int,
        cancellation: TtsCancellationSignal
    ): FilePluginHttpResponse {
        cancellation.throwIfCancelled()
        throw FileTtsPluginException(
            "宿主 TtsHttpBridge（${bridge.javaClass.simpleName}）未提供单次发送、严格 HTTPS 校验与受限流式读取保证，G2 已禁用该适配路径",
            cause = null,
            retryable = false
        )
    }
}
