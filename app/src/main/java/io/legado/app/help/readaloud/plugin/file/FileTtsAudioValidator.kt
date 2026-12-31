package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsAudioData

/**
 * Validates HTTP responses and binary PCM16 WAV payloads.
 *
 * G2 security rules:
 * - Never includes untrusted response body snippets in exceptions.
 * - Rejects redirects, non-2xx, empty/oversized bodies, text/HTML/JSON/XML pseudo-audio,
 *   non-WAV formats, truncated/trailing WAV containers, misaligned frames, and all-zero silence.
 */
object FileTtsAudioValidator {
    private val NON_AUDIO_CONTENT_TYPES = listOf(
        "text/",
        "application/json",
        "application/problem+json",
        "application/xml",
        "application/xhtml+xml",
        "application/javascript",
        "application/x-www-form-urlencoded"
    )

    @Suppress("UNUSED_PARAMETER")
    fun validateResponse(
        response: FilePluginHttpResponse,
        spec: FileTtsResponseSpec,
        secrets: Collection<String>
    ): TtsAudioData {
        if (response.code in 300..399) {
            throw FileTtsPluginException(
                "服务端返回重定向 HTTP ${response.code}，文件 TTS 插件禁止跟随重定向",
                retryable = false
            )
        }
        if (response.code !in 200..299) {
            val retryable = response.code == 408 || response.code == 429 || response.code >= 500
            throw FileTtsPluginException(
                "文件 TTS 服务端返回 HTTP ${response.code}",
                retryable = retryable
            )
        }
        if (spec.mimeType != "audio/wav") {
            throw FileTtsPluginException(
                "G2 首版仅支持可严格校验的 PCM16 WAV（audio/wav），已拒绝非 WAV 声明格式",
                retryable = false
            )
        }

        val bytes = response.body
        if (bytes.isEmpty()) {
            throw FileTtsPluginException("服务端返回空音频响应 (0 bytes)", retryable = false)
        }
        if (bytes.size > spec.maxBytes) {
            throw FileTtsPluginException(
                "响应音频大小 (${bytes.size} bytes) 超过上限 (${spec.maxBytes} bytes)",
                retryable = false
            )
        }

        val declaredMime = normalizeContentType(response.contentType)
        if (declaredMime != null) {
            if (NON_AUDIO_CONTENT_TYPES.any { declaredMime.startsWith(it) } ||
                declaredMime.endsWith("+json") ||
                declaredMime.endsWith("+xml")
            ) {
                throw FileTtsPluginException(
                    "服务端返回非音频 Content-Type，拒绝伪音频",
                    retryable = false
                )
            }
            if (declaredMime != "application/octet-stream" && declaredMime != "audio/wav") {
                throw FileTtsPluginException(
                    "响应 Content-Type 与清单声明 'audio/wav' 不符",
                    retryable = false
                )
            }
        }

        if (looksLikeMarkupOrJson(bytes)) {
            throw FileTtsPluginException(
                "响应体疑似 HTML/JSON/XML 文本，拒绝伪音频",
                retryable = false
            )
        }

        return validateWavPcm16(bytes)
    }

    private fun validateWavPcm16(bytes: ByteArray): TtsAudioData.Pcm16Mono {
        if (bytes.size < 44 || !matchesAscii(bytes, 0, "RIFF") || !matchesAscii(bytes, 8, "WAVE")) {
            throw FileTtsPluginException("响应体不是有效的 RIFF/WAVE 音频")
        }
        val riffChunkSize = readUInt32LE(bytes, 4)
        if (riffChunkSize < 36L) {
            throw FileTtsPluginException("WAV RIFF 容器长度非法 ($riffChunkSize)")
        }
        val containerEndLong = riffChunkSize + 8L
        if (containerEndLong > bytes.size.toLong()) {
            throw FileTtsPluginException("WAV 容器被截断（声明 $containerEndLong bytes，实际 ${bytes.size} bytes）")
        }
        val maxAllowedFileSize = containerEndLong + (riffChunkSize and 1L)
        if (bytes.size.toLong() > maxAllowedFileSize) {
            throw FileTtsPluginException("WAV 容器尾部包含未声明的多余数据")
        }
        val containerEnd = containerEndLong.toInt()

        var fmtFound = false
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var byteRate = -1L
        var blockAlign = -1
        var bitsPerSample = -1
        var dataOffset = -1
        var dataLength = -1

        var offset = 12
        while (offset < containerEnd) {
            if (offset + 8 > containerEnd) {
                throw FileTtsPluginException("WAV 分块头被截断")
            }
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = readUInt32LE(bytes, offset + 4)
            val payloadStart = offset + 8
            if (chunkSize < 0L || payloadStart.toLong() + chunkSize > containerEnd.toLong()) {
                throw FileTtsPluginException("WAV 分块越界或被截断")
            }
            val sizeInt = chunkSize.toInt()
            when (chunkId) {
                "fmt " -> {
                    if (fmtFound) throw FileTtsPluginException("WAV 包含多个 fmt 分块")
                    if (sizeInt < 16) throw FileTtsPluginException("WAV fmt 分块过短 ($sizeInt bytes)")
                    if (sizeInt == 18 && readUInt16LE(bytes, payloadStart + 16) != 0) {
                        throw FileTtsPluginException("PCM WAV fmt 扩展长度非零")
                    }
                    audioFormat = readUInt16LE(bytes, payloadStart)
                    channels = readUInt16LE(bytes, payloadStart + 2)
                    sampleRate = readUInt32LE(bytes, payloadStart + 4).toInt()
                    byteRate = readUInt32LE(bytes, payloadStart + 8)
                    blockAlign = readUInt16LE(bytes, payloadStart + 12)
                    bitsPerSample = readUInt16LE(bytes, payloadStart + 14)
                    fmtFound = true
                }
                "data" -> {
                    if (dataOffset >= 0) throw FileTtsPluginException("WAV 包含多个 data 分块")
                    dataOffset = payloadStart
                    dataLength = sizeInt
                }
            }
            val paddedEnd = payloadStart.toLong() + sizeInt.toLong() + (sizeInt and 1).toLong()
            if (paddedEnd > bytes.size.toLong()) {
                throw FileTtsPluginException("WAV 分块缺少对齐填充字节")
            }
            offset = paddedEnd.toInt()
        }

        if (!fmtFound || audioFormat != 1 || bitsPerSample != 16 || channels !in 1..2) {
            throw FileTtsPluginException("WAV 编码必须为单/双声道 PCM16")
        }
        if (sampleRate !in 8_000..192_000) {
            throw FileTtsPluginException("WAV 采样率超出合理范围 ($sampleRate Hz)")
        }
        val frameSize = channels * 2
        val expectedByteRate = sampleRate.toLong() * frameSize.toLong()
        if (blockAlign != frameSize || byteRate != expectedByteRate) {
            throw FileTtsPluginException("WAV blockAlign 或 byteRate 与采样格式不一致")
        }
        if (dataOffset < 0 || dataLength < frameSize || dataLength % frameSize != 0) {
            throw FileTtsPluginException("WAV 采样数据缺失或未按帧对齐")
        }

        val monoPcm = if (channels == 2) {
            stereoPcm16ToMono(bytes, dataOffset, dataLength)
        } else {
            bytes.copyOfRange(dataOffset, dataOffset + dataLength)
        }
        if (!hasNonZeroSample(monoPcm)) {
            throw FileTtsPluginException("WAV 采样数据全为零（纯静音），拒绝伪成功")
        }
        return TtsAudioData.Pcm16Mono(sampleRate = sampleRate, bytes = monoPcm)
    }

    private fun normalizeContentType(raw: String?): String? {
        val base = raw?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when (base) {
            "audio/x-wav", "audio/wave" -> "audio/wav"
            else -> base
        }
    }

    private fun looksLikeMarkupOrJson(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            i = 3
        }
        while (i < bytes.size && i < 64) {
            val c = bytes[i].toInt() and 0xFF
            if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) {
                i++
                continue
            }
            return c == '<'.code || c == '{'.code || c == '['.code
        }
        return false
    }

    private fun hasNonZeroSample(monoPcm16Le: ByteArray): Boolean {
        var i = 0
        while (i + 1 < monoPcm16Le.size) {
            if (monoPcm16Le[i] != 0.toByte() || monoPcm16Le[i + 1] != 0.toByte()) return true
            i += 2
        }
        return false
    }

    private fun stereoPcm16ToMono(stereoBytes: ByteArray, offset: Int, length: Int): ByteArray {
        val frames = length / 4
        val mono = ByteArray(frames * 2)
        var inIdx = offset
        var outIdx = 0
        for (i in 0 until frames) {
            val left = readInt16LE(stereoBytes, inIdx).toInt()
            val right = readInt16LE(stereoBytes, inIdx + 2).toInt()
            val avg = ((left + right) / 2).coerceIn(-32768, 32767)
            mono[outIdx++] = (avg and 0xFF).toByte()
            mono[outIdx++] = ((avg ushr 8) and 0xFF).toByte()
            inIdx += 4
        }
        return mono
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, token: String): Boolean {
        if (offset + token.length > bytes.size) return false
        for (i in token.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != token[i].code) return false
        }
        return true
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readInt16LE(bytes: ByteArray, offset: Int): Short =
        readUInt16LE(bytes, offset).toShort()

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
