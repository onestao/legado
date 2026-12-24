package io.legado.app.help.readaloud.plugin

import io.legado.app.help.http.mediaHttpClient
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsHttpBridge
import io.legado.tts.plugin.api.TtsHttpMultiResponse
import io.legado.tts.plugin.api.TtsHttpOptions
import io.legado.tts.plugin.api.TtsHttpRequest
import io.legado.tts.plugin.api.TtsHttpResponse
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsPluginException
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class OkHttpTtsHttpBridge : TtsHttpBridge {

    override fun execute(
        request: TtsHttpRequest,
        cancellation: TtsCancellationSignal?
    ): TtsHttpResponse {
        val detailed = executeDetailed(request, TtsHttpOptions(), cancellation)
        val flattenedHeaders = LinkedHashMap<String, String>(detailed.headers.size)
        detailed.headers.forEach { (name, values) ->
            flattenedHeaders[name] = values.joinToString(", ")
        }
        return TtsHttpResponse(
            code = detailed.code,
            headers = flattenedHeaders,
            body = detailed.body,
            contentType = detailed.contentType
        )
    }

    override fun executeDetailed(
        request: TtsHttpRequest,
        options: TtsHttpOptions,
        cancellation: TtsCancellationSignal?
    ): TtsHttpMultiResponse {
        cancellation?.throwIfCancelled()
        val client = mediaHttpClient.newBuilder()
            .connectTimeout(request.connectTimeoutMs.coerceIn(1_000, 120_000).toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(request.readTimeoutMs.coerceIn(1_000, 300_000).toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(options.followRedirects)
            .followSslRedirects(options.followRedirects)
            .build()

        val method = request.method.uppercase().ifBlank { "GET" }
        val builtRequest = try {
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (k, v) -> builder.addHeader(k, v) }
            val requestBody = when {
                request.body != null -> request.body!!.toRequestBody(request.contentType?.toMediaTypeOrNull())
                method == "POST" || method == "PUT" || method == "PATCH" -> {
                    ByteArray(0).toRequestBody(request.contentType?.toMediaTypeOrNull())
                }
                else -> null
            }
            builder.method(method, requestBody).build()
        } catch (e: IllegalArgumentException) {
            throw TtsPluginException(e.message ?: "Invalid HTTP request", e, retryable = false)
        }

        val maxBytes = options.maxResponseBytes.coerceIn(MIN_RESPONSE_BYTES, MAX_RESPONSE_BYTES)
        val call = client.newCall(builtRequest)
        cancellation?.setOnCancelListener { call.cancel() }

        return try {
            call.execute().use { response ->
                val headers = LinkedHashMap<String, List<String>>(response.headers.toMultimap())
                val bytes = readBounded(response.body.byteStream(), maxBytes, cancellation)
                TtsHttpMultiResponse(
                    code = response.code,
                    headers = headers,
                    body = bytes,
                    contentType = response.header("Content-Type")
                )
            }
        } catch (e: IOException) {
            if (cancellation?.isCancelled == true) {
                throw TtsPluginCancelledException()
            }
            throw TtsPluginException(e.message ?: "HTTP request failed", e, retryable = true)
        }
    }

    private fun readBounded(
        input: java.io.InputStream,
        maxBytes: Int,
        cancellation: TtsCancellationSignal?
    ): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            cancellation?.throwIfCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) {
                throw TtsPluginException("Response exceeded $maxBytes bytes limit")
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MIN_RESPONSE_BYTES = 64 * 1024
        private const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
    }
}
