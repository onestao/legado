package io.legado.app.ui.book.read

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.library.LibraryCloudState
import io.legado.app.help.book.isEpub
import io.legado.app.help.book.usesDirectReader
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.source.getSourceType
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.UiGlassPolicy
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.rememberUiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.ui.book.read.config.rememberReaderMenuDialogStyle
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.book.read.config.ReaderExactMemo
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.legado.app.model.ReadBook
import io.legado.app.model.SourceCallBack
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.GlassContentRevisionSource
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.utils.activity
import io.legado.app.utils.buildMainHandler
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.openUrl
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.startActivity

class ReadMenu @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    // region Public API
    var canShowMenu: Boolean = false

    /** Only the real sibling reader page, never a root containing the menu. */
    fun setGlassSampleSource(source: ViewGroup?) {
        if(readerMenuGlassSourceState!==source)invalidateRetainedMenuForRoute()
        readerMenuGlassSourceState = source
    }

    fun reset() {
        updateColorConfig()
        updateButtonLayout()
        upBookView()
        upSeekBar()
    }

    fun refreshMenuColorFilter() {
        updateColorConfig()
    }

    fun upBrightnessState() {
        brightnessAuto = context.getPrefBoolean("brightnessAuto", true) || !showBrightnessView
        setScreenBrightness(AppConfig.readBrightness.toFloat())
    }

    fun setScreenBrightness(value: Float) {
        activity?.run {
            fun setBrightness(v: Float) {
                val params = window.attributes
                params.screenBrightness = v
                window.attributes = params
            }
            val autoBrightness = BRIGHTNESS_OVERRIDE_NONE
            if (brightnessAuto || value == autoBrightness) {
                setBrightness(autoBrightness)
                return
            }
            val brightness = if (value < 1f) 0.004f else value / 255f
            var isSunMax = false
            if (brightness == 1f) {
                val sysBrightness = getCurrentBrightness(context)
                if (sysBrightness == 255) {
                    isSunMax = true
                }
            }
            if (isSunMax) {
                contentObserver = object : ContentObserver(buildMainHandler()) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        super.onChange(selfChange, uri)
                        if (contentObserver == null) return
                        if (uri == Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)) {
                            val sysBrightness = getCurrentBrightness(context)
                            if (sysBrightness < 200) {
                                setBrightness(brightness)
                                contentObserver?.let {
                                    context.contentResolver.unregisterContentObserver(it)
                                }
                                contentObserver = null
                            } else if (sysBrightness < 255) {
                                setBrightness(brightness)
                            } else {
                                setBrightness(autoBrightness)
                            }
                        }
                    }
                }
                val brightnessUri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)
                context.contentResolver.registerContentObserver(
                    brightnessUri, false, contentObserver!!
                )
                setBrightness(autoBrightness)
            } else {
                setBrightness(brightness)
            }
        }
    }

    fun runMenuIn(anim: Boolean = !AppConfig.isEInkMode) {
        if (!mayReopenReaderMenu(closeEpoch != null, onMenuOutEnd != null)) return
        val reopening = closeEpoch != null
        routeChrome.open()
        onMenuOutEnd = null
        menuAnimationEnabled = readerMotionEnabled(context, anim)
        // Withhold a fresh optical presentation before the first visible frame.
        // Repeated show requests while already mounted must not restart admission.
        if (!presentationStarted) beginMenuPresentation()
        else if (reopening && activeDirectionalMotion != null) {
            stopDirectionalAnimator()
            directionalMotionGeneration++
            directionalAbortPosted=false
            directionalHideDeferred=false
        }
        if (reopening || visibility != VISIBLE) callBack.onMenuShow()
        this.visibility = VISIBLE
        // ComposeView may compose immediately on attach. Supply the final
        // opening targets before a fresh mount rather than compose an empty
        // menu and then populate it in a second cold pass.
        topMenuVisibility.targetState = true
        bottomMenuVisibility.targetState = true
        // Request the system bars before mounting: their actual inset delivery is asynchronous.
        callBack.upSystemUiVisibility()
        if (io.legado.app.BuildConfig.DEBUG && presentationStarted &&
            openingPhase != ReaderMenuOpeningPhase.LEGACY_SOLID) {
            openingStageTrace?.let { stage ->
                if (stage.mountStartMs == null)
                    openingStageTrace = stage.copy(mountStartMs = SystemClock.uptimeMillis())
            }
        }
        val mountEpoch = presentationEpoch
        menuComposition.mount(if (io.legado.app.BuildConfig.DEBUG) { stage ->
            noteOpeningDetail(stage, mountEpoch, composition = false)
        } else null)
        if (io.legado.app.BuildConfig.DEBUG && presentationStarted &&
            mountEpoch == presentationEpoch) {
            openingStageTrace?.let { stage ->
                if (stage.mountFinishedMs == null && stage.mountStartMs != null)
                    openingStageTrace = stage.copy(mountFinishedMs = SystemClock.uptimeMillis())
            }
            // First commit may run synchronously inside addView, or after mount.
            tryLogOpeningStageSummary(mountEpoch)
        }
        // The fresh Compose child must be attached when insets are requested.
        // Its first layout already has the measured stable platform fallback below.
        ViewCompat.requestApplyInsets(this)
        if(reopening && !menuDrawWithheld) activeDirectionalMotion?.let {
            if(menuAnimationEnabled) animateDirectional(1f,null)
            else if(!handleRejectedPreviewMotionStart(it,1f,null)) {
                previewSettledDrawObserved=false
                it.motionProofRequired=true;setDirectionalInputBlocked(true);it.update(1f);armRegularMotionGuard();invalidate()
            }
        }
        if (!LocalConfig.readMenuHelpVersionIsLast) callBack.showHelp()
    }

    fun runMenuOut(anim: Boolean = !AppConfig.isEInkMode, onMenuOutEnd: (() -> Unit)? = null) {
        if (closeEpoch != null) {
            if (this.onMenuOutEnd == null) this.onMenuOutEnd = onMenuOutEnd
            return
        }
        if (routeChrome.snapshot.phase == ReaderRouteChromePhase.HIDDEN) {
            onMenuOutEnd?.invoke()
            return
        }
        val token = routeChrome.beginClose()
        clearSolidRetention(4)
        cancelFaultCommit()
        stopStagedEntrance(reset = false)
        cancelOpeningLayoutAdmission()
        if (io.legado.app.BuildConfig.DEBUG) cancelFirstVisibleFrameForTest()
        this.onMenuOutEnd = onMenuOutEnd
        menuAnimationEnabled = readerMotionEnabled(context, anim)
        activeDirectionalMotion?.let { motion ->
            stopDirectionalAnimator()
            if(!menuDrawWithheld && menuAnimationEnabled && visibility==VISIBLE && motion.fraction>0f) {
                directionalHideDeferred=true
                animateDirectional(0f,token)
                return
            }
            setDirectionalInputBlocked(true)
            // Nonanimated close does not need a fresh displaced recording if
            // its old opt-in route was already replaced while settled.
            if(!previewRouteLost()) {
                previewSettledDrawObserved=false
                motion.update(0f)
            }
        }
        callBack.onMenuHide()
        topMenuVisibility.targetState = false
        bottomMenuVisibility.targetState = false
        if (menuDrawWithheld || !menuAnimationEnabled || visibility != VISIBLE ||
            (topMenuVisibility.isIdle && bottomMenuVisibility.isIdle &&
                !topMenuVisibility.currentState && !bottomMenuVisibility.currentState)) post { finishMenuOut(token) }
    }

    private fun finishMenuOut(token: Long) {
        if (!routeChrome.finishClose(token)) return
        val completion = onMenuOutEnd
        visibility = INVISIBLE
        // Release capture synchronously before the asynchronous subtree disposal.
        routeNativeController?.clear()
        routeNativeController = null
        endMenuPresentation()
        topMenuVisibility = MutableTransitionState(false)
        bottomMenuVisibility = MutableTransitionState(false)
        bottomMenuBounds = null
        callBack.onReadMenuBoundsChanged()
        callBack.onMenuHidden()
        canShowMenu = false
        onMenuOutEnd = null
        completion?.invoke()
        callBack.upSystemUiVisibility()
    }

    fun bottomMenuBoundsIn(target: android.view.View): RectF? {
        if (visibility != VISIBLE) return null
        val bounds = bottomMenuBounds ?: return null
        if (bounds.width() <= 0 || bounds.height() <= 0) return null
        if (target.width <= 0 || target.height <= 0) return null
        val targetLocation = IntArray(2)
        target.getLocationInWindow(targetLocation)
        return RectF(
            bounds.left - targetLocation[0],
            bounds.top - targetLocation[1],
            bounds.right - targetLocation[0],
            bounds.bottom - targetLocation[1]
        )
    }

    fun upBookView() {
        if(retainedMenuOwner?.hidden==true && (Looper.myLooper()!=Looper.getMainLooper()||!retainedRouteMatches()))invalidateRetainedMenuForRoute()
        val currentBook = ReadBook.book
        directReader = callBack.isEpubCoreBook()
        replaceRulesSupported = callBack.supportsReplaceRules()
        currentBookName = currentBook?.name
        if (callBack.isEpubCoreBook()) {
            currentChapterUrl = callBack.epubCoreChapterUrl()
            currentChapterName = callBack.epubCoreChapterTitle().orEmpty()
            upSeekBar()
            canGoPrev = ReadBook.durChapterIndex != 0
            canGoNext = ReadBook.durChapterIndex != ReadBook.simulatedChapterSize - 1
            return
        }
        val currentTextChapter = ReadBook.curTextChapter
        val currentChapter = currentTextChapter?.chapter
            ?: currentBook?.let { book ->
                appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
            }
        if (currentChapter != null) {
            currentChapterName = currentTextChapter?.title
                ?: currentChapter.title.takeIf { it.isNotBlank() }
                ?: currentBook?.durChapterTitle?.takeIf { it.isNotBlank() }
            if (!ReadBook.isLocalBook) {
                currentChapterUrl = resolveChapterUrl(currentChapter)
            } else {
                currentChapterUrl = null
            }
            upSeekBar()
            canGoPrev = ReadBook.durChapterIndex != 0
            canGoNext = ReadBook.durChapterIndex != ReadBook.simulatedChapterSize - 1
        } else {
            currentChapterUrl = null
            currentChapterName = currentBook?.durChapterTitle?.takeIf { it.isNotBlank() }
        }
    }

    fun upSeekBar() {
        when (AppConfig.progressBarBehavior) {
            "page" -> {
                val epubPageCount = callBack.epubCorePageCount()
                if (epubPageCount > 0) {
                    seekMax = epubPageCount - 1
                    seekProgress = callBack.epubCorePageIndex().coerceIn(0, seekMax)
                } else {
                    ReadBook.curTextChapter?.let {
                        seekMax = it.pageSize - 1
                        seekProgress = ReadBook.durPageIndex
                    }
                }
            }
            "chapter" -> {
                seekMax = ReadBook.simulatedChapterSize - 1
                seekProgress = ReadBook.durChapterIndex
            }
        }
    }

    fun setSeekPage(seek: Int) {
        if(retainedMenuOwner?.hidden==true && seekProgress!=seek)invalidateRetainedMenuForRoute()
        seekProgress = seek
    }

    fun setAutoPage(autoPage: Boolean) {
        autoPageActive = autoPage
    }

    fun updateCloudLibraryState(state: LibraryCloudState) {
        cloudState = state
        showCloudIcon = callBack.isLibraryCloudEnabled()
    }
    // endregion

    // region Private state
    private val callBack: CallBack get() = activity as CallBack
    private val routeChrome = ReaderRouteChromeState()
    private val menuComposition = ReaderRouteChromeComposition(this) {
        LegadoComposeTheme {
            // The actual root width policy lives with the route. Hidden
            // chrome retains no controls, icon requests or material consumer.
            ReaderMenuViewportHost(routeChrome.snapshot.phase != ReaderRouteChromePhase.HIDDEN) { viewport ->
                // A close/reopen can be coalesced before Compose disposes
                // the hidden subtree. New presentation identity resets all
                // remembered geometry and native controller; reversal keeps it.
                key(presentationEpoch) {
                    noteOpeningDetail("themeEnter", presentationEpoch)
                    ReadMenuContent(viewportPolicy=viewport)
                }
            }
        }
    }
    private var routeNativeController: ReaderMenuGlassController? = null
    private var retainedMenuOwner:ReaderRetainedMenuComposition?=null
    private var retainedNativeController:ReaderMenuGlassController?=null
    private class RetainedRoute(val book:Any,val chapter:Any,val page:Int,val source:ViewGroup,
        val width:Int,val height:Int,val orientation:Int,val density:Int,val fontScale:Float,
        val colorGeneration:Int,val theme:OpeningThemeInputs,val preferences:OpeningPreferences) {
        fun matches(other:RetainedRoute):Boolean=book===other.book&&chapter===other.chapter&&source===other.source&&
            page==other.page&&width==other.width&&height==other.height&&orientation==other.orientation&&
            density==other.density&&fontScale==other.fontScale&&colorGeneration==other.colorGeneration&&
            theme==other.theme&&preferences==other.preferences
    }
    private var retainedRoute:RetainedRoute?=null
    private fun currentRetainedRoute():RetainedRoute? {
        val book=ReadBook.book?:return null
        val chapter=ReadBook.curTextChapter?:return null
        val source=readerMenuGlassSourceState?:return null
        val owner=parent as? View?:return null
        val p=currentOpeningPreferences()
        if(AppConfig.isEInkMode||!UiDesignPreferences.isGlassHardwareAllowed(context)||!readerMotionEnabled(context,true)||
            !regularDirectionalScope(p)||!source.isAttachedToWindow||!source.isShown||
            source.parent!==parent||source !is GlassContentRevisionSource||source.glassContentRevision==null||
            !isAttachedToWindow||!isHardwareAccelerated||owner.width<=0||owner.height<=0||
            io.legado.app.service.BaseReadAloudService.isRun||io.legado.app.service.AudioPlayService.isRun)return null
        val configuration=resources.configuration
        return RetainedRoute(book,chapter,ReadBook.durPageIndex,source,owner.width,owner.height,
            configuration.orientation,resources.displayMetrics.densityDpi,configuration.fontScale,
            colorTick,currentOpeningThemeInputs(),p)
    }
    private fun retainedRouteMatches():Boolean =
        retainedRoute?.let{saved->currentRetainedRoute()?.let(saved::matches)==true}==true
    /** Exact activity post-readable/idle synthetic ticket only. The actual
     * reader menu is built, but has no glass source or active route effects. */
    // Source-compatible historical probe entry; one route host means
    // a second retained chrome tree is no longer admitted.
    internal fun prepareRetainedMenuForTest(width:Int,height:Int,stillEligible:()->Boolean):Boolean = false
    /** Hidden hard invalidation only. Never remove currently visible chrome
     * beneath a gesture; mark it non-reusable and let normal close dispose. */
    internal fun invalidateRetainedMenuForRoute() {
        if(retainedMenuOwner==null)return
        if(Looper.myLooper()!=Looper.getMainLooper()){post{invalidateRetainedMenuForRoute()};return}
        retainedRoute=null
        if(!presentationStarted&&retainedMenuOwner?.priming!=true)dropRetainedMenu()
    }
    /** One causal retained-layout attempt; if no actual rail geometry arrived,
     * remount original chrome in the SAME still-withheld presentation/deadline. */
    private fun recoverRetainedLayoutMiss(owner:ReaderRetainedMenuComposition,epoch:Long) {
        if(retainedMenuOwner!==owner||!owner.active||!presentationStarted||presentationEpoch!=epoch||
            closeEpoch!=null||!menuDrawWithheld||regularDirectionalExposed||openingPhase!=ReaderMenuOpeningPhase.WAITING)return
        val remaining=readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,false,
            presentationStartedMs,SystemClock.uptimeMillis())?:return
        if(remaining<=0L)return
        android.util.Log.d("LegadoReaderRetained","stage=11 epoch=$epoch freshFallback=1 remainingMs=$remaining")
        cancelOpeningLayoutAdmission();openingDrawReady=null
        topMenuCoordinatesForOpening=null;bottomMenuCoordinatesForOpening=null;bottomMenuBounds=null
        dropRetainedMenu()
        menuComposition.mount{stage->noteOpeningDetail(stage,epoch,composition=false)}
        ViewCompat.requestApplyInsets(this);invalidate()
    }
    internal fun disposeRetainedMenuForDestroy(){dropRetainedMenu()}
    private fun dropRetainedMenu() {
        retainedNativeController?.clear()
        retainedNativeController=null
        val old=retainedMenuOwner
        retainedMenuOwner=null;retainedRoute=null
        old?.dispose()
    }
    private var confirmSkipToChapter: Boolean = false
    private val closeEpoch: Long? get() = routeChrome.closingToken
    private var menuAnimationEnabled by mutableStateOf(!AppConfig.isEInkMode)
    // A/B experiment only; no production preference or persistent hidden view.
    internal var readerPassiveChildExperimentForTest = false
        set(value) {
            check(io.legado.app.BuildConfig.DEBUG && !presentationStarted)
            field = value
        }
    internal var readerDirectionalOpticsForTest:Boolean? = null
        set(value) { check(io.legado.app.BuildConfig.DEBUG && !presentationStarted); field=value }
    private var directionalMotionForPresentation by mutableStateOf<ReaderMenuDirectionalMotion?>(null)
    private var directionalDisabledBeforeAdmission by mutableStateOf(false)
    private val activeDirectionalMotion get()=ReaderMenuDirectionalMotion.activeOwner(directionalMotionForPresentation,directionalDisabledBeforeAdmission)
    private var directionalAnimator: ValueAnimator? = null
    private var directionalHideDeferred = false
    private var directionalAbortPosted = false
    private var directionalMotionGeneration=0L
    private var directionalInputBlocked = false
    private var menuInputSuppressionApplied = false
    private var lastForwardedDirectionalTouch: MotionEvent? = null
    private var forwardingDirectionalTouch = false
    private var pendingDirectionalCancel: MotionEvent? = null

    private var regularDirectionalExposed=false
    private var regularMotionGuard:Pair<ViewTreeObserver,ViewTreeObserver.OnPreDrawListener>?=null
    private val regularMotionBudget=ReaderMenuDirectionalMotion.RecoveryBudget()
    private var regularMotionHeldTraversals=0
    private var regularMotionRecoveries=0
    private var regularLastRecovery=0
    private var regularRecoveryStaticCurrent=false
    private var recoveryDrawOrigin=false
    private var solidRetentionGuard:Pair<ViewTreeObserver,ViewTreeObserver.OnPreDrawListener>?=null
    private val solidRetentionBudget=ReaderMenuDirectionalMotion.RecoveryBudget()
    private var solidRetentionHeld=0
    private var solidRetentionResult=0 // 0 not armed, 1 pending, 2 actual palette commit, 3 timeout, 4 canceled
    private fun clearSolidRetention(result:Int) {
        val old=solidRetentionGuard;solidRetentionGuard=null
        if(old!=null&&old.first.isAlive)old.first.removeOnPreDrawListener(old.second)
        solidRetentionBudget.reset()
        if(solidRetentionResult==1)solidRetentionResult=result
    }
    private fun armSolidRetention() {
        val epoch=presentationEpoch
        val observer=viewTreeObserver
        solidRetentionResult=1
        if(!observer.isAlive){clearSolidRetention(3);return}
        val listener=ViewTreeObserver.OnPreDrawListener {
            if(!presentationStarted||epoch!=presentationEpoch||closeEpoch!=null) {
                clearSolidRetention(4);true
            } else if(!menuDrawWithheld||openingPhase!=ReaderMenuOpeningPhase.COMMIT_SOLID) {
                clearSolidRetention(3);true
            } else if(solidRetentionBudget.mayHold(SystemClock.uptimeMillis())) {
                solidRetentionHeld++;postInvalidateOnAnimation();false
            } else {
                // Diagnostic failure: do not wait indefinitely or claim this frame is solid.
                clearSolidRetention(3);true
            }
        }
        solidRetentionGuard=observer to listener
        observer.addOnPreDrawListener(listener)
    }

    private fun clearRegularMotionGuard() {
        val old=regularMotionGuard;regularMotionGuard=null
        if(old!=null&&old.first.isAlive)old.first.removeOnPreDrawListener(old.second)
        regularMotionBudget.reset()
    }

    /** Real source invalidation: retain initial proof/deadline, or settle the
     * already-exposed open menu. Only an existing requested close may finish. */
    private fun recoverRegularMotion(motion:ReaderMenuDirectionalMotion,fromDraw:Boolean=false,routeLost:Boolean=false):Boolean {
        if(activeDirectionalMotion!==motion||!presentationStarted)return false
        stopDirectionalAnimator()
        regularMotionRecoveries++
        val closing=closeEpoch
        if(closing!=null) {
            regularLastRecovery=3
            val epoch=presentationEpoch
            post { if(closeEpoch==closing&&presentationEpoch==epoch)finishDirectionalClose(closing) }
            return false
        }
        if(!regularDirectionalExposed) {
            regularLastRecovery=1
            cancelOpeningLayoutAdmission();openingDrawReady=null
            motion.update(0f);motion.motionProofRequired=true
            setDirectionalInputBlocked(true);setMenuDrawWithheld(true)
            firstVisibleTopRevision=null;firstVisibleBottomRevision=null;committedFrame=null
            val remaining=readerMenuInitialWaitRemaining(ReaderMenuOpeningPhase.WAITING,true,false,
                presentationStartedMs,SystemClock.uptimeMillis()) ?: 0L
            if(remaining<=0L) {
                initialFallbackReason=ReaderMenuGlassReason.INITIAL_TIMEOUT
                openingPhase=ReaderMenuOpeningPhase.COMMIT_SOLID
            } else openingPhase=ReaderMenuOpeningPhase.WAITING
            invalidate()
            return false
        }
        regularLastRecovery=2
        val lostRoute = routeLost || previewRouteLost()
        regularRecoveryStaticCurrent=if(lostRoute) {
            motion.rejectRoute()
            false
        } else motion.recoverSettled { !previewRouteLost() }
        if(regularRecoveryStaticCurrent) {
            invalidate()
            return true
        }
        if(lostRoute) {
            previewRouteFailedWhileMoving=true
            previewRouteLease=null
        }
        // Pair failure: both native recordings are disabled, including any
        // late registration. Do not draw one opaque rail beside another GLASS.
        cancelOpeningLayoutAdmission();openingDrawReady=null
        openingPreferences=currentOpeningPreferences();explicitPreferenceChange=false
        initialFallbackReason=ReaderMenuGlassReason.MOTION_RECOVERY
        setDirectionalInputBlocked(true);setMenuDrawWithheld(true)
        openingPhase=ReaderMenuOpeningPhase.COMMIT_SOLID
        recoveryDrawOrigin=fromDraw
        armSolidRetention()
        invalidate()
        return false // only the actual committed zero-plan SOLID palette may release
    }

    private fun armRegularMotionGuard() {
        val motion=activeDirectionalMotion ?:return
        if(!motion.regularRecovery||regularMotionGuard!=null)return
        val observer=viewTreeObserver
        if(!observer.isAlive)return
        val listener=ViewTreeObserver.OnPreDrawListener {
            if(activeDirectionalMotion!==motion||!presentationStarted||!motion.motionProofRequired) {
                clearRegularMotionGuard();true
            } else if(openingPhase!=ReaderMenuOpeningPhase.GLASS) true
            else if(previewRouteLost()) rejectPreviewRoute(motion, false)
            else if(motion.allCurrent()&&!previewRouteLost()) {
                directionalAnimator?.let{if(it.isPaused)it.resume()}
                armFaultCommit(motion)
                true
            } else if(!regularDirectionalExposed&&closeEpoch==null) recoverRegularMotion(motion)
            else if(regularMotionBudget.mayHold(SystemClock.uptimeMillis())) {
                regularMotionHeldTraversals++
                directionalAnimator?.let{if(!it.isPaused)it.pause()}
                // Bound canceled traversals across this entire animation. The
                // previously submitted whole frame remains; no mixed new/old optics.
                postInvalidateOnAnimation()
                false
            } else recoverRegularMotion(motion)
        }
        regularMotionGuard=observer to listener
        observer.addOnPreDrawListener(listener)
    }

    // A single fault in the authorized synthetic fixture only, after an actual
    // exposed frame commit. No source mutation, simulated readiness, or release option.
    private class FaultCommitTicket(val epoch:Long,val motion:ReaderMenuDirectionalMotion,val observer:ViewTreeObserver) {
        lateinit var callback:Runnable
        var drawnFraction:Float?=null
        var injectionListener:ViewTreeObserver.OnPreDrawListener?=null
    }
    private var faultTicket:FaultCommitTicket?=null
    private var faultStatus=0 // 0 not observed, 1 armed, 2 top actually invalid, 3 rejected, 4 canceled
    private fun cancelFaultCommit() {
        val old=faultTicket;faultTicket=null
        if(old!=null&&old.observer.isAlive) {
            old.observer.unregisterFrameCommitCallback(old.callback)
            old.injectionListener?.let{old.observer.removeOnPreDrawListener(it)}
        }
        if(faultStatus==1)faultStatus=4
    }
    private fun armFaultCommit(motion:ReaderMenuDirectionalMotion) {
        if(!io.legado.app.BuildConfig.DEBUG||manualOpticsMode!=ReaderManualOpticsGate.Mode.FAULT||
            faultStatus!=0||!motion.motionProofRequired||motion.fraction<=0f||
            !directionalHasExposedPixels(motion)||closeEpoch!=null||!isHardwareAccelerated)return
        val observer=viewTreeObserver
        if(!observer.isAlive)return
        val ticket=FaultCommitTicket(presentationEpoch,motion,observer)
        ticket.callback=Runnable {
            post {
                if(faultTicket!==ticket)return@post
                val fraction=ticket.drawnFraction
                if(fraction==null||!faultCommitScopeCurrent(ticket)) {
                    cancelFaultCommit();faultStatus=3
                    return@post
                }
                // A confirmed exposed frame is valid even if the animator
                // completes before the render-thread receipt reaches main.
                // Do not extend animation or hold regular controls for receipt.
                val listener=ViewTreeObserver.OnPreDrawListener {
                    if(faultTicket!==ticket) true
                    else if(!faultCommitScopeCurrent(ticket)) {
                        cancelFaultCommit();faultStatus=3
                        true
                    } else if(!motion.allCurrent()) {
                        // Wait for actual native current geometry, bounded by
                        // ticket timeout; no invented proof or forced capture.
                        postInvalidateOnAnimation()
                        true
                    } else {
                        val settled=motion.fraction==1f&&directionalAnimator==null
                        val injectionFraction=motion.fraction
                        cancelFaultCommit()
                        motion.motionProofRequired=true
                        setDirectionalInputBlocked(true)
                        val result=motion.injectTopFaultOnce()
                        faultStatus=if(result!=null&&!result.topCurrentAfter&&result.bottomCurrentAfter)2 else 3
                        android.util.Log.d("LegadoManualOptics","scope=13 stage=4 mode=3 epoch=$presentationEpoch fault=$faultStatus " +
                            "receiptMilli=${(fraction*1000f).roundToInt()} injectionMilli=${(injectionFraction*1000f).roundToInt()} " +
                            "postSettle=${if(settled)1 else 0} beforeBoth=${if(result!=null)1 else 0} " +
                            "topAfter=${if(result?.topCurrentAfter==true)1 else 0} bottomAfter=${if(result?.bottomCurrentAfter==true)1 else 0}")
                        if(result==null) {
                            if(settled){motion.motionProofRequired=false;setDirectionalInputBlocked(false)}
                            true
                        } else {
                            // No traversal with a deliberately invalidated rail.
                            // Normal pair recovery, not a special diagnostic bypass,
                            // decides the next frame. Reset only the log receipt.
                            manualOpticsSettledLogged=false
                            armRegularMotionGuard()
                            postInvalidateOnAnimation()
                            false
                        }
                    }
                }
                ticket.injectionListener=listener
                if(ticket.observer.isAlive) {
                    ticket.observer.addOnPreDrawListener(listener)
                    postInvalidateOnAnimation()
                } else {cancelFaultCommit();faultStatus=3}
            }
        }
        faultTicket=ticket;faultStatus=1
        observer.registerFrameCommitCallback(ticket.callback)
        postDelayed({
            if(faultTicket===ticket){cancelFaultCommit();faultStatus=3}
        },500L)
    }

    private fun faultCommitScopeCurrent(ticket:FaultCommitTicket):Boolean =
        presentationStarted&&ticket.epoch==presentationEpoch&&activeDirectionalMotion===ticket.motion&&
            manualOpticsMode==ReaderManualOpticsGate.Mode.FAULT&&closeEpoch==null&&
            openingPhase==ReaderMenuOpeningPhase.GLASS&&regularDirectionalExposed&&
            !ticket.motion.pairLatched&&isAttachedToWindow&&isShown

    private fun stopDirectionalAnimator() {
        clearRegularMotionGuard()
        val old=directionalAnimator
        directionalAnimator=null
        old?.cancel()
    }
    private fun dispatchDirectionalCancel(cancel:MotionEvent) {
        try { if(presentationStarted && isAttachedToWindow) super.dispatchTouchEvent(cancel) }
        finally { cancel.recycle() }
    }
    private fun setDirectionalInputBlocked(value: Boolean) {
        if(directionalInputBlocked==value)return
        directionalInputBlocked=value
        if(value) {
            val previous=lastForwardedDirectionalTouch
            lastForwardedDirectionalTouch=null
            if(previous!=null) {
                val cancel=MotionEvent.obtain(previous)
                previous.recycle()
                cancel.action=MotionEvent.ACTION_CANCEL
                // If a callback requests close during a dispatch, finish that dispatch
                // before delivering cancellation; never reenter its own touch handler.
                if(forwardingDirectionalTouch) {
                    pendingDirectionalCancel?.recycle()
                    pendingDirectionalCancel=cancel
                } else dispatchDirectionalCancel(cancel)
                withheldGesture=true
            }
        }
        updateMenuInputSuppression()
    }
    private fun finishDirectionalClose(token: Long) {
        if(closeEpoch!=token)return
        if(directionalHideDeferred) { directionalHideDeferred=false;callBack.onMenuHide() }
        finishMenuOut(token)
    }
    private fun animateDirectional(target: Float, token: Long?) {
        val motion=activeDirectionalMotion ?: return
        stopDirectionalAnimator()
        directionalMotionGeneration++
        directionalAbortPosted=false
        if (handleRejectedPreviewMotionStart(motion,target,token)) return
        previewSettledDrawObserved=false
        motion.motionProofRequired=true
        setDirectionalInputBlocked(true)
        val epoch=presentationEpoch
        val a=ValueAnimator.ofFloat(motion.fraction,target)
        a.duration=(220f*kotlin.math.abs(target-motion.fraction)).roundToInt().coerceAtLeast(1).toLong()
        a.interpolator=DecelerateInterpolator()
        a.addUpdateListener {
            if(directionalAnimator===a && activeDirectionalMotion===motion && presentationEpoch==epoch && closeEpoch==token) {
                motion.update(it.animatedValue as Float); invalidate()
            }
        }
        a.addListener(object:AnimatorListenerAdapter(){
            override fun onAnimationEnd(animation:Animator) {
                if(directionalAnimator!==a || activeDirectionalMotion!==motion || presentationEpoch!=epoch || closeEpoch!=token)return
                directionalAnimator=null;motion.update(target);invalidate()
                if(token!=null) post { if(closeEpoch==token && presentationEpoch==epoch)finishDirectionalClose(token) }
            }
        })
        directionalAnimator=a;a.start()
        armRegularMotionGuard()
    }
    private fun startDirectionalIfNeeded() {
        val motion=activeDirectionalMotion ?: return
        if (!menuDrawWithheld && closeEpoch == null && directionalAnimator == null && motion.fraction == 0f) {
            if (menuAnimationEnabled) animateDirectional(1f,null)
            else {
                motion.motionProofRequired = true
                motion.update(1f)
                armRegularMotionGuard()
                invalidate()
            }
        }
    }
    internal data class DirectionalDraw(val epoch:Long,val atMs:Long,val fraction:Float,
        val topHeight:Int,val topOffset:Int,val bottomHeight:Int,val bottomOffset:Int,val closing:Boolean)
    private val directionalDraws=ArrayList<DirectionalDraw>()
    internal val directionalDrawsForTest:List<DirectionalDraw> get()=directionalDraws.toList()
    internal val directionalSuppressedDrawsForTest:Int get()=activeDirectionalMotion?.suppressedDraws ?: directionalLastSuppressionsForTest
    private var manualOpticsMode:ReaderManualOpticsGate.Mode?=null
    private var manualOpticsPreflightMs=0L
    private var manualOpticsSettledLogged=false
    private fun logManualOptics(stage:Int, includeTrace:Boolean=false) {
        val mode=manualOpticsMode ?: return
        val directional=activeDirectionalMotion
        val elapsed=SystemClock.uptimeMillis()-presentationStartedMs
        android.util.Log.d("LegadoManualOptics", "scope=13 stage=$stage mode=${mode.code} epoch=$presentationEpoch phase=${openingPhase.ordinal} " +
            "elapsed=$elapsed preflight=$manualOpticsPreflightMs selected=${if(directional!=null)1 else 0} " +
            "first=${firstVisibleMs?.minus(presentationStartedMs) ?: -1L} visible=$visibleDraws withheld=$suppressedDraws " +
            "firstTopRev=${firstVisibleTopRevision ?: -1L} firstBottomRev=${firstVisibleBottomRevision ?: -1L} " +
            "motionSuppressed=${directional?.suppressedDraws ?: 0} fractionMilli=${((directional?.fraction ?: stagedEntranceScale)*1000f).roundToInt()} " +
            "scaleUpdates=$stagedEntranceIntermediateUpdates drawRows=${directionalDraws.size} fallback=${initialFallbackReason?.ordinal ?: -1} " +
            "held=$regularMotionHeldTraversals recoveries=$regularMotionRecoveries recoveryKind=$regularLastRecovery " +
            "recoveryStaticCurrent=${if(regularRecoveryStaticCurrent)1 else 0} pairLatched=${if(directional?.pairLatched==true)1 else 0} " +
            "drawOrigin=${if(recoveryDrawOrigin)1 else 0} retention=$solidRetentionResult retentionHeld=$solidRetentionHeld fault=$faultStatus")
        if(mode==ReaderManualOpticsGate.Mode.SHARED) directionalMotionForPresentation?.sharedLiveSource?.let {
            android.util.Log.d("LegadoManualOptics","scope=13 stage=$stage mode=${mode.code} epoch=$presentationEpoch ${it.diagnosticSummary()}")
        }
        if(includeTrace) directionalDraws.chunked(24).forEachIndexed { index,rows ->
            val data=rows.joinToString(";"){r->"${r.atMs-presentationStartedMs},${(r.fraction*1000f).roundToInt()},${r.topHeight},${r.topOffset},${r.bottomHeight},${r.bottomOffset},${if(r.closing)1 else 0}"}
            android.util.Log.d("LegadoManualOptics", "scope=13 stage=$stage mode=${mode.code} epoch=$presentationEpoch chunk=$index intent=$data")
        }
    }
    private var directionalLastSuppressionsForTest=0
    private var directionalLastFractionForTest=0f
    internal val directionalFractionForTest:Float get()=activeDirectionalMotion?.fraction ?: directionalLastFractionForTest

    private fun directionalDrawSnapshot(m:ReaderMenuDirectionalMotion):DirectionalDraw {
        val t=topMenuCoordinatesForOpening?.takeIf {it.isAttached}?.size?.height ?: 0
        val b=bottomMenuCoordinatesForOpening?.takeIf {it.isAttached}?.size?.height ?: 0
        return DirectionalDraw(presentationEpoch,SystemClock.uptimeMillis(),m.fraction,t,
            m.offset(ReaderMenuDirectionalMotion.Slot.TOP,t),b,m.offset(ReaderMenuDirectionalMotion.Slot.BOTTOM,b),closeEpoch!=null)
    }
    private fun directionalHasExposedPixels(m:ReaderMenuDirectionalMotion):Boolean {
        val t=topMenuCoordinatesForOpening?.takeIf{it.isAttached}?.size?.height ?: 0
        val b=bottomMenuCoordinatesForOpening?.takeIf{it.isAttached}?.size?.height ?: 0
        return (t>0&&kotlin.math.abs(m.offset(ReaderMenuDirectionalMotion.Slot.TOP,t))<t)||
            (b>0&&kotlin.math.abs(m.offset(ReaderMenuDirectionalMotion.Slot.BOTTOM,b))<b)
    }

    // A staged glass menu needs final native sample coordinates from its first
    // layout. Move only the independent Compose foreground visually, leaving
    // both native glass layers, status inset, panel bounds and contrast fixed.
    private var stagedEntranceScale by mutableFloatStateOf(1f)
    private var stagedEntrancePending = false
    private var stagedEntranceAnimator: ValueAnimator? = null
    private class StagedEntranceCommitTicket(val epoch:Long,val observer:ViewTreeObserver) {
        lateinit var callback:Runnable
        var drawn = false
    }
    private var stagedEntranceCommitTicket:StagedEntranceCommitTicket? = null
    private var stagedEntrancePreDraw:Pair<ViewTreeObserver,ViewTreeObserver.OnPreDrawListener>? = null
    private var stagedEntranceCommitFallback:Runnable? = null
    private var stagedEntranceCommitMs: Long? = null
    private var stagedEntranceStartedMs: Long? = null
    private var stagedEntranceFinishedMs: Long? = null
    private var stagedEntranceIntermediateUpdates = 0

    private fun stopStagedEntrance(reset: Boolean) {
        stagedEntrancePending = false
        clearStagedEntranceCommitObservation()
        val animator = stagedEntranceAnimator
        stagedEntranceAnimator = null // invalidate callbacks before cancel
        animator?.cancel()
        if (reset) stagedEntranceScale = 1f
    }

    private fun prepareStagedEntrance(eligible: Boolean) {
        stopStagedEntrance(reset = true)
        if (io.legado.app.BuildConfig.DEBUG) {
            stagedEntranceCommitMs = null
            stagedEntranceStartedMs = null
            stagedEntranceFinishedMs = null
            stagedEntranceIntermediateUpdates = 0
        }
        if (eligible && menuAnimationEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            stagedEntranceScale = .94f
            stagedEntrancePending = true
        }
    }

    private fun removeStagedEntrancePreDraw() {
        val registered = stagedEntrancePreDraw
        stagedEntrancePreDraw = null
        registered?.let { (observer, listener) ->
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        }
    }

    private fun clearStagedEntranceCommitObservation() {
        removeStagedEntrancePreDraw()
        val ticket = stagedEntranceCommitTicket
        stagedEntranceCommitTicket = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ticket?.let {
            if (it.observer.isAlive) it.observer.unregisterFrameCommitCallback(it.callback)
        }
        stagedEntranceCommitFallback?.let { removeCallbacks(it) }
        stagedEntranceCommitFallback = null
    }

    private fun armStagedEntranceCommitObservation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !stagedEntrancePending ||
            stagedEntrancePreDraw != null || stagedEntranceCommitTicket?.drawn == true) return
        val observer = viewTreeObserver
        if (!observer.isAlive || !isHardwareAccelerated) {
            // No actual hardware frame receipt is possible; don't leave controls
            // permanently scaled or pretend an animation was committed.
            stopStagedEntrance(reset = true)
            return
        }
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (stagedEntrancePending && closeEpoch == null && presentationStarted) {
                val old = stagedEntranceCommitTicket
                if (old?.drawn != true) {
                    old?.let { if (it.observer.isAlive) it.observer.unregisterFrameCommitCallback(it.callback) }
                    val ticket = StagedEntranceCommitTicket(presentationEpoch,observer)
                    ticket.callback = Runnable {
                        val committedAt = SystemClock.uptimeMillis()
                        if (Looper.myLooper() == Looper.getMainLooper()) onStagedEntranceFrameCommit(ticket,committedAt)
                        else post { onStagedEntranceFrameCommit(ticket,committedAt) }
                    }
                    stagedEntranceCommitTicket = ticket
                    observer.registerFrameCommitCallback(ticket.callback)
                }
            }
            true
        }
        stagedEntrancePreDraw = observer to listener
        observer.addOnPreDrawListener(listener)
    }

    private fun noteStagedEntranceDraw(hardware:Boolean) {
        if (!stagedEntrancePending || menuDrawWithheld || closeEpoch != null ||
            !presentationStarted || visibility != VISIBLE || !isShown) return
        if (!hardware) { stopStagedEntrance(reset = true);return }
        val ticket = stagedEntranceCommitTicket
        // Only the ticket registered BEFORE this traversal can own this draw.
        if (ticket == null || ticket.epoch != presentationEpoch) {
            // No ticket for this admitted traversal: never label a later
            // commit as the first. Keep the real material, but skip motion.
            stopStagedEntrance(reset = true)
            return
        }
        if (ticket.drawn) return
        ticket.drawn = true
        removeStagedEntrancePreDraw()
        // A lost hardware receipt must not strand a scaled UI. This is an
        // explicit no-animation fallback, never credit for commit or motion.
        val fallback = Runnable {
            if (stagedEntranceCommitTicket === ticket && stagedEntrancePending)
                stopStagedEntrance(reset = true)
        }
        stagedEntranceCommitFallback = fallback
        postDelayed(fallback,2500L)
    }

    private fun onStagedEntranceFrameCommit(ticket:StagedEntranceCommitTicket, committedAt:Long) {
        if (stagedEntranceCommitTicket !== ticket || ticket.epoch != presentationEpoch ||
            !stagedEntrancePending || closeEpoch != null || !presentationStarted) return
        if (!ticket.drawn) {
            stagedEntranceCommitTicket = null
            return // hidden or otherwise non-admitted traversal
        }
        clearStagedEntranceCommitObservation()
        val firstCommitReceipt = io.legado.app.BuildConfig.DEBUG && stagedEntranceCommitMs == null
        if (io.legado.app.BuildConfig.DEBUG) {
            stagedEntranceCommitMs = committedAt
            val observed = firstCommitObserverForTest
            firstCommitObserverForTest = null
            if (observed?.first == ticket.epoch) observed.second(committedAt)
        }
        startStagedEntranceAfterCommit()
        if (io.legado.app.BuildConfig.DEBUG && firstCommitReceipt &&
            presentationStarted && presentationEpoch == ticket.epoch && closeEpoch == null)
            android.util.Log.d("LegadoReaderMenuMotion",
                "epoch=${ticket.epoch} frameCommit=$committedAt motionStart=${stagedEntranceStartedMs ?: -1L}")
    }

    private fun startStagedEntranceAfterCommit() {
        if (!stagedEntrancePending || menuDrawWithheld || closeEpoch != null ||
            !presentationStarted || visibility != VISIBLE || !isShown) return
        stagedEntrancePending = false
        if (!readerMotionEnabled(context, menuAnimationEnabled)) {
            stagedEntranceScale = 1f
            return
        }
        val epoch = presentationEpoch
        val animator = ValueAnimator.ofFloat(stagedEntranceScale, 1f)
        animator.duration = 180L
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { value ->
            if (stagedEntranceAnimator === animator && presentationEpoch == epoch && closeEpoch == null) {
                val scale = (value.animatedValue as Float).coerceIn(.94f,1f)
                stagedEntranceScale = scale
                if (io.legado.app.BuildConfig.DEBUG && scale > .94f && scale < 1f)
                    stagedEntranceIntermediateUpdates++
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (stagedEntranceAnimator === animator && presentationEpoch == epoch && closeEpoch == null) {
                    stagedEntranceScale = 1f
                    stagedEntranceAnimator = null
                    if (io.legado.app.BuildConfig.DEBUG) stagedEntranceFinishedMs = SystemClock.uptimeMillis()
                }
            }
        })
        stagedEntranceAnimator = animator
        if (io.legado.app.BuildConfig.DEBUG) stagedEntranceStartedMs = SystemClock.uptimeMillis()
        animator.start()
    }

    // Read state in the graphics layer only; no per-frame recomposition,
    // remeasure, native host movement, alpha fade or source capture churn.
    private fun Modifier.stagedEntranceForeground() = graphicsLayer {
        scaleX = stagedEntranceScale
        scaleY = stagedEntranceScale
    }

    internal data class StagedEntranceObservation(
        val scale: Float, val pending: Boolean, val running: Boolean,
        val committedMs: Long?, val startedMs: Long?, val finishedMs: Long?, val intermediateUpdates: Int
    )

    internal val stagedEntranceForTest: StagedEntranceObservation?
        get() = if (io.legado.app.BuildConfig.DEBUG) StagedEntranceObservation(
            stagedEntranceScale,stagedEntrancePending,stagedEntranceAnimator != null,
            stagedEntranceCommitMs,stagedEntranceStartedMs,stagedEntranceFinishedMs,stagedEntranceIntermediateUpdates
        ) else null
    private var onMenuOutEnd: (() -> Unit)? = null
    private var contentObserver: ContentObserver? = null

    private val immersiveMenu: Boolean
        get() = AppConfig.readBarStyleFollowPage && ReadBookConfig.durConfig.curBgType() == 0

    private val showBrightnessView: Boolean
        get() = context.getPrefBoolean(PreferKey.showBrightnessView, true)

    // Compose state
    private var topMenuVisibility = MutableTransitionState(false)
    private var bottomMenuVisibility = MutableTransitionState(false)
    private var seekProgress by mutableIntStateOf(0)
    private var seekMax by mutableIntStateOf(0)
    private var canGoPrev by mutableStateOf(false)
    private var canGoNext by mutableStateOf(false)
    private var brightnessAuto by mutableStateOf(true)
    private var currentBookName by mutableStateOf<String?>(null)
    private var currentChapterName by mutableStateOf<String?>(null)
    private var currentChapterUrl by mutableStateOf<String?>(null)
    private var cloudState by mutableStateOf(LibraryCloudState.DISABLED)
    private var showCloudIcon by mutableStateOf(false)
    private var autoPageActive by mutableStateOf(false)
    // Until the first attachment's IO snapshot returns, show no guessed
    // configured actions. The independently owned top/seek controls remain
    // usable; never delay or replay a menu open request.
    private val emptyButtonLayout = ReadMenuButtonConfig.ButtonLayout()
    private var buttonSnapshot by mutableStateOf<ReaderMenuButtonSnapshot?>(null)
    private val buttonLayout get() = buttonSnapshot?.layout ?: emptyButtonLayout
    private val buttonMetadataOwner = ReaderMenuButtonSnapshotOwner()
    private var buttonMetadataScope: CoroutineScope? = null
    private var buttonMetadataJob: Job? = null
    private var publishedButtonTicket: ReaderMenuButtonSnapshotOwner.Ticket? = null
    private var buttonIconGeneration by mutableStateOf(0L)
    private val buttonIconReceipts = ReaderMenuIconReceiptOwner()
    private var directReader by mutableStateOf(false)
    private var replaceRulesSupported by mutableStateOf(false)
    private val customButtonMetadata: Map<Long, ReadMenuCustomButton>
        get() = buttonSnapshot?.customButtons.orEmpty()
    private var bottomMenuBounds by mutableStateOf<RectF?>(null)
    private var topMenuCoordinatesForOpening: LayoutCoordinates? = null
    private var bottomMenuCoordinatesForOpening: LayoutCoordinates? = null
    private data class OpeningBars(
        val geometry: ReaderOpeningInsetGeometry,
        val reserve: ReaderOpeningInsetReserve,
        val fromParentBeforeMount: Boolean
    )
    // This state is driven by native layout/inset delivery, never by polling.
    private var openingBarsSnapshot: OpeningBars? = null
    private var openingBarsReserve by mutableStateOf<ReaderOpeningInsetReserve?>(null)

    private fun updateOpeningBars(snapshot: OpeningBars?) {
        openingBarsSnapshot = snapshot
        // The initial parent seed becoming an identical actual host reserve is
        // not a visual change and must not restart composition.
        if (openingBarsReserve != snapshot?.reserve) openingBarsReserve = snapshot?.reserve
    }
    private var openingBarsObserver: ViewTreeObserver? = null
    private var openingBarsListener: ViewTreeObserver.OnGlobalLayoutListener? = null

    private fun provenUnlaidMenuParent(): View? {
        // The cold XML host is a direct MATCH_PARENT child of the reader's
        // FrameLayout and starts GONE. Only its exact unpadded parent layout
        // can preseed that child's future window bounds.
        if (visibility != GONE || isLaidOut || fitsSystemWindows ||
            paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0 ||
            !matrix.isIdentity) return null
        val p = parent as? FrameLayout ?: return null
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return null
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
            lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.gravity != -1 ||
            lp.leftMargin != 0 || lp.topMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0 ||
            p.paddingLeft != 0 || p.paddingTop != 0 || p.paddingRight != 0 || p.paddingBottom != 0)
            return null
        return p
    }

    private fun measuredOpeningBars(allowColdParent: Boolean): OpeningBars? {
        val root = rootView
        val host = if (allowColdParent) provenUnlaidMenuParent() ?: this else this
        if (!root.isAttachedToWindow || !host.isAttachedToWindow || !root.isLaidOut || !host.isLaidOut ||
            root.isLayoutRequested || host.isLayoutRequested ||
            root.width <= 0 || root.height <= 0 || host.width <= 0 || host.height <= 0 ||
            root.windowToken != host.windowToken || fitsSystemWindows ||
            paddingLeft != 0 || paddingRight != 0 || paddingTop != 0 || paddingBottom != 0) return null
        var node = host
        while (node !== root) {
            if (!node.matrix.isIdentity) return null
            node = node.parent as? View ?: return null
        }
        if (!root.matrix.isIdentity) return null
        val rotation = root.display?.rotation ?: return null
        val rootOrigin = IntArray(2)
        val hostOrigin = IntArray(2)
        root.getLocationInWindow(rootOrigin)
        host.getLocationInWindow(hostOrigin)
        if (hostOrigin[0] < rootOrigin[0] ||
            hostOrigin[0].toLong() + host.width > rootOrigin[0].toLong() + root.width) return null
        val stable = ViewCompat.getRootWindowInsets(root)?.getInsetsIgnoringVisibility(
            WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()) ?: return null
        val geometry = ReaderOpeningInsetGeometry(root,presentationEpoch,rotation,
            rootOrigin[1],rootOrigin[1]+root.height,hostOrigin[1],hostOrigin[1]+host.height,
            stable.top,stable.bottom)
        val reserve = geometry.remaining() ?: return null
        return OpeningBars(geometry,reserve,host !== this)
    }

    private fun refreshOpeningBars() {
        if (!presentationStarted || openingBarsListener == null) return
        // A pending native layout does not prove a new geometry. The next
        // global-layout callback replaces the former seed with actual bounds.
        if (!isLaidOut || isLayoutRequested || rootView.isLayoutRequested) return
        val actual = measuredOpeningBars(allowColdParent = false)
        updateOpeningBars(actual)
    }

    private fun startOpeningBarsObservation() {
        stopOpeningBarsObservation()
        updateOpeningBars(measuredOpeningBars(allowColdParent = true))
        val observer = viewTreeObserver
        if (!observer.isAlive) return
        val expectedEpoch = presentationEpoch
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (presentationStarted && presentationEpoch == expectedEpoch) refreshOpeningBars()
        }
        openingBarsObserver = observer
        openingBarsListener = listener
        observer.addOnGlobalLayoutListener(listener)
    }

    private fun stopOpeningBarsObservation() {
        val observer = openingBarsObserver
        val listener = openingBarsListener
        openingBarsObserver = null
        openingBarsListener = null
        if (observer?.isAlive == true && listener != null) observer.removeOnGlobalLayoutListener(listener)
        updateOpeningBars(null)
    }

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        val result = super.onApplyWindowInsets(insets)
        refreshOpeningBars()
        return result
    }

    private fun stableBarsDuringOpening(): ReaderOpeningInsetReserve? {
        val root = rootView
        val rotation = root.display?.rotation ?: return null
        val reserve = openingBarsReserve
        return reserve?.takeIf {
            openingBarsSnapshot?.geometry?.matchesOwner(root,presentationEpoch,rotation) == true
        }
    }
    private var openingInsetsRejectReason = "INSETS"

    private var colorTick by mutableIntStateOf(0)
    // Exact visual values only; survives a closed composition without retaining it.
    private data class OpeningAppearanceKey(
        val surface: Color, val fieldSurface: Color, val primary: Color, val secondary: Color,
        val accent: Color, val onAccent: Color, val opacity: Int
    )
    private data class OpeningAppearanceValues(
        val primary: Color, val secondary: Color, val accent: Color, val onAccent: Color,
        val tint: Color, val adjusted: Boolean
    )
    private val openingAppearanceMemo = ReaderExactMemo<OpeningAppearanceKey, OpeningAppearanceValues?>()

    private fun memoizedOpeningAppearance(style: AppDialogStyle, opacity: Int,
        slot: ReaderMenuGlassSlot, epoch: Long): ReaderMenuGlassAppearance? {
        val key = OpeningAppearanceKey(style.surface,style.fieldSurface,style.primaryText,
            style.secondaryText,style.accent,style.onAccent,opacity)
        if (io.legado.app.BuildConfig.DEBUG)
            noteOpeningExtraDetail(epoch,if (slot == ReaderMenuGlassSlot.TOP) 7 else 8)
        val values = openingAppearanceMemo.get(key) {
            // The compute lambda runs only on a real exact-key miss. Do not
            // include memo lookup or result mapping in the solver interval.
            val entered = if (io.legado.app.BuildConfig.DEBUG)
                noteOpeningExtraDetail(epoch,if (slot == ReaderMenuGlassSlot.TOP) 0 else 2)
                else false
            val solved = readerAdaptiveAppearance(style,opacity)
            if (io.legado.app.BuildConfig.DEBUG && entered)
                noteOpeningExtraDetail(epoch,if (slot == ReaderMenuGlassSlot.TOP) 1 else 3)
            solved?.let {
                OpeningAppearanceValues(it.style.primaryText,it.style.secondaryText,it.style.accent,
                    it.style.onAccent,it.tint,it.adjustedForeground)
            }
        } ?: return null
        // Never retain the entire style (e.g. future non-color roles); apply
        // only the exact solver output onto the current style.
        return ReaderMenuGlassAppearance(style.copy(primaryText=values.primary,
            secondaryText=values.secondary,accent=values.accent,onAccent=values.onAccent),
            values.tint,values.adjusted)
    }
    private var readerMenuGlassSourceState by mutableStateOf<ViewGroup?>(null)
    private var openingPhase by mutableStateOf(ReaderMenuOpeningPhase.LEGACY_SOLID)
    // Native dispatchDraw is withheld, not the underlying reading page. Geometry,
    // pre-draw capture and source revision remain live at the FINAL coordinates.
    private var menuDrawWithheld = false
    private var openingDrawReady: (() -> Boolean)? = null
    // One actual opening owns this single global-layout admission listener.
    private var openingLayoutAdmissionCancel: (() -> Unit)? = null
    // Per-presentation internal opt-in until actual direct optical/motion
    // and low-spec experience proof. Never a separate user theme or recorder.
    private var directMenuMaterial=false

    private fun cancelOpeningLayoutAdmission() {
        val cancel = openingLayoutAdmissionCancel
        openingLayoutAdmissionCancel = null
        cancel?.invoke()
    }
    private var withheldGesture = false
    private var savedAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var savedDescendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    private data class OpeningPreferences(val glass: Boolean,
        val top: UiGlassSurfaceSettings, val bottom: UiGlassSurfaceSettings)
    private data class OpeningThemeInputs(val base: Int,val card: Int,val primary: Int,
        val accent: Int,val text: Int,val secondary: Int,val uiMode: Int)
    private fun currentOpeningThemeInputs(base: Int = menuBaseColor()) = OpeningThemeInputs(
        base,context.themeCardColorOrDefault(),context.primaryColor,context.accentColor,
        context.primaryTextColor,context.secondaryTextColor,context.resources.configuration.uiMode)
    private var openingPreferences: OpeningPreferences? = null
    private var explicitPreferenceChange = false
    private var presentationStarted = false
    private var presentationEpoch = 0L
    private var presentationStartedMs = 0L
    private var firstVisibleMs: Long? = null
    private var firstVisibleTopRevision: Long? = null
    private var firstVisibleBottomRevision: Long? = null
    private var initialFallbackReason: ReaderMenuGlassReason? = null
    private var suppressedDraws = 0
    private var openingDrawRejectCount = 0
    private var visibleDraws = 0

    // Supplemental evidence only; no state change, retry or relaxation of
    // admission. Bounded to prevent debug output perturbing the deadline.
    private fun noteOpeningDrawReject(reason: String, attemptMs: Long? = null) {
        if (!io.legado.app.BuildConfig.DEBUG || !presentationStarted ||
            openingStageTrace == null || openingDrawRejectCount >= 12) return
        val now = SystemClock.uptimeMillis()
        openingDrawRejectCount++
        android.util.Log.d("LegadoReaderMenuAdmission",
            "epoch=$presentationEpoch attempt=$openingDrawRejectCount reason=$reason " +
            "atAfterStartMs=${now-presentationStartedMs} elapsedMs=${attemptMs?.let { now-it } ?: -1L}")
    }
    private var firstVisibleFrame: ReaderMenuVisibleFrame? = null
    private var committedFrame: ReaderMenuVisibleFrame? = null

    /** Debug-only per-opening timing, independent of Compose state and no content.
     * Draw proof binds the already committed palette to the synchronous native
     * recording; the asynchronous notification is tracked separately. */
    internal data class OpeningStageSize(val atMs: Long, val width: Int, val height: Int)
    internal data class OpeningInsetsProof(
        val rootTop: Int, val rootBottom: Int, val insetTop: Int, val insetBottom: Int,
        val topTop: Float, val topBottom: Float, val bottomTop: Float, val bottomBottom: Float
    )

    // Native capture verifies its own exact geometry. Also require the actual
    // placed cards to fit inside the menu's eventual system-bar-safe window.
    private fun currentOpeningInsetsProof(preparedReserve: ReaderOpeningInsetReserve?): OpeningInsetsProof? {
        fun actualBounds(coordinates: LayoutCoordinates?): RectF? {
            if (coordinates == null || !coordinates.isAttached) return null
            val pos = coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
            val size = coordinates.size
            return RectF(pos.x, pos.y, pos.x + size.width, pos.y + size.height)
        }
        fun reject(reason: String): OpeningInsetsProof? {
            if (io.legado.app.BuildConfig.DEBUG) openingInsetsRejectReason = reason
            return null
        }
        val top = actualBounds(topMenuCoordinatesForOpening) ?: return reject("INSETS_TOP_UNPLACED")
        val bottom = actualBounds(bottomMenuCoordinatesForOpening) ?: return reject("INSETS_BOTTOM_UNPLACED")
        if (top.width() <= 0f || top.height() <= 0f || bottom.width() <= 0f || bottom.height() <= 0f)
            return reject("INSETS_CARD_SIZE")
        val root = rootView
        if (root.height <= 0 || !root.isAttachedToWindow) return reject("INSETS_ROOT_UNREADY")
        val insets = ViewCompat.getRootWindowInsets(this) ?: return reject("INSETS_PLATFORM_UNAVAILABLE")
        val stable = insets.getInsetsIgnoringVisibility(
            WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        val origin = IntArray(2)
        root.getLocationInWindow(origin)
        val rootTop = origin[1]
        val rootBottom = rootTop + root.height
        val safeTop = rootTop + stable.top
        val safeBottom = rootBottom - stable.bottom
        if (safeBottom <= safeTop || listOf(top.top, top.bottom, bottom.top, bottom.bottom).any { !it.isFinite() })
            return reject("INSETS_SAFE_RANGE")
        val topOutside = top.top < safeTop || top.bottom > safeBottom
        val bottomOutside = bottom.top < safeTop || bottom.bottom > safeBottom
        if (topOutside || bottomOutside) {
            if (io.legado.app.BuildConfig.DEBUG && openingDrawRejectCount < 12) {
                val host = IntArray(2)
                getLocationInWindow(host)
                val bars = openingBarsSnapshot
                android.util.Log.d("LegadoReaderMenuInsetGeometry",
                    "epoch=$presentationEpoch root=$rootTop,$rootBottom safe=$safeTop,$safeBottom " +
                        "host=${host[1]},${host[1]+height} top=${top.top},${top.bottom} " +
                        "bottom=${bottom.top},${bottom.bottom} reserve=${bars?.reserve?.top},${bars?.reserve?.bottom} " +
                        "seedHost=${bars?.geometry?.hostTop},${bars?.geometry?.hostBottom} " +
                        "parentSeed=${bars?.fromParentBeforeMount} prepared=${preparedReserve?.top},${preparedReserve?.bottom}")
            }
            return reject(if (topOutside) "INSETS_TOP_OUTSIDE" else "INSETS_BOTTOM_OUTSIDE")
        }
        return OpeningInsetsProof(rootTop, rootBottom, stable.top, stable.bottom,
            top.top, top.bottom, bottom.top, bottom.bottom)
    }

    internal data class OpeningDrawProof(
        val paletteEpoch: Long, val paletteCommittedMs: Long, val palette: ReaderMenuVisibleFrame,
        val topReadyMs: Long?, val bottomReadyMs: Long?,
        val top: ReaderMenuOpeningRecording?, val bottom: ReaderMenuOpeningRecording?,
        val topSize: OpeningStageSize, val bottomSize: OpeningStageSize,
        val topPixels: Int, val bottomPixels: Int, val insets: OpeningInsetsProof
    )
    internal data class OpeningStageTrace(
        val topMeasure: OpeningStageSize? = null, val bottomMeasure: OpeningStageSize? = null,
        val positivePlanMs: Long? = null, val topPixels: Int? = null, val bottomPixels: Int? = null,
        val topReadyCallbackMs: Long? = null, val bottomReadyCallbackMs: Long? = null,
        val topAdmittedReadyMs: Long? = null, val bottomAdmittedReadyMs: Long? = null,
        val drawProof: OpeningDrawProof? = null,
        val mountStartMs: Long? = null, val firstComposeCommitMs: Long? = null,
        val mountFinishedMs: Long? = null,
        val mountDetail: Map<String, Long> = emptyMap(),
        val stageSummaryLogged: Boolean = false
    )
    private var openingStageTrace: OpeningStageTrace? = null
    // DEBUG-only fixed slots: top solver entry/return (0/1), bottom
    // solver entry/return (2/3), top viewport subcomposition (4),
    // top native-host composition (5), first positive top size (6),
    // top/bottom memo lookup (7/8), bottom actual panel/body/grid/native host
    // (9..12), first valid global layout / actual paired geometry / configure
    // return (13..15). First observations, not exclusive CPU time.
    // No style keys, book names, pixels, or mutable Compose state.
    private var openingExtraDetail: LongArray? = null

    private fun noteOpeningExtraDetail(epoch: Long, index: Int): Boolean {
        if (!io.legado.app.BuildConfig.DEBUG || !presentationStarted ||
            epoch != presentationEpoch || closeEpoch != null || firstVisibleFrame != null ||
            openingPhase == ReaderMenuOpeningPhase.LEGACY_SOLID || index !in 0 until READER_MENU_OPENING_DETAIL_COUNT) return false
        val marks = openingExtraDetail ?: return false
        if (marks[index] >= 0L) return false
        marks[index] = SystemClock.uptimeMillis()
        return true
    }

    private fun logOpeningExtraDetail(epoch: Long) {
        if (!io.legado.app.BuildConfig.DEBUG || !presentationStarted ||
            epoch != presentationEpoch || closeEpoch != null || firstVisibleFrame == null ||
            openingPhase == ReaderMenuOpeningPhase.LEGACY_SOLID) return
        val m = openingExtraDetail ?: return
        val stage = openingStageTrace
        val proof = stage?.drawProof
        fun timing(record: ReaderMenuOpeningRecording?): ReaderMenuOpeningRecordDetail? =
            record?.debugTiming?.let {
                ReaderMenuOpeningRecordDetail(it.firstStartedNs,it.firstDurationNs,
                    it.admittedStartedNs,it.admittedDurationNs,it.successfulCaptures)
            }
        val line = readerMenuOpeningDetailSummary(epoch,m,stage?.bottomMeasure?.atMs,
            stage?.positivePlanMs,proof?.paletteCommittedMs,timing(proof?.top),timing(proof?.bottom))
            ?: return
        android.util.Log.d("LegadoReaderMenuDetail",line)
    }
    internal val openingStagesForTest: OpeningStageTrace?
        get() = if (io.legado.app.BuildConfig.DEBUG) openingStageTrace else null

    // First observed stage entries only; never Compose state, no trace allocations in release.
    // They describe first attempts, not exclusive CPU time or a guaranteed committed pass.
    private fun noteOpeningDetail(key: String, epoch: Long, composition: Boolean = true) {
        if (!io.legado.app.BuildConfig.DEBUG || !presentationStarted ||
            epoch != presentationEpoch) return
        val old = openingStageTrace ?: return
        if (key in old.mountDetail || (composition && old.firstComposeCommitMs != null)) return
        openingStageTrace = old.copy(mountDetail = old.mountDetail + (key to SystemClock.uptimeMillis()))
    }

    // DEBUG only; no scheduling, waiting, state observation or additional Compose tree.
    private fun tryLogOpeningStageSummary(epoch: Long) {
        if (!io.legado.app.BuildConfig.DEBUG) return
        val stage = openingStageTrace ?: return
        val summary = readerMenuOpeningStageSummary(
            epoch = epoch,
            currentEpoch = presentationEpoch,
            presentationActive = presentationStarted,
            closing = closeEpoch != null,
            legacySolid = openingPhase == ReaderMenuOpeningPhase.LEGACY_SOLID,
            startedMs = presentationStartedMs,
            mountStartMs = stage.mountStartMs,
            mountFinishedMs = stage.mountFinishedMs,
            firstComposeCommitMs = stage.firstComposeCommitMs,
            mountDetail = stage.mountDetail,
            alreadyLogged = stage.stageSummaryLogged
        ) ?: return
        // Mark before emission so neither a later SideEffect nor a close reversal
        // can print this epoch again.
        openingStageTrace = stage.copy(stageSummaryLogged = true)
        android.util.Log.d("LegadoReaderMenuStages", summary)
    }

    private fun noteOpeningMeasure(slot: ReaderMenuGlassSlot, size: IntSize) {
        val old = openingStageTrace ?: return
        if (!presentationStarted || size.width <= 0 || size.height <= 0) return
        when (slot) {
            ReaderMenuGlassSlot.TOP -> if (old.topMeasure == null)
                openingStageTrace = old.copy(topMeasure = OpeningStageSize(SystemClock.uptimeMillis(),size.width,size.height))
            ReaderMenuGlassSlot.BOTTOM -> if (old.bottomMeasure == null)
                openingStageTrace = old.copy(bottomMeasure = OpeningStageSize(SystemClock.uptimeMillis(),size.width,size.height))
        }
    }
    private fun noteOpeningNativeReady(slot: ReaderMenuGlassSlot) {
        val old = openingStageTrace ?: return
        if (!presentationStarted) return
        when (slot) {
            ReaderMenuGlassSlot.TOP -> if (old.topReadyCallbackMs == null)
                openingStageTrace = old.copy(topReadyCallbackMs = SystemClock.uptimeMillis())
            ReaderMenuGlassSlot.BOTTOM -> if (old.bottomReadyCallbackMs == null)
                openingStageTrace = old.copy(bottomReadyCallbackMs = SystemClock.uptimeMillis())
        }
    }
    private fun noteOpeningAllocation(plan: ReaderMenuGlassPlan, topReady: Boolean, bottomReady: Boolean) {
        if (!presentationStarted) return
        val old = openingStageTrace ?: return
        val markPlan = old.positivePlanMs == null && plan.totalPixels > 0
        val markTop = old.topAdmittedReadyMs == null && topReady
        val markBottom = old.bottomAdmittedReadyMs == null && bottomReady
        if (!markPlan && !markTop && !markBottom) return
        val now = SystemClock.uptimeMillis()
        openingStageTrace = old.copy(
            positivePlanMs = if (markPlan) now else old.positivePlanMs,
            topPixels = if (markPlan) plan.topPixels else old.topPixels,
            bottomPixels = if (markPlan) plan.bottomPixels else old.bottomPixels,
            topAdmittedReadyMs = if (markTop) now else old.topAdmittedReadyMs,
            bottomAdmittedReadyMs = if (markBottom) now else old.bottomAdmittedReadyMs)
    }
    internal val openingPresentationForTest: ReaderMenuOpeningReceipt?
        get() = if (io.legado.app.BuildConfig.DEBUG)
            ReaderMenuOpeningReceipt(presentationEpoch,openingPhase,menuDrawWithheld,
                suppressedDraws,visibleDraws,firstVisibleFrame,committedFrame,initialFallbackReason,
                presentationStartedMs,firstVisibleMs,firstVisibleTopRevision,firstVisibleBottomRevision)
        else null

    /** Instrumentation-only first actual dispatch handoff. No polling, JSON or capture on UI. */
    internal data class FirstVisibleObservation(
        val receipt: ReaderMenuOpeningReceipt, val stages: OpeningStageTrace?,
        val motion: StagedEntranceObservation
    )
    private data class FirstVisibleObserver(
        val epoch: Long, val deliver: (FirstVisibleObservation) -> Unit
    )
    private var firstVisibleObserverForTest: FirstVisibleObserver? = null
    private var firstCommitObserverForTest: Pair<Long,(Long)->Unit>? = null

    internal fun armFirstVisibleFrameForTest(
        commit: ((Long)->Unit)? = null, deliver: (FirstVisibleObservation) -> Unit
    ): Long {
        check(io.legado.app.BuildConfig.DEBUG)
        check(!presentationStarted && firstVisibleObserverForTest == null && firstCommitObserverForTest == null)
        val epoch = presentationEpoch + 1L
        firstVisibleObserverForTest = FirstVisibleObserver(epoch, deliver)
        firstCommitObserverForTest = commit?.let { epoch to it }
        return epoch
    }

    internal fun cancelFirstVisibleFrameForTest(epoch: Long? = null) {
        if (io.legado.app.BuildConfig.DEBUG) {
            if (epoch == null || firstVisibleObserverForTest?.epoch == epoch)
                firstVisibleObserverForTest = null
            if (epoch == null || firstCommitObserverForTest?.first == epoch)
                firstCommitObserverForTest = null
        }
    }

    private fun setMenuDrawWithheld(value: Boolean) {
        if (menuDrawWithheld == value) return
        menuDrawWithheld = value
        if (!value) cancelOpeningLayoutAdmission()
        updateMenuInputSuppression()
        invalidate()
    }

    private fun updateMenuInputSuppression() {
        val block=menuDrawWithheld||directionalInputBlocked
        if(menuInputSuppressionApplied==block)return
        menuInputSuppressionApplied=block
        if(block) {
            savedAccessibility = importantForAccessibility
            savedDescendantFocusability = descendantFocusability
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            importantForAccessibility = savedAccessibility
            descendantFocusability = savedDescendantFocusability
        }
    }

    private fun currentOpeningPreferences(): OpeningPreferences = OpeningPreferences(
        UiDesignPreferences.read(context).glass,
        UiDesignPreferences.readGlassSurface(context,UiGlassSurface.READER_TOP),
        UiDesignPreferences.readGlassSurface(context,UiGlassSurface.READER_BOTTOM))

    private var previewRouteLease: ReaderPreviewRouteLease? = null
    private var previewRouteFailedWhileMoving = false
    private var previewSettledDrawObserved = false

    /** Strict synthetic fixture scope: unchanged local native TXT only. Cached online or
     * direct EPUB flows retain the baseline until separately device-accepted. */
    private fun regularDirectionalScope(preferences:OpeningPreferences):Boolean {
        val book=ReadBook.book ?: return false
        val text=ReadBook.curTextChapter ?: return false
        return ReaderMenuDirectionalMotion.regularTextScope(
            ReadBook.isLocalBook&&book.bookUrl.substringBefore('?').endsWith(".txt",ignoreCase=true),
            !book.isEpub&&!book.usesDirectReader&&!directReader&&!callBack.isEpubCoreBook()&&!ReadBook.usesPageTemplate()&&
                TextReadEnginePolicy.normalize(AppConfig.textReadEngine)==TextReadEnginePolicy.NATIVE,
            text.isCompleted&&text.chapter.bookUrl==book.bookUrl&&text.chapter.index==ReadBook.durChapterIndex&&text.pages.isNotEmpty(),
            preferences.top.strength!=UiGlassBlurStrength.OFF&&preferences.top.opacityPercent<100,
            preferences.bottom.strength!=UiGlassBlurStrength.OFF&&preferences.bottom.opacityPercent<100)
    }

    private fun requestsNativeMaterial(setting: UiGlassSurfaceSettings): Boolean =
        setting.strength != UiGlassBlurStrength.OFF && setting.opacityPercent < 100

    // No fixture or second runtime can replace proof of the displayed route.
    // A deliberately opaque rail is not a required material consumer.
    private fun directionalScope(preferences: OpeningPreferences): Boolean {
        val lease = previewRouteLease ?: return false
        return ReaderMenuDirectionalMotion.routeMaterialScope(
            lease.current(readerMenuGlassSourceState), preferences.glass, AppConfig.isEInkMode,
            !directReader && !callBack.isEpubCoreBook(),
            requestsNativeMaterial(preferences.top), requestsNativeMaterial(preferences.bottom))
    }

    // This proof governs opening and active movement only. Once fully settled,
    // the original static live glass may follow ordinary page/source updates.
    // Any later motion must recheck the same ticket before starting.
    private fun previewRouteLost(): Boolean =
        previewRouteLease?.current(readerMenuGlassSourceState) == false

    private fun rejectPreviewRouteForDraw(canvas: Canvas, motion: ReaderMenuDirectionalMotion,
        eligiblePhase: Boolean): Boolean = previewRouteLease?.rejectDraw(canvas.isHardwareAccelerated,
            motion.motionProofRequired, eligiblePhase, readerMenuGlassSourceState) == true

    /** A rapid reversal of a rejected close may still be a fully submitted,
     * stationary static panel. Its previous close ticket was canceled by
     * runMenuIn; neither arm motion nor turn current glass into SOLID. */
    private fun handleRejectedPreviewMotionStart(motion: ReaderMenuDirectionalMotion,
        target: Float, token: Long?): Boolean {
        if (!previewRouteLost()) return false
        setDirectionalInputBlocked(true)
        rejectPreviewRoute(motion, false)
        return true
    }

    /** Do not recover native recordings from a different displayed page.
     * This is an exceptional loss of the opted-in route, not a material policy. */
    private fun rejectPreviewRoute(motion: ReaderMenuDirectionalMotion, fromDraw: Boolean): Boolean {
        if (!previewRouteLost()) return true
        if (!regularDirectionalExposed && closeEpoch == null) {
            // Same withheld epoch/deadline; the baseline still checks actual
            // geometry, current recordings and the committed palette.
            if (!menuDrawWithheld) recoverRegularMotion(motion, fromDraw)
            restoreBaselineBeforeAdmission(motion)
            return false
        }
        return recoverRegularMotion(motion, fromDraw, routeLost = true)
    }

    /** Native material admission failed; the same moving chrome remains.
     * Atomically disable both consumers rather than switch render runtimes. */
    private fun restoreBaselineBeforeAdmission(motion:ReaderMenuDirectionalMotion) {
        if(activeDirectionalMotion!==motion||!menuDrawWithheld||closeEpoch!=null)return
        stopDirectionalAnimator()
        cancelOpeningLayoutAdmission()
        openingDrawReady=null
        motion.disableMaterialForCurrentChrome()
        previewRouteLease=null
        initialFallbackReason=ReaderMenuGlassReason.MOTION_RECOVERY
        firstVisibleTopRevision=null;firstVisibleBottomRevision=null;committedFrame=null
        setDirectionalInputBlocked(true)
        openingPhase=ReaderMenuOpeningPhase.COMMIT_SOLID
        invalidate()
    }

    private fun beginMenuPresentation() {
        cancelOpeningLayoutAdmission()
        manualOpticsMode=null
        previewRouteLease=null
        previewRouteFailedWhileMoving=false
        previewSettledDrawObserved=false
        manualOpticsPreflightMs=0L
        manualOpticsSettledLogged=false
        // Old manual/retained A/B modes no longer choose the runtime.
        presentationStarted = true
        topMenuCoordinatesForOpening = null
        bottomMenuCoordinatesForOpening = null
        presentationEpoch++
        if (io.legado.app.BuildConfig.DEBUG &&
            firstVisibleObserverForTest?.epoch != presentationEpoch)
            cancelFirstVisibleFrameForTest()
        presentationStartedMs = SystemClock.uptimeMillis()
        if (io.legado.app.BuildConfig.DEBUG) {
            openingStageTrace = OpeningStageTrace()
            openingExtraDetail = LongArray(READER_MENU_OPENING_DETAIL_COUNT) { -1L }
        }
        firstVisibleMs = null
        firstVisibleTopRevision = null
        firstVisibleBottomRevision = null
        suppressedDraws = 0
        openingDrawRejectCount = 0
        visibleDraws = 0
        firstVisibleFrame = null
        committedFrame = null
        openingDrawReady = null
        explicitPreferenceChange = false
        val chosen = currentOpeningPreferences()
        openingPreferences = chosen
        val selected = listOf(chosen.top,chosen.bottom).filter { it.strength != UiGlassBlurStrength.OFF }
        initialFallbackReason = when {
            AppConfig.isEInkMode || !chosen.glass || selected.isEmpty() -> ReaderMenuGlassReason.DISABLED
            selected.all { it.opacityPercent >= 100 } -> ReaderMenuGlassReason.SOLID_OPACITY
            readerMenuGlassSourceState == null -> ReaderMenuGlassReason.NO_SOURCE
            readerMenuGlassSourceState !is GlassContentRevisionSource ||
                !UiDesignPreferences.isGlassHardwareAllowed(context) -> ReaderMenuGlassReason.UNSUPPORTED
            else -> null
        }
        val eligible = initialFallbackReason == null
        directionalDraws.clear()
        directionalLastSuppressionsForTest=0
        directionalLastFractionForTest=0f
        directionalHideDeferred=false
        directionalAbortPosted=false
        directionalDisabledBeforeAdmission=false
        regularDirectionalExposed=false
        regularMotionHeldTraversals=0
        regularMotionRecoveries=0
        regularLastRecovery=0
        regularRecoveryStaticCurrent=false
        recoveryDrawOrigin=false
        clearSolidRetention(4);solidRetentionResult=0;solidRetentionHeld=0
        cancelFaultCommit();faultStatus=0
        // Admit only the real displayed native route. The existing bounded
        // producer is a material bridge until Haze AndroidView proof passes.
        if (eligible && Build.VERSION.SDK_INT >= 33) {
            val source = readerMenuGlassSourceState
            if (source != null) callBack.directionalPreviewRoute(source)?.let { check ->
                previewRouteLease = ReaderPreviewRouteLease(source) {
                    !directReader && !callBack.isEpubCoreBook() && check()
                }
            }
        }
        val nativeMaterial = eligible && previewRouteLease != null && directionalScope(chosen)
        if (!nativeMaterial) {
            previewRouteLease = null
            if (eligible) initialFallbackReason = ReaderMenuGlassReason.UNSUPPORTED
        }
        directMenuMaterial = nativeMaterial && io.legado.app.BuildConfig.DEBUG &&
            activity?.intent?.getBooleanExtra("readerMenuDirectMaterialFixture",false)==true &&
            activity?.intent?.getBooleanExtra("readerRoutePillMaterialFixture",false)!=true &&
            !readerPassiveChildExperimentForTest && manualOpticsMode==null &&
            !io.legado.app.ui.widget.ReaderMenuMaskedStrongEffectExperiment.enabled
        if(directMenuMaterial) android.util.Log.d("LegadoReaderChrome","direct-menu-gradient route admitted")
        directionalMotionForPresentation = ReaderMenuDirectionalMotion(
            regularRecovery = true,
            sharedLiveSource = if (nativeMaterial)
                io.legado.app.ui.widget.ReaderMenuSharedLiveSourceOwner(this,directMenuMaterial) else null
        )
        setDirectionalInputBlocked(true)
        if (nativeMaterial) startOpeningBarsObservation() else stopOpeningBarsObservation()
        prepareStagedEntrance(false)
        openingPhase = if (nativeMaterial) ReaderMenuOpeningPhase.WAITING else ReaderMenuOpeningPhase.LEGACY_SOLID
        setMenuDrawWithheld(nativeMaterial)
        if (!nativeMaterial && eligible) android.util.Log.w("LegadoReaderChrome",
            "Native live material unavailable for current route; using opaque theme surface")
    }

    private fun endMenuPresentation() {
        clearSolidRetention(4)
        cancelFaultCommit()
        logManualOptics(3,includeTrace=true)
        val sharedManual=manualOpticsMode==ReaderManualOpticsGate.Mode.SHARED
        manualOpticsMode=null
        previewRouteLease=null
        previewRouteFailedWhileMoving=false
        previewSettledDrawObserved=false
        manualOpticsSettledLogged=false
        cancelOpeningLayoutAdmission()
        if (io.legado.app.BuildConfig.DEBUG) cancelFirstVisibleFrameForTest()
        openingDrawReady = null
        stopStagedEntrance(reset = true)
        stopDirectionalAnimator()
        directionalLastSuppressionsForTest=activeDirectionalMotion?.suppressedDraws ?: 0
        directionalLastFractionForTest=activeDirectionalMotion?.fraction ?: 0f
        // Release the actual direct material nodes before surrendering
        // their shared route allocation. Compose disposal may follow later.
        val directEnded=directMenuMaterial
        if(directEnded)routeNativeController?.clear()
        directMenuMaterial=false
        directionalMotionForPresentation?.sharedLiveSource?.let { owner ->
            owner.close()
            if(directEnded&&io.legado.app.BuildConfig.DEBUG)
                android.util.Log.d("LegadoReaderMenuGlass","direct closed epoch=$presentationEpoch ${owner.diagnosticSummary()}")
            if(sharedManual && io.legado.app.BuildConfig.DEBUG)
                android.util.Log.d("LegadoManualOptics","scope=13 stage=7 mode=6 epoch=$presentationEpoch ${owner.diagnosticSummary()}")
        }
        directionalMotionForPresentation=null
        directionalDisabledBeforeAdmission=false
        directionalHideDeferred=false
        directionalAbortPosted=false
        lastForwardedDirectionalTouch?.recycle()
        lastForwardedDirectionalTouch=null
        pendingDirectionalCancel?.recycle()
        pendingDirectionalCancel=null
        setDirectionalInputBlocked(false)
        setMenuDrawWithheld(false)
        withheldGesture = false
        presentationStarted = false
        topMenuCoordinatesForOpening = null
        bottomMenuCoordinatesForOpening = null
        stopOpeningBarsObservation()
        openingPreferences = null
        explicitPreferenceChange = false
        openingPhase = ReaderMenuOpeningPhase.LEGACY_SOLID
    }

    override fun dispatchDraw(canvas: Canvas) {
        val currentMotion = activeDirectionalMotion
        if (currentMotion != null && (previewRouteLost() || rejectPreviewRouteForDraw(canvas, currentMotion,
            openingPhase == ReaderMenuOpeningPhase.WAITING || openingPhase == ReaderMenuOpeningPhase.GLASS))) {
            rejectPreviewRoute(currentMotion, true)
            return
        }
        if (menuDrawWithheld) {
            // Native source capture runs at pre-draw. Recheck the actual live
            // renderer at this first permitted draw, not just the earlier
            // Compose readiness callback (layout/source can change in between).
            if (canvas.isHardwareAccelerated && closeEpoch == null && (openingPhase == ReaderMenuOpeningPhase.WAITING ||
                    openingPhase == ReaderMenuOpeningPhase.GLASS) &&
                openingDrawReady?.invoke() == true) {
                openingDrawReady = null
                openingPhase = ReaderMenuOpeningPhase.GLASS
                setMenuDrawWithheld(false)
                startDirectionalIfNeeded()
            } else {
                if (io.legado.app.BuildConfig.DEBUG) {
                    suppressedDraws++
                    when {
                        !canvas.isHardwareAccelerated -> noteOpeningDrawReject("SOFTWARE_CANVAS")
                        closeEpoch != null -> noteOpeningDrawReject("CLOSING")
                        openingPhase != ReaderMenuOpeningPhase.WAITING &&
                            openingPhase != ReaderMenuOpeningPhase.GLASS -> noteOpeningDrawReject("PHASE")
                        openingDrawReady == null -> noteOpeningDrawReject("NO_COMMITTED_LEASE")
                        // The lease records its own exact rejection.
                        else -> Unit
                    }
                }
                return
            }
        }
        val directional=activeDirectionalMotion
        // Only active motion requires hardware proof; software snapshots of
        // settled material retain the original static behavior.
        if(directional!=null && directional.motionProofRequired && openingPhase==ReaderMenuOpeningPhase.GLASS && !canvas.isHardwareAccelerated)return
        if(directional!=null && directional.motionProofRequired && openingPhase==ReaderMenuOpeningPhase.GLASS && !directional.allCurrent()) {
            if(directional.regularRecovery) {
                if(!recoverRegularMotion(directional,true))return
            } else {
                directional.noteSuppression()
                if(directional.suppressedDraws<=2) postInvalidateOnAnimation()
                else if(!directionalAbortPosted) {
                    directionalAbortPosted=true;stopDirectionalAnimator()
                    val epoch=presentationEpoch
                    val generation=directionalMotionGeneration
                    val abortClose=closeEpoch
                    post {
                        if(activeDirectionalMotion===directional && presentationStarted && presentationEpoch==epoch &&
                            directionalMotionGeneration==generation && closeEpoch==abortClose) {
                            val closing=closeEpoch
                            if(closing!=null) finishDirectionalClose(closing) else runMenuOut(anim=false)
                        }
                    }
                }
                return // diagnostic rejection, not actual successful motion
            }
        }
        // Recheck after live current-recording callbacks and before the actual
        // root draw. This is still a live optical contract, not a GPU receipt.
        if (directional != null && rejectPreviewRouteForDraw(canvas, directional,
            openingPhase == ReaderMenuOpeningPhase.GLASS)) {
            rejectPreviewRoute(directional, true)
            return
        }
        super.dispatchDraw(canvas)
        val directionalDraw=if(io.legado.app.BuildConfig.DEBUG&&directional!=null&&
            (!directional.regularRecovery||manualOpticsMode!=null))directionalDrawSnapshot(directional) else null
        if(directionalDraw!=null && directionalDraws.size<96) directionalDraws+=directionalDraw
        val exposed=directional==null || if(directionalDraw!=null) {
            (directionalDraw.topHeight>0 && kotlin.math.abs(directionalDraw.topOffset)<directionalDraw.topHeight) ||
                (directionalDraw.bottomHeight>0 && kotlin.math.abs(directionalDraw.bottomOffset)<directionalDraw.bottomHeight)
        } else if(regularDirectionalExposed&&!directional.motionProofRequired&&closeEpoch==null)true
        else directionalHasExposedPixels(directional)
        if(directional?.regularRecovery==true&&canvas.isHardwareAccelerated&&exposed) {
            regularDirectionalExposed=true
            faultTicket?.takeIf{it.motion===directional&&it.epoch==presentationEpoch&&
                it.drawnFraction==null&&openingPhase==ReaderMenuOpeningPhase.GLASS&&directional.fraction>0f}
                ?.drawnFraction=directional.fraction
        }
        if (io.legado.app.BuildConfig.DEBUG && visibility == VISIBLE && committedFrame != null && exposed) {
            visibleDraws++
            if (firstVisibleFrame == null) {
                val firstVisibleEpoch = presentationEpoch
                firstVisibleFrame = committedFrame
                if(directional!=null && openingPhase==ReaderMenuOpeningPhase.GLASS) {
                    firstVisibleTopRevision=directional.revision(ReaderMenuDirectionalMotion.Slot.TOP)
                    firstVisibleBottomRevision=directional.revision(ReaderMenuDirectionalMotion.Slot.BOTTOM)
                }
                firstVisibleMs = SystemClock.uptimeMillis()
                val observer = firstVisibleObserverForTest
                firstVisibleObserverForTest = null
                if (observer != null && observer.epoch == presentationEpoch && presentationStarted &&
                    closeEpoch == null && isShown)
                    observer.deliver(FirstVisibleObservation(checkNotNull(openingPresentationForTest),openingStageTrace,
                        checkNotNull(stagedEntranceForTest)))
                android.util.Log.d("LegadoReaderMenuGlass", "opening epoch=$presentationEpoch firstVisible=" +
                    "${firstVisibleFrame?.phase} elapsedMs=${checkNotNull(firstVisibleMs)-presentationStartedMs} " +
                    "topReady=${firstVisibleFrame?.topReady} bottomReady=${firstVisibleFrame?.bottomReady} " +
                    "topRevision=$firstVisibleTopRevision bottomRevision=$firstVisibleBottomRevision " +
                    "fallback=$initialFallbackReason suppressedDraws=$suppressedDraws")
                logOpeningExtraDetail(firstVisibleEpoch)
            }
        }
        if(directional==null)noteStagedEntranceDraw(canvas.isHardwareAccelerated)
        else if(directional.fraction==1f && directionalAnimator==null && closeEpoch==null && exposed &&
            (canvas.isHardwareAccelerated||openingPhase!=ReaderMenuOpeningPhase.GLASS) &&
            (directional.motionProofRequired||directionalInputBlocked||regularMotionGuard!=null)) {
            directional.motionProofRequired=false
            clearRegularMotionGuard()
            setDirectionalInputBlocked(false)
        }
        // Witness a real post-super settled hardware draw, not hardware
        // presentation. recoverSettled() alone is not such a witness.
        if(previewRouteLease!=null&&directional!=null&&canvas.isHardwareAccelerated&&
            directional.fraction==1f&&directionalAnimator==null&&closeEpoch==null&&exposed&&
            !directional.motionProofRequired&&!menuDrawWithheld&&
            (openingPhase==ReaderMenuOpeningPhase.GLASS||openingPhase==ReaderMenuOpeningPhase.SOLID))
            previewSettledDrawObserved=true
        if(manualOpticsMode!=null && !manualOpticsSettledLogged && canvas.isHardwareAccelerated &&
            firstVisibleMs!=null && closeEpoch==null && exposed &&
            (if(directional==null) !stagedEntrancePending && stagedEntranceAnimator==null && stagedEntranceScale==1f
            else directional.fraction==1f && directionalAnimator==null)) {
            manualOpticsSettledLogged=true
            logManualOptics(2)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // A gesture begun before presentation is never forwarded merely because
        // the material became ready between its DOWN and UP.
        val blocked=menuDrawWithheld||directionalInputBlocked
        if (event.actionMasked == MotionEvent.ACTION_DOWN) withheldGesture = blocked
        val consume = blocked || withheldGesture
        val terminal=event.actionMasked==MotionEvent.ACTION_UP||event.actionMasked==MotionEvent.ACTION_CANCEL
        if (terminal) withheldGesture = false
        if(consume)return true
        if(activeDirectionalMotion==null)return super.dispatchTouchEvent(event)
        lastForwardedDirectionalTouch?.recycle()
        lastForwardedDirectionalTouch=if(terminal)null else MotionEvent.obtain(event)
        forwardingDirectionalTouch=true
        return try {
            val handled=super.dispatchTouchEvent(event)
            if(event.actionMasked==MotionEvent.ACTION_DOWN&&!handled) {
                lastForwardedDirectionalTouch?.recycle()
                lastForwardedDirectionalTouch=null
            }
            handled
        } finally {
            forwardingDirectionalTouch=false
            val cancel=pendingDirectionalCancel
            pendingDirectionalCancel=null
            if(cancel!=null)dispatchDirectionalCancel(cancel)
        }
    }
    internal var appliedGlassPlanForTest: Pair<UiGlassBlurStrength, ReaderMenuGlassPlan>? = null
        private set
    // endregion

    init {
        // 设置 FrameLayout 背景透明，避免退出时闪白屏
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        upBrightnessState()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        buttonMetadataOwner.attach()
        buttonMetadataScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // Prefetch model metadata, not a hidden Compose/Coil subtree.
        updateButtonLayout()
    }

    override fun onDetachedFromWindow() {
        buttonMetadataOwner.detach()
        buttonMetadataJob?.cancel()
        buttonMetadataJob = null
        buttonMetadataScope?.cancel()
        buttonMetadataScope = null
        publishedButtonTicket = null
        buttonSnapshot = null
        super.onDetachedFromWindow()
        buttonIconGeneration++
        buttonIconReceipts.reset(buttonIconGeneration)
        routeChrome.detach()
        onMenuOutEnd = null
        topMenuVisibility.targetState = false
        bottomMenuVisibility.targetState = false
        visibility = INVISIBLE
        dropRetainedMenu()
        routeNativeController?.clear()
        routeNativeController = null
        menuComposition.unmount()
        endMenuPresentation()
        topMenuVisibility = MutableTransitionState(false)
        bottomMenuVisibility = MutableTransitionState(false)
        bottomMenuBounds = null
        canShowMenu = false
        readerMenuGlassSourceState = null
        contentObserver?.let {
            context.contentResolver.unregisterContentObserver(it)
            contentObserver = null
        }
    }

    // region Compose content
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ReadMenuContent(prime:Boolean=false,viewportPolicy:ReaderMenuViewportPolicy?=null) {
        var viewportRejected by remember { mutableStateOf(false) }
        val viewport=viewportPolicy?.takeUnless{prime||viewportRejected}
        fun rejectViewport() {
            if(!viewportRejected) {
                viewportRejected=true
                if(io.legado.app.BuildConfig.DEBUG)android.util.Log.w("LegadoReaderMenuLayout",
                    "actual constraint differs from route viewport; use actual local constraint fallback")
            }
        }
        val compositionColorTick = colorTick
        val compositionEpoch = presentationEpoch
        noteOpeningDetail("contentEnter", compositionEpoch)
        // Preserve this composition's existing theme-palette observation.
        rememberThemeUiPalette().signature
        val compositionBaseColor = menuBaseColor()
        val compositionThemeInputs = if (menuDrawWithheld) currentOpeningThemeInputs(compositionBaseColor) else null
        val originalStyle = rememberReadMenuStyle(compositionBaseColor)
        val topSetting = rememberUiGlassSurface(UiGlassSurface.READER_TOP)
        val bottomSetting = rememberUiGlassSurface(UiGlassSurface.READER_BOTTOM)
        val style = remember(originalStyle) { originalStyle.copy(surface = originalStyle.surface.copy(alpha = 1f)) }
        val settings = rememberUiDesignSettings()
        noteOpeningDetail("styleInputsReady", compositionEpoch)
        val nativeDirectional=if(prime)null else directionalMotionForPresentation
        val directional=if(prime)null else activeDirectionalMotion
        val directComposition=!prime&&directMenuMaterial&&nativeDirectional!=null
        val controller = remember(nativeDirectional,directComposition) {
            ReaderMenuGlassController(nativeDirectional,directComposition)
        }
        var measuredTop by remember { mutableStateOf(IntSize.Zero) }
        var measuredBottom by remember { mutableStateOf(IntSize.Zero) }
        var topNativeReady by remember { mutableStateOf(false) }
        var bottomNativeReady by remember { mutableStateOf(false) }
        val phase = if(prime)ReaderMenuOpeningPhase.LEGACY_SOLID else openingPhase
        val prepareUnboundGlassChild = !prime&&io.legado.app.BuildConfig.DEBUG &&
            readerPassiveChildExperimentForTest && menuDrawWithheld && closeEpoch == null &&
            (phase == ReaderMenuOpeningPhase.WAITING || phase == ReaderMenuOpeningPhase.GLASS)
        val staged = prime || directional != null || phase != ReaderMenuOpeningPhase.LEGACY_SOLID
        val stableBars = if (staged) stableBarsDuringOpening() else null
        val foregroundMotion = Modifier
        // Intentional preference edits *after* the opening may still change
        // the live material; only automatic late initial admission is latched.
        val currentPreferences = OpeningPreferences(settings.glass,topSetting,bottomSetting)
        val changedByUser = explicitPreferenceChange || (!menuDrawWithheld &&
            openingPreferences?.let { it != currentPreferences } == true)
        val sampleSource = if(prime)null else readerMenuGlassSourceState
        val explicitPairRestore=directional!=null&&directional.pairLatched&&phase==ReaderMenuOpeningPhase.SOLID&&
            !menuDrawWithheld&&!previewRouteFailedWhileMoving&&directional.canResetAfterExplicitChange(changedByUser)
        val unavailable = when {
            !prime && previewRouteLease == null -> initialFallbackReason ?: ReaderMenuGlassReason.UNSUPPORTED
            directional?.pairLatched==true && !explicitPairRestore -> ReaderMenuGlassReason.MOTION_RECOVERY
            AppConfig.isEInkMode || !settings.glass -> ReaderMenuGlassReason.DISABLED
            sampleSource == null -> ReaderMenuGlassReason.NO_SOURCE
            !UiDesignPreferences.isGlassHardwareAllowed(context) -> ReaderMenuGlassReason.UNSUPPORTED
            phase == ReaderMenuOpeningPhase.COMMIT_SOLID ||
                (phase == ReaderMenuOpeningPhase.SOLID || phase == ReaderMenuOpeningPhase.LEGACY_SOLID) &&
                    !changedByUser -> initialFallbackReason ?: ReaderMenuGlassReason.INITIAL_FALLBACK
            else -> null
        }
        val topAppearance = if (unavailable == null && requestsNativeMaterial(topSetting))
            remember(style,topSetting.opacityPercent) {
                memoizedOpeningAppearance(style,topSetting.opacityPercent,ReaderMenuGlassSlot.TOP,compositionEpoch)
            } else null
        val bottomAppearance = if (unavailable == null && requestsNativeMaterial(bottomSetting)) {
            // Same exact appearance input is common for linked surfaces;
            // contrast/ink depends on opacity, not the blur strength.
            if (requestsNativeMaterial(topSetting) &&
                topSetting.opacityPercent == bottomSetting.opacityPercent) topAppearance
            else remember(style,bottomSetting.opacityPercent) {
                memoizedOpeningAppearance(style,bottomSetting.opacityPercent,ReaderMenuGlassSlot.BOTTOM,compositionEpoch)
            }
        } else null
        noteOpeningDetail("appearanceReady", compositionEpoch)
        val topStrength = if(topAppearance != null) topSetting.strength else UiGlassBlurStrength.OFF
        val bottomStrength = if(bottomAppearance != null) bottomSetting.strength else UiGlassBlurStrength.OFF
        val strength = if(topStrength.capturePixels >= bottomStrength.capturePixels) topStrength else bottomStrength
        val allocation = ReaderMenuGlassPlan.allocateAdaptive(measuredTop,measuredBottom,
            topStrength,bottomStrength,unavailable)
        val topGlass = allocation.topPixels > 0
        val bottomGlass = allocation.bottomPixels > 0
        // While the entire opening is still withheld, measure each requested
        // passive host in the first card layout. Its zero allocation means no
        // source binding or renderer. Admit the actual measured plan later
        // without inserting a fresh AndroidView/Box into the ready card.
        val mountTopHost = readerMenuMountSlot(phase,allocation,ReaderMenuGlassSlot.TOP,topAppearance != null)
        val mountBottomHost = readerMenuMountSlot(phase,allocation,ReaderMenuGlassSlot.BOTTOM,bottomAppearance != null)
        // The hidden first composition owns the exact prospective optical
        // palette, so real native readiness can be admitted by dispatchDraw
        // without waiting another complete composition/layout. It still
        // cannot draw unless actual measured allocation matches these slots.
        val prepareTop = readerMenuPrepareSlot(phase,menuDrawWithheld,allocation,
            ReaderMenuGlassSlot.TOP,topAppearance != null)
        val prepareBottom = readerMenuPrepareSlot(phase,menuDrawWithheld,allocation,
            ReaderMenuGlassSlot.BOTTOM,bottomAppearance != null)
        val preparingFirstDraw = menuDrawWithheld && (phase == ReaderMenuOpeningPhase.WAITING ||
            phase == ReaderMenuOpeningPhase.GLASS)
        val prospectiveTop = preparingFirstDraw && prepareTop
        val prospectiveBottom = preparingFirstDraw && prepareBottom
        // Observe callback state for later live updates without allowing its
        // posted notification to delay the first actual native-ready draw.
        val topTintPrepared = if (prospectiveTop) true else {
            topNativeReady
            controller.isReady(ReaderMenuGlassSlot.TOP)
        }
        val bottomTintPrepared = if (prospectiveBottom) true else {
            bottomNativeReady
            controller.isReady(ReaderMenuGlassSlot.BOTTOM)
        }
        val topStyle = if (prepareTop) topAppearance?.style ?: style else style
        val bottomStyle = if (prepareBottom) bottomAppearance?.style ?: style else style
        fun frame(plan: ReaderMenuGlassPlan, f: ReaderMenuOpeningPhase,
            topReady: Boolean, bottomReady: Boolean) =
            ReaderMenuVisibleFrame(f,topReady,bottomReady,
                topStyle.surface.toArgb(),bottomStyle.surface.toArgb(),
                topStyle.primaryText.toArgb(),bottomStyle.primaryText.toArgb(),
                topStyle.secondaryText.toArgb(),bottomStyle.secondaryText.toArgb(),
                topStyle.accent.toArgb(),bottomStyle.accent.toArgb(),
                if (topReady) topAppearance?.tint?.toArgb() else null,
                if (bottomReady) bottomAppearance?.tint?.toArgb() else null,
                plan.reason)
        if(!prime) {
        LaunchedEffect(allocation,topSetting,bottomSetting,topAppearance,bottomAppearance) {
            if (io.legado.app.BuildConfig.DEBUG) android.util.Log.d("LegadoReaderMenuGlass",
                "menu admission=${allocation.reason} requested=${allocation.topRequested}+${allocation.bottomRequested} " +
                    "allocated=${allocation.totalPixels} capsuleReserve=600000 budget=${strength.capturePixels} " +
                    "topRequestedOpacity=${topSetting.opacityPercent} topEffectiveAlpha=${topAppearance?.tint?.alpha} " +
                    "bottomRequestedOpacity=${bottomSetting.opacityPercent} bottomEffectiveAlpha=${bottomAppearance?.tint?.alpha}")
        }
        // In the first native layout both card sizes may already be known
        // while the earlier composition still holds NOT_MEASURED. Prime only
        // the truly placed passive hosts in global layout, before pre-draw;
        // binding inside Compose measurement could recursively add a child.
        // SideEffect and native dispatch still own palette and fresh-revision gates.
        DisposableEffect(controller,compositionEpoch,phase,closeEpoch,sampleSource,
            currentPreferences,compositionColorTick,topStrength,bottomStrength,unavailable,allocation.reason) {
            var dispose: (() -> Unit)? = null
            if (phase == ReaderMenuOpeningPhase.WAITING && menuDrawWithheld && closeEpoch == null &&
                unavailable == null && allocation.reason == ReaderMenuGlassReason.NOT_MEASURED &&
                sampleSource is GlassContentRevisionSource && isAttachedToWindow) {
                val observer = viewTreeObserver
                if (observer.isAlive) {
                    val expectedEpoch = compositionEpoch
                    val expectedColorTick = compositionColorTick
                    val expectedSource = sampleSource
                    var listener: ViewTreeObserver.OnGlobalLayoutListener?=null
                    lateinit var admit: ()->Unit
                    lateinit var remove: () -> Unit
                    remove = {
                        listener?.let{if(observer.isAlive)observer.removeOnGlobalLayoutListener(it)}
                        if(controller.onDirectPlacement===admit)controller.onDirectPlacement=null
                        if (openingLayoutAdmissionCancel === remove) openingLayoutAdmissionCancel = null
                    }
                    admit = {
                        val valid = openingLayoutAdmissionCancel === remove && presentationStarted && presentationEpoch == expectedEpoch &&
                            openingPhase == ReaderMenuOpeningPhase.WAITING && menuDrawWithheld &&
                            closeEpoch == null && topMenuVisibility.targetState && bottomMenuVisibility.targetState &&
                            isAttachedToWindow && isShown && readerMenuGlassSourceState === expectedSource &&
                            expectedSource.isAttachedToWindow && expectedSource.isShown &&
                            colorTick == expectedColorTick && currentOpeningPreferences() == currentPreferences &&
                            !AppConfig.isEInkMode && UiDesignPreferences.isGlassHardwareAllowed(context)
                        val now = SystemClock.uptimeMillis()
                        if (!valid || (readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,
                                closeEpoch != null,presentationStartedMs,now) ?: 0L) <= 0L) {
                            remove()
                        } else {
                            if (io.legado.app.BuildConfig.DEBUG && !directComposition)
                                noteOpeningExtraDetail(expectedEpoch,13)
                            val top = measuredTop
                            val bottom = measuredBottom
                            val earlyPlan = readerMenuEarlyMeasuredPlan(openingPhase,menuDrawWithheld,
                                closeEpoch != null,valid,presentationStartedMs,now,top,bottom,
                                topStrength,bottomStrength,unavailable)
                            if (earlyPlan != null && controller.hasOpeningMeasuredHosts(earlyPlan,top,bottom,expectedSource)) {
                                val remaining = readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,
                                    closeEpoch != null,presentationStartedMs,SystemClock.uptimeMillis())
                                remove()
                                if (remaining != null && remaining > 0L) {
                                    if (io.legado.app.BuildConfig.DEBUG) noteOpeningExtraDetail(expectedEpoch,14)
                                    controller.configure(expectedSource,topStrength,earlyPlan,bottomStrength)
                                    if (io.legado.app.BuildConfig.DEBUG) {
                                        noteOpeningExtraDetail(expectedEpoch,15)
                                        noteOpeningAllocation(earlyPlan,false,false)
                                    }
                                }
                            }
                        }
                    }
                    cancelOpeningLayoutAdmission()
                    openingLayoutAdmissionCancel = remove
                    if(directComposition) {
                        // Both actual card draw nodes supply live coordinates.
                        // There is no child AndroidView layout to wait for.
                        controller.onDirectPlacement=admit
                        admit()
                    } else {
                        listener=ViewTreeObserver.OnGlobalLayoutListener{admit()}
                        observer.addOnGlobalLayoutListener(checkNotNull(listener))
                    }
                    dispose = remove
                }
            }
            onDispose { dispose?.invoke() }
        }
        // Timeout is a MAXIMUM readiness wait, never a fixed presentation
        // delay. A valid current recording releases the gate at its commit.
        // On an initial failure, show one intentional solid presentation for
        // this open, never late-swap that visible solid to glass.
        // One deadline for the opening, including the interval between
        // readiness commitment and the first actual permitted hardware draw.
        LaunchedEffect(presentationEpoch,closeEpoch) {
            // A close can be reversed before its posted finish consumes the
            // epoch, even after GLASS was committed but the first draw is still
            // withheld. Resume the same original deadline, never a new wait.
            val remaining = readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,
                closeEpoch != null,presentationStartedMs,SystemClock.uptimeMillis())
            if (remaining != null) {
                delay(remaining)
                if (readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,
                        closeEpoch != null,presentationStartedMs,SystemClock.uptimeMillis()) != null) {
                    cancelOpeningLayoutAdmission()
                    openingDrawReady = null
                    initialFallbackReason = ReaderMenuGlassReason.INITIAL_TIMEOUT
                    openingPhase = ReaderMenuOpeningPhase.COMMIT_SOLID
                }
            }
        }
        SideEffect {
            if (!prime && (!presentationStarted || compositionEpoch != presentationEpoch)) return@SideEffect
            if (io.legado.app.BuildConfig.DEBUG && presentationStarted &&
                compositionEpoch == presentationEpoch && closeEpoch == null &&
                phase != ReaderMenuOpeningPhase.LEGACY_SOLID) {
                openingStageTrace?.let { stage ->
                    if (stage.firstComposeCommitMs == null) {
                        val now = SystemClock.uptimeMillis()
                        openingStageTrace = stage.copy(firstComposeCommitMs = now)
                        android.util.Log.d("LegadoReaderMenuTiming", "epoch=$compositionEpoch start=$presentationStartedMs mount=${stage.mountStartMs} firstComposeCommit=$now")
                        tryLogOpeningStageSummary(compositionEpoch)
                    }
                }
            }
            if(directional!=null&&directional.regularRecovery && !regularDirectionalExposed&&
                previewRouteLease!=null && (phase==ReaderMenuOpeningPhase.WAITING || phase==ReaderMenuOpeningPhase.GLASS) &&
                menuDrawWithheld && closeEpoch==null &&
                (!directionalScope(currentPreferences)||!ReaderMenuDirectionalMotion.requiredMeasuredPlan(
                    phase==ReaderMenuOpeningPhase.COMMIT_SOLID||phase==ReaderMenuOpeningPhase.SOLID,
                    allocation.reason!=ReaderMenuGlassReason.NOT_MEASURED,allocation.topPixels,allocation.bottomPixels,
                    requestsNativeMaterial(topSetting), requestsNativeMaterial(bottomSetting)))) {
                restoreBaselineBeforeAdmission(directional)
                return@SideEffect
            }
            if(explicitPairRestore && directional?.resetAfterExplicitChange(changedByUser)!=true) {
                // A surviving old participant cannot be rebound into a new pair.
                openingPreferences=currentPreferences;explicitPreferenceChange=false
                setDirectionalInputBlocked(true);setMenuDrawWithheld(true)
                initialFallbackReason=ReaderMenuGlassReason.MOTION_RECOVERY;openingPhase=ReaderMenuOpeningPhase.COMMIT_SOLID
                controller.configure(sampleSource,UiGlassBlurStrength.OFF,allocation.copy(topPixels=0,bottomPixels=0,
                    reason=ReaderMenuGlassReason.MOTION_RECOVERY),UiGlassBlurStrength.OFF)
                return@SideEffect
            }
            if (!prime && directional != null && phase == ReaderMenuOpeningPhase.GLASS && !menuDrawWithheld) {
                val previous = openingPreferences
                val topRequested = requestsNativeMaterial(topSetting)
                val bottomRequested = requestsNativeMaterial(bottomSetting)
                if (!directionalScope(currentPreferences) ||
                    !ReaderMenuDirectionalMotion.requiredMeasuredPlan(false, true, allocation.topPixels,
                        allocation.bottomPixels, topRequested, bottomRequested)) {
                    stopDirectionalAnimator()
                    directional.disableMaterialForCurrentChrome()
                    previewRouteLease = null
                    initialFallbackReason = if (!currentPreferences.glass || AppConfig.isEInkMode ||
                        (!topRequested && !bottomRequested)) ReaderMenuGlassReason.DISABLED
                        else ReaderMenuGlassReason.MOTION_RECOVERY
                    openingPreferences = currentPreferences
                    explicitPreferenceChange = false
                    controller.clear()
                    if (closeEpoch == null) {
                        // Preserve the user's opened chrome and existing route commands.
                        directional.update(1f)
                        setDirectionalInputBlocked(true)
                        setMenuDrawWithheld(true)
                        openingPhase = ReaderMenuOpeningPhase.COMMIT_SOLID
                    } else {
                        openingPhase = ReaderMenuOpeningPhase.SOLID
                        // An already requested close still completes; it must
                        // not wait for a revoked material consumer.
                        val closing = closeEpoch
                        if (closing != null) post { finishDirectionalClose(closing) }
                    }
                    return@SideEffect
                }
                if (previous != null &&
                    (requestsNativeMaterial(previous.top) != topRequested ||
                        requestsNativeMaterial(previous.bottom) != bottomRequested)) {
                    // configure() invalidates the shared receipt when the
                    // required set changes. The next root draw must obtain a
                    // new exact current receipt, even after a settled open.
                    openingPreferences = currentPreferences
                    directional.motionProofRequired = true
                    setDirectionalInputBlocked(true)
                    armRegularMotionGuard()
                }
            }
            if (changedByUser && !menuDrawWithheld) explicitPreferenceChange = true
            controller.configure(sampleSource, topStrength, allocation, bottomStrength)
            val currentTopReady = topGlass && controller.isReady(ReaderMenuGlassSlot.TOP)
            val currentBottomReady = bottomGlass && controller.isReady(ReaderMenuGlassSlot.BOTTOM)
            if (io.legado.app.BuildConfig.DEBUG) noteOpeningAllocation(allocation,currentTopReady,currentBottomReady)
            val opening = closeEpoch == null && topMenuVisibility.targetState && bottomMenuVisibility.targetState
            val decision = if (opening) readerMenuOpeningDecision(phase,unavailable,allocation,
                currentTopReady,currentBottomReady) else phase
            // The current composition already commits its contrast palette
            // and prospective tint while withheld. The actual current native
            // draw lease, not this receipt alone, permits visible drawing.
            if (io.legado.app.BuildConfig.DEBUG) {
                appliedGlassPlanForTest = strength to allocation
                committedFrame = frame(allocation,decision,currentTopReady,currentBottomReady)
            }
            if (opening && openingPhase == phase) {
                if (phase == ReaderMenuOpeningPhase.WAITING && decision == ReaderMenuOpeningPhase.COMMIT_SOLID) {
                    cancelOpeningLayoutAdmission()
                    initialFallbackReason = unavailable ?: if (topAppearance == null && bottomAppearance == null &&
                        listOf(topSetting,bottomSetting).any { it.strength != UiGlassBlurStrength.OFF &&
                            it.opacityPercent < 100 }) ReaderMenuGlassReason.CONTRAST else allocation.reason
                }
                if (decision != phase) openingPhase = decision
                if ((decision == ReaderMenuOpeningPhase.WAITING || decision == ReaderMenuOpeningPhase.GLASS) &&
                    menuDrawWithheld) {
                    // This SideEffect certifies that these exact prospective
                    // foregrounds and tint are already applied in Compose.
                    // The real draw checks current placed hosts, their actual
                    // allocation and fresh producer receipts. No readiness-only
                    // callback or guessed size can admit a visible frame.
                    val preparedEpoch = compositionEpoch
                    val preparedColorTick = compositionColorTick
                    val preparedSource = sampleSource
                    val preparedPaletteMs = if (io.legado.app.BuildConfig.DEBUG) SystemClock.uptimeMillis() else 0L
                    val preparedPalette = if (io.legado.app.BuildConfig.DEBUG)
                        frame(allocation,ReaderMenuOpeningPhase.GLASS,prepareTop,prepareBottom) else null
                    openingDrawReady = if (unavailable == null && (prepareTop || prepareBottom) &&
                        preparedSource is GlassContentRevisionSource) {
                        ready@{
                            val attemptMs = if (io.legado.app.BuildConfig.DEBUG)
                                SystemClock.uptimeMillis() else null
                            fun reject(reason: String): Boolean {
                                if (io.legado.app.BuildConfig.DEBUG && presentationEpoch == preparedEpoch)
                                    noteOpeningDrawReject(reason,attemptMs)
                                return false
                            }
                            fun timeLeft() = (readerMenuInitialWaitRemaining(openingPhase,menuDrawWithheld,
                                closeEpoch != null,presentationStartedMs,SystemClock.uptimeMillis()) ?: 0L) > 0L
                            if (!timeLeft()) return@ready reject("DEADLINE_ENTRY")
                            if (!presentationStarted || presentationEpoch != preparedEpoch ||
                                colorTick != preparedColorTick || readerMenuGlassSourceState !== preparedSource ||
                                !preparedSource.isAttachedToWindow || !preparedSource.isShown ||
                                !isAttachedToWindow || !isShown ||
                                !topMenuVisibility.targetState || !bottomMenuVisibility.targetState)
                                return@ready reject("STALE_OPENING")
                            if(viewport!=null&&viewportRejected)return@ready reject("VIEWPORT_POLICY_MISMATCH")
                            val insetProof = currentOpeningInsetsProof(stableBars) ?: return@ready reject(openingInsetsRejectReason)
                            val top = measuredTop
                            val bottom = measuredBottom
                            val realPlan = ReaderMenuGlassPlan.allocateAdaptive(top,bottom,topStrength,bottomStrength)
                            if(directional!=null&&directional.regularRecovery&&
                                (!directionalScope(currentPreferences) || !ReaderMenuDirectionalMotion.requiredMeasuredPlan(
                                    false, true, realPlan.topPixels, realPlan.bottomPixels,
                                    requestsNativeMaterial(topSetting), requestsNativeMaterial(bottomSetting)))) {
                                restoreBaselineBeforeAdmission(directional)
                                return@ready reject("REQUIRED_MATERIAL_OR_SCOPE")
                            }
                            if (!readerMenuPreparedSlotsMatch(realPlan,prepareTop,prepareBottom))
                                return@ready reject("PREPARED_SLOTS")
                            if (!controller.hasOpeningCurrentPlan(preparedSource,realPlan,top,bottom,topStrength,bottomStrength))
                                return@ready reject("CURRENT_PLAN")
                            if ((prepareTop && !controller.isReady(ReaderMenuGlassSlot.TOP)) ||
                                (prepareBottom && !controller.isReady(ReaderMenuGlassSlot.BOTTOM)))
                                return@ready reject("NATIVE_NOT_READY")
                            if (currentOpeningPreferences() != currentPreferences || AppConfig.isEInkMode ||
                                !UiDesignPreferences.isGlassHardwareAllowed(context) ||
                                compositionThemeInputs != currentOpeningThemeInputs())
                                return@ready reject("VISUAL_INPUT_CHANGED")
                            if (!timeLeft()) return@ready reject("DEADLINE_AFTER_VISUAL_INPUT")
                            val topRecord = if (prepareTop)
                                controller.currentOpeningRecording(ReaderMenuGlassSlot.TOP,preparedSource) else null
                            val bottomRecord = if (prepareBottom)
                                controller.currentOpeningRecording(ReaderMenuGlassSlot.BOTTOM,preparedSource) else null
                            if (!readerMenuPreparedRevisionsMatch(realPlan,topRecord?.revision,bottomRecord?.revision))
                                return@ready reject("RECORDINGS_NOT_CURRENT")
                            if (!timeLeft()) return@ready reject("DEADLINE_AFTER_RECORDINGS")
                            if (io.legado.app.BuildConfig.DEBUG) {
                                val palette = checkNotNull(preparedPalette)
                                firstVisibleTopRevision = topRecord?.revision
                                firstVisibleBottomRevision = bottomRecord?.revision
                                noteOpeningAllocation(realPlan,prepareTop,prepareBottom)
                                val readyAt = SystemClock.uptimeMillis()
                                openingStageTrace = openingStageTrace?.copy(drawProof = OpeningDrawProof(
                                    preparedEpoch,preparedPaletteMs,palette,
                                    readyAt.takeIf { prepareTop },readyAt.takeIf { prepareBottom },
                                    topRecord,bottomRecord,
                                    OpeningStageSize(readyAt,top.width,top.height),
                                    OpeningStageSize(readyAt,bottom.width,bottom.height),
                                    realPlan.topPixels,realPlan.bottomPixels,insetProof))
                                appliedGlassPlanForTest = strength to realPlan
                                committedFrame = palette.copy(reason = realPlan.reason)
                            }
                            true
                        }
                    } else null
                    if (openingDrawReady != null) invalidate()
                } else if (decision == ReaderMenuOpeningPhase.SOLID && menuDrawWithheld) {
                    openingDrawReady = null
                    if(directional?.pairLatched==true) {
                        // The actual zero-allocation opaque palette has just
                        // committed. Only a later preference edit may restore glass.
                        openingPreferences=currentPreferences;explicitPreferenceChange=false
                        if(allocation.topPixels==0&&allocation.bottomPixels==0)clearSolidRetention(2)
                    }
                    setMenuDrawWithheld(false)
                    startDirectionalIfNeeded()
                }
            }
        }
        DisposableEffect(controller) {
            routeNativeController=controller
            onDispose {
                controller.clear()
                if(routeNativeController===controller)routeNativeController=null
                if (io.legado.app.BuildConfig.DEBUG) appliedGlassPlanForTest = null
            }
        }
        }
        if (!prime) SideEffect { if (presentationStarted && compositionEpoch == presentationEpoch) startDirectionalIfNeeded() }
        val spatial = readerSpatialMotion(!prime&&menuAnimationEnabled, fast = true)
        val effects = readerEffectsMotion(!prime&&menuAnimationEnabled)
        if(!prime)LaunchedEffect(closeEpoch, topMenuVisibility.isIdle, bottomMenuVisibility.isIdle,
            topMenuVisibility.currentState, bottomMenuVisibility.currentState) {
            val token = closeEpoch ?: return@LaunchedEffect
            if (topMenuVisibility.isIdle && bottomMenuVisibility.isIdle &&
                !topMenuVisibility.currentState && !bottomMenuVisibility.currentState &&
                !topMenuVisibility.targetState && !bottomMenuVisibility.targetState) post { finishMenuOut(token) }
        }
        noteOpeningDetail("fontStart", compositionEpoch)
        // LegadoComposeTheme already installs the reader's exact body font and typography.
        noteOpeningDetail("fontsReady", compositionEpoch)

        Box(modifier = Modifier.fillMaxSize()) {
            ReaderMenuDismissLayer(!prime&&(topMenuVisibility.targetState || bottomMenuVisibility.targetState)) { runMenuOut() }

            // 顶栏（带状态栏 padding）
            AnimatedVisibility(
                visibleState = if(prime)remember{MutableTransitionState(true)} else topMenuVisibility,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = if (staged) EnterTransition.None else slideInVertically(animationSpec = spatial) { -it } + fadeIn(effects),
                exit = if(prime || directional != null) ExitTransition.None else slideOutVertically(animationSpec = spatial) { -it } + fadeOut(effects)
            ) {
                // The menu requests both bars. Reserve their stable inset during
                // staged opening, rather than the transient hidden-bar zero.
                val composeStatusBarHeight = (if (staged) WindowInsets.statusBarsIgnoringVisibility else WindowInsets.statusBars)
                    .asPaddingValues()
                    .calculateTopPadding()
                val platformStatusBarHeight = stableBars?.let { bars -> with(LocalDensity.current) { bars.top.toDp() } }
                val statusBarHeight = platformStatusBarHeight ?: composeStatusBarHeight
                // Keep the actual system inset separate and solid for status-icon
                // contrast. Only the control card below is floating and sampled.
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.fillMaxWidth().height(statusBarHeight).background(style.surface))
                    ReaderMenuWidthBox(Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                        viewport?.safeWidthPx,::rejectViewport,
                        if(io.legado.app.BuildConfig.DEBUG) {
                            { noteOpeningExtraDetail(compositionEpoch,4); Unit }
                        } else null
                    ) { actualWidth ->
                        val sideInset=readerMenuTopSideInset(actualWidth,AppConfig.isEInkMode)
                        val topRadius = if (AppConfig.isEInkMode || actualWidth < 320.dp) 0.dp
                            else style.panelRadius.coerceIn(20.dp,28.dp)
                        Box(Modifier.fillMaxWidth()
                            .padding(horizontal = sideInset, vertical = if (topRadius > 0.dp) 4.dp else 0.dp)
                            .directionalRailDraw(directional,ReaderMenuDirectionalMotion.Slot.TOP)
                            .clip(RoundedCornerShape(topRadius))
                            .onGloballyPositioned { coordinates ->
                                if(!prime)topMenuCoordinatesForOpening = coordinates
                            }
                            .onSizeChanged {
                                if(prime){retainedMenuOwner?.notePrimeSize(true,it.width,it.height);return@onSizeChanged}
                                if(viewport!=null&&it.width>0&&it.width!=viewport.topCardWidthPx)rejectViewport()
                                retainedMenuOwner?.noteOpenSize(true,it.width,it.height)
                                if (io.legado.app.BuildConfig.DEBUG) {
                                    noteOpeningMeasure(ReaderMenuGlassSlot.TOP,it)
                                    if (it.width > 0 && it.height > 0)
                                        noteOpeningExtraDetail(compositionEpoch,6)
                                }
                                if (measuredTop != it) measuredTop = it
                            }) {
                            if (mountTopHost && topAppearance != null) {
                                if (io.legado.app.BuildConfig.DEBUG && !directComposition)
                                    noteOpeningExtraDetail(compositionEpoch,5)
                                ReaderMenuGlassLayer(controller, ReaderMenuGlassSlot.TOP, topStrength,
                                    style.surface, topAppearance.tint, topRadius,topTintPrepared,
                                    prepareUnboundChildForTest = prepareUnboundGlassChild,
                                    directionalMotion = nativeDirectional,
                                    directEpoch = compositionEpoch,
                                    onNativeReadyNotificationForTest = if (io.legado.app.BuildConfig.DEBUG) {
                                        { ready: Boolean -> if (ready) noteOpeningNativeReady(ReaderMenuGlassSlot.TOP) }
                                    } else null) {
                                    topNativeReady = it
                                    if (it && menuDrawWithheld) invalidate()
                                }
                            }
                            val surfaceColor = if (prepareTop) Color.Transparent else style.surface
                            if(prime)SideEffect{retainedMenuOwner?.notePrimeRail(true)}
                            Column(Modifier.fillMaxWidth().background(surfaceColor).then(foregroundMotion)) {
                    // Toolbar（书名 + 换源/刷新/缓存 + 三点菜单）
                    ReadMenuTitleBar(
                        state = ReadMenuTitleBarState(
                            bookName = currentBookName,
                            isLocalBook = ReadBook.isLocalBook,
                            isEpub = directReader,
                            supportsReplaceRules = replaceRulesSupported
                        ),
                        actions = ReadMenuTitleBarActions(
                            onBackClick = { callBack.returnToBookshelf() },
                            onBookClick = { callBack.openBookInfoActivity() },
                            onChangeSourceClick = { callBack.changeSource() },
                            onChangeSourceLongClick = { callBack.changeSourceSingle() },
                            onRefreshClick = { callBack.refreshContent() },
                            onRefreshLongClick = { callBack.showRefreshOptions() },
                            onCacheClick = { callBack.showCacheDialog() },
                            onAddBookmarkClick = { callBack.addBookmark() },
                            onEditContentClick = { callBack.editContent() },
                            onPageAnimClick = { callBack.showPageAnim() },
                            onMenuEditClick = { callBack.editMenu() },
                            onGetProgressClick = { callBack.showGetProgress() },
                            onCoverProgressClick = { callBack.showCoverProgress() },
                            onReverseContentClick = { callBack.reverseContent() },
                            onSimulatedReadingClick = { (activity as? BaseReadBookActivity)?.showSimulatedReading() },
                            onChangeReplaceRuleClick = { callBack.changeReplaceRuleState() },
                            onSameTitleRemovedClick = { callBack.showSameTitleRemoved() },
                            onReSegmentClick = { callBack.showReSegment() },
                            onImageStyleClick = { callBack.showImageStyle() },
                            onUpdateTocClick = { callBack.updateToc() },
                            onParagraphRuleClick = { callBack.showParagraphRuleManage() },
                            onHighlightRuleClick = { callBack.showHighlightRuleManage() },
                            onEffectiveReplacesClick = { callBack.showEffectiveReplaces() },
                            onLogClick = { callBack.showLog() },
                            onHelpClick = { callBack.showHelp() }
                        ),
                        style = topStyle,
                        modifier = Modifier.fillMaxWidth(),
                        surfaceColor = surfaceColor
                    )
                    if (AppConfig.showReadTitleBarAddition) {
                        // 操作栏（章节信息 + 操作按钮）
                        ReadMenuActionBar(
                            state = ReadMenuActionBarState(
                                chapterName = currentChapterName,
                                isLocalBook = ReadBook.isLocalBook,
                                sourceName = ReadBook.bookSource?.bookSourceName,
                                showCustomButton = ReadBook.bookSource?.customButton == true,
                                showCloudIcon = showCloudIcon,
                                cloudState = cloudState,
                                hasLogin = !ReadBook.bookSource?.loginUrl.isNullOrEmpty(),
                                hasVipChapter = !ReadBook.bookSource?.loginUrl.isNullOrEmpty()
                                        && ReadBook.curTextChapter?.isVip == true
                                        && ReadBook.curTextChapter?.isPay != true
                            ),
                            actions = ReadMenuActionBarActions(
                                onChapterClick = { handleChapterClick() },
                                onChapterLongClick = { handleChapterLongClick() },
                                onLoginClick = { callBack.showLogin() },
                                onPayClick = { callBack.payAction() },
                                onEditSourceClick = { callBack.openSourceEditActivity() },
                                onDisableSourceClick = { callBack.disableSource() },
                                onCustomButtonClick = { handleCustomButtonClick() },
                                onCustomButtonLongClick = { handleCustomButtonLongClick() },
                                onCloudClick = { callBack.showLibraryCloudChapters(refresh = false) },
                                onCloudLongClick = {
                                    if (io.legado.app.BuildConfig.DEBUG) {
                                        callBack.showLibraryCloudDebug()
                                    } else {
                                        callBack.showLibraryCloudChapters(refresh = true)
                                    }
                                    true
                                }
                            ),
                            style = topStyle,
                            modifier = Modifier.fillMaxWidth(),
                            surfaceColor = surfaceColor,
                            knownCardWidthPx = viewport?.topCardWidthPx,
                            onWidthMismatch = ::rejectViewport
                        )
                    }
                }
                        } // measured rounded card
                    } // safe horizontal viewport
                } // system inset + card
            }

            // 底部菜单
            AnimatedVisibility(
                visibleState = if(prime)remember{MutableTransitionState(true)} else bottomMenuVisibility,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = if (staged) EnterTransition.None else slideInVertically(animationSpec = spatial) { it } + fadeIn(effects),
                exit = if(prime || directional != null) ExitTransition.None else slideOutVertically(animationSpec = spatial) { it } + fadeOut(effects)
            ) {
                val layer: (@Composable BoxScope.() -> Unit)? =
                    if (mountBottomHost && bottomAppearance != null) {
                        {
                            val radius = style.panelRadius.coerceIn(24.dp, 32.dp)
                            if (io.legado.app.BuildConfig.DEBUG && !directComposition)
                                noteOpeningExtraDetail(compositionEpoch,12)
                            ReaderMenuGlassLayer(controller, ReaderMenuGlassSlot.BOTTOM, bottomStrength,
                                style.surface, bottomAppearance.tint, radius,bottomTintPrepared,
                                prepareUnboundChildForTest = prepareUnboundGlassChild,
                                directionalMotion = nativeDirectional,
                                directEpoch = compositionEpoch,
                                onNativeReadyNotificationForTest = if (io.legado.app.BuildConfig.DEBUG) {
                                    { ready: Boolean -> if (ready) noteOpeningNativeReady(ReaderMenuGlassSlot.BOTTOM) }
                                } else null) {
                                bottomNativeReady = it
                                if (it && menuDrawWithheld) invalidate()
                            }
                        }
                    } else null
                ReadMenuBottomPanel(style = bottomStyle, backdrop = layer, foregroundModifier = foregroundMotion,
                    reserveSystemBars = staged, platformStableBottomPx = stableBars?.bottom, directional = directional,
                    prime=prime, compositionEpoch=compositionEpoch,
                    viewportPolicy=viewport,onViewportMismatch=::rejectViewport,onSize = size@{
                    if(prime){retainedMenuOwner?.notePrimeSize(false,it.width,it.height);return@size}
                    if(viewport!=null&&it.width>0&&it.width!=viewport.bottomCardWidthPx)rejectViewport()
                    retainedMenuOwner?.noteOpenSize(false,it.width,it.height)
                    if (io.legado.app.BuildConfig.DEBUG) noteOpeningMeasure(ReaderMenuGlassSlot.BOTTOM,it)
                    if (measuredBottom != it) measuredBottom = it
                })
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ReadMenuBottomPanel(
        style: AppDialogStyle,
        backdrop: (@Composable BoxScope.() -> Unit)? = null,
        foregroundModifier: Modifier = Modifier,
        reserveSystemBars: Boolean,
        platformStableBottomPx: Int?,
        directional: ReaderMenuDirectionalMotion? = null,
        prime:Boolean=false,
        compositionEpoch: Long,
        viewportPolicy:ReaderMenuViewportPolicy?,
        onViewportMismatch:()->Unit,
        onSize: (IntSize) -> Unit
    ) {
        if (io.legado.app.BuildConfig.DEBUG && !prime) noteOpeningExtraDetail(compositionEpoch,9)
        val templateOnly = directReader && ReadBook.usesPageTemplate()
        val layout = remember(directReader,buttonLayout,replaceRulesSupported,templateOnly) {
            if (directReader) ReadMenuButtonConfig.forDirectReader(
                buttonLayout,
                allowReplaceRules = replaceRulesSupported,
                templateOnly = templateOnly
            ) else buttonLayout
        }
        val hasButtons = layout.firstRow.isNotEmpty() || layout.secondRow.isNotEmpty()
        val showBrightness = showBrightnessView && hasButtons
        val composeNavigationBarBottom = (if (reserveSystemBars) WindowInsets.navigationBarsIgnoringVisibility else WindowInsets.navigationBars)
            .asPaddingValues()
            .calculateBottomPadding()
        val platformNavigationBarBottom = platformStableBottomPx?.let { with(LocalDensity.current) { it.toDp() } }
        val navigationBarBottom = platformNavigationBarBottom ?: composeNavigationBarBottom

        // Constraints affect only the maximum measured height, not the content tree.
        // Use Box to avoid a separate cold bottom-panel subcomposition in layout.
        Box(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp + navigationBarBottom),
            contentAlignment = Alignment.BottomCenter) {
        ReaderFloatingMenuSurface(
            style = style,
            modifier = Modifier.layout { measurable, constraints ->
                // Same post-insets maximum and dp rounding as BoxWithConstraints
                // maxHeight * 0.66f + heightIn; still respect incoming minima.
                val constrained = if (constraints.hasBoundedHeight) {
                    val cap = (constraints.maxHeight.toDp() * 0.66f).roundToPx()
                        .coerceIn(constraints.minHeight, constraints.maxHeight)
                    constraints.copy(maxHeight = cap)
                } else constraints
                val placeable = measurable.measure(constrained)
                layout(placeable.width, placeable.height) {
                    placeable.placeRelative(0, 0)
                }
            }.onSizeChanged(onSize).directionalRailDraw(directional,ReaderMenuDirectionalMotion.Slot.BOTTOM),
            backdrop = backdrop,
            foregroundModifier = foregroundModifier,
            onBounds = bounds@{ coordinates ->
                if(prime)return@bounds
                bottomMenuCoordinatesForOpening = coordinates
                val pos = coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                val size = coordinates.size
                val newBounds = RectF(pos.x, pos.y, pos.x + size.width, pos.y + size.height)
                if (bottomMenuBounds != newBounds) {
                    bottomMenuBounds = newBounds
                    post { if (isAttachedToWindow) callBack.onReadMenuBoundsChanged() }
                }
            }
        ) {
            ReaderMenuScrollableBody(PaddingValues(horizontal=12.dp,vertical=10.dp),6.dp) {
                if (io.legado.app.BuildConfig.DEBUG && !prime) noteOpeningExtraDetail(compositionEpoch,10)
                if(prime)SideEffect{retainedMenuOwner?.notePrimeRail(false)}
                // SeekBar 区域
                ReadMenuSeekBarRow(
                    seekProgress = seekProgress,
                    seekMax = seekMax,
                    isPageProgress = AppConfig.progressBarBehavior == "page",
                    canGoPrev = canGoPrev,
                    canGoNext = canGoNext,
                    style = style,
                    inactivePrime=prime,
                    onPrevClick = {
                        if (callBack.isEpubCoreBook()) {
                            callBack.openPreviousEpubCoreChapter()
                        } else {
                            ReadBook.moveToPrevChapter(upContent = true, toLast = false)
                        }
                    },
                    onNextClick = {
                        if (callBack.isEpubCoreBook()) {
                            callBack.openNextEpubCoreChapter()
                        } else {
                            ReadBook.moveToNextChapter(true)
                        }
                    },
                    onSeekStart = {
                        // 拖拽开始时禁用遮罩点击
                    },
                    onSeekStop = { progress ->
                        when (AppConfig.progressBarBehavior) {
                            "page" -> {
                                if (!callBack.skipToEpubCorePage(progress)) {
                                    ReadBook.skipToPage(progress)
                                }
                            }
                            "chapter" -> {
                                if (confirmSkipToChapter) {
                                    callBack.skipToChapter(progress)
                                } else {
                                    context.alert("章节跳转确认", "确定要跳转章节吗？") {
                                        yesButton {
                                            confirmSkipToChapter = true
                                            callBack.skipToChapter(progress)
                                        }
                                        noButton { upSeekBar() }
                                        onCancelled { upSeekBar() }
                                    }
                                }
                            }
                        }
                    }
                )

                // 亮度区
                if (showBrightness) {
                    ReadMenuDivider(style)
                    ReadMenuBrightnessRow(
                        brightness = AppConfig.readBrightness,
                        isAuto = brightnessAuto,
                        showBrightnessView = true,
                        style = style,
                        inactivePrime=prime,
                        onAutoClick = {
                            context.putPrefBoolean("brightnessAuto", !brightnessAuto)
                            upBrightnessState()
                        },
                        onBrightnessChange = { setScreenBrightness(it.toFloat()) },
                        onBrightnessStop = { AppConfig.readBrightness = it }
                    )
                }

                // 按钮区
                if (hasButtons) {
                    ReadMenuDivider(style)
                    ReadMenuButtonGrid(
                        firstRow = layout.firstRow,
                        secondRow = layout.secondRow,
                        customButtonMetadata = customButtonMetadata,
                        iconGeneration = buttonIconGeneration,
                        receiptOwner = buttonIconReceipts,
                        autoPageActive = autoPageActive,
                        isNightTheme = AppConfig.isNightTheme,
                        style = style,
                        inactivePrime=prime,
                        knownViewportWidthPx=viewportPolicy?.buttonGridWidthPx,
                        onWidthMismatch=onViewportMismatch,
                        onViewportObserved = if (io.legado.app.BuildConfig.DEBUG && !prime) {
                            { noteOpeningExtraDetail(compositionEpoch,11); Unit }
                        } else null,
                        onClick = { ref -> handleMenuButtonClick(ref) },
                        onLongClick = { ref -> handleMenuButtonLongClick(ref) }
                    )
                }
            }
        }
        } // The capped surface still scrolls on compact-height screens.
    }

    private fun menuBaseColor(): Int = if (immersiveMenu && !ReadBook.usesPageTemplate()) {
            runCatching {
                ReadBookConfig.durConfig.curBgStr().toColorInt()
            }.getOrDefault(context.bottomBackground)
        } else {
            context.bottomBackground
        }

    /** Exact same source as the Compose-rendered title/status and bottom chrome. */
    fun menuChromeBackgroundColor(): Int = ReaderSheetStyle.resolve(context, menuBaseColor()).surface

    @Composable
    private fun rememberReadMenuStyle(baseColor: Int): AppDialogStyle {
        val style = rememberReaderMenuDialogStyle(baseColor)
        return remember(style) { style.copy(onAccent = Color(ReaderSheetStyle.readableColor(
            style.onAccent.toArgb(), intArrayOf(style.accent.toArgb()),
        ))) }
    }
    // endregion

    // region Button handling
    private fun updateButtonLayout() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { if (isAttachedToWindow) updateButtonLayout() }
            return
        }
        invalidateRetainedMenuForRoute()
        val ownerScope = buttonMetadataScope ?: return
        val ticket = buttonMetadataOwner.begin() ?: return
        buttonMetadataJob?.cancel()
        // Existing event/reset invalidation remains immediate, including
        // same-path legacy icon replacement. No draw/decoder runs in this load.
        buttonIconGeneration++
        buttonIconReceipts.reset(buttonIconGeneration)
        val appContext = context.applicationContext
        buttonMetadataJob = ownerScope.launch {
            val next = try {
                readReaderMenuButtonSnapshot(
                    readLayout = { ReadMenuButtonConfig.load(appContext) },
                    readCustomButtons = { appDb.readMenuCustomButtonDao.all() },
                    onMetadataFailure = { error ->
                        android.util.Log.w("LegadoReaderMenuIcons",
                            "Custom button metadata unavailable (${error.javaClass.simpleName})")
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Do not replace a known layout with an invented default when
                // the preference snapshot itself could not be read.
                android.util.Log.w("LegadoReaderMenuIcons",
                    "Reader button layout unavailable (${error.javaClass.simpleName})")
                return@launch
            }
            if (!isAttachedToWindow || buttonMetadataScope !== ownerScope ||
                !buttonMetadataOwner.accepts(ticket)
            ) return@launch
            // One atomic Compose model assignment; consumers see matching
            // layout/title/icon metadata. Warm opens reuse it without DAO IO.
            publishedButtonTicket = ticket
            buttonSnapshot = next
        }
    }

    private fun isPublishedMenuButton(ref: ReadMenuButtonConfig.ButtonRef): Boolean =
        buttonMetadataOwner.allows(buttonSnapshot, publishedButtonTicket, ref)

    private fun handleMenuButtonClick(ref: ReadMenuButtonConfig.ButtonRef) {
        if (!isPublishedMenuButton(ref)) return
        if (callBack.isEpubCoreBook() &&
            !ReadMenuButtonConfig.supportsDirectReader(
                ref,
                allowReplaceRules = callBack.supportsReplaceRules(),
                templateOnly = ReadBook.usesPageTemplate()
            )
        ) return
        when (ref.type) {
            ReadMenuButtonConfig.TYPE_BUILTIN -> handleBuiltinButtonClick(ref.id)
            ReadMenuButtonConfig.TYPE_CUSTOM -> ref.id.toLongOrNull()?.let {
                callBack.runCustomReadMenuButton(it)
            }
        }
    }

    private fun handleBuiltinButtonClick(id: String) {
        when (id) {
            ReadMenuButtonConfig.Builtin.SEARCH -> runMenuOut {
                callBack.openSearchActivity(null)
            }
            ReadMenuButtonConfig.Builtin.AUTO_PAGE -> runMenuOut {
                callBack.autoPage()
            }
            ReadMenuButtonConfig.Builtin.REPLACE_RULE -> callBack.openReplaceRule()
            ReadMenuButtonConfig.Builtin.NIGHT_THEME -> {
                AppConfig.isNightTheme = !AppConfig.isNightTheme
                callBack.onNightThemeChanged()
            }
            ReadMenuButtonConfig.Builtin.CATALOG -> runMenuOut {
                callBack.openChapterList()
            }
            ReadMenuButtonConfig.Builtin.READ_ALOUD -> runMenuOut {
                callBack.showReadAloudDialog()
            }
            ReadMenuButtonConfig.Builtin.READ_STYLE -> runMenuOut {
                callBack.showReadStyle()
            }
            ReadMenuButtonConfig.Builtin.SETTING -> runMenuOut {
                callBack.showMoreSetting()
            }
            ReadMenuButtonConfig.Builtin.READ_ASSISTANT -> runMenuOut {
                callBack.openReadAssistant()
            }
            ReadMenuButtonConfig.Builtin.AI_SUMMARY -> runMenuOut {
                callBack.openReadAiSummary()
            }
            ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES -> runMenuOut {
                callBack.showParagraphRuleQuickDialog()
            }
            ReadMenuButtonConfig.Builtin.BUBBLE -> runMenuOut {
                callBack.showBubbleQuickSwitch()
            }
            ReadMenuButtonConfig.Builtin.CHARACTERS -> runMenuOut {
                callBack.openBookCharacters()
            }
        }
    }

    private fun handleMenuButtonLongClick(ref: ReadMenuButtonConfig.ButtonRef): Boolean {
        if (!isPublishedMenuButton(ref)) return false
        return when {
            ref.type == ReadMenuButtonConfig.TYPE_BUILTIN &&
                    ref.id == ReadMenuButtonConfig.Builtin.READ_ALOUD -> {
                runMenuOut { callBack.openReadAloudFullPlayer() }
                true
            }
            ref.type == ReadMenuButtonConfig.TYPE_CUSTOM -> {
                ref.id.toLongOrNull()?.let { id ->
                    runMenuOut { callBack.loginCustomReadMenuButton(id) }
                }
                true
            }
            else -> false
        }
    }
    // endregion

    // region Source popup (handled by ReadMenuTopBar DropdownMenu)
    // endregion

    // region Chapter click
    private fun handleChapterClick() {
        if (ReadBook.isLocalBook) return
        val url = currentChapterUrl?.trim().orEmpty().takeIf { it.isNotBlank() } ?: return
        Coroutine.async {
            context.startActivity<WebViewActivity> {
                val bookSource = ReadBook.bookSource
                putExtra("title", currentChapterName)
                putExtra("url", url)
                putExtra("sourceOrigin", bookSource?.bookSourceUrl)
                putExtra("sourceName", bookSource?.bookSourceName)
                putExtra("sourceType", bookSource?.getSourceType())
            }
        }
    }

    private fun handleChapterLongClick() {
        if (ReadBook.isLocalBook) return
        val url = currentChapterUrl?.trim().orEmpty().takeIf { it.isNotBlank() } ?: return
        context.alert(R.string.open_fun) {
            setMessage(R.string.use_browser_open)
            okButton { context.openUrl(url) }
            noButton()
        }
    }
    // endregion

    // region Custom button
    private fun handleCustomButtonClick() {
        val book = ReadBook.book ?: return
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
        activity?.let { act ->
            SourceCallBack.callBackBtn(
                act, SourceCallBack.CLICK_CUSTOM_BUTTON,
                ReadBook.bookSource, book, chapter, BookType.text
            )
        }
    }

    private fun handleCustomButtonLongClick() {
        val book = ReadBook.book ?: return
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
        activity?.let { act ->
            SourceCallBack.callBackBtn(
                act, SourceCallBack.LONG_CLICK_CUSTOM_BUTTON,
                ReadBook.bookSource, book, chapter, BookType.text
            )
        }
    }
    // endregion

    // region Utility
    private fun updateColorConfig() {
        invalidateRetainedMenuForRoute()
        colorTick++
        // Reader reset and theme refresh happen independently of opening; warm
        // only the pure exact six-color palette, never a mounted Compose tree.
        // Preserve the existing update behavior if called from an async event.
        // Only query Android theme/context on the UI thread.
        if (Looper.myLooper() == Looper.getMainLooper())
            ReaderSheetStyle.resolve(context, menuBaseColor())
    }

    private fun getCurrentBrightness(ctx: Context): Int {
        return try {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Settings.SettingNotFoundException) {
            -1
        }
    }

    private fun resolveChapterUrl(chapter: io.legado.app.data.entities.BookChapter): String? {
        val candidates = listOf(
            chapter.url,
            runCatching { chapter.getAbsoluteURL() }.getOrNull(),
            chapter.baseUrl,
            ReadBook.book?.bookUrl
        )
        return candidates.asSequence()
            .mapNotNull { it?.trim() }
            .firstOrNull { it.isNotBlank() }
    }
    // endregion

    interface CallBack {
        /** Only the actual native reader route may issue this presentation proof.
         * Null is fail-closed; no inferred file suffix or generic source capability. */
        fun directionalPreviewRoute(source: ViewGroup): (() -> Boolean)? = null
        fun autoPage()
        fun openReplaceRule()
        fun openChapterList()
        fun openSearchActivity(searchWord: String?)
        fun openSourceEditActivity()
        fun openBookInfoActivity()
        fun returnToBookshelf()
        fun showReadStyle()
        fun showMoreSetting()
        fun openReadAiSummary()
        fun showReadAloudDialog()
        fun openReadAloudFullPlayer() = showReadAloudDialog()
        fun upSystemUiVisibility()
        fun onClickReadAloud()
        fun showHelp()
        fun showLogin()
        fun payAction()
        fun disableSource()
        fun skipToChapter(index: Int)
        fun onMenuShow()
        fun onMenuHide()
        /** Real measured bounds changed after Compose layout. */
        fun onReadMenuBoundsChanged() = Unit
        /** Called after the menu exit animation has made the host view invisible. */
        fun onMenuHidden() = Unit
        fun epubCorePageCount(): Int = 0
        fun epubCorePageIndex(): Int = 0
        fun skipToEpubCorePage(index: Int): Boolean = false
        fun isEpubCoreBook(): Boolean = false
        fun supportsReplaceRules(): Boolean = !isEpubCoreBook()
        fun epubCoreChapterTitle(): String? = null
        fun epubCoreChapterUrl(): String? = null
        fun openPreviousEpubCoreChapter() = Unit
        fun openNextEpubCoreChapter() = Unit
        fun onNightThemeChanged() = Unit
        fun isLibraryCloudEnabled(): Boolean = false
        fun libraryCloudState(): LibraryCloudState = LibraryCloudState.DISABLED
        fun showLibraryCloudChapters(refresh: Boolean) = Unit
        fun showLibraryCloudDebug() = Unit
        fun openReadAssistant() = Unit
        fun showParagraphRuleQuickDialog() = Unit
        fun showBubbleQuickSwitch() = Unit
        fun openBookCharacters() = Unit
        fun runCustomReadMenuButton(id: Long) = Unit
        fun editCustomReadMenuButton(id: Long) = Unit
        fun loginCustomReadMenuButton(id: Long) = Unit
        fun refreshContent()
        fun changeSource()
        fun changeSourceSingle()
        fun showRefreshOptions()
        fun showCacheDialog()
        fun addBookmark()
        fun editContent()
        fun showPageAnim()
        fun editMenu()
        fun updateToc()
        fun reverseContent()
        fun changeReplaceRuleState()
        fun showReSegment()
        fun showSameTitleRemoved()
        fun showImageStyle()
        fun showHighlightRuleManage()
        fun showParagraphRuleManage()
        fun showEffectiveReplaces()
        fun showLog()
        fun showGetProgress()
        fun showCoverProgress()
    }
}
