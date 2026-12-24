@file:JvmName("TtsHttpBridge\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `$default$executeDetailed`(receiver: TtsHttpBridge, request: TtsHttpRequest, options: TtsHttpOptions, cancellation: TtsCancellationSignal?): TtsHttpMultiResponse {
    val legacy = receiver.execute(request, cancellation)
    return TtsHttpMultiResponse(legacy.code, legacy.headers.mapValues { listOf(it.value) }, legacy.body, legacy.contentType)
}
fun `access$executeDetailed$jd`(receiver: TtsHttpBridge, request: TtsHttpRequest, options: TtsHttpOptions, cancellation: TtsCancellationSignal?): TtsHttpMultiResponse = `$default$executeDetailed`(receiver, request, options, cancellation)
fun `execute$default`(receiver: TtsHttpBridge, request: TtsHttpRequest, cancellation: TtsCancellationSignal?, mask: Int, marker: Any?): TtsHttpResponse {
    legacyDefaultMarker(marker, "execute")
    return receiver.execute(request, if (mask and 2 != 0) null else cancellation)
}
fun `executeDetailed$default`(receiver: TtsHttpBridge, request: TtsHttpRequest, options: TtsHttpOptions?, cancellation: TtsCancellationSignal?, mask: Int, marker: Any?): TtsHttpMultiResponse {
    legacyDefaultMarker(marker, "executeDetailed")
    return receiver.executeDetailed(request, if (mask and 2 != 0) TtsHttpOptions() else requireNotNull(options), if (mask and 4 != 0) null else cancellation)
}
