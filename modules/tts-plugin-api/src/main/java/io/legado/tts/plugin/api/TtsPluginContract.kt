package io.legado.tts.plugin.api

/**
 * Contract constants for Legado in-process TTS companion plugin APKs.
 */
object TtsPluginContract {
    const val API_VERSION: Int = 2
    const val API_MINOR_VERSION: Int = 0

    const val ACTION_TTS_PLUGIN: String = "io.legado.tts.plugin.ACTION_TTS_PLUGIN"
    const val ACTION_TTS_PLUGIN_CONFIG: String = "io.legado.tts.plugin.ACTION_TTS_PLUGIN_CONFIG"

    const val META_API_VERSION: String = "io.legado.tts.plugin.API_VERSION"
    const val META_FACTORY_CLASS: String = "io.legado.tts.plugin.FACTORY_CLASS"
    const val META_DISPLAY_NAME: String = "io.legado.tts.plugin.DISPLAY_NAME"
    const val META_DESCRIPTION: String = "io.legado.tts.plugin.DESCRIPTION"
    const val META_CONFIG_ACTIVITY: String = "io.legado.tts.plugin.CONFIG_ACTIVITY"

    const val EXTRA_ENGINE_CODE: String = "io.legado.tts.plugin.extra.ENGINE_CODE"
    const val EXTRA_ENGINE_NAME: String = "io.legado.tts.plugin.extra.ENGINE_NAME"
    const val EXTRA_ENGINE_CONFIG_JSON: String = "io.legado.tts.plugin.extra.ENGINE_CONFIG_JSON"
    const val EXTRA_RESULT_CONFIG_JSON: String = "io.legado.tts.plugin.extra.RESULT_CONFIG_JSON"
    const val EXTRA_RESULT_MESSAGE: String = "io.legado.tts.plugin.extra.RESULT_MESSAGE"

    const val CAP_WEBSOCKET: String = "websocket"
    const val CAP_HTTP_DETAILED: String = "http_detailed"
    const val CAP_STREAMING: String = "streaming"
    const val CAP_DIAGNOSTICS: String = "diagnostics"
    const val CAP_DYNAMIC_SPEAKERS: String = "dynamic_speakers"
    const val CAP_RICH_CONFIG: String = "rich_config"
    const val CAP_CONFIG_LISTENER: String = "config_listener"
    const val CAP_CONFIG_ACTIVITY: String = "config_activity"
}
