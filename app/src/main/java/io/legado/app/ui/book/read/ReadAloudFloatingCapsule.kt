package io.legado.app.ui.book.read

import android.graphics.Color as AndroidColor
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.BookCoverImage
import io.legado.app.ui.widget.image.CoverImageView
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import java.util.Locale
import kotlin.math.roundToInt

enum class ReadAloudCapsuleStyle(
    val prefValue: String,
    val label: String,
    val description: String,
    val widthDp: Int
) {
    A_MINIMAL_3(
        prefValue = "a_minimal_3",
        label = "极简按钮",
        description = "封面 · 播/停 · 停止，精巧不遮正文",
        widthDp = 140
    ),
    B1_COMPACT_4(
        prefValue = "b1_compact_4",
        label = "快捷操作",
        description = "封面 · 播/停 · 停止 · 快控气泡，单手直达语速与定时",
        widthDp = 182
    );

    companion object {
        fun fromPref(value: String?): ReadAloudCapsuleStyle {
            return entries.firstOrNull { it.prefValue == value } ?: B1_COMPACT_4
        }
    }
}

enum class ReadAloudCapsulePrimaryTone(
    val prefValue: String,
    val label: String,
    val description: String
) {
    SOFT(
        prefValue = "soft",
        label = "柔和同色",
        description = "M3E 容器色系高亮，温润不抢阅读视线"
    ),
    ACCENT(
        prefValue = "accent",
        label = "深色强调",
        description = "主题主色实底高亮，播控状态一目了然"
    );

    companion object {
        fun fromPref(value: String?): ReadAloudCapsulePrimaryTone {
            return entries.firstOrNull { it.prefValue == value } ?: SOFT
        }
    }
}

@Immutable
internal data class FloatBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun contains(x: Float, y: Float): Boolean {
        return right > left && bottom > top && x in left..right && y in top..bottom
    }

    companion object {
        fun fromRectF(rect: RectF?): FloatBounds? {
            if (rect == null || rect.isEmpty) return null
            return FloatBounds(rect.left, rect.top, rect.right, rect.bottom)
        }
    }
}

internal data class PopoverPlacement(
    val x: Float,
    val y: Float,
    val below: Boolean
)

internal enum class CollapsedTouchAction {
    PASS_THROUGH,
    CONSUME,
    DISMISS_POPOVER_AND_CONSUME
}

internal object ReadAloudCapsuleLogic {
    const val CAPSULE_HEIGHT_DP = 50
    const val CAPSULE_RADIUS_DP = 25
    const val CAPSULE_HORIZONTAL_PADDING_DP = 7
    const val CAPSULE_BUTTON_SIZE_DP = 36
    const val POPOVER_WIDTH_DP = 218
    const val POPOVER_ESTIMATED_HEIGHT_DP = 96
    const val POPOVER_RADIUS_DP = 20
    const val POPOVER_GAP_DP = 8
    const val SPEECH_RATE_MIN = 0
    const val SPEECH_RATE_MAX = 45
    const val DEFAULT_SIDE = 1
    const val DEFAULT_Y_PERCENT = 92
    val TIMER_CYCLE = intArrayOf(0, 15, 30, 60)

    fun nextTimerMinute(current: Int): Int = when (current) {
        0 -> 15
        15 -> 30
        30 -> 60
        60 -> 0
        else -> TIMER_CYCLE.firstOrNull { it > current } ?: 0
    }

    fun formatTimerLabel(minute: Int): String {
        return if (minute <= 0) "定时 关" else "定时 ${minute}m"
    }

    fun stepSpeechRate(current: Int, delta: Int): Int {
        return (current + delta).coerceIn(SPEECH_RATE_MIN, SPEECH_RATE_MAX)
    }

    fun formatSpeechRate(rate: Int): String {
        val multiplier = (rate.coerceIn(SPEECH_RATE_MIN, SPEECH_RATE_MAX) + 5) / 10f
        return String.format(Locale.US, "%.1fx", multiplier)
    }

    fun resolveAnchoredPosition(
        side: Int,
        yPercent: Int,
        screenWidth: Int,
        screenHeight: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        capsuleWidth: Int,
        capsuleHeight: Int,
        sideMargin: Int,
        bottomMargin: Int
    ): Pair<Int, Int> {
        val bounds = ReadAloudFloatingWindowLayout.bounds(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            insetLeft = insetLeft,
            insetTop = insetTop,
            insetRight = insetRight,
            insetBottom = insetBottom,
            windowWidth = capsuleWidth,
            windowHeight = capsuleHeight,
            sideMargin = sideMargin,
            bottomMargin = bottomMargin
        )
        return ReadAloudFloatingWindowLayout.xForSide(side, bounds) to
            ReadAloudFloatingWindowLayout.yForPercent(yPercent, bounds)
    }

    fun resolveAvoidedY(
        baseX: Float,
        baseY: Float,
        capsuleWidthPx: Float,
        capsuleHeightPx: Float,
        minY: Float,
        maxY: Float,
        avoidGapPx: Float,
        avoidBounds: FloatBounds?
    ): Float {
        val clampedY = baseY.coerceIn(minY, maxY)
        val bounds = avoidBounds ?: return clampedY
        val horizontallyOverlapped = baseX + capsuleWidthPx > bounds.left && baseX < bounds.right
        val verticallyOverlapped = clampedY + capsuleHeightPx + avoidGapPx > bounds.top &&
            clampedY < bounds.bottom
        return if (horizontallyOverlapped && verticallyOverlapped) {
            (bounds.top - capsuleHeightPx - avoidGapPx).coerceIn(minY, maxY)
        } else {
            clampedY
        }
    }

    fun shouldPlacePopoverBelow(
        capsuleTopY: Float,
        minSafeTopY: Float,
        popoverHeightPx: Float,
        gapPx: Float
    ): Boolean {
        return capsuleTopY - gapPx - popoverHeightPx < minSafeTopY
    }

    fun resolvePopoverPlacement(
        capsuleLeftX: Float,
        capsuleTopY: Float,
        capsuleWidthPx: Float,
        capsuleHeightPx: Float,
        popoverWidthPx: Float,
        popoverHeightPx: Float,
        gapPx: Float,
        minSafeLeftX: Float,
        maxSafeRightX: Float,
        minSafeTopY: Float,
        maxSafeBottomY: Float
    ): PopoverPlacement {
        val maxPopoverX = (maxSafeRightX - popoverWidthPx).coerceAtLeast(minSafeLeftX)
        val capsuleCenterX = capsuleLeftX + capsuleWidthPx / 2f
        val areaCenterX = (minSafeLeftX + maxSafeRightX) / 2f
        val preferredX = if (capsuleCenterX >= areaCenterX) {
            capsuleLeftX + capsuleWidthPx - popoverWidthPx
        } else {
            capsuleLeftX
        }
        val x = preferredX.coerceIn(minSafeLeftX, maxPopoverX)
        val below = shouldPlacePopoverBelow(capsuleTopY, minSafeTopY, popoverHeightPx, gapPx)
        val rawY = if (below) {
            capsuleTopY + capsuleHeightPx + gapPx
        } else {
            capsuleTopY - gapPx - popoverHeightPx
        }
        val maxPopoverY = (maxSafeBottomY - popoverHeightPx).coerceAtLeast(minSafeTopY)
        return PopoverPlacement(
            x = x,
            y = rawY.coerceIn(minSafeTopY, maxPopoverY),
            below = below
        )
    }

    fun isFullPanelPhase(phase: ReadAloudPlayerPanel.PanelPhase): Boolean {
        return phase == ReadAloudPlayerPanel.PanelPhase.Opening ||
            phase == ReadAloudPlayerPanel.PanelPhase.Expanded
    }

    fun isOverlayPhase(phase: ReadAloudPlayerPanel.PanelPhase): Boolean {
        return phase != ReadAloudPlayerPanel.PanelPhase.Hidden
    }

    fun resolveClosePhase(serviceRunning: Boolean): ReadAloudPlayerPanel.PanelPhase {
        return if (serviceRunning) {
            ReadAloudPlayerPanel.PanelPhase.Collapsed
        } else {
            ReadAloudPlayerPanel.PanelPhase.Hidden
        }
    }

    fun shouldSuppressSystemFloatingWindow(
        panelPhase: ReadAloudPlayerPanel.PanelPhase,
        readBookForeground: Boolean
    ): Boolean {
        return ReadAloudFloatingWindowLayout.shouldSuppress(
            panelVisible = isOverlayPhase(panelPhase),
            appForeground = readBookForeground
        )
    }

    fun resolveTouchAction(
        actionMasked: Int,
        x: Float,
        y: Float,
        capsuleBounds: FloatBounds?,
        quickPopoverVisible: Boolean,
        quickPopoverBounds: FloatBounds?
    ): CollapsedTouchAction {
        val insideCapsule = capsuleBounds?.contains(x, y) == true
        val insidePopover = quickPopoverVisible && quickPopoverBounds?.contains(x, y) == true
        if (!quickPopoverVisible) {
            return if (actionMasked == MotionEvent.ACTION_DOWN && !insideCapsule) {
                CollapsedTouchAction.PASS_THROUGH
            } else {
                CollapsedTouchAction.CONSUME
            }
        }
        return if (actionMasked == MotionEvent.ACTION_DOWN && !insideCapsule && !insidePopover) {
            CollapsedTouchAction.DISMISS_POPOVER_AND_CONSUME
        } else {
            CollapsedTouchAction.CONSUME
        }
    }
}

@Immutable
internal data class ReadAloudCapsulePalette(
    val isLight: Boolean,
    val eInk: Boolean,
    val surfaceBaseArgb: Int,
    val surfaceGlass: Color,
    val surfaceSolid: Color,
    val rimBorder: Color,
    val topHighlight: Color,
    val divider: Color,
    val primaryPlayingFill: Color,
    val primaryPlayingContent: Color,
    val primaryPausedFill: Color,
    val primaryPausedContent: Color,
    val secondaryFill: Color,
    val secondaryContent: Color,
    val activeQuickFill: Color,
    val activeQuickContent: Color,
    val textPrimary: Color,
    val textSecondary: Color
)

internal fun resolveReaderBackgroundColor(isEpubMode: Boolean = false): Int {
    if (isEpubMode && ReadBookConfig.durConfig.curBgType() != 0) {
        return ReadBookConfig.bgMeanColor.takeIf { AndroidColor.alpha(it) > 0 }
            ?: AndroidColor.rgb(244, 237, 224)
    }
    val config = ReadBookConfig.durConfig
    return runCatching {
        if (config.curBgType() == 0) {
            AndroidColor.parseColor(config.curBgStr())
        } else {
            ReadBookConfig.bgMeanColor.takeIf { AndroidColor.alpha(it) > 0 }
                ?: AndroidColor.rgb(244, 237, 224)
        }
    }.getOrDefault(
        if (AppConfig.isNightTheme) AndroidColor.rgb(20, 23, 29)
        else AndroidColor.rgb(244, 237, 224)
    )
}

internal fun resolveCapsulePalette(
    readerBgArgb: Int,
    primaryArgb: Int,
    accentArgb: Int,
    primaryTone: ReadAloudCapsulePrimaryTone,
    glassActive: Boolean,
    eInk: Boolean = AppConfig.isEInkMode
): ReadAloudCapsulePalette {
    if (eInk) {
        return ReadAloudCapsulePalette(
            isLight = true,
            eInk = true,
            surfaceBaseArgb = AndroidColor.WHITE,
            surfaceGlass = Color.White,
            surfaceSolid = Color.White,
            rimBorder = Color.Black,
            topHighlight = Color.Transparent,
            divider = Color.Black.copy(alpha = 0.45f),
            primaryPlayingFill = Color.Black,
            primaryPlayingContent = Color.White,
            primaryPausedFill = Color.White,
            primaryPausedContent = Color.Black,
            secondaryFill = Color.White,
            secondaryContent = Color.Black,
            activeQuickFill = Color.Black,
            activeQuickContent = Color.White,
            textPrimary = Color.Black,
            textSecondary = Color.Black.copy(alpha = 0.78f)
        )
    }

    val isLight = ColorUtils.isColorLight(readerBgArgb)
    val effectiveAccent = if (accentArgb != 0) accentArgb else primaryArgb
    val effectivePrimary = if (primaryArgb != 0) primaryArgb else effectiveAccent
    val foregroundArgb = if (isLight) AndroidColor.rgb(28, 27, 24) else AndroidColor.rgb(236, 239, 244)
    val liftTarget = if (isLight) AndroidColor.WHITE else AndroidColor.rgb(30, 35, 44)

    // M3E surfaceContainerHigh tinted gently from reader background and theme primary.
    val lifted = ColorUtils.blendColors(readerBgArgb, liftTarget, if (isLight) 0.46f else 0.56f)
    val surfaceBaseArgb = ColorUtils.blendColors(lifted, effectivePrimary, if (isLight) 0.055f else 0.11f)
    val glassAlpha = when {
        glassActive && isLight -> 0.78f
        glassActive && !isLight -> 0.76f
        isLight -> 0.88f
        else -> 0.86f
    }

    val primaryContainerArgb = ColorUtils.blendColors(
        surfaceBaseArgb,
        effectiveAccent,
        if (isLight) 0.22f else 0.34f
    )
    val onPrimaryContainerArgb = if (isLight) {
        ColorUtils.blendColors(effectiveAccent, AndroidColor.rgb(18, 18, 18), 0.38f)
    } else {
        ColorUtils.blendColors(effectiveAccent, AndroidColor.WHITE, 0.72f)
    }
    val onSolidAccentArgb = if (ColorUtils.isColorLight(effectiveAccent)) {
        AndroidColor.rgb(18, 18, 18)
    } else {
        AndroidColor.WHITE
    }
    val pausedSoftFill = Color(effectiveAccent).copy(alpha = if (isLight) 0.11f else 0.15f)
    val strokeBase = ColorUtils.blendColors(effectivePrimary, foregroundArgb, 0.30f)

    val (playingFill, playingContent, pausedFill, pausedContent) = when (primaryTone) {
        ReadAloudCapsulePrimaryTone.SOFT -> listOf(
            Color(primaryContainerArgb),
            Color(onPrimaryContainerArgb),
            pausedSoftFill,
            Color(onPrimaryContainerArgb)
        )
        ReadAloudCapsulePrimaryTone.ACCENT -> listOf(
            Color(effectiveAccent),
            Color(onSolidAccentArgb),
            Color(primaryContainerArgb),
            Color(onPrimaryContainerArgb)
        )
    }

    val secondaryBaseArgb = ColorUtils.blendColors(foregroundArgb, effectivePrimary, 0.25f)
    return ReadAloudCapsulePalette(
        isLight = isLight,
        eInk = false,
        surfaceBaseArgb = surfaceBaseArgb,
        surfaceGlass = Color(surfaceBaseArgb).copy(alpha = glassAlpha),
        surfaceSolid = Color(surfaceBaseArgb).copy(alpha = if (isLight) 0.94f else 0.92f),
        rimBorder = Color(strokeBase).copy(alpha = if (isLight) 0.18f else 0.22f),
        topHighlight = Color.White.copy(alpha = if (isLight) 0.56f else 0.13f),
        divider = Color(foregroundArgb).copy(alpha = 0.15f),
        primaryPlayingFill = playingFill,
        primaryPlayingContent = playingContent,
        primaryPausedFill = pausedFill,
        primaryPausedContent = pausedContent,
        secondaryFill = Color(secondaryBaseArgb).copy(alpha = if (isLight) 0.085f else 0.115f),
        secondaryContent = Color(foregroundArgb).copy(alpha = 0.84f),
        activeQuickFill = playingFill,
        activeQuickContent = playingContent,
        textPrimary = Color(foregroundArgb).copy(alpha = 0.92f),
        textSecondary = Color(foregroundArgb).copy(alpha = 0.68f)
    )
}

@Composable
internal fun rememberCapsulePalette(
    readerBgArgb: Int,
    primaryTone: ReadAloudCapsulePrimaryTone,
    glassActive: Boolean
): ReadAloudCapsulePalette {
    val context = LocalContext.current
    val sheetPalette = remember(readerBgArgb, AppConfig.isNightTheme, AppConfig.isEInkMode) {
        ReaderSheetStyle.resolve(context, readerBgArgb)
    }
    return remember(
        readerBgArgb,
        sheetPalette.primaryColor,
        sheetPalette.accentColor,
        primaryTone,
        glassActive,
        AppConfig.isEInkMode
    ) {
        resolveCapsulePalette(
            readerBgArgb = readerBgArgb,
            primaryArgb = sheetPalette.primaryColor,
            accentArgb = sheetPalette.accentColor,
            primaryTone = primaryTone,
            glassActive = glassActive,
            eInk = AppConfig.isEInkMode
        )
    }
}

private fun canUseLiquidGlass(
    eInk: Boolean,
    isEpubMode: Boolean,
    glassSampleSource: ViewGroup?,
    effectMode: String
): Boolean {
    return !eInk &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !isEpubMode &&
        glassSampleSource != null &&
        effectMode != "solid"
}

@Composable
private fun CapsuleGlassShell(
    palette: ReadAloudCapsulePalette,
    cornerRadius: Dp,
    glassSampleSource: ViewGroup?,
    isEpubMode: Boolean,
    positionKey: Int,
    modifier: Modifier = Modifier,
    shadowElevation: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val effectMode = AppConfig.bottomBarEffectMode
    val glassEnabled = canUseLiquidGlass(palette.eInk, isEpubMode, glassSampleSource, effectMode)
    val shape = RoundedCornerShape(cornerRadius)
    val frostedMode = effectMode == "frosted"
    val rawLevel = if (frostedMode) AppConfig.frostedGlassLevel else AppConfig.liquidGlassLevel
    val glassLevel = (rawLevel.coerceIn(0, 100) / 200f).coerceIn(0f, 0.5f)
    val effectiveShadow = if (palette.eInk) 0.dp else shadowElevation
    val shadowColor = if (palette.isLight) {
        Color.Black.copy(alpha = 0.20f)
    } else {
        Color.Black.copy(alpha = 0.45f)
    }

    Box(
        modifier = modifier
            .then(
                if (effectiveShadow > 0.dp) {
                    Modifier.shadow(
                        elevation = effectiveShadow,
                        shape = shape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
    ) {
        if (glassEnabled && glassSampleSource != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    StableLiquidGlassView(ctx).apply {
                        isClickable = false
                        isFocusable = false
                        setDraggableEnabled(false)
                        setElasticEnabled(false)
                        setTouchEffectEnabled(false)
                        bind(glassSampleSource)
                    }
                },
                update = { view ->
                    positionKey
                    view.bind(glassSampleSource)
                    val radiusPx = cornerRadius.value.dpToPx()
                    val blurRadius = if (frostedMode) {
                        (12f + glassLevel * 18f).dpToPx()
                    } else {
                        (8f + glassLevel * 10f).dpToPx()
                    }
                    val tintAlpha = if (frostedMode) {
                        0.05f + glassLevel * 0.10f
                    } else {
                        0.02f + glassLevel * 0.05f
                    }
                    val dispersion = if (frostedMode) {
                        (0.10f + glassLevel * 0.12f).coerceAtMost(0.28f)
                    } else {
                        (0.20f + glassLevel * 0.24f).coerceAtMost(0.48f)
                    }
                    val refractionHeight = if (frostedMode) {
                        (14f + glassLevel * 8f).dpToPx()
                    } else {
                        (20f + glassLevel * 10f).dpToPx()
                    }
                    val refractionOffset = if (frostedMode) {
                        (24f + glassLevel * 14f).dpToPx()
                    } else {
                        (38f + glassLevel * 20f).dpToPx()
                    }
                    view.setCornerRadius(radiusPx)
                    view.setBlurRadius(blurRadius)
                    view.setDispersion(dispersion)
                    view.setRefractionHeight(refractionHeight)
                    view.setRefractionOffset(refractionOffset)
                    view.setTintAlpha(tintAlpha)
                    view.setTintColorRed(AndroidColor.red(palette.surfaceBaseArgb) / 255f)
                    view.setTintColorGreen(AndroidColor.green(palette.surfaceBaseArgb) / 255f)
                    view.setTintColorBlue(AndroidColor.blue(palette.surfaceBaseArgb) / 255f)
                    view.setPixelSafePillEnabled(true)
                    view.invalidate()
                },
                onRelease = { view ->
                    view.bind(null)
                }
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (glassEnabled) palette.surfaceGlass else palette.surfaceSolid)
                .then(
                    if (!palette.eInk) {
                        Modifier.background(
                            Brush.verticalGradient(
                                0f to palette.topHighlight,
                                0.36f to Color.Transparent,
                                1f to Color.Transparent
                            )
                        )
                    } else {
                        Modifier
                    }
                )
                .border(BorderStroke(1.dp, palette.rimBorder), shape),
            content = content
        )
    }
}

@Composable
internal fun ReadAloudFloatingCapsuleCard(
    style: ReadAloudCapsuleStyle,
    palette: ReadAloudCapsulePalette,
    playing: Boolean,
    playbackBusy: Boolean,
    quickControlExpanded: Boolean,
    coverUrl: String? = null,
    bookName: String = "",
    author: String = "",
    sourceOrigin: String? = null,
    coverForcePath: Boolean = false,
    coverAllowNameOverlay: Boolean? = null,
    previewCover: Boolean = false,
    glassSampleSource: ViewGroup? = null,
    isEpubMode: Boolean = false,
    positionKey: Int = 0,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onToggleQuickControl: () -> Unit,
    modifier: Modifier = Modifier
) {
    val capsuleWidth = style.widthDp.dp
    val capsuleHeight = ReadAloudCapsuleLogic.CAPSULE_HEIGHT_DP.dp
    val buttonSize = ReadAloudCapsuleLogic.CAPSULE_BUTTON_SIZE_DP.dp
    val morphSpec = spring<Dp>(dampingRatio = 0.65f, stiffness = 420f)
    val playCorner by animateDpAsState(
        targetValue = if (playing) 12.dp else 18.dp,
        animationSpec = if (palette.eInk) tween(0) else morphSpec,
        label = "capsulePlayCorner"
    )
    val quickCorner by animateDpAsState(
        targetValue = if (quickControlExpanded) 12.dp else 18.dp,
        animationSpec = if (palette.eInk) tween(0) else morphSpec,
        label = "capsuleQuickCorner"
    )
    val playBg by animateColorAsState(
        targetValue = if (playing) palette.primaryPlayingFill else palette.primaryPausedFill,
        animationSpec = tween(if (palette.eInk) 0 else 200),
        label = "capsulePlayBg"
    )
    val playFg by animateColorAsState(
        targetValue = if (playing) palette.primaryPlayingContent else palette.primaryPausedContent,
        animationSpec = tween(if (palette.eInk) 0 else 200),
        label = "capsulePlayFg"
    )
    val quickBg by animateColorAsState(
        targetValue = if (quickControlExpanded) palette.activeQuickFill else palette.secondaryFill,
        animationSpec = tween(if (palette.eInk) 0 else 200),
        label = "capsuleQuickBg"
    )
    val quickFg by animateColorAsState(
        targetValue = if (quickControlExpanded) palette.activeQuickContent else palette.secondaryContent,
        animationSpec = tween(if (palette.eInk) 0 else 200),
        label = "capsuleQuickFg"
    )

    CapsuleGlassShell(
        palette = palette,
        cornerRadius = ReadAloudCapsuleLogic.CAPSULE_RADIUS_DP.dp,
        glassSampleSource = glassSampleSource,
        isEpubMode = isEpubMode,
        positionKey = positionKey,
        modifier = modifier
            .width(capsuleWidth)
            .height(capsuleHeight)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = ReadAloudCapsuleLogic.CAPSULE_HORIZONTAL_PADDING_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            CapsuleCoverButton(
                coverUrl = coverUrl,
                bookName = bookName,
                author = author,
                sourceOrigin = sourceOrigin,
                coverForcePath = coverForcePath,
                coverAllowNameOverlay = coverAllowNameOverlay,
                previewCover = previewCover,
                playing = playing,
                eInk = palette.eInk,
                palette = palette,
                onClick = onExpand,
                modifier = Modifier.size(buttonSize)
            )
            if (style == ReadAloudCapsuleStyle.B1_COMPACT_4) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(18.dp)
                        .background(palette.divider)
                )
            }
            // Play / Pause primary morphing button
            val playBorder = if (palette.eInk && !playing) {
                BorderStroke(1.dp, Color.Black)
            } else {
                null
            }
            Surface(
                onClick = onPlayPause,
                modifier = Modifier.size(buttonSize),
                shape = RoundedCornerShape(playCorner),
                color = playBg,
                border = playBorder
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (playbackBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 1.8.dp,
                            color = playFg,
                            trackColor = playFg.copy(alpha = 0.22f)
                        )
                    } else {
                        Icon(
                            painter = painterResource(
                                if (playing) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp
                            ),
                            contentDescription = if (playing) "暂停朗读" else "继续朗读",
                            tint = playFg,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
            // Stop button
            val secondaryBorder = if (palette.eInk) {
                BorderStroke(1.dp, Color.Black.copy(alpha = 0.65f))
            } else {
                null
            }
            Surface(
                onClick = onStop,
                modifier = Modifier.size(buttonSize),
                shape = CircleShape,
                color = palette.secondaryFill,
                border = secondaryBorder
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(palette.secondaryContent)
                    )
                }
            }
            if (style == ReadAloudCapsuleStyle.B1_COMPACT_4) {
                val quickBorder = if (palette.eInk && !quickControlExpanded) {
                    BorderStroke(1.dp, Color.Black.copy(alpha = 0.65f))
                } else {
                    null
                }
                Surface(
                    onClick = onToggleQuickControl,
                    modifier = Modifier.size(buttonSize),
                    shape = RoundedCornerShape(quickCorner),
                    color = quickBg,
                    border = quickBorder
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickSlidersGlyph(
                            color = quickFg,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CapsuleCoverButton(
    coverUrl: String?,
    bookName: String,
    author: String,
    sourceOrigin: String?,
    coverForcePath: Boolean,
    coverAllowNameOverlay: Boolean?,
    previewCover: Boolean,
    playing: Boolean,
    eInk: Boolean,
    palette: ReadAloudCapsulePalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val coverShape = RoundedCornerShape(13.dp)
    Box(
        modifier = modifier
            .clip(coverShape)
            .background(
                if (eInk) Color.White else palette.secondaryFill
            )
            .then(
                if (eInk) Modifier.border(1.dp, Color.Black, coverShape) else Modifier
            )
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        if (previewCover && coverUrl.isNullOrBlank()) {
            PreviewMiniCover(isLight = palette.isLight, eInk = eInk)
        } else {
            BookCoverImage(
                path = coverUrl,
                name = bookName,
                author = author,
                sourceOrigin = sourceOrigin,
                modifier = Modifier.fillMaxSize(),
                style = CoverImageView.CoverStyle.FLAT,
                loadOnlyWifi = false,
                preferThumb = true,
                forcePath = coverForcePath,
                allowNameOverlay = coverAllowNameOverlay,
                fillBounds = true
            )
        }
        if (playing && !eInk) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.56f)
                        )
                    ),
                contentAlignment = Alignment.BottomCenter
            ) {
                MiniWaveformBars(
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }
        } else if (!playing) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(2.dp)
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(
                        if (eInk) Color.White else Color.Black.copy(alpha = 0.56f)
                    )
                    .then(
                        if (eInk) Modifier.border(1.dp, Color.Black, CircleShape) else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_expand_less),
                    contentDescription = "展开全屏播放页",
                    tint = if (eInk) Color.Black else Color.White,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
    }
}

@Composable
private fun PreviewMiniCover(isLight: Boolean, eInk: Boolean) {
    val bgBrush = if (eInk) {
        Brush.linearGradient(listOf(Color(0xFFEDEDED), Color(0xFFDADADA)))
    } else if (isLight) {
        Brush.linearGradient(listOf(Color(0xFF8E6B4F), Color(0xFF5C4332)))
    } else {
        Brush.linearGradient(listOf(Color(0xFF5E718A), Color(0xFF2F3D50)))
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(3.dp)
                .align(Alignment.CenterStart)
                .background(Color.White.copy(alpha = if (eInk) 0.4f else 0.18f))
        )
        Text(
            text = "书",
            color = if (eInk) Color.Black else Color.White.copy(alpha = 0.92f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun MiniWaveformBars(modifier: Modifier = Modifier) {
    val infinite = rememberInfiniteTransition(label = "miniWaveform")
    val bar1 by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(460, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar1"
    )
    val bar2 by infinite.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(
            animation = tween(540, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar2"
    )
    val bar3 by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(410, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar3"
    )
    Row(
        modifier = modifier.height(10.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(bar1, bar2, bar3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(2.2.dp)
                    .height((3f + 6.5f * fraction).dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(Color.White.copy(alpha = 0.94f))
            )
        }
    }
}

@Composable
private fun QuickSlidersGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.height * 0.11f
        val r = size.height * 0.12f
        val yPositions = listOf(size.height * 0.24f, size.height * 0.50f, size.height * 0.76f)
        val knobX = listOf(size.width * 0.34f, size.width * 0.68f, size.width * 0.42f)
        yPositions.forEachIndexed { idx, y ->
            drawLine(
                color = color,
                start = Offset(size.width * 0.10f, y),
                end = Offset(size.width * 0.90f, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(knobX[idx] - r, y - r),
                size = Size(r * 2f, r * 2f),
                cornerRadius = CornerRadius(r, r)
            )
        }
    }
}

@Composable
internal fun ReadAloudQuickControlPopover(
    palette: ReadAloudCapsulePalette,
    speechRate: Int,
    followSystemSpeechRate: Boolean,
    timerMinute: Int,
    glassSampleSource: ViewGroup? = null,
    isEpubMode: Boolean = false,
    positionKey: Int = 0,
    onPrevParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onOpenSettings: () -> Unit,
    onStepSpeechRate: (Int) -> Unit,
    onCycleTimer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveRate = if (followSystemSpeechRate) AppConfig.defaultSpeechRate else speechRate
    val chipShape = RoundedCornerShape(14.dp)
    val chipBorder = if (palette.eInk) BorderStroke(1.dp, Color.Black.copy(alpha = 0.75f)) else null
    val timerActive = timerMinute > 0

    CapsuleGlassShell(
        palette = palette,
        cornerRadius = ReadAloudCapsuleLogic.POPOVER_RADIUS_DP.dp,
        glassSampleSource = glassSampleSource,
        isEpubMode = isEpubMode,
        positionKey = positionKey,
        shadowElevation = 12.dp,
        modifier = modifier.width(ReadAloudCapsuleLogic.POPOVER_WIDTH_DP.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Row 1: Prev paragraph / Next paragraph / Settings
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PopoverActionChip(
                    label = "上一段",
                    iconRes = R.drawable.ic_skip_previous,
                    palette = palette,
                    shape = chipShape,
                    border = chipBorder,
                    onClick = onPrevParagraph,
                    modifier = Modifier.weight(1f)
                )
                PopoverActionChip(
                    label = "下一段",
                    iconRes = R.drawable.ic_skip_next,
                    palette = palette,
                    shape = chipShape,
                    border = chipBorder,
                    onClick = onNextParagraph,
                    modifier = Modifier.weight(1f)
                )
                PopoverActionChip(
                    label = "设置",
                    iconRes = R.drawable.ic_settings,
                    palette = palette,
                    shape = chipShape,
                    border = chipBorder,
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f)
                )
            }
            // Row 2: Speed stepper + Timer cycle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = chipShape,
                    color = palette.secondaryFill,
                    border = chipBorder,
                    modifier = Modifier
                        .weight(1.22f)
                        .height(34.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(32.dp)
                                .clickable(
                                    enabled = followSystemSpeechRate || effectiveRate > ReadAloudCapsuleLogic.SPEECH_RATE_MIN,
                                    role = Role.Button,
                                    onClick = { onStepSpeechRate(-1) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "−",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.secondaryContent
                            )
                        }
                        Text(
                            text = ReadAloudCapsuleLogic.formatSpeechRate(effectiveRate),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(32.dp)
                                .clickable(
                                    enabled = followSystemSpeechRate || effectiveRate < ReadAloudCapsuleLogic.SPEECH_RATE_MAX,
                                    role = Role.Button,
                                    onClick = { onStepSpeechRate(1) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.secondaryContent
                            )
                        }
                    }
                }
                Surface(
                    onClick = onCycleTimer,
                    shape = chipShape,
                    color = if (timerActive) palette.activeQuickFill else palette.secondaryFill,
                    border = chipBorder,
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = ReadAloudCapsuleLogic.formatTimerLabel(timerMinute),
                            fontSize = 11.5.sp,
                            fontWeight = if (timerActive) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (timerActive) palette.activeQuickContent else palette.secondaryContent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PopoverActionChip(
    label: String,
    iconRes: Int,
    palette: ReadAloudCapsulePalette,
    shape: RoundedCornerShape,
    border: BorderStroke?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = shape,
        color = palette.secondaryFill,
        border = border,
        modifier = modifier.height(34.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = palette.secondaryContent,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }
    }
}

@Composable
internal fun ReadAloudInReaderCapsuleOverlay(
    state: ReadAloudPlayerPanel.PlayerUiState,
    style: ReadAloudCapsuleStyle,
    primaryTone: ReadAloudCapsulePrimaryTone,
    readerBgArgb: Int,
    side: Int,
    yPercent: Int,
    quickPopoverVisible: Boolean,
    glassSampleSource: ViewGroup?,
    isEpubMode: Boolean,
    onToggleQuickPopover: () -> Unit,
    onDismissQuickPopover: () -> Unit,
    onPersistPosition: (Int, Int) -> Unit,
    onCapsuleBounds: (RectF) -> Unit,
    onPopoverBounds: (RectF) -> Unit,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onPrevParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onOpenSettings: () -> Unit,
    onStepSpeechRate: (Int) -> Unit,
    onCycleTimer: () -> Unit
) {
    val effectMode = AppConfig.bottomBarEffectMode
    val glassActive = canUseLiquidGlass(AppConfig.isEInkMode, isEpubMode, glassSampleSource, effectMode)
    val palette = rememberCapsulePalette(
        readerBgArgb = readerBgArgb,
        primaryTone = primaryTone,
        glassActive = glassActive
    )
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val capsuleWidthPx = with(density) { style.widthDp.dp.toPx() }
        val capsuleHeightPx = with(density) { ReadAloudCapsuleLogic.CAPSULE_HEIGHT_DP.dp.toPx() }
        val sideMarginPx = with(density) { 14.dp.toPx() }
        val bottomMarginPx = with(density) { 26.dp.toPx() }
        val avoidGapPx = with(density) { 12.dp.toPx() }
        val safeInsets = WindowInsets.safeDrawing
        val safeLeft = safeInsets.getLeft(density, layoutDirection).toFloat()
        val safeRight = safeInsets.getRight(density, layoutDirection).toFloat()
        val safeTop = safeInsets.getTop(density).toFloat()
        val safeBottom = safeInsets.getBottom(density).toFloat()

        val bounds = ReadAloudFloatingWindowLayout.bounds(
            screenWidth = widthPx.roundToInt(),
            screenHeight = heightPx.roundToInt(),
            insetLeft = safeLeft.roundToInt(),
            insetTop = safeTop.roundToInt(),
            insetRight = safeRight.roundToInt(),
            insetBottom = safeBottom.roundToInt(),
            windowWidth = capsuleWidthPx.roundToInt(),
            windowHeight = capsuleHeightPx.roundToInt(),
            sideMargin = sideMarginPx.roundToInt(),
            bottomMargin = bottomMarginPx.roundToInt()
        )
        val minX = bounds.minX.toFloat()
        val maxX = bounds.maxX.toFloat()
        val minY = bounds.minY.toFloat()
        val maxY = bounds.maxY.toFloat()

        var dragging by remember { mutableStateOf(false) }
        var dragX by remember { mutableFloatStateOf(ReadAloudFloatingWindowLayout.xForSide(side, bounds).toFloat()) }
        var dragY by remember { mutableFloatStateOf(ReadAloudFloatingWindowLayout.yForPercent(yPercent, bounds).toFloat()) }

        val anchoredX = ReadAloudFloatingWindowLayout.xForSide(side, bounds).toFloat()
        val anchoredY = ReadAloudFloatingWindowLayout.yForPercent(yPercent, bounds).toFloat()

        val targetX = if (dragging) dragX.coerceIn(minX, maxX) else anchoredX
        val baseY = if (dragging) dragY.coerceIn(minY, maxY) else anchoredY
        val targetY = if (dragging) {
            baseY
        } else {
            ReadAloudCapsuleLogic.resolveAvoidedY(
                baseX = targetX,
                baseY = baseY,
                capsuleWidthPx = capsuleWidthPx,
                capsuleHeightPx = capsuleHeightPx,
                minY = minY,
                maxY = maxY,
                avoidGapPx = avoidGapPx,
                avoidBounds = FloatBounds.fromRectF(state.readMenuAvoidBounds)
            )
        }

        val animatedX by animateFloatAsState(
            targetValue = targetX,
            animationSpec = if (dragging || palette.eInk) {
                tween(0)
            } else {
                spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
            },
            label = "inReaderCapsuleX"
        )
        val animatedY by animateFloatAsState(
            targetValue = targetY,
            animationSpec = if (dragging || palette.eInk) {
                tween(0)
            } else {
                spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)
            },
            label = "inReaderCapsuleY"
        )
        val renderedX = if (dragging) targetX else animatedX
        val renderedY = if (dragging) targetY else animatedY
        val positionKey = renderedX.roundToInt() * 31 + renderedY.roundToInt()

        val latestAnchoredX by rememberUpdatedState(targetX)
        val latestDisplayY by rememberUpdatedState(targetY)
        val latestBounds by rememberUpdatedState(bounds)

        LaunchedEffect(style, quickPopoverVisible) {
            if (style != ReadAloudCapsuleStyle.B1_COMPACT_4 && quickPopoverVisible) {
                onDismissQuickPopover()
            }
        }
        val showPopover = quickPopoverVisible && style == ReadAloudCapsuleStyle.B1_COMPACT_4
        // Avoid stale popover bounds during enter/exit animation or when hidden.
        LaunchedEffect(showPopover) {
            if (!showPopover) {
                onPopoverBounds(RectF())
            }
        }

        // Quick-control popover positioned above capsule (or flipped below if tight at top)
        val popoverWidthPx = with(density) { ReadAloudCapsuleLogic.POPOVER_WIDTH_DP.dp.toPx() }
        var popoverHeightPx by remember {
            mutableFloatStateOf(with(density) { ReadAloudCapsuleLogic.POPOVER_ESTIMATED_HEIGHT_DP.dp.toPx() })
        }
        val popoverGapPx = with(density) { ReadAloudCapsuleLogic.POPOVER_GAP_DP.dp.toPx() }
        val placement = ReadAloudCapsuleLogic.resolvePopoverPlacement(
            capsuleLeftX = renderedX,
            capsuleTopY = renderedY,
            capsuleWidthPx = capsuleWidthPx,
            capsuleHeightPx = capsuleHeightPx,
            popoverWidthPx = popoverWidthPx,
            popoverHeightPx = popoverHeightPx,
            gapPx = popoverGapPx,
            minSafeLeftX = safeLeft + sideMarginPx,
            maxSafeRightX = widthPx - safeRight - sideMarginPx,
            minSafeTopY = safeTop + sideMarginPx,
            maxSafeBottomY = heightPx - safeBottom - bottomMarginPx
        )

        AnimatedVisibility(
            visible = showPopover,
            enter = if (palette.eInk) {
                fadeIn(tween(0))
            } else {
                fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.90f,
                        transformOrigin = TransformOrigin(
                            pivotFractionX = if (side == 1) 0.85f else 0.15f,
                            pivotFractionY = if (placement.below) 0f else 1f
                        ),
                        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f)
                    )
            },
            exit = if (palette.eInk) {
                fadeOut(tween(0))
            } else {
                fadeOut(tween(120)) +
                    scaleOut(
                        targetScale = 0.92f,
                        transformOrigin = TransformOrigin(
                            pivotFractionX = if (side == 1) 0.85f else 0.15f,
                            pivotFractionY = if (placement.below) 0f else 1f
                        ),
                        animationSpec = tween(120)
                    )
            },
            modifier = Modifier.offset {
                IntOffset(placement.x.roundToInt(), placement.y.roundToInt())
            }
        ) {
            ReadAloudQuickControlPopover(
                palette = palette,
                speechRate = state.speechRate,
                followSystemSpeechRate = state.followSystemSpeechRate,
                timerMinute = state.timerMinute,
                glassSampleSource = glassSampleSource,
                isEpubMode = isEpubMode,
                positionKey = positionKey,
                onPrevParagraph = onPrevParagraph,
                onNextParagraph = onNextParagraph,
                onOpenSettings = {
                    onDismissQuickPopover()
                    onOpenSettings()
                },
                onStepSpeechRate = onStepSpeechRate,
                onCycleTimer = onCycleTimer,
                modifier = Modifier.onGloballyPositioned { coords ->
                    val h = coords.size.height.toFloat()
                    if (h > 0f) {
                        popoverHeightPx = h
                    }
                    val rect = coords.boundsInParent()
                    onPopoverBounds(RectF(rect.left, rect.top, rect.right, rect.bottom))
                }
            )
        }

        ReadAloudFloatingCapsuleCard(
            style = style,
            palette = palette,
            playing = state.playing,
            playbackBusy = state.playbackBusy,
            quickControlExpanded = showPopover,
            coverUrl = state.coverUrl,
            bookName = state.bookName,
            author = state.author,
            sourceOrigin = state.sourceOrigin,
            coverForcePath = state.coverForcePath,
            coverAllowNameOverlay = state.coverAllowNameOverlay,
            glassSampleSource = glassSampleSource,
            isEpubMode = isEpubMode,
            positionKey = positionKey,
            onExpand = {
                onDismissQuickPopover()
                onExpand()
            },
            onPlayPause = onPlayPause,
            onStop = {
                onDismissQuickPopover()
                onStop()
            },
            onToggleQuickControl = onToggleQuickPopover,
            modifier = Modifier
                .offset { IntOffset(renderedX.roundToInt(), renderedY.roundToInt()) }
                .onGloballyPositioned { coords ->
                    val rect = coords.boundsInParent()
                    onCapsuleBounds(RectF(rect.left, rect.top, rect.right, rect.bottom))
                }
                .pointerInput(style, bounds.minX, bounds.maxX, bounds.minY, bounds.maxY) {
                    detectDragGestures(
                        onDragStart = {
                            onDismissQuickPopover()
                            dragX = latestAnchoredX
                            dragY = latestDisplayY
                            dragging = true
                        },
                        onDragEnd = {
                            val currentBounds = latestBounds
                            val snappedSide = ReadAloudFloatingWindowLayout.sideForX(
                                dragX.roundToInt(),
                                currentBounds
                            )
                            val savedPercent = ReadAloudFloatingWindowLayout.percentForY(
                                dragY.roundToInt(),
                                currentBounds
                            )
                            dragging = false
                            onPersistPosition(snappedSide, savedPercent)
                        },
                        onDragCancel = {
                            val currentBounds = latestBounds
                            val snappedSide = ReadAloudFloatingWindowLayout.sideForX(
                                dragX.roundToInt(),
                                currentBounds
                            )
                            val savedPercent = ReadAloudFloatingWindowLayout.percentForY(
                                dragY.roundToInt(),
                                currentBounds
                            )
                            dragging = false
                            onPersistPosition(snappedSide, savedPercent)
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        dragX = (dragX + dragAmount.x).coerceIn(minX, maxX)
                        dragY = (dragY + dragAmount.y).coerceIn(minY, maxY)
                    }
                }
        )
    }
}
