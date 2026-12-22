package io.legado.app.ui.book.read.config

import android.content.Context
import android.media.MediaPlayer
import io.legado.app.data.appDb
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.model.analyzeRule.AnalyzeUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses a fixed phrase and the exact selected route; no fallback, cache or blacklist writes. */
internal object VoiceSamplePlayer {
    private const val LIMIT = 2 * 1024 * 1024
    private const val SAMPLE = "你好，这是当前音色的试听。"

    suspend fun play(context: Context, route: SpeechRoute) {
        require(route.engineType == SpeechRoute.ENGINE_HTTP || route.engineType == SpeechRoute.ENGINE_PLUGIN)
        val file = File(context.cacheDir, "legado-voice-preview-${UUID.randomUUID()}.audio")
        try {
            withTimeout(20_000) {
                withContext(Dispatchers.IO) {
                    if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
                        val ok = TtsPluginManager.synthesizeToFileSuspend(file, route, SAMPLE, speechRate = 10)
                        if (!ok || !file.exists() || file.length() == 0L) {
                            throw IOException("插件未返回可播放的音频")
                        }
                        return@withContext
                    }
                    val id = requireNotNull(route.engineValue.toLongOrNull())
                    val source = requireNotNull(appDb.httpTTSDao.get(id))
                    val request = AnalyzeUrl(
                        source.url, source = source,
                        speakText = SAMPLE, speakSpeed = 10,
                        currentToneID = route.toneID, currentSpeakerName = route.speakerName,
                        currentEmotionName = route.emotionName, currentEmotionTag = route.emotionTag,
                        currentSpeechRouteJson = route.toJson(),
                        readTimeout = 8_000, callTimeout = 10_000,
                        coroutineContext = currentCoroutineContext()
                    )
                    request.getResponseAwait().use { response ->
                        val type = response.header("Content-Type").orEmpty().substringBefore(';').trim()
                        if (!response.isSuccessful || (!type.startsWith("audio/", ignoreCase = true) &&
                                !type.equals("application/octet-stream", ignoreCase = true))) {
                            throw IOException("音源未返回可播放的音频")
                        }
                        response.body.byteStream().use { input ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > LIMIT) throw IOException("试听音频过大")
                                    output.write(buffer, 0, count)
                                }
                                if (total == 0) throw IOException("音源未返回音频")
                            }
                        }
                    }
                }
            }
            val player = MediaPlayer()
            try {
                withTimeout(20_000) {
                    suspendCancellableCoroutine<Unit> { done ->
                        player.setOnCompletionListener { if (done.isActive) done.resume(Unit) }
                        player.setOnErrorListener { _, _, _ ->
                            if (done.isActive) done.resumeWithException(IOException("试听音频无法解码"))
                            true
                        }
                        player.setOnPreparedListener {
                            if (done.isActive) {
                                runCatching { it.start() }.onFailure { error ->
                                    if (done.isActive) done.resumeWithException(error)
                                }
                            }
                        }
                        player.setDataSource(file.absolutePath)
                        player.prepareAsync()
                    }
                }
            } finally {
                player.release()
            }
        } finally {
            file.delete()
        }
    }
}
