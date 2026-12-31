package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsPluginException
import java.net.URLEncoder

/**
 * Typed exception raised by the declarative file TTS plugin core (`legado.tts/v1`).
 */
open class FileTtsPluginException(
    message: String,
    cause: Throwable? = null,
    retryable: Boolean = false
) : TtsPluginException(message, cause, retryable)

internal class BlobMissingException(
    message: String
) : FileTtsPluginException(message, cause = null, retryable = false)

internal class ConfirmedCorruptionException(
    message: String,
    cause: Throwable? = null
) : FileTtsPluginException(message, cause = cause, retryable = false)

internal class TransientReadException(
    message: String,
    cause: Throwable? = null
) : FileTtsPluginException(message, cause = cause, retryable = true)

/**
 * Redacts secret configuration values (raw and URL-encoded forms) from logs and error messages.
 */
object SecretRedactor {
    private const val REDACTED = "[REDACTED]"

    fun redact(text: String, secrets: Collection<String>): String {
        if (text.isEmpty() || secrets.isEmpty()) return text
        var result = text
        for (secret in expandSecrets(secrets)) {
            if (secret.isNotEmpty() && result.contains(secret)) {
                result = result.replace(secret, REDACTED)
            }
        }
        return result
    }

    fun containsSecret(text: String?, secrets: Collection<String>): Boolean {
        if (text.isNullOrEmpty() || secrets.isEmpty()) return false
        return expandSecrets(secrets).any { it.isNotEmpty() && text.contains(it) }
    }

    private fun expandSecrets(secrets: Collection<String>): List<String> =
        secrets
            .asSequence()
            .filter { it.isNotBlank() }
            .flatMap { raw ->
                val encoded = runCatching { URLEncoder.encode(raw, "UTF-8") }.getOrDefault(raw)
                val encodedPlus = encoded.replace("+", "%20")
                sequenceOf(raw, encoded, encodedPlus)
            }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
}
