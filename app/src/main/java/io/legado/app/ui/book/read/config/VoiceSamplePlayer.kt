package io.legado.app.ui.book.read.config

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.dns.DnsScope
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.AudioDecodeException
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.HttpTtsRequestException
import io.legado.app.help.readaloud.speech.HttpTtsRequestOptions
import io.legado.app.help.readaloud.speech.HttpTtsSingleRequestExecutor
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.CueRatePlan
import io.legado.app.help.readaloud.speech.FilePluginPlaybackFence
import io.legado.app.help.readaloud.speech.StaleFilePluginSynthesisException
import io.legado.app.help.readaloud.speech.CueRatePlanner
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.service.BaseReadAloudService
import io.legado.tts.plugin.api.TtsCancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Single-route voice preview player.
 * Uses the exact same single-request HTTP pipeline as formal playback with short timeouts,
 * strict size cap, temp-file cleanup, mutual exclusion with ReadAloud playback,
 * real ExoPlayer decoding, and NO retries, fallback, audio cache writes, or blacklist writes.
 */
internal object VoiceSamplePlayer {

    enum class PreviewPhase {
        SYNTHESIZING,
        PLAYING
    }

    interface HttpPreviewFetcher {
        suspend fun fetchToFile(
            httpTts: HttpTTS,
            route: SpeechRoute,
            speakText: String,
            speakSpeed: Int,
            targetFile: File,
            maxBytes: Int
        )
    }

    interface PreviewPlaybackBackend {
        suspend fun playAudioFile(
            context: Context,
            file: File,
            playbackSpeed: Float,
            onPlaying: () -> Unit
        )
    }

    private const val LIMIT = 2 * 1024 * 1024
    private const val SAMPLE = "你好，这是当前音色的试听。"
    private const val SYNTH_TIMEOUT_MS = 12_000L
    private const val PLAY_TIMEOUT_MS = 20_000L

    private val defaultHttpFetcher = object : HttpPreviewFetcher {
        override suspend fun fetchToFile(
            httpTts: HttpTTS,
            route: SpeechRoute,
            speakText: String,
            speakSpeed: Int,
            targetFile: File,
            maxBytes: Int
        ) {
            HttpTtsSingleRequestExecutor.executeSingle(
                httpTts = httpTts,
                speakText = speakText,
                speakSpeed = speakSpeed,
                route = route,
                options = HttpTtsRequestOptions(
                    readTimeoutMs = 8_000L,
                    callTimeoutMs = 10_000L,
                    allowWebSocket = true,
                    dnsScope = DnsScope.MEDIA
                )
            ).use { response ->
                response.body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > maxBytes) {
                                throw HttpTtsRequestException(
                                    HttpTtsProbeStatus.UNAVAILABLE,
                                    "试听音频超过大小限制"
                                )
                            }
                            output.write(buffer, 0, count)
                        }
                        if (total == 0) {
                            throw HttpTtsRequestException(
                                HttpTtsProbeStatus.UNAVAILABLE,
                                "音源未返回音频"
                            )
                        }
                    }
                }
            }
        }
    }

    private val defaultPlaybackBackend = object : PreviewPlaybackBackend {
        override suspend fun playAudioFile(
            context: Context,
            file: File,
            playbackSpeed: Float,
            onPlaying: () -> Unit
        ) = playWithFence(context, file, playbackSpeed, null, onPlaying)

        suspend fun playWithFence(
            context: Context,
            file: File,
            playbackSpeed: Float,
            fileFence: FilePluginPlaybackFence?,
            onPlaying: () -> Unit
        ) {
            withContext(Dispatchers.Main.immediate) {
                val player = ExoPlayer.Builder(context.applicationContext).build()
                try {
                    withTimeout(PLAY_TIMEOUT_MS) {
                        suspendCancellableCoroutine<Unit> { done ->
                            var playingNotified = false
                            val listener = object : Player.Listener {
                                override fun onIsPlayingChanged(isPlaying: Boolean) {
                                    if (isPlaying && !playingNotified) {
                                        playingNotified = true
                                        onPlaying()
                                    }
                                }

                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (done.isActive && fileFence != null && playbackState == Player.STATE_READY && !player.playWhenReady) {
                                        try {
                                            fileFence.whileCurrent { player.play(); Unit }
                                        } catch (stale: StaleFilePluginSynthesisException) {
                                            done.resumeWithException(stale)
                                        }
                                    } else if (playbackState == Player.STATE_ENDED && done.isActive) {
                                        done.resume(Unit)
                                    }
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    if (done.isActive) {
                                        done.resumeWithException(
                                            AudioDecodeException("试听音频无法解码", error)
                                        )
                                    }
                                }
                            }
                            player.addListener(listener)
                            done.invokeOnCancellation {
                                runCatching { player.stop() }
                            }
                            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                            player.playbackParameters = PlaybackParameters(
                                playbackSpeed.coerceIn(
                                    SpeechSpeedManager.MIN_CORRECTION,
                                    SpeechSpeedManager.MAX_CORRECTION
                                ),
                                1.0f
                            )
                            // Imported audio does not start until preparation and a fresh epoch admission.
                            player.playWhenReady = fileFence == null
                            player.prepare()
                        }
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        runCatching {
                            player.stop()
                            player.release()
                        }
                    }
                }
            }
        }
    }

    @Volatile
    private var httpFetcher: HttpPreviewFetcher = defaultHttpFetcher

    @Volatile
    private var playbackBackend: PreviewPlaybackBackend = defaultPlaybackBackend

    @Volatile
    private var httpSourceLookup: (Long) -> HttpTTS? = { id -> appDb.httpTTSDao.get(id) }

    @Volatile
    private var pauseReadAloudHook: () -> Long? = { BaseReadAloudService.pauseForVoicePreview() }

    @Volatile
    private var resumeReadAloudHook: (Long?) -> Unit = { token ->
        BaseReadAloudService.resumeAfterVoicePreview(token)
    }

    @Volatile
    private var speechRatePercentProvider: () -> Int = { AppConfig.speechRatePlayPercent }

    private val sessionLock = Any()
    private val activeGeneration = AtomicLong(0L)
    private val legacyInFlight = mutableSetOf<Long>()
    private var roleReservation: Any? = null

    internal fun reserveRoleAudition(ticket: Any): Boolean = synchronized(sessionLock) {
        if (roleReservation != null || legacyInFlight.isNotEmpty()) false
        else { roleReservation = ticket; true }
    }

    internal fun releaseRoleAudition(ticket: Any) {
        synchronized(sessionLock) {
            if (roleReservation === ticket) roleReservation = null
        }
    }

    internal suspend fun fetchRoleAudio(source: HttpTTS, route: SpeechRoute, text: String,
        speed: Int, file: File, maxBytes: Int) {
        defaultHttpFetcher.fetchToFile(source, route, text, speed, file, maxBytes)
    }

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var heldPauseToken: Long? = null

    @VisibleForTesting
    fun configureForTest(
        httpFetcher: HttpPreviewFetcher = defaultHttpFetcher,
        playbackBackend: PreviewPlaybackBackend = defaultPlaybackBackend,
        httpSourceLookup: (Long) -> HttpTTS? = { id -> appDb.httpTTSDao.get(id) },
        pauseReadAloud: () -> Long? = { null },
        resumeReadAloud: (Long?) -> Unit = {},
        speechRateProvider: () -> Int = { 10 },
        speechRatePercentProvider: (() -> Int)? = null
    ) {
        this.httpFetcher = httpFetcher
        this.playbackBackend = playbackBackend
        this.httpSourceLookup = httpSourceLookup
        this.pauseReadAloudHook = pauseReadAloud
        this.resumeReadAloudHook = resumeReadAloud
        this.speechRatePercentProvider = speechRatePercentProvider ?: { speechRateProvider() * 10 }
    }

    @VisibleForTesting
    fun resetForTest() {
        stopCurrent()
        httpFetcher = defaultHttpFetcher
        playbackBackend = defaultPlaybackBackend
        httpSourceLookup = { id -> appDb.httpTTSDao.get(id) }
        pauseReadAloudHook = { BaseReadAloudService.pauseForVoicePreview() }
        resumeReadAloudHook = { token -> BaseReadAloudService.resumeAfterVoicePreview(token) }
        speechRatePercentProvider = { AppConfig.speechRatePlayPercent }
    }

    fun stopCurrent() {
        val (jobToCancel, tokenToResume) = synchronized(sessionLock) {
            activeGeneration.incrementAndGet()
            val j = activeJob
            activeJob = null
            val t = heldPauseToken
            heldPauseToken = null
            j to t
        }
        jobToCancel?.cancel()
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_SAMPLE)
        resumeReadAloudHook(tokenToResume)
    }

    suspend fun play(
        context: Context,
        route: SpeechRoute,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        allowArchivedHttp: Boolean = false,
        httpSourceOverride: HttpTTS? = null,
        onPhase: (PreviewPhase) -> Unit = {}
    ) {
        require(route.engineType == SpeechRoute.ENGINE_HTTP || route.engineType == SpeechRoute.ENGINE_PLUGIN)
        // Unknown legacy dynamic tones cannot interrupt a currently playing sample or narration.
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            val dynamicStatus = TtsPluginManager.dynamicToneStatus(route.engineValue, route.toneID)
            check(dynamicStatus == null || (dynamicStatus == TtsPluginManager.DynamicVoiceStatus.VERIFIED &&
                TtsPluginManager.dynamicStyleAllowed(route.engineValue, route.toneID, route.emotionTag))) {
                "动态音色来源或风格未核对，无法试听"
            }
        }
        val myJob = currentCoroutineContext()[Job]
        val myGeneration: Long
        val previousJob: Job?
        synchronized(sessionLock) {
            check(roleReservation == null) { "角色试听正在进行，请先停止" }
            myGeneration = activeGeneration.incrementAndGet()
            legacyInFlight.add(myGeneration)
            previousJob = activeJob
            activeJob = myJob
            if (heldPauseToken == null) {
                heldPauseToken = runCatching { pauseReadAloudHook() }.getOrNull()
            }
        }
        fun isCurrentGeneration(): Boolean = activeGeneration.get() == myGeneration

        var ownedFile: File? = null
        var httpSource: HttpTTS? = null
        var recordedAvailable = false
        var fileFence: FilePluginPlaybackFence? = null

        try {
            previousJob?.cancel()
            TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_SAMPLE)
            var file = File(context.cacheDir, "legado-voice-preview-${UUID.randomUUID()}.audio").also { ownedFile = it }
            val percent = runCatching { speechRatePercentProvider() }.getOrDefault(100).coerceIn(25,500)
            val speakSpeed = ((percent + 5)/10).coerceIn(5,50)
            var plan = CueRatePlan(speakSpeed, mode = "preview-pending", globalRatePercent = percent)
            if (isCurrentGeneration()) onPhase(PreviewPhase.SYNTHESIZING)
            withTimeout(SYNTH_TIMEOUT_MS) {
                if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
                    fileFence = FilePluginPlaybackFence.capture(route)
                    plan = CueRatePlanner.resolve(route, null, speakSpeed, false, speedOverride, percent)
                    val signal = TtsCancellationSignal()
                    val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                        if (cause != null) signal.cancel()
                    }
                    try {
                        val bytes = withContext(Dispatchers.IO) {
                            fileFence?.synthesize(
                                text = SAMPLE,
                                speechRate = plan.speechRate,
                                resolvedSpeed = plan.pluginRate,
                                signal = signal,
                                scope = TtsPluginManager.SCOPE_SAMPLE,
                                speedOverride = speedOverride,
                                pitchOverride = pitchOverride,
                                volumeOverride = volumeOverride
                            ) ?: TtsPluginManager.synthesizeToBytes(
                                route = route,
                                text = SAMPLE,
                                speechRate = plan.speechRate,
                                resolvedSpeed = plan.pluginRate,
                                externalCancellation = signal,
                                scope = TtsPluginManager.SCOPE_SAMPLE,
                                speedOverride = speedOverride,
                                pitchOverride = pitchOverride,
                                volumeOverride = volumeOverride
                            )
                        }
                        if (bytes.isEmpty()) {
                            throw IOException("插件未返回可播放的音频")
                        }
                        val ext = if (isWavBytes(bytes)) "wav" else "mp3"
                        file = File(context.cacheDir, "legado-voice-preview-${UUID.randomUUID()}.$ext").also { ownedFile = it }
                        withContext(Dispatchers.IO) {
                            file.writeBytes(bytes)
                        }
                    } finally {
                        handle?.dispose()
                    }
                } else if (httpSourceOverride != null) {
                    plan = CueRatePlanner.resolve(route, httpSourceOverride, speakSpeed, false, globalRatePercent = percent)
                    withContext(Dispatchers.IO) {
                        httpFetcher.fetchToFile(
                            httpTts = httpSourceOverride,
                            route = route,
                            speakText = SAMPLE,
                            speakSpeed = plan.speechRate,
                            targetFile = file,
                            maxBytes = LIMIT
                        )
                    }
                } else {
                    val id = route.engineValue.toLongOrNull()
                        ?: throw HttpTtsRequestException(
                            HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG,
                            "HTTP 音源 ID 无效"
                        )
                    val source = httpSourceLookup(id)
                        ?: throw HttpTtsRequestException(
                            HttpTtsProbeStatus.UNAVAILABLE,
                            "HTTP 音源不存在或已删除"
                        )
                    httpSource = source
                    if (!allowArchivedHttp && TtsEngineMetadataStore.isHttpArchived(source.id)) {
                        throw HttpTtsRequestException(
                            HttpTtsProbeStatus.UNAVAILABLE,
                            "该音源已归档，请从失效归档中复测"
                        )
                    }
                    plan = CueRatePlanner.resolve(route, source, speakSpeed, false, globalRatePercent = percent)
                    withContext(Dispatchers.IO) {
                        httpFetcher.fetchToFile(
                            httpTts = source,
                            route = route,
                            speakText = SAMPLE,
                            speakSpeed = plan.speechRate,
                            targetFile = file,
                            maxBytes = LIMIT
                        )
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (!isCurrentGeneration()) {
                throw CancellationException("试听已切换")
            }
            fileFence?.requireCurrent()
            val onPlaying: () -> Unit = {
                    if (isCurrentGeneration()) {
                        onPhase(PreviewPhase.PLAYING)
                        httpSource?.let { src ->
                            if (!recordedAvailable) {
                                recordedAvailable = true
                                TtsEngineMetadataStore.saveProbeResult(
                                    source = src,
                                    route = route,
                                    status = HttpTtsProbeStatus.AVAILABLE,
                                    reason = "试听播放成功"
                                )
                            }
                        }
                    }
                }
            val backend = playbackBackend
            if (fileFence != null && backend === defaultPlaybackBackend) {
                defaultPlaybackBackend.playWithFence(context, file, plan.residual, fileFence, onPlaying)
            } else {
                backend.playAudioFile(context, file, plan.residual, onPlaying)
            }
            // If a backend completed synchronously without firing onPlaying, record only after real completion.
            if (isCurrentGeneration() && !recordedAvailable) {
                httpSource?.let { src ->
                    recordedAvailable = true
                    TtsEngineMetadataStore.saveProbeResult(
                        source = src,
                        route = route,
                        status = HttpTtsProbeStatus.AVAILABLE,
                        reason = "试听播放成功"
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            if (cancelled is kotlinx.coroutines.TimeoutCancellationException && isCurrentGeneration()) {
                httpSource?.let { src ->
                    val (status, reason) = HttpTtsSingleRequestExecutor.classifyThrowable(cancelled)
                    TtsEngineMetadataStore.saveProbeResult(src, route, status, reason)
                }
            }
            throw cancelled
        } catch (t: Throwable) {
            if (isCurrentGeneration()) {
                httpSource?.let { src ->
                    val (status, reason) = HttpTtsSingleRequestExecutor.classifyThrowable(t)
                    TtsEngineMetadataStore.saveProbeResult(src, route, status, reason)
                }
            }
            throw t
        } finally {
            try {
                ownedFile?.delete()
            } finally {
                val tokenToResume = synchronized(sessionLock) {
                    if (activeGeneration.get() == myGeneration) {
                        activeJob = null
                        val t = heldPauseToken
                        heldPauseToken = null
                        t
                    } else {
                        null
                    }
                }
                try {
                    if (tokenToResume != null) resumeReadAloudHook(tokenToResume)
                } finally {
                    synchronized(sessionLock) { legacyInFlight.remove(myGeneration) }
                }
            }
        }
    }

    private fun isWavBytes(bytes: ByteArray): Boolean {
        return bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }
}
