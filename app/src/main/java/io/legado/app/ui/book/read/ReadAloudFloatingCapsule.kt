package io.legado.app.ui.book.read

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.RectF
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
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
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
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.lib.theme.UiGlassPolicy
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.rememberUiGlassBlurStrength
import io.legado.app.lib.theme.rememberUiReaderGlassOpacity
import io.legado.app.lib.theme.safeReaderGlassTint
import io.legado.app.lib.theme.ReaderGlassControl
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.ReaderLocalMaterialHost
import io.legado.app.ui.widget.ReaderRouteMaterialRegion
import io.legado.app.ui.widget.compose.BookCoverImage
import io.legado.app.ui.widget.image.CoverImageView
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import kotlinx.coroutines.delay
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

internal enum class ReentryOverlayAction {
    NONE,
    REFRESH_EXISTING,
    SHOW_FOLDED_CAPSULE,
    SHOW_EXPANDED_CAPSULE,
    SHOW_FULL_PANEL
}

internal object ReadAloudCapsuleLogic {
    const val CAPSULE_HEIGHT_DP = 50
    const val CAPSULE_RADIUS_DP = 25
    const val CAPSULE_HORIZONTAL_PADDING_DP = 7
    const val CAPSULE_BUTTON_SIZE_DP = 36
    const val BUBBLE_SIZE_DP = 44
    const val BUBBLE_PLAYING_RADIUS_DP = 16
    const val BUBBLE_PAUSED_RADIUS_DP = 22
    const val BUBBLE_EDGE_TUCK_DP = 6
    const val EDGE_FOLD_PUSH_THRESHOLD_DP = 8
    const val EDGE_OVERDRAG_DP = 14
    const val IDLE_FOLD_MILLIS = 3500L
    const val POPOVER_WIDTH_DP = 218
    const val POPOVER_ESTIMATED_HEIGHT_DP = 90
    const val POPOVER_RADIUS_DP = 20
    const val POPOVER_GAP_DP = 8
    const val SPEECH_RATE_MIN = 50
    const val SPEECH_RATE_MAX = 200
    const val DEFAULT_SIDE = 1
    const val DEFAULT_Y_PERCENT = 92
    val TIMER_CYCLE = intArrayOf(0, 15, 30, 60)

    fun resolveFoldedBubbleX(
        side: Int,
        screenWidthPx: Float,
        insetLeftPx: Float,
        insetRightPx: Float,
        bubbleWidthPx: Float,
        tuckPx: Float
    ): Float {
        return if (side.coerceIn(0, 1) == 0) {
            insetLeftPx - tuckPx
        } else {
            screenWidthPx - insetRightPx - bubbleWidthPx + tuckPx
        }
    }

    fun resolveFoldedBubbleY(
        capsuleY: Float,
        capsuleHeightPx: Float,
        bubbleHeightPx: Float
    ): Float {
        return capsuleY + (capsuleHeightPx - bubbleHeightPx) / 2f
    }

    fun shouldFoldOnDragRelease(
        dragX: Float,
        minX: Float,
        maxX: Float,
        pushThresholdPx: Float
    ): Boolean {
        return dragX <= minX - pushThresholdPx || dragX >= maxX + pushThresholdPx
    }

    private val APP_WIDE_EXCLUDED_ACTIVITIES = setOf(
        "ReadBookActivity",
        "AudioPlayActivity",
        "WelcomeActivity",
        "Launcher1",
        "Launcher2",
        "Launcher3",
        "Launcher4",
        "Launcher5",
        "Launcher6",
        "Launcher7",
        "ReadAloudCapsuleStyleActivity",
        "PermissionActivity",
        "AssociationActivity",
        "QrcodeActivity"
    )

    fun resolveGlassOverlayAlphas(
        glassActive: Boolean,
        isLight: Boolean
    ): Triple<Float, Float, Float> = when {
        glassActive && isLight -> Triple(0.36f, 0.22f, 0.16f)
        glassActive && !isLight -> Triple(0.32f, 0.20f, 0.14f)
        isLight -> Triple(0.78f, 0.68f, 0.62f)
        else -> Triple(0.74f, 0.64f, 0.58f)
    }

    fun resolvePrimaryToneFillAlpha(
        primaryTone: ReadAloudCapsulePrimaryTone,
        glassActive: Boolean,
        isLight: Boolean
    ): Float = when (primaryTone) {
        ReadAloudCapsulePrimaryTone.SOFT -> when {
            isLight && glassActive -> 0.62f
            isLight -> 0.76f
            glassActive -> 0.32f
            else -> 0.38f
        }
        ReadAloudCapsulePrimaryTone.ACCENT -> 0.96f
    }

    fun shouldAttachAppWideCapsule(
        activitySimpleName: String,
        globalInAppEnabled: Boolean,
        serviceRunning: Boolean
    ): Boolean {
        if (!globalInAppEnabled || !serviceRunning) return false
        if (activitySimpleName.isBlank()) return false
        return activitySimpleName !in APP_WIDE_EXCLUDED_ACTIVITIES
    }

    fun resolveReentryOverlayAction(
        serviceRunning: Boolean,
        matchesBook: Boolean,
        anyOverlayActive: Boolean,
        hasPendingExplicitOpen: Boolean,
        autoExpandPlayer: Boolean,
        autoFold: Boolean
    ): ReentryOverlayAction {
        if (!serviceRunning || !matchesBook || hasPendingExplicitOpen) {
            return ReentryOverlayAction.NONE
        }
        if (anyOverlayActive) {
            return ReentryOverlayAction.REFRESH_EXISTING
        }
        return when {
            autoExpandPlayer -> ReentryOverlayAction.SHOW_FULL_PANEL
            autoFold -> ReentryOverlayAction.SHOW_FOLDED_CAPSULE
            else -> ReentryOverlayAction.SHOW_EXPANDED_CAPSULE
        }
    }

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
        return GlobalSpeechRateScale.step(current,delta)
    }

    fun formatSpeechRate(rate: Int): String {
        return GlobalSpeechRateScale.format(rate)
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
    val glassTop: Color,
    val glassCenter: Color,
    val glassBottom: Color,
    val surfaceGlass: Color,
    val surfaceSolid: Color,
    val rimTop: Color,
    val rimBottom: Color,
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
    val edgeBadgeRing: Color,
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
            glassTop = Color.White,
            glassCenter = Color.White,
            glassBottom = Color.White,
            surfaceGlass = Color.White,
            surfaceSolid = Color.White,
            rimTop = Color.Black,
            rimBottom = Color.Black,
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
            edgeBadgeRing = Color.Black,
            textPrimary = Color.Black,
            textSecondary = Color.Black.copy(alpha = 0.78f)
        )
    }

    val isLight = ColorUtils.isColorLight(readerBgArgb)
    val effectiveAccent = if (accentArgb != 0) accentArgb else primaryArgb
    val effectivePrimary = if (primaryArgb != 0) primaryArgb else effectiveAccent
    val foregroundArgb = if (isLight) AndroidColor.rgb(26, 25, 22) else AndroidColor.rgb(240, 244, 250)
    val liftTarget = if (isLight) AndroidColor.WHITE else AndroidColor.rgb(34, 40, 50)

    // M3E tonal surfaceContainerHigh base tinted gently from reader background & theme primary.
    val lifted = ColorUtils.blendColors(readerBgArgb, liftTarget, if (isLight) 0.56f else 0.58f)
    val surfaceBaseArgb = ColorUtils.blendColors(lifted, effectivePrimary, if (isLight) 0.06f else 0.12f)
    val topBaseArgb = ColorUtils.blendColors(surfaceBaseArgb, AndroidColor.WHITE, if (isLight) 0.36f else 0.22f)
    val bottomBaseArgb = if (isLight) {
        surfaceBaseArgb
    } else {
        ColorUtils.blendColors(surfaceBaseArgb, AndroidColor.BLACK, 0.16f)
    }

    // Keep live Liquid Glass visibly refractive & translucent (~70-82% live glass transmission),
    // while non-API33 fallback stays gently frosted rather than opaque concrete.
    val (topAlpha, centerAlpha, bottomAlpha) = ReadAloudCapsuleLogic.resolveGlassOverlayAlphas(
        glassActive = glassActive,
        isLight = isLight
    )
    val glassTop = Color(topBaseArgb).copy(alpha = topAlpha)
    val glassCenter = Color(surfaceBaseArgb).copy(alpha = centerAlpha)
    val glassBottom = Color(bottomBaseArgb).copy(alpha = bottomAlpha)

    val strokeBase = ColorUtils.blendColors(effectivePrimary, foregroundArgb, 0.26f)
    val rimTop = if (isLight) {
        Color.White.copy(alpha = if (glassActive) 0.78f else 0.68f)
    } else {
        Color.White.copy(alpha = if (glassActive) 0.38f else 0.26f)
    }
    val rimBottom = Color(strokeBase).copy(alpha = if (isLight) 0.24f else 0.18f)

    // Distinct M3E primary button tones:
    // - SOFT: airy translucent tonal glass fill that harmonizes gently with the capsule.
    // - ACCENT: vivid solid M3E accent fill with high-contrast glyph that pops clearly.
    val softFillAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
        primaryTone = ReadAloudCapsulePrimaryTone.SOFT,
        glassActive = glassActive,
        isLight = isLight
    )
    val accentFillAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
        primaryTone = ReadAloudCapsulePrimaryTone.ACCENT,
        glassActive = glassActive,
        isLight = isLight
    )
    val softLightFill = Color(ColorUtils.blendColors(AndroidColor.WHITE, effectiveAccent, 0.24f))
        .copy(alpha = softFillAlpha)
    val softLightContent = Color(ColorUtils.blendColors(effectiveAccent, AndroidColor.rgb(18, 18, 18), 0.36f))
    val softDarkFill = Color(ColorUtils.blendColors(effectiveAccent, AndroidColor.WHITE, 0.40f))
        .copy(alpha = softFillAlpha)
    val softDarkContent = Color(ColorUtils.blendColors(effectiveAccent, AndroidColor.WHITE, 0.84f))

    val solidAccentArgb = if (isLight) {
        effectiveAccent
    } else {
        ColorUtils.blendColors(effectiveAccent, AndroidColor.WHITE, 0.16f)
    }
    val onSolidAccentArgb = if (ColorUtils.isColorLight(solidAccentArgb)) {
        AndroidColor.rgb(18, 18, 18)
    } else {
        AndroidColor.WHITE
    }

    val (playingFill, playingContent, pausedFill, pausedContent) = when (primaryTone) {
        ReadAloudCapsulePrimaryTone.SOFT -> if (isLight) {
            listOf(
                softLightFill,
                softLightContent,
                Color(effectiveAccent).copy(alpha = 0.14f),
                softLightContent
            )
        } else {
            listOf(
                softDarkFill,
                softDarkContent,
                Color.White.copy(alpha = 0.13f),
                Color.White.copy(alpha = 0.92f)
            )
        }
        ReadAloudCapsulePrimaryTone.ACCENT -> listOf(
            Color(solidAccentArgb).copy(alpha = accentFillAlpha),
            Color(onSolidAccentArgb),
            Color(solidAccentArgb).copy(alpha = if (isLight) 0.26f else 0.42f),
            if (isLight) softLightContent else Color.White
        )
    }

    val secondaryFill = if (isLight) {
        Color(ColorUtils.blendColors(foregroundArgb, effectivePrimary, 0.22f))
            .copy(alpha = if (glassActive) 0.11f else 0.09f)
    } else {
        Color.White.copy(alpha = if (glassActive) 0.13f else 0.11f)
    }
    val edgeBadgeRing = when (primaryTone) {
        ReadAloudCapsulePrimaryTone.SOFT -> rimTop
        ReadAloudCapsulePrimaryTone.ACCENT -> Color(solidAccentArgb).copy(alpha = 0.88f)
    }

    return ReadAloudCapsulePalette(
        isLight = isLight,
        eInk = false,
        surfaceBaseArgb = surfaceBaseArgb,
        glassTop = glassTop,
        glassCenter = glassCenter,
        glassBottom = glassBottom,
        surfaceGlass = glassCenter,
        surfaceSolid = Color(surfaceBaseArgb).copy(alpha = if (isLight) 0.72f else 0.68f),
        rimTop = rimTop,
        rimBottom = rimBottom,
        rimBorder = rimTop,
        topHighlight = Color.White.copy(alpha = if (isLight) 0.42f else 0.18f),
        divider = Color(foregroundArgb).copy(alpha = if (isLight) 0.16f else 0.20f),
        primaryPlayingFill = playingFill,
        primaryPlayingContent = playingContent,
        primaryPausedFill = pausedFill,
        primaryPausedContent = pausedContent,
        secondaryFill = secondaryFill,
        secondaryContent = Color(foregroundArgb).copy(alpha = 0.88f),
        activeQuickFill = playingFill,
        activeQuickContent = playingContent,
        edgeBadgeRing = edgeBadgeRing,
        textPrimary = Color(foregroundArgb).copy(alpha = 0.94f),
        textSecondary = Color(foregroundArgb).copy(alpha = 0.70f)
    )
}

@Composable
internal fun rememberCapsulePalette(
    readerBgArgb: Int,
    primaryTone: ReadAloudCapsulePrimaryTone,
    glassActive: Boolean
): ReadAloudCapsulePalette {
    val context = LocalContext.current
    val themeStamp = ThemeStore.valuesChanged(context)
    val sheetPalette = remember(readerBgArgb, AppConfig.isNightTheme, AppConfig.isEInkMode, themeStamp) {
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

internal fun canUseLiquidGlass(
    eInk: Boolean,
    @Suppress("UNUSED_PARAMETER") isEpubMode: Boolean,
    glassSampleSource: ViewGroup?,
    @Suppress("UNUSED_PARAMETER") effectMode: String
): Boolean {
    return !eInk && glassSampleSource?.context?.let(UiGlassPolicy::allowed) == true
}

/** Keep static optical material eligibility identical for the palette and
 * renderer. Reduced motion controls animations, not a stationary lens.
 * The shell still requires an actual ready renderer before translucency. */
internal fun capsuleLiveGlassAllowed(
    designEnabled: Boolean,
    blurStrength: UiGlassBlurStrength,
    rendererPolicyAllowed: Boolean,
    requestedOpacity: Int? = null
): Boolean = designEnabled && blurStrength != UiGlassBlurStrength.OFF && rendererPolicyAllowed &&
    requestedOpacity != 100

/** Keep shell opacity and control contrast separate from optical geometry. */
internal fun capsuleExplicitGlassTint(palette: ReadAloudCapsulePalette, requestedOpacity: Int): Color? =
    safeReaderGlassTint(
        containerColor = Color(palette.surfaceBaseArgb),
        requestedOpacity = requestedOpacity,
        textForegrounds = listOf(palette.textPrimary, palette.textSecondary),
        layeredControls = listOf(
            ReaderGlassControl(palette.primaryPlayingContent, palette.primaryPlayingFill),
            ReaderGlassControl(palette.primaryPausedContent, palette.primaryPausedFill),
            ReaderGlassControl(palette.secondaryContent, palette.secondaryFill),
            ReaderGlassControl(palette.activeQuickContent, palette.activeQuickFill)
        )
    )

@Composable
private fun CapsuleGlassShell(
    palette: ReadAloudCapsulePalette,
    cornerRadius: Dp,
    glassSampleSource: ViewGroup?,
    isEpubMode: Boolean,
    positionKey: Int,
    modifier: Modifier = Modifier,
    shadowElevation: Dp = 10.dp,
    readerLocalMaterialHost:ReaderLocalMaterialHost?=null,
    readerRegion:ReaderRouteMaterialRegion=ReaderRouteMaterialRegion.CAPSULE,
    content: @Composable BoxScope.() -> Unit
) {
    val effectMode = AppConfig.bottomBarEffectMode
    val blurStrength = rememberUiGlassBlurStrength()
    val readerOpacity = rememberUiReaderGlassOpacity()
    val explicitTint = remember(palette, readerOpacity) {
        readerOpacity?.let { capsuleExplicitGlassTint(palette, it) }
    }
    // Reduced motion affects animation, never the ability to render a static
    // material; the actual hardware/low-RAM/eInk/OFF gates remain in the renderer.
    val glassEnabled = capsuleLiveGlassAllowed(
        designEnabled = rememberUiDesignSettings().glass,
        blurStrength = blurStrength,
        rendererPolicyAllowed = canUseLiquidGlass(palette.eInk, isEpubMode, glassSampleSource, effectMode),
        requestedOpacity = readerOpacity
    ) && (readerOpacity == null || explicitTint != null)
    // The legacy sampler can fail to initialize; only draw translucent material
    // after it has actually bound, otherwise use a native opaque shell.
    var rendererReady by remember(glassEnabled, glassSampleSource) { mutableStateOf(false) }
    val liveGlass = glassEnabled && rendererReady
    val shape = RoundedCornerShape(cornerRadius)
    val frostedMode = effectMode == "frosted"
    val rawLevel = if (frostedMode) AppConfig.frostedGlassLevel else AppConfig.liquidGlassLevel
    val glassLevel = (rawLevel.coerceIn(0, 100) / 200f).coerceIn(0f, 0.5f)
    // Avoid Android ambient shadow darkening the interior when rendering a translucent fallback without LiquidGlass.
    val effectiveShadow = when {
        palette.eInk -> 0.dp
        liveGlass -> shadowElevation
        else -> 3.dp
    }
    val shadowColor = if (palette.isLight) {
        Color.Black.copy(alpha = 0.22f)
    } else {
        Color.Black.copy(alpha = 0.46f)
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
                modifier = Modifier.matchParentSize(),
                factory = { ctx ->
                    StableLiquidGlassView(ctx).apply {
                        isClickable = false
                        isFocusable = false
                        setDraggableEnabled(false)
                        setElasticEnabled(false)
                        setTouchEffectEnabled(false)
                        onGlassReadyChanged = { rendererReady = it }
                        if(readerLocalMaterialHost!=null) {
                            enableReaderRoutePillRenderer(readerLocalMaterialHost,readerRegion)
                            setReaderRoutePillCapturePolicy(blurStrength.intervalMs,blurStrength.capturePixels)
                        } else setCapturePolicy(blurStrength.intervalMs, blurStrength.capturePixels)
                        bind(glassSampleSource)
                    }
                },
                update = { view ->
                    positionKey
                    view.onGlassReadyChanged = { rendererReady = it }
                    if(readerLocalMaterialHost!=null)
                        view.setReaderRoutePillCapturePolicy(blurStrength.intervalMs,blurStrength.capturePixels)
                    else view.setCapturePolicy(blurStrength.intervalMs, blurStrength.capturePixels)
                    view.bind(glassSampleSource)
                    rendererReady = view.glassReady
                    val radiusPx = cornerRadius.value.dpToPx()
                    // Keep blur light enough for a 44-50dp floating pill over text so refracted
                    // characters and edge lens bending remain clearly visible.
                    val blurRadius = (blurStrength.blurDp *
                        if (frostedMode) .85f else .60f).dpToPx()
                    val tintAlpha = if (frostedMode) {
                        0.08f + glassLevel * 0.06f
                    } else {
                        0.03f + glassLevel * 0.04f
                    }
                    val dispersion = if (frostedMode) {
                        0.12f
                    } else {
                        (0.30f + glassLevel * 0.24f).coerceAtMost(0.56f)
                    }
                    val refractionHeight = if (frostedMode) {
                        (12f + glassLevel * 6f).dpToPx()
                    } else {
                        (14f + glassLevel * 6f).dpToPx()
                    }
                    val refractionOffset = if (frostedMode) {
                        (22f + glassLevel * 12f).dpToPx()
                    } else {
                        (36f + glassLevel * 20f).dpToPx()
                    }
                    view.setCornerRadius(radiusPx)
                    view.setBlurRadius(blurRadius)
                    view.setDispersion(dispersion)
                    view.setRefractionHeight(refractionHeight)
                    view.setRefractionOffset(refractionOffset)
                    // Explicit opacity has one contrast-guarded tint layer.
                    // On readiness loss the native underlay is solid, even
                    // before the Compose readiness callback is delivered.
                    if (readerOpacity != null || readerLocalMaterialHost!=null) {
                        val solid = palette.surfaceSolid.copy(alpha = 1f).toArgb()
                        if ((view.background as? ColorDrawable)?.color != solid) view.setBackgroundColor(solid)
                    } else if (view.background is ColorDrawable) {
                        view.background = null
                    }
                    view.setTintAlpha(if (readerOpacity == null) tintAlpha else 0f)
                    view.setTintColorRed(AndroidColor.red(palette.surfaceBaseArgb) / 255f)
                    view.setTintColorGreen(AndroidColor.green(palette.surfaceBaseArgb) / 255f)
                    view.setTintColorBlue(AndroidColor.blue(palette.surfaceBaseArgb) / 255f)
                    view.setPixelSafePillEnabled(true)
                    view.invalidate()
                },
                onRelease = { view ->
                    view.onGlassReadyChanged = null
                    view.bind(null)
                }
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    if (palette.eInk || !liveGlass) {
                        Brush.verticalGradient(listOf(palette.surfaceSolid.copy(alpha = 1f), palette.surfaceSolid.copy(alpha = 1f)))
                    } else if (explicitTint != null) {
                        Brush.verticalGradient(listOf(explicitTint, explicitTint))
                    } else {
                        Brush.verticalGradient(
                            0f to palette.glassTop,
                            0.48f to palette.glassCenter,
                            1f to palette.glassBottom
                        )
                    }
                )
                .then(
                    if (!palette.eInk && liveGlass && readerOpacity == null) {
                        Modifier.background(
                            Brush.verticalGradient(
                                0f to palette.topHighlight,
                                0.30f to Color.Transparent,
                                1f to Color.Transparent
                            )
                        )
                    } else {
                        Modifier
                    }
                )
        )
        content()
        Box(
            modifier = Modifier
                .matchParentSize()
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(listOf(palette.rimTop, palette.rimBottom)),
                    shape = shape
                )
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
    modifier: Modifier = Modifier,
    readerLocalMaterialHost:ReaderLocalMaterialHost?=null
) {
    val effectiveRate = if (followSystemSpeechRate) AppConfig.defaultSpeechRatePercent else speechRate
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
        readerLocalMaterialHost = readerLocalMaterialHost,
        readerRegion = ReaderRouteMaterialRegion.POPOVER,
        modifier = modifier
            .width(ReadAloudCapsuleLogic.POPOVER_WIDTH_DP.dp)
            .wrapContentHeight()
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
private fun ReadAloudEdgeBubbleBadge(
    palette: ReadAloudCapsulePalette,
    playing: Boolean,
    playbackBusy: Boolean,
    side: Int,
    coverUrl: String?,
    bookName: String,
    author: String,
    sourceOrigin: String?,
    coverForcePath: Boolean,
    coverAllowNameOverlay: Boolean?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeCorner by animateDpAsState(
        targetValue = if (playing) 11.dp else 16.dp,
        animationSpec = if (palette.eInk) tween(0) else spring(dampingRatio = 0.68f, stiffness = 420f),
        label = "edgeBubbleBadgeCorner"
    )
    val badgeShape = RoundedCornerShape(badgeCorner)
    val horizontalBias = if (side == 0) 4.dp else 0.dp
    val endBias = if (side == 1) 4.dp else 0.dp
    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = horizontalBias, end = endBias),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(badgeShape)
                .background(if (palette.eInk) Color.White else palette.primaryPlayingFill)
                .border(
                    width = if (palette.eInk) 1.dp else 1.25.dp,
                    color = if (palette.eInk) Color.Black else palette.edgeBadgeRing,
                    shape = badgeShape
                ),
            contentAlignment = Alignment.Center
        ) {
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (palette.eInk) {
                            Color.White.copy(alpha = 0.72f)
                        } else {
                            Color.Black.copy(alpha = if (playing) 0.34f else 0.44f)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    playbackBusy -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 1.8.dp,
                            color = if (palette.eInk) Color.Black else Color.White,
                            trackColor = (if (palette.eInk) Color.Black else Color.White).copy(alpha = 0.24f)
                        )
                    }
                    playing && !palette.eInk -> {
                        MiniWaveformBars()
                    }
                    playing -> {
                        Icon(
                            painter = painterResource(R.drawable.ic_pause_24dp),
                            contentDescription = "展开朗读悬浮窗",
                            tint = Color.Black,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    else -> {
                        Icon(
                            painter = painterResource(R.drawable.ic_play_24dp),
                            contentDescription = "展开朗读悬浮窗",
                            tint = if (palette.eInk) Color.Black else Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun resolveBoundsInOverlay(
    overlayCoords: LayoutCoordinates?,
    childCoords: LayoutCoordinates
): RectF {
    val rect = overlayCoords
        ?.takeIf { it.isAttached && childCoords.isAttached }
        ?.localBoundingBoxOf(childCoords, clipBounds = false)
        ?: childCoords.boundsInRoot()
    return RectF(rect.left, rect.top, rect.right, rect.bottom)
}

@Composable
internal fun ReadAloudInReaderCapsuleOverlay(
    state: ReadAloudPlayerPanel.PlayerUiState,
    style: ReadAloudCapsuleStyle,
    primaryTone: ReadAloudCapsulePrimaryTone,
    readerBgArgb: Int,
    side: Int,
    yPercent: Int,
    folded: Boolean,
    autoFold: Boolean,
    interactionVersion: Int,
    quickPopoverVisible: Boolean,
    glassSampleSource: ViewGroup?,
    isEpubMode: Boolean,
    onFoldedChange: (Boolean) -> Unit,
    onInteraction: () -> Unit,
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
    onCycleTimer: () -> Unit,
    bottomMarginDp: Dp = 26.dp,
    readerLocalMaterialHost:ReaderLocalMaterialHost?=null
) {
    // The entire local overlay chooses one source path at entry. A later
    // temporary page change cannot start a generic second capture engine.
    val routeMaterialHost=remember(readerLocalMaterialHost,glassSampleSource) {
        readerLocalMaterialHost?.takeIf{it.source===glassSampleSource&&it.eligibleRoute()}
    }
    val effectMode = AppConfig.bottomBarEffectMode
    val glassActive = capsuleLiveGlassAllowed(
        designEnabled = rememberUiDesignSettings().glass,
        blurStrength = rememberUiGlassBlurStrength(),
        rendererPolicyAllowed = canUseLiquidGlass(AppConfig.isEInkMode, isEpubMode, glassSampleSource, effectMode),
        requestedOpacity = rememberUiReaderGlassOpacity()
    )
    val palette = rememberCapsulePalette(
        readerBgArgb = readerBgArgb,
        primaryTone = primaryTone,
        glassActive = glassActive
    )
    var overlayCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayCoords = it }
    ) {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val capsuleWidthPx = with(density) { style.widthDp.dp.toPx() }
        val capsuleHeightPx = with(density) { ReadAloudCapsuleLogic.CAPSULE_HEIGHT_DP.dp.toPx() }
        val bubbleSizePx = with(density) { ReadAloudCapsuleLogic.BUBBLE_SIZE_DP.dp.toPx() }
        val bubbleTuckPx = with(density) { ReadAloudCapsuleLogic.BUBBLE_EDGE_TUCK_DP.dp.toPx() }
        val edgePushThresholdPx = with(density) { ReadAloudCapsuleLogic.EDGE_FOLD_PUSH_THRESHOLD_DP.dp.toPx() }
        val edgeOverdragPx = with(density) { ReadAloudCapsuleLogic.EDGE_OVERDRAG_DP.dp.toPx() }
        val sideMarginPx = with(density) { 14.dp.toPx() }
        val bottomMarginPx = with(density) { bottomMarginDp.toPx() }
        val avoidGapPx = with(density) { 12.dp.toPx() }
        val safeInsets = WindowInsets.safeDrawing
        val safeLeft = safeInsets.getLeft(density, layoutDirection).toFloat()
        val safeRight = safeInsets.getRight(density, layoutDirection).toFloat()
        val safeTop = safeInsets.getTop(density).toFloat()
        val safeBottom = safeInsets.getBottom(density).toFloat()

        val expandedBounds = ReadAloudFloatingWindowLayout.bounds(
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
        val minY = expandedBounds.minY.toFloat()
        val maxY = expandedBounds.maxY.toFloat()

        val bubbleMinX = ReadAloudCapsuleLogic.resolveFoldedBubbleX(
            side = 0,
            screenWidthPx = widthPx,
            insetLeftPx = safeLeft,
            insetRightPx = safeRight,
            bubbleWidthPx = bubbleSizePx,
            tuckPx = bubbleTuckPx
        )
        val bubbleMaxX = ReadAloudCapsuleLogic.resolveFoldedBubbleX(
            side = 1,
            screenWidthPx = widthPx,
            insetLeftPx = safeLeft,
            insetRightPx = safeRight,
            bubbleWidthPx = bubbleSizePx,
            tuckPx = bubbleTuckPx
        ).coerceAtLeast(bubbleMinX)
        val bubbleBounds = ReadAloudFloatingWindowBounds(
            minX = bubbleMinX.roundToInt(),
            maxX = bubbleMaxX.roundToInt(),
            minY = expandedBounds.minY,
            maxY = expandedBounds.maxY
        )

        var dragging by remember { mutableStateOf(false) }
        var dragX by remember {
            mutableFloatStateOf(
                if (folded) {
                    ReadAloudCapsuleLogic.resolveFoldedBubbleX(
                        side = side,
                        screenWidthPx = widthPx,
                        insetLeftPx = safeLeft,
                        insetRightPx = safeRight,
                        bubbleWidthPx = bubbleSizePx,
                        tuckPx = bubbleTuckPx
                    )
                } else {
                    ReadAloudFloatingWindowLayout.xForSide(side, expandedBounds).toFloat()
                }
            )
        }
        var dragY by remember {
            mutableFloatStateOf(ReadAloudFloatingWindowLayout.yForPercent(yPercent, expandedBounds).toFloat())
        }

        val anchoredExpandedX = ReadAloudFloatingWindowLayout.xForSide(side, expandedBounds).toFloat()
        val anchoredExpandedY = ReadAloudFloatingWindowLayout.yForPercent(yPercent, expandedBounds).toFloat()
        val anchoredFoldedX = ReadAloudCapsuleLogic.resolveFoldedBubbleX(
            side = side,
            screenWidthPx = widthPx,
            insetLeftPx = safeLeft,
            insetRightPx = safeRight,
            bubbleWidthPx = bubbleSizePx,
            tuckPx = bubbleTuckPx
        )
        val avoidedExpandedY = ReadAloudCapsuleLogic.resolveAvoidedY(
            baseX = if (folded) anchoredFoldedX else anchoredExpandedX,
            baseY = anchoredExpandedY,
            capsuleWidthPx = if (folded) bubbleSizePx else capsuleWidthPx,
            capsuleHeightPx = capsuleHeightPx,
            minY = minY,
            maxY = maxY,
            avoidGapPx = avoidGapPx,
            avoidBounds = FloatBounds.fromRectF(state.readMenuAvoidBounds)
        )
        val anchoredFoldedY = ReadAloudCapsuleLogic.resolveFoldedBubbleY(
            capsuleY = avoidedExpandedY,
            capsuleHeightPx = capsuleHeightPx,
            bubbleHeightPx = bubbleSizePx
        )

        val expandedDragMinX = safeLeft - edgeOverdragPx
        val expandedDragMaxX = (widthPx - safeRight - capsuleWidthPx + edgeOverdragPx)
            .coerceAtLeast(expandedDragMinX)

        val targetX = when {
            dragging && folded -> dragX.coerceIn(bubbleMinX, bubbleMaxX)
            dragging -> dragX.coerceIn(expandedDragMinX, expandedDragMaxX)
            folded -> anchoredFoldedX
            else -> anchoredExpandedX
        }
        val targetY = when {
            dragging -> dragY.coerceIn(minY, maxY)
            folded -> anchoredFoldedY
            else -> avoidedExpandedY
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

        val morphSpec = spring<Dp>(dampingRatio = 0.76f, stiffness = 420f)
        val shellWidth by animateDpAsState(
            targetValue = if (folded) ReadAloudCapsuleLogic.BUBBLE_SIZE_DP.dp else style.widthDp.dp,
            animationSpec = if (palette.eInk) tween(0) else morphSpec,
            label = "inReaderShellWidth"
        )
        val shellHeight by animateDpAsState(
            targetValue = if (folded) ReadAloudCapsuleLogic.BUBBLE_SIZE_DP.dp else ReadAloudCapsuleLogic.CAPSULE_HEIGHT_DP.dp,
            animationSpec = if (palette.eInk) tween(0) else morphSpec,
            label = "inReaderShellHeight"
        )
        val targetShellCorner = if (folded) {
            if (state.playing) {
                ReadAloudCapsuleLogic.BUBBLE_PLAYING_RADIUS_DP.dp
            } else {
                ReadAloudCapsuleLogic.BUBBLE_PAUSED_RADIUS_DP.dp
            }
        } else {
            ReadAloudCapsuleLogic.CAPSULE_RADIUS_DP.dp
        }
        val shellCorner by animateDpAsState(
            targetValue = targetShellCorner,
            animationSpec = if (palette.eInk) tween(0) else morphSpec,
            label = "inReaderShellCorner"
        )
        val expandedContentAlpha by animateFloatAsState(
            targetValue = if (folded) 0f else 1f,
            animationSpec = tween(if (palette.eInk) 0 else if (folded) 100 else 180),
            label = "inReaderExpandedAlpha"
        )
        val bubbleContentAlpha by animateFloatAsState(
            targetValue = if (folded) 1f else 0f,
            animationSpec = tween(if (palette.eInk) 0 else if (folded) 180 else 90),
            label = "inReaderBubbleAlpha"
        )

        val latestRenderedX by rememberUpdatedState(renderedX)
        val latestRenderedY by rememberUpdatedState(renderedY)
        val latestExpandedBounds by rememberUpdatedState(expandedBounds)
        val latestBubbleBounds by rememberUpdatedState(bubbleBounds)
        val latestFolded by rememberUpdatedState(folded)
        val latestOverlayCoords by rememberUpdatedState(overlayCoords)

        LaunchedEffect(style, quickPopoverVisible, folded) {
            if ((style != ReadAloudCapsuleStyle.B1_COMPACT_4 || folded) && quickPopoverVisible) {
                onDismissQuickPopover()
            }
        }
        val showPopover = !folded && quickPopoverVisible && style == ReadAloudCapsuleStyle.B1_COMPACT_4
        // Auto-fold to edge bubble after idle when expanded and quick popover is closed.
        LaunchedEffect(autoFold, folded, dragging, showPopover, state.foregroundActive, interactionVersion) {
            if (autoFold && !folded && !dragging && !showPopover && state.foregroundActive) {
                delay(ReadAloudCapsuleLogic.IDLE_FOLD_MILLIS)
                onFoldedChange(true)
            }
        }
        // Avoid stale popover bounds during enter/exit animation or when hidden.
        LaunchedEffect(showPopover) {
            if (!showPopover) {
                onPopoverBounds(RectF())
            }
        }

        // Quick-control popover positioned right above capsule (or flipped below if tight at top)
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
        val popoverPositionKey = placement.x.roundToInt() * 31 + placement.y.roundToInt()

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
                positionKey = popoverPositionKey,
                readerLocalMaterialHost = routeMaterialHost,
                onPrevParagraph = {
                    onInteraction()
                    onPrevParagraph()
                },
                onNextParagraph = {
                    onInteraction()
                    onNextParagraph()
                },
                onOpenSettings = {
                    onDismissQuickPopover()
                    onOpenSettings()
                },
                onStepSpeechRate = { delta ->
                    onInteraction()
                    onStepSpeechRate(delta)
                },
                onCycleTimer = {
                    onInteraction()
                    onCycleTimer()
                },
                modifier = Modifier.onGloballyPositioned { coords ->
                    val h = coords.size.height.toFloat()
                    if (h > 0f) {
                        popoverHeightPx = h
                    }
                    onPopoverBounds(resolveBoundsInOverlay(latestOverlayCoords, coords))
                }
            )
        }

        val buttonSize = ReadAloudCapsuleLogic.CAPSULE_BUTTON_SIZE_DP.dp
        val buttonMorphSpec = spring<Dp>(dampingRatio = 0.65f, stiffness = 420f)
        val playCorner by animateDpAsState(
            targetValue = if (state.playing) 12.dp else 18.dp,
            animationSpec = if (palette.eInk) tween(0) else buttonMorphSpec,
            label = "inReaderPlayCorner"
        )
        val quickCorner by animateDpAsState(
            targetValue = if (showPopover) 12.dp else 18.dp,
            animationSpec = if (palette.eInk) tween(0) else buttonMorphSpec,
            label = "inReaderQuickCorner"
        )
        val playBg by animateColorAsState(
            targetValue = if (state.playing) palette.primaryPlayingFill else palette.primaryPausedFill,
            animationSpec = tween(if (palette.eInk) 0 else 200),
            label = "inReaderPlayBg"
        )
        val playFg by animateColorAsState(
            targetValue = if (state.playing) palette.primaryPlayingContent else palette.primaryPausedContent,
            animationSpec = tween(if (palette.eInk) 0 else 200),
            label = "inReaderPlayFg"
        )
        val quickBg by animateColorAsState(
            targetValue = if (showPopover) palette.activeQuickFill else palette.secondaryFill,
            animationSpec = tween(if (palette.eInk) 0 else 200),
            label = "inReaderQuickBg"
        )
        val quickFg by animateColorAsState(
            targetValue = if (showPopover) palette.activeQuickContent else palette.secondaryContent,
            animationSpec = tween(if (palette.eInk) 0 else 200),
            label = "inReaderQuickFg"
        )

        CapsuleGlassShell(
            palette = palette,
            cornerRadius = shellCorner,
            glassSampleSource = glassSampleSource,
            isEpubMode = isEpubMode,
            positionKey = positionKey,
            readerLocalMaterialHost = routeMaterialHost,
            readerRegion = ReaderRouteMaterialRegion.CAPSULE,
            modifier = Modifier
                .offset { IntOffset(renderedX.roundToInt(), renderedY.roundToInt()) }
                .width(shellWidth)
                .height(shellHeight)
                .onGloballyPositioned { coords ->
                    onCapsuleBounds(resolveBoundsInOverlay(latestOverlayCoords, coords))
                }
                .pointerInput(
                    style,
                    expandedBounds.minX,
                    expandedBounds.maxX,
                    expandedBounds.minY,
                    expandedBounds.maxY,
                    bubbleBounds.minX,
                    bubbleBounds.maxX
                ) {
                    detectDragGestures(
                        onDragStart = {
                            onDismissQuickPopover()
                            dragX = latestRenderedX
                            dragY = latestRenderedY
                            dragging = true
                        },
                        onDragEnd = {
                            val currentExpandedBounds = latestExpandedBounds
                            val currentBubbleBounds = latestBubbleBounds
                            val wasFolded = latestFolded
                            if (wasFolded) {
                                val snappedSide = ReadAloudFloatingWindowLayout.sideForX(
                                    dragX.roundToInt(),
                                    currentBubbleBounds
                                )
                                val capsuleEquivalentY = dragY - (capsuleHeightPx - bubbleSizePx) / 2f
                                val savedPercent = ReadAloudFloatingWindowLayout.percentForY(
                                    capsuleEquivalentY.roundToInt(),
                                    currentExpandedBounds
                                )
                                dragging = false
                                onPersistPosition(snappedSide, savedPercent)
                            } else {
                                val snappedSide = ReadAloudFloatingWindowLayout.sideForX(
                                    dragX.roundToInt(),
                                    currentExpandedBounds
                                )
                                val savedPercent = ReadAloudFloatingWindowLayout.percentForY(
                                    dragY.roundToInt(),
                                    currentExpandedBounds
                                )
                                val pushedToEdge = ReadAloudCapsuleLogic.shouldFoldOnDragRelease(
                                    dragX = dragX,
                                    minX = currentExpandedBounds.minX.toFloat(),
                                    maxX = currentExpandedBounds.maxX.toFloat(),
                                    pushThresholdPx = edgePushThresholdPx
                                )
                                dragging = false
                                onPersistPosition(snappedSide, savedPercent)
                                if (pushedToEdge) {
                                    onFoldedChange(true)
                                } else {
                                    onInteraction()
                                }
                            }
                        },
                        onDragCancel = {
                            val currentExpandedBounds = latestExpandedBounds
                            val currentBubbleBounds = latestBubbleBounds
                            val wasFolded = latestFolded
                            val snappedSide = ReadAloudFloatingWindowLayout.sideForX(
                                dragX.roundToInt(),
                                if (wasFolded) currentBubbleBounds else currentExpandedBounds
                            )
                            val yBase = if (wasFolded) {
                                dragY - (capsuleHeightPx - bubbleSizePx) / 2f
                            } else {
                                dragY
                            }
                            val savedPercent = ReadAloudFloatingWindowLayout.percentForY(
                                yBase.roundToInt(),
                                currentExpandedBounds
                            )
                            dragging = false
                            onPersistPosition(snappedSide, savedPercent)
                            if (!wasFolded) {
                                onInteraction()
                            }
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        if (latestFolded) {
                            dragX = (dragX + dragAmount.x).coerceIn(bubbleMinX, bubbleMaxX)
                            dragY = (dragY + dragAmount.y).coerceIn(minY, maxY)
                        } else {
                            dragX = (dragX + dragAmount.x).coerceIn(expandedDragMinX, expandedDragMaxX)
                            dragY = (dragY + dragAmount.y).coerceIn(minY, maxY)
                        }
                    }
                }
        ) {
            if (!folded || expandedContentAlpha > 0.02f) {
                Row(
                    modifier = Modifier
                        .align(if (side == 1) Alignment.CenterEnd else Alignment.CenterStart)
                        .requiredWidth(style.widthDp.dp)
                        .height(ReadAloudCapsuleLogic.CAPSULE_HEIGHT_DP.dp)
                        .graphicsLayer { alpha = expandedContentAlpha }
                        .padding(horizontal = ReadAloudCapsuleLogic.CAPSULE_HORIZONTAL_PADDING_DP.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                ) {
                    CapsuleCoverButton(
                        coverUrl = state.coverUrl,
                        bookName = state.bookName,
                        author = state.author,
                        sourceOrigin = state.sourceOrigin,
                        coverForcePath = state.coverForcePath,
                        coverAllowNameOverlay = state.coverAllowNameOverlay,
                        previewCover = false,
                        playing = state.playing,
                        eInk = palette.eInk,
                        palette = palette,
                        onClick = {
                            if (!folded) {
                                onDismissQuickPopover()
                                onExpand()
                            }
                        },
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
                    val playBorder = if (palette.eInk && !state.playing) {
                        BorderStroke(1.dp, Color.Black)
                    } else {
                        null
                    }
                    Surface(
                        onClick = {
                            if (!folded) {
                                onInteraction()
                                onPlayPause()
                            }
                        },
                        enabled = !folded,
                        modifier = Modifier.size(buttonSize),
                        shape = RoundedCornerShape(playCorner),
                        color = playBg,
                        border = playBorder
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.playbackBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 1.8.dp,
                                    color = playFg,
                                    trackColor = playFg.copy(alpha = 0.22f)
                                )
                            } else {
                                Icon(
                                    painter = painterResource(
                                        if (state.playing) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp
                                    ),
                                    contentDescription = if (state.playing) "暂停朗读" else "继续朗读",
                                    tint = playFg,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                    val secondaryBorder = if (palette.eInk) {
                        BorderStroke(1.dp, Color.Black.copy(alpha = 0.65f))
                    } else {
                        null
                    }
                    Surface(
                        onClick = {
                            if (!folded) {
                                onDismissQuickPopover()
                                onStop()
                            }
                        },
                        enabled = !folded,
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
                        val quickBorder = if (palette.eInk && !showPopover) {
                            BorderStroke(1.dp, Color.Black.copy(alpha = 0.65f))
                        } else {
                            null
                        }
                        Surface(
                            onClick = {
                                if (!folded) {
                                    onInteraction()
                                    onToggleQuickPopover()
                                }
                            },
                            enabled = !folded,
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
            if (folded || bubbleContentAlpha > 0.02f) {
                ReadAloudEdgeBubbleBadge(
                    palette = palette,
                    playing = state.playing,
                    playbackBusy = state.playbackBusy,
                    side = side,
                    coverUrl = state.coverUrl,
                    bookName = state.bookName,
                    author = state.author,
                    sourceOrigin = state.sourceOrigin,
                    coverForcePath = state.coverForcePath,
                    coverAllowNameOverlay = state.coverAllowNameOverlay,
                    onClick = {
                        if (folded) {
                            onFoldedChange(false)
                        }
                    },
                    modifier = Modifier.graphicsLayer { alpha = bubbleContentAlpha }
                )
            }
        }
    }
}
