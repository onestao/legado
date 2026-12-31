package io.legado.app.service

import io.legado.app.help.http.dns.DnsScope
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.script.ScriptException
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.exoplayer.InputStreamDataSource
import io.legado.app.help.http.mediaHttpClient as okHttpClient
import io.legado.app.help.readaloud.ReadAloudLoudnessAudioProcessor
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.ReadAloudSpeakerLoudnessManager
import io.legado.app.help.readaloud.ReadAloudSpeechPlan
import io.legado.app.help.readaloud.ReadAloudSpeechPlanItem
import io.legado.app.help.readaloud.ReadAloudSpeechPlanner
import io.legado.app.help.readaloud.hasRealReadAloudContent
import io.legado.app.help.readaloud.readAloudSpeakFileKey
import io.legado.app.help.readaloud.ReadAloudSynthesisEffects
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.HttpTtsRequestOptions
import io.legado.app.help.readaloud.speech.HttpTtsSingleRequestExecutor
import io.legado.app.help.readaloud.speech.HttpTtsGuardUnsupportedException
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy
import io.legado.app.help.readaloud.speech.ReadAloudOfflineVoiceEvidence
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.CueAttributionState
import io.legado.app.help.readaloud.speech.CuePlaybackAttribution
import io.legado.app.help.readaloud.speech.CueRatePlan
import io.legado.app.help.readaloud.speech.AtomicSpeakCache
import io.legado.app.help.readaloud.speech.FilePluginPlaybackFence
import io.legado.app.help.readaloud.speech.StaleFilePluginSynthesisException
import io.legado.app.help.readaloud.speech.CueRatePlanner
import io.legado.app.help.readaloud.speech.preferredChapterAudioRoute
import io.legado.app.help.readaloud.speech.orderedNextChapterAudioRequests
import io.legado.app.help.readaloud.speech.NextAudioQueueOwner
import io.legado.app.help.readaloud.speech.NextAudioPrefetchAdmission
import io.legado.app.help.readaloud.speech.cachedStartupBatch
import io.legado.app.help.readaloud.speech.ReadAloudQueueEpoch
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.ui.book.read.page.entities.indexForChapterPosition
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import org.json.JSONObject
import org.mozilla.javascript.WrappedException
import splitties.init.appCtx
import java.io.File
import java.util.Locale
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 在线朗读
 */
@SuppressLint("UnsafeOptInUsageError")
class HttpReadAloudService : BaseReadAloudService(),
    Player.Listener {
    private val loudnessAudioProcessor by lazy {
        ReadAloudLoudnessAudioProcessor()
    }
    private val renderersFactory by lazy {
        object : DefaultRenderersFactory(this@HttpReadAloudService) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(loudnessAudioProcessor))
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
    }
    private val exoPlayer: ExoPlayer by lazy {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_500, 15_000, 350, 600)
            .build()
        ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(loadControl)
            .build()
    }
    private val ttsFolderPath: String by lazy {
        cacheDir.absolutePath + File.separator + "httpTTS" + File.separator
    }
    private val cache by lazy {
        SimpleCache(
            File(cacheDir, "httpTTS_cache"),
            LeastRecentlyUsedCacheEvictor(128 * 1024 * 1024),
            StandaloneDatabaseProvider(appCtx)
        )
    }
    private val loadErrorHandlingPolicy by lazy {
        CustomLoadErrorHandlingPolicy()
    }
    private var speechRatePercent: Int = AppConfig.speechRatePlayPercent
    private var downloadTask: Coroutine<*>? = null
    private var playIndexJob: Job? = null
    private var playErrorNo = 0
    private val downloadTaskActiveLock = Mutex()
    private val queueEpoch = ReadAloudQueueEpoch()
    // Main-thread only. STATE_ENDED can mean current queue temporarily ran out, not chapter end.
    private var waitingForCue: Int? = null
    @Volatile private var unavailableLocalCue: Pair<Long, Int>? = null
    private var handledOfflineEpoch: Any? = null
    private var retainedPolicyCue: MediaCueTag? = null

    private class NoLocalVoiceException : IllegalStateException("离线朗读：没有已验证可用的本地系统音色，请安装或启用系统离线语音")
    private data class OfflineLocalRoute(val route: SpeechRoute, val candidate: ReadAloudOfflinePolicy.Candidate)

    private class MediaCueTag(
        val cueIndex: Int,
        val plannedRoute: SpeechRoute?,
        actualRoute: SpeechRoute? = plannedRoute,
        isFallback: Boolean = false,
        ratePlan: CueRatePlan,
        fileFence: FilePluginPlaybackFence? = null,
        val offlinePolicy: ReadAloudOfflinePolicy.Snapshot? = null
    ) {
        @Volatile var fileFence: FilePluginPlaybackFence? = fileFence
            private set
        fun bindFileFence(value: FilePluginPlaybackFence?) { fileFence = value }
        // Assigned before this item enters ExoPlayer, never used by queue/cache logic.
        var roleCueReceiptForDisplay: ReadAloudRoleCueReceipt? = null
            private set
        fun bindRoleCueReceiptForDisplay(receipt: ReadAloudRoleCueReceipt?) {
            roleCueReceiptForDisplay = receipt
        }
        val attribution = CueAttributionState(CuePlaybackAttribution(actualRoute, isFallback, ratePlan))
        val actualRoute: SpeechRoute? get() = attribution.current.route
        val isFallback: Boolean get() = attribution.current.isFallback
        val ratePlan: CueRatePlan get() = attribution.current.ratePlan
    }

    private data class NextChapterSpeechPlan(
        val chapter: TextChapter,
        val plan: ReadAloudSpeechPlan,
        val candidate: AiReadAloudRoleService.NextRoleCandidate? = null
    )

    private data class SpeakAudioRequest(
        val index: Int,
        val text: String,
        val speakText: String,
        val fileName: String,
        val chapter: TextChapter?,
        val plannedRoute: SpeechRoute?,
        val route: SpeechRoute?,
        val isFallback: Boolean,
        val speechItem: ReadAloudSpeechPlanItem?,
        val httpTts: HttpTTS?,
        val ratePlan: CueRatePlan,
        val fileFence: FilePluginPlaybackFence? = null,
        val offlinePolicy: ReadAloudOfflinePolicy.Snapshot,
        val localCandidate: ReadAloudOfflinePolicy.Candidate? = null,
        val localPermit: ReadAloudOfflinePolicy.Permit? = null,
        val nextCandidate: AiReadAloudRoleService.NextRoleCandidate? = null
    )

    private data class SynthesisResult(
        val success: Boolean,
        val error: Throwable? = null,
        val actualRoute: SpeechRoute? = null,
        val actualFileName: String? = null,
        val isFallback: Boolean = false,
        val actualRatePlan: CueRatePlan? = null,
        val fileFence: FilePluginPlaybackFence? = null
    )

    private fun suppressRouteTtsError(route: SpeechRoute?): Boolean {
        return AppConfig.aiReadAloudRoleEnabled && route?.isConfigured == true
    }

    override fun onCreate() {
        super.onCreate()
        exoPlayer.addListener(this)
    }

    override fun onDestroy() {
        synchronized(queueEpoch) { queueEpoch.next() }
        clearAudioPrefetchState()
        waitingForCue = null
        super.onDestroy()
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        downloadTask?.cancel()
        exoPlayer.release()
        cache.release()
        Coroutine.async {
            removeCacheFile()
        }
    }

    override fun play() {
        pageChanged = false
        exoPlayer.stop()
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
        } else {
            super.play()
            if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream()
            } else {
                downloadAndPlayAudios()
            }
        }
    }

    override fun playStop() {
        retainedPolicyCue = null
        synchronized(queueEpoch) { queueEpoch.next() }
        clearAudioPrefetchState()
        waitingForCue = null
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        downloadTask?.cancel()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.volume = 1f
        exoPlayer.playbackParameters = PlaybackParameters.DEFAULT
        loudnessAudioProcessor.setGain(1f)
        playIndexJob?.cancel()
    }

    private fun updateNextPos() {
        if (!moveToNextCue()) {
            nextChapter()
        }
    }

    protected override fun moveToCue(
        cueIndex: Int,
        chapterPosition: Int,
        expectedChapterIndex: Int,
        play: Boolean
    ) {
        if (expectedChapterIndex >= 0 && expectedChapterIndex != ReadBook.durChapterIndex) return
        val targetIndex = when {
            chapterPosition >= 0 -> readAloudCues.indexForChapterPosition(chapterPosition)
            cueIndex in contentList.indices -> cueIndex
            else -> -1
        }
        if (targetIndex !in contentList.indices) return
        val mediaIndex = (0 until exoPlayer.mediaItemCount).firstOrNull { index ->
            mediaItemCueIndex(exoPlayer.getMediaItemAt(index)) == targetIndex
        }
        if (mediaIndex == null) {
            playStop()
            syncToCueIndex(targetIndex)
            upTtsProgress(readAloudNumber + 1)
            if (play) {
                play()
            } else {
                pageChanged = true
                postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
            }
            return
        }
        if (mediaCueTag(exoPlayer.getMediaItemAt(mediaIndex))?.fileFence?.isCurrent() == false) {
            playStop()
            syncToCueIndex(targetIndex)
            upTtsProgress(readAloudNumber + 1)
            if (play) play() else {
                pageChanged = true
                postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
            }
            return
        }
        waitingForCue = null
        playIndexJob?.cancel()
        syncToCueIndex(targetIndex)
        applyCuePlaybackAudioParams(targetIndex)
        upTtsProgress(readAloudNumber + 1)
        exoPlayer.seekTo(mediaIndex, 0L)
        if (exoPlayer.playbackState == Player.STATE_IDLE) {
            exoPlayer.prepare()
        }
        if (play) {
            if (pause) {
                super.resumeReadAloud()
            }
            exoPlayer.play()
            postExoPlaybackPhase()
            resumeFileAudioPrefetchIfReady()
        } else {
            exoPlayer.pause()
            super.pauseReadAloud(abandonFocus = false)
            postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
        }
        upPlayPos()
    }

    private fun mediaCueTag(mediaItem: MediaItem?): MediaCueTag? {
        return mediaItem?.localConfiguration?.tag as? MediaCueTag
    }

    private fun mediaItemCueIndex(mediaItem: MediaItem?): Int? {
        return when (val tag = mediaItem?.localConfiguration?.tag) {
            is MediaCueTag -> tag.cueIndex
            is Int -> tag
            else -> null
        }?.takeIf { it in contentList.indices }
    }

    private fun actualRouteForCue(cueIndex: Int = nowSpeak): SpeechRoute? {
        val currentItem = exoPlayer.currentMediaItem
        val currentTag = mediaCueTag(currentItem)
        if (currentTag != null && currentTag.cueIndex == cueIndex) {
            currentTag.actualRoute?.let { return it }
        }
        return speechRouteForIndex(cueIndex)
    }

    private fun isFallbackCue(cueIndex: Int = nowSpeak): Boolean {
        val currentTag = mediaCueTag(exoPlayer.currentMediaItem)
        if (currentTag != null && currentTag.cueIndex == cueIndex) {
            return currentTag.isFallback
        }
        return false
    }

    private fun syncToMediaItemCue(mediaItem: MediaItem? = exoPlayer.currentMediaItem): Int {
        val cueIndex = mediaItemCueIndex(mediaItem)
        if (cueIndex != null) {
            if (cueIndex != nowSpeak) {
                syncToCueIndex(cueIndex)
            }
            applyCuePlaybackAudioParams(cueIndex)
            return cueIndex
        }
        return nowSpeak
    }

    private fun applySpeakerVolume(cueIndex: Int = nowSpeak) {
        exoPlayer.volume = 1f
        loudnessAudioProcessor.setGain(speakerLoudnessInfo(cueIndex).gain)
    }

    private fun applyCuePlaybackAudioParams(cueIndex: Int = nowSpeak) {
        applySpeakerVolume(cueIndex)
        val tag = mediaCueTag(exoPlayer.currentMediaItem)?.takeIf { it.cueIndex == cueIndex }
            ?: (0 until exoPlayer.mediaItemCount).asSequence()
                .mapNotNull { mediaCueTag(exoPlayer.getMediaItemAt(it)) }.firstOrNull { it.cueIndex == cueIndex }
        val targetSpeed = tag?.ratePlan?.residual ?: 1f
        val current = exoPlayer.playbackParameters
        if (abs(current.speed - targetSpeed) >= 0.005f || abs(current.pitch - 1.0f) >= 0.005f) {
            exoPlayer.playbackParameters = PlaybackParameters(targetSpeed, 1.0f)
        }
    }

    override fun onReadAloudAudioConfigChanged() {
        applyCuePlaybackAudioParams()
        postExoPlaybackPhase()
    }

    override fun onReadAloudRateConfigChanged() {
        refreshFutureRateQueue()
    }

    /** Keep the existing playing/paused item and its rate plan. Never cancel its active stream. */
    private fun refreshFutureRateQueue() {
        if (contentList.isEmpty()) return
        val currentIdx = exoPlayer.currentMediaItemIndex
        val currentCue = mediaItemCueIndex(exoPlayer.currentMediaItem)
        downloadTask?.cancel()
        val window = ReadAloudQueueEpoch.retainedWindow(currentIdx, currentCue,
            exoPlayer.mediaItemCount, contentList.size)
        if (window != null) {
            // Explicit seek to an earlier cue must rebuild it at the new rate, not use old media.
            if (window.removeBefore > 0) exoPlayer.removeMediaItems(0, window.removeBefore)
            if (window.removeAfterStart < exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItems(window.removeAfterStart, exoPlayer.mediaItemCount)
            }
            val next = window.nextCue
            if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream(startCueIndex = next, appendOnly = true)
            } else {
                downloadAndPlayAudios(startCueIndex = next, appendOnly = true)
            }
        } else {
            // No audio item exists yet; rebuilding does not move the saved reader/cue position.
            if (AppConfig.streamReadAloudAudio) downloadAndPlayAudiosStream(nowSpeak)
            else downloadAndPlayAudios(nowSpeak)
        }
    }

    private fun resumeWaitingCue(generation: Long) {
        if (!queueEpoch.isCurrent(generation)) return
        val cue = waitingForCue ?: return
        val index = (0 until exoPlayer.mediaItemCount).firstOrNull {
            mediaItemCueIndex(exoPlayer.getMediaItemAt(it)) == cue
        } ?: run {
            if (unavailableLocalCue == (generation to cue)) {
                nowSpeak = cue
                paragraphStartPos = 0
                syncReadAloudPositionToCue()
                waitingForCue = null
                pauseNoLocalVoice()
            }
            return
        }
        if (!admitFileCue(exoPlayer.getMediaItemAt(index))) return
        waitingForCue = null
        exoPlayer.seekTo(index, 0L)
        syncToMediaItemCue()
        exoPlayer.prepare()
        if (!pause) exoPlayer.play()
    }

    override fun onEngineAvailabilityChanged() {
        if (exoPlayer.isPlaying && exoPlayer.currentMediaItemIndex in 0 until exoPlayer.mediaItemCount) {
            // Let the currently playing sentence finish; rebuild queue from the very next sentence.
            downloadTask?.cancel()
            TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
            val currentMediaIdx = exoPlayer.currentMediaItemIndex
            val removeStart = currentMediaIdx + 1
            if (removeStart < exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItems(removeStart, exoPlayer.mediaItemCount)
            }
            val currentCueIdx = mediaItemCueIndex(exoPlayer.currentMediaItem) ?: nowSpeak
            val nextStartCue = currentCueIdx + 1
            if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream(startCueIndex = nextStartCue, appendOnly = true)
            } else {
                downloadAndPlayAudios(startCueIndex = nextStartCue, appendOnly = true)
            }
        } else {
            rebuildCurrentReadAloud()
        }
    }

    private fun downloadAndPlayAudios(startCueIndex: Int = nowSpeak, appendOnly: Boolean = false) {
        val generation = synchronized(queueEpoch) { queueEpoch.next() }
        clearAudioPrefetchState()
        if (!appendOnly) {
            waitingForCue = null
            exoPlayer.clearMediaItems()
        }
        downloadTask?.cancel()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                val httpTts = ReadAloud.httpTTS
                val requests = buildCurrentAudioRequests(httpTts, startCueIndex, generation)
                if (requests.isEmpty() && appendOnly) {
                    launch(Main) { resumeWaitingCue(generation) }
                    return@execute
                }
                if (requests.isEmpty() && !appendOnly) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        toastOnUi("当前没有可用的朗读引擎，已暂停朗读")
                        pauseReadAloud()
                    }
                    return@execute
                }
                val chunkSize = if (requests.firstOrNull()?.offlinePolicy?.localOnly == true) 1 else maxSynthesisThreadCount(requests)
                val startupTime = SystemClock.elapsedRealtime()
                fun enqueue(
                    chunk: List<SpeakAudioRequest>,
                    prepared: Map<Int, SynthesisResult>,
                    startupMode: String? = null
                ) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        chunk.forEach { request ->
                            if (!isCurrentOfflinePolicy(request.offlinePolicy)) return@launch
                            val result = prepared[request.index]
                            val targetFileName = result?.actualFileName ?: request.fileName
                            val actualRoute = result?.actualRoute ?: request.route
                            val fallbackUsed = result?.isFallback ?: request.isFallback
                            val file = getSpeakFileAsMd5(targetFileName)
                            val fence = result?.fileFence ?: request.fileFence.takeIf { actualRoute == request.route }
                            val actualRate = result?.actualRatePlan ?: request.ratePlan
                            if (fence != null || request.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL) {
                                if (fence?.isCurrent() == false) {
                                    pauseRetiredFileRoute()
                                    return@launch
                                }
                                // An already admitted open may finish; a queued old file cannot start after update.
                                val tag = MediaCueTag(request.index, request.plannedRoute, actualRoute, fallbackUsed, actualRate, fence, request.offlinePolicy)
                                tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request))
                                val factory = DataSource.Factory {
                                    InputStreamDataSource {
                                        requireRequestPolicy(request, actualRoute)
                                        withCurrentOfflinePolicy(request.offlinePolicy) {
                                            fence?.whileCurrent { file.inputStream() } ?: file.inputStream()
                                        }
                                    }
                                }
                                exoPlayer.addMediaSource(createMediaSource(factory, request.copy(fileName = targetFileName), tag, Uri.fromFile(file)))
                            } else {
                                exoPlayer.addMediaItem(
                                    mediaItemForRequest(request, Uri.fromFile(file), actualRoute, fallbackUsed, ratePlan = actualRate)
                                )
                            }
                        }
                        resumeWaitingCue(generation)
                        startupMode?.let {
                            AppLog.putDebug("TTS first queue: mode=$it elapsedMs=${SystemClock.elapsedRealtime() - startupTime}")
                        }
                    }
                }
                requests.chunked(chunkSize).forEachIndexed { batchIndex, chunk ->
                    ensureActive()
                    val split = cachedStartupBatch(chunk, batchIndex == 0 && !chunk.first().offlinePolicy.localOnly,
                        ready = ::hasCurrentCachedRequest,
                        key = { it.fileName })
                    if (split != null) {
                        val firstResult = prepareAudioRequestWithResult(split.first, true, generation)
                            ?: return@execute
                        enqueue(listOf(split.first), mapOf(split.first.index to firstResult), "readyObserved")
                        val prepared = prepareAudioRequestsWithResults(
                            split.remainingToPrepare, pauseOnFailure = true, generation = generation
                        ) ?: return@execute
                        val ordered = split.remaining.associate { request ->
                            request.index to if (request.fileName == split.first.fileName) {
                                firstResult
                            } else checkNotNull(prepared[request.index])
                        }
                        enqueue(split.remaining, ordered)
                    } else {
                        val local = chunk.first().offlinePolicy.localOnly
                        val prepared = prepareAudioRequestsWithResults(
                            chunk, pauseOnFailure = !local, generation = generation
                        ) ?: run {
                            if (local) {
                                val failed = chunk.first().index
                                unavailableLocalCue = generation to failed
                                launch(Main) {
                                    if (!queueEpoch.isCurrent(generation)) return@launch
                                    if (!appendOnly && failed == startCueIndex) pauseNoLocalVoice()
                                    else resumeWaitingCue(generation)
                                }
                            }
                            return@execute
                        }
                        enqueue(chunk, prepared, if (batchIndex == 0) "normalBatch" else null)
                    }
                }
                if (unavailableLocalCue?.first == generation) return@execute
                createAudioPrefetchState(generation, fileMode = true)?.let { state ->
                    audioPrefetchState = state
                    preDownloadAudios(httpTts, state)
                }
            }
        }.onError {
            if (!queueEpoch.isCurrent(generation)) return@onError
            if (it is StaleFilePluginSynthesisException) {
                lifecycleScope.launch(Main) { if (queueEpoch.isCurrent(generation)) pauseRetiredFileRoute() }
                return@onError
            }
            if (it is NoLocalVoiceException) {
                lifecycleScope.launch(Main) { if (queueEpoch.isCurrent(generation)) pauseNoLocalVoice() }
                return@onError
            }
            if (it is CancellationException) return@onError
            AppLog.put("朗读下载出错\n${it.localizedMessage}", it, true)
        }
    }

    private class AudioPrefetchState(val owner: NextAudioQueueOwner, val fileMode: Boolean) {
        // Both fields below are accessed only under downloadTaskActiveLock.
        val admission = NextAudioPrefetchAdmission()
        var target: TextChapter? = null
    }

    @Volatile private var audioPrefetchState: AudioPrefetchState? = null
    @Volatile private var nextAudioPrefetchJob: Job? = null
    @Volatile private var resumeAudioPrefetchJob: Job? = null

    private fun clearAudioPrefetchState() {
        audioPrefetchState = null
        nextAudioPrefetchJob?.cancel()
        resumeAudioPrefetchJob?.cancel()
    }

    override fun onNextRoleWorkInvalidated() {
        nextAudioPrefetchJob?.cancel()
        resumeAudioPrefetchJob?.cancel()
    }

    private fun createAudioPrefetchState(generation: Long, fileMode: Boolean): AudioPrefetchState? {
        if (!queueEpoch.isCurrent(generation)) return null
        val bookUrl = ReadBook.book?.bookUrl ?: return null
        return AudioPrefetchState(NextAudioQueueOwner(
            bookUrl, ReadBook.durChapterIndex, currentReadAloudSessionId, generation
        ), fileMode)
    }

    private fun isAudioPrefetchOwnerCurrent(state: AudioPrefetchState): Boolean =
        audioPrefetchState === state && BaseReadAloudService.isPlay() &&
            state.owner.matches(ReadBook.book?.bookUrl, ReadBook.durChapterIndex,
                currentReadAloudSessionId, queueEpoch.current()) &&
            isCurrentReadAloudSession(state.owner.session)

    // Only file mode has finished all current synthesis here. Do not admit new speculative
    // streaming work from resume until the independent ExoPlayer stream producer shares a lease.
    private fun resumeFileAudioPrefetchIfReady() {
        val state = audioPrefetchState ?: return
        if (!state.fileMode || AppConfig.streamReadAloudAudio ||
            !isAudioPrefetchOwnerCurrent(state) || resumeAudioPrefetchJob?.isActive == true) return
        val task = lifecycleScope.launch(IO, start = CoroutineStart.LAZY) {
            try {
                downloadTaskActiveLock.withLock {
                    ensureActive()
                    if (!isAudioPrefetchOwnerCurrent(state) || state.admission.finished) return@withLock
                    preDownloadAudios(ReadAloud.httpTTS, state)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppLog.putDebug("TTS next prefetch resume stopped")
            }
        }
        resumeAudioPrefetchJob = task
        task.start()
    }

    private suspend fun preDownloadAudios(httpTts: HttpTTS?, state: AudioPrefetchState) = coroutineScope {
        if (!isAudioPrefetchOwnerCurrent(state) || state.admission.finished) return@coroutineScope
        val task = launch(start = CoroutineStart.LAZY) {
            val requests = waitForNextChapterAudioRequests(httpTts, state)
            val target = requests.firstOrNull()?.chapter ?: return@launch
            if (!isAudioPrefetchOwnerCurrent(state) || target.chapter.index != state.owner.sourceChapter + 1 ||
                ReadBook.nextTextChapter !== target) return@launch
            if (state.target != null && state.target !== target) {
                state.admission.finish()
                return@launch
            }
            state.target = target
            fun allowed(request: SpeakAudioRequest): Boolean =
                isAudioPrefetchOwnerCurrent(state) && ReadBook.nextTextChapter === target &&
                    request.chapter === target &&
                    isCurrentOfflinePolicy(request.offlinePolicy) &&
                    request.fileFence?.isCurrent() != false &&
                    (request.nextCandidate?.let { candidate ->
                        nextRolePrefetchOwner(candidate.chapter) &&
                            AiReadAloudRoleService.nextCandidateStillValid(candidate)
                    } ?: true)
            val ordered = orderedNextChapterAudioRequests(requests, state.fileMode) { it.fileName }
            if (!state.admission.bind(ordered.map { it.fileName })) {
                state.admission.finish()
                return@launch
            }
            val started = SystemClock.elapsedRealtime()
            var completed = 0
            for ((position, request) in ordered.withIndex()) {
                ensureActive()
                if (!allowed(request)) return@launch
                val ready = hasCurrentCachedRequest(request)
                when (state.admission.decide(request.fileName, ready)) {
                    NextAudioPrefetchAdmission.Decision.READY -> completed++
                    NextAudioPrefetchAdmission.Decision.STOP -> break
                    NextAudioPrefetchAdmission.Decision.START -> {
                        if (prepareAudioRequestsWithResults(
                                listOf(request), pauseOnFailure = false, prefetchAllowed = ::allowed
                            ) == null) {
                            if (!allowed(request)) return@launch
                            break
                        }
                        completed++
                    }
                }
                if (position == 0 && allowed(request)) {
                    val firstReady = hasCurrentCachedRequest(request)
                    AppLog.putDebug("TTS next first: exactReady=$firstReady elapsedMs=${SystemClock.elapsedRealtime() - started}")
                }
            }
            ensureActive()
            if (isAudioPrefetchOwnerCurrent(state)) {
                state.admission.finish()
                ordered.firstOrNull()?.takeIf(::allowed)?.let { first ->
                    val exactFirstReady = hasCurrentCachedRequest(first)
                    AppLog.putDebug("TTS next warm: fileMode=${state.fileMode} requested=${ordered.size} completed=$completed " +
                        "exactFirstReady=$exactFirstReady elapsedMs=${SystemClock.elapsedRealtime() - started}")
                }
            }
        }
        nextAudioPrefetchJob = task
        try {
            if (!isAudioPrefetchOwnerCurrent(state)) task.cancel() else task.start()
            task.join()
        } finally {
            if (nextAudioPrefetchJob === task) nextAudioPrefetchJob = null
        }
    }

    private fun downloadAndPlayAudiosStream(startCueIndex: Int = nowSpeak, appendOnly: Boolean = false) {
        val generation = synchronized(queueEpoch) { queueEpoch.next() }
        clearAudioPrefetchState()
        if (!appendOnly) {
            waitingForCue = null
            exoPlayer.clearMediaItems()
        }
        downloadTask?.cancel()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                val httpTts = ReadAloud.httpTTS
                val requests = buildCurrentAudioRequests(httpTts, startCueIndex, generation)
                if (requests.isEmpty() && appendOnly) {
                    launch(Main) { resumeWaitingCue(generation) }
                    return@execute
                }
                if (requests.isEmpty() && !appendOnly) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        toastOnUi("当前没有可用的朗读引擎，已暂停朗读")
                        pauseReadAloud()
                    }
                    return@execute
                }
                requests.forEach { request ->
                    ensureActive()
                    request.fileFence?.requireCurrent()
                    val tag = MediaCueTag(
                        cueIndex = request.index,
                        plannedRoute = request.plannedRoute,
                        actualRoute = request.route,
                        isFallback = request.isFallback,
                        ratePlan = request.ratePlan,
                        fileFence = request.fileFence,
                        offlinePolicy = request.offlinePolicy
                    )
                    val factory = createDataSourceFactory(request, tag)
                    val mediaSource = createMediaSource(factory, request, tag)
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation) || !isCurrentOfflinePolicy(request.offlinePolicy)) return@launch
                        tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request))
                        exoPlayer.addMediaSource(mediaSource)
                        resumeWaitingCue(generation)
                    }
                }
                // Prefetch the next chapter using distinct file synthesis/cache keys.
                // A fallback is written only to its own actual-route key, never the primary stream key.
                if (unavailableLocalCue?.first == generation) return@execute
                createAudioPrefetchState(generation, fileMode = false)?.let { state ->
                    audioPrefetchState = state
                    preDownloadAudios(httpTts, state)
                }
            }
        }.onError {
            if (!queueEpoch.isCurrent(generation)) return@onError
            if (it is StaleFilePluginSynthesisException) {
                lifecycleScope.launch(Main) { if (queueEpoch.isCurrent(generation)) pauseRetiredFileRoute() }
                return@onError
            }
            if (it is NoLocalVoiceException) {
                lifecycleScope.launch(Main) { if (queueEpoch.isCurrent(generation)) pauseNoLocalVoice() }
                return@onError
            }
            if (it is CancellationException) return@onError
            AppLog.put("朗读下载出错\n${it.localizedMessage}", it, true)
        }
    }

    private suspend fun waitForNextChapterAudioRequests(
        httpTts: HttpTTS?, state: AudioPrefetchState
    ): List<SpeakAudioRequest> {
        repeat(120) { attempt ->
            currentCoroutineContext().ensureActive()
            if (!isAudioPrefetchOwnerCurrent(state)) return emptyList()
            val requests = buildNextChapterAudioRequests(httpTts)
            if (requests.isNotEmpty()) return requests
            if (currentOfflinePolicy().localOnly) return emptyList()
            if (attempt < 119) delay(5_000)
        }
        return emptyList()
    }

    private fun systemPackageRevision(enginePackage: String): String? = runCatching {
        if (enginePackage.isBlank()) return@runCatching null
        val info = packageManager.getPackageInfo(enginePackage, 0)
        "${info.versionCode}:${info.lastUpdateTime}"
    }.getOrNull()

    private fun blockedSystemVoices(): Set<Pair<String, String>> {
        val blockedGroups = appDb.readAloudSpeakerGroupDao.groups()
            .filter(SpeechVoiceGroupRepository::isInvalidGroup).map { it.id }.toSet()
        if (blockedGroups.isEmpty()) return emptySet()
        return appDb.readAloudSpeakerGroupDao.items().mapNotNull { item ->
            if (item.groupId !in blockedGroups || item.engineType != SpeechRoute.ENGINE_SYSTEM) null
            else resolveSystemTtsEngine(item.engineValue)?.let { it to item.toneID }
        }.toSet()
    }

    private fun offlineSystemRouteAllowed(route: SpeechRoute, blocked: Set<Pair<String, String>> = blockedSystemVoices()): Boolean {
        // Legacy system entries may store picker JSON and a display name. Suppression must
        // survive raw-package/Voice.name projection. Empty tone is a broad blocked engine.
        val engine = resolveSystemTtsEngine(route.engineValue) ?: return false
        return route.isConfigured && (engine to "") !in blocked && (engine to route.toneID) !in blocked
    }

    private suspend fun offlineSystemRoutes(enginePackage: String, blocked: Set<Pair<String, String>>): List<OfflineLocalRoute> {
        val revision = systemPackageRevision(enginePackage) ?: return emptyList()
        val done = CompletableDeferred<Int>()
        val tts = withContext(NonCancellable + Main) {
            TextToSpeech(this@HttpReadAloudService, { status -> done.complete(status) }, enginePackage)
        }
        return try {
            if (withTimeoutOrNull(4_000L) { done.await() } != TextToSpeech.SUCCESS) return emptyList()
            tts.voices.orEmpty().mapNotNull { voice ->
                val route = SpeechRoute(engineType = SpeechRoute.ENGINE_SYSTEM, engineValue = enginePackage,
                    toneID = voice.name, speakerName = voice.name, source = SpeechRoute.SOURCE_AUTO)
                if (!offlineSystemRouteAllowed(route, blocked)) return@mapNotNull null
                val candidate = ReadAloudOfflineVoiceEvidence.systemCandidate(enginePackage,
                    ReadAloudOfflineVoiceEvidence.SystemVoiceFacts(voice.name, voice.locale.toLanguageTag(),
                        voice.isNetworkConnectionRequired,
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in voice.features.orEmpty()),
                    revision, allowed = true) ?: return@mapNotNull null
                OfflineLocalRoute(route, candidate)
            }
        } finally { withContext(NonCancellable + Main) { tts.shutdown() } }
    }

    private suspend fun collectOfflineLocalRoutes(snapshot: ReadAloudOfflinePolicy.Snapshot,
                                                  plannedRoutes: List<SpeechRoute?>): List<OfflineLocalRoute> {
        if (!snapshot.localOnly) return emptyList()
        // The existing APK manager resolves providers again at actual synthesis.
        // Until it can carry an immutable local capability admission/receipt, it
        // cannot prove the selected offline pack remains the dispatched provider.
        // Only exact local Android system voices enter the enforced offline lane.
        val explicitEngine = ReadAloud.speechRoute.takeIf { it.engineType == SpeechRoute.ENGINE_SYSTEM }
            ?.engineValue?.let(::resolveSystemTtsEngine)
        val installed = runCatching {
            packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
                .mapNotNull { it.serviceInfo?.packageName }.distinct().sorted()
        }.getOrDefault(emptyList())
        // Discover explicit installed system engines concurrently.
        // Android exposes no authoritative binder package after TTS fallback; voice evidence is rechecked
        // on the actual instance at synthesis, never use an implicit system default in local-only mode.
        val desiredPackages = (plannedRoutes.filterNotNull().filter { it.engineType == SpeechRoute.ENGINE_SYSTEM }
            .mapNotNull { resolveSystemTtsEngine(it.engineValue) } + listOfNotNull(explicitEngine))
            .filter { it in installed }.distinct()
        val packages = desiredPackages + installed.filterNot { it in desiredPackages }.take(4)
        val blocked = runCatching { blockedSystemVoices() }.getOrNull()
        val discovered = if (blocked == null) emptyList() else coroutineScope {
            val discoverySlots = Semaphore(4)
            packages.map { engine -> async { discoverySlots.withPermit { offlineSystemRoutes(engine, blocked) } } }.awaitAll().flatten()
        }
        // A voice name shared by distinct returned engines may be Android's fallback.
        val system = discovered.groupBy { it.candidate.identity.voiceId to it.candidate.localeTag }
            .values.flatMap { group -> if (group.map { it.route.engineValue }.distinct().size == 1) group else emptyList() }
        if (!isCurrentOfflinePolicy(snapshot)) throw OfflineReadAloudPolicyChangedException()
        return system
    }

    private fun desiredIdentity(route: SpeechRoute?): ReadAloudOfflinePolicy.RouteIdentity? {
        val value = route ?: return null
        val engine = if (value.engineType == SpeechRoute.ENGINE_SYSTEM)
            resolveSystemTtsEngine(value.engineValue) ?: return null else value.engineValue
        return ReadAloudOfflinePolicy.RouteIdentity(value.engineType, engine, value.toneID)
    }

    private fun chapterLocale(texts: Sequence<String>): String? =
        if (texts.any { text -> text.any { it in '\u3400'..'\u9fff' } }) "zh-CN" else null

    private fun offlineRoleKey(item: ReadAloudSpeechPlanItem?): String =
        item?.takeIf { !it.narrator && it.characterId > 0L }?.let { "role:${it.characterId}" } ?: "narrator"

    private fun chooseOfflineLocalRoute(snapshot: ReadAloudOfflinePolicy.Snapshot, planned: SpeechRoute?,
                                        speechItem: ReadAloudSpeechPlanItem?, locale: String?,
                                        candidates: List<OfflineLocalRoute>): OfflineLocalRoute {
        val desired = ReadAloudOfflinePolicy.Desired(desiredIdentity(planned),
            roleKey = "${ReadBook.book?.characterBookKey().orEmpty()}|" +
                offlineRoleKey(speechItem),
            localeTag = locale)
        val choice = ReadAloudOfflinePolicy.resolve(snapshot, desired, candidates.map { it.candidate })
            as? ReadAloudOfflinePolicy.Selection.UseLocal ?: throw NoLocalVoiceException()
        return candidates.first { it.candidate == choice.candidate }
    }

    private fun requireRequestPolicy(request: SpeakAudioRequest, effectiveRoute: SpeechRoute? = request.route) {
        withCurrentOfflinePolicy(request.offlinePolicy) { Unit }
        if (!request.offlinePolicy.localOnly) return
        val local = request.localCandidate ?: throw NoLocalVoiceException()
        val permit = request.localPermit ?: throw NoLocalVoiceException()
        val actual = effectiveRoute ?: throw NoLocalVoiceException()
        if (desiredIdentity(actual) != local.identity) throw NoLocalVoiceException()
        val current = when (actual.engineType) {
            SpeechRoute.ENGINE_PLUGIN -> null // no generation-bound APK admission in this candidate
            SpeechRoute.ENGINE_SYSTEM -> local.takeIf { runCatching { offlineSystemRouteAllowed(actual) }.getOrDefault(false) &&
                systemPackageRevision(actual.engineValue) == local.cacheRevision }
            else -> null
        } ?: throw NoLocalVoiceException()
        val latest = currentOfflinePolicy()
        if (latest.epoch !== request.offlinePolicy.epoch) throw OfflineReadAloudPolicyChangedException()
        if (!ReadAloudOfflinePolicy.isCurrent(latest, permit, current)) throw NoLocalVoiceException()
    }

    private fun requestPolicyCurrent(request: SpeakAudioRequest): Boolean =
        runCatching { requireRequestPolicy(request); true }.getOrDefault(false)

    private fun <T : Any> publishAudio(request: SpeakAudioRequest, route: SpeechRoute?, ownerCurrent: () -> Boolean,
                                 fileFence: FilePluginPlaybackFence?, action: () -> T): T {
        requireRequestPolicy(request, route)
        return synchronized(queueEpoch) {
            withCurrentOfflinePolicy(request.offlinePolicy) {
                if (!ownerCurrent()) throw OfflineReadAloudPolicyChangedException()
                if (fileFence == null) action() else fileFence.whileCurrent { action() }
            }
        }
    }

    private suspend fun buildCurrentAudioRequests(
        httpTts: HttpTTS?,
        startCueIndex: Int = nowSpeak,
        generation: Long
    ): List<SpeakAudioRequest> {
        val snapshot = currentOfflinePolicy()
        val chapterLanguage = chapterLocale(contentList.asSequence())
        val localRoutes = collectOfflineLocalRoutes(snapshot, speechRoutes)
        val httpById = appDb.httpTTSDao.all.associateBy { it.id }
        val firstCueByRole = if (snapshot.localOnly)
            contentList.indices.groupBy { offlineRoleKey(speechItems.getOrNull(it)) }.mapValues { it.value.first() }
        else emptyMap()
        val localByRole = mutableMapOf<String, OfflineLocalRoute>()
        val result = mutableListOf<SpeakAudioRequest>()
        unavailableLocalCue = null
        for (index in startCueIndex until contentList.size) {
            val content = contentList[index]
            var text = content
            if (paragraphStartPos > 0 && index == nowSpeak) {
                text = text.substring(paragraphStartPos.coerceIn(0, text.length))
            }
            val plannedRoute = speechRouteForIndex(index)
            val choice = if (snapshot.localOnly) try {
                val roleKey = offlineRoleKey(speechItems.getOrNull(index))
                localByRole.getOrPut(roleKey) {
                    val representative = firstCueByRole[roleKey] ?: index
                    chooseOfflineLocalRoute(snapshot, speechRouteForIndex(representative),
                        speechItems.getOrNull(representative), chapterLanguage, localRoutes)
                }
            } catch (_: NoLocalVoiceException) {
                if (result.isEmpty() && startCueIndex == nowSpeak) throw NoLocalVoiceException()
                unavailableLocalCue = generation to index
                break
            } else null
            val (playableRoute, isFallback) = if (choice == null) resolveInitialPlayableRoute(plannedRoute, httpById)
                else choice.route to (desiredIdentity(plannedRoute) != choice.candidate.identity)
            val routeHttpTts = httpTtsForRoute(httpTts, playableRoute)
            result += buildAudioRequest(
                index = index,
                text = text,
                chapter = textChapter,
                plannedRoute = plannedRoute,
                route = playableRoute,
                isFallback = isFallback,
                speechItem = speechItems.getOrNull(index),
                httpTts = routeHttpTts,
                offlinePolicy = snapshot, localChoice = choice
            )
        }
        return result
    }

    private suspend fun buildNextChapterAudioRequests(httpTts: HttpTTS?): List<SpeakAudioRequest> {
        val snapshot = currentOfflinePolicy()
        val nextPlan = buildNextChapterSpeechPlan(snapshot) ?: return emptyList()
        val httpById = appDb.httpTTSDao.all.associateBy { it.id }
        val defaultRoute = ReadAloud.speechRoute.takeIf { it.isConfigured }
        val multiRoleEnabled = if (snapshot.localOnly) nextPlan.plan.items.any { !it.narrator }
            else AppConfig.aiReadAloudRoleEnabled
        val chapterLanguage = chapterLocale(nextPlan.plan.cues.asSequence().map { it.text })
        val localRoutes = collectOfflineLocalRoutes(snapshot, nextPlan.plan.routes)
        fun plannedAt(index: Int): SpeechRoute? {
            val item = nextPlan.plan.items.getOrNull(index)
            return preferredChapterAudioRoute(defaultRoute, multiRoleEnabled, item?.roleType,
                nextPlan.plan.routes.getOrNull(index), provisional = nextPlan.candidate != null
            ) { freshSpeechRouteForItem(item) }
        }
        val firstCueByRole = if (snapshot.localOnly)
            nextPlan.plan.cues.indices.groupBy { offlineRoleKey(nextPlan.plan.items.getOrNull(it)) }.mapValues { it.value.first() }
        else emptyMap()
        val localByRole = mutableMapOf<String, OfflineLocalRoute>()
        return nextPlan.plan.cues.mapIndexed { index, cue ->
            val speechItem = nextPlan.plan.items.getOrNull(index)
            val plannedRoute = plannedAt(index)
            val choice = if (snapshot.localOnly) {
                val roleKey = offlineRoleKey(speechItem)
                localByRole.getOrPut(roleKey) {
                    val representative = firstCueByRole[roleKey] ?: index
                    chooseOfflineLocalRoute(snapshot, plannedAt(representative),
                        nextPlan.plan.items.getOrNull(representative), chapterLanguage, localRoutes)
                }
            } else null
            val (playableRoute, isFallback) = if (choice == null) resolveInitialPlayableRoute(plannedRoute, httpById)
                else choice.route to (desiredIdentity(plannedRoute) != choice.candidate.identity)
            buildAudioRequest(
                index = index,
                text = cue.text,
                chapter = nextPlan.chapter,
                plannedRoute = plannedRoute,
                route = playableRoute,
                isFallback = isFallback,
                speechItem = speechItem,
                httpTts = httpTtsForRoute(httpTts, playableRoute),
                offlinePolicy = snapshot, localChoice = choice
            ).copy(nextCandidate = nextPlan.candidate)
        }
    }

    private fun resolveInitialPlayableRoute(
        plannedRoute: SpeechRoute?,
        httpById: Map<Long, HttpTTS>
    ): Pair<SpeechRoute?, Boolean> {
        if (plannedRoute == null || !plannedRoute.isConfigured) {
            val sysDefault = defaultSystemRoute()
            return if (SpeechRouteAvailability.isPlayable(sysDefault, httpById)) {
                sysDefault to false
            } else {
                null to true
            }
        }
        val eval = SpeechRouteAvailability.evaluate(plannedRoute, httpById)
        if (eval.playable) {
            return plannedRoute to false
        }
        // User-disabled or archived routes must NEVER be marked invalid or read from stale cache.
        val fallback = fallbackRoutesFor(plannedRoute, httpById).firstOrNull()
        return fallback to true
    }

    private fun buildAudioRequest(
        index: Int,
        text: String,
        chapter: TextChapter?,
        plannedRoute: SpeechRoute?,
        route: SpeechRoute?,
        isFallback: Boolean,
        speechItem: ReadAloudSpeechPlanItem?,
        httpTts: HttpTTS?,
        offlinePolicy: ReadAloudOfflinePolicy.Snapshot,
        localChoice: OfflineLocalRoute? = null
    ): SpeakAudioRequest {
        val speakText = text.replace(AppPattern.notReadAloudRegex, "")
        if (speakText.isEmpty()) {
            AppLog.put("阅读段落内容为空，使用无声音频代替。\n朗读文本：$text")
        }
        val fence = FilePluginPlaybackFence.capture(route)
        val plan = ratePlanFor(route, httpTts)
        return SpeakAudioRequest(
            index = index,
            text = text,
            speakText = speakText,
            fileName = md5SpeakFileName(text, chapter, route, httpTts, plan, fence, localChoice?.candidate?.cacheRevision),
            chapter = chapter,
            plannedRoute = plannedRoute,
            route = route,
            isFallback = isFallback,
            speechItem = speechItem,
            httpTts = httpTts,
            ratePlan = plan,
            fileFence = fence,
            offlinePolicy = offlinePolicy,
            localCandidate = localChoice?.candidate,
            localPermit = localChoice?.let { ReadAloudOfflinePolicy.admit(offlinePolicy, it.candidate) ?: throw NoLocalVoiceException() }
        )
    }

    private fun ratePlanFor(route: SpeechRoute?, source: HttpTTS?, basis: CueRatePlan? = null): CueRatePlan =
        CueRatePlanner.resolve(route, source, basis?.globalRate ?: ((speechRatePercent + 5)/10).coerceIn(5,50),
            basis?.followingSystem ?: AppConfig.ttsFlowSys, globalRatePercent = basis?.globalRatePercent ?: speechRatePercent)

    private suspend fun prepareAudioRequestsWithResults(
        requests: List<SpeakAudioRequest>,
        pauseOnFailure: Boolean,
        generation: Long? = null,
        prefetchAllowed: ((SpeakAudioRequest) -> Boolean)? = null
    ): Map<Int, SynthesisResult>? = coroutineScope {
        if (requests.isEmpty()) return@coroutineScope emptyMap()
        val resultByFile = ConcurrentHashMap<String, SynthesisResult>()
        val distinctRequests = requests.distinctBy { it.fileName }
        val engineSemaphores = distinctRequests
            .groupBy { it.engineLimitKey() }
            .mapValues { (_, items) ->
                Semaphore(items.maxOf { it.synthesisThreadCount() }.coerceIn(1, 8))
            }
        val globalSemaphore = Semaphore(if (prefetchAllowed != null) 1 else maxSynthesisThreadCount(distinctRequests))
        val allOk = distinctRequests.map { request ->
            async {
                globalSemaphore.withPermit {
                    engineSemaphores.getValue(request.engineLimitKey()).withPermit nextRequest@{
                        if (prefetchAllowed?.invoke(request) == false) return@nextRequest false
                        val res = prepareAudioRequestWithResult(request, pauseOnFailure, generation,
                            prefetch = prefetchAllowed != null,
                            ownerCurrent = { prefetchAllowed?.invoke(request) != false })
                        if (prefetchAllowed?.invoke(request) == false) return@nextRequest false
                        if (res != null) {
                            resultByFile[request.fileName] = res
                            true
                        } else {
                            false
                        }
                    }
                }
            }
        }.awaitAll().all { it }
        if (!allOk) return@coroutineScope null
        requests.associate { req ->
            val result = resultByFile[req.fileName]
            if (prefetchAllowed != null && result == null) return@coroutineScope null
            req.index to (result ?: SynthesisResult(
                success = true,
                actualRoute = req.route,
                actualFileName = req.fileName,
                isFallback = req.isFallback,
                fileFence = req.fileFence
            ))
        }
    }

    private suspend fun prepareAudioRequestWithResult(
        request: SpeakAudioRequest,
        pauseOnFailure: Boolean,
        generation: Long?,
        prefetch: Boolean = false,
        ownerCurrent: () -> Boolean = { true }
    ): SynthesisResult? {
        val effects = ReadAloudSynthesisEffects(prefetch)
        fun current(): Boolean = ownerCurrent() && isCurrentOfflinePolicy(request.offlinePolicy) && (generation == null || queueEpoch.isCurrent(generation))
        if (!current()) return null
        if (!requestPolicyCurrent(request)) {
            if (pauseOnFailure) withContext(Main) { if (current()) pauseNoLocalVoice() }
            return null
        }
        if (request.fileFence?.isCurrent() == false) {
            if (pauseOnFailure) withContext(Main) { if (current()) pauseRetiredFileRoute() }
            return null
        }
        if (request.speakText.isEmpty()) {
            createSilentSound(request.fileName, request.fileFence, ::current, request)
            return SynthesisResult(
                success = true,
                actualRoute = request.route,
                actualFileName = request.fileName,
                isFallback = request.isFallback,
                fileFence = request.fileFence
            )
        }
        if (hasCurrentCachedRequest(request)) {
            if (effects.learnLoudness && !request.offlinePolicy.localOnly) learnSpeakerLoudness(request)
            return SynthesisResult(
                success = true,
                actualRoute = request.route,
                actualFileName = request.fileName,
                isFallback = request.isFallback,
                fileFence = request.fileFence
            )
        }
        return runCatching {
            val result = synthesizeRequestWithFallback(request, prefetch, ::current)
            if (!current() || result.fileFence?.isCurrent() == false) return null
            if (!result.success) {
                // A speculative failure is never a cache hit or successful silent audio.
                if (!effects.permitErrorSilence) return null
                result.error?.let { throw it }
                // An imported engine miss must not become a successful silent cache entry.
                if (request.fileFence != null || request.offlinePolicy.localOnly) throw NoLocalVoiceException()
                createSilentSound(request.fileName, ownerCurrent = ::current, request = request)
                SynthesisResult(
                    success = true,
                    actualRoute = request.route,
                    actualFileName = request.fileName,
                    isFallback = request.isFallback
                )
            } else {
                if (effects.learnLoudness && !request.offlinePolicy.localOnly) learnSpeakerLoudness(request)
                result
            }
        }.getOrElse { throwable ->
            if (throwable is CancellationException && throwable !is StaleFilePluginSynthesisException) throw throwable
            currentCoroutineContext().ensureActive()
            if (pauseOnFailure) withContext(Main) {
                if (generation == null || queueEpoch.isCurrent(generation)) {
                    when {
                        throwable is StaleFilePluginSynthesisException -> pauseRetiredFileRoute()
                        request.offlinePolicy.localOnly -> pauseNoLocalVoice()
                        throwable is HttpTtsGuardUnsupportedException -> pauseUnsupportedAutoSource(throwable)
                        else -> pauseReadAloud()
                    }
                }
            }
            null
        }
    }

    private fun learnSpeakerLoudness(request: SpeakAudioRequest) {
        // Existing loudness storage has no generation in its key. Do not learn a retired imported voice as its replacement.
        if (request.speakText.isBlank() || request.fileFence != null) return
        if (!ReadAloudSpeakerLoudnessManager.needsAnalysis(request.speechItem, request.route)) return
        lifecycleScope.launch(IO) {
            ReadAloudSpeakerLoudnessManager.analyzeAndRecord(
                file = getSpeakFileAsMd5(request.fileName),
                item = request.speechItem,
                route = request.route
            )
        }
    }

    private suspend fun synthesizeRequestWithFallback(
        request: SpeakAudioRequest, prefetch: Boolean = false, ownerCurrent: () -> Boolean = { true }
    ): SynthesisResult {
        requireRequestPolicy(request)
        request.fileFence?.requireCurrent()
        if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
        val primaryAvailability = SpeechRouteAvailability.evaluate(request.route)
        val primary = if (primaryAvailability.playable && request.route != null) {
            synthesizeToSpeakFile(
                fileName = request.fileName,
                speakText = request.speakText,
                route = request.route,
                httpTts = request.httpTts,
                plan = request.ratePlan,
                fileFence = request.fileFence,
                ownerCurrent = ownerCurrent,
                request = request
            )
        } else {
            SynthesisResult(false, NoStackTraceException(primaryAvailability.detail.ifBlank { "引擎不可用" }))
        }
        requireRequestPolicy(request)
        request.fileFence?.requireCurrent()
        if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
        if (primary.success) {
            return primary.copy(
                actualRoute = request.route,
                actualFileName = request.fileName,
                isFallback = request.isFallback,
                actualRatePlan = request.ratePlan,
                fileFence = request.fileFence
            )
        }
        if (request.offlinePolicy.localOnly || primary.error is HttpTtsGuardUnsupportedException) return primary
        if (primaryAvailability.playable &&
            (!AppConfig.aiReadAloudRoleEnabled ||
                request.httpTts?.let {
                    io.legado.app.help.readaloud.speech.NextEdgeVoiceCatalog.isExplicitVoice(it, request.route?.toneID)
                } == true)
        ) {
            return primary
        }
        val fallbackRoutes = fallbackRoutesFor(request.route)
        var lastError = primary.error
        fallbackRoutes.forEach { fallbackRoute ->
            currentCoroutineContext().ensureActive()
            val fallbackHttpTts = httpTtsForRoute(ReadAloud.httpTTS, fallbackRoute)
            // Keep fallback audio strictly under its own cache key (never poison primary route cache).
            val fallbackPlan = ratePlanFor(fallbackRoute, fallbackHttpTts, request.ratePlan)
            val fallbackFence = FilePluginPlaybackFence.capture(fallbackRoute)
            val fallbackFileName = md5SpeakFileName(request.text, request.chapter, fallbackRoute, fallbackHttpTts, fallbackPlan, fallbackFence)
            if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
            fallbackFence?.requireCurrent()
            val cached = publishAudio(request, fallbackRoute, ownerCurrent, fallbackFence) { hasSpeakFile(fallbackFileName) }
            val result = if (cached) {
                SynthesisResult(true)
            } else {
                synthesizeToSpeakFile(
                    fileName = fallbackFileName,
                    speakText = request.speakText,
                    route = fallbackRoute,
                    httpTts = fallbackHttpTts,
                    plan = fallbackPlan,
                    fileFence = fallbackFence,
                    ownerCurrent = ownerCurrent,
                    request = request
                )
            }
            requireRequestPolicy(request, fallbackRoute)
            request.fileFence?.requireCurrent()
            fallbackFence?.requireCurrent()
            if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
            if (result.success) {
                if (request.fileFence == null && ReadAloudSynthesisEffects(prefetch).markInvalidRoute && primaryAvailability.playable && !primaryAvailability.isUserSuppressed) {
                    withCurrentOfflinePolicy(request.offlinePolicy) { SpeechVoiceGroupRepository.markInvalidRoute(request.route, reason = "合成失败") }
                }
                AppLog.putDebug("TTS 路由失败，已临时改用：${fallbackRoute.speakerName.ifBlank { fallbackRoute.engineType }}")
                return result.copy(
                    actualRoute = fallbackRoute,
                    actualFileName = fallbackFileName,
                    isFallback = true,
                    actualRatePlan = fallbackPlan,
                    fileFence = fallbackFence
                )
            }
            lastError = result.error ?: lastError
        }
        return SynthesisResult(false, lastError)
    }

    private suspend fun synthesizeToSpeakFile(
        fileName: String,
        speakText: String,
        route: SpeechRoute?,
        httpTts: HttpTTS?,
        plan: CueRatePlan,
        fileFence: FilePluginPlaybackFence? = null,
        ownerCurrent: () -> Boolean = { true },
        request: SpeakAudioRequest
    ): SynthesisResult {
        return runCatching {
            requireRequestPolicy(request, route)
            if (fileFence != null) {
                check(route == fileFence.route)
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName), whileCurrent = { action ->
                    publishAudio(request, route, ownerCurrent, fileFence, action)
                }) { temp ->
                    requireRequestPolicy(request, route)
                    if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
                    val bytes = fileFence.synthesizeBytes(speakText, plan.speechRate,
                        TtsPluginManager.SCOPE_READ_ALOUD, plan.pluginRate)
                    if (bytes.isEmpty()) false else { temp.writeBytes(bytes); true }
                }
            } else if (route?.engineType == SpeechRoute.ENGINE_PLUGIN) {
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName),
                    whileCurrent = { action -> publishAudio(request, route, ownerCurrent, null, action) }) { temp ->
                    requireRequestPolicy(request, route)
                    TtsPluginManager.synthesizeToFileSuspend(
                        temp, route, speakText, plan.speechRate,
                        scope = TtsPluginManager.SCOPE_READ_ALOUD,
                        resolvedSpeed = plan.pluginRate
                    )
                }
            } else if (route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null) {
                synthesizeSystemSpeakFile(fileName, speakText, route ?: defaultSystemRoute(), plan, request, ownerCurrent)
            } else {
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName),
                    whileCurrent = { action -> publishAudio(request, route, ownerCurrent, null, action) }) { temp ->
                    val input = getSpeakStream(httpTts, speakText, route, plan, request.offlinePolicy)
                        ?: return@writeFenced false
                    input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
                    true
                }
            }
        }.fold(
            onSuccess = { SynthesisResult(it) },
            onFailure = { throwable ->
                if (throwable is CancellationException) throw throwable
                SynthesisResult(false, throwable)
            }
        )
    }

    private fun maxSynthesisThreadCount(requests: List<SpeakAudioRequest>): Int {
        return requests.maxOfOrNull { it.synthesisThreadCount() }?.coerceIn(1, 8) ?: 1
    }

    private fun SpeakAudioRequest.synthesisThreadCount(): Int {
        if (route?.engineType == SpeechRoute.ENGINE_PLUGIN) {
            return TtsPluginManager.maxConcurrency(route.engineValue)
        }
        if (route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null) return 1
        return httpTts.synthesisThreadCount.coerceIn(1, 8)
    }

    private fun SpeakAudioRequest.engineLimitKey(): String {
        return when {
            route?.engineType == SpeechRoute.ENGINE_PLUGIN -> "plugin:${route.engineValue}"
            route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null ->
                "system:${route?.engineValue.orEmpty()}"
            else -> "http:${httpTts.id}"
        }
    }

    private fun buildNextChapterSpeechPlan(snapshot: ReadAloudOfflinePolicy.Snapshot): NextChapterSpeechPlan? {
        val chapter = ReadBook.nextTextChapter?.takeIf { it.isCompleted } ?: return null
        val baseCues = chapter.buildReadAloudCues(readAloudByPage)
        if (!hasRealReadAloudContent(baseCues.map { it.text })) return null
        val roleCacheKey = if (snapshot.localOnly) {
            if (offlineRolesRequested) exactLocalRoleCacheKey(chapter, baseCues.map { it.text }) else null
        } else if (AppConfig.aiReadAloudRoleEnabled) {
            val cache = AiReadAloudRoleService.cacheForPlayback(ReadBook.book, chapter, baseCues.map { it.text })
            if (cache == null) {
                val candidate = nextRoleCandidateForPrefetch(chapter) ?: return null
                if (candidate.paragraphs != baseCues.map { it.text.trimEnd() }.filter { it.isNotBlank() }) return null
                return NextChapterSpeechPlan(chapter,
                    ReadAloudSpeechPlanner.buildProvisional(chapter, baseCues, candidate), candidate)
            }
            cache.cacheKey
        } else null
        val plan = ReadAloudSpeechPlanner.build(
            bookUrl = ReadBook.book?.characterBookKey(),
            chapter = chapter,
            baseCues = baseCues,
            multiRoleEnabled = if (snapshot.localOnly) roleCacheKey != null else AppConfig.aiReadAloudRoleEnabled,
            roleCacheKey = roleCacheKey
        )
        return NextChapterSpeechPlan(chapter, plan)
    }

    private fun createDataSourceFactory(
        request: SpeakAudioRequest,
        tag: MediaCueTag?
    ): DataSource.Factory {
        val route = request.route
        val speakText = request.speakText
        val httpTts = request.httpTts
        val fileName = request.fileName
        val upstreamFactory = DataSource.Factory {
            InputStreamDataSource {
                requireRequestPolicy(request)
                request.fileFence?.requireCurrent()
                val stream: InputStream? = if (speakText.isEmpty()) {
                    resources.openRawResource(R.raw.silent_sound)
                } else if (hasCurrentCachedRequest(request)) {
                    (request.fileFence?.whileCurrent { getSpeakFileAsMd5(fileName).inputStream() }
                        ?: getSpeakFileAsMd5(fileName).inputStream()).also {
                        recordActualStreamRoute(request.index, tag, request.route, request.isFallback, request.ratePlan, request.fileFence)
                    }
                } else if (route?.engineType == SpeechRoute.ENGINE_PLUGIN) {
                    kotlin.runCatching {
                        runBlocking(lifecycleScope.coroutineContext[Job]!!) {
                            getPluginStreamWithFallback(request, route, speakText, fileName, tag)
                        }
                    }.onFailure {
                        when (it) {
                            is InterruptedException,
                            is CancellationException -> Unit

                            else -> pauseFailedStream(tag)
                        }
                    }.getOrThrow()
                } else if ((route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null) && fileName.isNotBlank()) {
                    val file = getSpeakFileAsMd5(fileName)
                    if (!hasSpeakFile(fileName)) {
                        runBlocking(lifecycleScope.coroutineContext[Job]!!) {
                            synthesizeSystemSpeakFile(fileName, speakText, route ?: defaultSystemRoute(), request.ratePlan, request)
                        }
                    }
                    file.takeIf { it.exists() && it.length() > 0L }?.inputStream()?.also {
                        recordActualStreamRoute(request.index, tag, request.route, request.isFallback, request.ratePlan, request.fileFence)
                    } ?: if (request.offlinePolicy.localOnly) throw NoLocalVoiceException() else resources.openRawResource(R.raw.silent_sound)
                } else {
                    kotlin.runCatching {
                        runBlocking(lifecycleScope.coroutineContext[Job]!!) {
                            requireOnlineReadAloud(request.offlinePolicy)
                            val sourceHttpTts = httpTts ?: return@runBlocking resources.openRawResource(R.raw.silent_sound)
                            getSpeakStreamWithFallback(request, sourceHttpTts, speakText, route, fileName, tag)
                        }
                    }.onFailure {
                        when (it) {
                            is InterruptedException,
                            is CancellationException -> Unit

                            else -> pauseFailedStream(tag)
                        }
                    }.getOrThrow()
                }
                try { requireRequestPolicy(request) } catch (cancelled: Throwable) { runCatching { stream?.close() }; throw cancelled }
                stream ?: if (request.offlinePolicy.localOnly) throw NoLocalVoiceException() else resources.openRawResource(R.raw.silent_sound)
            }
        }
        // The input stream may switch to a fallback mid-load; never write under a planned key.
        // Next-chapter prefetch now uses resolved file synthesis keys instead.
        // Imported versioned routes may not read any legacy Media3 cache spans either.
        if (request.fileFence != null || request.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL) return upstreamFactory
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(null)
    }

    private fun pauseFailedStream(tag: MediaCueTag?) {
        if (tag == null) return
        lifecycleScope.launch(Main) {
            if (mediaCueTag(exoPlayer.currentMediaItem) === tag) pauseReadAloud()
        }
    }

    private fun recordActualStreamRoute(cueIndex: Int, tag: MediaCueTag?, actualRoute: SpeechRoute?,
                                        isFallback: Boolean, plan: CueRatePlan,
                                        fence: FilePluginPlaybackFence? = null) {
        // A prefetch has no media tag, and a stale/next cue may not alter current playback.
        tag ?: return
        tag.bindFileFence(fence)
        tag.attribution.record(actualRoute, isFallback, plan)
        lifecycleScope.launch(Main) {
            if (mediaCueTag(exoPlayer.currentMediaItem) === tag && nowSpeak == cueIndex) {
                applyCuePlaybackAudioParams(cueIndex)
                postExoPlaybackPhase()
            }
        }
    }

    private suspend fun getSpeakStreamWithFallback(
        request: SpeakAudioRequest,
        httpTts: HttpTTS,
        speakText: String,
        route: SpeechRoute?,
        fileName: String?,
        tag: MediaCueTag?
    ): InputStream? {
        requireOnlineReadAloud(request.offlinePolicy)
        val primaryAvailability = SpeechRouteAvailability.evaluate(route)
        val primary = if (primaryAvailability.playable) {
            runCatching { getSpeakStream(httpTts, speakText, route, request.ratePlan, request.offlinePolicy) }
        } else {
            Result.failure(NoStackTraceException(primaryAvailability.detail))
        }
        (primary.exceptionOrNull() as? CancellationException)?.let { throw it }
        (primary.exceptionOrNull() as? HttpTtsGuardUnsupportedException)?.let { throw it }
        primary.getOrNull()?.let {
            try { request.fileFence?.requireCurrent() } catch (stale: StaleFilePluginSynthesisException) {
                runCatching { it.close() }; throw stale
            }
            recordActualStreamRoute(request.index, tag, request.route, request.isFallback, request.ratePlan, request.fileFence)
            return it
        }
        if (primaryAvailability.playable &&
            (!AppConfig.aiReadAloudRoleEnabled ||
                io.legado.app.help.readaloud.speech.NextEdgeVoiceCatalog.isExplicitVoice(httpTts, route?.toneID))
        ) {
            primary.exceptionOrNull()?.let { throw it }
            return null
        }
        var lastError = primary.exceptionOrNull()
        fallbackRoutesFor(route).forEach { fallbackRoute ->
            currentCoroutineContext().ensureActive()
            val fallbackHttpTts = httpTtsForRoute(ReadAloud.httpTTS, fallbackRoute)
            val fallbackPlan = ratePlanFor(fallbackRoute, fallbackHttpTts, request.ratePlan)
            request.fileFence?.requireCurrent()
            val fallbackFence = FilePluginPlaybackFence.capture(fallbackRoute)
            val result = runCatching {
                if (fallbackRoute.engineType == SpeechRoute.ENGINE_PLUGIN) {
                    pluginStream(fallbackRoute, fallbackFence, speakText, fallbackPlan, request)

                } else if (fallbackRoute.engineType == SpeechRoute.ENGINE_SYSTEM) {
                    val fbFileName = md5SpeakFileName(request.text, request.chapter, fallbackRoute, null, fallbackPlan)
                    if (synthesizeSystemSpeakFile(fbFileName, speakText, fallbackRoute, fallbackPlan, request)) {
                        getSpeakFileAsMd5(fbFileName).inputStream()
                    } else {
                        null
                    }
                } else {
                    val src = fallbackHttpTts ?: return@runCatching null
                    getSpeakStream(src, speakText, fallbackRoute, fallbackPlan, request.offlinePolicy)
                }
            }
            (result.exceptionOrNull() as? CancellationException)?.let { throw it }
            result.getOrNull()?.let { stream ->
                try {
                    request.fileFence?.requireCurrent()
                    fallbackFence?.requireCurrent()
                } catch (stale: StaleFilePluginSynthesisException) {
                    runCatching { stream.close() }
                    throw stale
                }
                if (request.fileFence == null && primaryAvailability.playable && !primaryAvailability.isUserSuppressed) {
                    withCurrentOfflinePolicy(request.offlinePolicy) { SpeechVoiceGroupRepository.markInvalidRoute(route, reason = "合成失败") }
                }
                recordActualStreamRoute(request.index, tag, fallbackRoute, isFallback = true, plan = fallbackPlan, fence = fallbackFence)
                AppLog.putDebug("TTS 路由失败，已临时改用：${fallbackRoute.speakerName.ifBlank { fallbackRoute.engineType }}")
                return stream
            }
            lastError = result.exceptionOrNull() ?: lastError
        }
        lastError?.let { throw it }
        return null
    }

    private fun roleReceiptForRequest(request: SpeakAudioRequest): ReadAloudRoleCueReceipt? {
        val item = request.speechItem ?: return null
        val chapter = request.chapter ?: return null
        // A request that was built from a different plan/chapter is not UI evidence.
        return currentRoleCueReceiptForDisplay(request.index, item, chapter)
    }

    private fun mediaItemForRequest(
        request: SpeakAudioRequest,
        uri: Uri,
        actualRoute: SpeechRoute? = request.route,
        isFallback: Boolean = request.isFallback,
        explicitTag: MediaCueTag? = null,
        ratePlan: CueRatePlan = request.ratePlan
    ): MediaItem {
        val tag = explicitTag ?: MediaCueTag(
            cueIndex = request.index,
            plannedRoute = request.plannedRoute,
            actualRoute = actualRoute,
            isFallback = isFallback,
            ratePlan = ratePlan,
            offlinePolicy = request.offlinePolicy
        ).also { it.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request)) }
        return MediaItem.Builder()
            .setUri(uri)
            .setTag(tag)
            .build()
    }

    private fun createMediaSource(
        factory: DataSource.Factory,
        request: SpeakAudioRequest,
        tag: MediaCueTag,
        uri: Uri = request.fileName.toUri()
    ): MediaSource {
        return DefaultMediaSourceFactory(this)
            .setDataSourceFactory(factory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .createMediaSource(mediaItemForRequest(request, uri, explicitTag = tag))
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String,
        route: SpeechRoute?,
        plan: CueRatePlan,
        policy: ReadAloudOfflinePolicy.Snapshot
    ): InputStream? {
        val suppressRouteError = suppressRouteTtsError(route)
        var downloadErrorNo = 0
        while (true) {
            try {
                requireOnlineReadAloud(policy)
                val response = HttpTtsSingleRequestExecutor.executeSingle(
                    httpTts = httpTts,
                    speakText = speakText,
                    speakSpeed = plan.speechRate,
                    route = route,
                    options = HttpTtsRequestOptions(
                        readTimeoutMs = 300 * 1000L,
                        allowWebSocket = true,
                        dnsScope = DnsScope.MEDIA
                    ),
                    readAloudRequestGuard = if (policy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) null
                    else { { requireOnlineReadAloud(policy) } }
                )
                try {
                    currentCoroutineContext().ensureActive()
                    requireOnlineReadAloud(policy)
                    return response.body.byteStream()
                } catch (t: Throwable) { response.close(); throw t }
            } catch (e: Exception) {
                when (e) {
                    is CancellationException, is HttpTtsGuardUnsupportedException -> throw e
                    is ScriptException, is WrappedException -> {
                        if (suppressRouteError) {
                            AppLog.putDebug("多角色 TTS 脚本失败，准备尝试备用发言人：${route?.speakerName.orEmpty()}", e)
                        } else {
                            AppLog.put("js错误\n${e.localizedMessage}", e, true)
                        }
                        e.printOnDebug()
                        throw e
                    }

                    is SocketTimeoutException, is ConnectException -> {
                        downloadErrorNo++
                        if (downloadErrorNo > 5) {
                            val msg = "tts超时或连接错误超过5次\n${e.localizedMessage}"
                            if (suppressRouteError) {
                                AppLog.putDebug("多角色 TTS 超时，准备尝试备用发言人：${route?.speakerName.orEmpty()}", e)
                            } else {
                                AppLog.put(msg, e, true)
                            }
                            throw e
                        }
                    }

                    else -> {
                        downloadErrorNo++
                        val msg = "tts下载错误\n${e.localizedMessage}"
                        if (suppressRouteError) {
                            AppLog.putDebug("多角色 $msg", e)
                        } else {
                            AppLog.put(msg, e)
                        }
                        e.printOnDebug()
                        if (downloadErrorNo > 5) {
                            val msg1 = "TTS服务器连续5次错误，已暂停阅读。"
                            if (suppressRouteError) {
                                AppLog.putDebug("多角色 TTS 连续失败，准备尝试备用发言人：${route?.speakerName.orEmpty()}", e)
                            } else {
                                AppLog.put(msg1, e, true)
                            }
                            throw e
                        } else {
                            if (!suppressRouteError) {
                                AppLog.put("TTS下载音频出错，使用无声音频代替。\n朗读文本：$speakText")
                            }
                            delay((downloadErrorNo * 800L).coerceAtMost(4000L))
                            continue
                        }
                    }
                }
            }
        }
        return null
    }

    private fun speechRouteForIndex(index: Int): SpeechRoute? {
        val defaultRoute = ReadAloud.speechRoute.takeIf { it.isConfigured }
        if (!AppConfig.aiReadAloudRoleEnabled && !currentOfflinePolicy().localOnly) return defaultRoute
        if (isOfflineNarratorPlan) return defaultRoute
        val speechItem = speechItems.getOrNull(index)
        if (speechItem?.roleType == "character" || speechItem?.roleType == "thought" ||
            index in speechRoutes.indices) {
            return preferredChapterAudioRoute(
                defaultRoute, true, speechItem?.roleType,
                speechRoutes.getOrNull(index)
            ) { freshSpeechRouteForItem(speechItem) }
        }
        val book = ReadBook.book ?: return null
        val chapter = textChapter ?: return null
        return AiReadAloudRoleService.routeForCue(
            bookUrl = book.characterBookKey(),
            chapterIndex = chapter.chapter.index,
            cueIndex = index,
            cueText = contentList.getOrNull(index)
        ) ?: defaultRoute
    }

    private fun freshSpeechRouteForItem(item: ReadAloudSpeechPlanItem?): SpeechRoute? {
        val speechItem = item ?: return null
        if (speechItem.roleType != "character" && speechItem.roleType != "thought") return null
        val bookKey = ReadBook.book?.characterBookKey() ?: return null
        val route = AiReadAloudRoleService.routeForSegment(
            bookUrl = bookKey,
            segment = AiReadAloudRoleService.Segment(
                paragraphIndex = speechItem.sourceCueIndex,
                start = speechItem.sourceStart,
                end = speechItem.sourceEnd.coerceAtLeast(speechItem.sourceStart + 1),
                roleType = speechItem.roleType,
                characterName = speechItem.characterName,
                characterId = speechItem.characterId,
                emotionName = speechItem.emotionName,
                emotionTag = speechItem.route?.emotionTag.orEmpty(),
                confidence = 1.0
            )
        )
        return route ?: speechItem.route?.takeIf { it.isConfigured && speechItem.characterId <= 0L }
    }

    private suspend fun pluginStream(
        route: SpeechRoute,
        fence: FilePluginPlaybackFence?,
        text: String,
        plan: CueRatePlan,
        request: SpeakAudioRequest
    ): InputStream {
        requireRequestPolicy(request,route)
        return fence?.synthesizeStream(text, plan.speechRate,
        TtsPluginManager.SCOPE_READ_ALOUD, plan.pluginRate)
        ?: TtsPluginManager.synthesizeToStreamSuspend(route, text, plan.speechRate,
            scope = TtsPluginManager.SCOPE_READ_ALOUD, resolvedSpeed = plan.pluginRate)
    }

    private suspend fun getPluginStreamWithFallback(
        request: SpeakAudioRequest,
        route: SpeechRoute,
        speakText: String,
        fileName: String?,
        tag: MediaCueTag?
    ): InputStream? {
        val primaryAvailability = SpeechRouteAvailability.evaluate(route)
        val primary = if (primaryAvailability.playable) {
            runCatching {
                pluginStream(route, request.fileFence, speakText, request.ratePlan, request)
            }
        } else {
            Result.failure(NoStackTraceException(primaryAvailability.detail))
        }
        (primary.exceptionOrNull() as? CancellationException)?.let { throw it }
        primary.getOrNull()?.let {
            try { request.fileFence?.requireCurrent() } catch (stale: StaleFilePluginSynthesisException) {
                runCatching { it.close() }; throw stale
            }
            recordActualStreamRoute(request.index, tag, request.route, request.isFallback, request.ratePlan, request.fileFence)
            return it
        }
        if (request.offlinePolicy.localOnly) {
            primary.exceptionOrNull()?.let { throw it }
            throw NoLocalVoiceException()
        }
        if (primaryAvailability.playable && !AppConfig.aiReadAloudRoleEnabled) {
            primary.exceptionOrNull()?.let { throw it }
            return null
        }
        var lastError = primary.exceptionOrNull()
        fallbackRoutesFor(route).forEach { fallbackRoute ->
            currentCoroutineContext().ensureActive()
            val fallbackHttpTts = httpTtsForRoute(ReadAloud.httpTTS, fallbackRoute)
            val fallbackPlan = ratePlanFor(fallbackRoute, fallbackHttpTts, request.ratePlan)
            request.fileFence?.requireCurrent()
            val fallbackFence = FilePluginPlaybackFence.capture(fallbackRoute)
            val result = runCatching {
                when (fallbackRoute.engineType) {
                    SpeechRoute.ENGINE_PLUGIN ->
                        pluginStream(fallbackRoute, fallbackFence, speakText, fallbackPlan, request)
                    SpeechRoute.ENGINE_SYSTEM -> {
                        val fbFileName = md5SpeakFileName(request.text, request.chapter, fallbackRoute, null, fallbackPlan)
                        if (synthesizeSystemSpeakFile(fbFileName, speakText, fallbackRoute, fallbackPlan, request)) {
                            getSpeakFileAsMd5(fbFileName).inputStream()
                        } else {
                            null
                        }
                    }
                    else -> {
                        val src = fallbackHttpTts ?: return@runCatching null
                        getSpeakStream(src, speakText, fallbackRoute, fallbackPlan, request.offlinePolicy)
                    }
                }
            }
            (result.exceptionOrNull() as? CancellationException)?.let { throw it }
            result.getOrNull()?.let { stream ->
                try {
                    request.fileFence?.requireCurrent()
                    fallbackFence?.requireCurrent()
                } catch (stale: StaleFilePluginSynthesisException) {
                    runCatching { stream.close() }
                    throw stale
                }
                if (request.fileFence == null && primaryAvailability.playable && !primaryAvailability.isUserSuppressed) {
                    withCurrentOfflinePolicy(request.offlinePolicy) { SpeechVoiceGroupRepository.markInvalidRoute(route, reason = "插件合成失败") }
                }
                recordActualStreamRoute(request.index, tag, fallbackRoute, isFallback = true, plan = fallbackPlan, fence = fallbackFence)
                AppLog.putDebug("插件 TTS 路由失败，已临时改用：${fallbackRoute.speakerName.ifBlank { fallbackRoute.engineType }}")
                return stream
            }
            lastError = result.exceptionOrNull() ?: lastError
        }
        lastError?.let { throw it }
        return null
    }

    private fun httpTtsForRoute(defaultHttpTts: HttpTTS?, route: SpeechRoute?): HttpTTS? {
        if (route?.engineType == SpeechRoute.ENGINE_SYSTEM || route?.engineType == SpeechRoute.ENGINE_PLUGIN) return null
        val id = route?.engineValue?.toLongOrNull() ?: return defaultHttpTts?.takeUnless {
            TtsEngineMetadataStore.isHttpArchived(it.id)
        }
        return appDb.httpTTSDao.get(id)?.takeUnless { TtsEngineMetadataStore.isHttpArchived(it.id) }
    }

    private fun defaultSystemRoute(): SpeechRoute {
        val route = ReadAloud.speechRoute
        if (route.engineType == SpeechRoute.ENGINE_SYSTEM && route.isConfigured) return route
        return SpeechRoute(
            engineType = SpeechRoute.ENGINE_SYSTEM,
            engineValue = "",
            speakerName = "系统默认",
            source = SpeechRoute.SOURCE_AUTO
        )
    }

    private fun fallbackRoutesFor(
        route: SpeechRoute?,
        httpById: Map<Long, HttpTTS> = appDb.httpTTSDao.all.associateBy { it.id }
    ): List<SpeechRoute> {
        val activeHttpList = httpById.values.filterNot { TtsEngineMetadataStore.isHttpArchived(it.id) }
        val originalKey = route?.fallbackKey().orEmpty()
        val candidates = SpeechVoiceGroupRepository.assignableRoutes(activeHttpList)
            .ifEmpty { SpeechVoiceCatalogRepository.assignableRoutes(activeHttpList) }
        return (candidates + defaultSystemRoute())
            .filter { it.isConfigured }
            .filter { SpeechRouteAvailability.isPlayable(it, httpById) }
            .distinctBy { it.fallbackKey() }
            .filter { it.fallbackKey() != originalKey }
    }

    private fun SpeechRoute.fallbackKey(): String {
        return "$engineType|$engineValue|$toneID|$speakerName"
    }

    private suspend fun synthesizeSystemSpeakFile(
        fileName: String,
        speakText: String,
        route: SpeechRoute,
        plan: CueRatePlan,
        request: SpeakAudioRequest,
        ownerCurrent: () -> Boolean = { true }
    ): Boolean {
        return runCatching {
            requireRequestPolicy(request, route)
            AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName),
                whileCurrent = { action -> publishAudio(request, route, ownerCurrent, null, action) }) { file ->
            val engine = resolveSystemTtsEngine(route.engineValue)
            val initResult = CompletableDeferred<Int>()
            val tts = withContext(NonCancellable + Main) {
                if (engine.isNullOrBlank()) {
                    TextToSpeech(this@HttpReadAloudService) { status ->
                        initResult.complete(status)
                    }
                } else {
                    TextToSpeech(this@HttpReadAloudService, { status ->
                        initResult.complete(status)
                    }, engine)
                }
            }
            try {
                if (withTimeout(20_000L) { initResult.await() } != TextToSpeech.SUCCESS) {
                    return@writeFenced false
                }
                requireRequestPolicy(request, route)
                if (request.offlinePolicy.localOnly) {
                    val selected = request.localCandidate ?: throw NoLocalVoiceException()
                    if (engine.isNullOrBlank() || !ReadAloudOfflineVoiceEvidence.selectVerifiedSystemVoice(tts,
                        selected.identity.voiceId, selected.localeTag.orEmpty())) throw NoLocalVoiceException()
                }
                plan.systemRate?.let { tts.setSpeechRate(it) }
                val utteranceId = "mixed_tts_$fileName"
                val done = CompletableDeferred<Boolean>()
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        done.complete(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        done.complete(false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        done.complete(false)
                    }
                })
                val params = Bundle()
                val result = withCurrentOfflinePolicy(request.offlinePolicy) {
                    tts.synthesizeToFile(speakText, params, file, utteranceId)
                }
                if (result == TextToSpeech.ERROR) return@writeFenced false
                withTimeout(120_000L) { done.await() } && file.exists() && file.length() > 0L
            } finally {
                withContext(NonCancellable + Main) {
                    tts.stop()
                    tts.shutdown()
                }
            }
            }
        }.onFailure {
            if (it is CancellationException || it is NoLocalVoiceException) throw it
            currentCoroutineContext().ensureActive()
            if (request.offlinePolicy.localOnly) throw NoLocalVoiceException()
            AppLog.put("系统 TTS 合成失败，使用静音占位\n${it.localizedMessage ?: it.javaClass.simpleName}", it)
        }.getOrDefault(false)
    }

    private fun resolveSystemTtsEngine(engineValue: String): String? {
        val value = engineValue.trim()
        if (value.isBlank()) return null
        return runCatching {
            JSONObject(value).optString("value").takeIf { it.isNotBlank() }
        }.getOrNull() ?: value
    }

    private fun md5SpeakFileName(
        content: String,
        textChapter: TextChapter? = this.textChapter,
        route: SpeechRoute? = null,
        routeHttpTts: HttpTTS?,
        plan: CueRatePlan,
        fence: FilePluginPlaybackFence? = null,
        localVoiceRevision: String? = null
    ): String {
        val routeKey = route?.takeIf { it.isConfigured }?.toJson().orEmpty()
        val engineKey = when (route?.engineType) {
            SpeechRoute.ENGINE_PLUGIN ->
                "plugin:${route.engineValue}:${fence?.cacheKeyPrefix ?: TtsPluginManager.cacheFingerprint(route.engineValue, route.toneID)}"
            SpeechRoute.ENGINE_SYSTEM ->
                "system:${route.engineValue}"
            else -> (routeHttpTts ?: ReadAloud.httpTTS)?.let(TtsEngineMetadataStore::configSignature)
                ?: ReadAloud.ttsEngine.orEmpty()
        }
        val effectiveRateKey = plan.cacheToken
        val actualEngineKey = localVoiceRevision?.let { "$engineKey|localVoice=$it" } ?: engineKey
        return readAloudSpeakFileKey(textChapter.readAloudTitle(), actualEngineKey, routeKey, effectiveRateKey, content)
    }

    private fun TextChapter?.readAloudTitle(): String {
        return this?.chapter?.title?.takeIf { it.isNotBlank() }.orEmpty()
    }

    private suspend fun createSilentSound(
        fileName: String,
        fence: FilePluginPlaybackFence? = null,
        ownerCurrent: () -> Boolean = { true },
        request: SpeakAudioRequest? = null
    ) {
        // Empty spoken text is intentional silence, never a synthesis-success surrogate for imports.
        val producer: suspend (File) -> Boolean = { temp ->
            resources.openRawResource(R.raw.silent_sound).use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            true
        }
        val file = getSpeakFileAsMd5(fileName)
        val complete = if (request != null) AtomicSpeakCache.writeFenced(file,
            whileCurrent = { action -> publishAudio(request, request.route, ownerCurrent, fence, action) }, producer = producer)
        else if (fence == null) AtomicSpeakCache.write(file, producer)
        else AtomicSpeakCache.writeFenced(file, whileCurrent = { action ->
            synchronized(queueEpoch) {
                fence.whileCurrent {
                    if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
                    action()
                }
            }
        }, producer = producer)
        check(complete) { "Unable to complete silent cue cache" }
    }

    private fun hasCurrentCachedRequest(request: SpeakAudioRequest): Boolean {
        if (!SpeechRouteAvailability.isPlayable(request.route) || !requestPolicyCurrent(request)) return false
        return if (request.fileFence == null) hasSpeakFile(request.fileName)
        else try {
            request.fileFence.whileCurrent { hasSpeakFile(request.fileName) }
        } catch (_: StaleFilePluginSynthesisException) {
            false
        }
    }

    private fun hasSpeakFile(name: String): Boolean {
        val file = getSpeakFileAsMd5(name)
        return file.exists() && file.length() > 0L
    }

    private fun getSpeakFileAsMd5(name: String): File {
        return File("${ttsFolderPath}$name.mp3")
    }

    /**
     * 移除缓存文件
     */
    private fun removeCacheFile() {
        val titleMd5 = MD5Utils.md5Encode16(textChapter.readAloudTitle())
        FileUtils.listDirsAndFiles(ttsFolderPath)?.forEach {
            val isSilentSound = it.length() == 2160L
            if ((!it.name.startsWith(titleMd5)
                        && System.currentTimeMillis() - it.lastModified() > 600000)
                || isSilentSound
            ) {
                FileUtils.delete(it.absolutePath)
            }
        }
    }


    override fun pauseReadAloud(abandonFocus: Boolean) {
        super.pauseReadAloud(abandonFocus)
        kotlin.runCatching {
            playIndexJob?.cancel()
            exoPlayer.pause()
        }
    }

    internal override fun onOfflinePolicyChanged(snapshot: ReadAloudOfflinePolicy.Snapshot) {
        if (handledOfflineEpoch === snapshot.epoch || !isCurrentOfflinePolicy(snapshot)) return
        handledOfflineEpoch = snapshot.epoch
        if (contentList.isEmpty()) { super.onOfflinePolicyChanged(snapshot); return }
        val currentTag = mediaCueTag(exoPlayer.currentMediaItem)
        val canFinishAdmittedFile = currentTag != null && exoPlayer.isPlaying && !AppConfig.streamReadAloudAudio
        clearAudioPrefetchState()
        downloadTask?.cancel()
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        if (canFinishAdmittedFile) {
            retainedPolicyCue = currentTag
            refreshFutureRateQueue()
            if (snapshot.localOnly) postExoPlaybackPhase("离线朗读：已切换后续音频至本地音色")
            return
        }
        retainedPolicyCue = null
        // Do not keep an unfinished remote stream alive after loss. Preserve the current cue
        // and its estimated spoken text offset rather than restarting the chapter.
        if (exoPlayer.isPlaying) {
            syncToMediaItemCue()
            val duration = exoPlayer.duration
            val length = contentList.getOrNull(nowSpeak)?.length ?: 0
            if (duration > 0 && length > 0) {
                val remaining = (length - paragraphStartPos).coerceAtLeast(0)
                paragraphStartPos = (paragraphStartPos + (remaining * exoPlayer.currentPosition / duration).toInt()).coerceIn(0, length)
            }
        }
        playStop()
        if (!pause) play() else pageChanged = true
    }

    private fun pauseUnsupportedAutoSource(error: HttpTtsGuardUnsupportedException) {
        pageChanged = true
        pauseReadAloud()
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED,
            message = error.message.orEmpty(), playing = false)
    }

    private fun pauseNoLocalVoice() {
        pageChanged = true
        pauseReadAloud()
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED,
            message = NoLocalVoiceException().message.orEmpty(), playing = false)
    }

    override fun resumeReadAloud() {
        val resumePolicy = currentOfflinePolicy(atSafeBoundary = true, notifyChange = false)
        if (mediaCueTag(exoPlayer.currentMediaItem)?.offlinePolicy?.epoch?.let { it !== resumePolicy.epoch } == true) pageChanged = true
        if (resumeBlockedReadAloudIfNeeded()) return
        super.resumeReadAloud()
        kotlin.runCatching {
            if (pageChanged || mediaCueTag(exoPlayer.currentMediaItem)?.fileFence?.isCurrent() == false) {
                play()
            } else {
                exoPlayer.play()
                postExoPlaybackPhase()
                upPlayPos()
                resumeFileAudioPrefetchIfReady()
            }
        }
    }

    private fun upPlayPos() {
        playIndexJob?.cancel()
        val textChapter = textChapter ?: return
        val cueIndex = syncToMediaItemCue()
        val cueText = contentList.getOrNull(cueIndex) ?: return
        val cueStartOffset = paragraphStartPos
            .takeIf { cueIndex == nowSpeak }
            ?.coerceIn(0, cueText.length)
            ?: 0
        playIndexJob = lifecycleScope.launch {
            upTtsProgress(readAloudNumber + cueStartOffset + 1)
            if (exoPlayer.duration <= 0) {
                return@launch
            }
            if (cueIndex != nowSpeak || contentList.getOrNull(cueIndex) != cueText) {
                return@launch
            }
            val speakTextLength = cueText.length - cueStartOffset
            if (speakTextLength <= 0) {
                return@launch
            }
            while (true) {
                if (cueIndex != nowSpeak || contentList.getOrNull(cueIndex) != cueText) {
                    return@launch
                }
                val duration = exoPlayer.duration
                if (duration <= 0L) return@launch
                val position = (speakTextLength * exoPlayer.currentPosition / duration)
                    .coerceIn(0L, speakTextLength.toLong())
                while (pageIndex + 1 < textChapter.pageSize &&
                    readAloudNumber + cueStartOffset + position >
                    textChapter.getReadLength(pageIndex + 1)
                ) {
                    pageIndex++
                    ReadBook.moveToNextPage(fromReadAloud = true)
                    upTtsProgress(readAloudNumber + cueStartOffset + position.toInt())
                }
                if (position >= speakTextLength) break
                delay(100L)
            }
        }
    }

    /**
     * 更新朗读速度
     */
    override fun upSpeechRate(reset: Boolean) {
        speechRatePercent = AppConfig.speechRatePlayPercent
        refreshFutureRateQueue()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)
        when (playbackState) {
            Player.STATE_IDLE -> {
                // 空闲
                postExoPlaybackPhase()
            }

            Player.STATE_BUFFERING -> {
                postExoPlaybackPhase("音频加载中")
            }

            Player.STATE_READY -> {
                // 准备好
                if (pause || !admitFileCue(exoPlayer.currentMediaItem)) return
                mediaItemCueIndex(exoPlayer.currentMediaItem)?.let { applyCuePlaybackAudioParams(it) }
                exoPlayer.play()
                postExoPlaybackPhase()
                upPlayPos()
            }

            Player.STATE_ENDED -> {
                // 结束
                playErrorNo = 0
                val currentCue = mediaItemCueIndex(exoPlayer.currentMediaItem)
                val more = ReadAloudQueueEpoch.nextUnfinishedCue(currentCue, contentList.size)
                if (more != null) {
                    waitingForCue = more
                    resumeWaitingCue(queueEpoch.current())
                    if (waitingForCue != null) postExoPlaybackPhase("等待下一段音频")
                } else if (currentCue != null && currentCue == contentList.lastIndex) {
                    waitingForCue = null
                    updateNextPos() // prepareChapterTransition already calls playStop.
                } else {
                    // No matching media item: not evidence the chapter completed.
                    postExoPlaybackPhase("等待朗读音频")
                }
            }
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        when (reason) {
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED -> {
                if (!timeline.isEmpty && exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
            }

            else -> {}
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (!admitFileCue(mediaItem)) return
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) currentOfflinePolicy(atSafeBoundary = true)
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            playErrorNo = 0
        }
        if (mediaItemCueIndex(mediaItem) != null) {
            syncToMediaItemCue(mediaItem)
        } else {
            updateNextPos()
        }
        postExoPlaybackPhase()
        upPlayPos()
    }

    override fun onPlayerError(error: PlaybackException) {
        super.onPlayerError(error)
        generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpTtsGuardUnsupportedException>()
            .firstOrNull()?.let { pauseUnsupportedAutoSource(it); return }
        if (generateSequence<Throwable>(error) { it.cause }.any { it is OfflineReadAloudPolicyChangedException }) {
            onOfflinePolicyChanged(currentOfflinePolicy())
            return
        }
        if (currentOfflinePolicy().localOnly) { pauseNoLocalVoice(); return }
        if (generateSequence<Throwable>(error) { it.cause }.any { it is StaleFilePluginSynthesisException }) {
            // A retired generation is not corrupt audio; don't delete a current cache or retry a paid request.
            pauseRetiredFileRoute()
            return
        }
        AppLog.put("朗读错误\n${contentList.getOrNull(nowSpeak).orEmpty()}", error)
        deleteCurrentSpeakFile()
        playErrorNo++
        if (playErrorNo >= 5) {
            toastOnUi("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})")
            AppLog.put("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})", error)
            postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_ERROR, message = error.localizedMessage ?: "")
            pauseReadAloud()
        } else {
            postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_BUFFERING, message = "重试当前音频")
            retryCurrentCue()
        }
    }

    // Main-owned playback admission: an item prepared before a catalogue update cannot start later.
    private fun admitFileCue(mediaItem: MediaItem?): Boolean {
        val tag = mediaCueTag(mediaItem)
        val policy = tag?.offlinePolicy
        if (policy != null && !isCurrentOfflinePolicy(policy) && tag !== retainedPolicyCue) {
            onOfflinePolicyChanged(currentOfflinePolicy())
            return false
        }
        if (tag?.fileFence?.isCurrent() == false) {
            mediaItemCueIndex(mediaItem)?.let(::syncToCueIndex)
            pauseRetiredFileRoute()
            return false
        }
        return true
    }

    private fun pauseRetiredFileRoute() {
        pageChanged = true
        pauseReadAloud()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying && !admitFileCue(exoPlayer.currentMediaItem)) return
        super.onIsPlayingChanged(isPlaying)
        postExoPlaybackPhase()
        if (isPlaying) {
            upPlayPos()
        }
    }

    private fun retryCurrentCue() {
        synchronized(queueEpoch) { queueEpoch.next() }
        clearAudioPrefetchState()
        waitingForCue = null
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        playIndexJob?.cancel()
        downloadTask?.cancel()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        lifecycleScope.launch {
            delay((playErrorNo * 700L).coerceAtMost(3500L))
            if (pause || nowSpeak !in contentList.indices) return@launch
            syncReadAloudPositionToCue()
            upTtsProgress(readAloudNumber + 1)
            if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream()
            } else {
                downloadAndPlayAudios()
            }
        }
    }

    private fun postExoPlaybackPhase(message: String = "") {
        val actualPlaying = exoPlayer.isPlaying
        val buffering = waitingForCue != null || exoPlayer.playbackState == Player.STATE_BUFFERING ||
                (!pause && exoPlayer.playbackState == Player.STATE_READY && !actualPlaying)
        val phase = when {
            actualPlaying -> ReadAloudPlaybackState.PHASE_PLAYING
            pause -> ReadAloudPlaybackState.PHASE_PAUSED
            buffering -> ReadAloudPlaybackState.PHASE_BUFFERING
            exoPlayer.playbackState == Player.STATE_ENDED -> ReadAloudPlaybackState.PHASE_STOPPED
            else -> ReadAloudPlaybackState.PHASE_PREPARING
        }
        val currentCue = syncToMediaItemCue()
        val tag = mediaCueTag(exoPlayer.currentMediaItem)?.takeIf { it.cueIndex == currentCue }
        val attribution = tag?.attribution?.current
        val actualRoute = attribution?.route ?: speechRouteForIndex(currentCue)
        postReadAloudPlaybackPhase(
            phase = phase,
            cueIndex = currentCue,
            message = message,
            playing = actualPlaying,
            buffering = buffering,
            actualRouteJson = actualRoute?.toJson().orEmpty(),
            actualRouteFallback = attribution?.isFallback ?: false,
            roleCueReceiptForDisplay = tag?.roleCueReceiptForDisplay.takeIf { actualPlaying }
        )
    }

    private fun deleteCurrentSpeakFile() {
        if (AppConfig.streamReadAloudAudio) {
            return
        }
        val mediaItem = exoPlayer.currentMediaItem ?: return
        val filePath = mediaItem.localConfiguration!!.uri.path!!
        File(filePath).delete()
    }

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<HttpReadAloudService>(actionStr)
    }

    class CustomLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            return C.TIME_UNSET
        }
    }

}
