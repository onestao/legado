package io.legado.app.service

import io.legado.app.help.http.dns.DnsScope
import android.annotation.SuppressLint
import android.app.PendingIntent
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
import io.legado.app.help.readaloud.speech.SpeechRoute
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
import okhttp3.Response
import org.json.JSONObject
import org.mozilla.javascript.WrappedException
import splitties.init.appCtx
import java.io.File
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

    private class MediaCueTag(
        val cueIndex: Int,
        val plannedRoute: SpeechRoute?,
        actualRoute: SpeechRoute? = plannedRoute,
        isFallback: Boolean = false,
        ratePlan: CueRatePlan,
        fileFence: FilePluginPlaybackFence? = null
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
        } ?: return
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
                val requests = buildCurrentAudioRequests(httpTts, startCueIndex)
                if (requests.isEmpty() && !appendOnly) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        toastOnUi("当前没有可用的朗读引擎，已暂停朗读")
                        pauseReadAloud()
                    }
                    return@execute
                }
                val chunkSize = maxSynthesisThreadCount(requests)
                val startupTime = SystemClock.elapsedRealtime()
                fun enqueue(
                    chunk: List<SpeakAudioRequest>,
                    prepared: Map<Int, SynthesisResult>,
                    startupMode: String? = null
                ) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        chunk.forEach { request ->
                            val result = prepared[request.index]
                            val targetFileName = result?.actualFileName ?: request.fileName
                            val actualRoute = result?.actualRoute ?: request.route
                            val fallbackUsed = result?.isFallback ?: request.isFallback
                            val file = getSpeakFileAsMd5(targetFileName)
                            val fence = result?.fileFence ?: request.fileFence.takeIf { actualRoute == request.route }
                            val actualRate = result?.actualRatePlan ?: request.ratePlan
                            if (fence != null) {
                                if (!fence.isCurrent()) {
                                    pauseRetiredFileRoute()
                                    return@launch
                                }
                                // An already admitted open may finish; a queued old file cannot start after update.
                                val tag = MediaCueTag(request.index, request.plannedRoute, actualRoute, fallbackUsed, actualRate, fence)
                                tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request))
                                val factory = DataSource.Factory {
                                    InputStreamDataSource { fence.whileCurrent { file.inputStream() } }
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
                    val split = cachedStartupBatch(chunk, batchIndex == 0,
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
                        val prepared = prepareAudioRequestsWithResults(
                            chunk, pauseOnFailure = true, generation = generation
                        ) ?: return@execute
                        enqueue(chunk, prepared, if (batchIndex == 0) "normalBatch" else null)
                    }
                }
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
                val requests = buildCurrentAudioRequests(httpTts, startCueIndex)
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
                        fileFence = request.fileFence
                    )
                    val factory = createDataSourceFactory(request, tag)
                    val mediaSource = createMediaSource(factory, request, tag)
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation)) return@launch
                        tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request))
                        exoPlayer.addMediaSource(mediaSource)
                        resumeWaitingCue(generation)
                    }
                }
                // Prefetch the next chapter using distinct file synthesis/cache keys.
                // A fallback is written only to its own actual-route key, never the primary stream key.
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
            if (attempt < 119) delay(5_000)
        }
        return emptyList()
    }

    private fun buildCurrentAudioRequests(
        httpTts: HttpTTS?,
        startCueIndex: Int = nowSpeak
    ): List<SpeakAudioRequest> {
        val httpById = appDb.httpTTSDao.all.associateBy { it.id }
        return contentList.mapIndexedNotNull { index, content ->
            if (index < startCueIndex) return@mapIndexedNotNull null
            var text = content
            if (paragraphStartPos > 0 && index == nowSpeak) {
                text = text.substring(paragraphStartPos.coerceIn(0, text.length))
            }
            val plannedRoute = speechRouteForIndex(index)
            val (playableRoute, isFallback) = resolveInitialPlayableRoute(plannedRoute, httpById)
            val routeHttpTts = httpTtsForRoute(httpTts, playableRoute)
            buildAudioRequest(
                index = index,
                text = text,
                chapter = textChapter,
                plannedRoute = plannedRoute,
                route = playableRoute,
                isFallback = isFallback,
                speechItem = speechItems.getOrNull(index),
                httpTts = routeHttpTts
            )
        }
    }

    private fun buildNextChapterAudioRequests(httpTts: HttpTTS?): List<SpeakAudioRequest> {
        val nextPlan = buildNextChapterSpeechPlan() ?: return emptyList()
        val httpById = appDb.httpTTSDao.all.associateBy { it.id }
        val defaultRoute = ReadAloud.speechRoute.takeIf { it.isConfigured }
        val multiRoleEnabled = AppConfig.aiReadAloudRoleEnabled
        return nextPlan.plan.cues.mapIndexed { index, cue ->
            val speechItem = nextPlan.plan.items.getOrNull(index)
            val plannedRoute = preferredChapterAudioRoute(
                defaultRoute, multiRoleEnabled, speechItem?.roleType,
                nextPlan.plan.routes.getOrNull(index), provisional = nextPlan.candidate != null
            ) { freshSpeechRouteForItem(speechItem) }
            val (playableRoute, isFallback) = resolveInitialPlayableRoute(plannedRoute, httpById)
            buildAudioRequest(
                index = index,
                text = cue.text,
                chapter = nextPlan.chapter,
                plannedRoute = plannedRoute,
                route = playableRoute,
                isFallback = isFallback,
                speechItem = speechItem,
                httpTts = httpTtsForRoute(httpTts, playableRoute)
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
        httpTts: HttpTTS?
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
            fileName = md5SpeakFileName(text, chapter, route, httpTts, plan, fence),
            chapter = chapter,
            plannedRoute = plannedRoute,
            route = route,
            isFallback = isFallback,
            speechItem = speechItem,
            httpTts = httpTts,
            ratePlan = plan,
            fileFence = fence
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
        fun current(): Boolean = ownerCurrent() && (generation == null || queueEpoch.isCurrent(generation))
        if (!current()) return null
        if (request.fileFence?.isCurrent() == false) {
            if (pauseOnFailure) withContext(Main) { if (current()) pauseRetiredFileRoute() }
            return null
        }
        if (request.speakText.isEmpty()) {
            createSilentSound(request.fileName, request.fileFence, ::current)
            return SynthesisResult(
                success = true,
                actualRoute = request.route,
                actualFileName = request.fileName,
                isFallback = request.isFallback,
                fileFence = request.fileFence
            )
        }
        if (hasCurrentCachedRequest(request)) {
            if (effects.learnLoudness) learnSpeakerLoudness(request)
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
                if (request.fileFence != null) throw NoStackTraceException("文件音源未返回音频")
                createSilentSound(request.fileName)
                SynthesisResult(
                    success = true,
                    actualRoute = request.route,
                    actualFileName = request.fileName,
                    isFallback = request.isFallback
                )
            } else {
                if (effects.learnLoudness) learnSpeakerLoudness(request)
                result
            }
        }.getOrElse { throwable ->
            if (throwable is CancellationException && throwable !is StaleFilePluginSynthesisException) throw throwable
            currentCoroutineContext().ensureActive()
            if (pauseOnFailure) withContext(Main) {
                if (generation == null || queueEpoch.isCurrent(generation)) {
                    if (throwable is StaleFilePluginSynthesisException) pauseRetiredFileRoute() else pauseReadAloud()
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
                ownerCurrent = ownerCurrent
            )
        } else {
            SynthesisResult(false, NoStackTraceException(primaryAvailability.detail.ifBlank { "引擎不可用" }))
        }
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
            val cached = fallbackFence?.whileCurrent { hasSpeakFile(fallbackFileName) }
                ?: hasSpeakFile(fallbackFileName)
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
                    ownerCurrent = ownerCurrent
                )
            }
            request.fileFence?.requireCurrent()
            fallbackFence?.requireCurrent()
            if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
            if (result.success) {
                if (request.fileFence == null && ReadAloudSynthesisEffects(prefetch).markInvalidRoute && primaryAvailability.playable && !primaryAvailability.isUserSuppressed) {
                    SpeechVoiceGroupRepository.markInvalidRoute(request.route, reason = "合成失败")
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
        ownerCurrent: () -> Boolean = { true }
    ): SynthesisResult {
        return runCatching {
            if (fileFence != null) {
                check(route == fileFence.route)
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName), whileCurrent = { action ->
                    synchronized(queueEpoch) {
                        fileFence.whileCurrent {
                            if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
                            action()
                        }
                    }
                }) { temp ->
                    if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
                    val bytes = fileFence.synthesizeBytes(speakText, plan.speechRate,
                        TtsPluginManager.SCOPE_READ_ALOUD, plan.pluginRate)
                    if (bytes.isEmpty()) false else { temp.writeBytes(bytes); true }
                }
            } else if (route?.engineType == SpeechRoute.ENGINE_PLUGIN) {
                AtomicSpeakCache.write(getSpeakFileAsMd5(fileName)) { temp ->
                    TtsPluginManager.synthesizeToFileSuspend(
                        temp, route, speakText, plan.speechRate,
                        scope = TtsPluginManager.SCOPE_READ_ALOUD,
                        resolvedSpeed = plan.pluginRate
                    )
                }
            } else if (route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null) {
                synthesizeSystemSpeakFile(fileName, speakText, route ?: defaultSystemRoute(), plan)
            } else {
                AtomicSpeakCache.writeStream(getSpeakFileAsMd5(fileName)) {
                    getSpeakStream(httpTts, speakText, route, plan)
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

    private fun buildNextChapterSpeechPlan(): NextChapterSpeechPlan? {
        val chapter = ReadBook.nextTextChapter?.takeIf { it.isCompleted } ?: return null
        val baseCues = chapter.buildReadAloudCues(readAloudByPage)
        if (!hasRealReadAloudContent(baseCues.map { it.text })) return null
        val roleCacheKey = if (AppConfig.aiReadAloudRoleEnabled) {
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
            multiRoleEnabled = AppConfig.aiReadAloudRoleEnabled,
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
                            synthesizeSystemSpeakFile(fileName, speakText, route ?: defaultSystemRoute(), request.ratePlan)
                        }
                    }
                    file.takeIf { it.exists() && it.length() > 0L }?.inputStream()?.also {
                        recordActualStreamRoute(request.index, tag, request.route, request.isFallback, request.ratePlan, request.fileFence)
                    } ?: resources.openRawResource(R.raw.silent_sound)
                } else {
                    kotlin.runCatching {
                        runBlocking(lifecycleScope.coroutineContext[Job]!!) {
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
                stream ?: resources.openRawResource(R.raw.silent_sound)
            }
        }
        // The input stream may switch to a fallback mid-load; never write under a planned key.
        // Next-chapter prefetch now uses resolved file synthesis keys instead.
        // Imported versioned routes may not read any legacy Media3 cache spans either.
        if (request.fileFence != null) return upstreamFactory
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
        val primaryAvailability = SpeechRouteAvailability.evaluate(route)
        val primary = if (primaryAvailability.playable) {
            runCatching { getSpeakStream(httpTts, speakText, route, request.ratePlan) }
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
                    pluginStream(fallbackRoute, fallbackFence, speakText, fallbackPlan)

                } else if (fallbackRoute.engineType == SpeechRoute.ENGINE_SYSTEM) {
                    val fbFileName = md5SpeakFileName(request.text, request.chapter, fallbackRoute, null, fallbackPlan)
                    if (synthesizeSystemSpeakFile(fbFileName, speakText, fallbackRoute, fallbackPlan)) {
                        getSpeakFileAsMd5(fbFileName).inputStream()
                    } else {
                        null
                    }
                } else {
                    val src = fallbackHttpTts ?: return@runCatching null
                    getSpeakStream(src, speakText, fallbackRoute, fallbackPlan)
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
                    SpeechVoiceGroupRepository.markInvalidRoute(route, reason = "合成失败")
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
            ratePlan = ratePlan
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
        plan: CueRatePlan
    ): InputStream? {
        val suppressRouteError = suppressRouteTtsError(route)
        var downloadErrorNo = 0
        while (true) {
            try {
                val response = HttpTtsSingleRequestExecutor.executeSingle(
                    httpTts = httpTts,
                    speakText = speakText,
                    speakSpeed = plan.speechRate,
                    route = route,
                    options = HttpTtsRequestOptions(
                        readTimeoutMs = 300 * 1000L,
                        allowWebSocket = true,
                        dnsScope = DnsScope.MEDIA
                    )
                )
                currentCoroutineContext().ensureActive()
                return response.body.byteStream()
            } catch (e: Exception) {
                when (e) {
                    is CancellationException -> throw e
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
        if (!AppConfig.aiReadAloudRoleEnabled) return defaultRoute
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
        plan: CueRatePlan
    ): InputStream = fence?.synthesizeStream(text, plan.speechRate,
        TtsPluginManager.SCOPE_READ_ALOUD, plan.pluginRate)
        ?: TtsPluginManager.synthesizeToStreamSuspend(route, text, plan.speechRate,
            scope = TtsPluginManager.SCOPE_READ_ALOUD, resolvedSpeed = plan.pluginRate)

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
                pluginStream(route, request.fileFence, speakText, request.ratePlan)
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
                        pluginStream(fallbackRoute, fallbackFence, speakText, fallbackPlan)
                    SpeechRoute.ENGINE_SYSTEM -> {
                        val fbFileName = md5SpeakFileName(request.text, request.chapter, fallbackRoute, null, fallbackPlan)
                        if (synthesizeSystemSpeakFile(fbFileName, speakText, fallbackRoute, fallbackPlan)) {
                            getSpeakFileAsMd5(fbFileName).inputStream()
                        } else {
                            null
                        }
                    }
                    else -> {
                        val src = fallbackHttpTts ?: return@runCatching null
                        getSpeakStream(src, speakText, fallbackRoute, fallbackPlan)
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
                    SpeechVoiceGroupRepository.markInvalidRoute(route, reason = "插件合成失败")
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
        plan: CueRatePlan
    ): Boolean {
        return runCatching {
            AtomicSpeakCache.write(getSpeakFileAsMd5(fileName)) { file ->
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
                    return@write false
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
                val result = tts.synthesizeToFile(speakText, params, file, utteranceId)
                if (result == TextToSpeech.ERROR) return@write false
                withTimeout(120_000L) { done.await() } && file.exists() && file.length() > 0L
            } finally {
                withContext(NonCancellable + Main) {
                    tts.stop()
                    tts.shutdown()
                }
            }
            }
        }.onFailure {
            currentCoroutineContext().ensureActive()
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
        fence: FilePluginPlaybackFence? = null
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
        return readAloudSpeakFileKey(textChapter.readAloudTitle(), engineKey, routeKey, effectiveRateKey, content)
    }

    private fun TextChapter?.readAloudTitle(): String {
        return this?.chapter?.title?.takeIf { it.isNotBlank() }.orEmpty()
    }

    private suspend fun createSilentSound(
        fileName: String,
        fence: FilePluginPlaybackFence? = null,
        ownerCurrent: () -> Boolean = { true }
    ) {
        // Empty spoken text is intentional silence, never a synthesis-success surrogate for imports.
        val producer: suspend (File) -> Boolean = { temp ->
            resources.openRawResource(R.raw.silent_sound).use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            true
        }
        val file = getSpeakFileAsMd5(fileName)
        val complete = if (fence == null) AtomicSpeakCache.write(file, producer)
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
        if (!SpeechRouteAvailability.isPlayable(request.route)) return false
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

    override fun resumeReadAloud() {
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
                    postExoPlaybackPhase("等待下一段音频")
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
        if (mediaCueTag(mediaItem)?.fileFence?.isCurrent() == false) {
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
