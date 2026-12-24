package io.legado.tts.plugin.api

import java.io.File

/**
 * Optional provider extension notified immediately when the user saves engine config in Legado.
 */
interface TtsConfigurableProvider {
    fun onConfigChanged(engineConfig: Map<String, String>)
}

enum class TtsConfigInputType {
    TEXT,
    SECRET,
    MULTILINE,
    NUMBER,
    BOOLEAN,
    SELECT
}

data class TtsConfigOption(
    val value: String,
    val label: String
)

data class TtsRichConfigField(
    val key: String,
    val label: String,
    val type: TtsConfigInputType = TtsConfigInputType.TEXT,
    val hint: String = "",
    val description: String = "",
    val defaultValue: String = "",
    val required: Boolean = false,
    val options: List<TtsConfigOption> = emptyList()
)

/**
 * Optional provider extension declaring typed UI configuration fields.
 * If implemented, Legado prefers these over [TtsEngineDescriptor.configFields].
 */
interface TtsRichConfigProvider {
    fun richConfigFields(): List<TtsRichConfigField>
}

data class TtsEngineHealth(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long = -1L,
    val details: Map<String, String> = emptyMap()
)

/**
 * Optional provider extension supporting connection / model readiness checks from Legado UI.
 */
interface TtsDiagnosticProvider {
    fun checkHealth(
        engineConfig: Map<String, String>,
        packDir: File?,
        cancellation: TtsCancellationSignal
    ): TtsEngineHealth
}

/**
 * Optional provider extension allowing Legado to fetch/refresh speaker catalogs dynamically.
 */
interface TtsDynamicSpeakerProvider {
    fun fetchSpeakers(
        engineConfig: Map<String, String>,
        packDir: File?,
        cancellation: TtsCancellationSignal
    ): List<TtsSpeakerDescriptor>
}

interface TtsAudioStreamSink {
    fun onAudioHeader(
        mimeType: String,
        sampleRate: Int = 24000,
        isRawPcm16Mono: Boolean = false
    )

    fun onAudioChunk(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)

    fun onComplete()
}

/**
 * Optional provider extension for incremental audio streaming playback.
 */
interface TtsStreamingEngineProvider {
    fun synthesizeStream(
        request: TtsSynthesisRequest,
        sink: TtsAudioStreamSink,
        cancellation: TtsCancellationSignal
    )
}

data class TtsCustomConfigEntry(
    val activityClass: String,
    val actionLabel: String = "高级配置",
    val description: String = ""
)

/**
 * Optional provider extension allowing a plugin engine to expose its own native Android
 * configuration Activity (e.g. WebView login, QR login, Cookie pool, reference audio picker).
 * Host launches the Activity for result and merges [TtsPluginContract.EXTRA_RESULT_CONFIG_JSON]
 * back into the engine's persisted configuration.
 */
interface TtsCustomConfigActivityProvider {
    fun customConfigEntry(engineCode: String): TtsCustomConfigEntry?
}
