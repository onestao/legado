package io.legado.app.ui.book.read

import androidx.activity.OnBackPressedCallback
import io.legado.app.ui.widget.compose.LegadoComposeTheme

import android.app.Activity
import android.app.Application
import android.graphics.Color as AndroidColor
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import com.jeremyliao.liveeventbus.LiveEventBus
import io.legado.app.constant.EventBus
import io.legado.app.constant.Status
import io.legado.app.help.CoverDisplayResolver
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.utils.LogUtils
import io.legado.app.utils.startActivityForBook
import java.lang.ref.WeakReference

/**
 * Displays the same M3E + Liquid Glass floating read-aloud capsule across
 * non-reader app screens (bookshelf, discover, search, settings, etc.) when
 * [AppConfig.readAloudCapsuleGlobalInApp] is enabled and [BaseReadAloudService.isRun] is true.
 *
 * Attached to the Activity's DecorView while sampling [android.R.id.content], so
 * [io.legado.app.ui.widget.StableLiquidGlassView] gets live refraction/blur with zero
 * self-sampling recursion and without requiring SYSTEM_ALERT_WINDOW permission.
 */
object ReadAloudAppWideCapsuleController : Application.ActivityLifecycleCallbacks {

    private const val TAG = "ReadAloudAppWideCapsule"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var installed = false
    private var observersRegistered = false
    private var resumedActivityRef: WeakReference<AppCompatActivity>? = null
    private var activeActivityRef: WeakReference<AppCompatActivity>? = null
    private var activeOverlay: ReadAloudAppWideOverlayView? = null
    @Volatile
    private var latestPlaybackState: ReadAloudPlaybackState? = null

    private val aloudStateObserver = Observer<Int> { status ->
        if (status == Status.STOP) {
            latestPlaybackState = null
        }
        syncCurrentActivity()
    }

    private val playbackStateObserver = Observer<ReadAloudPlaybackState> { state ->
        latestPlaybackState = state
        syncCurrentActivity()
    }

    private val timerObserver = Observer<Int> {
        syncCurrentActivity()
    }

    private val configChangedObserver = Observer<Bundle> {
        syncCurrentActivity()
    }

    private val recreateObserver = Observer<String> {
        syncCurrentActivity()
    }

    fun install(application: Application) {
        if (installed) return
        installed = true
        application.registerActivityLifecycleCallbacks(this)
    }

    fun requestSync() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncCurrentActivity()
        } else {
            mainHandler.post(::syncCurrentActivity)
        }
    }

    private fun ensureObservers() {
        if (observersRegistered) return
        observersRegistered = true
        runCatching {
            LiveEventBus.get<Int>(EventBus.ALOUD_STATE).observeForever(aloudStateObserver)
            LiveEventBus.get<ReadAloudPlaybackState>(EventBus.READ_ALOUD_PLAYBACK_STATE)
                .observeForever(playbackStateObserver)
            LiveEventBus.get<Int>(EventBus.READ_ALOUD_DS).observeForever(timerObserver)
            LiveEventBus.get<Bundle>(EventBus.READ_ALOUD_CONFIG_CHANGED)
                .observeForever(configChangedObserver)
            LiveEventBus.get<String>(EventBus.RECREATE).observeForever(recreateObserver)
        }.onFailure {
            observersRegistered = false
            LogUtils.d(TAG, "register app-wide capsule observers failed: ${it.localizedMessage}")
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) {
        ensureObservers()
        val compat = activity as? AppCompatActivity
        resumedActivityRef = compat?.let(::WeakReference)
        // Activity callbacks can precede ViewTreeLifecycleOwner.ON_RESUME. Wait for that
        // dispatch; an intervening pause clears the reference and invalidates this attach.
        mainHandler.post {
            if (resumedActivityRef?.get() === compat) syncCurrentActivity()
        }
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumedActivityRef?.get() === activity) {
            resumedActivityRef = null
        }
        // Playback/config callbacks are observeForever listeners. Never mount into a paused
        // Activity, nor retain this transient composition through its ON_STOP/ON_RESUME cycle.
        if (activeActivityRef?.get() === activity) {
            detachOverlay()
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (activeActivityRef?.get() === activity) {
            detachOverlay()
        }
        if (resumedActivityRef?.get() === activity) {
            resumedActivityRef = null
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        if (activeActivityRef?.get() === activity) {
            detachOverlay()
        }
        if (resumedActivityRef?.get() === activity) {
            resumedActivityRef = null
        }
    }

    private fun syncCurrentActivity() {
        val activity = resumedActivityRef?.get()
            ?.takeIf {
                !it.isFinishing && !it.isDestroyed &&
                    it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
        val shouldShow = activity != null && ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
            activitySimpleName = activity::class.java.simpleName,
            globalInAppEnabled = AppConfig.readAloudCapsuleGlobalInApp,
            serviceRunning = BaseReadAloudService.isRun
        )
        if (!shouldShow || activity == null) {
            detachOverlay()
            return
        }
        val currentAttached = activeActivityRef?.get()
        if (currentAttached !== activity || activeOverlay == null) {
            detachOverlay()
            attachOverlay(activity)
        }
        activeOverlay?.syncFromService(latestPlaybackState)
        ReadAloudAppCapsuleHost.updateAppWideCapsuleActive(activeOverlay != null)
    }

    private fun attachOverlay(activity: AppCompatActivity) {
        val decor = activity.window?.decorView as? FrameLayout ?: return
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val overlay = ReadAloudAppWideOverlayView(
            activity = activity,
            sampleSource = contentRoot,
            bottomMarginDp = if (activity is MainActivity) 84 else 26,
            onStopped = { detachOverlay() }
        )
        runCatching {
            decor.addView(
                overlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            activeActivityRef = WeakReference(activity)
            activeOverlay = overlay
        }.onFailure {
            overlay.dispose()
            LogUtils.d(TAG, "attach app-wide capsule failed: ${it.localizedMessage}")
            activeActivityRef = null
            activeOverlay = null
        }
    }

    private fun detachOverlay() {
        val overlay = activeOverlay
        activeOverlay = null
        activeActivityRef = null
        if (overlay != null) {
            overlay.dispose()
            (overlay.parent as? ViewGroup)?.let { parent ->
                runCatching { parent.removeView(overlay) }
            }
        }
        ReadAloudAppCapsuleHost.updateAppWideCapsuleActive(false)
    }
}

private class ReadAloudAppWideOverlayView(
    private val activity: AppCompatActivity,
    private val sampleSource: ViewGroup,
    private val bottomMarginDp: Int,
    private val onStopped: () -> Unit
) : FrameLayout(activity) {

    private val composition = ReaderTransientComposition(activity, sampleSource)
    private val composeView = composition.view
    private val capsuleBounds = RectF()
    private val quickPopoverBounds = RectF()
    private var swallowingDismissGesture = false

    private var uiState by mutableStateOf(buildUiState(null, foreground = true))
    private var style by mutableStateOf(ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle))
    private var primaryTone by mutableStateOf(
        ReadAloudCapsulePrimaryTone.fromPref(AppConfig.readAloudCapsulePrimaryTone)
    )
    private var side by mutableIntStateOf(AppConfig.readAloudInReaderSide)
    private var yPercent by mutableIntStateOf(AppConfig.readAloudInReaderYPercent)
    private var autoFold by mutableStateOf(AppConfig.readAloudCapsuleAutoFold)
    private var folded by mutableStateOf(AppConfig.readAloudCapsuleAutoFold)
    private var interactionVersion by mutableIntStateOf(0)
    private var quickPopoverVisible by mutableStateOf(false)
    private val popoverBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { dismissQuickPopover() }
    }
    private var surfaceBgArgb by mutableIntStateOf(resolveAppSurfaceColor())

    init {
        setBackgroundColor(AndroidColor.TRANSPARENT)
        activity.onBackPressedDispatcher.addCallback(activity, popoverBack)
        addView(
            composeView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        composeView.setContent {
            LegadoComposeTheme {
            ReadAloudInReaderCapsuleOverlay(
                state = uiState,
                style = style,
                primaryTone = primaryTone,
                readerBgArgb = surfaceBgArgb,
                side = side,
                yPercent = yPercent,
                folded = folded,
                autoFold = autoFold,
                interactionVersion = interactionVersion,
                quickPopoverVisible = quickPopoverVisible,
                glassSampleSource = sampleSource,
                isEpubMode = false,
                onFoldedChange = ::updateFolded,
                onInteraction = ::noteInteraction,
                onToggleQuickPopover = ::toggleQuickPopover,
                onDismissQuickPopover = ::dismissQuickPopover,
                onPersistPosition = ::persistPosition,
                onCapsuleBounds = { capsuleBounds.set(it) },
                onPopoverBounds = { quickPopoverBounds.set(it) },
                onExpand = ::expandToReader,
                onPlayPause = ::togglePlayPause,
                onStop = ::stopPlayback,
                onPrevParagraph = { ReadAloud.prevParagraph(activity) },
                onNextParagraph = { ReadAloud.nextParagraph(activity) },
                onOpenSettings = ::openSettings,
                onStepSpeechRate = ::stepSpeechRate,
                onCycleTimer = ::cycleTimer,
                bottomMarginDp = bottomMarginDp.dp
            )
            }
        }
    }

    fun syncFromService(playbackState: ReadAloudPlaybackState?) {
        style = ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle)
        primaryTone = ReadAloudCapsulePrimaryTone.fromPref(AppConfig.readAloudCapsulePrimaryTone)
        side = AppConfig.readAloudInReaderSide
        yPercent = AppConfig.readAloudInReaderYPercent
        autoFold = AppConfig.readAloudCapsuleAutoFold
        surfaceBgArgb = resolveAppSurfaceColor()
        if (style != ReadAloudCapsuleStyle.B1_COMPACT_4 && quickPopoverVisible) {
            dismissQuickPopover()
        }
        uiState = buildUiState(playbackState, foreground = true)
    }

    fun dispose() {
        dismissQuickPopover()
        popoverBack.remove()
        capsuleBounds.setEmpty()
        composition.dispose()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swallowingDismissGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                swallowingDismissGesture = false
            }
            return true
        }
        when (
            ReadAloudCapsuleLogic.resolveTouchAction(
                actionMasked = ev.actionMasked,
                x = ev.x,
                y = ev.y,
                capsuleBounds = FloatBounds.fromRectF(capsuleBounds),
                quickPopoverVisible = quickPopoverVisible,
                quickPopoverBounds = FloatBounds.fromRectF(quickPopoverBounds)
            )
        ) {
            CollapsedTouchAction.PASS_THROUGH -> return false
            CollapsedTouchAction.DISMISS_POPOVER_AND_CONSUME -> {
                swallowingDismissGesture = true
                dismissQuickPopover()
                noteInteraction()
                return true
            }
            CollapsedTouchAction.CONSUME -> Unit
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun resolveAppSurfaceColor(): Int {
        val fallback = if (AppConfig.isNightTheme) {
            AndroidColor.rgb(20, 23, 29)
        } else {
            AndroidColor.rgb(245, 246, 248)
        }
        return runCatching {
            val bg = activity.backgroundColor
            if (AndroidColor.alpha(bg) > 0) bg else fallback
        }.getOrDefault(fallback)
    }

    private fun buildUiState(
        playbackState: ReadAloudPlaybackState?,
        foreground: Boolean
    ): ReadAloudPlayerPanel.PlayerUiState {
        val book = ReadBook.book
        val coverDisplay = book?.let { CoverDisplayResolver.resolve(it) }
        val isPlaying = playbackState?.playing ?: BaseReadAloudService.isPlay()
        val isBusy = playbackState?.let { it.busy && !BaseReadAloudService.pause } == true
        return ReadAloudPlayerPanel.PlayerUiState(
            bookName = book?.name.orEmpty(),
            author = book?.author.orEmpty(),
            coverUrl = coverDisplay?.path,
            sourceOrigin = coverDisplay?.sourceOrigin,
            coverForcePath = coverDisplay?.forcePath ?: false,
            coverAllowNameOverlay = coverDisplay?.allowNameOverlay,
            playing = isPlaying,
            playbackPhase = playbackState?.phase ?: if (isPlaying) {
                ReadAloudPlaybackState.PHASE_PLAYING
            } else {
                ReadAloudPlaybackState.PHASE_PAUSED
            },
            playbackBusy = isBusy,
            serviceRunning = BaseReadAloudService.isRun,
            timerMinute = BaseReadAloudService.timeMinute,
            speechRate = AppConfig.ttsSpeechRatePercent,
            followSystemSpeechRate = AppConfig.ttsFlowSys,
            foregroundActive = foreground,
            expanded = false,
            panelPhase = ReadAloudPlayerPanel.PanelPhase.Collapsed
        )
    }

    private fun updateFolded(next: Boolean) {
        if (next) {
            dismissQuickPopover()
        } else {
            interactionVersion++
        }
        folded = next
    }

    private fun noteInteraction() {
        interactionVersion++
    }

    private fun toggleQuickPopover() {
        if (style != ReadAloudCapsuleStyle.B1_COMPACT_4 || folded) return
        noteInteraction()
        if (quickPopoverVisible) {
            dismissQuickPopover()
        } else {
            quickPopoverVisible = true
            popoverBack.isEnabled = true
        }
    }

    private fun dismissQuickPopover() {
        quickPopoverVisible = false
        popoverBack.isEnabled = false
        quickPopoverBounds.setEmpty()
    }

    private fun persistPosition(nextSide: Int, nextYPercent: Int) {
        val safeSide = nextSide.coerceIn(0, 1)
        val safePercent = nextYPercent.coerceIn(0, 100)
        side = safeSide
        yPercent = safePercent
        AppConfig.readAloudInReaderSide = safeSide
        AppConfig.readAloudInReaderYPercent = safePercent
    }

    private fun expandToReader() {
        dismissQuickPopover()
        val book = ReadBook.book ?: return
        runCatching {
            ReadAloudAppCapsuleHost.requestReadAloudPanelOpen(book.bookUrl)
            activity.startActivityForBook(book) {
                putExtra("openReadAloudPanel", true)
            }
        }
    }

    private fun togglePlayPause() {
        noteInteraction()
        if (!BaseReadAloudService.isRun) return
        if (BaseReadAloudService.isPlay()) {
            ReadAloud.pause(activity)
            uiState = uiState.copy(playing = false)
        } else {
            ReadAloud.resume(activity)
            uiState = uiState.copy(playing = true)
        }
    }

    private fun stopPlayback() {
        dismissQuickPopover()
        ReadAloud.stop(activity)
        onStopped()
    }

    private fun openSettings() {
        dismissQuickPopover()
        runCatching {
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.HOME)
        }
    }

    private fun stepSpeechRate(delta: Int) {
        noteInteraction()
        val baseRate = if (AppConfig.ttsFlowSys) AppConfig.defaultSpeechRatePercent else AppConfig.ttsSpeechRatePercent
        if (AppConfig.ttsFlowSys) {
            AppConfig.ttsFlowSys = false
        }
        val nextRate = ReadAloudCapsuleLogic.stepSpeechRate(baseRate, delta)
        AppConfig.ttsSpeechRatePercent = nextRate
        ReadAloud.upTtsSpeechRate(activity)
        uiState = uiState.copy(
            speechRate = nextRate,
            followSystemSpeechRate = false
        )
    }

    private fun cycleTimer() {
        noteInteraction()
        val current = BaseReadAloudService.timeMinute.takeIf { it > 0 } ?: 0
        val next = ReadAloudCapsuleLogic.nextTimerMinute(current)
        AppConfig.ttsTimer = next
        ReadAloud.setTimer(activity, next)
        uiState = uiState.copy(timerMinute = next)
    }
}
