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
import androidx.media3.exoplayer.analytics.AnalyticsListener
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
import io.legado.app.help.readaloud.speech.HttpTtsRequestException
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.NormalRouteRuntimeHealth
import io.legado.app.help.readaloud.speech.NormalCueAttempts
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.GuardedReadAloudCue
import io.legado.app.help.readaloud.speech.GuardedMediaReceipt
import io.legado.app.help.readaloud.speech.GuardedLogicalCueAttempts
import io.legado.app.help.readaloud.speech.GuardedBodyCancellation
import io.legado.app.help.readaloud.speech.VerifiedLocalPcmWav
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
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.book.read.page.entities.ReadAloudCue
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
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
import kotlinx.coroutines.yield
import kotlinx.coroutines.TimeoutCancellationException
import java.util.UUID
import okhttp3.Response
import org.json.JSONObject
import org.mozilla.javascript.WrappedException
import splitties.init.appCtx
import java.io.File
import java.util.Locale
import java.io.InputStream
import java.io.FilterInputStream
import java.util.concurrent.atomic.AtomicReference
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
    private val downloadTaskActiveLock = Mutex()
    private val queueEpoch = ReadAloudQueueEpoch()
    // Main-thread only. STATE_ENDED can mean current queue temporarily ran out, not chapter end.
    private var waitingForCue: Int? = null
    private var handledOfflineEpoch: Any? = null
    private var retainedPolicyCue: MediaCueTag? = null
    private data class DeferredGuardedCue(val request: SpeakAudioRequest, val result: SynthesisResult)
    // Main-only: guarded materialized media are admitted one at a time. Future synthesis
    // may finish but cannot cause Exo pre-open/error while the current cue is audible.
    private val guardedPending = mutableMapOf<Int, DeferredGuardedCue>()
    private data class RoleFallbackKey(val generation: Long, val role: String, val primary: ReadAloudOfflinePolicy.RouteIdentity)
    private val localRoleFallbacks = ConcurrentHashMap<RoleFallbackKey, OfflineLocalRoute>()
    // Captured once on Main from a coherent service plan. Each generation owns its
    // private failure marker; retired IO may not reset or publish another generation's state.
    private class GuardedPlanCapture(
        val generation: Long,
        val session: Long,
        val chapter: TextChapter,
        val policy: ReadAloudOfflinePolicy.Snapshot,
        val planKey: String,
        val content: List<String>,
        val cues: List<ReadAloudCue>,
        val items: List<ReadAloudSpeechPlanItem>,
        val routes: List<SpeechRoute?>,
        val defaultRoute: SpeechRoute?,
        val bookKey: String,
        val startIndex: Int,
        val currentIndex: Int,
        val startOffset: Int
    ) {
        lateinit var plannedRoutes: List<SpeechRoute?>
        @Volatile var unavailableCue: Int? = null
        @Volatile var failureReason: String? = null
    }
    @Volatile private var guardedPlanCapture: GuardedPlanCapture? = null
    private var guardedQueueGeneration: Long? = null
    private var blockedGuardedCue: Int? = null
    private var guardedInitialCue: Int? = null
    private var replacingGuardedMedia = false
    private var delayedRetry: Job? = null
    private var guardedFallbackJob: Job? = null
    private val triedLateNarrator = mutableSetOf<Pair<Long, Int>>()
    private var activeLateNarrator: Pair<Long, Int>? = null
    private class GuardedAutoSourceUnsupported : IllegalStateException(
        "自动离线切换：此音源暂不能保证受控请求，请使用受控 HTTP、已验证的本地系统音色或普通朗读模式")
    private class AutoCueUnconfirmed : IllegalStateException(
        "自动离线切换：当前片段请求结果未确认，已暂停；可切换本地音源或普通模式重读")
    // Conservative in-service ledger; persisted/cross-service paid admission remains a separate gate.
    private val autoMayHaveDispatched = GuardedLogicalCueAttempts()
    private val guardedBodies = ConcurrentHashMap.newKeySet<GuardedBodyCancellation>()
    private val normalHealth = NormalRouteRuntimeHealth<OfflineLocalRoute>(SystemClock::elapsedRealtime)
    private val normalAttempts = NormalCueAttempts()
    // Bound contention without a map retaining arbitrary engine/source identities.
    private val normalRouteGates = Array(32) { Mutex() }
    private val normalLocalDiscoveryGate = Mutex()
    private data class NormalOwner(
        val scope: NormalRouteRuntimeHealth.Scope, val generation: Long,
        val chapter: TextChapter, val cue: Int, val fullText: String,
        val prefetch: Boolean, val planKey: String
    )
    private data class NormalFailure(val generation: Long, val cue: Int, val message: String)
    // Main-only queue terminal marker. Future preparation failure never pauses
    // a still-audible earlier item; pause when the failed cue is reached.
    private var normalFailure: NormalFailure? = null
    private class NormalCueUnconfirmed : java.io.IOException(
        "本片段之前的音源请求结果未确认，可能已产生费用。不会自动重复请求；请手动重读或改用本地音源。")
    private class NormalNoSubstitute : IllegalStateException(
        "当前音源暂不可用，未找到可验证的本地备用音色，已暂停；原配音未修改。")

    private fun revokeGuardedBodies() {
        // Call.cancel() interrupts socket IO; body close remains on its owning IO
        // worker/watcher. Do not wait for a retired read on the Main thread.
        guardedBodies.forEach { runCatching { it.revoke() } }
    }

    private class NoLocalVoiceException : IllegalStateException("离线朗读：没有已验证可用的本地系统音色，请安装或启用系统离线语音")
    private data class OfflineLocalRoute(val route: SpeechRoute, val candidate: ReadAloudOfflinePolicy.Candidate)

    private class MediaCueTag(
        val cueIndex: Int,
        val plannedRoute: SpeechRoute?,
        actualRoute: SpeechRoute? = plannedRoute,
        isFallback: Boolean = false,
        ratePlan: CueRatePlan,
        fileFence: FilePluginPlaybackFence? = null,
        val offlinePolicy: ReadAloudOfflinePolicy.Snapshot? = null,
        val guardedOwner: GuardedReadAloudCue? = null,
        val materialized: Boolean = false,
        val guardedRequest: SpeakAudioRequest? = null,
        val normalOwner: NormalOwner? = null
    ) {
        val guardedReceipt = guardedOwner?.let { GuardedMediaReceipt() }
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
        val nextCandidate: AiReadAloudRoleService.NextRoleCandidate? = null,
        val localNarratorChoice: OfflineLocalRoute? = null,
        val guardedOwner: GuardedReadAloudCue? = null,
        val guardedPlan: GuardedPlanCapture? = null,
        val logicalChapterPosition: Int? = null,
        val normalOwner: NormalOwner? = null,
        val normalSource: NormalRouteRuntimeHealth.RouteKey? = null,
        val normalTicket: NormalCueAttempts.Ticket? = null,
        val normalLocalFallback: Boolean = false
    )

    private data class SynthesisResult(
        val success: Boolean,
        val error: Throwable? = null,
        val actualRoute: SpeechRoute? = null,
        val actualFileName: String? = null,
        val isFallback: Boolean = false,
        val actualRatePlan: CueRatePlan? = null,
        val fileFence: FilePluginPlaybackFence? = null,
        // Actual local admission B or independently re-authorized narrator A, never primary B's permit.
        val admittedRequest: SpeakAudioRequest? = null
    )

    override fun onCreate() {
        super.onCreate()
        exoPlayer.addListener(this)
        exoPlayer.addAnalyticsListener(guardedAnalytics)
    }

    override fun onDestroy() {
        synchronized(queueEpoch) { queueEpoch.next() }
        revokeGuardedBodies()
        clearAudioPrefetchState()
        waitingForCue = null
        super.onDestroy()
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        downloadTask?.cancel()
        exoPlayer.removeAnalyticsListener(guardedAnalytics)
        exoPlayer.release()
        cache.release()
        Coroutine.async {
            removeCacheFile()
        }
    }

    private fun useStreamingAudio(): Boolean = AppConfig.streamReadAloudAudio &&
        currentOfflinePolicy().mode == ReadAloudOfflinePolicy.Mode.NORMAL

    override fun play() {
        blockedGuardedCue = null
        normalFailure = null
        pageChanged = false
        exoPlayer.stop()
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
        } else {
            super.play()
            if (useStreamingAudio()) {
                downloadAndPlayAudiosStream()
            } else {
                downloadAndPlayAudios()
            }
        }
    }

    override fun playStop() {
        // Revoke admission before walking the call registry: a concurrent old
        // interceptor can no longer register a new eligible paid request.
        synchronized(queueEpoch) { queueEpoch.next() }
        revokeGuardedBodies()
        retainedPolicyCue = null
        normalFailure = null
        guardedPending.clear()
        guardedFallbackJob?.cancel()
        triedLateNarrator.clear()
        activeLateNarrator = null
        guardedQueueGeneration = null
        guardedPlanCapture = null
        guardedInitialCue = null
        delayedRetry?.cancel()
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
        if (currentOfflinePolicy().mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
            val chapter = textChapter
            val cue = readAloudCues.getOrNull(targetIndex)
            val text = contentList.getOrNull(targetIndex)
            fun allowExactReplay() {
                if (chapter != null && cue != null && text != null)
                    normalAttempts.explicitReplay(chapter.chapter.bookUrl, chapter.chapter.url,
                        chapter.chapter.index, cue.chapterPosition, text.length)
            }
            // File-mode seeking still reuses the existing owned material.
            // A stream seek needs a fresh per-request ticket for this explicit action.
            if (useStreamingAudio()) {
                normalFailure = null
                playStop()
                allowExactReplay()
                syncToCueIndex(targetIndex)
                paragraphStartPos = 0
                upTtsProgress(readAloudNumber + 1)
                if (play) play() else {
                    pageChanged = true
                    postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
                }
                return
            }
            allowExactReplay()
        }
        if (currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL || retainedPolicyCue != null) {
            retainedPolicyCue = null
            blockedGuardedCue = null
            playStop()
            syncToCueIndex(targetIndex)
            paragraphStartPos = 0
            upTtsProgress(readAloudNumber + 1)
            if (play) play() else {
                pageChanged = true
                postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
            }
            return
        }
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
        blockedGuardedCue?.let { return it }
        val tag = mediaCueTag(mediaItem)
        if (tag?.guardedOwner != null && !guardedTagCurrent(tag, allowFinish = true)) return nowSpeak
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
        // Existing loudness statistics are keyed to planned role B, not the
        // verified local system identity/narrator A; never apply them locally.
        val local = mediaCueTag(exoPlayer.currentMediaItem)?.offlinePolicy?.localOnly == true
        loudnessAudioProcessor.setGain(if (local) 1f else speakerLoudnessInfo(cueIndex).gain)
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
        val tag = mediaCueTag(exoPlayer.currentMediaItem)
        if (tag?.guardedOwner != null) {
            if (tag.guardedReceipt?.hasCompleted() == true) {
                val next = ReadAloudQueueEpoch.nextUnfinishedCue(tag.cueIndex, contentList.size)
                if (next != null) {
                    playStop()
                    syncToCueIndex(next)
                    paragraphStartPos = 0
                    if (!pause) play() else pageChanged = true
                }
                return
            }
            if (tag.guardedReceipt?.mayFinishMaterialized() == true && tag.materialized && exoPlayer.isPlaying &&
                guardedTagCurrent(tag, allowFinish = true)) {
                retainedPolicyCue = tag
                if (currentOfflinePolicy().mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
                    // A rate/availability refresh must not append NORMAL media behind
                    // the retained guarded item; only its exact completion may advance.
                    synchronized(queueEpoch) { queueEpoch.next() }
                    revokeGuardedBodies()
                    downloadTask?.cancel()
                    clearAudioPrefetchState()
                    guardedPending.clear()
                    guardedPlanCapture = null
                    guardedQueueGeneration = null
                    guardedInitialCue = null
                    return
                }
            } else {
                playStop()
                if (!pause) play() else pageChanged = true
                return
            }
        }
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
            if (useStreamingAudio()) {
                downloadAndPlayAudiosStream(startCueIndex = next, appendOnly = true)
            } else {
                downloadAndPlayAudios(startCueIndex = next, appendOnly = true)
            }
        } else {
            // No audio item exists yet; rebuilding does not move the saved reader/cue position.
            if (useStreamingAudio()) downloadAndPlayAudiosStream(nowSpeak)
            else downloadAndPlayAudios(nowSpeak)
        }
    }

    private fun guardedTagCurrent(tag: MediaCueTag, allowFinish: Boolean = false): Boolean {
        val owner = tag.guardedOwner ?: return false
        val actual = currentOfflinePolicy()
        if (owner.owns(queueEpoch.current(), currentReadAloudSessionId, textChapter,
                tag.cueIndex, contentList.getOrNull(tag.cueIndex), actual.epoch)) return true
        return allowFinish && tag === retainedPolicyCue && tag.materialized && tag.guardedReceipt?.mayFinishMaterialized() == true &&
            owner.sameCue(currentReadAloudSessionId, textChapter, tag.cueIndex, contentList.getOrNull(tag.cueIndex))
    }

    private fun pauseGuardedAtCue(index: Int, message: String) {
        if (index !in contentList.indices) return
        val start = if (index == nowSpeak) paragraphStartPos else 0
        blockedGuardedCue = index
        playStop()
        pauseReadAloud()
        syncToCueIndex(index)
        paragraphStartPos = start.coerceIn(0, contentList[index].length)
        pageChanged = true
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED,
            cueIndex = index, message = message, playing = false)
    }

    private fun scheduleLateNarrator(request: SpeakAudioRequest): Boolean {
        val owner = request.guardedOwner ?: return false
        if (!request.offlinePolicy.localOnly || !guardedRequestCurrent(request) ||
            request.localNarratorChoice == null) return false
        val key = owner.generation to request.index
        if (guardedFallbackJob?.isActive == true) return activeLateNarrator == key
        if (!triedLateNarrator.add(key)) return false
        activeLateNarrator = key
        val generation = owner.generation
        // Current cue is either not yet presented or known not-started. Remove its
        // failed/prepared media before the independent narrator A attempt.
        replacingGuardedMedia = true
        try {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        } finally { replacingGuardedMedia = false }
        waitingForCue = request.index
        guardedInitialCue = null
        retainedPolicyCue = null
        guardedFallbackJob?.cancel()
        guardedFallbackJob = lifecycleScope.launch(IO) {
            val result = try {
                prepareGuardedLocal(request, prefetch = false,
                    ownerCurrent = { guardedRequestCurrent(request) }, skipPrimary = true)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            withContext(Main) {
                if (!guardedRequestCurrent(request) || waitingForCue != request.index) return@withContext
                activeLateNarrator = null
                if (result == null) pauseGuardedAtCue(request.index, NoLocalVoiceException().message.orEmpty())
                else {
                    guardedPending[request.index] = DeferredGuardedCue(request, result)
                    presentGuardedCue(generation)
                }
            }
        }
        return true
    }

    private fun presentGuardedCue(generation: Long) {
        if (!queueEpoch.isCurrent(generation) || guardedQueueGeneration != generation) return
        val target = waitingForCue ?: guardedInitialCue ?: return
        val prepared = guardedPending.remove(target)
        if (prepared == null) {
            val capture = guardedPlanCapture
            if (capture != null && capture.generation == generation &&
                guardedCaptureCurrent(capture) && capture.unavailableCue == target) {
                pauseGuardedAtCue(target, capture.failureReason ?: NoLocalVoiceException().message.orEmpty())
            }
            return
        }
        val actual = prepared.result.admittedRequest ?: prepared.request
        val owner = actual.guardedOwner ?: return
        val originalIdentity = prepared.request.localCandidate?.identity
        val preferred = if (originalIdentity != null)
            localRoleFallbacks[RoleFallbackKey(generation, offlineRoleKey(prepared.request.speechItem), originalIdentity)]
            else null
        if (preferred != null && preferred.candidate.identity != actual.localCandidate?.identity &&
            scheduleLateNarrator(prepared.request)) return
        if (!guardedRequestCurrent(actual)) return // stale result cannot pause a newer owner
        if (!requestPolicyCurrent(actual)) {
            // Never reuse stale B or expose its audio. If its epoch has been
            // replaced, the new policy handler owns continuation.
            if (isCurrentOfflinePolicy(actual.offlinePolicy) && !scheduleLateNarrator(actual))
                pauseGuardedAtCue(target, NoLocalVoiceException().message.orEmpty())
            return
        }
        val selectedRoute = prepared.result.actualRoute ?: actual.route
        val file = getSpeakFileAsMd5(prepared.result.actualFileName ?: actual.fileName)
        val fence = prepared.result.fileFence ?: actual.fileFence
        val tag = MediaCueTag(actual.index, actual.plannedRoute, selectedRoute,
            prepared.result.isFallback, prepared.result.actualRatePlan ?: actual.ratePlan,
            fence, actual.offlinePolicy, guardedOwner = owner, materialized = true, guardedRequest = actual)
        tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(actual))
        val factory = DataSource.Factory {
            InputStreamDataSource {
                if (!guardedRequestCurrent(actual)) throw OfflineReadAloudPolicyChangedException()
                requireRequestPolicy(actual, selectedRoute)
                val input = if (actual.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL &&
                    selectedRoute?.engineType == SpeechRoute.ENGINE_SYSTEM && actual.speakText.isNotEmpty())
                    VerifiedLocalPcmWav.open(file)
                else if (fence != null) fence.whileCurrent { file.inputStream() } else file.inputStream()
                try {
                    requireRequestPolicy(actual, selectedRoute)
                    withCurrentOfflinePolicy(actual.offlinePolicy) {
                        if (!guardedRequestCurrent(actual)) throw OfflineReadAloudPolicyChangedException()
                        tag.guardedReceipt?.markOpened()
                    }
                    input
                } catch (failure: Throwable) { input.close(); throw failure }
            }
        }
        waitingForCue = null
        guardedInitialCue = null
        retainedPolicyCue = null
        blockedGuardedCue = null
        replacingGuardedMedia = true
        try {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            syncToCueIndex(target)
            // This offset follows the actual selected substring, not audio timing.
            paragraphStartPos = (contentList[target].length - actual.text.length).coerceAtLeast(0)
            exoPlayer.addMediaSource(createMediaSource(factory, actual, tag, Uri.fromFile(file)))
        } finally { replacingGuardedMedia = false }
        exoPlayer.prepare()
        if (!pause) exoPlayer.play()
    }

    private fun resumeWaitingCue(generation: Long) {
        if (!queueEpoch.isCurrent(generation)) return
        if (guardedQueueGeneration == generation) { presentGuardedCue(generation); return }
        val cue = waitingForCue ?: return
        normalFailure?.takeIf { it.generation == generation && it.cue == cue }?.let {
            pauseNormalAtCue(cue, it.message)
            return
        }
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
        if (currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL ||
            mediaCueTag(exoPlayer.currentMediaItem)?.guardedOwner != null) {
            refreshFutureRateQueue()
            return
        }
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
            if (useStreamingAudio()) {
                downloadAndPlayAudiosStream(startCueIndex = nextStartCue, appendOnly = true)
            } else {
                downloadAndPlayAudios(startCueIndex = nextStartCue, appendOnly = true)
            }
        } else {
            rebuildCurrentReadAloud()
        }
    }

    private fun captureGuardedPlan(policy: ReadAloudOfflinePolicy.Snapshot,
                                   generation: Long, startCueIndex: Int): GuardedPlanCapture? {
        if (policy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) return null
        val book = ReadBook.book ?: throw NoLocalVoiceException()
        val bookKey = book.characterBookKey()
        val defaultRoute = ReadAloud.speechRoute
        val capture = withCurrentOfflinePolicy(policy) {
            val chapter = textChapter ?: throw NoLocalVoiceException()
            if (ReadBook.book !== book || chapter.chapter.bookUrl != book.bookUrl)
                throw OfflineReadAloudPolicyChangedException()
            GuardedPlanCapture(generation, currentReadAloudSessionId, chapter, policy,
                readAloudPlanKey, contentList, readAloudCues, speechItems, speechRoutes,
                defaultRoute, bookKey, startCueIndex, nowSpeak, paragraphStartPos)
        }
        // Route lookups run on Main but outside publication lock. If Base publishes
        // another plan concurrently, this capture is discarded before use.
        capture.plannedRoutes = capture.content.indices.map(::speechRouteForIndex)
        if (!capturePlanMatches(capture)) throw OfflineReadAloudPolicyChangedException()
        return capture
    }

    private fun capturePlanMatches(capture: GuardedPlanCapture): Boolean =
        queueEpoch.isCurrent(capture.generation) &&
            capture.session == currentReadAloudSessionId && capture.chapter === textChapter &&
            ReadBook.book?.bookUrl == capture.chapter.chapter.bookUrl &&
            capture.planKey == readAloudPlanKey && capture.content === contentList &&
            capture.cues === readAloudCues && capture.items === speechItems &&
            capture.routes === speechRoutes && isCurrentOfflinePolicy(capture.policy)

    private fun guardedCaptureCurrent(capture: GuardedPlanCapture): Boolean =
        guardedPlanCapture === capture && capturePlanMatches(capture)

    private fun downloadAndPlayAudios(startCueIndex: Int = nowSpeak, appendOnly: Boolean = false) {
        val generation = synchronized(queueEpoch) { queueEpoch.next() }
        normalFailure = null
        revokeGuardedBodies()
        val policy = currentOfflinePolicy()
        val guarded = policy.mode != ReadAloudOfflinePolicy.Mode.NORMAL
        guardedPlanCapture = null
        guardedPending.clear()
        localRoleFallbacks.clear()
        guardedFallbackJob?.cancel()
        triedLateNarrator.clear()
        activeLateNarrator = null
        val capture = try { captureGuardedPlan(policy, generation, startCueIndex) }
        catch (_: CancellationException) { return }
        catch (_: NoLocalVoiceException) { pauseGuardedAtCue(startCueIndex, NoLocalVoiceException().message.orEmpty()); return }
        guardedPlanCapture = capture
        guardedQueueGeneration = generation.takeIf { guarded }
        guardedInitialCue = startCueIndex.takeIf { guarded && !appendOnly }
        clearAudioPrefetchState()
        if (!appendOnly) {
            waitingForCue = null
            exoPlayer.clearMediaItems()
        }
        downloadTask?.cancel()
        // A retired remote response may remain stuck in native stream read until
        // timeout. Its epoch cannot publish; a fresh guarded generation must not
        // wait on that obsolete generation's synthesis mutex.
        val generationLock = if (guarded) Mutex() else downloadTaskActiveLock
        downloadTask = execute {
            generationLock.withLock {
                ensureActive()
                val httpTts = ReadAloud.httpTTS
                if (capture != null && !guardedCaptureCurrent(capture)) return@execute
                val requests = buildCurrentAudioRequests(httpTts, startCueIndex, generation, capture)
                if (requests.isEmpty() && appendOnly) {
                    launch(Main) { if (capture == null || guardedCaptureCurrent(capture)) resumeWaitingCue(generation) }
                    return@execute
                }
                if (requests.isEmpty() && !appendOnly) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation) || capture != null && !guardedCaptureCurrent(capture)) return@launch
                        if (capture != null) {
                            pauseGuardedAtCue(capture.unavailableCue ?: startCueIndex,
                                if (capture.policy.localOnly) NoLocalVoiceException().message.orEmpty()
                                else AutoCueUnconfirmed().message.orEmpty())
                        } else {
                            toastOnUi("当前没有可用的朗读引擎，已暂停朗读")
                            pauseReadAloud()
                        }
                    }
                    return@execute
                }
                val chunkSize = if (guarded) 1 else maxSynthesisThreadCount(requests)
                val startupTime = SystemClock.elapsedRealtime()
                fun enqueue(
                    chunk: List<SpeakAudioRequest>,
                    prepared: Map<Int, SynthesisResult>,
                    startupMode: String? = null
                ) {
                    launch(Main) {
                        if (!queueEpoch.isCurrent(generation) || capture != null && !guardedCaptureCurrent(capture)) return@launch
                        chunk.forEach { request ->
                            if (!isCurrentOfflinePolicy(request.offlinePolicy)) return@launch
                            val result = prepared[request.index]
                            if (request.guardedOwner != null) {
                                if (result == null || !result.success || !guardedRequestCurrent(request)) return@launch
                                guardedPending[request.index] = DeferredGuardedCue(request, result)
                                presentGuardedCue(generation)
                                return@forEach
                            }
                            val targetFileName = result?.actualFileName ?: request.fileName
                            val actualRoute = result?.actualRoute ?: request.route
                            val fallbackUsed = result?.isFallback ?: request.isFallback
                            val file = getSpeakFileAsMd5(targetFileName)
                            val fence = result?.fileFence ?: request.fileFence.takeIf { actualRoute == request.route }
                            val actualRate = result?.actualRatePlan ?: request.ratePlan
                            val admittedLocal = result?.admittedRequest?.takeIf { it.normalLocalFallback }
                            if (fence != null || admittedLocal != null || request.normalOwner != null ||
                                request.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL) {
                                if (fence?.isCurrent() == false ||
                                    request.normalOwner != null && admittedLocal == null && request.speakText.isNotEmpty() &&
                                        !normalSourceCurrent(request)) {
                                    if (request.normalOwner != null)
                                        recordNormalFailure(generation,request.index,"音源已变化，旧片段未使用；请重新选择")
                                    else pauseRetiredFileRoute()
                                    return@launch
                                }
                                // An already admitted open may finish; a queued old file cannot start after update.
                                val tag = MediaCueTag(request.index, request.plannedRoute, actualRoute, fallbackUsed, actualRate,
                                    fence, request.offlinePolicy, normalOwner = request.normalOwner)
                                tag.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request))
                                val factory = DataSource.Factory {
                                    InputStreamDataSource {
                                        if (request.normalOwner != null && !normalOwnerCurrent(request))
                                            throw OfflineReadAloudPolicyChangedException()
                                        if (admittedLocal != null) {
                                            requireRequestPolicy(admittedLocal, actualRoute)
                                            VerifiedLocalPcmWav.open(file)
                                        } else {
                                            if (request.normalOwner != null && request.speakText.isNotEmpty() &&
                                                !normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException()
                                            requireRequestPolicy(request, actualRoute)
                                            withCurrentOfflinePolicy(request.offlinePolicy) {
                                                fence?.whileCurrent { file.inputStream() } ?: file.inputStream()
                                            }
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
                fun enqueueNormalPrefix(chunk: List<SpeakAudioRequest>, prepared: Map<Int,SynthesisResult>,
                                        startupMode: String? = null): Boolean {
                    val prefix = chunk.takeWhile { prepared[it.index]?.success == true }
                    if (prefix.isNotEmpty()) enqueue(prefix,prepared,startupMode)
                    val failed = chunk.getOrNull(prefix.size) ?: return true
                    launch(Main) {
                        if (queueEpoch.isCurrent(generation) && normalOwnerCurrent(failed))
                            recordNormalFailure(generation,failed.index,
                                if (failed.normalTicket?.mayHaveSent == true) NormalCueUnconfirmed().message.orEmpty()
                                else NormalNoSubstitute().message.orEmpty())
                    }
                    return false
                }
                requests.chunked(chunkSize).forEachIndexed { batchIndex, chunk ->
                    ensureActive()
                    val split = cachedStartupBatch(chunk, batchIndex == 0 && !guarded,
                        ready = { hasCurrentCachedRequest(it) && normalReplacement(it) == null },
                        key = { it.fileName })
                    if (split != null) {
                        val firstResult = prepareAudioRequestWithResult(split.first, guarded, generation)
                            ?: run {
                                if (!guarded) enqueueNormalPrefix(listOf(split.first),emptyMap())
                                return@execute
                            }
                        enqueue(listOf(split.first), mapOf(split.first.index to firstResult), "readyObserved")
                        val prepared = prepareAudioRequestsWithResults(
                            split.remainingToPrepare, pauseOnFailure = guarded, generation = generation,
                            allowPartial = !guarded
                        ) ?: return@execute
                        val ordered = split.remaining.mapNotNull { request ->
                            val result = if (request.fileName == split.first.fileName) firstResult else prepared[request.index]
                            result?.let { request.index to it }
                        }.toMap()
                        if (!guarded) {
                            if (!enqueueNormalPrefix(split.remaining, ordered)) return@execute
                        } else enqueue(split.remaining, ordered)
                    } else {
                        val local = chunk.first().offlinePolicy.localOnly
                        val prepared = prepareAudioRequestsWithResults(
                            chunk, pauseOnFailure = false, generation = generation, allowPartial = !guarded
                        ) ?: run {
                            if (capture != null) {
                                val failed = chunk.first().index
                                launch(Main) {
                                    if (!guardedCaptureCurrent(capture)) return@launch
                                    capture.unavailableCue = failed
                                    val reason = capture.failureReason
                                        ?: if (local) NoLocalVoiceException().message.orEmpty() else AutoCueUnconfirmed().message.orEmpty()
                                    if (!appendOnly && failed == startCueIndex)
                                        pauseGuardedAtCue(failed, reason)
                                    else resumeWaitingCue(generation)
                                }
                            }
                            return@execute
                        }
                        if (!guarded) {
                            if (!enqueueNormalPrefix(chunk,prepared,if (batchIndex == 0) "normalBatch" else null))
                                return@execute
                        } else enqueue(chunk, prepared, if (batchIndex == 0) "normalBatch" else null)
                    }
                }
                if (capture?.unavailableCue != null ||
                    capture != null && !guardedCaptureCurrent(capture) ||
                    requests.firstOrNull()?.offlinePolicy?.mode == ReadAloudOfflinePolicy.Mode.AUTO) return@execute
                createAudioPrefetchState(generation, fileMode = true)?.let { state ->
                    audioPrefetchState = state
                    preDownloadAudios(httpTts, state)
                }
            }
        }.onError {
            if (!queueEpoch.isCurrent(generation) || capture != null && !guardedCaptureCurrent(capture)) return@onError
            if (it is StaleFilePluginSynthesisException) {
                lifecycleScope.launch(Main) { if (queueEpoch.isCurrent(generation)) pauseRetiredFileRoute() }
                return@onError
            }
            if (it is NoLocalVoiceException) {
                lifecycleScope.launch(Main) {
                    if (capture != null) {
                        if (!guardedCaptureCurrent(capture)) return@launch
                        capture.unavailableCue = startCueIndex
                        if (appendOnly) resumeWaitingCue(generation)
                        else pauseGuardedAtCue(startCueIndex, NoLocalVoiceException().message.orEmpty())
                    } else if (queueEpoch.isCurrent(generation)) pauseNoLocalVoice()
                }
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
        if (currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL) return
        val state = audioPrefetchState ?: return
        if (!state.fileMode || useStreamingAudio() ||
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
        if (!useStreamingAudio()) { downloadAndPlayAudios(startCueIndex, appendOnly); return }
        val generation = synchronized(queueEpoch) { queueEpoch.next() }
        normalFailure = null
        revokeGuardedBodies()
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
                        offlinePolicy = request.offlinePolicy,
                        normalOwner = request.normalOwner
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
                                                  plannedRoutes: List<SpeechRoute?>,
                                                  defaultRoute: SpeechRoute? = ReadAloud.speechRoute): List<OfflineLocalRoute> {
        if (!snapshot.localOnly && snapshot.mode != ReadAloudOfflinePolicy.Mode.NORMAL) return emptyList()
        // NORMAL calls this only on a bounded verified-local fallback, not at
        // ordinary plan build or speculative next-chapter preparation.
        // The existing APK manager resolves providers again at actual synthesis.
        // Until it can carry an immutable local capability admission/receipt, it
        // cannot prove the selected offline pack remains the dispatched provider.
        // Only exact local Android system voices enter the enforced offline lane.
        val explicitEngine = defaultRoute?.takeIf { it.engineType == SpeechRoute.ENGINE_SYSTEM }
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
                                        candidates: List<OfflineLocalRoute>,
                                        exclusions: Set<ReadAloudOfflinePolicy.RouteIdentity> = emptySet(),
                                        bookKey: String = ReadBook.book?.characterBookKey().orEmpty()): OfflineLocalRoute {
        val desired = ReadAloudOfflinePolicy.Desired(desiredIdentity(planned),
            roleKey = "$bookKey|" +
                offlineRoleKey(speechItem),
            localeTag = locale)
        val choice = ReadAloudOfflinePolicy.resolve(snapshot, desired, candidates.map { it.candidate }, exclusions)
            as? ReadAloudOfflinePolicy.Selection.UseLocal ?: throw NoLocalVoiceException()
        return candidates.first { it.candidate == choice.candidate }
    }

    private fun requireRequestPolicy(request: SpeakAudioRequest, effectiveRoute: SpeechRoute? = request.route) {
        withCurrentOfflinePolicy(request.offlinePolicy) { Unit }
        if (request.normalLocalFallback) {
            val local = request.localCandidate ?: throw NormalNoSubstitute()
            val route = effectiveRoute ?: throw NormalNoSubstitute()
            if (desiredIdentity(route) != local.identity ||
                !normalLocalCurrent(OfflineLocalRoute(route, local))) throw NormalNoSubstitute()
            return
        }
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
        if (request.normalOwner != null && !request.normalLocalFallback &&
            request.speakText.isNotEmpty() && !normalSourceCurrent(request))
            throw OfflineReadAloudPolicyChangedException()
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
        generation: Long,
        capture: GuardedPlanCapture? = null
    ): List<SpeakAudioRequest> {
        val snapshot = capture?.policy ?: currentOfflinePolicy()
        if (capture == null && snapshot.mode != ReadAloudOfflinePolicy.Mode.NORMAL)
            throw OfflineReadAloudPolicyChangedException()
        if (capture != null && !guardedCaptureCurrent(capture)) throw OfflineReadAloudPolicyChangedException()
        val contents = capture?.content ?: contentList
        val items = capture?.items ?: speechItems
        val chapter = capture?.chapter ?: textChapter
        val defaultRoute = if (capture != null) capture.defaultRoute else ReadAloud.speechRoute
        val bookKey = capture?.bookKey ?: ReadBook.book?.characterBookKey().orEmpty()
        fun routeAt(index: Int): SpeechRoute? =
            if (capture != null) capture.plannedRoutes.getOrNull(index) else speechRouteForIndex(index)
        val chapterLanguage = chapterLocale(contents.asSequence())
        val localRoutes = if (snapshot.localOnly)
            collectOfflineLocalRoutes(snapshot, capture?.plannedRoutes ?: speechRoutes, defaultRoute) else emptyList()
        if (capture != null && !guardedCaptureCurrent(capture)) throw OfflineReadAloudPolicyChangedException()
        val httpById = appDb.httpTTSDao.all.associateBy { it.id }
        val firstCueByRole = if (snapshot.localOnly)
            contents.indices.groupBy { offlineRoleKey(items.getOrNull(it)) }.mapValues { it.value.first() }
        else emptyMap()
        val localByRole = mutableMapOf<String, OfflineLocalRoute>()
        val narratorVoice = if (snapshot.localOnly) runCatching {
            val narratorIndex = firstCueByRole["narrator"]
            chooseOfflineLocalRoute(snapshot,
                narratorIndex?.let(::routeAt) ?: defaultRoute,
                null, chapterLanguage, localRoutes, bookKey = bookKey)
        }.getOrNull() else null
        val result = mutableListOf<SpeakAudioRequest>()
        for (index in startCueIndex until contents.size) {
            if (capture != null && !guardedCaptureCurrent(capture)) throw OfflineReadAloudPolicyChangedException()
            val content = contents[index]
            val offset = if (capture != null) capture.startOffset.takeIf { index == capture.currentIndex } ?: 0
                else paragraphStartPos.takeIf { index == nowSpeak } ?: 0
            val text = content.substring(offset.coerceIn(0, content.length))
            val plannedRoute = routeAt(index)
            val choice = if (snapshot.localOnly) try {
                val roleKey = offlineRoleKey(items.getOrNull(index))
                localByRole.getOrPut(roleKey) {
                    val representative = firstCueByRole[roleKey] ?: index
                    chooseOfflineLocalRoute(snapshot, routeAt(representative),
                        items.getOrNull(representative), chapterLanguage, localRoutes, bookKey = bookKey)
                }
            } catch (_: NoLocalVoiceException) {
                if (capture == null) throw NoLocalVoiceException()
                if (!guardedCaptureCurrent(capture)) throw OfflineReadAloudPolicyChangedException()
                capture.unavailableCue = index
                break
            } else null
            val (playableRoute, isFallback) = if (choice != null)
                choice.route to (desiredIdentity(plannedRoute) != choice.candidate.identity)
            else if (snapshot.mode == ReadAloudOfflinePolicy.Mode.AUTO)
                plannedRoute?.takeIf { it.engineType != SpeechRoute.ENGINE_PLUGIN &&
                    it.isConfigured && SpeechRouteAvailability.isPlayable(it, httpById) } to false
            else resolveInitialPlayableRoute(plannedRoute, httpById)
            val routeHttpTts = httpTtsForRoute(httpTts, playableRoute)
            result += buildAudioRequest(
                index = index,
                text = text,
                chapter = chapter,
                plannedRoute = plannedRoute,
                route = playableRoute,
                isFallback = isFallback,
                speechItem = items.getOrNull(index),
                httpTts = routeHttpTts,
                offlinePolicy = snapshot, localChoice = choice,
                localNarratorChoice = if (choice != null && narratorVoice?.candidate?.identity == choice.candidate.identity)
                    runCatching { chooseOfflineLocalRoute(snapshot, defaultRoute, null,
                        chapterLanguage, localRoutes, setOf(choice.candidate.identity), bookKey) }.getOrNull()
                    else narratorVoice,
                guardedOwner = capture?.let { GuardedReadAloudCue(it.generation, it.session, it.chapter,
                        index, content, it.policy.epoch) },
                guardedPlan = capture,
                logicalChapterPosition = (capture?.cues ?: readAloudCues).getOrNull(index)?.chapterPosition
                    ?.plus(offset.coerceIn(0, content.length)),
                normalOwner = if (snapshot.mode == ReadAloudOfflinePolicy.Mode.NORMAL && chapter != null)
                    NormalOwner(NormalRouteRuntimeHealth.Scope(chapter.chapter.bookUrl, chapter, currentReadAloudSessionId, snapshot.epoch),
                        generation, chapter, index, content, false, readAloudPlanKey) else null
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
        val localRoutes = if (snapshot.localOnly)
            collectOfflineLocalRoutes(snapshot, nextPlan.plan.routes) else emptyList()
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
                offlinePolicy = snapshot, localChoice = choice,
                logicalChapterPosition = cue.chapterPosition,
                normalOwner = if (snapshot.mode == ReadAloudOfflinePolicy.Mode.NORMAL)
                    NormalOwner(NormalRouteRuntimeHealth.Scope(nextPlan.chapter.chapter.bookUrl, nextPlan.chapter,
                        currentReadAloudSessionId, snapshot.epoch), queueEpoch.current(), nextPlan.chapter,
                        index, cue.text, true, readAloudPlanKey) else null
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
        // Retain the original identity even when it is unavailable. Runtime
        // admission may choose one verified local substitute without expanding
        // the user's candidate pool or altering an existing binding.
        return plannedRoute to false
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
        localChoice: OfflineLocalRoute? = null,
        localNarratorChoice: OfflineLocalRoute? = null,
        guardedOwner: GuardedReadAloudCue? = null,
        guardedPlan: GuardedPlanCapture? = null,
        logicalChapterPosition: Int? = null,
        normalOwner: NormalOwner? = null
    ): SpeakAudioRequest {
        val speakText = text.replace(AppPattern.notReadAloudRegex, "")
        if (speakText.isEmpty()) {
            AppLog.put("阅读段落内容为空，使用无声音频代替。\n朗读文本：$text")
        }
        val fence = if (normalOwner != null && !SpeechRouteAvailability.isPlayable(route)) null
            else FilePluginPlaybackFence.capture(route)
        val plan = ratePlanFor(route, httpTts)
        val normalSource = normalOwner?.let { normalSourceKey(route, httpTts, fence) }
        return SpeakAudioRequest(
            index = index,
            text = text,
            speakText = speakText,
            fileName = md5SpeakFileName(text, chapter, route, httpTts, plan, fence, localChoice?.candidate?.cacheRevision,
                guardedAuto = offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO && !offlinePolicy.localOnly,
                normalAccountRevision = normalOwner?.let { normalHttpAccountRevision(httpTts) }),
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
            localPermit = localChoice?.let { ReadAloudOfflinePolicy.admit(offlinePolicy, it.candidate) ?: throw NoLocalVoiceException() },
            localNarratorChoice = localNarratorChoice,
            guardedOwner = guardedOwner,
            guardedPlan = guardedPlan,
            logicalChapterPosition = logicalChapterPosition,
            normalOwner = normalOwner,
            normalSource = normalSource,
            normalTicket = if (normalOwner != null && logicalChapterPosition != null && chapter != null)
                NormalCueAttempts.Ticket(chapter.chapter.bookUrl, chapter.chapter.url, chapter.chapter.index,
                    logicalChapterPosition, text.length) else null
        )
    }

    private fun normalHttpAccountRevision(source: HttpTTS?): String? {
        val http = source ?: return null
        val saved = http.getLoginInfo()
        if (http.loginUrl.isNullOrBlank() && saved.isNullOrBlank()) return null
        // Local digest only; never retain credentials in a health/cache key or log.
        return MD5Utils.md5Encode(saved.orEmpty())
    }

    private fun normalSourceKey(route: SpeechRoute?, source: HttpTTS?,
                                fence: FilePluginPlaybackFence?): NormalRouteRuntimeHealth.RouteKey? {
        val value = route?.takeIf { it.isConfigured } ?: return null
        val config = when (value.engineType) {
            SpeechRoute.ENGINE_HTTP -> {
                val http = source ?: return null
                if (http.id.toString() != value.engineValue) return null
                val loginRevision = normalHttpAccountRevision(http).orEmpty()
                "${TtsEngineMetadataStore.configSignature(http)}|${http.lastUpdateTime}|$loginRevision"
            }
            SpeechRoute.ENGINE_PLUGIN -> {
                if (TtsPluginManager.isFileEngineCode(value.engineValue)) {
                    fence?.let { "${it.cacheKeyPrefix}|${it.publicationEpoch}" } ?: return null
                } else TtsPluginManager.cacheFingerprint(value.engineValue, value.toneID)
            }
            SpeechRoute.ENGINE_SYSTEM -> systemPackageRevision(resolveSystemTtsEngine(value.engineValue).orEmpty()).orEmpty()
            else -> return null
        }
        val engine = if (value.engineType == SpeechRoute.ENGINE_SYSTEM)
            resolveSystemTtsEngine(value.engineValue).orEmpty() else value.engineValue
        return NormalRouteRuntimeHealth.RouteKey(value.engineType, engine,
            value.toneID.ifBlank { value.speakerName }, config, value.emotionTag, value.emotionName)
    }

    private fun normalOwnerCurrent(request: SpeakAudioRequest): Boolean {
        val owner = request.normalOwner ?: return false
        if (!queueEpoch.isCurrent(owner.generation) || owner.scope.session != currentReadAloudSessionId ||
            ReadBook.book?.bookUrl != owner.scope.book || owner.scope.epoch !== request.offlinePolicy.epoch ||
            !isCurrentOfflinePolicy(request.offlinePolicy) || owner.planKey != readAloudPlanKey) return false
        return if (owner.prefetch) ReadBook.nextTextChapter === owner.chapter
        else textChapter === owner.chapter && contentList.getOrNull(owner.cue) == owner.fullText
    }

    private fun normalSourceCurrent(request: SpeakAudioRequest): Boolean {
        val route = request.route ?: return false
        if (!normalOwnerCurrent(request) || !SpeechRouteAvailability.isPlayable(route) ||
            request.fileFence?.isCurrent() == false) return false
        val source = httpTtsForRoute(ReadAloud.httpTTS, route)
        return request.normalSource != null && request.normalSource == normalSourceKey(route, source, request.fileFence)
    }

    private fun claimNormalAttempt(request: SpeakAudioRequest, ownerCurrent: () -> Boolean) {
        if (!ownerCurrent() || !normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException()
        val ticket = request.normalTicket ?: throw NormalCueUnconfirmed()
        if (!normalAttempts.claim(ticket)) throw NormalCueUnconfirmed()
    }

    private fun normalReplacement(request: SpeakAudioRequest): OfflineLocalRoute? {
        val owner = request.normalOwner ?: return null
        val source = request.normalSource ?: return null
        // Prefetch must not inherit or mutate the current chapter's substitution.
        if (owner.prefetch || !normalOwnerCurrent(request) || !normalSourceCurrent(request)) return null
        return normalHealth.replacement(owner.scope, source)?.takeIf { normalLocalCurrent(it) }
    }

    private fun normalLocalCurrent(local: OfflineLocalRoute): Boolean =
        runCatching { offlineSystemRouteAllowed(local.route) &&
            systemPackageRevision(local.route.engineValue) == local.candidate.cacheRevision &&
            SpeechRouteAvailability.isPlayable(local.route) }.getOrDefault(false)

    private fun normalFailureKind(error: Throwable?, request: SpeakAudioRequest): NormalRouteRuntimeHealth.Failure? {
        if (error == null || request.normalTicket?.invoked != true) return null
        val causes = generateSequence(error) { it.cause }.take(16).toList()
        if (causes.any { it is CancellationException || it is java.net.UnknownHostException ||
                it is ConnectException || it is javax.net.ssl.SSLException || it is NormalCueUnconfirmed }) return null
        val response = causes.filterIsInstance<HttpTtsRequestException>().firstOrNull()
        if (response != null && response.httpCode > 0) return when {
            response.httpCode == 401 -> NormalRouteRuntimeHealth.Failure.AUTH_OR_CONFIG
            response.probeStatus == HttpTtsProbeStatus.TRANSIENT_FAILURE -> NormalRouteRuntimeHealth.Failure.TRANSIENT
            else -> NormalRouteRuntimeHealth.Failure.PROVIDER_UNAVAILABLE
        }
        // A typed SDK engine failure after its actual entry is local provider
        // evidence; do not infer network contact, billing or authorization.
        val plugin = causes.filterIsInstance<TtsPluginException>().firstOrNull()
        return if (request.route?.engineType == SpeechRoute.ENGINE_PLUGIN && plugin?.retryable == true)
            NormalRouteRuntimeHealth.Failure.TRANSIENT else null
    }

    private suspend fun normalLocalReplacement(
        request: SpeakAudioRequest, ownerCurrent: () -> Boolean, failure: Throwable?,
        preferred: OfflineLocalRoute? = null, prefetch: Boolean = false
    ): SynthesisResult {
        if (prefetch || request.normalOwner?.prefetch != false || !AppConfig.aiReadAloudRoleEnabled)
            return SynthesisResult(false, failure ?: NormalNoSubstitute())
        if (!ownerCurrent() || !normalOwnerCurrent(request)) throw OfflineReadAloudPolicyChangedException()
        val selected = preferred?.takeIf(::normalLocalCurrent) ?: normalLocalDiscoveryGate.withLock {
            if (!ownerCurrent() || !normalOwnerCurrent(request)) throw OfflineReadAloudPolicyChangedException()
            normalReplacement(request) ?: collectOfflineLocalRoutes(request.offlinePolicy,
                listOf(request.plannedRoute), ReadAloud.speechRoute)
                .filter { normalLocalCurrent(it) && desiredIdentity(request.route) != it.candidate.identity }
                .filter { local -> chapterLocale(contentList.asSequence())?.let { lang ->
                    local.candidate.localeTag?.substringBefore('-') == lang.substringBefore('-')
                } ?: true }
                .sortedWith(compareByDescending<OfflineLocalRoute> {
                    desiredIdentity(ReadAloud.speechRoute) == it.candidate.identity
                }.thenBy { it.route.engineValue }.thenBy { it.route.toneID }).firstOrNull()
        } ?: return SynthesisResult(false, failure ?: NormalNoSubstitute())
        val route = selected.route
        val plan = ratePlanFor(route, null, request.ratePlan)
        val fileName = md5SpeakFileName(request.text, request.chapter, route, null, plan,
            localVoiceRevision = selected.candidate.cacheRevision)
        val actual = request.copy(route=route, httpTts=null, ratePlan=plan, fileName=fileName,
            fileFence=null, localCandidate=selected.candidate, localPermit=null, isFallback=true, normalLocalFallback=true)
        fun current() = ownerCurrent() && normalOwnerCurrent(request) && normalLocalCurrent(selected)
        if (!current()) throw OfflineReadAloudPolicyChangedException()
        val result = if (VerifiedLocalPcmWav.valid(getSpeakFileAsMd5(fileName))) true
            else synthesizeSystemSpeakFile(fileName, request.speakText, route, plan, actual, ::current)
        if (!result || !current()) return SynthesisResult(false, failure ?: NormalNoSubstitute())
        val owner = request.normalOwner
        val source = request.normalSource
        val kind = normalFailureKind(failure, request)
        if (owner != null && source != null && kind != null && normalSourceCurrent(request)) {
            // Only an actual reached cue can update health; no error from
            // future/preloaded material may change the current speaker.
            val live = current()
            synchronized(queueEpoch) {
                normalHealth.record(owner.scope, source, kind, selected,
                    reached = nowSpeak == request.index && !pause,
                    current = live && queueEpoch.isCurrent(owner.generation) &&
                        currentReadAloudSessionId == owner.scope.session && textChapter === owner.chapter)
            }
        }
        AppLog.putDebug("TTS 当前片段使用本地备用音色；原配音未修改")
        return SynthesisResult(true, actualRoute=route, actualFileName=fileName,
            isFallback=true, actualRatePlan=plan, admittedRequest=actual)
    }

    private fun ratePlanFor(route: SpeechRoute?, source: HttpTTS?, basis: CueRatePlan? = null): CueRatePlan =
        CueRatePlanner.resolve(route, source, basis?.globalRate ?: ((speechRatePercent + 5)/10).coerceIn(5,50),
            basis?.followingSystem ?: AppConfig.ttsFlowSys, globalRatePercent = basis?.globalRatePercent ?: speechRatePercent)

    private suspend fun prepareAudioRequestsWithResults(
        requests: List<SpeakAudioRequest>,
        pauseOnFailure: Boolean,
        generation: Long? = null,
        prefetchAllowed: ((SpeakAudioRequest) -> Boolean)? = null,
        allowPartial: Boolean = false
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
        if (!allOk && !allowPartial) return@coroutineScope null
        if (allowPartial) return@coroutineScope requests.mapNotNull { req ->
            resultByFile[req.fileName]?.let { req.index to it }
        }.toMap()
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
        fun current(): Boolean = ownerCurrent() && isCurrentOfflinePolicy(request.offlinePolicy) &&
            (request.normalOwner == null || normalOwnerCurrent(request)) &&
            (generation == null || queueEpoch.isCurrent(generation)) &&
            (request.guardedOwner == null || guardedRequestCurrent(request))
        if (!current()) return null
        if (!requestPolicyCurrent(request) && !request.offlinePolicy.localOnly) {
            if (pauseOnFailure) withContext(Main) { if (current()) pauseNoLocalVoice() }
            return null
        }
        if (request.offlinePolicy.localOnly) {
            return try {
                prepareGuardedLocal(request, prefetch, ::current)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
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
        if (hasCurrentCachedRequest(request) && normalReplacement(request) == null) {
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
                // A failed speech request is never a successful silent cache.
                if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
                    if (pauseOnFailure && generation != null && nowSpeak == request.index)
                        withContext(Main) { if (current()) pauseNormalAtCue(request.index,
                            result.error?.let { if (it is NormalCueUnconfirmed) it.message else null }
                                ?: NormalNoSubstitute().message.orEmpty()) }
                    return null
                }
                if (!effects.permitErrorSilence) return null
                result.error?.let { throw it }
                // An imported engine miss must not become a successful silent cache entry.
                if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO) throw AutoCueUnconfirmed()
                if (request.fileFence != null || request.offlinePolicy.localOnly) throw NoLocalVoiceException()
                createSilentSound(request.fileName, ownerCurrent = ::current, request = request)
                SynthesisResult(
                    success = true,
                    actualRoute = request.route,
                    actualFileName = request.fileName,
                    isFallback = request.isFallback
                )
            } else {
                if (effects.learnLoudness && !request.offlinePolicy.localOnly)
                    learnSpeakerLoudness(result.admittedRequest ?: request)
                result
            }
        }.getOrElse { throwable ->
            if (throwable is CancellationException && throwable !is StaleFilePluginSynthesisException) throw throwable
            currentCoroutineContext().ensureActive()
            if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO && generation != null && current())
                request.guardedPlan?.failureReason = when (throwable) {
                    is HttpTtsGuardUnsupportedException, is GuardedAutoSourceUnsupported,
                    is AutoCueUnconfirmed -> throwable.message.orEmpty()
                    else -> AutoCueUnconfirmed().message.orEmpty()
                }
            if (pauseOnFailure) withContext(Main) {
                if (generation == null || queueEpoch.isCurrent(generation)) {
                    when {
                        throwable is StaleFilePluginSynthesisException -> pauseRetiredFileRoute()
                        request.offlinePolicy.localOnly -> pauseNoLocalVoice()
                        throwable is HttpTtsGuardUnsupportedException -> pauseUnsupportedAutoSource(throwable)
                        request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL -> {
                            if (nowSpeak == request.index) pauseNormalAtCue(request.index,
                                (throwable as? NormalCueUnconfirmed)?.message ?: NormalNoSubstitute().message.orEmpty())
                        }
                        else -> pauseReadAloud()
                    }
                }
            }
            null
        }
    }

    private fun guardedRequestCurrent(request: SpeakAudioRequest): Boolean {
        val owner = request.guardedOwner ?: return false
        val capture = request.guardedPlan ?: return false
        if (!guardedCaptureCurrent(capture)) return false
        return owner.owns(queueEpoch.current(), currentReadAloudSessionId, textChapter,
            request.index, contentList.getOrNull(request.index), currentOfflinePolicy().epoch)
    }

    private suspend fun prepareGuardedLocal(
        primary: SpeakAudioRequest, prefetch: Boolean, ownerCurrent: () -> Boolean, skipPrimary: Boolean = false
    ): SynthesisResult? {
        suspend fun attempt(request: SpeakAudioRequest): SynthesisResult? {
            if (!ownerCurrent() || !isCurrentOfflinePolicy(request.offlinePolicy) ||
                (!prefetch && !guardedRequestCurrent(request))) return null
            if (!requestPolicyCurrent(request) || request.route?.engineType != SpeechRoute.ENGINE_SYSTEM) return null
            val route = request.route ?: return null
            return try {
                val ready = hasCurrentCachedRequest(request)
                val success = if (ready) true else if (request.speakText.isEmpty()) {
                    // Intentional non-speech cue only; never substitute silence for failed speech.
                    createSilentSound(request.fileName, ownerCurrent = ownerCurrent, request = request)
                    true
                } else synthesizeSystemSpeakFile(request.fileName, request.speakText, route,
                    request.ratePlan, request, ownerCurrent)
                if (!success || !ownerCurrent() || !requestPolicyCurrent(request) ||
                    (!prefetch && !guardedRequestCurrent(request)) ||
                    request.speakText.isNotEmpty() && !VerifiedLocalPcmWav.valid(getSpeakFileAsMd5(request.fileName))) return null
                SynthesisResult(true, actualRoute = route, actualFileName = request.fileName,
                    isFallback = request.isFallback, actualRatePlan = request.ratePlan,
                    admittedRequest = request)
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
        }
        val identity = primary.localCandidate?.identity
        val roleKey = if (identity != null && primary.guardedOwner != null)
            RoleFallbackKey(primary.guardedOwner.generation, offlineRoleKey(primary.speechItem), identity) else null
        fun alternativeRequest(narrator: OfflineLocalRoute): SpeakAudioRequest? {
            if (narrator.candidate.identity == identity) return null
            val permit = ReadAloudOfflinePolicy.admit(primary.offlinePolicy, narrator.candidate) ?: return null
            val rate = ratePlanFor(narrator.route, null, primary.ratePlan)
            return primary.copy(route = narrator.route, httpTts = null,
                fileName = md5SpeakFileName(primary.text, primary.chapter, narrator.route, null,
                    rate, localVoiceRevision = narrator.candidate.cacheRevision),
                isFallback = true, ratePlan = rate, fileFence = null,
                localCandidate = narrator.candidate, localPermit = permit, localNarratorChoice = null)
        }
        // Subsequent cues of the same role keep the known temporary narrator
        // for this queue. Never ping-pong back to the failed B automatically.
        roleKey?.let { key -> localRoleFallbacks[key] }?.let { narrator ->
            return alternativeRequest(narrator)?.let { attempt(it) }
        }
        if (!skipPrimary) attempt(primary)?.let { return it }
        // One bounded narrator attempt only; separate immutable A admission.
        if (prefetch || !ownerCurrent() || !guardedRequestCurrent(primary)) return null
        val narrator = primary.localNarratorChoice ?: return null
        val alternative = alternativeRequest(narrator) ?: return null
        val result = attempt(alternative)
        if (result != null && roleKey != null && ownerCurrent()) localRoleFallbacks[roleKey] = narrator
        return result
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
        if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
            return normalRouteGates[(request.normalSource?.hashCode() ?: 0).ushr(1) % normalRouteGates.size].withLock {
                if (!ownerCurrent() || !normalOwnerCurrent(request)) throw OfflineReadAloudPolicyChangedException()
                normalReplacement(request)?.let { return@withLock normalLocalReplacement(request, ownerCurrent, null, it, prefetch) }
                val route = request.route
                val result = if (route != null && normalSourceCurrent(request)) {
                    synthesizeToSpeakFile(request.fileName, request.speakText, route, request.httpTts,
                        request.ratePlan, request.fileFence, ownerCurrent, request)
                } else SynthesisResult(false, NormalNoSubstitute())
                if (!ownerCurrent() || !normalOwnerCurrent(request)) throw OfflineReadAloudPolicyChangedException()
                if (result.success) {
                    if (!normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException()
                    // Exact materialized cache is reusable, but a provider
                    // ticket remains consumed until an explicit replay.
                    request.normalSource?.let { request.normalOwner?.scope?.let { scope -> normalHealth.recovered(scope,it) } }
                    result.copy(actualRoute=route, actualFileName=request.fileName, isFallback=request.isFallback,
                        actualRatePlan=request.ratePlan, fileFence=request.fileFence)
                } else normalLocalReplacement(request, ownerCurrent, result.error, prefetch=prefetch)
            }
        }
        if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO &&
            request.plannedRoute?.engineType == SpeechRoute.ENGINE_PLUGIN)
            return SynthesisResult(false, GuardedAutoSourceUnsupported())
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
        return primary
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
            if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO &&
                route?.engineType == SpeechRoute.ENGINE_PLUGIN) throw GuardedAutoSourceUnsupported()
            if (fileFence != null) {
                check(route == fileFence.route)
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName), whileCurrent = { action ->
                    publishAudio(request, route, ownerCurrent, fileFence, action)
                }) { temp ->
                    requireRequestPolicy(request, route)
                    if (!ownerCurrent()) throw CancellationException("朗读队列已变化")
                    val bytes = if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL)
                        normalFilePluginBytes(fileFence, speakText, plan, request, ownerCurrent)
                    else fileFence.synthesizeBytes(speakText, plan.speechRate,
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
                        resolvedSpeed = plan.pluginRate,
                        maxAttempts = if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) 1 else 3,
                        beforeProviderAttempt = if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL)
                            { { claimNormalAttempt(request, ownerCurrent) } } else null
                    )
                }
            } else if (route?.engineType == SpeechRoute.ENGINE_SYSTEM || httpTts == null) {
                synthesizeSystemSpeakFile(fileName, speakText, route ?: defaultSystemRoute(), plan, request, ownerCurrent)
            } else {
                AtomicSpeakCache.writeFenced(getSpeakFileAsMd5(fileName),
                    whileCurrent = { action -> publishAudio(request, route, ownerCurrent, null, action) }) { temp ->
                    val input = getSpeakStream(httpTts, speakText, route, plan, request)
                        ?: return@writeFenced false
                    input.use { source -> temp.outputStream().use { output ->
                        if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO) {
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (!ownerCurrent() || !guardedRequestCurrent(request))
                                    throw OfflineReadAloudPolicyChangedException()
                                val size = source.read(buffer)
                                currentCoroutineContext().ensureActive()
                                if (!ownerCurrent() || !guardedRequestCurrent(request))
                                    throw OfflineReadAloudPolicyChangedException()
                                if (size < 0) break
                                if (size > 0) output.write(buffer, 0, size)
                            }
                        } else source.copyTo(output)
                    } }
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
        request: SpeakAudioRequest, tag: MediaCueTag?
    ): DataSource.Factory = DataSource.Factory {
        InputStreamDataSource {
            // This factory is NORMAL streaming only. Old Media3 spans have no
            // actual-route receipt proving they are not historic fallback audio.
            // Preserve those files; use exact owned materialized cache keys here.
            runBlocking(lifecycleScope.coroutineContext[Job]!!) {
                try {
                    openNormalStream(request, tag)
                } catch (failure: Throwable) {
                    if (failure !is CancellationException) noteNormalStreamFailure(request, tag, failure)
                    throw failure
                }
            }
        }
    }

    private fun noteNormalStreamFailure(request: SpeakAudioRequest, tag: MediaCueTag?, failure: Throwable) {
        lifecycleScope.launch(Main) {
            if (!normalOwnerCurrent(request)) return@launch
            val message = (failure as? NormalCueUnconfirmed)?.message
                ?: NormalNoSubstitute().message.orEmpty()
            // Only a live current media item may pause immediately.
            if (tag != null && mediaCueTag(exoPlayer.currentMediaItem) === tag)
                pauseNormalAtCue(request.index, message)
            else recordNormalFailure(request.normalOwner!!.generation, request.index, message)
        }
    }

    private fun recordActualStreamRoute(cueIndex: Int, tag: MediaCueTag?, actualRoute: SpeechRoute?,
                                        isFallback: Boolean, plan: CueRatePlan,
                                        fence: FilePluginPlaybackFence? = null) {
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

    private suspend fun openNormalStream(request: SpeakAudioRequest, tag: MediaCueTag?): InputStream =
        normalRouteGates[(request.normalSource?.hashCode() ?: 0).ushr(1) % normalRouteGates.size].withLock {
            fun current() = normalOwnerCurrent(request)
            if (!current()) throw OfflineReadAloudPolicyChangedException()
            requireRequestPolicy(request)
            fun attribute(route: SpeechRoute?, fallback: Boolean, rate: CueRatePlan, fence: FilePluginPlaybackFence? = null) =
                recordActualStreamRoute(request.index,tag,route,fallback,rate,fence)
            suspend fun fallback(error: Throwable?, saved: OfflineLocalRoute? = null): InputStream {
                val result = normalLocalReplacement(request, ::current,error,saved)
                if (!result.success) throw result.error ?: NormalNoSubstitute()
                val actual = result.admittedRequest ?: throw NormalNoSubstitute()
                if (!current()) throw OfflineReadAloudPolicyChangedException()
                requireRequestPolicy(actual)
                val input = VerifiedLocalPcmWav.open(getSpeakFileAsMd5(actual.fileName))
                attribute(actual.route,true,actual.ratePlan)
                return input
            }
            if (request.speakText.isEmpty()) return@withLock resources.openRawResource(R.raw.silent_sound)
            normalReplacement(request)?.let { return@withLock fallback(null,it) }
            if (hasCurrentCachedRequest(request) && normalSourceCurrent(request)) {
                val file = getSpeakFileAsMd5(request.fileName)
                val input = request.fileFence?.whileCurrent { file.inputStream() } ?: file.inputStream()
                attribute(request.route,request.isFallback,request.ratePlan,request.fileFence)
                return@withLock input
            }
            val route = request.route
            if (route == null || !normalSourceCurrent(request)) return@withLock fallback(NormalNoSubstitute())
            val primary = try {
                when (route.engineType) {
                    SpeechRoute.ENGINE_PLUGIN ->
                        pluginStream(route, request.fileFence, request.speakText, request.ratePlan, request)
                    SpeechRoute.ENGINE_SYSTEM -> {
                        if (!synthesizeSystemSpeakFile(request.fileName,request.speakText,route,request.ratePlan,request,::current))
                            throw NormalNoSubstitute()
                        getSpeakFileAsMd5(request.fileName).inputStream()
                    }
                    else -> getSpeakStream(request.httpTts ?: throw NormalNoSubstitute(),
                        request.speakText,route,request.ratePlan,request) ?: throw NormalNoSubstitute()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) { return@withLock fallback(failure) }
            try {
                if (!current() || !normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException()
                request.fileFence?.requireCurrent()
                attribute(route,request.isFallback,request.ratePlan,request.fileFence)
            } catch (failure: Throwable) { runCatching { primary.close() }; throw failure }
            // A completed stream response is known, whereas an interrupted
            // stream retains its possible-charge ticket and is never reopened automatically.
            object : InputStream() {
                private var delegate = primary
                private var emitted = false
                private var substituted = false
                private var closed = false
                private fun readOwned(singleByte: Boolean, action: (InputStream) -> Int): Int {
                    if (closed) throw java.io.IOException("音频流已关闭")
                    fun local(error: Throwable): Int {
                        if (emitted || substituted || error is CancellationException) throw error
                        substituted = true
                        runCatching { delegate.close() }
                        delegate = runBlocking(lifecycleScope.coroutineContext[Job]!!) {
                            normalRouteGates[(request.normalSource?.hashCode() ?: 0).ushr(1) % normalRouteGates.size].withLock {
                                fallback(error)
                            }
                        }
                        return action(delegate)
                    }
                    val n = try { action(delegate) } catch (error: Exception) { local(error) }
                    if (n < 0 && !emitted && !substituted) return local(NormalNoSubstitute())
                    if (n < 0 && !substituted) {
                        // EOF is not authoritative audible completion. Never
                        // refund the provider's range on this decoder input.
                        if (current()) request.normalSource?.let { request.normalOwner?.scope?.let { scope ->
                            normalHealth.recovered(scope,it)
                        } }
                    }
                    if (n >= 0 && (singleByte || n > 0)) emitted = true
                    return n
                }
                override fun read(): Int = readOwned(true) { it.read() }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    return readOwned(false) { it.read(buffer,offset,length) }
                }
                override fun close() { if (!closed) { closed = true; delegate.close() } }
            }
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
            offlinePolicy = request.offlinePolicy,
            normalOwner = request.normalOwner
        ).also { it.bindRoleCueReceiptForDisplay(roleReceiptForRequest(request)) }
        val builder = MediaItem.Builder().setUri(uri).setTag(tag)
        tag.guardedReceipt?.mediaId?.let { builder.setMediaId(it) }
        return builder.build()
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

    private suspend fun openGuardedHttpBody(
        httpTts: HttpTTS, text: String, route: SpeechRoute?, plan: CueRatePlan, request: SpeakAudioRequest
    ): InputStream {
        val lease = GuardedBodyCancellation()
        val responseRef = AtomicReference<Response?>(null)
        guardedBodies.add(lease)
        fun checkOwner() {
            try {
                requireOnlineReadAloud(request.offlinePolicy)
                if (lease.isRevoked() || !guardedRequestCurrent(request))
                    throw OfflineReadAloudPolicyChangedException()
            } catch (revoked: CancellationException) {
                runCatching { lease.revoke() }
                throw revoked
            }
        }
        // Job cancellation must close the *Call*, not just the await(headers)
        // continuation. The sibling watcher survives until the returned body
        // stream is closed by the consuming synthesis coroutine.
        val watcher = CoroutineScope(currentCoroutineContext()).launch(IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                runCatching { lease.revoke() }
                responseRef.getAndSet(null)?.let { runCatching { it.close() } }
                guardedBodies.remove(lease)
            }
        }
        try {
            checkOwner()
            val response = HttpTtsSingleRequestExecutor.executeSingle(
                httpTts = httpTts, speakText = text, speakSpeed = plan.speechRate, route = route,
                options = HttpTtsRequestOptions(readTimeoutMs = 300 * 1000L, allowWebSocket = false, dnsScope = DnsScope.MEDIA),
                readAloudRequestGuard = ::checkOwner,
                onGuardedCallCreated = { call ->
                    lease.attach { call.cancel() }
                    checkOwner()
                }
            )
            responseRef.set(response)
            currentCoroutineContext().ensureActive()
            checkOwner()
            return object : FilterInputStream(response.body.byteStream()) {
                override fun read(): Int { checkOwner(); return super.read().also { checkOwner() } }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    checkOwner()
                    return super.read(buffer, offset, length).also { checkOwner() }
                }
                override fun close() {
                    try { responseRef.getAndSet(null)?.close() }
                    finally { watcher.cancel(); guardedBodies.remove(lease) }
                }
            }
        } catch (failure: Throwable) {
            runCatching { lease.revoke() }
            watcher.cancel()
            responseRef.getAndSet(null)?.let { runCatching { it.close() } }
            guardedBodies.remove(lease)
            throw failure
        }
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String,
        route: SpeechRoute?,
        plan: CueRatePlan,
        request: SpeakAudioRequest
    ): InputStream? {
        val policy = request.offlinePolicy
        val guardedAuto = policy.mode == ReadAloudOfflinePolicy.Mode.AUTO
        if (guardedAuto) {
            requireOnlineReadAloud(policy)
            if (!guardedRequestCurrent(request)) throw OfflineReadAloudPolicyChangedException()
            val chapter = request.chapter ?: throw AutoCueUnconfirmed()
            val start = request.logicalChapterPosition ?: throw AutoCueUnconfirmed()
            if (!autoMayHaveDispatched.claim(chapter.chapter.bookUrl, chapter.chapter.url,
                    chapter.chapter.index, start, request.text.length)) throw AutoCueUnconfirmed()
        }
        if (guardedAuto) return openGuardedHttpBody(httpTts, speakText, route, plan, request)
        if (!normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException()
        val guard = { if (!normalSourceCurrent(request)) throw OfflineReadAloudPolicyChangedException() }
        val hasCustomScript = !httpTts.jsLib.isNullOrBlank() ||
            !httpTts.loginCheckJs.isNullOrBlank() &&
                !io.legado.app.help.readaloud.speech.NextEdgeVoiceCatalog.isExplicitVoice(httpTts, route?.toneID) ||
            httpTts.header.orEmpty().trimStart().let { it.startsWith("@js:", true) || it.startsWith("<js>", true) } ||
            AppPattern.JS_PATTERN.matcher(httpTts.url).find() || httpTts.url.trimStart().startsWith("ws", true)
        // Ordinary configured scripts/WebSocket retain their one legacy host
        // entry, but the host cannot certify internal script/provider wire
        // count. Static HTTP uses the existing one-wire guarded transport.
        suspend fun legacy() : Response {
            claimNormalAttempt(request) { normalOwnerCurrent(request) }
            return HttpTtsSingleRequestExecutor.executeSingle(httpTts, speakText, plan.speechRate, route,
                HttpTtsRequestOptions(300 * 1000L, allowWebSocket = true, dnsScope = DnsScope.MEDIA))
        }
        val response = if (hasCustomScript) legacy() else try {
            HttpTtsSingleRequestExecutor.executeSingle(httpTts, speakText, plan.speechRate, route,
                HttpTtsRequestOptions(300 * 1000L, allowWebSocket = false, dnsScope = DnsScope.MEDIA),
                readAloudRequestGuard = guard,
                onGuardedCallCreated = { claimNormalAttempt(request) { normalOwnerCurrent(request) } })
        } catch (unsupported: HttpTtsGuardUnsupportedException) {
            // Guarded AnalyzeUrl rejects scripts/webview before dispatch. A
            // compatibility handoff is permitted only before the first claim.
            if (request.normalTicket?.invoked == true) throw unsupported
            legacy()
        }
        try {
            currentCoroutineContext().ensureActive()
            guard()
            return response.body.byteStream()
        } catch (failure: Throwable) { response.close(); throw failure }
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

    private suspend fun normalFilePluginBytes(
        fence: FilePluginPlaybackFence, text: String, plan: CueRatePlan,
        request: SpeakAudioRequest, current: () -> Boolean
    ): ByteArray {
        fence.requireCurrent()
        val signal = io.legado.tts.plugin.api.TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause -> if (cause != null) signal.cancel() }
        return try {
            val receipt = withContext(IO) {
                TtsPluginManager.synthesizeToBytesWithReceipt(fence.route,text,plan.speechRate,
                    externalCancellation=signal,scope=TtsPluginManager.SCOPE_READ_ALOUD,
                    resolvedSpeed=plan.pluginRate,maxAttempts=1, expectedFileIdentity=fence.expected,
                    expectedFilePublicationEpoch=fence.publicationEpoch,
                    beforeProviderAttempt={ claimNormalAttempt(request,current) })
            }
            if (receipt.fileIdentity != fence.expected || receipt.filePublicationEpoch != fence.publicationEpoch)
                throw StaleFilePluginSynthesisException()
            currentCoroutineContext().ensureActive()
            fence.requireCurrent()
            receipt.bytes
        } finally { handle?.dispose() }
    }

    private suspend fun pluginStream(
        route: SpeechRoute, fence: FilePluginPlaybackFence?, text: String, plan: CueRatePlan,
        request: SpeakAudioRequest
    ): InputStream {
        requireRequestPolicy(request,route)
        if (request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
            if (fence != null) {
                val bytes = normalFilePluginBytes(fence,text,plan,request) { normalOwnerCurrent(request) }
                if (bytes.isEmpty()) throw NormalNoSubstitute()
                return fence.whileCurrent { java.io.ByteArrayInputStream(bytes) }
            }
            return TtsPluginManager.synthesizeToStreamSuspend(route,text,plan.speechRate,
                scope=TtsPluginManager.SCOPE_READ_ALOUD,resolvedSpeed=plan.pluginRate,
                maxAttempts=1,beforeProviderAttempt={ claimNormalAttempt(request) { normalOwnerCurrent(request) } })
        }
        return fence?.synthesizeStream(text, plan.speechRate,
            TtsPluginManager.SCOPE_READ_ALOUD, plan.pluginRate)
            ?: TtsPluginManager.synthesizeToStreamSuspend(route, text, plan.speechRate,
                scope = TtsPluginManager.SCOPE_READ_ALOUD, resolvedSpeed = plan.pluginRate)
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
            val guardedSystem = request.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL || request.normalLocalFallback
            val target = getSpeakFileAsMd5(fileName)
            val publish: (() -> Boolean) -> Boolean = { action -> publishAudio(request, route, ownerCurrent, null, action) }
            val producer: suspend (File) -> Boolean = produce@{ file ->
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
                if (withTimeout(if (guardedSystem) 8_000L else 20_000L) { initResult.await() } != TextToSpeech.SUCCESS) {
                    return@produce false
                }
                requireRequestPolicy(request, route)
                val selectedVoiceName: String?
                val selectedVoiceLocale: String?
                if (guardedSystem) {
                    if (request.offlinePolicy.localOnly || request.normalLocalFallback) {
                        val selected = request.localCandidate ?: throw NoLocalVoiceException()
                        selectedVoiceName = selected.identity.voiceId
                        selectedVoiceLocale = selected.localeTag
                    } else {
                        if (engine.isNullOrBlank() || !offlineSystemRouteAllowed(route))
                            throw GuardedAutoSourceUnsupported()
                        val voice = tts.voices.orEmpty().filter { it.name == route.toneID }.singleOrNull()
                            ?: throw GuardedAutoSourceUnsupported()
                        selectedVoiceName = voice.name
                        selectedVoiceLocale = voice.locale.toLanguageTag()
                    }
                    if (engine.isNullOrBlank() || selectedVoiceName.isNullOrBlank() ||
                        !ReadAloudOfflineVoiceEvidence.selectVerifiedSystemVoice(tts,
                            selectedVoiceName, selectedVoiceLocale.orEmpty())) {
                        if (request.offlinePolicy.localOnly) throw NoLocalVoiceException()
                        else throw GuardedAutoSourceUnsupported()
                    }
                } else {
                    if (route.toneID.isNotBlank()) {
                        val selected = tts.voices.orEmpty().singleOrNull { it.name == route.toneID }
                            ?: return@produce false
                        if (tts.setVoice(selected) != TextToSpeech.SUCCESS || tts.voice?.name != selected.name)
                            return@produce false
                    }
                    selectedVoiceName = null; selectedVoiceLocale = null
                }
                plan.systemRate?.let { tts.setSpeechRate(it) }
                val utteranceId = if (guardedSystem)
                    "mixed_local_${UUID.randomUUID()}" else "mixed_tts_$fileName"
                val expectedUtteranceId = utteranceId
                val done = CompletableDeferred<Boolean>()
                val listenerResult = tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        if (!guardedSystem || utteranceId == expectedUtteranceId) done.complete(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (!guardedSystem || utteranceId == expectedUtteranceId) done.complete(false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (!guardedSystem || utteranceId == expectedUtteranceId) done.complete(false)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (guardedSystem && utteranceId == expectedUtteranceId) done.complete(false)
                    }
                })
                if (guardedSystem && listenerResult != TextToSpeech.SUCCESS) return@produce false
                val params = Bundle()
                requireRequestPolicy(request, route)
                if (guardedSystem) {
                    // Read back exact voice immediately before admission; no Binder call
                    // for voice discovery under the policy publication lock.
                    val voice = tts.voice
                    if (!ownerCurrent() || voice == null || voice.name != selectedVoiceName ||
                        voice.locale.toLanguageTag() != selectedVoiceLocale || voice.isNetworkConnectionRequired ||
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in voice.features.orEmpty()) {
                        if (request.offlinePolicy.localOnly) throw NoLocalVoiceException()
                        else throw GuardedAutoSourceUnsupported()
                    }
                }
                // Android default/online voice may itself contact a provider.
                // A verified local fallback can never spend this cue's paid ticket.
                if (!guardedSystem && request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.NORMAL &&
                    tts.voice?.isNetworkConnectionRequired != false) claimNormalAttempt(request, ownerCurrent)
                val result = withCurrentOfflinePolicy(request.offlinePolicy) {
                    if ((guardedSystem || request.normalOwner != null) && !ownerCurrent())
                        throw OfflineReadAloudPolicyChangedException()
                    tts.synthesizeToFile(speakText, params, file, utteranceId)
                }
                if (if (guardedSystem) result != TextToSpeech.SUCCESS else result == TextToSpeech.ERROR) return@produce false
                val timeout = if (guardedSystem) (10_000L + 100L * speakText.length).coerceIn(12_000L, 40_000L) else 120_000L
                val completed = withTimeout(timeout) { done.await() }
                completed && if (guardedSystem) {
                    requireRequestPolicy(request, route)
                    ownerCurrent() && VerifiedLocalPcmWav.valid(file)
                } else file.exists() && file.length() > 0L
            } finally {
                withContext(NonCancellable + Main) {
                    tts.stop()
                    tts.shutdown()
                }
            }
            }
            if (guardedSystem) VerifiedLocalPcmWav.writeFenced(target, publish, producer)
            else AtomicSpeakCache.writeFenced(target, publish, producer)
        }.onFailure {
            if (it is TimeoutCancellationException && request.offlinePolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO &&
                !request.offlinePolicy.localOnly) {
                currentCoroutineContext().ensureActive()
                throw AutoCueUnconfirmed()
            }
            if (it is CancellationException || it is NoLocalVoiceException || it is GuardedAutoSourceUnsupported) throw it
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
        localVoiceRevision: String? = null,
        guardedAuto: Boolean = false,
        normalAccountRevision: String? = null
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
        val actualEngineKey = localVoiceRevision?.let { "$engineKey|localPcmV1=$it" }
            ?: if (guardedAuto) "$engineKey|guardedAutoV1"
                else normalAccountRevision?.let { "$engineKey|normalAccountV1=$it" } ?: engineKey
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
        if (request.normalOwner != null && !request.normalLocalFallback && !normalSourceCurrent(request)) return false
        if ((request.offlinePolicy.mode != ReadAloudOfflinePolicy.Mode.NORMAL || request.normalLocalFallback) &&
            request.route?.engineType == SpeechRoute.ENGINE_SYSTEM && request.speakText.isNotEmpty())
            return VerifiedLocalPcmWav.valid(getSpeakFileAsMd5(request.fileName))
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
        if (retainedPolicyCue != null) { retainedPolicyCue = null; pageChanged = true }
        delayedRetry?.cancel()
        super.pauseReadAloud(abandonFocus)
        kotlin.runCatching {
            playIndexJob?.cancel()
            exoPlayer.pause()
        }
    }

    internal override fun onOfflinePolicyChanged(snapshot: ReadAloudOfflinePolicy.Snapshot) {
        if (handledOfflineEpoch === snapshot.epoch || !isCurrentOfflinePolicy(snapshot)) return
        handledOfflineEpoch = snapshot.epoch
        revokeGuardedBodies()
        if (contentList.isEmpty()) { super.onOfflinePolicyChanged(snapshot); return }
        val currentTag = mediaCueTag(exoPlayer.currentMediaItem)
        val owner = currentTag?.guardedOwner
        val canFinish = currentTag != null && owner != null && currentTag.materialized &&
            currentTag.guardedReceipt?.mayFinishMaterialized() == true && exoPlayer.isPlaying &&
            owner.sameCue(currentReadAloudSessionId, textChapter, currentTag.cueIndex,
                contentList.getOrNull(currentTag.cueIndex))
        clearAudioPrefetchState()
        downloadTask?.cancel()
        TtsPluginManager.cancelScope(TtsPluginManager.SCOPE_READ_ALOUD)
        delayedRetry?.cancel()
        if (currentTag?.guardedReceipt?.hasCompleted() == true) {
            val next = ReadAloudQueueEpoch.nextUnfinishedCue(currentTag.cueIndex, contentList.size)
            if (next != null) {
                playStop()
                syncToCueIndex(next)
                paragraphStartPos = 0
                if (!pause) play() else pageChanged = true
            }
            return
        }
        if (canFinish) {
            retainedPolicyCue = currentTag
            if (snapshot.mode == ReadAloudOfflinePolicy.Mode.NORMAL) {
                // Do not append a NORMAL streaming queue behind a retained
                // guarded item; its completion is the sole next-cue authority.
                synchronized(queueEpoch) { queueEpoch.next() }
                guardedPending.clear()
                guardedPlanCapture = null
                guardedQueueGeneration = null
                guardedInitialCue = null
            } else refreshFutureRateQueue()
            postExoPlaybackPhase(if (snapshot.localOnly) "离线朗读：当前已完成音频继续，后续使用本地音色" else "")
            return
        }
        retainedPolicyCue = null
        // A stream or not-yet-admitted/decoded item has no trustworthy completion
        // receipt. Never infer a spoken character offset from audio duration.
        val unconfirmed = currentTag?.cueIndex?.takeIf { it in contentList.indices } ?: nowSpeak
        if (snapshot.localOnly && !pause && (currentTag == null || owner != null && currentTag.guardedReceipt?.wasStarted() != true)) {
            playStop()
            if (unconfirmed in contentList.indices) syncToCueIndex(unconfirmed)
            play()
            return
        }
        pauseGuardedAtCue(unconfirmed, "朗读策略已切换：当前片段未确认完成，已暂停，点击继续从该片段朗读")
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
        val resumePolicy = currentOfflinePolicy()
        if (mediaCueTag(exoPlayer.currentMediaItem)?.offlinePolicy?.epoch?.let { it !== resumePolicy.epoch } == true) pageChanged = true
        if (resumeBlockedReadAloudIfNeeded()) return
        super.resumeReadAloud()
        kotlin.runCatching {
            if (pageChanged || blockedGuardedCue != null ||
                mediaCueTag(exoPlayer.currentMediaItem)?.fileFence?.isCurrent() == false) {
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
            // Guarded continuation only has exact cue-completion evidence;
            // no persisted approximate character offsets from audio duration.
            if (mediaCueTag(exoPlayer.currentMediaItem)?.guardedOwner != null) return@launch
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

    private fun completeGuardedCue(tag: MediaCueTag) {
        if (tag.guardedOwner == null) return
        if (!guardedTagCurrent(tag, allowFinish = true) || tag.guardedReceipt?.completeOnce() != true) return
        val next = ReadAloudQueueEpoch.nextUnfinishedCue(tag.cueIndex, contentList.size)
        val before = currentOfflinePolicy()
        val boundary = currentOfflinePolicy(atSafeBoundary = true, notifyChange = false)
        if (next != null && (before.epoch !== boundary.epoch ||
            tag.offlinePolicy?.epoch !== boundary.epoch && retainedPolicyCue !== tag ||
            guardedQueueGeneration != queueEpoch.current())) {
            // Completed old cue is the only authority to advance/rebuild.
            handledOfflineEpoch = boundary.epoch
            playStop()
            syncToCueIndex(next)
            paragraphStartPos = 0
            if (!pause) play() else pageChanged = true
            return
        }
        retainedPolicyCue = null
        if (next != null) {
            waitingForCue = next
            resumeWaitingCue(queueEpoch.current())
            if (waitingForCue != null) postExoPlaybackPhase("等待下一段音频")
        } else {
            waitingForCue = null
            updateNextPos()
        }
    }

    private fun exactGuardedEventTag(event: AnalyticsListener.EventTime): MediaCueTag? {
        if (replacingGuardedMedia || blockedGuardedCue != null) return null
        val liveItem = exoPlayer.currentMediaItem ?: return null
        val liveTag = mediaCueTag(liveItem) ?: return null
        val receipt = liveTag.guardedReceipt ?: return null
        val eventPeriodId = event.mediaPeriodId ?: return null
        val eventCurrentPeriodId = event.currentMediaPeriodId ?: return null
        val timeline = event.timeline
        val liveTimeline = exoPlayer.currentTimeline
        val liveIndex = exoPlayer.currentMediaItemIndex
        if (event.windowIndex !in 0 until timeline.windowCount ||
            liveIndex !in 0 until liveTimeline.windowCount ||
            event.currentWindowIndex != liveIndex) return null
        val uid = eventPeriodId.periodUid
        if (uid != eventCurrentPeriodId.periodUid) return null
        val eventPeriodIndex = timeline.getIndexOfPeriod(uid)
        val actualPeriodIndex = liveTimeline.getIndexOfPeriod(uid)
        val eventCurrentPeriodIndex = event.currentTimeline.getIndexOfPeriod(uid)
        if (eventPeriodIndex == C.INDEX_UNSET || actualPeriodIndex == C.INDEX_UNSET ||
            eventCurrentPeriodIndex == C.INDEX_UNSET) return null
        if (timeline.getPeriod(eventPeriodIndex, Timeline.Period()).windowIndex != event.windowIndex ||
            liveTimeline.getPeriod(actualPeriodIndex, Timeline.Period()).windowIndex != liveIndex ||
            event.currentTimeline.getPeriod(eventCurrentPeriodIndex, Timeline.Period()).windowIndex != liveIndex) return null
        val eventItem = timeline.getWindow(event.windowIndex, Timeline.Window()).mediaItem
        val eventCurrentItem = event.currentTimeline.getWindow(liveIndex, Timeline.Window()).mediaItem
        val actualItem = liveTimeline.getWindow(liveIndex, Timeline.Window()).mediaItem
        if (!receipt.ownsEvent(eventItem.mediaId, uid, actualItem.mediaId, eventCurrentPeriodId.periodUid) ||
            liveItem.mediaId != receipt.mediaId || eventCurrentItem.mediaId != receipt.mediaId ||
            mediaCueTag(exoPlayer.currentMediaItem) !== liveTag || !guardedTagCurrent(liveTag, allowFinish = true)) return null
        return liveTag
    }

    private fun pauseUnconfirmedGuardedTerminal(tag: MediaCueTag, error: PlaybackException? = null) {
        val receipt = tag.guardedReceipt ?: return
        val generation = queueEpoch.current()
        fun stillUnconfirmed(): Boolean {
            if (replacingGuardedMedia || blockedGuardedCue != null || pause ||
                !queueEpoch.isCurrent(generation)) return false
            val live = exoPlayer.currentMediaItem ?: return false
            val actualTerminal = !exoPlayer.isPlaying && if (error != null)
                exoPlayer.playerError === error else exoPlayer.playbackState == Player.STATE_ENDED
            val timeline = exoPlayer.currentTimeline
            val liveIndex = exoPlayer.currentMediaItemIndex
            val liveTimelineMatches = timeline.isEmpty ||
                (liveIndex in 0 until timeline.windowCount &&
                    timeline.getWindow(liveIndex, Timeline.Window()).mediaItem.mediaId == receipt.mediaId)
            val sameOwner = mediaCueTag(live) === tag && liveTimelineMatches &&
                guardedTagCurrent(tag, allowFinish = true)
            return receipt.mayPauseUnconfirmed(live.mediaId, actualTerminal, sameOwner)
        }
        if (!stillUnconfirmed()) return
        lifecycleScope.launch(Main) {
            // Allow the exact Analytics callback in this player event batch to
            // confirm completion or handle an owned error first. Missing period
            // metadata may only cause a visible, conservative pause: no fallback,
            // provider retry, skipped cue, or blamed voice.
            yield()
            if (stillUnconfirmed()) pauseGuardedAtCue(tag.cueIndex,
                "朗读片段的完成状态未能确认，已暂停；请手动选择继续或使用本地音源")
        }
    }

    private val guardedAnalytics = object : AnalyticsListener {
        override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
            if (isPlaying != exoPlayer.isPlaying) return
            val tag = exactGuardedEventTag(eventTime) ?: return
            if (isPlaying && (pause || exoPlayer.playbackState != Player.STATE_READY ||
                    tag.guardedReceipt?.markStarted() != true)) return
            handlePlayingState(isPlaying)
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (state != Player.STATE_ENDED || state != exoPlayer.playbackState) return
            val tag = exactGuardedEventTag(eventTime) ?: return
            completeGuardedCue(tag)
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            if (exoPlayer.playerError !== error) return
            val tag = exactGuardedEventTag(eventTime) ?: run {
                AppLog.putDebug("Guarded TTS ignored unowned player error; no cue retry")
                return
            }
            handleGuardedPlayerError(tag)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)
        if (replacingGuardedMedia || blockedGuardedCue != null ||
            playbackState != exoPlayer.playbackState) return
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
                        val tag = mediaCueTag(exoPlayer.currentMediaItem)
                // Guarded completion requires exact event-time media/period ownership.
                // The AnalyticsListener, not this identity-less Player callback, admits it.
                if (tag?.guardedOwner != null) {
                    pauseUnconfirmedGuardedTerminal(tag)
                    return
                }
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
        if (replacingGuardedMedia || blockedGuardedCue != null) return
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
        if (replacingGuardedMedia || blockedGuardedCue != null) return
        val live = exoPlayer.currentMediaItem
        if (mediaItem == null || live == null || mediaItem != live ||
            mediaCueTag(mediaItem) !== mediaCueTag(live)) return
        if (!admitFileCue(mediaItem)) return
        // Guarded modes have a single materialized item. Only authenticated
        // STATE_ENDED above is a natural recovery boundary, not a seek or add.
        if (mediaCueTag(mediaItem)?.guardedOwner == null &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) currentOfflinePolicy(atSafeBoundary = true)
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
        if (mediaItemCueIndex(mediaItem) != null) {
            syncToMediaItemCue(mediaItem)
        } else {
            updateNextPos()
        }
        postExoPlaybackPhase()
        upPlayPos()
    }

    private fun handleGuardedPlayerError(tag: MediaCueTag) {
        val localRequest = tag.guardedRequest
        if (tag.guardedReceipt?.wasStarted() == false && localRequest != null &&
            scheduleLateNarrator(localRequest)) return
        val reason = if (currentOfflinePolicy().localOnly) NoLocalVoiceException().message.orEmpty()
            else AutoCueUnconfirmed().message.orEmpty()
        pauseGuardedAtCue(tag.cueIndex, reason)
    }

    override fun onPlayerError(error: PlaybackException) {
        if (exoPlayer.playerError !== error || replacingGuardedMedia || blockedGuardedCue != null) return
        val currentTag = mediaCueTag(exoPlayer.currentMediaItem)
        if (pause && currentTag == null) return
        if (currentTag?.guardedOwner != null) {
            pauseUnconfirmedGuardedTerminal(currentTag, error)
            return // only exact analytics ownership may attribute an error to a voice
        }
        if (currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL)
            return // no live guarded item to identify conservatively
        val normalOwner = currentTag?.normalOwner
        if (normalOwner != null && (normalOwner.scope.session != currentReadAloudSessionId ||
                normalOwner.chapter !== textChapter || normalOwner.scope.book != ReadBook.book?.bookUrl ||
                normalOwner.scope.epoch !== currentOfflinePolicy().epoch)) return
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
        AppLog.putDebug("普通朗读片段未确认完成，已停止自动重试", error)
        val cue = currentTag?.cueIndex ?: nowSpeak
        // After audio started there is no authoritative text offset from a
        // decoder/transport failure. Do not delete a possibly paid result or
        // automatically resend/revoice the whole fragment.
        pauseNormalAtCue(cue, NormalCueUnconfirmed().message.orEmpty())
    }

    private fun recordNormalFailure(generation: Long, cue: Int, message: String) {
        if (!queueEpoch.isCurrent(generation)) return
        val previous = normalFailure
        if (previous == null || previous.generation != generation || cue < previous.cue)
            normalFailure = NormalFailure(generation,cue,message)
        if (waitingForCue == cue || (exoPlayer.mediaItemCount == 0 && nowSpeak == cue))
            pauseNormalAtCue(cue,message)
    }

    private fun pauseNormalAtCue(cue: Int, message: String) {
        if (cue !in contentList.indices || currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL) return
        val offset = paragraphStartPos.takeIf { cue == nowSpeak } ?: 0
        playStop()
        syncToCueIndex(cue)
        paragraphStartPos = offset
        pageChanged = true
        pauseReadAloud()
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, message=message, playing=false)
    }

    // Main-owned playback admission: an item prepared before a catalogue update cannot start later.
    private fun admitFileCue(mediaItem: MediaItem?): Boolean {
        val tag = mediaCueTag(mediaItem)
        val policy = tag?.offlinePolicy
        if (tag?.guardedOwner != null && !guardedTagCurrent(tag, allowFinish = true)) {
            if (mediaCueTag(exoPlayer.currentMediaItem) === tag && blockedGuardedCue == null) {
                val latest = currentOfflinePolicy()
                if (tag.offlinePolicy?.epoch !== latest.epoch && handledOfflineEpoch !== latest.epoch) {
                    onOfflinePolicyChanged(latest)
                    return guardedTagCurrent(tag, allowFinish = true) && mediaCueTag(exoPlayer.currentMediaItem) === tag
                }
                pauseGuardedAtCue(tag.cueIndex, "朗读片段已失效，已暂停")
            }
            return false
        }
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

    private fun handlePlayingState(isPlaying: Boolean) {
        super.onIsPlayingChanged(isPlaying)
        postExoPlaybackPhase()
        if (isPlaying) upPlayPos()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (replacingGuardedMedia || blockedGuardedCue != null || isPlaying != exoPlayer.isPlaying) return
        if (mediaCueTag(exoPlayer.currentMediaItem)?.guardedOwner != null ||
            currentOfflinePolicy().mode != ReadAloudOfflinePolicy.Mode.NORMAL) return
        if (isPlaying && !admitFileCue(exoPlayer.currentMediaItem)) return
        handlePlayingState(isPlaying)
    }

    private fun postExoPlaybackPhase(message: String = "") {
        if (replacingGuardedMedia || blockedGuardedCue != null) return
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

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<HttpReadAloudService>(actionStr)
    }

    class CustomLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            return C.TIME_UNSET
        }
    }

}
