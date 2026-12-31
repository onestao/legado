package io.legado.app.ui.main.ai

import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.script.ScriptException
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.AtomicSpeakCache
import io.legado.app.help.readaloud.speech.FilePluginPlaybackFence
import io.legado.app.help.readaloud.speech.StaleFilePluginSynthesisException
import io.legado.app.help.readaloud.speech.SpeechPlaybackAttemptBudget
import io.legado.app.help.readaloud.speech.SpeechRouteAttemptOutcome
import io.legado.app.help.readaloud.speech.boundedSpeechRoutePlayback
import io.legado.app.help.readaloud.speech.classifySpeechRuntimeFailure
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.printOnDebug
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Response
import org.mozilla.javascript.WrappedException
import splitties.init.appCtx
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException

object AiChatSpeechPlayer : TextToSpeech.OnInitListener {

    private const val AI_CHAT_SPEECH_SPEED = 10

    data class PlaybackState(
        val key: String = "",
        val loading: Boolean = false,
        val playing: Boolean = false
    ) {
        val active: Boolean get() = loading || playing
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _playbackState = MutableStateFlow(PlaybackState())
    private var tts: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    private var speakJob: Job? = null
    private var ready = false
    private var pendingText: String = ""
    private var pendingRouteJson: String = ""
    private var pendingPlaybackKey: String = ""
    private var enginePackage: String? = null

    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    fun stopIfActive(key: String): Boolean {
        if (key.isBlank()) return false
        val state = _playbackState.value
        if (state.key == key && state.active) {
            stop()
            return true
        }
        return false
    }

    fun speak(text: String, routeJson: String = "", playbackKey: String = playbackKeyFor(text)) {
        val clean = sanitize(text)
        if (clean.isBlank()) return
        val route = SpeechRoute.fromJson(routeJson)
        if (route.engineType == SpeechRoute.ENGINE_HTTP || route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            speakHttp(clean, route, playbackKey)
            return
        }
        stopHttpPlayback()
        _playbackState.value = PlaybackState(key = playbackKey, loading = true)
        val targetEnginePackage = systemEnginePackage(routeJson)
        val engine = tts
        if (engine == null || enginePackage != targetEnginePackage) {
            pendingText = clean
            pendingRouteJson = routeJson
            pendingPlaybackKey = playbackKey
            ready = false
            engine?.stop()
            engine?.shutdown()
            enginePackage = targetEnginePackage
            tts = if (targetEnginePackage.isNullOrBlank()) {
                TextToSpeech(appCtx, this)
            } else {
                TextToSpeech(appCtx, this, targetEnginePackage)
            }
            return
        }
        if (!ready) {
            pendingText = clean
            pendingRouteJson = routeJson
            pendingPlaybackKey = playbackKey
            return
        }
        val utteranceId = "ai_chat_${System.currentTimeMillis()}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _playbackState.value = PlaybackState(key = playbackKey, playing = true)
            }

            override fun onDone(utteranceId: String?) {
                clearPlaybackState(playbackKey)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                clearPlaybackState(playbackKey)
            }
        })
        val result = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, Bundle.EMPTY, utteranceId)
        if (result == TextToSpeech.ERROR) {
            clearPlaybackState(playbackKey)
        }
    }

    fun stop() {
        pendingText = ""
        pendingRouteJson = ""
        pendingPlaybackKey = ""
        tts?.stop()
        stopHttpPlayback()
        _playbackState.value = PlaybackState()
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (!ready) {
            pendingText = ""
            pendingRouteJson = ""
            pendingPlaybackKey = ""
            _playbackState.value = PlaybackState()
            return
        }
        if (pendingText.isNotBlank()) {
            val text = pendingText
            val routeJson = pendingRouteJson
            val playbackKey = pendingPlaybackKey
            pendingText = ""
            pendingRouteJson = ""
            pendingPlaybackKey = ""
            speak(text, routeJson, playbackKey.ifBlank { playbackKeyFor(text) })
        }
    }

    private fun sanitize(text: String): String {
        return text
            .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")
            .replace(Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""```[\s\S]*?```"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(4_000)
    }

    private fun playbackKeyFor(text: String): String {
        return MD5Utils.md5Encode(sanitize(text))
    }

    private sealed interface ChatPlaybackTarget {
        data class AudioFile(val file: File, val fence: FilePluginPlaybackFence?) : ChatPlaybackTarget
        data class SystemVoice(val route: SpeechRoute) : ChatPlaybackTarget
    }

    private fun speakHttp(text: String, route: SpeechRoute, playbackKey: String) {
        // A pending older system-engine initialization must not revive playback
        // over the new logical chat request.
        pendingText = ""
        pendingRouteJson = ""
        pendingPlaybackKey = ""
        stopHttpPlayback()
        tts?.stop()
        _playbackState.value = PlaybackState(key = playbackKey, loading = true)
        speakJob = scope.launch {
            try {
            val target = boundedSpeechRoutePlayback<ChatPlaybackTarget>(route) { chosen, budget ->
                if (chosen.engineType != SpeechRoute.ENGINE_HTTP && chosen.engineType != SpeechRoute.ENGINE_PLUGIN) {
                    SpeechRouteAttemptOutcome(value = ChatPlaybackTarget.SystemVoice(chosen))
                } else {
                    val result = withContext(Dispatchers.IO) {
                        synthesizeHttp(text, chosen, budget)
                    }
                    SpeechRouteAttemptOutcome(
                        value = result.file?.let { ChatPlaybackTarget.AudioFile(it, result.fence) },
                        fallback = result.fallbackRoute
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            when (target) {
                is ChatPlaybackTarget.AudioFile -> playFile(target.file, playbackKey, target.fence)
                // Terminal local system handoff, not another HTTP/plugin fallback job.
                is ChatPlaybackTarget.SystemVoice -> speak(text, target.route.toJson(), playbackKey)
                null -> {
                    clearPlaybackState(playbackKey)
                    AppLog.put("AI 聊天朗读失败：已停止自动尝试，请检查音源后重试。", toast = true)
                }
            }
            } catch (_: StaleFilePluginSynthesisException) {
                // The selected generation was retired; do not fall through to another paid route.
                currentCoroutineContext().ensureActive()
                clearPlaybackState(playbackKey)
            }
        }
    }

    private suspend fun synthesizeHttp(text: String, route: SpeechRoute,
                                      budget: SpeechPlaybackAttemptBudget): HttpSynthesisResult {
        currentCoroutineContext().ensureActive()
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            if (!SpeechRouteAvailability.isPlayable(route)) {
                return HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget))
            }
            val fence = FilePluginPlaybackFence.capture(route)
            val file = File(speechCacheDir(), speechCacheName(text, route, fence))
            return runCatching {
                val ok = if (fence == null) {
                    AtomicSpeakCache.write(file) { temp ->
                        TtsPluginManager.synthesizeToFileSuspend(
                            temp, route, text, AI_CHAT_SPEECH_SPEED, scope = TtsPluginManager.SCOPE_AI_CHAT
                        )
                    }
                } else {
                    AtomicSpeakCache.writeFenced(file, whileCurrent = { action -> fence.whileCurrent(action) }) { temp ->
                        val bytes = fence.synthesizeBytes(text, AI_CHAT_SPEECH_SPEED, TtsPluginManager.SCOPE_AI_CHAT)
                        if (bytes.isEmpty()) false else { temp.writeBytes(bytes); true }
                    }
                }
                fence?.requireCurrent()
                if (ok && file.exists() && file.length() > 0L) {
                    HttpSynthesisResult(file = file, fence = fence)
                } else {
                    HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget))
                }
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                // Only AtomicSpeakCache owns its temporary; never delete another completed same-key file.
                AppLog.put("AI 聊天插件 TTS 合成失败\n${throwable.localizedMessage}", throwable)
                HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget), error = throwable)
            }
        }
        val file = File(speechCacheDir(), speechCacheName(text, route))
        if (file.exists() && file.length() > 0L) {
            return HttpSynthesisResult(file = file)
        }
        val availability = SpeechRouteAvailability.evaluate(route)
        if (!availability.playable) {
            return HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget))
        }
        val httpTts = httpTtsForRoute(route) ?: return HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget))
        return runCatching {
            val stream = getSpeakStream(httpTts, text, route)
            if (stream != null) {
                file.outputStream().use { output ->
                    stream.use { input -> input.copyTo(output) }
                }
                HttpSynthesisResult(file = file)
            } else {
                HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget))
            }
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            // AnalyzeUrl/copyTo failures do not establish a permanent provider/voice verdict.
            val failure = classifySpeechRuntimeFailure(prefetch = false, attempted = true, error = throwable)
            AppLog.put("AI 聊天 TTS 合成失败（$failure）\n${throwable.localizedMessage}", throwable)
            HttpSynthesisResult(fallbackRoute = fallbackRoute(route, budget), error = throwable)
        }
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String,
        route: SpeechRoute
    ): java.io.InputStream? {
        var errorCount = 0
        while (true) {
            try {
                val analyzeUrl = AnalyzeUrl(
                    httpTts.url,
                    speakText = speakText,
                    speakSpeed = AI_CHAT_SPEECH_SPEED,
                    currentToneID = route.toneID,
                    currentSpeakerName = route.speakerName,
                    currentEmotionName = route.emotionName,
                    currentEmotionTag = route.emotionTag,
                    currentSpeechRouteJson = route.toJson(),
                    source = httpTts,
                    readTimeout = 300_000L,
                    coroutineContext = currentCoroutineContext()
                )
                val response = runCatching {
                    analyzeUrl.getResponseAwait().let { raw ->
                        currentCoroutineContext().ensureActive()
                        httpTts.loginCheckJs?.takeIf { it.isNotBlank() }
                            ?.let { analyzeUrl.evalJS(it, raw) as Response }
                            ?: raw
                    }
                }.getOrElse { throwable ->
                    currentCoroutineContext().ensureActive()
                    val checkJs = httpTts.loginCheckJs
                    if (!checkJs.isNullOrBlank()) {
                        runCatching {
                            analyzeUrl.evalJS(checkJs, analyzeUrl.getErrResponse(throwable)) as Response
                        }.getOrElse { throw throwable }
                    } else {
                        throw throwable
                    }
                }
                response.headers["Content-Type"]?.substringBefore(";")?.let { contentType ->
                    val expected = httpTts.contentType
                    if (contentType == "application/json" || contentType.startsWith("text/")) {
                        throw NoStackTraceException(response.peekBody(8_192).string())
                    }
                    if (!expected.isNullOrBlank() && !contentType.matches(expected.toRegex())) {
                        throw NoStackTraceException("TTS服务器返回错误：" + response.peekBody(8_192).string())
                    }
                }
                currentCoroutineContext().ensureActive()
                return response.body.byteStream()
            } catch (e: Exception) {
                when (e) {
                    is CancellationException -> throw e
                    is ScriptException, is WrappedException -> {
                        AppLog.put("AI 聊天 TTS JS 错误\n${e.localizedMessage}", e, true)
                        e.printOnDebug()
                        throw e
                    }
                    is SocketTimeoutException, is ConnectException -> {
                        errorCount++
                        if (errorCount > 2) throw e
                        delay((errorCount * 800L).coerceAtMost(2_400L))
                    }
                    else -> {
                        errorCount++
                        e.printOnDebug()
                        if (errorCount > 2) throw e
                        delay((errorCount * 800L).coerceAtMost(2_400L))
                    }
                }
            }
        }
    }

    private fun playFile(file: File, playbackKey: String, fence: FilePluginPlaybackFence?) {
        fence?.requireCurrent()
        stopHttpPlayback(cancelJob = false, clearState = false)
        val player = MediaPlayer()
        mediaPlayer = player
        player.setOnCompletionListener { if (mediaPlayer === it) stopHttpPlayback(cancelJob = false) }
        player.setOnErrorListener { owner, _, _ ->
            if (mediaPlayer === owner) stopHttpPlayback(cancelJob = false)
            true
        }
        player.setOnPreparedListener {
            if (mediaPlayer !== it || _playbackState.value.key != playbackKey) return@setOnPreparedListener
            try {
                if (fence != null) fence.whileCurrent { it.start(); Unit } else it.start()
                _playbackState.value = PlaybackState(key = playbackKey, playing = true)
            } catch (_: StaleFilePluginSynthesisException) {
                stopHttpPlayback(cancelJob = false)
            }
        }
        try {
            player.setDataSource(file.absolutePath)
            player.prepareAsync()
        } catch (t: Throwable) {
            if (mediaPlayer === player) stopHttpPlayback(cancelJob = false)
            throw t
        }
    }

    private fun stopHttpPlayback(cancelJob: Boolean = true, clearState: Boolean = true) {
        if (cancelJob) {
            speakJob?.cancel()
            speakJob = null
        }
        mediaPlayer?.let { player ->
            runCatching {
                player.stop()
                player.release()
            }
        }
        mediaPlayer = null
        if (clearState) {
            _playbackState.value = PlaybackState()
        }
    }

    private fun clearPlaybackState(key: String) {
        if (_playbackState.value.key == key) {
            _playbackState.value = PlaybackState()
        }
    }

    private fun speechCacheDir(): File {
        return File(appCtx.cacheDir, "aiChatTts").apply { mkdirs() }
    }

    private fun speechCacheName(text: String, route: SpeechRoute, fence: FilePluginPlaybackFence? = null): String {
        val fingerprint = if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            fence?.cacheKeyPrefix ?: TtsPluginManager.cacheFingerprint(route.engineValue, route.toneID)
        } else {
            ""
        }
        val raw = listOf(text, route.toJson(), fingerprint).joinToString("|")
        return MD5Utils.md5Encode(raw) + ".audio"
    }

    private fun httpTtsForRoute(route: SpeechRoute): HttpTTS? {
        val id = route.engineValue.toLongOrNull() ?: return null
        return appDb.httpTTSDao.get(id)
    }

    private fun fallbackRoute(route: SpeechRoute, budget: SpeechPlaybackAttemptBudget): SpeechRoute? {
        if (!budget.hasRemaining) return null
        val originalKey = SpeechVoiceGroupRepository.routeKey(route)
        return SpeechVoiceGroupRepository.assignableRoutes()
            .ifEmpty { SpeechVoiceCatalogRepository.assignableRoutes(appDb.httpTTSDao.all) }
            .firstOrNull { SpeechVoiceGroupRepository.routeKey(it) != originalKey && budget.canAdmit(it) }
    }

    private fun systemEnginePackage(routeJson: String): String? {
        val route = SpeechRoute.fromJson(routeJson)
        if (route.engineType != SpeechRoute.ENGINE_SYSTEM) return null
        return route.engineValue.takeIf { it.isNotBlank() }
    }

    private data class HttpSynthesisResult(
        val file: File? = null,
        val fallbackRoute: SpeechRoute? = null,
        val error: Throwable? = null,
        val fence: FilePluginPlaybackFence? = null
    )
}
