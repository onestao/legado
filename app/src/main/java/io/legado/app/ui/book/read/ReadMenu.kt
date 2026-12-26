package io.legado.app.ui.book.read

import android.content.Context
import android.database.ContentObserver
import android.graphics.RectF
import android.net.Uri
import android.provider.Settings
import android.util.AttributeSet
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.toColorInt
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.library.LibraryCloudState
import io.legado.app.help.book.isEpub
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
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.lib.theme.titleTypeface
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.book.read.config.rememberReaderMenuDialogStyle
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.legado.app.model.ReadBook
import io.legado.app.model.SourceCallBack
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.widget.ModernActionPopup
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
        menuEpoch.advance()
        closeEpoch = null
        onMenuOutEnd = null
        menuAnimationEnabled = readerMotionEnabled(context, anim)
        callBack.onMenuShow()
        this.visibility = VISIBLE
        menuComposition.mount()
        callBack.upSystemUiVisibility()
        topMenuVisibility.targetState = true
        bottomMenuVisibility.targetState = true
        if (!LocalConfig.readMenuHelpVersionIsLast) callBack.showHelp()
    }

    fun runMenuOut(anim: Boolean = !AppConfig.isEInkMode, onMenuOutEnd: (() -> Unit)? = null) {
        if (closeEpoch != null) {
            if (this.onMenuOutEnd == null) this.onMenuOutEnd = onMenuOutEnd
            return
        }
        val token = menuEpoch.advance()
        closeEpoch = token
        this.onMenuOutEnd = onMenuOutEnd
        menuAnimationEnabled = readerMotionEnabled(context, anim)
        callBack.onMenuHide()
        topMenuVisibility.targetState = false
        bottomMenuVisibility.targetState = false
        if (!menuAnimationEnabled || visibility != VISIBLE ||
            (topMenuVisibility.isIdle && bottomMenuVisibility.isIdle &&
                !topMenuVisibility.currentState && !bottomMenuVisibility.currentState)) post { finishMenuOut(token) }
    }

    private fun finishMenuOut(token: Long) {
        if (closeEpoch != token || !menuEpoch.consume(token)) return
        val completion = onMenuOutEnd
        visibility = INVISIBLE
        menuComposition.unmount()
        topMenuVisibility = MutableTransitionState(false)
        bottomMenuVisibility = MutableTransitionState(false)
        bottomMenuBounds = null
        callBack.onReadMenuBoundsChanged()
        callBack.onMenuHidden()
        canShowMenu = false
        closeEpoch = null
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
    private val menuComposition = ReaderMenuComposition(this) { LegadoComposeTheme { ReadMenuContent() } }
    private var confirmSkipToChapter: Boolean = false
    private val menuEpoch = ReaderPresentationEpoch()
    private var closeEpoch by mutableStateOf<Long?>(null)
    private var menuAnimationEnabled by mutableStateOf(!AppConfig.isEInkMode)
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
    private var buttonLayout by mutableStateOf(ReadMenuButtonConfig.defaultLayout())
    private var directReader by mutableStateOf(false)
    private var replaceRulesSupported by mutableStateOf(false)
    private var customButtonMetadata by mutableStateOf(emptyMap<Long, ReadMenuCustomButton>())
    private var bottomMenuBounds by mutableStateOf<RectF?>(null)
    private var colorTick by mutableIntStateOf(0)
    private var readerMenuGlassSourceState by mutableStateOf<ViewGroup?>(null)
    internal var appliedGlassPlanForTest: Pair<UiGlassBlurStrength, ReaderMenuGlassPlan>? = null
        private set
    // endregion

    init {
        // 设置 FrameLayout 背景透明，避免退出时闪白屏
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        upBrightnessState()
        updateButtonLayout()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        menuEpoch.advance()
        closeEpoch = null
        onMenuOutEnd = null
        topMenuVisibility.targetState = false
        bottomMenuVisibility.targetState = false
        visibility = INVISIBLE
        menuComposition.unmount()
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
    @Composable
    private fun ReadMenuContent() {
        colorTick
        val themeSignature = rememberThemeUiPalette().signature
        val originalStyle = rememberReadMenuStyle()
        val topSetting = rememberUiGlassSurface(UiGlassSurface.READER_TOP)
        val bottomSetting = rememberUiGlassSurface(UiGlassSurface.READER_BOTTOM)
        val style = originalStyle.copy(surface = originalStyle.surface.copy(alpha = 1f))
        val settings = rememberUiDesignSettings()
        val controller = remember { ReaderMenuGlassController() }
        var measuredTop by remember { mutableStateOf(IntSize.Zero) }
        var measuredBottom by remember { mutableStateOf(IntSize.Zero) }
        val topSettled = topMenuVisibility.isIdle && topMenuVisibility.currentState && topMenuVisibility.targetState
        val bottomSettled = bottomMenuVisibility.isIdle && bottomMenuVisibility.currentState && bottomMenuVisibility.targetState
        val sampleSource = readerMenuGlassSourceState
        val unavailable = when {
            AppConfig.isEInkMode || !settings.glass -> ReaderMenuGlassReason.DISABLED
            sampleSource == null -> ReaderMenuGlassReason.NO_SOURCE
            !topSettled || !bottomSettled -> ReaderMenuGlassReason.TRANSITION
            !UiDesignPreferences.isGlassHardwareAllowed(context) -> ReaderMenuGlassReason.UNSUPPORTED
            else -> null
        }
        val topAppearance = if (unavailable == null && topSetting.strength != UiGlassBlurStrength.OFF)
            remember(style,topSetting) { readerAdaptiveAppearance(style,topSetting.opacityPercent) } else null
        val bottomAppearance = if (unavailable == null && bottomSetting.strength != UiGlassBlurStrength.OFF)
            remember(style,bottomSetting) { readerAdaptiveAppearance(style,bottomSetting.opacityPercent) } else null
        val topStrength = if(topAppearance != null) topSetting.strength else UiGlassBlurStrength.OFF
        val bottomStrength = if(bottomAppearance != null) bottomSetting.strength else UiGlassBlurStrength.OFF
        val strength = if(topStrength.capturePixels >= bottomStrength.capturePixels) topStrength else bottomStrength
        val allocation = ReaderMenuGlassPlan.allocateAdaptive(measuredTop,measuredBottom,
            topStrength,bottomStrength,unavailable)
        val topGlass = allocation.topPixels > 0
        val bottomGlass = allocation.bottomPixels > 0
        val topStyle = if (topGlass) topAppearance?.style ?: style else style
        val bottomStyle = if (bottomGlass) bottomAppearance?.style ?: style else style
        LaunchedEffect(allocation,topSetting,bottomSetting,topAppearance,bottomAppearance) {
            if (io.legado.app.BuildConfig.DEBUG) android.util.Log.d("LegadoReaderMenuGlass",
                "menu admission=${allocation.reason} requested=${allocation.topRequested}+${allocation.bottomRequested} " +
                    "allocated=${allocation.totalPixels} capsuleReserve=600000 budget=${strength.capturePixels} " +
                    "topRequestedOpacity=${topSetting.opacityPercent} topEffectiveAlpha=${topAppearance?.tint?.alpha} " +
                    "bottomRequestedOpacity=${bottomSetting.opacityPercent} bottomEffectiveAlpha=${bottomAppearance?.tint?.alpha}")
        }
        SideEffect {
            controller.configure(sampleSource, topStrength, allocation, bottomStrength)
            if (io.legado.app.BuildConfig.DEBUG) appliedGlassPlanForTest = strength to allocation
        }
        DisposableEffect(controller) { onDispose {
            controller.clear()
            if (io.legado.app.BuildConfig.DEBUG) appliedGlassPlanForTest = null
        } }
        val spatial = readerSpatialMotion(menuAnimationEnabled, fast = true)
        val effects = readerEffectsMotion(menuAnimationEnabled)
        LaunchedEffect(closeEpoch, topMenuVisibility.isIdle, bottomMenuVisibility.isIdle,
            topMenuVisibility.currentState, bottomMenuVisibility.currentState) {
            val token = closeEpoch ?: return@LaunchedEffect
            if (topMenuVisibility.isIdle && bottomMenuVisibility.isIdle &&
                !topMenuVisibility.currentState && !bottomMenuVisibility.currentState &&
                !topMenuVisibility.targetState && !bottomMenuVisibility.targetState) post { finishMenuOut(token) }
        }
        val bodyFontFamily = remember(context, themeSignature) {
            androidx.compose.ui.text.font.FontFamily(context.uiTypeface())
        }
        val titleFontFamily = remember(context, themeSignature) {
            androidx.compose.ui.text.font.FontFamily(context.titleTypeface())
        }

        CompositionLocalProvider(
            androidx.compose.material3.LocalTextStyle provides
                androidx.compose.material3.LocalTextStyle.current.copy(fontFamily = bodyFontFamily)
        ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ReaderMenuDismissLayer(topMenuVisibility.targetState || bottomMenuVisibility.targetState) { runMenuOut() }

            // 顶栏（带状态栏 padding）
            AnimatedVisibility(
                visibleState = topMenuVisibility,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = slideInVertically(animationSpec = spatial) { -it } + fadeIn(effects),
                exit = slideOutVertically(animationSpec = spatial) { -it } + fadeOut(effects)
            ) {
                val statusBarHeight = WindowInsets.statusBars
                    .asPaddingValues()
                    .calculateTopPadding()
                // Keep the actual system inset separate and solid for status-icon
                // contrast. Only the control card below is floating and sampled.
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.fillMaxWidth().height(statusBarHeight).background(style.surface))
                    BoxWithConstraints(Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                        val sideInset = when {
                            AppConfig.isEInkMode || maxWidth < 320.dp -> 0.dp
                            maxWidth < 350.dp -> 4.dp
                            else -> 12.dp
                        }
                        val topRadius = if (AppConfig.isEInkMode || maxWidth < 320.dp) 0.dp
                            else style.panelRadius.coerceIn(20.dp,28.dp)
                        Box(Modifier.fillMaxWidth()
                            .padding(horizontal = sideInset, vertical = if (topRadius > 0.dp) 4.dp else 0.dp)
                            .clip(RoundedCornerShape(topRadius))
                            .onSizeChanged { if (measuredTop != it) measuredTop = it }) {
                            if (topGlass && topAppearance != null) {
                                ReaderMenuGlassLayer(controller, ReaderMenuGlassSlot.TOP, topStrength,
                                    style.surface, topAppearance.tint, topRadius)
                            }
                            val surfaceColor = if (topGlass) Color.Transparent else style.surface
                            Column(Modifier.fillMaxWidth().background(surfaceColor)) {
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
                            surfaceColor = surfaceColor
                        )
                    }
                }
                        } // measured rounded card
                    } // safe horizontal viewport
                } // system inset + card
            }

            // 底部菜单
            AnimatedVisibility(
                visibleState = bottomMenuVisibility,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(animationSpec = spatial) { it } + fadeIn(effects),
                exit = slideOutVertically(animationSpec = spatial) { it } + fadeOut(effects)
            ) {
                val layer: (@Composable BoxScope.() -> Unit)? =
                    if (bottomGlass && bottomAppearance != null) {
                        {
                            val radius = style.panelRadius.coerceIn(24.dp, 32.dp)
                            ReaderMenuGlassLayer(controller, ReaderMenuGlassSlot.BOTTOM, bottomStrength,
                                style.surface, bottomAppearance.tint, radius)
                        }
                    } else null
                ReadMenuBottomPanel(style = bottomStyle, backdrop = layer, onSize = {
                    if (measuredBottom != it) measuredBottom = it
                })
            }
        }
        } // CompositionLocalProvider
    }

    @Composable
    private fun ReadMenuBottomPanel(
        style: AppDialogStyle,
        backdrop: (@Composable BoxScope.() -> Unit)? = null,
        onSize: (IntSize) -> Unit
    ) {
        val layout = if (directReader) {
            ReadMenuButtonConfig.forDirectReader(
                buttonLayout,
                allowReplaceRules = replaceRulesSupported,
                templateOnly = ReadBook.usesPageTemplate()
            )
        } else {
            buttonLayout
        }
        val hasButtons = layout.firstRow.isNotEmpty() || layout.secondRow.isNotEmpty()
        val showBrightness = showBrightnessView && hasButtons
        val navigationBarBottom = WindowInsets.navigationBars
            .asPaddingValues()
            .calculateBottomPadding()

        BoxWithConstraints(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp + navigationBarBottom),
            contentAlignment = Alignment.BottomCenter) {
        ReaderFloatingMenuSurface(
            style = style,
            modifier = Modifier.heightIn(max = maxHeight * 0.66f).onSizeChanged(onSize),
            backdrop = backdrop,
            onBounds = { coordinates ->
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
                // SeekBar 区域
                ReadMenuSeekBarRow(
                    seekProgress = seekProgress,
                    seekMax = seekMax,
                    isPageProgress = AppConfig.progressBarBehavior == "page",
                    canGoPrev = canGoPrev,
                    canGoNext = canGoNext,
                    style = style,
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
                        autoPageActive = autoPageActive,
                        isNightTheme = AppConfig.isNightTheme,
                        style = style,
                        onClick = { ref -> handleMenuButtonClick(ref) },
                        onLongClick = { ref -> handleMenuButtonLongClick(ref) }
                    )
                }
            }
        }
        } // BoxWithConstraints: compact-height screens can scroll all actions.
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
    private fun rememberReadMenuStyle(): AppDialogStyle {
        val style = rememberReaderMenuDialogStyle(menuBaseColor())
        return style.copy(onAccent = Color(ReaderSheetStyle.readableColor(
            style.onAccent.toArgb(), intArrayOf(style.accent.toArgb()),
        )))
    }
    // endregion

    // region Button handling
    private fun updateButtonLayout() {
        val layout = ReadMenuButtonConfig.load(context)
        customButtonMetadata = if ((layout.firstRow + layout.secondRow).any { it.type == ReadMenuButtonConfig.TYPE_CUSTOM }) {
            appDb.readMenuCustomButtonDao.all().associateBy { it.id }
        } else {
            emptyMap()
        }
        buttonLayout = layout
    }

    private fun handleMenuButtonClick(ref: ReadMenuButtonConfig.ButtonRef) {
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
        colorTick++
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
