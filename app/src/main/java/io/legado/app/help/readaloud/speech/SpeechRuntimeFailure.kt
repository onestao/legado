package io.legado.app.help.readaloud.speech

import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.regex.PatternSyntaxException

/** Diagnostic vocabulary only: no durable state, no route identity and no archival authority. */
internal enum class SpeechRuntimeFailure {
    PREFETCH, NOT_ATTEMPTED, CANCELLED, TIMEOUT, NETWORK, RATE_LIMITED,
    AUTH_OR_CONFIG_REVIEW, LOCAL_VALIDATION, TEMPORARY_HTTP, UNKNOWN
}

/**
 * Classifies the available evidence, not the provider's billing, voice or account state.
 * attempted means the local synthesis path was entered, not that a provider request was sent.
 * No exception message, absence of audio, generic IO, or HTTP status proves a voice permanently
 * invalid. Neither duplicate nor late events can mutate groups through this helper.
 */
internal fun classifySpeechRuntimeFailure(
    prefetch: Boolean,
    attempted: Boolean,
    error: Throwable?,
    httpStatus: Int? = null,
    localValidationFailure: Boolean = false
): SpeechRuntimeFailure = when {
    prefetch -> SpeechRuntimeFailure.PREFETCH
    !attempted -> SpeechRuntimeFailure.NOT_ATTEMPTED
    error is CancellationException || error is InterruptedException -> SpeechRuntimeFailure.CANCELLED
    localValidationFailure || error is PatternSyntaxException || error?.cause is PatternSyntaxException ->
        SpeechRuntimeFailure.LOCAL_VALIDATION
    httpStatus == 429 -> SpeechRuntimeFailure.RATE_LIMITED
    httpStatus == 401 || httpStatus == 403 -> SpeechRuntimeFailure.AUTH_OR_CONFIG_REVIEW
    httpStatus == 408 || error is SocketTimeoutException -> SpeechRuntimeFailure.TIMEOUT
    error is ConnectException || error is UnknownHostException || error is SocketException ->
        SpeechRuntimeFailure.NETWORK
    httpStatus != null && httpStatus in 500..599 -> SpeechRuntimeFailure.TEMPORARY_HTTP
    else -> SpeechRuntimeFailure.UNKNOWN
}
