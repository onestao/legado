package io.legado.tts.plugin.api

import android.content.Context
import java.io.File

/**
 * Services exposed by Legado to a loaded TTS plugin.
 */
interface TtsPluginHost {
    val apiVersion: Int
    val hostContext: Context
    val pluginContext: Context
    val httpBridge: TtsHttpBridge

    fun getEngineDataDir(engineCode: String): File
    fun getEngineCacheDir(engineCode: String): File
    fun getEngineConfig(engineCode: String): Map<String, String>
    fun log(level: Int, tag: String, message: String, throwable: Throwable? = null)
}
