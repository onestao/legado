@file:JvmName("TtsWebSocketSession\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `close$default`(receiver: TtsWebSocketSession, code: Int, reason: String?, mask: Int, marker: Any?): Boolean {
    legacyDefaultMarker(marker, "close")
    return receiver.close(if (mask and 1 != 0) 1000 else code, if (mask and 2 != 0) "" else requireNotNull(reason))
}
