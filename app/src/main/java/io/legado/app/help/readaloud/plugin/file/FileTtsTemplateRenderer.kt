package io.legado.app.help.readaloud.plugin.file

import com.google.gson.stream.JsonWriter
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsSynthesisRequest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal

class RenderContext(
    val request: TtsSynthesisRequest,
    val speaker: FileTtsSpeakerSpec,
    resolvedConfig: Map<String, String>
) {
    val resolvedConfig: Map<String, String> = freezeMap(resolvedConfig)

    override fun toString(): String =
        "RenderContext(requestId=${request.requestId}, engineCode=${request.engineCode}, " +
            "speakerId=${speaker.id}, configKeys=${resolvedConfig.keys})"
}

/**
 * Single-pass structured renderer for `legado.tts/v1` templates with pre-allocation size budgets.
 *
 * Security invariants:
 * - Substituted values are never re-scanned for `{{...}}` placeholders.
 * - POST bodies are streamed directly via Gson [JsonWriter] into a bounded output stream.
 * - GET query parameters are encoded via OkHttp [okhttp3.HttpUrl.Builder.addQueryParameter].
 * - Hard budgets cover single template expansion, final URL bytes, cumulative header bytes, and body bytes.
 * - Header values allow only RFC 9110 visible ASCII (`0x20..0x7E`) and tab (`0x09`).
 * - Final URL scheme, host, port, path, lack of userinfo/fragment, and allowed-target membership
 *   are re-verified after query parameters are added.
 */
object FileTtsTemplateRenderer {

    fun render(
        manifest: FileTtsPluginManifest,
        context: RenderContext,
        secrets: Collection<String>,
        limits: FileTtsRenderLimits = FileTtsRenderLimits(),
        cancellation: TtsCancellationSignal? = null
    ): FilePluginHttpRequest {
        cancellation?.throwIfCancelled()
        val reqSpec = manifest.request
        val baseUrl = reqSpec.url.toHttpUrlOrNull()
            ?: throw FileTtsPluginException("无效的固定请求 URL")
        val baseUrlStr = baseUrl.toString()
        var runningMinUrlBytes = utf8ByteLength(baseUrlStr).toLong()
        if (runningMinUrlBytes > limits.maxUrlBytes.toLong()) {
            throw FileTtsPluginException(
                "渲染后请求 URL 体积超过上限 (${limits.maxUrlBytes} bytes)"
            )
        }

        val urlBuilder = baseUrl.newBuilder()
        for ((key, template) in reqSpec.query) {
            cancellation?.throwIfCancelled()
            val maxValueExpand = minOf(limits.maxTemplateExpandedBytes, limits.maxUrlBytes)
            val value = renderStringBounded(template, context, maxValueExpand, "查询参数 '$key'", cancellation)
            val addedMin = 1L + urlEncodedMinBytes(key) + 1L + urlEncodedMinBytes(value)
            if (runningMinUrlBytes + addedMin > limits.maxUrlBytes.toLong()) {
                throw FileTtsPluginException(
                    "渲染后请求 URL 体积超过上限 (${limits.maxUrlBytes} bytes)"
                )
            }
            urlBuilder.addQueryParameter(key, value)
            runningMinUrlBytes += addedMin
        }
        val finalUrl = urlBuilder.build()
        val finalUrlStr = finalUrl.toString()
        if (utf8ByteLength(finalUrlStr) > limits.maxUrlBytes) {
            throw FileTtsPluginException(
                "渲染后请求 URL 体积超过上限 (${limits.maxUrlBytes} bytes)"
            )
        }
        verifyFinalUrl(finalUrl, baseUrl, manifest)

        val renderedHeaders = LinkedHashMap<String, String>(reqSpec.headers.size + 1)
        var totalHeaderBytes = 0L
        var hasContentType = false
        for ((name, template) in reqSpec.headers) {
            cancellation?.throwIfCancelled()
            val overhead = utf8ByteLength(name).toLong() + 4L // ": " + "\r\n"
            if (totalHeaderBytes + overhead > limits.maxTotalHeaderBytes.toLong()) {
                throw FileTtsPluginException(
                    "渲染后请求头总体积超过上限 (${limits.maxTotalHeaderBytes} bytes)"
                )
            }
            val remainingHeader = (limits.maxTotalHeaderBytes.toLong() - totalHeaderBytes - overhead)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            val expandBudget = minOf(limits.maxTemplateExpandedBytes, remainingHeader)
            val value = renderStringBounded(
                template = template,
                context = context,
                maxBytes = expandBudget,
                label = "请求头 '$name'",
                cancellation = cancellation
            )
            if (value.any { !FileTtsManifestParser.isValidHeaderValueChar(it) }) {
                throw FileTtsPluginException("请求头 '$name' 渲染结果包含非法字符")
            }
            val headerLineBytes = overhead + utf8ByteLength(value).toLong()
            if (totalHeaderBytes + headerLineBytes > limits.maxTotalHeaderBytes.toLong()) {
                throw FileTtsPluginException(
                    "渲染后请求头总体积超过上限 (${limits.maxTotalHeaderBytes} bytes)"
                )
            }
            totalHeaderBytes += headerLineBytes
            if (name.equals("Content-Type", ignoreCase = true)) {
                hasContentType = true
            }
            renderedHeaders[name] = value
        }

        val (bodyBytes, contentType) = when (reqSpec.method) {
            FileTtsHttpMethod.GET -> null to null
            FileTtsHttpMethod.POST -> {
                val bodyNode = reqSpec.jsonBody
                    ?: throw FileTtsPluginException("POST 请求缺少 jsonBody")
                val bytes = renderJsonBodyBounded(bodyNode, context, limits, cancellation)
                val ct = if (hasContentType) {
                    renderedHeaders.entries.first { it.key.equals("Content-Type", ignoreCase = true) }.value
                } else {
                    "application/json; charset=utf-8"
                }
                bytes to ct
            }
        }

        return FilePluginHttpRequest(
            url = finalUrlStr,
            method = reqSpec.method.name,
            headers = renderedHeaders,
            body = bodyBytes,
            contentType = contentType,
            connectTimeoutMs = reqSpec.connectTimeoutMs,
            readTimeoutMs = reqSpec.readTimeoutMs
        )
    }

    internal fun renderString(
        template: CompiledTemplate,
        context: RenderContext,
        maxBytes: Int = FileTtsRenderLimits.DEFAULT_MAX_TEMPLATE_EXPANDED_BYTES
    ): String = renderStringBounded(template, context, maxBytes, "模板", cancellation = null)

    private fun renderStringBounded(
        template: CompiledTemplate,
        context: RenderContext,
        maxBytes: Int,
        label: String,
        cancellation: TtsCancellationSignal?
    ): String {
        if (template.segments.isEmpty()) return ""
        val sb = StringBuilder(minOf(template.raw.length + 16, maxBytes.coerceAtLeast(16)))
        var totalBytes = 0L
        val limitLong = maxBytes.toLong()
        for (segment in template.segments) {
            cancellation?.throwIfCancelled()
            val part = when (segment) {
                is TemplateSegment.Literal -> segment.text
                is TemplateSegment.Variable -> resolveAsString(segment.ref, context)
            }
            val partBytes = utf8ByteLength(part).toLong()
            if (totalBytes + partBytes > limitLong) {
                throw FileTtsPluginException(
                    "$label 展开后体积超过上限 ($maxBytes bytes)"
                )
            }
            sb.append(part)
            totalBytes += partBytes
        }
        return sb.toString()
    }

    private fun renderJsonBodyBounded(
        rootNode: JsonTemplateNode,
        context: RenderContext,
        limits: FileTtsRenderLimits,
        cancellation: TtsCancellationSignal?
    ): ByteArray {
        val boundedOut = BoundedByteArrayOutputStream(limits.maxRequestBodyBytes)
        val writer = JsonWriter(OutputStreamWriter(boundedOut, Charsets.UTF_8)).apply {
            isHtmlSafe = false
        }
        writeJsonNode(writer, rootNode, context, limits, boundedOut, cancellation)
        writer.flush()
        return boundedOut.toByteArray()
    }

    private fun writeJsonNode(
        writer: JsonWriter,
        node: JsonTemplateNode,
        context: RenderContext,
        limits: FileTtsRenderLimits,
        boundedOut: BoundedByteArrayOutputStream,
        cancellation: TtsCancellationSignal?
    ) {
        cancellation?.throwIfCancelled()
        when (node) {
            is JsonTemplateNode.NullNode -> writer.nullValue()
            is JsonTemplateNode.BoolNode -> writer.value(node.value)
            is JsonTemplateNode.NumberNode -> {
                writer.flush()
                val remaining = (limits.maxRequestBodyBytes.toLong() - boundedOut.writtenBytes())
                    .coerceAtLeast(0L)
                if (node.raw.length > MAX_NUMERIC_LITERAL_BYTES ||
                    utf8ByteLength(node.raw).toLong() > remaining
                ) {
                    throw FileTtsPluginException("渲染后请求体数值字段超过上限")
                }
                writer.value(BigDecimal(node.raw))
            }
            is JsonTemplateNode.StringNode -> writeJsonStringNode(writer, node.template, context, limits, boundedOut, cancellation)
            is JsonTemplateNode.ArrayNode -> {
                writer.beginArray()
                for (item in node.items) {
                    writeJsonNode(writer, item, context, limits, boundedOut, cancellation)
                }
                writer.endArray()
            }
            is JsonTemplateNode.ObjectNode -> {
                writer.beginObject()
                for ((k, v) in node.entries) {
                    writer.flush()
                    val remainingForKey = limits.maxRequestBodyBytes.toLong() - boundedOut.writtenBytes()
                    if (jsonEscapedUtf8ByteLength(k) + 3L > remainingForKey) {
                        throw FileTtsPluginException("渲染后请求体体积超过上限 (${limits.maxRequestBodyBytes} bytes)")
                    }
                    writer.name(k)
                    writeJsonNode(writer, v, context, limits, boundedOut, cancellation)
                }
                writer.endObject()
            }
        }
    }

    private fun writeJsonStringNode(
        writer: JsonWriter,
        template: CompiledTemplate,
        context: RenderContext,
        limits: FileTtsRenderLimits,
        boundedOut: BoundedByteArrayOutputStream,
        cancellation: TtsCancellationSignal?
    ) {
        writer.flush()
        val remainingBody = (limits.maxRequestBodyBytes.toLong() - boundedOut.writtenBytes())
            .coerceAtLeast(0L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        val expandLimit = minOf(limits.maxTemplateExpandedBytes, remainingBody)
        val singleVar = template.singleVariableOrNull()
        if (singleVar != null) {
            when (singleVar) {
                TemplateVarRef.RequestSpeed -> {
                    writeFormattedFloatBounded(writer, context.request.speed, expandLimit, remainingBody, limits.maxRequestBodyBytes)
                    return
                }
                TemplateVarRef.RequestPitch -> {
                    writeFormattedFloatBounded(writer, context.request.pitch, expandLimit, remainingBody, limits.maxRequestBodyBytes)
                    return
                }
                TemplateVarRef.RequestVolume -> {
                    writeFormattedFloatBounded(writer, context.request.volume, expandLimit, remainingBody, limits.maxRequestBodyBytes)
                    return
                }
                is TemplateVarRef.Config -> {
                    val raw = context.resolvedConfig[singleVar.key].orEmpty()
                    // Enforce single-template UTF-8 byte budget BEFORE trim(), lowercase(), or BigDecimal parsing.
                    if (utf8ByteLength(raw).toLong() > expandLimit.toLong()) {
                        throw FileTtsPluginException(
                            "请求体模板字段 展开后体积超过上限 ($expandLimit bytes)"
                        )
                    }
                    if (singleVar.fieldType == TtsConfigInputType.NUMBER) {
                        val trimmed = raw.trim()
                        if (trimmed.length > MAX_NUMERIC_LITERAL_BYTES) {
                            throw FileTtsPluginException(
                                "数值配置字段长度超过上限 ($MAX_NUMERIC_LITERAL_BYTES chars)"
                            )
                        }
                        val numeric = trimmed.let { runCatching { BigDecimal(it) }.getOrNull() }
                        if (numeric != null) {
                            if (utf8ByteLength(trimmed).toLong() > remainingBody.toLong()) {
                                throw FileTtsPluginException(
                                    "渲染后请求体体积超过上限 (${limits.maxRequestBodyBytes} bytes)"
                                )
                            }
                            writer.value(numeric)
                            return
                        }
                    } else if (singleVar.fieldType == TtsConfigInputType.BOOLEAN) {
                        val bool = when (raw.trim().lowercase()) {
                            "true", "1" -> true
                            "false", "0" -> false
                            else -> null
                        }
                        if (bool != null) {
                            val encodedBytes = if (bool) 4L else 5L
                            if (encodedBytes > remainingBody.toLong()) {
                                throw FileTtsPluginException(
                                    "渲染后请求体体积超过上限 (${limits.maxRequestBodyBytes} bytes)"
                                )
                            }
                            writer.value(bool)
                            return
                        }
                    }
                }
                else -> Unit
            }
        }
        val expanded = renderStringBounded(template, context, expandLimit, "请求体模板字段", cancellation)
        val escapedLen = jsonEscapedUtf8ByteLength(expanded) + 2L
        if (escapedLen > remainingBody.toLong()) {
            throw FileTtsPluginException(
                "渲染后请求体体积超过上限 (${limits.maxRequestBodyBytes} bytes)"
            )
        }
        writer.value(expanded)
    }

    private fun writeFormattedFloatBounded(
        writer: JsonWriter,
        value: Float,
        expandLimit: Int,
        remainingBody: Int,
        maxRequestBodyBytes: Int
    ) {
        val formatted = formatFloat(value)
        val bytes = utf8ByteLength(formatted).toLong()
        if (bytes > expandLimit.toLong()) {
            throw FileTtsPluginException("请求体模板字段 展开后体积超过上限 ($expandLimit bytes)")
        }
        if (bytes > remainingBody.toLong()) {
            throw FileTtsPluginException("渲染后请求体体积超过上限 ($maxRequestBodyBytes bytes)")
        }
        writer.value(BigDecimal(formatted))
    }

    private fun resolveAsString(ref: TemplateVarRef, context: RenderContext): String = when (ref) {
        TemplateVarRef.RequestText -> context.request.text
        TemplateVarRef.RequestSpeed -> formatFloat(context.request.speed)
        TemplateVarRef.RequestPitch -> formatFloat(context.request.pitch)
        TemplateVarRef.RequestVolume -> formatFloat(context.request.volume)
        TemplateVarRef.RequestLocale -> context.request.locale
        TemplateVarRef.RequestEmotion -> context.request.emotionTag.ifBlank { context.request.emotionName }
        TemplateVarRef.SpeakerId -> context.speaker.id
        TemplateVarRef.SpeakerParam -> context.speaker.param.ifBlank { context.speaker.id }
        TemplateVarRef.SpeakerName -> context.speaker.name
        TemplateVarRef.SpeakerLocale -> context.speaker.locale
        is TemplateVarRef.Config -> context.resolvedConfig[ref.key].orEmpty()
    }

    private fun formatFloat(value: Float): String {
        val safe = if (value.isFinite()) value else 1.0f
        return BigDecimal(safe.toString()).stripTrailingZeros().toPlainString()
    }

    private fun verifyFinalUrl(
        finalUrl: okhttp3.HttpUrl,
        baseUrl: okhttp3.HttpUrl,
        manifest: FileTtsPluginManifest
    ) {
        if (finalUrl.scheme != "https") {
            throw FileTtsPluginException("最终请求协议非 HTTPS，已拒绝发送")
        }
        if (finalUrl.username.isNotEmpty() || finalUrl.password.isNotEmpty()) {
            throw FileTtsPluginException("最终请求不得包含 userinfo")
        }
        if (finalUrl.fragment != null) {
            throw FileTtsPluginException("最终请求不得包含 fragment")
        }
        val finalOrigin = FileTtsOrigin.fromHttpUrl(finalUrl)
        if (finalOrigin != manifest.request.targetOrigin ||
            finalUrl.encodedPath != baseUrl.encodedPath
        ) {
            throw FileTtsPluginException("渲染后请求目标发生漂移，已拒绝发送")
        }
        val allowed = manifest.allowedTargets.any { it.targetOrigin == finalOrigin }
        if (!allowed) {
            throw FileTtsPluginException("渲染后请求目标 '${finalOrigin.displayUri}' 不在允许列表中")
        }
    }

    internal fun utf8ByteLength(s: String): Int {
        var count = 0
        var i = 0
        val len = s.length
        while (i < len) {
            val c = s[i]
            when {
                c.code < 0x80 -> count += 1
                c.code < 0x800 -> count += 2
                c.isHighSurrogate() && i + 1 < len && s[i + 1].isLowSurrogate() -> {
                    count += 4
                    i++
                }
                else -> count += 3
            }
            i++
        }
        return count
    }

    private fun urlEncodedMinBytes(s: String): Long {
        var total = 0L
        var i = 0
        val len = s.length
        while (i < len) {
            val c = s[i]
            when {
                c.code < 0x80 -> total += if (c.code <= 0x20 || c.code == 0x7F) 3L else 1L
                c.code < 0x800 -> total += 6L
                c.isHighSurrogate() && i + 1 < len && s[i + 1].isLowSurrogate() -> {
                    total += 12L
                    i++
                }
                else -> total += 9L
            }
            i++
        }
        return total
    }

    private fun jsonEscapedUtf8ByteLength(s: String): Long {
        var total = 0L
        var i = 0
        val len = s.length
        while (i < len) {
            val c = s[i]
            when {
                c == '"' || c == '\\' || c == '\b' || c == '\u000C' || c == '\n' || c == '\r' || c == '\t' -> total += 2L
                c.code < 0x20 -> total += 6L
                c.code < 0x80 -> total += 1L
                c.code < 0x800 -> total += 2L
                c.isHighSurrogate() && i + 1 < len && s[i + 1].isLowSurrogate() -> {
                    total += 4L
                    i++
                }
                else -> total += 3L
            }
            i++
        }
        return total
    }

    private const val MAX_NUMERIC_LITERAL_BYTES = 64

    private class BoundedByteArrayOutputStream(private val maxBytes: Int) : ByteArrayOutputStream() {
        fun writtenBytes(): Long = count.toLong()

        override fun write(b: Int) {
            if (count + 1 > maxBytes) {
                throw FileTtsPluginException("渲染后请求体体积超过上限 ($maxBytes bytes)")
            }
            super.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (count.toLong() + len.toLong() > maxBytes.toLong()) {
                throw FileTtsPluginException("渲染后请求体体积超过上限 ($maxBytes bytes)")
            }
            super.write(b, off, len)
        }
    }
}
