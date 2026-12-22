package io.legado.tts.plugin.api

import java.io.File

enum class TtsEngineMode {
    ONLINE,
    OFFLINE,
    HYBRID
}

data class TtsConfigField(
    val key: String,
    val label: String,
    val hint: String = "",
    val secret: Boolean = false,
    val defaultValue: String = "",
    val required: Boolean = false
)

data class TtsEngineDescriptor(
    val engineCode: String,
    val displayName: String,
    val mode: TtsEngineMode = TtsEngineMode.ONLINE,
    val supportsVoicePack: Boolean = true,
    val maxConcurrency: Int = 1,
    val configFields: List<TtsConfigField> = emptyList(),
    val description: String = ""
)

data class TtsVoiceStyle(
    val code: String,
    val name: String,
    val paramKey: String = "style"
)

data class TtsSpeakerDescriptor(
    val code: String,
    val name: String,
    val groupName: String = "",
    val gender: Int = GENDER_UNKNOWN,
    val locale: String = "zh-CN",
    val sampleRate: Int = 24000,
    val param: String = "",
    val defaultSpeed: Float = 1.0f,
    val defaultPitch: Float = 1.0f,
    val defaultVolume: Float = 1.0f,
    val isOnline: Boolean = true,
    val description: String = "",
    val avatarPath: String = "",
    val tags: List<String> = emptyList(),
    val styles: List<TtsVoiceStyle> = emptyList()
) {
    companion object {
        const val GENDER_UNKNOWN: Int = 0
        const val GENDER_FEMALE: Int = 1
        const val GENDER_MALE: Int = 2
        const val GENDER_NEUTRAL: Int = 3
    }
}

data class TtsVoicePackData(
    val engineCode: String,
    val engineName: String,
    val engineType: String = "inner",
    val note: String = "",
    val packDir: File? = null,
    val speakers: List<TtsSpeakerDescriptor> = emptyList(),
    val isOfflinePack: Boolean = false
)

data class TtsSynthesisRequest(
    val requestId: String,
    val engineCode: String,
    val speakerCode: String,
    val speakerName: String = "",
    val speakerParam: String = "",
    val emotionTag: String = "",
    val emotionName: String = "",
    val extendParams: Map<String, String> = emptyMap(),
    val text: String,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val sampleRate: Int = 24000,
    val locale: String = "zh-CN",
    val packDir: File? = null,
    val engineConfig: Map<String, String> = emptyMap()
)

sealed class TtsAudioData {
    class Encoded(val mimeType: String, val bytes: ByteArray) : TtsAudioData()
    class Pcm16Mono(val sampleRate: Int, val bytes: ByteArray) : TtsAudioData()
}

open class TtsPluginException(
    message: String,
    cause: Throwable? = null,
    val retryable: Boolean = false
) : RuntimeException(message, cause)

class TtsPluginCancelledException(
    message: String = "Synthesis cancelled"
) : TtsPluginException(message, null, false)
