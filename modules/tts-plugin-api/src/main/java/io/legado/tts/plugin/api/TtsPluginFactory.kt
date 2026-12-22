package io.legado.tts.plugin.api

/**
 * Entry point class instantiated by Legado via [TtsPluginContract.META_FACTORY_CLASS].
 */
interface TtsPluginFactory {
    val apiVersion: Int
        get() = TtsPluginContract.API_VERSION

    val pluginId: String
    val displayName: String

    fun createProviders(host: TtsPluginHost): List<TtsEngineProvider>

    fun createPackImporters(host: TtsPluginHost): List<TtsVoicePackImporter> = emptyList()
}
