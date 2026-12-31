package io.legado.app.help.readaloud.speech

import android.content.Context
import android.os.Build
import io.legado.app.constant.AppPattern
import io.legado.app.BuildConfig
import com.script.ScriptException
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.dns.DnsScope
import io.legado.app.model.analyzeRule.AnalyzeUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.mozilla.javascript.WrappedException
import java.io.IOException
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ProtocolException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.regex.PatternSyntaxException
import javax.net.ssl.SSLException

class AudioDecodeException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The guarded AUTO transport cannot authorize arbitrary network-capable source scripts. */
internal class HttpTtsGuardUnsupportedException :
    IOException("自动离线切换暂不支持此脚本或 WebSocket 音源，请选择可受控的音源或普通朗读模式")

class HttpTtsRequestException(
    val probeStatus: HttpTtsProbeStatus,
    val sanitizedReason: String,
    val httpCode: Int = -1,
    cause: Throwable? = null
) : IOException(sanitizedReason, cause)

data class HttpTtsRequestOptions(
    val readTimeoutMs: Long,
    val callTimeoutMs: Long? = null,
    val allowWebSocket: Boolean = true,
    val dnsScope: DnsScope = DnsScope.MEDIA
)

/**
 * Shared single-request HTTP TTS executor used by both formal playback and voice preview.
 * Handles headers, login state, loginCheckJs, NextEdge explicit-voice exception, media DNS,
 * WebSocket, contentType validation, and sanitized error classification without retries or caching.
 */
object HttpTtsSingleRequestExecutor {

    private val authKeywordRegex = Regex(
        """(unauthorized|forbidden|login|signin|auth|token|cookie|expired|apikey|api_key|credential|未登录|登录|鉴权|认证|授权|密钥|过期)""",
        RegexOption.IGNORE_CASE
    )
    private val secretRedactRegex = Regex(
        """(?i)(bearer\s+\S+|authorization\s*[:=]\s*\S+|cookie\s*[:=]\s*[^;\s]+|(?:api[_-]?key|token|secret|password|key)\s*[:=]\s*\S+)"""
    )
    private val queryUrlRedactRegex = Regex("""https?://\S+""")

    suspend fun executeSingle(
        httpTts: HttpTTS,
        speakText: String,
        speakSpeed: Int,
        route: SpeechRoute?,
        options: HttpTtsRequestOptions,
        readAloudRequestGuard: (() -> Unit)? = null,
        onGuardedCallCreated: ((Call) -> Unit)? = null
    ): Response {
        readAloudRequestGuard?.invoke()
        val source = if (readAloudRequestGuard == null) httpTts else httpTts.copy()
        val checkJs = source.loginCheckJs?.takeUnless {
            NextEdgeVoiceCatalog.isExplicitVoice(source, route?.toneID)
        }
        if (readAloudRequestGuard != null) {
            val header = source.header.orEmpty().trimStart()
            if (!source.jsLib.isNullOrBlank() || !checkJs.isNullOrBlank() ||
                header.startsWith("@js:", true) || header.startsWith("<js>", true) ||
                AppPattern.JS_PATTERN.matcher(source.url).find()) throw HttpTtsGuardUnsupportedException()
        }
        val analyzeUrl = AnalyzeUrl(
            source.url,
            dnsScope = options.dnsScope,
            speakText = speakText,
            speakSpeed = speakSpeed,
            currentToneID = route?.toneID,
            currentSpeakerName = route?.speakerName,
            currentEmotionName = route?.emotionName,
            currentEmotionTag = route?.emotionTag,
            currentSpeechRouteJson = route?.toJson(),
            source = source,
            readTimeout = options.readTimeoutMs,
            callTimeout = options.callTimeoutMs,
            allowWebSocket = options.allowWebSocket && readAloudRequestGuard == null,
            coroutineContext = currentCoroutineContext(),
            readAloudRequestGuard = readAloudRequestGuard,
            onGuardedCallCreated = if (readAloudRequestGuard != null) onGuardedCallCreated else null
        )
        val response = runCatching {
            analyzeUrl.getResponseAwait().let { raw ->
                currentCoroutineContext().ensureActive()
                if (!checkJs.isNullOrBlank()) {
                    analyzeUrl.evalJS(checkJs, raw) as Response
                } else {
                    raw
                }
            }
        }.getOrElse { throwable ->
            currentCoroutineContext().ensureActive()
            if (readAloudRequestGuard != null) {
                generateSequence(throwable) { it.cause }.filterIsInstance<CancellationException>()
                    .firstOrNull()?.let { throw it }
                readAloudRequestGuard()
                throw throwable
            }
            if (!checkJs.isNullOrBlank()) {
                val errResponse = analyzeUrl.getErrResponse(throwable)
                try {
                    (analyzeUrl.evalJS(checkJs, errResponse) as Response).also {
                        if (it.code == 500) {
                            throw throwable
                        }
                    }
                } catch (_: Throwable) {
                    throw throwable
                }
            } else {
                throw throwable
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            readAloudRequestGuard?.invoke()
        } catch (t: Throwable) { response.close(); throw t }
        validateAudioResponse(source, response)
        return response
    }

    /**
     * DEBUG disposable synthetic FILE probe only. Deliberately NOT the normal
     * AnalyzeUrl/client route: its shared client supports redirects, retries,
     * custom rule headers and Cronet. No real provider route uses this method.
     * The fixture ledger must durably authorize its one send before calling.
     */
    internal suspend fun executeFixtureLoopbackSingle(
        context: Context,
        authority: RouteFixtureAuthority,
        port: Int,
        expectedBytes: Int,
        expectedSha256: String
    ): ByteArray = withContext(Dispatchers.IO) {
        requireFixtureLoopbackOwner(context, authority)
        require(port in 1024..65535)
        require(expectedBytes in 44..2_000_000 && expectedSha256.matches(Regex("[a-f0-9]{64}")))
        val endpoint = "http://127.0.0.1:$port/v3-fixture/audio"
        val request = Request.Builder().url(endpoint).get()
            .header("Accept", "audio/wav").header("Accept-Encoding", "identity")
            .build()
        val url = request.url
        check(url.scheme == "http" && url.host == "127.0.0.1" && url.port == port &&
            url.encodedPath == "/v3-fixture/audio" && url.query == null && url.fragment == null &&
            url.username.isEmpty() && url.password.isEmpty())
        val attempted = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns { host ->
                check(host == "127.0.0.1") { "Synthetic loopback host only" }
                listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            }
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionSpecs(listOf(ConnectionSpec.CLEARTEXT))
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            // This sole fixture-local network guard rejects any second wire
            // attempt, including HTTP follow-ups not covered by retry=false.
            // It adds no headers, no credentials, and performs no other I/O.
            .addNetworkInterceptor { chain ->
                val next = chain.request()
                if (next.url != url || next.method != "GET" || next.body != null ||
                    next.header("Authorization") != null || next.header("Cookie") != null ||
                    next.header("Proxy-Authorization") != null ||
                    !attempted.compareAndSet(false, true)
                ) throw ProtocolException("Unexpected synthetic HTTP follow-up")
                chain.proceed(next)
            }
            .build()
        try {
            currentCoroutineContext().ensureActive()
            requireFixtureLoopbackOwner(context, authority)
            client.newCall(request).execute().use { response ->
                check(attempted.get() && response.request.url == url &&
                    response.priorResponse == null && response.cacheResponse == null)
                // Use the production validator with inert, unpersisted synthetic
                // metadata only; no BaseSource rules/login state are consulted.
                validateAudioResponse(HttpTTS(id = 0L, name = "Synthetic fixture",
                    url = endpoint, contentType = "audio/wav"), response)
                check(response.code == 200 && response.body.contentLength() == expectedBytes.toLong())
                val bytes = ByteArray(expectedBytes)
                response.body.byteStream().use { input ->
                    var offset = 0
                    while (offset < bytes.size) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(bytes, offset, bytes.size - offset)
                        check(read > 0) { "Truncated synthetic WAV" }
                        offset += read
                    }
                    check(input.read() == -1) { "Oversize synthetic WAV" }
                }
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                check(sha == expectedSha256)
                check(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE")
                currentCoroutineContext().ensureActive()
                requireFixtureLoopbackOwner(context, authority)
                bytes
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    internal fun requireFixtureLoopbackOwner(context: Context, authority: RouteFixtureAuthority) {
        check(BuildConfig.DEBUG && context.packageName == "io.legado.app.tts.test" &&
            context.applicationInfo.uid == android.os.Process.myUid() &&
            Build.VERSION.SDK_INT == 36 &&
            (Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk")) &&
            Build.FINGERPRINT == authority.fingerprint &&
            authority.ownerToken.matches(Regex("[a-f0-9]{48}")))
        val marker = File(context.dataDir.canonicalFile, "route-execution-fixture-owner")
        check(marker.parentFile == context.dataDir.canonicalFile &&
            marker.canonicalFile == marker.absoluteFile && marker.isFile &&
            marker.length() == 48L && marker.readText() == authority.ownerToken)
    }

    internal fun validateAudioResponse(httpTts: HttpTTS, response: Response) {
        if (!response.isSuccessful) {
            val code = response.code
            val snippet = runCatching { response.peekBody(1_024).string() }.getOrDefault("")
            response.close()
            val (status, reason) = when (code) {
                401, 403 -> HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG to "需要登录或认证失效 (HTTP $code)"
                408, 429, 502, 503, 504 -> HttpTtsProbeStatus.TRANSIENT_FAILURE to "服务暂时不可用或限流 (HTTP $code)"
                else -> {
                    if (authKeywordRegex.containsMatchIn(snippet)) {
                        HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG to "需要登录或配置 (HTTP $code)"
                    } else {
                        HttpTtsProbeStatus.UNAVAILABLE to "接口返回错误 (HTTP $code)"
                    }
                }
            }
            throw HttpTtsRequestException(status, reason, httpCode = code)
        }

        val rawContentType = response.header("Content-Type").orEmpty()
        val mime = rawContentType.substringBefore(';').trim().lowercase()
        val textLike = mime == "application/json" ||
            mime.startsWith("text/") ||
            mime == "application/xml" ||
            mime == "application/xhtml+xml"
        if (textLike) {
            val snippet = runCatching { response.peekBody(1_024).string() }.getOrDefault("")
            response.close()
            val isAuth = authKeywordRegex.containsMatchIn(snippet)
            val reason = if (isAuth) {
                "返回文本提示需登录或配置"
            } else {
                "返回了文本或 JSON，而非音频"
            }
            throw HttpTtsRequestException(
                probeStatus = if (isAuth) HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG else HttpTtsProbeStatus.UNAVAILABLE,
                sanitizedReason = reason,
                httpCode = response.code
            )
        }

        val expectedPattern = httpTts.contentType?.trim().orEmpty()
        if (expectedPattern.isNotEmpty() && mime.isNotEmpty()) {
            val matched = try {
                mime.matches(expectedPattern.toRegex())
            } catch (e: PatternSyntaxException) {
                response.close()
                throw HttpTtsRequestException(
                    probeStatus = HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG,
                    sanitizedReason = "Content-Type 规则无效",
                    httpCode = response.code,
                    cause = e
                )
            }
            if (!matched) {
                response.close()
                throw HttpTtsRequestException(
                    probeStatus = HttpTtsProbeStatus.UNAVAILABLE,
                    sanitizedReason = "响应类型不符合规则 ($mime)",
                    httpCode = response.code
                )
            }
        }
    }

    fun classifyThrowable(throwable: Throwable): Pair<HttpTtsProbeStatus, String> {
        return when (throwable) {
            is HttpTtsRequestException -> throwable.probeStatus to sanitizeReason(throwable.sanitizedReason)
            is AudioDecodeException -> HttpTtsProbeStatus.UNAVAILABLE to "返回内容无法解码为音频"
            is ScriptException, is WrappedException ->
                HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG to sanitizeReason("脚本或配置错误")
            is IllegalArgumentException ->
                HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG to sanitizeReason(throwable.message ?: "配置参数无效")
            is TimeoutCancellationException, is SocketTimeoutException ->
                HttpTtsProbeStatus.TRANSIENT_FAILURE to "请求超时"
            is ConnectException, is UnknownHostException, is SSLException ->
                HttpTtsProbeStatus.TRANSIENT_FAILURE to "网络连接失败"
            is CancellationException -> throw throwable
            else -> {
                val msg = throwable.message.orEmpty()
                if (authKeywordRegex.containsMatchIn(msg)) {
                    HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG to sanitizeReason(msg.ifBlank { "需要登录或配置" })
                } else {
                    HttpTtsProbeStatus.UNAVAILABLE to sanitizeReason(msg.ifBlank { "音频请求失败" })
                }
            }
        }
    }

    fun sanitizeReason(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(secretRedactRegex, "[已隐藏]")
            .replace(queryUrlRedactRegex) { match ->
                val url = match.value
                url.substringBefore('?').take(36) + if ('?' in url) "?…" else ""
            }
            .trim()
        if (cleaned.isEmpty()) return "请求失败"
        return if (cleaned.length > 60) cleaned.take(59) + "…" else cleaned
    }
}
