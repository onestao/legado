@file:Suppress("DEPRECATION")

package io.legado.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.os.Looper
import android.provider.Settings
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.annotation.CallSuper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import io.legado.app.ui.book.read.config.RoleVoiceAudition
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.help.MediaHelp
import io.legado.app.help.CoverDisplayResolver
import io.legado.app.help.LifecycleHelp
import io.legado.app.help.ai.AiReadAloudBgmService
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiReadAloudRoleState
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.ReadAloudProgressState
import io.legado.app.help.readaloud.ReadAloudSpeakerLoudnessManager
import io.legado.app.help.readaloud.ReadAloudSpeechPlanItem
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.readaloud.ReadAloudSpeechPlanner
import io.legado.app.help.readaloud.NextChapterReadAloudOwner
import io.legado.app.help.readaloud.NextRoleHandoffLease
import io.legado.app.help.readaloud.NextRoleLivePosition
import io.legado.app.help.readaloud.canRearmNextRole
import io.legado.app.help.readaloud.sameAdjacent
import io.legado.app.help.readaloud.awaitNextReadAloudChapter
import io.legado.app.help.readaloud.awaitNextRoleWithinDeadline
import io.legado.app.help.readaloud.hasRealReadAloudContent
import io.legado.app.help.readaloud.bgm.ReadAloudBgmPlayer
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy
import io.legado.app.help.readaloud.speech.ReadAloudOfflineVoiceEvidence
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.utils.MD5Utils
import io.legado.app.help.readaloud.speech.ActiveReadAloudOrigin
import io.legado.app.help.readaloud.speech.ReadAloudStartPosition
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadAloudExplicitOrigin
import io.legado.app.model.ReadBook
import io.legado.app.receiver.MediaButtonReceiver
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.ReadAloudAppCapsuleHost
import io.legado.app.ui.book.read.ReadAloudFloatingWindowLayout
import io.legado.app.ui.book.read.ReadAloudPlayerPanel
import io.legado.app.ui.book.read.ReadAloudSystemFloatingWindow
import io.legado.app.ui.book.read.page.entities.ReadAloudCue
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.ui.book.read.page.entities.indexForChapterPosition
import io.legado.app.utils.LogUtils
import io.legado.app.utils.activityPendingIntent
import io.legado.app.utils.broadcastPendingIntent
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import io.legado.app.utils.observeSharedPreferences
import io.legado.app.utils.postEvent
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.init.appCtx
import splitties.systemservices.audioManager
import splitties.systemservices.notificationManager
import splitties.systemservices.powerManager
import splitties.systemservices.telephonyManager
import splitties.systemservices.wifiManager
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 朗读服务
 */
internal class OfflineReadAloudPolicyChangedException : CancellationException("离线朗读策略已变化")

abstract class BaseReadAloudService : BaseService(),
    AudioManager.OnAudioFocusChangeListener {

    companion object {
        internal fun readAloudNetworkAllowed(): Boolean = activeInstance?.currentOfflinePolicy()?.onlineAllowed
            ?: ReadAloudOfflinePolicy.start(AppConfig.readAloudOfflineMode,
                ReadAloudOfflineVoiceEvidence.observeConnectivity(appCtx)).onlineAllowed
        @JvmStatic
        var isRun = false
            private set

        @JvmStatic
        var pause = true
            private set

        @JvmStatic
        var timeMinute: Int = 0
            private set

        fun isPlay(): Boolean {
            return isRun && !pause
        }

        val activeBookUrl: String
            get() = activeInstance?.playbackBookUrl.orEmpty()

        internal fun activeSpeechRoutesSnapshot(): List<SpeechRoute> =
            if (isRun) activeInstance?.speechRoutes.orEmpty().filterNotNull() else emptyList()

        /** Snapshot owned by the audio session, not the reader's current chapter. */
        fun activeReadAloudProgress(): ReadAloudProgressState? {
            val service = activeInstance ?: return null
            if (!isRun) return null
            val state = service.floatingPlaybackState
            val session = service.activeSessionId
            val latest = service.latestReadAloudProgress
            if (latest != null && latest.sessionId == session &&
                latest.bookUrl == service.playbackBookUrl &&
                latest.chapterIndex == service.playbackChapterIndex &&
                latest.chapterUrl == service.playbackChapterUrl
            ) return latest
            if (state.sessionId != session || state.bookUrl.isBlank() ||
                state.chapterIndex < 0 || state.chapterUrl.isBlank() ||
                state.phase == ReadAloudPlaybackState.PHASE_STOPPED
            ) return null
            return ReadAloudProgressState(
                bookUrl = state.bookUrl,
                chapterIndex = state.chapterIndex,
                chapterUrl = state.chapterUrl,
                chapterPosition = state.cueChapterPosition.coerceAtLeast(0),
                cueIndex = state.cueIndex,
                cueStartPosition = state.cueChapterPosition,
                sessionId = session,
                planKey = state.planKey
            )
        }

        /** Actual published service item only; no reader-position or route/name inference. */
        internal fun activeRoleCueReceiptForDisplay(): ReadAloudRoleCueReceipt? {
            val service = activeInstance ?: return null
            val state = service.floatingPlaybackState
            val receipt = state.roleCueReceiptForDisplay ?: return null
            if (!isPlay() || !state.serviceRunning || state.playing != true || state.busy ||
                state.phase != ReadAloudPlaybackState.PHASE_PLAYING || service.nowSpeak != state.cueIndex ||
                !receipt.isExactFor(state.bookUrl, state.chapterIndex, state.chapterUrl, state.sessionId,
                    state.planKey, state.cueIndex, state.cueKey) ||
                service.currentRoleCueReceiptForDisplay(state.cueIndex) != receipt) return null
            return receipt.takeIf { activeInstance === service && service.floatingPlaybackState === state &&
                isPlay() && service.nowSpeak == state.cueIndex }
        }

        fun isRunningForBook(bookUrl: String?): Boolean {
            if (!isRun) return false
            val currentUrl = activeBookUrl.ifBlank { ReadBook.book?.bookUrl.orEmpty() }
            if (bookUrl.isNullOrBlank()) return true
            return currentUrl.isBlank() || currentUrl == bookUrl
        }

        private const val TAG = "BaseReadAloudService"
        private const val READ_FROM_POSITION_TIMEOUT_MILLIS = 15_000L

        private var suppressNextStopEvent = false
        @Volatile
        private var activeInstance: BaseReadAloudService? = null
        internal fun hasLiveVoicePreviewBlocker(): Boolean = activeInstance != null || isRun
        private val playbackStateMutationVersion = AtomicLong(0L)
        @Volatile
        private var previewPauseToken: Long? = null

        fun pauseForVoicePreview(): Long? {
            val svc = activeInstance ?: return null
            if (!isPlay()) return null
            svc.pauseReadAloud(abandonFocus = true)
            val token = playbackStateMutationVersion.get()
            previewPauseToken = token
            return token
        }

        fun resumeAfterVoicePreview(token: Long?) {
            if (token == null) return
            val svc = activeInstance ?: return
            if (isRun && pause && previewPauseToken == token && playbackStateMutationVersion.get() == token) {
                previewPauseToken = null
                svc.resumeReadAloud()
            }
        }

    }

    private val readAloudWakeLocks = ReadAloudWakeLockController(
        cpu = lazy {
            val lock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "legado:ReadAloudService")
                .apply { setReferenceCounted(false) }
            object : ReadAloudLockAccess {
                override val isHeld get() = lock.isHeld
                @SuppressLint("WakelockTimeout")
                override fun acquire() = lock.acquire()
                override fun release() = lock.release()
            }
        },
        wifi = lazy {
            @Suppress("DEPRECATION")
            wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "legado:ReadAloudService")
                ?.apply { setReferenceCounted(false) }?.let { lock ->
                    object : ReadAloudLockAccess {
                        override val isHeld get() = lock.isHeld
                        override fun acquire() = lock.acquire()
                        override fun release() = lock.release()
                    }
                }
        },
        onFailure = { error -> AppLog.put("朗读唤醒锁操作失败", error) }
    )

    private fun reconcileReadAloudWakeLocks(requestPlayback: Boolean? = null, destroyed: Boolean = false) {
        // Take current state under the same controller monitor as lock mutation.
        // A late callback must not acquire after pause, handoff, or destruction.
        synchronized(readAloudWakeLocks) {
            readAloudWakeLocks.reconcile(
                enabled = appCtx.getPrefBoolean(PreferKey.readAloudWakeLock, false),
                owner = activeInstance === this,
                running = isRun,
                paused = pause,
                requestPlayback = requestPlayback,
                destroyed = destroyed
            )
        }
    }
    private val bgmPlayer: ReadAloudBgmPlayer by lazy {
        ReadAloudBgmPlayer(this, lifecycleScope)
    }
    private val mFocusRequest: AudioFocusRequestCompat by lazy {
        MediaHelp.buildAudioFocusRequestCompat(this)
    }
    private val mediaSessionCompat by lazy {
        MediaSessionCompat(this, "readAloud")
    }
    private val phoneStateListener by lazy {
        ReadAloudPhoneStateListener()
    }
    internal var contentList = emptyList<String>()
    internal var readAloudCues = emptyList<ReadAloudCue>()
    @Volatile
    internal var speechRoutes = emptyList<SpeechRoute?>()
    internal var speechItems = emptyList<ReadAloudSpeechPlanItem>()
    internal var readAloudPlanKey = ""
    internal var nowSpeak: Int = 0
    internal var readAloudNumber: Int = 0
    internal var textChapter: TextChapter? = null
    internal var pageIndex = 0
    @Volatile
    private var activeSessionId = 0L
    private val sessionSeed = AtomicLong(0L)
    @Volatile
    private var playbackBookUrl = ""
    @Volatile
    private var playbackChapterIndex = -1
    @Volatile
    private var playbackChapterUrl = ""
    protected val currentReadAloudSessionId: Long
        get() = activeSessionId
    private var needResumeOnAudioFocusGain = false
    private var needResumeOnCallStateIdle = false
    private var registeredPhoneStateListener = false
    private val sleepTimer by lazy {
        PlaybackSleepTimer(
            scope = lifecycleScope,
            isPaused = { pause },
            onRemaining = { minute, expired ->
                timeMinute = minute
                postEvent(EventBus.READ_ALOUD_DS, minute)
                if (!expired) upReadAloudNotification()
            },
            onExpired = {
                // Expiry belongs to this exact running owner, not a generic
                // queued stop intent which might target a replacement engine.
                // A concurrent book-switch stop must keep its upload policy.
                if (activeInstance === this && isRun && !skipDestroyProgressUpload) {
                    stopWithOriginRevoked()
                    floatingWindow?.remove()
                }
            }
        )
    }
    // Single service-owned policy generation. Short dispatch/cache publication operations
    // and runtime epoch replacement share this lock; no network wait occurs inside it.
    private val offlinePolicyLock = Any()
    @Volatile private var offlinePolicy: ReadAloudOfflinePolicy.Snapshot? = null
    private var offlineNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var preparingReadAloud: Coroutine<*>? = null
    private var coverWork: Coroutine<*>? = null
    private data class PendingPreparation(val play: Boolean, val page: Int, val start: Int, val mutation: Long)
    @Volatile private var pendingPreparation: PendingPreparation? = null
    private var chapterBgmWork: Job? = null
    private var offlineChapterNavigation: Job? = null
    @Volatile private var offlineNarratorPlan = false
    protected val isOfflineNarratorPlan: Boolean get() = offlineNarratorPlan
    protected val offlineRolesRequested: Boolean get() = getPrefBoolean(PreferKey.aiReadAloudRoleEnabled, false)

    internal fun currentOfflinePolicy(atSafeBoundary: Boolean = false, notifyChange: Boolean = true): ReadAloudOfflinePolicy.Snapshot {
        var changed = false
        val now = synchronized(offlinePolicyLock) {
            val connectivity = ReadAloudOfflineVoiceEvidence.observeConnectivity(this)
            val mode = AppConfig.readAloudOfflineMode
            val previous = offlinePolicy
            val next = if (previous == null) ReadAloudOfflinePolicy.start(mode, connectivity)
            else {
                val observed = ReadAloudOfflinePolicy.updateConnectivity(previous, connectivity, atSafeBoundary)
                ReadAloudOfflinePolicy.changeMode(observed, mode)
            }
            changed = previous != null && previous.epoch !== next.epoch
            offlinePolicy = next
            next
        }
        if (notifyChange && changed && activeInstance === this) {
            lifecycleScope.launch(Main) {
                if (offlinePolicy?.epoch !== now.epoch || activeInstance !== this@BaseReadAloudService) return@launch
                if (now.localOnly) {
                    coverWork?.cancel()
                    discardNextRoleWork()
                    chapterBgmWork?.cancel()
                    ReadBook.cancelReadAloudOwnedNetworkWork()
                    bgmPlayer.release()
                }
                // The existing non-empty plan may belong to the previous chapter.
                // Revoke preparation on every policy rotation, not by contentList emptiness.
                val pending = pendingPreparation
                preparingReadAloud?.cancel()
                pendingPreparation = null
                if (pending != null && isRun && this@BaseReadAloudService is HttpReadAloudService) {
                    playStop()
                    newReadAloud(pending.play && playbackStateMutationVersion.get() == pending.mutation, pending.page, pending.start)
                    return@launch
                }
                onOfflinePolicyChanged(now)
            }
        }
        return now
    }

    internal fun isCurrentOfflinePolicy(expected: ReadAloudOfflinePolicy.Snapshot): Boolean =
        activeInstance === this && currentOfflinePolicy().epoch === expected.epoch

    internal fun <T> withCurrentOfflinePolicy(expected: ReadAloudOfflinePolicy.Snapshot, action: () -> T): T {
        // Fresh connectivity/mode observation closes the gap if the platform callback is delayed.
        currentOfflinePolicy()
        return synchronized(offlinePolicyLock) {
            if (activeInstance !== this || offlinePolicy?.epoch !== expected.epoch)
                throw OfflineReadAloudPolicyChangedException()
            action()
        }
    }

    internal fun requireOnlineReadAloud(expected: ReadAloudOfflinePolicy.Snapshot) {
        withCurrentOfflinePolicy(expected) {
            if (!expected.onlineAllowed) throw OfflineReadAloudPolicyChangedException()
        }
    }

    internal open fun onOfflinePolicyChanged(snapshot: ReadAloudOfflinePolicy.Snapshot) {
        // A direct legacy system service must hand off to the single mixed route owner.
        if (this !is HttpReadAloudService) restartOrRebuildReadAloud()
        else if (contentList.isEmpty() && isRun) {
            preparingReadAloud?.cancel()
            newReadAloud(!pause, blockedPageIndex, blockedStartPos)
        }
    }

    /** Local, exact content cache; no `ensure...`, no requests, no migration or guessed identities. */
    protected fun exactLocalRoleCacheKey(chapter: TextChapter, cues: List<String>): String? {
        val book = ReadBook.book ?: return null
        if (chapter.chapter.bookUrl != book.bookUrl) return null
        val paragraphs = cues.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (paragraphs.isEmpty()) return null
        val hash = MD5Utils.md5Encode(paragraphs.joinToString("\n"))
        val key = chapter.chapter.url.ifBlank { chapter.chapter.title }
        val bookKey = book.characterBookKey()
        // The schema's chapter/content identity remains usable even if no AI model is configured.
        return appDb.aiReadAloudRoleCacheDao.successCandidatesByChapterContent(
            bookKey, chapter.chapter.index, hash, ReadAloudRolePreprocessor.VERSION
        ).firstOrNull { row ->
            row.bookUrl == bookKey && row.chapterIndex == chapter.chapter.index && row.chapterKey == key &&
                row.contentHash == hash && row.segmentsJson.isNotBlank() &&
                runCatching { AiReadAloudRoleService.assignedSegmentsByCue(bookKey, chapter.chapter.index, row.cacheKey).isNotEmpty() }
                    .getOrDefault(false)
        }?.cacheKey
    }

    private fun registerOfflineNetworkCallback() {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { currentOfflinePolicy() }
            override fun onLost(network: Network) { currentOfflinePolicy() }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { currentOfflinePolicy() }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }.onSuccess { offlineNetworkCallback = callback }
    }

    private val nextRolePrewarmLock = Any()
    // The same speculative worker may be transferred only to its natural
    // adjacent CURRENT entry. No second provider job is created by handoff.
    private class NextRoleWork(val owner: NextChapterReadAloudOwner, mutation: Long,
                               val policy: ReadAloudOfflinePolicy.Snapshot) {
        val bookUrl get() = owner.bookUrl
        val sourceIndex get() = owner.sourceIndex
        val targetIndex get() = owner.targetIndex
        val lease = NextRoleHandoffLease(owner, mutation)
        @Volatile var candidate: AiReadAloudRoleService.NextRoleCandidate? = null
        @Volatile var job: Job? = null
        @Volatile var analysisDeadline = 0L
        @Volatile var hasExistingCache = false
        val completed = CompletableDeferred<AiReadAloudRoleService.NextRoleCandidate?>()
    }
    @Volatile private var nextRoleWork: NextRoleWork? = null
    private var lastNextRoleAttempt: NextChapterReadAloudOwner? = null
    private var lastNextRoleRearm: NextChapterReadAloudOwner? = null
    // One outstanding possibly billable adjacent attempt, local to this service.
    // Cancellation is not evidence of zero billing.
    private var abandonedPaidNext: NextChapterReadAloudOwner? = null
    private var pendingNaturalNext: NextChapterReadAloudOwner? = null

    private fun liveNextRolePosition() = NextRoleLivePosition(
        ReadBook.book?.bookUrl, ReadBook.durChapterIndex, activeSessionId,
        playbackStateMutationVersion.get(), isPlay(), ReadBook.curTextChapter, ReadBook.nextTextChapter
    )

    private fun discardNextRoleWork(consumed: Boolean = false) = synchronized(nextRolePrewarmLock) {
        val work = nextRoleWork
        if (work != null) {
            if (!consumed && work.lease.dispatched) abandonedPaidNext = work.owner
            work.lease.invalidate()
            nextRoleWork = null
            work.job?.cancel()
            work.completed.complete(null)
        }
        onNextRoleWorkInvalidated()
    }

    protected open fun onNextRoleWorkInvalidated() = Unit

    // Audio speculation is source-only. Role analysis can transfer its exact
    // immutable provider/context authorization to the natural CURRENT entry.
    private fun nextRoleSourceOwner(work:NextRoleWork):Boolean = synchronized(nextRolePrewarmLock) {
        nextRoleWork === work && work.lease.permitsSource(liveNextRolePosition())
    }

    private fun nextRoleOwner(work: NextRoleWork): Boolean =
        offlinePolicy?.epoch === work.policy.epoch && work.policy.onlineAllowed &&
            AppConfig.aiReadAloudNextPreanalysis && nextRoleSourceOwner(work)

    private fun nextRoleAnalysisOwner(work: NextRoleWork): Boolean = synchronized(nextRolePrewarmLock) {
        offlinePolicy?.epoch === work.policy.epoch && work.policy.onlineAllowed &&
            nextRoleWork === work && AppConfig.aiReadAloudRoleEnabled && AppConfig.aiReadAloudNextPreanalysis &&
            work.lease.permitsAnalysis(liveNextRolePosition())
    }

    private fun freshNextRoleAnalysisOwner(work: NextRoleWork): Boolean {
        // Refresh outside nextRolePrewarmLock; session creation takes this lock
        // before the policy lock and must not invert interception lock order.
        return isCurrentOfflinePolicy(work.policy) && nextRoleAnalysisOwner(work)
    }

    private fun markNextRoleDispatch(work: NextRoleWork) {
        requireOnlineReadAloud(work.policy)
        synchronized(nextRolePrewarmLock) {
        // Guard again at the actual existing dispatch callback, under the same
        // lock as invalidation. This callback runs before the provider call.
        if (!nextRoleAnalysisOwner(work) || !work.lease.markDispatch(liveNextRolePosition())) {
            throw CancellationException("stale next role owner")
        }
        }
    }

    internal fun nextRoleCandidateForPrefetch(chapter: TextChapter): AiReadAloudRoleService.NextRoleCandidate? {
        val work = nextRoleWork ?: return null
        val candidate = work.candidate ?: return null
        return candidate.takeIf { nextRoleOwner(work) && it.chapter === chapter &&
            ReadBook.nextTextChapter === chapter &&
            AiReadAloudRoleService.nextCandidateStillValid(it) }
    }

    internal fun nextRolePrefetchOwner(chapter: TextChapter): Boolean {
        val work = nextRoleWork ?: return false
        return nextRoleOwner(work) && ReadBook.nextTextChapter === chapter
    }

    private fun captureNextHandoff(): Unit = synchronized(nextRolePrewarmLock) {
        val live = liveNextRolePosition()
        pendingNaturalNext = live.book?.let { NextChapterReadAloudOwner(it, live.index, live.index + 1, live.session) }
        val work = nextRoleWork
        if (work == null || !AppConfig.aiReadAloudRoleEnabled || !nextRoleOwner(work) ||
            !work.lease.beginNaturalHandoff(live)) {
            discardNextRoleWork()
        }
    }

    private data class NextRoleEntry(val work: NextRoleWork?, val natural: Boolean,
                                     val session: Long, val mutation: Long)

    private fun beginNextRoleEntry(bookUrl: String?, target: TextChapter?, play: Boolean): NextRoleEntry =
        synchronized(nextRolePrewarmLock) {
            val live = liveNextRolePosition()
            val natural = pendingNaturalNext?.let { it.bookUrl == bookUrl && it.targetIndex == target?.chapter?.index &&
                it.session == live.session } == true
            pendingNaturalNext = null
            val old = nextRoleWork
            val work = old?.takeIf { natural && play && target === live.current && it.lease.canEnter(live) }
            if (work == null) discardNextRoleWork()
            val session = beginReadAloudSession(bookUrl, target)
            val mutation = playbackStateMutationVersion.get()
            if (work != null) check(work.lease.enter(live, session, mutation))
            NextRoleEntry(work, natural, session, mutation)
        }

    private suspend fun awaitHandedOffRole(work: NextRoleWork): AiReadAloudRoleService.NextRoleCandidate? =
        // Same original 120 s analysis deadline, not another countdown at the boundary.
        awaitNextRoleWithinDeadline(work.completed, { work.candidate }, work.analysisDeadline,
            android.os.SystemClock::elapsedRealtime)

    private fun hasAbandonedPaidRole(bookUrl: String?, targetIndex: Int?): Boolean =
        synchronized(nextRolePrewarmLock) {
            abandonedPaidNext?.let { it.bookUrl == bookUrl && it.targetIndex == targetIndex } == true
        }

    private fun forgetConsumedPaidRole(bookUrl: String?, targetIndex: Int?) = synchronized(nextRolePrewarmLock) {
        if (abandonedPaidNext?.let { it.bookUrl == bookUrl && it.targetIndex == targetIndex } == true) {
            abandonedPaidNext = null
        }
    }

    private var rolePlaybackBlocked = false
    private var blockedRoleRetryRequiresExplicitPlay = false
    private var blockedPageIndex = 0
    private var blockedStartPos = 0
    private var upNotificationJob: Coroutine<*>? = null
    @Volatile
    private var floatingPlaybackState = ReadAloudPlaybackState()
    @Volatile
    private var latestReadAloudProgress: ReadAloudProgressState? = null
    private var floatingWindow: ReadAloudSystemFloatingWindow? = null
    private var floatingWindowPermissionRequested = false
    private var readAloudPanelActive = false
    private var floatingChapterPreviewKey = ""
    private var floatingChapterPreview = emptyList<ReadAloudPlayerPanel.ChapterPreviewUi>()
    private var floatingTextCueKey = ""
    private var floatingTextCues = emptyList<ReadAloudPlayerPanel.TextCueUi>()
    private var skipDestroyProgressUpload = false
    private var cover: Bitmap =
        BitmapFactory.decodeResource(appCtx.resources, R.drawable.icon_read_book)
    var pageChanged = false
    private var toLast = false
    var paragraphStartPos = 0
    var readAloudByPage = false
        private set

    private val explicitStartOrigin = ActiveReadAloudOrigin()

    private fun ownsOriginService(bookUrl: String?): Boolean =
        activeInstance === this && isRun && !bookUrl.isNullOrBlank() &&
            playbackBookUrl == bookUrl && ReadBook.book?.bookUrl == bookUrl

    private fun stopWithOriginRevoked() {
        explicitStartOrigin.revoke()
        stopSelf()
    }

    /** Attribution only. A current origin is NOT payment, quota or dispatch permission. */
    internal fun explicitStartOriginId(): String? {
        val bookUrl = ReadBook.book?.bookUrl
        return explicitStartOrigin.ownerIdForBook(bookUrl) { ownsOriginService(bookUrl) }
    }

    private fun beginReadAloudSession(bookUrl: String?, chapter: TextChapter?): Long = synchronized(offlinePolicyLock) {
        explicitStartOrigin.retainForBook(bookUrl)
        playbackStateMutationVersion.incrementAndGet()
        previewPauseToken = null
        val sessionId = sessionSeed.incrementAndGet()
        activeSessionId = sessionId
        playbackBookUrl = bookUrl.orEmpty()
        playbackChapterIndex = chapter?.chapter?.index ?: -1
        playbackChapterUrl = chapter?.chapter?.url.orEmpty()
        sessionId
    }

    private fun isActiveSession(
        sessionId: Long,
        bookUrl: String?,
        chapter: TextChapter?
    ): Boolean {
        return sessionId == activeSessionId &&
                playbackBookUrl == bookUrl.orEmpty() &&
                playbackChapterIndex == (chapter?.chapter?.index ?: -1) &&
                playbackChapterUrl == chapter?.chapter?.url.orEmpty()
    }

    protected fun isCurrentReadAloudSession(sessionId: Long): Boolean =
        sessionId == activeSessionId

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.action) {
                pauseReadAloud()
            }
        }
    }

    internal fun syncReadAloudPositionToCue() {
        val cue = readAloudCues.getOrNull(nowSpeak)
        if (cue != null) {
            readAloudNumber = cue.chapterPosition
            pageIndex = cue.pageIndex
        }
        paragraphStartPos = 0
    }

    internal fun moveToNextCue(): Boolean {
        val nextIndex = findReadableCueIndex(nowSpeak + 1, 1)
        if (nextIndex >= 0) {
            syncToCueIndex(nextIndex)
            return true
        }
        return false
    }

    internal fun moveToPrevCue(): Boolean {
        val prevIndex = findReadableCueIndex(nowSpeak - 1, -1)
        if (prevIndex >= 0) {
            syncToCueIndex(prevIndex)
            return true
        }
        return false
    }

    internal fun syncToCueIndex(cueIndex: Int): Boolean {
        if (cueIndex !in contentList.indices) {
            return false
        }
        nowSpeak = cueIndex
        syncReadAloudPositionToCue()
        if (contentList.size - nowSpeak <= 3) {
            queueNextChapterRoleCache()
        }
        return true
    }

    private fun findReadableCueIndex(startIndex: Int, direction: Int): Int {
        var index = startIndex
        while (index in contentList.indices) {
            if (!contentList[index].matches(AppPattern.notReadAloudRegex)) {
                return index
            }
            index += direction
        }
        return -1
    }

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        RoleVoiceAudition.onReadingServiceStarting()
        // Transfer only lock ownership; the existing playback handoff remains unchanged.
        val previousLockOwner = activeInstance
        previousLockOwner?.takeIf { it !== this }?.explicitStartOrigin?.revoke()
        activeInstance = this
        currentOfflinePolicy()
        registerOfflineNetworkCallback()
        previousLockOwner?.takeIf { it !== this }?.reconcileReadAloudWakeLocks(requestPlayback = false)
        playbackBookUrl = ReadBook.book?.bookUrl.orEmpty()
        isRun = true
        pause = false
        readAloudPanelActive = ReadAloudAppCapsuleHost.isReadBookPanelVisible()
        observeLiveBus()
        initMediaSession()
        initBroadcastReceiver()
        initPhoneStateListener()
        floatingWindow = ReadAloudSystemFloatingWindow(
            context = this,
            lifecycleOwner = this,
            onPlayPause = {
                if (pause) ReadAloud.resume(this) else ReadAloud.pause(this)
            },
            onCueSelect = { cueIndex, chapterPosition, expectedChapterIndex ->
                ReadAloud.moveToCue(
                    context = this,
                    cueIndex = cueIndex,
                    chapterPosition = chapterPosition,
                    expectedChapterIndex = expectedChapterIndex,
                    play = true
                )
            },
            onChapterSelect = { chapterIndex ->
                ReadAloud.selectChapter(this, chapterIndex, continuePlayback = isPlay())
            },
            onExpand = ::openReadAloudPanelFromFloatingWindow,
            onClose = { ReadAloud.stop(this) }
        )
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        setTimer(AppConfig.ttsTimer)
        if (AppConfig.ttsTimer > 0) {
            toastOnUi("朗读定时 ${AppConfig.ttsTimer} 分钟")
        }
        val coverPolicy = currentOfflinePolicy()
        if (coverPolicy.onlineAllowed) coverWork = execute {
            requireOnlineReadAloud(coverPolicy)
            ImageLoader
                .loadBitmap(this@BaseReadAloudService, ReadBook.book?.getDisplayCover())
                .submit()
                .get()
        }.onSuccess {
            if (isCurrentOfflinePolicy(coverPolicy) && it.width > 16 && it.height > 16) {
                cover = it
                upReadAloudNotification()
            }
        }
    }

    fun observeLiveBus() {
        observeEvent<Bundle>(EventBus.READ_ALOUD_PLAY) {
            val play = it.getBoolean("play")
            val pageIndex = it.getInt("pageIndex")
            val startPos = it.getInt("startPos")
            newReadAloud(play, pageIndex, startPos)
        }
        observeEvent<Bundle>(EventBus.READ_ALOUD_CONFIG_CHANGED) {
            // Any actual speech/engine change supersedes uncommitted next roles.
            when (it.getString(EventBus.READ_ALOUD_CONFIG_SCOPE)) {
                EventBus.READ_ALOUD_CONFIG_SCOPE_RATE -> {
                    discardNextRoleWork()
                    onReadAloudRateConfigChanged()
                }
                EventBus.READ_ALOUD_CONFIG_SCOPE_ENGINE -> {
                    discardNextRoleWork()
                    restartOrRebuildReadAloud()
                }
                EventBus.READ_ALOUD_CONFIG_SCOPE_SPEECH -> {
                    discardNextRoleWork()
                    rebuildCurrentReadAloud()
                }
                EventBus.READ_ALOUD_CONFIG_SCOPE_AVAILABILITY -> {
                    discardNextRoleWork()
                    onEngineAvailabilityChanged()
                }
                EventBus.READ_ALOUD_CONFIG_SCOPE_AUDIO -> {
                    if (currentOfflinePolicy().onlineAllowed) bgmPlayer.refreshConfig()
                    onReadAloudAudioConfigChanged()
                }
            }
        }
        observeEvent<Boolean>(EventBus.READ_ALOUD_PANEL_ACTIVE) { active ->
            readAloudPanelActive = active
            updateFloatingWindowSuppression()
        }
        observeEvent<Boolean>(EventBus.APP_FOREGROUND_CHANGED) {
            updateFloatingWindowSuppression()
        }
        observeEvent<String>(EventBus.RECREATE) {
            floatingWindow?.refreshTheme()
            syncReadAloudFloatingWindow(requestPermission = false)
        }
        observeSharedPreferences { _, key ->
            if (key?.startsWith("aiReadAloudRole") == true ||
                key?.startsWith("aiReadAloudAutoCreate") == true ||
                key == PreferKey.aiReadAloudNextPreanalysis ||
                key == PreferKey.readAloudByPage ||
                key?.startsWith("aiProvider") == true || key?.startsWith("aiModel") == true) {
                discardNextRoleWork()
            }
            when (key) {
                PreferKey.ignoreAudioFocus,
                PreferKey.pauseReadAloudWhilePhoneCalls -> {
                    initPhoneStateListener()
                }
                PreferKey.showReadAloudFloatingBall -> {
                    syncReadAloudFloatingWindow(requestPermission = true)
                }
                PreferKey.readAloudWakeLock -> reconcileReadAloudWakeLocks()
                PreferKey.readAloudOfflineMode -> currentOfflinePolicy()
            }
        }
    }

    protected open fun onReadAloudAudioConfigChanged() = Unit

    protected open fun onReadAloudRateConfigChanged() = onReadAloudAudioConfigChanged()

    protected open fun onEngineAvailabilityChanged() {
        restartOrRebuildReadAloud()
    }

    protected fun speakerLoudnessInfo(cueIndex: Int = nowSpeak): ReadAloudSpeakerLoudnessManager.LoudnessInfo {
        return ReadAloudSpeakerLoudnessManager.infoFor(
            speechItems.getOrNull(cueIndex),
            speechRoutes.getOrNull(cueIndex)
        )
    }

    private fun restartOrRebuildReadAloud() {
        val targetClass = ReadAloud.resolveReadAloudClass()
        if (targetClass == this::class.java) {
            rebuildCurrentReadAloud()
            return
        }
        val (targetPageIndex, targetStartPos) = currentReadAloudStart() ?: return
        val shouldPlay = !pause
        playStop()
        postReadAloudPlaybackPhase(
            ReadAloudPlaybackState.PHASE_PREPARING,
            message = "刷新朗读引擎",
            playing = false,
            buffering = true
        )
        ReadAloud.refreshReadAloudClass()
        ReadAloud.play(appCtx, play = shouldPlay, pageIndex = targetPageIndex, startPos = targetStartPos)
        suppressNextStopEvent = true
        stopWithOriginRevoked()
    }

    protected fun rebuildCurrentReadAloud() {
        val (targetPageIndex, targetStartPos) = currentReadAloudStart() ?: return
        val shouldPlay = !pause
        playStop()
        newReadAloud(shouldPlay, targetPageIndex, targetStartPos)
    }

    private fun currentReadAloudStart(): Pair<Int, Int>? {
        val chapter = textChapter ?: return null
        val targetPageIndex = pageIndex
        val targetStartPos = (readAloudNumber - chapter.getReadLength(targetPageIndex) + paragraphStartPos)
            .coerceAtLeast(0)
        return targetPageIndex to targetStartPos
    }

    override fun onDestroy() {
        explicitStartOrigin.revoke()
        sleepTimer.cancel()
        val allowProgressUpload = currentOfflinePolicy().onlineAllowed
        offlineNetworkCallback?.let { callback ->
            (getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager)?.let { manager ->
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
        }
        offlineNetworkCallback = null
        chapterBgmWork?.cancel()
        preparingReadAloud?.cancel()
        coverWork?.cancel()
        offlineChapterNavigation?.cancel()
        if (activeInstance === this) {
            activeInstance = null
        }
        playbackBookUrl = ""
        playbackStateMutationVersion.incrementAndGet()
        previewPauseToken = null
        floatingWindow?.dispose()
        floatingWindow = null
        reconcileReadAloudWakeLocks(requestPlayback = false, destroyed = true)
        super.onDestroy()
        isRun = false
        pause = true
        abandonFocus()
        unregisterReceiver(broadcastReceiver)
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_STOPPED)
        bgmPlayer.release()
        if (suppressNextStopEvent) {
            suppressNextStopEvent = false
        } else {
            postEvent(EventBus.ALOUD_STATE, Status.STOP)
        }
        notificationManager.cancel(NotificationId.ReadAloudService)
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_STOPPED)
        mediaSessionCompat.release()
        discardNextRoleWork()
        if (!skipDestroyProgressUpload && allowProgressUpload) {
            ReadBook.uploadProgress(readAloudOwned = true)
        }
        unregisterPhoneStateListener(phoneStateListener)
        upNotificationJob?.invokeOnCompletion {
            notificationManager.cancel(NotificationId.ReadAloudService)
        }
    }

    override fun shouldStopOnTaskRemoved(): Boolean {
        if (isRun) {
            LogUtils.d("BaseReadAloudService", "keep read aloud service after task removed")
            return false
        }
        // This predicate is evaluated by BaseService immediately before its
        // task-removal stopSelf(). Keep ongoing playback attribution intact.
        explicitStartOrigin.revoke()
        return true
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        explicitStartOrigin.revoke()
        super.onTimeout(startId, fgsType)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val stopping = intent?.action == IntentAction.stop
        when (intent?.action) {
            IntentAction.play -> newReadAloud(
                intent.getBooleanExtra("play", true),
                intent.getIntExtra("pageIndex", ReadBook.durPageIndex),
                intent.getIntExtra("startPos", 0)
            )

            IntentAction.pause -> pauseReadAloud()
            IntentAction.resume -> {
                if (rolePlaybackBlocked && blockedRoleRetryRequiresExplicitPlay) {
                    newReadAloud(true, blockedPageIndex, blockedStartPos, explicitRoleRetry = true)
                } else resumeReadAloud()
            }
            IntentAction.upTtsSpeechRate -> upSpeechRate(true)
            IntentAction.prevParagraph -> prevP()
            IntentAction.nextParagraph -> nextP()
            IntentAction.moveTo -> moveToCue(
                cueIndex = intent.getIntExtra("cueIndex", -1),
                chapterPosition = intent.getIntExtra("chapterPosition", -1),
                expectedChapterIndex = intent.getIntExtra("expectedChapterIndex", -1),
                play = intent.getBooleanExtra("play", isPlay())
            )
            IntentAction.playFromPosition -> playFromPosition(
                bookUrl = intent.getStringExtra("bookUrl").orEmpty(),
                chapterIndex = intent.getIntExtra("chapterIndex", -1),
                chapterUrl = intent.getStringExtra("chapterUrl").orEmpty(),
                chapterPosition = intent.getIntExtra("chapterPosition", -1),
                originTicket = intent.getStringExtra(ReadAloudExplicitOrigin.EXTRA_TICKET)
            )
            IntentAction.prev -> prevChapter(
                continuePlayback = intent.getBooleanExtra("continuePlayback", true)
            )
            IntentAction.next -> nextChapter(
                continuePlayback = intent.getBooleanExtra("continuePlayback", true)
            )
            IntentAction.selectChapter -> selectChapter(
                chapterIndex = intent.getIntExtra("chapterIndex", -1),
                continuePlayback = intent.getBooleanExtra("continuePlayback", true)
            )
            IntentAction.addTimer -> addTimer()
            IntentAction.setTimer -> setTimer(intent.getIntExtra("minute", 0))
            IntentAction.stop -> {
                explicitStartOrigin.revoke()
                reconcileReadAloudWakeLocks(requestPlayback = false)
                sleepTimer.cancel()
                skipDestroyProgressUpload =
                    intent.getStringExtra(IntentAction.stopReason) == IntentAction.stopReasonBookSwitch
                stopWithOriginRevoked()
            }
        }
        if (stopping) {
            floatingWindow?.remove()
        } else {
            syncReadAloudFloatingWindow(requestPermission = true)
        }
        // BaseService logs intent.toUri(0), which serializes extras. Strip
        // only the process-local ticket from a copy; legacy extras and the
        // caller's Intent remain untouched.
        val legacyIntent = if (intent?.hasExtra(ReadAloudExplicitOrigin.EXTRA_TICKET) == true) {
            Intent(intent).apply { removeExtra(ReadAloudExplicitOrigin.EXTRA_TICKET) }
        } else intent
        return super.onStartCommand(legacyIntent, flags, startId)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        floatingWindow?.onConfigurationChanged()
        syncReadAloudFloatingWindow(requestPermission = false)
    }

    private fun newReadAloud(play: Boolean, pageIndex: Int, startPos: Int, explicitRoleRetry: Boolean = false) {
        if (!play) reconcileReadAloudWakeLocks(requestPlayback = false)
        val book = ReadBook.book
        val targetChapter = ReadBook.curTextChapter
        val bookUrl = book?.bookUrl
        val characterBookKey = book?.characterBookKey()
        val entryPolicy = currentOfflinePolicy(atSafeBoundary = true, notifyChange = false)
        if (entryPolicy.localOnly) discardNextRoleWork()
        preparingReadAloud?.cancel()
        val entry = beginNextRoleEntry(bookUrl, targetChapter, play)
        val handoff = entry.work
        val sessionId = entry.session
        val startMutation = entry.mutation
        pendingPreparation = PendingPreparation(play, pageIndex, startPos, startMutation)
        preparingReadAloud = execute(executeContext = IO) {
            if (!isCurrentOfflinePolicy(entryPolicy) || !isActiveSession(sessionId, bookUrl, targetChapter) ||
                (handoff != null && playbackStateMutationVersion.get() != startMutation)) return@execute
            withCurrentOfflinePolicy(entryPolicy) {
                if (!isActiveSession(sessionId, bookUrl, targetChapter))
                    throw OfflineReadAloudPolicyChangedException()
                rolePlaybackBlocked = false
                blockedRoleRetryRequiresExplicitPlay = false
                blockedPageIndex = pageIndex
                blockedStartPos = startPos
                this@BaseReadAloudService.pageIndex = pageIndex
                textChapter = targetChapter
            }
            val textChapter = targetChapter ?: run {
                launch(Main) {
                    if (!isCurrentOfflinePolicy(entryPolicy) || !isActiveSession(sessionId, bookUrl, targetChapter)) return@launch
                    pendingPreparation = null
                    markReadAloudStartUnavailable(pageIndex, startPos,
                        if (entryPolicy.localOnly) "离线朗读：本机没有可用章节正文" else "章节加载中")
                }
                return@execute
            }
            if (!textChapter.isCompleted) {
                launch(Main) {
                    if (!isCurrentOfflinePolicy(entryPolicy) || !isActiveSession(sessionId, bookUrl, targetChapter)) return@launch
                    pendingPreparation = null
                    markReadAloudStartUnavailable(pageIndex, startPos,
                        if (entryPolicy.localOnly) "离线朗读：本机没有可用章节正文" else "章节加载中")
                }
                return@execute
            }
            readAloudByPage = getPrefBoolean(PreferKey.readAloudByPage)
            val baseCues = textChapter.buildReadAloudCues(readAloudByPage)
            if (entryPolicy.localOnly && !hasRealReadAloudContent(baseCues.map { it.text })) {
                launch(Main) {
                    if (!isCurrentOfflinePolicy(entryPolicy) || !isActiveSession(sessionId, bookUrl, textChapter)) return@launch
                    pendingPreparation = null
                    markReadAloudStartUnavailable(pageIndex, startPos, "离线朗读：本机没有可用章节正文")
                }
                return@execute
            }
            postReadAloudPlaybackPhase(
                if (play) ReadAloudPlaybackState.PHASE_PREPARING else ReadAloudPlaybackState.PHASE_PAUSED,
                message = if (play && handoff != null) "等待下一章已有的角色预分析"
                    else if (play) "准备朗读" else ""
            )
            val roleContentList = baseCues.map { it.text }
            if (!AppConfig.aiReadAloudRoleEnabled && handoff != null) synchronized(nextRolePrewarmLock) {
                if (nextRoleWork === handoff) discardNextRoleWork()
            }
            var roleCacheKey: String? = null
            var readCachedRoles = if (entryPolicy.localOnly)
                offlineRolesRequested else AppConfig.aiReadAloudRoleEnabled
            var narratorOnly = false
            if (entryPolicy.localOnly) {
                roleCacheKey = if (readCachedRoles) exactLocalRoleCacheKey(textChapter, roleContentList) else null
                readCachedRoles = ReadAloudOfflinePolicy.contentPlan(entryPolicy, true, readCachedRoles,
                    roleCacheKey != null) == ReadAloudOfflinePolicy.ContentPlan.LOCAL_CACHED_ROLES
                narratorOnly = !readCachedRoles
            } else if (AppConfig.aiReadAloudRoleEnabled) {
                requireOnlineReadAloud(entryPolicy)
                val handedCandidate = handoff?.let { awaitHandedOffRole(it) }
                if (handoff != null && (playbackStateMutationVersion.get() != startMutation ||
                    !isActiveSession(sessionId, bookUrl, textChapter) || !isStillCurrentChapter(bookUrl, textChapter))) return@execute
                val promoted = handedCandidate?.let { candidate ->
                    try {
                        AiReadAloudRoleService.promoteNextCandidate(candidate, ReadBook.book, textChapter, roleContentList) {
                            handoff != null && nextRoleAnalysisOwner(handoff) &&
                                playbackStateMutationVersion.get() == startMutation &&
                                !pause && isActiveSession(sessionId, bookUrl, textChapter) &&
                                isStillCurrentChapter(bookUrl, textChapter)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                      catch (_: Exception) { null }
                }
                synchronized(nextRolePrewarmLock) {
                    if (handoff != null && nextRoleWork === handoff) discardNextRoleWork(consumed = promoted != null)
                }
                if (handoff != null && (playbackStateMutationVersion.get() != startMutation ||
                    !isActiveSession(sessionId, bookUrl, textChapter))) return@execute
                val holdPaid = !explicitRoleRetry && hasAbandonedPaidRole(bookUrl,textChapter.chapter.index)
                val allowNewRequest = !holdPaid && (!entry.natural || play)
                requireOnlineReadAloud(entryPolicy)
                val roleResult = promoted ?: AiReadAloudRoleService.ensurePlayableCache(
                    ReadBook.book, textChapter, roleContentList, allowNewRequest = allowNewRequest,
                    requestGuard = {
                        requireOnlineReadAloud(entryPolicy)
                        if (!isActiveSession(sessionId, bookUrl, textChapter) ||
                            !isStillCurrentChapter(bookUrl, textChapter) ||
                            playbackStateMutationVersion.get() != startMutation)
                            throw OfflineReadAloudPolicyChangedException()
                    },
                    forceGuardedOkHttp = entryPolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO
                )
                if (roleResult.status != AiReadAloudRoleState.STATUS_SUCCESS || roleResult.segmentCount <= 0) {
                    launch(Main) {
                        if (!isActiveSession(sessionId,bookUrl,textChapter) ||
                            playbackStateMutationVersion.get()!=startMutation) return@launch
                        if (!isCurrentOfflinePolicy(entryPolicy)) return@launch
                        pendingPreparation = null
                        markReadAloudStartBlocked(pageIndex, startPos,
                            if (holdPaid) "下一章预分析已发送请求但未能应用，可能已产生费用；点击继续可重新分析"
                            else roleResult.error.ifBlank { roleResult.message },
                            requiresExplicitRoleRetry = holdPaid)
                    }
                    return@execute
                }
                forgetConsumedPaidRole(bookUrl,textChapter.chapter.index)
                roleCacheKey = roleResult.cacheKey
                if (!isActiveSession(sessionId, bookUrl, textChapter) ||
                    !isStillCurrentChapter(bookUrl, textChapter)
                ) {
                    return@execute
                }
            }
            if (!isCurrentOfflinePolicy(entryPolicy)) return@execute
            val speechPlan = ReadAloudSpeechPlanner.build(
                bookUrl = characterBookKey,
                chapter = textChapter,
                baseCues = baseCues,
                multiRoleEnabled = readCachedRoles,
                roleCacheKey = roleCacheKey
            )
            if (!isActiveSession(sessionId, bookUrl, textChapter) ||
                !isStillCurrentChapter(bookUrl, textChapter)
            ) {
                return@execute
            }
            withCurrentOfflinePolicy(entryPolicy) {
                if (!isActiveSession(sessionId, bookUrl, textChapter) || !isStillCurrentChapter(bookUrl, textChapter))
                    throw OfflineReadAloudPolicyChangedException()
                offlineNarratorPlan = narratorOnly
                rolePlaybackBlocked = false
                readAloudCues = speechPlan.cues
                speechRoutes = speechPlan.routes
                speechItems = speechPlan.items
                readAloudPlanKey = ReadAloudSpeechPlanner.planKey(
                    bookUrl = characterBookKey,
                    chapter = textChapter,
                    cues = speechPlan.cues,
                    roleCacheKey = roleCacheKey
                )
                contentList = readAloudCues.map { it.text }
                if (contentList.isNotEmpty()) {
                    val startChapterPosition = textChapter.getReadLength(pageIndex) + startPos
                    nowSpeak = if (toLast) {
                        contentList.lastIndex
                    } else {
                        readAloudCues.indexForChapterPosition(startChapterPosition)
                    }.coerceIn(0, contentList.lastIndex)
                    syncReadAloudPositionToCue()
                    paragraphStartPos = (startChapterPosition - readAloudNumber)
                        .coerceIn(0, contentList.getOrNull(nowSpeak)?.length ?: 0)
                    this@BaseReadAloudService.pageIndex =
                        textChapter.getPageIndexByCharIndex(startChapterPosition)
                        .coerceAtLeast(0)
                }
                if (toLast) {
                    toLast = false
                }
            }
            chapterBgmWork?.cancel()
            if (AppConfig.aiReadAloudBgmEnabled && entryPolicy.onlineAllowed) {
                chapterBgmWork = lifecycleScope.launch(IO) {
                    requireOnlineReadAloud(entryPolicy)
                    AiReadAloudBgmService.ensureChapterAssignments(
                        ReadBook.book,
                        textChapter,
                        speechPlan.cues,
                        requestGuard = {
                            requireOnlineReadAloud(entryPolicy)
                            if (!isActiveSession(sessionId, bookUrl, textChapter) ||
                                !isStillCurrentChapter(bookUrl, textChapter))
                                throw OfflineReadAloudPolicyChangedException()
                        },
                        forceGuardedOkHttp = entryPolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO
                    )
                }
            }
            launch(Main) {
                if (!isActiveSession(sessionId, bookUrl, textChapter) || !isCurrentOfflinePolicy(entryPolicy)) return@launch
                pendingPreparation = null
                if (play && playbackStateMutationVersion.get() == startMutation) play()
                else pageChanged = true
            }
        }.onError {
            if (it is CancellationException) return@onError
            AppLog.put("启动朗读出错\n${it.localizedMessage}", it, true)
        }
    }

    private fun isStillCurrentChapter(bookUrl: String?, chapter: TextChapter): Boolean {
        val current = ReadBook.curTextChapter ?: return false
        return current.chapter.index == chapter.chapter.index &&
                current.chapter.url == chapter.chapter.url &&
                ReadBook.book?.bookUrl == bookUrl
    }

    private fun markReadAloudStartUnavailable(pageIndex: Int, startPos: Int, message: String) {
        rolePlaybackBlocked = false
        blockedPageIndex = pageIndex
        blockedStartPos = startPos
        readAloudCues = emptyList()
        speechRoutes = emptyList()
        speechItems = emptyList()
        contentList = emptyList()
        readAloudPlanKey = ""
        pause = true
        reconcileReadAloudWakeLocks(requestPlayback = false)
        pageChanged = true
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        postReadAloudPlaybackPhase(
            ReadAloudPlaybackState.PHASE_PAUSED,
            message = message,
            playing = false
        )
        postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
    }

    private fun markReadAloudStartBlocked(pageIndex: Int, startPos: Int, message: String = "",
                                          requiresExplicitRoleRetry: Boolean = false) {
        rolePlaybackBlocked = true
        blockedRoleRetryRequiresExplicitPlay = requiresExplicitRoleRetry
        blockedPageIndex = pageIndex
        blockedStartPos = startPos
        readAloudCues = emptyList()
        speechRoutes = emptyList()
        speechItems = emptyList()
        contentList = emptyList()
        readAloudPlanKey = ""
        pause = true
        reconcileReadAloudWakeLocks(requestPlayback = false)
        pageChanged = true
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        postReadAloudPlaybackPhase(
            ReadAloudPlaybackState.PHASE_PAUSED,
            message = message.ifBlank { "等待角色分配" }
        )
        postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
    }

    private fun prepareChapterTransition(continuePlayback: Boolean = true) {
        playStop()
        rolePlaybackBlocked = false
        nowSpeak = 0
        readAloudNumber = 0
        paragraphStartPos = 0
        pageIndex = 0
        readAloudCues = emptyList()
        speechRoutes = emptyList()
        speechItems = emptyList()
        contentList = emptyList()
        readAloudPlanKey = ""
        pause = !continuePlayback
        if (!continuePlayback) reconcileReadAloudWakeLocks(requestPlayback = false)
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(
            if (continuePlayback) PlaybackStateCompat.STATE_PLAYING
            else PlaybackStateCompat.STATE_PAUSED
        )
        postEvent(
            EventBus.ALOUD_STATE,
            if (continuePlayback) Status.PLAY else Status.PAUSE
        )
    }

    private fun queueNextChapterRoleCache() {
        val policy = currentOfflinePolicy()
        if (!policy.onlineAllowed) return
        val roleEnabled = AppConfig.aiReadAloudRoleEnabled && AppConfig.aiReadAloudNextPreanalysis
        if (!roleEnabled && !AppConfig.aiReadAloudBgmEnabled) return
        if (!isPlay() || contentList.isEmpty()) return
        val book = ReadBook.book ?: return
        val source = ReadBook.durChapterIndex
        val target = source + 1
        val session = activeSessionId
        if (target >= ReadBook.chapterSize || playbackBookUrl != book.bookUrl ||
            playbackChapterIndex != source) return
        synchronized(nextRolePrewarmLock) {
            val owner = NextChapterReadAloudOwner(book.bookUrl, source, target, session)
            if (abandonedPaidNext?.sameAdjacent(owner) == true) return
            if (lastNextRoleAttempt == owner) {
                val previous = nextRoleWork
                val adjacentReady = ReadBook.nextTextChapter?.let {
                    it.isCompleted && it.chapter.index == target && it.chapter.bookUrl == book.bookUrl
                } == true
                if (!roleEnabled || previous?.hasExistingCache == true ||
                    !canRearmNextRole(lastNextRoleRearm == owner,
                        previous == null || previous.job?.isCompleted == true,
                        previous?.lease?.dispatched == true, previous?.candidate != null, adjacentReady)) return
                lastNextRoleRearm = owner
            }
            lastNextRoleAttempt = owner
            discardNextRoleWork()
            // Discard itself may have retired a paid attempt from an older
            // playback session for this exact adjacent target.
            if (abandonedPaidNext?.sameAdjacent(owner) == true) return
            if (offlinePolicy?.epoch !== policy.epoch) return
            val work = NextRoleWork(owner, playbackStateMutationVersion.get(), policy)
            nextRoleWork = work
            work.job = lifecycleScope.launch(IO, start = CoroutineStart.LAZY) {
                try { prewarmNextChapterRoleCache(work) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* A paid incomplete analysis is not retried automatically. */ }
            }.also {
                it.invokeOnCompletion { work.completed.complete(work.candidate) }
                it.start()
            }
        }
    }

    private suspend fun prewarmNextChapterRoleCache(work: NextRoleWork) {
        fun owned() = offlinePolicy?.epoch === work.policy.epoch && work.policy.onlineAllowed && nextRoleSourceOwner(work)
        fun ready() = ReadBook.nextTextChapter?.takeIf {
            it.isCompleted && it.chapter.index == work.targetIndex &&
                it.chapter.bookUrl == work.bookUrl &&
                hasRealReadAloudContent(it.buildReadAloudCues(readAloudByPage).map { cue -> cue.text })
        }
        val readyChapter = awaitNextReadAloudChapter(::owned, ::ready,
            waitForInitialLoad = {
                repeat(5) { if (ready() == null && owned()) delay(1200) }
            },
            retryOnce = {
                // One bounded read retry; existing loader's generation gate refuses an active load.
                if (currentOfflinePolicy().onlineAllowed) withTimeoutOrNull(20_000L) {
                    ReadBook.retryNextReadAloudChapter(work.bookUrl, work.sourceIndex, work.targetIndex)
                    repeat(5) { if (ready() == null && owned()) delay(1000) }
                }
            }) ?: return
        val cues = readyChapter.buildReadAloudCues(readAloudByPage)
        if (cues.isEmpty() || !owned()) return
        synchronized(nextRolePrewarmLock) {
            if (!owned() || !work.lease.attachTarget(readyChapter,liveNextRolePosition())) return
            work.analysisDeadline = android.os.SystemClock.elapsedRealtime() + 120_000L
        }
        val book = ReadBook.book ?: return
        val multiRole = AppConfig.aiReadAloudRoleEnabled
        val actualCache = if (multiRole) AiReadAloudRoleService.cacheForPlayback(book, readyChapter, cues.map { it.text }) else null
        work.hasExistingCache = actualCache != null
        if (multiRole && AppConfig.aiReadAloudNextPreanalysis && actualCache == null) {
            val remaining = (work.analysisDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            val candidate = withTimeoutOrNull(remaining) {
                requireOnlineReadAloud(work.policy)
                AiReadAloudRoleService.prepareNextCandidate(book, readyChapter, cues.map { it.text },
                    onDispatch = { markNextRoleDispatch(work) },
                    forceGuardedOkHttp = work.policy.mode == ReadAloudOfflinePolicy.Mode.AUTO) {
                    freshNextRoleAnalysisOwner(work)
                }
            }
            if (candidate != null) synchronized(nextRolePrewarmLock) {
                if (nextRoleAnalysisOwner(work)) work.candidate = candidate
            }
        }
        // Role handoff never waits for unrelated speculative BGM work.
        work.completed.complete(work.candidate)
        // Existing exact/role-independent BGM prefetch stays in the old chapter-cache pipeline.
        // Never use uncommitted role segments as BGM cache input.
        if (AppConfig.aiReadAloudBgmEnabled && (!multiRole || actualCache != null) && owned()) {
            val prefetchPolicy = work.policy
            val speechPlan = ReadAloudSpeechPlanner.build(book.characterBookKey(), readyChapter,
                cues, multiRole, actualCache?.cacheKey)
            if (prefetchPolicy.onlineAllowed)
                AiReadAloudBgmService.ensureChapterAssignments(book, readyChapter, speechPlan.cues,
                    requestGuard = {
                        requireOnlineReadAloud(prefetchPolicy)
                        if (!owned()) throw OfflineReadAloudPolicyChangedException()
                    },
                    forceGuardedOkHttp = prefetchPolicy.mode == ReadAloudOfflinePolicy.Mode.AUTO)
        }
    }

    @SuppressLint("WakelockTimeout")
    open fun play() {
        playbackStateMutationVersion.incrementAndGet()
        previewPauseToken = null
        isRun = true
        pause = false
        reconcileReadAloudWakeLocks(requestPlayback = true)
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
        queueNextChapterRoleCache()
    }

    abstract fun playStop()

    @CallSuper
    open fun pauseReadAloud(abandonFocus: Boolean = true) {
        synchronized(nextRolePrewarmLock) {
            val work=nextRoleWork
            if (work != null && !work.lease.atSource && contentList.isEmpty()) {
                // A paused boundary wait must leave an explicit resumable state,
                // not an empty queue which an automatic focus resume can spin.
                rolePlaybackBlocked=true
                blockedRoleRetryRequiresExplicitPlay=work.lease.dispatched
                pageChanged=true
            }
            discardNextRoleWork()
        }
        playbackStateMutationVersion.incrementAndGet()
        previewPauseToken = null
        pause = true
        reconcileReadAloudWakeLocks(requestPlayback = false)
        if (abandonFocus) {
            abandonFocus()
        }
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED)
        postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
        if (currentOfflinePolicy().onlineAllowed) ReadBook.uploadProgress(readAloudOwned = true)
        doDs()
    }

    @SuppressLint("WakelockTimeout")
    @CallSuper
    open fun resumeReadAloud() {
        playbackStateMutationVersion.incrementAndGet()
        previewPauseToken = null
        if (resumeBlockedReadAloudIfNeeded()) return
        resumeReadAloudInternal()
    }

    protected fun resumeBlockedReadAloudIfNeeded(): Boolean {
        if (!rolePlaybackBlocked) return false
        if (blockedRoleRetryRequiresExplicitPlay) return true
        newReadAloud(true, blockedPageIndex, blockedStartPos)
        return true
    }

    private fun resumeReadAloudInternal() {
        pause = false
        // HTTP's existing-track resume calls ExoPlayer.play() directly rather
        // than play(). System TTS and changed-page HTTP already acquire only
        // after their real play entry, including initialization/focus checks.
        if (this is HttpReadAloudService && !pageChanged && contentList.isNotEmpty()) {
            reconcileReadAloudWakeLocks(requestPlayback = true)
        }
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PREPARING)
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
        // Only the retained HTTP track resumes without entering play().
        // System TTS and a changed HTTP page immediately call play(), which
        // advances the playback mutation and owns its own next-role queue.
        if (this is HttpReadAloudService && !pageChanged && contentList.isNotEmpty()) {
            queueNextChapterRoleCache()
        }
    }

    abstract fun upSpeechRate(reset: Boolean = false)

    fun upTtsProgress(progress: Int) {
        val cue = readAloudCues.getOrNull(nowSpeak)
        val snapshot = ReadAloudProgressState(
                bookUrl = playbackBookUrl,
                chapterIndex = playbackChapterIndex,
                chapterUrl = playbackChapterUrl,
                chapterPosition = progress.coerceAtLeast(0),
                cueIndex = nowSpeak,
                cueText = cue?.text.orEmpty(),
                cueStartPosition = cue?.chapterPosition ?: -1,
                sessionId = activeSessionId,
                planKey = readAloudPlanKey
        )
        latestReadAloudProgress = snapshot
        postEvent(EventBus.READ_ALOUD_PROGRESS, snapshot)
    }

    /** Capture only the live service plan item, optionally the exact current queue request. */
    protected fun currentRoleCueReceiptForDisplay(
        cueIndex: Int,
        expectedItem: ReadAloudSpeechPlanItem? = null,
        expectedChapter: TextChapter? = null
    ): ReadAloudRoleCueReceipt? {
        if (activeInstance !== this || !isRun) return null
        val session = activeSessionId
        val book = playbackBookUrl
        val chapterIndex = playbackChapterIndex
        val chapterUrl = playbackChapterUrl
        val plan = readAloudPlanKey
        val chapter = textChapter ?: return null
        val item = speechItems.getOrNull(cueIndex) ?: return null
        val cue = readAloudCues.getOrNull(cueIndex) ?: return null
        val identity = item.roleIdentityForDisplay ?: return null
        if ((expectedItem != null && expectedItem !== item) ||
            (expectedChapter != null && expectedChapter !== chapter) || item.index != cueIndex ||
            cue.index != cueIndex || item.cue !== cue || item.narrator ||
            item.roleType !in setOf("character", "thought") || item.characterId != identity.characterId ||
            chapter.chapter.index != chapterIndex || chapter.chapter.url.orEmpty() != chapterUrl) return null
        val receipt = ReadAloudRoleCueReceipt(book, chapterIndex, chapterUrl, session, plan,
            cueIndex, cue.key, identity)
        return receipt.takeIf { it.isExactFor(book, chapterIndex, chapterUrl, session, plan, cueIndex, cue.key) &&
            activeInstance === this && isRun && activeSessionId == session && playbackBookUrl == book &&
            playbackChapterIndex == chapterIndex && playbackChapterUrl == chapterUrl && readAloudPlanKey == plan &&
            textChapter === chapter && speechItems.getOrNull(cueIndex) === item && readAloudCues.getOrNull(cueIndex) === cue }
    }

    protected fun postReadAloudPlaybackPhase(
        phase: String,
        cueIndex: Int = nowSpeak,
        message: String = "",
        playing: Boolean? = null,
        buffering: Boolean = phase == ReadAloudPlaybackState.PHASE_BUFFERING,
        actualRouteJson: String = "",
        actualRouteFallback: Boolean = false,
        roleCueReceiptForDisplay: ReadAloudRoleCueReceipt? = null
    ) {
        val isPlaying = playing ?: when (phase) {
            ReadAloudPlaybackState.PHASE_PLAYING -> isPlay()
            ReadAloudPlaybackState.PHASE_PAUSED,
            ReadAloudPlaybackState.PHASE_STOPPED,
            ReadAloudPlaybackState.PHASE_ERROR -> false
            else -> null
        }
        val cue = readAloudCues.getOrNull(cueIndex)
        val state = ReadAloudPlaybackState(
            phase = phase,
            bookUrl = playbackBookUrl,
            chapterIndex = playbackChapterIndex,
            chapterUrl = playbackChapterUrl,
            cueIndex = cueIndex,
            cueCount = readAloudCues.size,
            cueChapterPosition = cue?.chapterPosition ?: -1,
            cueKey = cue?.key.orEmpty(),
            cueText = cue?.text.orEmpty(),
            planKey = readAloudPlanKey,
            message = message,
            playing = isPlaying,
            buffering = buffering,
            serviceRunning = isRun,
            sessionId = activeSessionId,
            actualRouteJson = actualRouteJson,
            actualRouteFallback = actualRouteFallback
        )
        state.withRoleCueReceiptForDisplay(roleCueReceiptForDisplay?.takeIf {
            phase == ReadAloudPlaybackState.PHASE_PLAYING && isPlaying == true && !buffering &&
                isPlay() && nowSpeak == cueIndex && it.isExactFor(state.bookUrl, state.chapterIndex,
                    state.chapterUrl, state.sessionId, state.planKey, state.cueIndex, state.cueKey) &&
                currentRoleCueReceiptForDisplay(cueIndex) == it
        })
        floatingPlaybackState = state
        if (currentOfflinePolicy().onlineAllowed) bgmPlayer.onPlaybackState(state)
        postEvent(
            EventBus.READ_ALOUD_PLAYBACK_STATE,
            state
        )
        lifecycleScope.launch(Main.immediate) {
            syncReadAloudFloatingWindow(requestPermission = false)
        }
    }

    private fun syncReadAloudFloatingWindow(requestPermission: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            lifecycleScope.launch(Main) {
                syncReadAloudFloatingWindow(requestPermission)
            }
            return
        }
        val window = floatingWindow ?: return
        if (!AppConfig.showReadAloudFloatingBall) {
            window.remove()
            return
        }
        if (!canDrawReadAloudFloatingWindow()) {
            window.remove()
            if (requestPermission) requestReadAloudFloatingWindowPermission()
            return
        }
        floatingWindowPermissionRequested = false
        val book = ReadBook.book
        val coverDisplay = book?.let { CoverDisplayResolver.resolve(it) }
        val playbackState = floatingPlaybackState
        val currentCueIndex = playbackState.cueIndex.coerceIn(
            0,
            readAloudCues.lastIndex.coerceAtLeast(0)
        )
        val chapterIndex = playbackState.chapterIndex
            .takeIf { it >= 0 }
            ?: ReadBook.durChapterIndex
        val chapterCount = ReadBook.chapterSize.coerceAtLeast(chapterIndex + 1)
        val chapterKey = "${book?.bookUrl.orEmpty()}:$chapterIndex"
        val textCues = buildFloatingTextCues(chapterKey, chapterIndex)
        val currentCue = readAloudCues.getOrNull(currentCueIndex)
        window.setSuppressed(shouldSuppressFloatingWindow())
        window.showOrUpdate(
            ReadAloudPlayerPanel.PlayerUiState(
                bookName = book?.name.orEmpty(),
                author = book?.author.orEmpty(),
                coverUrl = coverDisplay?.path,
                sourceOrigin = coverDisplay?.sourceOrigin,
                coverForcePath = coverDisplay?.forcePath ?: false,
                coverAllowNameOverlay = coverDisplay?.allowNameOverlay,
                chapterTitle = ReadBook.curTextChapter?.chapter?.title.orEmpty(),
                chapterIndexText = "${chapterIndex + 1}/$chapterCount",
                chapterIndex = chapterIndex,
                chapterCount = chapterCount,
                chapterPreview = buildFloatingChapterPreview(
                    bookUrl = book?.bookUrl,
                    currentIndex = chapterIndex,
                    chapterCount = chapterCount
                ),
                playing = playbackState.playing ?: isPlay(),
                playbackPhase = playbackState.phase,
                playbackBusy = playbackState.busy && !pause,
                serviceRunning = isRun && book != null,
                paragraphText = currentCue?.text.orEmpty(),
                paragraphIndex = currentCueIndex + 1,
                paragraphCount = textCues.size,
                textCues = textCues,
                currentCueIndex = currentCueIndex,
                chapterKey = chapterKey,
                paragraphKey = currentCue?.key.orEmpty(),
                foregroundActive = true,
                expanded = false,
                readMenuVisible = false
            )
        )
    }

    private fun updateFloatingWindowSuppression() {
        val suppressed = shouldSuppressFloatingWindow()
        LogUtils.d(
            TAG,
            "floating suppression panel=$readAloudPanelActive " +
                    "appForeground=${LifecycleHelp.isAppForeground()} suppressed=$suppressed"
        )
        floatingWindow?.setSuppressed(suppressed)
    }

    private fun shouldSuppressFloatingWindow(): Boolean {
        return ReadAloudFloatingWindowLayout.shouldSuppress(
            panelVisible = readAloudPanelActive,
            appForeground = LifecycleHelp.isAppForeground()
        )
    }

    private fun buildFloatingTextCues(
        chapterKey: String,
        chapterIndex: Int
    ): List<ReadAloudPlayerPanel.TextCueUi> {
        val first = readAloudCues.firstOrNull()
        val last = readAloudCues.lastOrNull()
        val key = listOf(
            chapterKey,
            activeSessionId.toString(),
            readAloudPlanKey,
            readAloudCues.size.toString(),
            first?.key.orEmpty(),
            last?.key.orEmpty()
        ).joinToString("|")
        if (floatingTextCueKey == key) return floatingTextCues
        floatingTextCues = readAloudCues.mapIndexed { index, cue ->
            ReadAloudPlayerPanel.TextCueUi(
                index = index + 1,
                text = cue.text,
                current = false,
                key = "$chapterKey:${cue.chapterPosition}:${cue.key}",
                sequence = chapterIndex * 100_000 + index,
                chapterPosition = cue.chapterPosition
            )
        }
        floatingTextCueKey = key
        return floatingTextCues
    }

    private fun buildFloatingChapterPreview(
        bookUrl: String?,
        currentIndex: Int,
        chapterCount: Int
    ): List<ReadAloudPlayerPanel.ChapterPreviewUi> {
        if (bookUrl.isNullOrBlank() || chapterCount <= 0) return emptyList()
        val key = "$bookUrl:$currentIndex:$chapterCount"
        if (floatingChapterPreviewKey == key) return floatingChapterPreview
        val start = (currentIndex - 8).coerceAtLeast(0)
        val end = (currentIndex + 9).coerceAtMost(chapterCount - 1)
        floatingChapterPreview = runCatching {
            appDb.bookChapterDao.getChapterList(bookUrl, start, end).map { chapter ->
                ReadAloudPlayerPanel.ChapterPreviewUi(
                    index = chapter.index,
                    title = chapter.title.ifBlank { "未命名章节" },
                    indexText = if (chapter.isVolume) "卷" else "${chapter.index + 1}/$chapterCount",
                    current = chapter.index == currentIndex,
                    volume = chapter.isVolume,
                    key = "$bookUrl:${chapter.index}:${chapter.title}"
                )
            }
        }.getOrDefault(emptyList())
        floatingChapterPreviewKey = key
        return floatingChapterPreview
    }

    private fun requestReadAloudFloatingWindowPermission() {
        if (floatingWindowPermissionRequested) return
        floatingWindowPermissionRequested = true
        PermissionsCompat.Builder()
            .addPermissions(Permissions.SYSTEM_ALERT_WINDOW)
            .rationale(R.string.read_aloud_floating_ball_permission_rationale)
            .onGranted {
                floatingWindowPermissionRequested = false
                if (lifecycleScope.isActive) {
                    syncReadAloudFloatingWindow(requestPermission = false)
                }
            }
            .onDenied {
                floatingWindowPermissionRequested = false
                AppConfig.showReadAloudFloatingBall = false
            }
            .onError {
                floatingWindowPermissionRequested = false
                AppConfig.showReadAloudFloatingBall = false
            }
            .request()
    }

    private fun canDrawReadAloudFloatingWindow(): Boolean {
        return android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M ||
                Settings.canDrawOverlays(this)
    }

    private fun openReadAloudPanelFromFloatingWindow() {
        val book = ReadBook.book ?: return
        runCatching {
            ReadAloudAppCapsuleHost.requestReadAloudPanelOpen(book.bookUrl)
            startActivityForBook(book) {
                putExtra("openReadAloudPanel", true)
            }
        }.onFailure {
            LogUtils.d(TAG, "open read aloud panel from floating window failed: ${it.localizedMessage}")
        }
    }

    protected open fun moveToCue(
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
        playStop()
        syncToCueIndex(targetIndex)
        upTtsProgress(readAloudNumber + 1)
        if (play) {
            play()
        } else {
            reconcileReadAloudWakeLocks(requestPlayback = false)
            pageChanged = true
            postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED, playing = false)
        }
    }

    private fun playFromPosition(
        bookUrl: String,
        chapterIndex: Int,
        chapterUrl: String,
        chapterPosition: Int,
        originTicket: String?
    ) {
        val requestedOriginPosition = ReadAloudStartPosition(bookUrl, chapterIndex, chapterUrl, chapterPosition)
        // Do not let a replaced/stopping service consume a newer owner's ticket.
        val admission = explicitStartOrigin.begin(requestedOriginPosition) {
            activeInstance === this && isRun
        }
        // Consume only in the exact still-owning service, even when the
        // explicit token itself mismatches the validated position.
        val origin = explicitStartOrigin.consumeForAdmission(admission,
            { activeInstance === this && isRun }
        ) { ReadAloudExplicitOrigin.registry.consume(originTicket, requestedOriginPosition) }
        val book = ReadBook.book ?: run {
            explicitStartOrigin.cancel(admission)
            return
        }
        if (book.bookUrl != bookUrl ||
            chapterIndex !in 0 until ReadBook.chapterSize ||
            chapterPosition < 0
        ) {
            explicitStartOrigin.cancel(admission)
            if (contentList.isEmpty()) stopWithOriginRevoked()
            return
        }

        // A new position request without an exact explicit start cannot inherit
        // old attribution. Actual playback behavior is unchanged.
        // Admission already cleared earlier attribution for this request.
        // Invalidate any asynchronous preparation from the old playback session before
        // changing the global ReadBook chapter state.
        synchronized(nextRolePrewarmLock) { pendingNaturalNext=null;discardNextRoleWork() }
        val pendingSessionId = beginReadAloudSession(bookUrl, null)
        prepareChapterTransition(continuePlayback = true)

        val originEligible = AtomicBoolean(true)
        fun failPendingRequest(message: String) {
            if (activeSessionId != pendingSessionId) return
            originEligible.set(false)
            explicitStartOrigin.cancel(admission)
            markReadAloudStartUnavailable(0, 0, message)
        }

        fun startWhenReady() {
            if (activeSessionId != pendingSessionId) return
            val latestBook = ReadBook.book ?: return
            val chapter = ReadBook.curTextChapter ?: return
            if (latestBook.bookUrl != bookUrl ||
                chapter.chapter.index != chapterIndex ||
                chapter.chapter.url != chapterUrl ||
                !chapter.isCompleted
            ) {
                failPendingRequest("无法加载选中的章节")
                return
            }
            val lastPage = chapter.lastPage
            if (lastPage == null || chapter.pageSize <= 0) {
                failPendingRequest("选中的章节没有可朗读内容")
                return
            }
            val chapterEndExclusive =
                (lastPage.chapterPosition + lastPage.text.length).coerceAtLeast(0)
            if (chapterEndExclusive <= 0) {
                failPendingRequest("选中的章节没有可朗读内容")
                return
            }
            val safePosition = chapterPosition.coerceIn(0, chapterEndExclusive - 1)
            val targetPageIndex = chapter.getPageIndexByCharIndex(safePosition)
                .coerceIn(0, chapter.lastIndex)
            val targetPageStart = chapter.getReadLength(targetPageIndex)
            val targetStartPos = (safePosition - targetPageStart).coerceAtLeast(0)
            ReadBook.durChapterPos = safePosition
            // The actual validated chapter/start must match the UI receipt.
            // A clamped position or a previously failed request gets no origin.
            explicitStartOrigin.adopt(
                admission, origin.takeIf { originEligible.get() && safePosition == chapterPosition },
                requestedOriginPosition
            ) { ownsOriginService(bookUrl) && activeSessionId == pendingSessionId }
            newReadAloud(
                play = true,
                pageIndex = targetPageIndex,
                startPos = targetStartPos
            )
        }

        val currentChapter = ReadBook.curTextChapter
        val exactCurrent = ReadBook.durChapterIndex == chapterIndex &&
            currentChapter?.chapter?.url == chapterUrl && currentChapter.isCompleted
        if (exactCurrent) {
            startWhenReady()
            return
        }

        // A restrictive policy must not enter the normal remote loader and
        // then wait for its absent callback. Keep the reader position intact.
        if (currentOfflinePolicy(atSafeBoundary = true).localOnly) {
            if (ReadBook.durChapterIndex != chapterIndex) {
                failPendingRequest("离线朗读：请先在阅读界面打开本地目标章节，再从选中位置朗读")
                return
            }
            offlineChapterNavigation?.cancel()
            offlineChapterNavigation = lifecycleScope.launch {
                val ready = ReadBook.prepareOfflineReadAloudChapter(chapterIndex)
                if (activeSessionId != pendingSessionId) return@launch
                if (ready) startWhenReady()
                else failPendingRequest("离线朗读：本机没有选中章节的可用正文")
            }
            return
        }

        lifecycleScope.launch {
            delay(READ_FROM_POSITION_TIMEOUT_MILLIS)
            if (activeSessionId == pendingSessionId) {
                failPendingRequest("从选中位置开始朗读超时")
            }
        }
        ReadBook.openChapter(
            index = chapterIndex,
            durChapterPos = chapterPosition,
            upContent = true,
            fromReadAloud = true,
            resumeReadAloudWhenLoaded = false,
            success = ::startWhenReady
        )
    }

    private fun prevP() {
        if (nowSpeak > 0) {
            playStop()
            if (!moveToPrevCue()) {
                toLast = true
                ReadBook.moveToPrevChapter(true, fromReadAloud = true)
                return
            }
            upTtsProgress(readAloudNumber + 1)
            play()
        } else {
            toLast = true
            ReadBook.moveToPrevChapter(true, fromReadAloud = true)
        }
    }

    private fun nextP() {
        if (nowSpeak < contentList.size - 1) {
            playStop()
            if (!moveToNextCue()) {
                nextChapter()
                return
            }
            upTtsProgress(readAloudNumber + 1)
            play()
        } else {
            nextChapter()
        }
    }

    private fun setTimer(minute: Int) {
        sleepTimer.replace(minute)
    }

    private fun addTimer() {
        setTimer(PlaybackSleepTimer.nextMinute(timeMinute))
    }

    /** Preserve the existing minute restart on paused TTS / service startup. */
    private fun doDs() {
        sleepTimer.replace(timeMinute)
    }

    /**
     * 请求音频焦点
     * @return 音频焦点
     */
    fun requestFocus(): Boolean {
        if (AppConfig.ignoreAudioFocus) {
            return true
        }
        val requestFocus = MediaHelp.requestFocus(mFocusRequest)
        if (!requestFocus) {
            pauseReadAloud(false)
            toastOnUi("未获取到音频焦点")
        }
        return requestFocus
    }

    /**
     * 放弃音频焦点
     */
    private fun abandonFocus() {
        AudioManagerCompat.abandonAudioFocusRequest(audioManager, mFocusRequest)
    }

    /**
     * 更新媒体状态
     */
    private fun upMediaSessionPlaybackState(state: Int) {
        mediaSessionCompat.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(MediaHelp.MEDIA_SESSION_ACTIONS)
                .setState(state, nowSpeak.toLong(), 1f)
                // 为系统媒体控件添加定时按钮
                .addCustomAction(
                    "ACTION_ADD_TIMER",
                    getString(R.string.set_timer),
                    R.drawable.ic_time_add_24dp
                )
                .build()
        )
    }

    /**
     * 初始化MediaSession, 注册多媒体按钮
     */
    @SuppressLint("UnspecifiedImmutableFlag")
    private fun initMediaSession() {
        mediaSessionCompat.setFlags(
            MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        mediaSessionCompat.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() {
                resumeReadAloud()
            }

            override fun onPause() {
                pauseReadAloud()
            }

            override fun onSkipToNext() {
                if (getPrefBoolean("mediaButtonPerNext", false)) {
                    nextChapter()
                } else {
                    nextP()
                }
            }

            override fun onSkipToPrevious() {
                if (getPrefBoolean("mediaButtonPerNext", false)) {
                    prevChapter()
                } else {
                    prevP()
                }
            }

            override fun onStop() {
                stopWithOriginRevoked()
            }

            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == "ACTION_ADD_TIMER") addTimer()
            }

            override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                return MediaButtonReceiver.handleIntent(
                    this@BaseReadAloudService, mediaButtonEvent
                )
            }
        })
        mediaSessionCompat.setMediaButtonReceiver(
            broadcastPendingIntent<MediaButtonReceiver>(Intent.ACTION_MEDIA_BUTTON)
        )
        mediaSessionCompat.isActive = true
    }

    private fun upMediaMetadata() {
        var nTitle: String = when {
            pause -> getString(R.string.read_aloud_pause)
            timeMinute > 0 -> getString(
                R.string.read_aloud_timer,
                timeMinute
            )

            else -> getString(R.string.read_aloud_t)
        }
        nTitle += ": ${ReadBook.book?.name}"
        val metadata = MediaMetadataCompat.Builder()
            .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, cover)
            .putText(MediaMetadataCompat.METADATA_KEY_TITLE, readAloudChapterTitle() ?: "null")
            .putText(MediaMetadataCompat.METADATA_KEY_ARTIST, nTitle)
            .putText(MediaMetadataCompat.METADATA_KEY_ALBUM, ReadBook.book?.author ?: "null")
//            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, nowSpeak.toLong())
            .build()
        mediaSessionCompat.setMetadata(metadata)
    }

    private fun readAloudChapterTitle(): String? {
        return ReadBook.curTextChapter?.chapter?.title?.takeIf { it.isNotBlank() }
    }

    /**
     * 注册多媒体按钮监听
     */
    private fun initBroadcastReceiver() {
        val intentFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(broadcastReceiver, intentFilter)
    }

    /**
     * 音频焦点变化
     */
    override fun onAudioFocusChange(focusChange: Int) {
        if (AppConfig.ignoreAudioFocus) {
            AppLog.put("忽略音频焦点处理(TTS)")
            return
        }
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (needResumeOnAudioFocusGain) {
                    AppLog.put("音频焦点获得,继续朗读")
                    resumeReadAloud()
                } else {
                    AppLog.put("音频焦点获得")
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                AppLog.put("音频焦点丢失,暂停朗读")
                pauseReadAloud()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                AppLog.put("音频焦点暂时丢失并会很快再次获得,暂停朗读")
                if (!pause) {
                    needResumeOnAudioFocusGain = true
                    pauseReadAloud(false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 短暂丢失焦点，这种情况是被其他应用申请了短暂的焦点希望其他声音能压低音量（或者关闭声音）凸显这个声音（比如短信提示音），
                AppLog.put("音频焦点短暂丢失,不做处理")
            }
        }
    }

    private fun upReadAloudNotification() {
        upNotificationJob = execute {
            try {
                upMediaMetadata()
                val notification = createNotification()
                notificationManager.notify(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
            }
        }
    }

    private fun createNotification(): NotificationCompat.Builder {
        var nTitle: String = when {
            pause -> getString(R.string.read_aloud_pause)
            timeMinute > 0 -> getString(
                R.string.read_aloud_timer,
                timeMinute
            )

            else -> getString(R.string.read_aloud_t)
        }
        nTitle += ": ${ReadBook.book?.name}"
        var nSubtitle = readAloudChapterTitle()
        if (nSubtitle.isNullOrBlank())
            nSubtitle = getString(R.string.read_aloud_s)
        val builder = NotificationCompat
            .Builder(this, AppConst.channelIdReadAloud)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setSmallIcon(R.drawable.ic_volume_up)
            .setSubText(getString(R.string.read_aloud))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(nTitle)
            .setContentText(nSubtitle)
            .setContentIntent(
                activityPendingIntent<ReadBookActivity>("activity")
            )
            .setVibrate(null)
            .setSound(null)
            .setLights(0, 0, 0)
        builder.setLargeIcon(cover)
        // 按钮定义：上一章、播放、停止、下一章、定时
        builder.addAction(
            R.drawable.ic_skip_previous,
            getString(R.string.previous_chapter),
            aloudServicePendingIntent(IntentAction.prev)
        )
        if (pause) {
            builder.addAction(
                R.drawable.ic_play_24dp,
                getString(R.string.resume),
                aloudServicePendingIntent(IntentAction.resume)
            )
        } else {
            builder.addAction(
                R.drawable.ic_pause_24dp,
                getString(R.string.pause),
                aloudServicePendingIntent(IntentAction.pause)
            )
        }
        builder.addAction(
            R.drawable.ic_skip_next,
            getString(R.string.next_chapter),
            aloudServicePendingIntent(IntentAction.next)
        )
        builder.addAction(
            R.drawable.ic_stop_black_24dp,
            getString(R.string.stop),
            aloudServicePendingIntent(IntentAction.stop)
        )
        builder.addAction(
            R.drawable.ic_time_add_24dp,
            getString(R.string.set_timer),
            aloudServicePendingIntent(IntentAction.addTimer)
        )
        builder.setStyle(androidx.media.app.NotificationCompat.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
            .setMediaSession(mediaSessionCompat.sessionToken)
        )
        return builder
    }

    /**
     * 更新通知
     */
    override fun startForegroundNotification() {
        execute {
            try {
                upMediaMetadata()
                val notification = createNotification()
                startForeground(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
                //创建通知出错不结束服务就会崩溃,服务必须绑定通知
                stopWithOriginRevoked()
            }
        }
    }

    abstract fun aloudServicePendingIntent(actionStr: String): PendingIntent?

    private fun offlineAdjacentNavigation(index: Int, continuePlayback: Boolean, forward: Boolean): Boolean {
        val snapshot = currentOfflinePolicy(atSafeBoundary = true, notifyChange = false)
        if (!snapshot.localOnly) return false
        if (index !in 0 until ReadBook.chapterSize) return false
        val bookUrl = ReadBook.book?.bookUrl
        val source = ReadBook.durChapterIndex
        val session = currentReadAloudSessionId
        offlineChapterNavigation?.cancel()
        offlineChapterNavigation = lifecycleScope.launch {
            val ready = ReadBook.prepareOfflineReadAloudChapter(index)
            if (bookUrl != ReadBook.book?.bookUrl || source != ReadBook.durChapterIndex ||
                session != currentReadAloudSessionId || !isCurrentOfflinePolicy(snapshot)) return@launch
            if (!ready) {
                pauseReadAloud()
                postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED,
                    message = "离线朗读：下一目标章节在本机没有可读正文，请联网或打开本地章节", playing = false)
                return@launch
            }
            synchronized(nextRolePrewarmLock) { pendingNaturalNext = null; discardNextRoleWork() }
            toLast = false
            prepareChapterTransition(continuePlayback)
            val moved = if (forward) ReadBook.moveToNextChapter(true, fromReadAloud = true)
                else ReadBook.moveToPrevChapter(true, toLast = false, fromReadAloud = true)
            if (!moved) markReadAloudStartUnavailable(pageIndex, paragraphStartPos,
                "离线朗读：本机章节已失效，请重新打开章节")
        }
        return true
    }

    open fun prevChapter(continuePlayback: Boolean = true) {
        if (offlineAdjacentNavigation(ReadBook.durChapterIndex - 1, continuePlayback, false)) return
        synchronized(nextRolePrewarmLock) { pendingNaturalNext=null;discardNextRoleWork() }
        toLast = false
        prepareChapterTransition(continuePlayback)
        ReadBook.moveToPrevChapter(true, toLast = false, fromReadAloud = true)
    }

    open fun nextChapter(continuePlayback: Boolean = true) {
        if (offlineAdjacentNavigation(ReadBook.durChapterIndex + 1, continuePlayback, true)) return
        if (continuePlayback) captureNextHandoff()
        else synchronized(nextRolePrewarmLock) { pendingNaturalNext=null;discardNextRoleWork() }
        ReadBook.upReadTime()
        AppLog.putDebug("${ReadBook.curTextChapter?.chapter?.title} 朗读结束跳转下一章并朗读")
        prepareChapterTransition(continuePlayback)
        if (!ReadBook.moveToNextChapter(true, fromReadAloud = true)) {
            synchronized(nextRolePrewarmLock) { pendingNaturalNext=null;discardNextRoleWork() }
            stopWithOriginRevoked()
        }
    }

    open fun selectChapter(chapterIndex: Int, continuePlayback: Boolean = true) {
        if (currentOfflinePolicy(atSafeBoundary = true).localOnly) {
            when (chapterIndex - ReadBook.durChapterIndex) {
                1 -> if (offlineAdjacentNavigation(chapterIndex, continuePlayback, true)) return
                -1 -> if (offlineAdjacentNavigation(chapterIndex, continuePlayback, false)) return
                0 -> return
            }
            pauseReadAloud()
            postReadAloudPlaybackPhase(ReadAloudPlaybackState.PHASE_PAUSED,
                message = "离线朗读：请先在阅读界面打开本地目标章节，再开始朗读", playing = false)
            return
        }
        synchronized(nextRolePrewarmLock) { pendingNaturalNext=null;discardNextRoleWork() }
        if (chapterIndex !in 0 until ReadBook.chapterSize) return
        prepareChapterTransition(continuePlayback)
        ReadBook.openChapter(
            chapterIndex,
            durChapterPos = 0,
            upContent = true,
            fromReadAloud = true,
            resumeReadAloudWhenLoaded = false
        ) {
            ReadBook.readAloud(play = continuePlayback, startPos = 0)
        }
    }

    private fun initPhoneStateListener() {
        val needRegister = AppConfig.ignoreAudioFocus && AppConfig.pauseReadAloudWhilePhoneCalls
        if (needRegister && registeredPhoneStateListener) {
            return
        }
        if (needRegister) {
            registerPhoneStateListener(phoneStateListener)
        } else {
            unregisterPhoneStateListener(phoneStateListener)
        }
    }

    private fun unregisterPhoneStateListener(l: PhoneStateListener) {
        if (registeredPhoneStateListener) {
            withReadPhoneStatePermission {
                telephonyManager.listen(l, PhoneStateListener.LISTEN_NONE)
                registeredPhoneStateListener = false
            }
        }
    }

    private fun registerPhoneStateListener(l: PhoneStateListener) {
        withReadPhoneStatePermission {
            telephonyManager.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            registeredPhoneStateListener = true
        }
    }

    private fun withReadPhoneStatePermission(block: () -> Unit) {
        try {
            block.invoke()
        } catch (_: SecurityException) {
            PermissionsCompat.Builder()
                .addPermissions(Permissions.READ_PHONE_STATE)
                .rationale(R.string.read_aloud_read_phone_state_permission_rationale)
                .onGranted {
                    try {
                        block.invoke()
                    } catch (_: SecurityException) {
                        LogUtils.d(TAG, "Grant read phone state permission fail.")
                    }
                }
                .request()
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    inner class ReadAloudPhoneStateListener : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            super.onCallStateChanged(state, phoneNumber)
            when (state) {
                TelephonyManager.CALL_STATE_IDLE -> {
                    if (needResumeOnCallStateIdle) {
                        AppLog.put("来电结束,继续朗读")
                        resumeReadAloud()
                    } else {
                        AppLog.put("来电结束")
                    }
                }

                TelephonyManager.CALL_STATE_RINGING -> {
                    if (!pause) {
                        AppLog.put("来电响铃,暂停朗读")
                        needResumeOnCallStateIdle = true
                        pauseReadAloud()
                    } else {
                        AppLog.put("来电响铃")
                    }
                }

                TelephonyManager.CALL_STATE_OFFHOOK -> {
                    AppLog.put("来电接听,不做处理")
                }
            }
        }
    }

}


/** Small injectable boundary: policy tests exercise the actual acquisition and
 * release decisions without pretending to hold Android hardware locks. */
internal interface ReadAloudLockAccess {
    val isHeld: Boolean
    fun acquire()
    fun release()
}

internal class ReadAloudWakeLockController(
    private val cpu: Lazy<ReadAloudLockAccess?>,
    private val wifi: Lazy<ReadAloudLockAccess?>,
    private val onFailure: (Exception) -> Unit
) {
    private var playbackRequested = false
    private var disposed = false

    @Synchronized
    fun reconcile(
        enabled: Boolean,
        owner: Boolean,
        running: Boolean,
        paused: Boolean,
        requestPlayback: Boolean? = null,
        destroyed: Boolean = false
    ) {
        if (destroyed) disposed = true
        if (disposed || !owner || paused || !running) playbackRequested = false
        else if (requestPlayback != null) playbackRequested = requestPlayback

        val shouldHold = enabled && owner && running && !paused && playbackRequested && !disposed
        update(cpu, shouldHold)
        update(wifi, shouldHold)
    }

    private fun update(resource: Lazy<ReadAloudLockAccess?>, shouldHold: Boolean) {
        // Releasing/disabled states never create a new platform lock.
        if (!shouldHold && !resource.isInitialized()) return
        try {
            val lock = resource.value ?: return
            if (shouldHold && !lock.isHeld) lock.acquire()
            else if (!shouldHold && lock.isHeld) lock.release()
        } catch (error: Exception) {
            // One unavailable lock should not block playback or sibling cleanup.
            onFailure(error)
        }
    }
}
