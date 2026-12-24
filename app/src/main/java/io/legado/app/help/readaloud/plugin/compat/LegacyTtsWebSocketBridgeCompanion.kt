@file:JvmName("TtsWebSocketBridge\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `connect$default`(receiver: TtsWebSocketBridge, request: TtsWebSocketRequest, listener: TtsWebSocketListener, cancellation: TtsCancellationSignal?, mask: Int, marker: Any?): TtsWebSocketSession {
    legacyDefaultMarker(marker, "connect")
    return receiver.connect(request, listener, if (mask and 4 != 0) null else cancellation)
}
