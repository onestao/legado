package io.legado.tts.plugin.api

import android.content.Context
import java.io.File

/**
 * Services exposed by Legado to a loaded TTS plugin.
 */
interface TtsPluginHost {
    val apiVersion: Int
    val apiMinorVersion: Int
        get() = TtsPluginContract.API_MINOR_VERSION
    val capabilities: Set<String>
        get() = emptySet()
    val hostContext: Context
    val pluginContext: Context
    val httpBridge: TtsHttpBridge
    val webSocketBridge: TtsWebSocketBridge

    fun getEngineDataDir(engineCode: String): File
    fun getEngineCacheDir(engineCode: String): File
    fun getPackDir(engineCode: String): File? = null
    fun getEngineConfig(engineCode: String): Map<String, String>
    fun log(level: Int, tag: String, message: String, throwable: Throwable? = null)
}
