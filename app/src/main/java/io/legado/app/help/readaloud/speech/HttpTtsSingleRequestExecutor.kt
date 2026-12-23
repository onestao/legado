package io.legado.app.help.readaloud.speech

import com.script.ScriptException
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.dns.DnsScope
import io.legado.app.model.analyzeRule.AnalyzeUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Response
import org.mozilla.javascript.WrappedException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.regex.PatternSyntaxException
import javax.net.ssl.SSLException

class AudioDecodeException(message: String, cause: Throwable? = null) : IOException(message, cause)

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
        options: HttpTtsRequestOptions
    ): Response {
        val analyzeUrl = AnalyzeUrl(
            httpTts.url,
            dnsScope = options.dnsScope,
            speakText = speakText,
            speakSpeed = speakSpeed,
            currentToneID = route?.toneID,
            currentSpeakerName = route?.speakerName,
            currentEmotionName = route?.emotionName,
            currentEmotionTag = route?.emotionTag,
            currentSpeechRouteJson = route?.toJson(),
            source = httpTts,
            readTimeout = options.readTimeoutMs,
            callTimeout = options.callTimeoutMs,
            allowWebSocket = options.allowWebSocket,
            coroutineContext = currentCoroutineContext()
        )
        val checkJs = httpTts.loginCheckJs?.takeUnless {
            NextEdgeVoiceCatalog.isExplicitVoice(httpTts, route?.toneID)
        }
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
        currentCoroutineContext().ensureActive()
        validateAudioResponse(httpTts, response)
        return response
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
