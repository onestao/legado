@file:JvmName("TtsAudioStreamSink\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `onAudioHeader$default`(receiver: TtsAudioStreamSink, mimeType: String, sampleRate: Int, isRawPcm16Mono: Boolean, mask: Int, marker: Any?) {
    legacyDefaultMarker(marker, "onAudioHeader")
    receiver.onAudioHeader(mimeType, if (mask and 2 != 0) 24000 else sampleRate, if (mask and 4 != 0) false else isRawPcm16Mono)
}
fun `onAudioChunk$default`(receiver: TtsAudioStreamSink, bytes: ByteArray, offset: Int, length: Int, mask: Int, marker: Any?) {
    legacyDefaultMarker(marker, "onAudioChunk")
    receiver.onAudioChunk(bytes, if (mask and 2 != 0) 0 else offset, if (mask and 4 != 0) bytes.size else length)
}
