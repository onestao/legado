@file:JvmName("TtsWebSocketListener\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `$default$onTextMessage`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, text: String) = Unit
fun `$default$onBinaryMessage`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, bytes: ByteArray) = Unit
fun `$default$onClosing`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, code: Int, reason: String) = Unit
fun `$default$onClosed`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, code: Int, reason: String) = Unit
fun `access$onTextMessage$jd`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, text: String) = `$default$onTextMessage`(receiver, session, text)
fun `access$onBinaryMessage$jd`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, bytes: ByteArray) = `$default$onBinaryMessage`(receiver, session, bytes)
fun `access$onClosing$jd`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, code: Int, reason: String) = `$default$onClosing`(receiver, session, code, reason)
fun `access$onClosed$jd`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, code: Int, reason: String) = `$default$onClosed`(receiver, session, code, reason)
fun `onFailure$default`(receiver: TtsWebSocketListener, session: TtsWebSocketSession, error: Throwable, responseCode: Int?, responseBody: String?, mask: Int, marker: Any?) {
    legacyDefaultMarker(marker, "onFailure")
    receiver.onFailure(session, error, if (mask and 4 != 0) null else responseCode, if (mask and 8 != 0) null else responseBody)
}
