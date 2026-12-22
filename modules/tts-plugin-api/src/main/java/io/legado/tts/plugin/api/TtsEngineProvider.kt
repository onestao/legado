package io.legado.tts.plugin.api

import java.io.File

/**
 * Synthesis backend registered by a TTS plugin for one engine code.
 */
interface TtsEngineProvider {
    val descriptor: TtsEngineDescriptor

    fun supportsEngine(engineCode: String): Boolean =
        descriptor.engineCode.equals(engineCode, ignoreCase = true)

    fun builtInSpeakers(): List<TtsSpeakerDescriptor> = emptyList()

    fun validatePack(packDir: File): Boolean = true

    fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData

    fun cancel(requestId: String) = Unit

    fun release() = Unit
}
