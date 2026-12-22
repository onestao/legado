package io.legado.tts.plugin.api

/**
 * Contract constants for Legado in-process TTS companion plugin APKs.
 */
object TtsPluginContract {
    const val API_VERSION: Int = 1
    const val API_MINOR_VERSION: Int = 1

    const val ACTION_TTS_PLUGIN: String = "io.legado.tts.plugin.ACTION_TTS_PLUGIN"

    const val META_API_VERSION: String = "io.legado.tts.plugin.API_VERSION"
    const val META_FACTORY_CLASS: String = "io.legado.tts.plugin.FACTORY_CLASS"
    const val META_DISPLAY_NAME: String = "io.legado.tts.plugin.DISPLAY_NAME"
    const val META_DESCRIPTION: String = "io.legado.tts.plugin.DESCRIPTION"

    const val CAP_WEBSOCKET: String = "websocket"
    const val CAP_HTTP_DETAILED: String = "http_detailed"
    const val CAP_STREAMING: String = "streaming"
    const val CAP_DIAGNOSTICS: String = "diagnostics"
    const val CAP_DYNAMIC_SPEAKERS: String = "dynamic_speakers"
    const val CAP_RICH_CONFIG: String = "rich_config"
    const val CAP_CONFIG_LISTENER: String = "config_listener"
}
