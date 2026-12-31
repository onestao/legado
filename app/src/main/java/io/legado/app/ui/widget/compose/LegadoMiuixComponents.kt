package io.legado.app.ui.widget.compose

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material3.Text
import io.legado.app.R
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import io.legado.app.ui.widget.compose.menuicon.rememberPackagedMenuIcon
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.IconButton as MiuixNativeIconButton
import top.yukonga.miuix.kmp.basic.RadioButton as MiuixNativeRadioButton
import top.yukonga.miuix.kmp.basic.RadioButtonDefaults as MiuixNativeRadioButtonDefaults
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.SliderDefaults as MiuixSliderDefaults
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.SwitchDefaults as MiuixSwitchDefaults

private const val MIUIX_PANEL_ANIMATION_MS = 160
private const val MIUIX_PANEL_DISMISS_MS = MIUIX_PANEL_ANIMATION_MS + 20L

@Immutable
data class LegadoMiuixPalette(
    val accent: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val danger: Color,
    val onAccent: Color = readableForeground(accent, Color.White),
    val panelRadius: Dp? = null,
    val actionRadius: Dp? = null
)

fun AppDialogStyle.toMiuixPalette(): LegadoMiuixPalette {
    return LegadoMiuixPalette(
        accent = accent,
        surface = surface,
        surfaceVariant = fieldSurface,
        primaryText = primaryText,
        secondaryText = secondaryText,
        danger = danger,
        onAccent = onAccent,
        panelRadius = panelRadius,
        actionRadius = actionRadius
    )
}

@Composable
fun LegadoResourceIcon(
    iconName: String,
    modifier: Modifier = Modifier,
    resType: String = "mipmap",
    size: Dp = 24.dp,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resId = remember(context, configuration, iconName, resType) {
        context.resources.getIdentifier(iconName, resType, context.packageName)
    }
    val icon = rememberPackagedMenuIcon(resId, enabled = enabled) ?: return
    MenuIconView(icon = icon, modifier = modifier, size = size, enabled = enabled)
}

@Composable
private fun canUseRealMiuix(): Boolean = appUsesMiuix()

/** Native icon-only action with full effective target; caller supplies accessible label/icon. */
@Composable
fun AppNativeIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val target = modifier.size(AppSettingDensity.MinTouch)
    if (appUsesMiuix()) {
        MiuixNativeIconButton(onClick = onClick, modifier = target, enabled = enabled,
            backgroundColor = Color.Transparent, minWidth = AppSettingDensity.MinTouch,
            minHeight = AppSettingDensity.MinTouch, content = content)
    } else {
        IconButton(onClick = onClick, modifier = target, enabled = enabled, content = content)
    }
}

@Composable
fun LegadoMiuixCard(
    modifier: Modifier = Modifier,
    color: Color,
    contentColor: Color,
    cornerRadius: Dp,
    insidePadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    if (canUseRealMiuix()) {
        MiuixCard(
            modifier = modifier,
            cornerRadius = cornerRadius,
            insideMargin = insidePadding,
            colors = MiuixCardDefaults.defaultColors(
                color = color,
                contentColor = contentColor
            ),
            content = content
        )
        return
    }
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        colors = CardDefaults.cardColors(containerColor = color, contentColor = contentColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(insidePadding), content = content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LegadoMiuixActionButton(
    text: String,
    palette: LegadoMiuixPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    cornerRadius: Dp? = null,
    minWidth: Dp = 76.dp,
    minHeight: Dp = 40.dp,
    insidePadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
) {
    val resolvedCornerRadius = cornerRadius ?: palette.actionRadius ?: LocalContext.current.composeActionRadius()
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val effectiveMinHeight = minHeight.coerceAtLeast((40f * fontScale).dp)
    val background = when {
        primary -> palette.accent
        danger -> palette.danger.copy(alpha = 0.13f)
        else -> palette.surfaceVariant
    }
    val content = when {
        primary -> palette.onAccent
        danger -> palette.danger
        else -> palette.primaryText
    }
    if (canUseRealMiuix()) {
        MiuixButton(
            onClick = onClick,
            modifier = modifier,
            cornerRadius = resolvedCornerRadius,
            minWidth = minWidth,
            minHeight = effectiveMinHeight,
            insideMargin = insidePadding,
            colors = MiuixButtonDefaults.buttonColors(
                color = background,
                disabledColor = background.copy(alpha = 0.46f),
                contentColor = content,
                disabledContentColor = content.copy(alpha = 0.38f)
            )
        ) {
            Text(
                text = text,
                color = content,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }
    // Use the genuine expressive shape-morphing button in this mode. The existing
    // palette and caller sizes are retained; callbacks and screen structure do not change.
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minWidth = minWidth, minHeight = effectiveMinHeight),
        shapes = ButtonDefaults.shapes(
            shape = RoundedCornerShape(resolvedCornerRadius),
            pressedShape = RoundedCornerShape((resolvedCornerRadius * 0.65f).coerceAtLeast(0.dp))
        ),
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = content),
        contentPadding = insidePadding
    ) {
        Text(
            text = text,
            color = content,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun LegadoMiuixSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    if (canUseRealMiuix()) {
        MiuixSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = modifier,
            colors = MiuixSwitchDefaults.switchColors(
                checkedThumbColor = palette.onAccent,
                uncheckedThumbColor = palette.secondaryText.copy(alpha = 0.72f),
                disabledCheckedThumbColor = palette.onAccent.copy(alpha = 0.42f),
                disabledUncheckedThumbColor = palette.secondaryText.copy(alpha = 0.32f),
                checkedTrackColor = palette.accent,
                uncheckedTrackColor = palette.surfaceVariant,
                disabledCheckedTrackColor = palette.accent.copy(alpha = 0.24f),
                disabledUncheckedTrackColor = palette.surfaceVariant.copy(alpha = 0.46f)
            )
        )
        return
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = palette.onAccent,
            uncheckedThumbColor = palette.secondaryText.copy(alpha = 0.72f),
            disabledCheckedThumbColor = palette.onAccent.copy(alpha = 0.42f),
            disabledUncheckedThumbColor = palette.secondaryText.copy(alpha = 0.32f),
            checkedTrackColor = palette.accent,
            uncheckedTrackColor = palette.surfaceVariant,
            disabledCheckedTrackColor = palette.accent.copy(alpha = 0.24f),
            disabledUncheckedTrackColor = palette.surfaceVariant.copy(alpha = 0.46f)
        )
    )
}

@Composable
fun LegadoMiuixSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null
) {
    if (canUseRealMiuix()) {
        val accessibleModifier = if (enabled && onValueChangeFinished != null &&
            valueRange.endInclusive > valueRange.start) Modifier.semantics {
            setProgress { requested ->
                val clamped = requested.coerceIn(valueRange)
                val intervals = steps + 1
                val next = if (steps > 0) {
                    val fraction = (clamped - valueRange.start) / (valueRange.endInclusive - valueRange.start)
                    valueRange.start + (fraction * intervals).roundToInt() *
                        (valueRange.endInclusive - valueRange.start) / intervals
                } else clamped
                if (next == value.coerceIn(valueRange)) false else {
                    onValueChange(next)
                    onValueChangeFinished()
                    true
                }
            }
        } else Modifier
        MiuixSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = modifier.fillMaxWidth().then(accessibleModifier),
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = MiuixSliderDefaults.sliderColors(
                foregroundColor = palette.accent,
                disabledForegroundColor = palette.accent.copy(alpha = 0.28f),
                backgroundColor = palette.surfaceVariant,
                disabledBackgroundColor = palette.surfaceVariant.copy(alpha = 0.44f),
                thumbColor = palette.onAccent,
                disabledThumbColor = palette.onAccent.copy(alpha = 0.42f),
                keyPointColor = palette.secondaryText.copy(alpha = 0.32f),
                keyPointForegroundColor = palette.onAccent.copy(alpha = 0.68f)
            )
        )
        return
    }
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier.fillMaxWidth(),
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        colors = SliderDefaults.colors(
            activeTrackColor = palette.accent,
            inactiveTrackColor = palette.surfaceVariant,
            thumbColor = palette.onAccent,
            activeTickColor = palette.onAccent.copy(alpha = 0.72f),
            inactiveTickColor = palette.secondaryText.copy(alpha = 0.32f),
            disabledActiveTrackColor = palette.accent.copy(alpha = 0.28f),
            disabledInactiveTrackColor = palette.surfaceVariant.copy(alpha = 0.44f),
            disabledThumbColor = palette.onAccent.copy(alpha = 0.42f),
            disabledActiveTickColor = palette.onAccent.copy(alpha = 0.34f),
            disabledInactiveTickColor = palette.secondaryText.copy(alpha = 0.18f)
        )
    )
}

@Composable
fun AppThemedStepperSlider(
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    step: Int = 1,
    trackHeight: Dp = 34.dp,
    thumbSize: Dp = 26.dp,
    endpointWidth: Dp = 30.dp,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val density = LocalDensity.current
    val safeStep = step.coerceAtLeast(1)
    val clampedValue = value.coerceIn(range)
    val rangeSize = (range.last - range.first).coerceAtLeast(1)
    val fraction = ((clampedValue - range.first).toFloat() / rangeSize).coerceIn(0f, 1f)
    val latestValue by rememberUpdatedState(clampedValue)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val endpointWidthPx = with(density) { endpointWidth.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(trackHeight)
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val thumbSizePx = with(density) { thumbSize.toPx() }
        val centerStartPx = (heightPx / 2f).coerceAtMost(widthPx / 2f)
        val centerEndPx = (widthPx - heightPx / 2f).coerceAtLeast(centerStartPx)
        val usablePx = (centerEndPx - centerStartPx).coerceAtLeast(1f)
        val thumbOffsetPx = (
            centerStartPx + usablePx * fraction - thumbSizePx / 2f
            ).roundToInt()

        Surface(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(range, safeStep, enabled) {
                    if (!enabled) {
                        return@pointerInput
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val width = size.width.toFloat()
                        val centerStart = (size.height / 2f).coerceAtMost(width / 2f)
                        val centerEnd = (width - size.height / 2f).coerceAtLeast(centerStart)
                        val usable = (centerEnd - centerStart).coerceAtLeast(1f)
                        val touchSlop = viewConfiguration.touchSlop
                        var currentValue = latestValue
                        var didChange = false
                        var totalX = 0f
                        var totalY = 0f
                        var dragging = false

                        fun steppedValue(rawValue: Float, atStart: Boolean, atEnd: Boolean): Int {
                            if (atStart) return range.first
                            if (atEnd) return range.last
                            val stepped = range.first + (
                                (rawValue - range.first) / safeStep
                                ).roundToInt() * safeStep
                            return stepped.coerceIn(range)
                        }

                        fun valueForPosition(x: Float): Int {
                            val clamped = x.coerceIn(centerStart, centerEnd)
                            val atStart = clamped <= centerStart
                            val atEnd = clamped >= centerEnd
                            val rawValue = range.first + ((clamped - centerStart) / usable) *
                                (range.last - range.first)
                            return steppedValue(rawValue, atStart = atStart, atEnd = atEnd)
                        }

                        fun applyValue(value: Int) {
                            val next = value.coerceIn(range)
                            if (next != currentValue) {
                                currentValue = next
                                didChange = true
                                latestOnValueChange(next)
                            }
                        }

                        fun applyPosition(x: Float) {
                            applyValue(valueForPosition(x))
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.positionChange()
                            totalX += delta.x
                            totalY += delta.y
                            if (!dragging && abs(totalX) > touchSlop && abs(totalX) > abs(totalY)) {
                                dragging = true
                            }
                            if (dragging) {
                                applyPosition(change.position.x)
                                change.consume()
                            }
                        }

                        if (!dragging) {
                            when {
                                down.position.x <= endpointWidthPx -> {
                                    applyValue((currentValue - safeStep).coerceIn(range))
                                }

                                down.position.x >= size.width - endpointWidthPx -> {
                                    applyValue((currentValue + safeStep).coerceIn(range))
                                }

                                else -> applyPosition(down.position.x)
                            }
                        }

                        if (didChange) {
                            latestOnValueChangeFinished?.invoke()
                        }
                    }
                },
            shape = CircleShape,
            color = if (enabled) {
                palette.surfaceVariant
            } else {
                palette.surfaceVariant.copy(alpha = 0.46f)
            },
            contentColor = palette.primaryText,
            tonalElevation = 0.dp,
            shadowElevation = if (enabled) 1.dp else 0.dp
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StepperEndpointText(
                        text = "-",
                        enabled = enabled && clampedValue > range.first,
                        palette = palette,
                        modifier = Modifier.width(endpointWidth)
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    StepperEndpointText(
                        text = "+",
                        enabled = enabled && clampedValue < range.last,
                        palette = palette,
                        modifier = Modifier.width(endpointWidth)
                    )
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(thumbOffsetPx, 0) }
                        .size(thumbSize),
                    shape = CircleShape,
                    color = if (enabled) palette.surface else palette.surface.copy(alpha = 0.62f),
                    contentColor = palette.primaryText,
                    tonalElevation = 0.dp,
                    shadowElevation = if (enabled) 3.dp else 0.dp
                ) {}
            }
        }
    }
}

@Composable
private fun StepperEndpointText(
    text: String,
    enabled: Boolean,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) palette.accent else palette.secondaryText.copy(alpha = 0.36f),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun LegadoMiuixFloatingPanel(
    visible: Boolean,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    width: Dp = 304.dp,
    cornerRadius: Dp? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val resolvedCornerRadius = cornerRadius ?: palette.panelRadius ?: LocalContext.current.composePanelRadius()
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (AppConfig.isEInkMode) snap() else tween(durationMillis = MIUIX_PANEL_ANIMATION_MS),
        label = "legadoNativeFloatingPanel"
    )
    val panelModifier = modifier.width(width).graphicsLayer {
        alpha = progress
        scaleX = 0.96f + 0.04f * progress
        scaleY = 0.96f + 0.04f * progress
        translationY = (1f - progress) * 12f
    }
    // Keep the existing safe Popup/host; native Miuix WindowDialog uses a different
    // NavigationEvent owner path and was observed crashing with this Activity stack.
    if (canUseRealMiuix()) {
        MiuixCard(modifier = panelModifier.shadow(if (AppConfig.isEInkMode) 0.dp else 12.dp,
            RoundedCornerShape(resolvedCornerRadius), clip = false),
            cornerRadius = resolvedCornerRadius, insideMargin = contentPadding,
            colors = MiuixCardDefaults.defaultColors(color = palette.surface, contentColor = palette.primaryText),
            content = content)
    } else {
        Surface(modifier = panelModifier, shape = RoundedCornerShape(resolvedCornerRadius),
            color = palette.surface, contentColor = palette.primaryText, tonalElevation = 0.dp,
            shadowElevation = if (AppConfig.isEInkMode) 0.dp else 12.dp) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun LegadoMiuixChoiceRow(
    text: String,
    selected: Boolean,
    palette: LegadoMiuixPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    minHeight: Dp = 40.dp,
    compact: Boolean = false,
    showSelectedMark: Boolean = true,
    enabled: Boolean = true,
    leadingIconName: String? = null,
    textAlign: TextAlign = TextAlign.Center
) {
    val actionRadius = palette.actionRadius ?: LocalContext.current.composeActionRadius()
    val miuix = canUseRealMiuix()
    val contentAlpha = if (enabled) 1f else 0.42f
    val target = maxOf(minHeight, AppSettingDensity.MinTouch)
    val container = if (selected) palette.accent.copy(alpha = if (miuix) .12f else .08f)
        .compositeOver(palette.surface) else palette.surface
    val primary = readableForeground(container, if (selected) palette.accent else palette.primaryText)
    val detail = readableForeground(container, palette.secondaryText)
    val color = primary.copy(alpha = contentAlpha)
    // Miuix clickable Card puts OnClick on an inner Column while its outer
    // BasicCard explicitly does not merge descendants. Put selected semantics
    // and the sole action on the very same full-size row for radio choices.
    val miuixRadioChoice = miuix && showSelectedMark
    val rowModifier = modifier.fillMaxWidth().heightIn(min = target)
        .then(if (showSelectedMark && !miuixRadioChoice) Modifier.semantics {
            this.selected = selected
            role = Role.RadioButton
        } else Modifier)
    val rowContent: @Composable () -> Unit = {
        val rowAction = when {
            miuixRadioChoice && enabled -> Modifier.selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
                interactionSource = null,
                indication = null
            )
            miuixRadioChoice -> Modifier.semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.RadioButton
                disabled()
            }
            // The passive Miuix card does not merge descendants. A disabled
            // ordinary menu row must expose its label and Disabled on the
            // same actual accessibility node, without any click action.
            miuix && !enabled -> Modifier.semantics(mergeDescendants = true) {
                disabled()
            }
            else -> Modifier
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = target)
                .then(rowAction)
                .padding(horizontal = if (compact) 11.dp else 13.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leadingIconName?.let { iconName ->
                LegadoResourceIcon(iconName = iconName, size = if (compact) 24.dp else 32.dp,
                    enabled = enabled)
                Spacer(modifier = Modifier.width(if (compact) 9.dp else 12.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = when (textAlign) {
                    TextAlign.Start, TextAlign.Left -> Alignment.Start
                    TextAlign.End, TextAlign.Right -> Alignment.End
                    else -> Alignment.CenterHorizontally
                }
            ) {
                Text(text = text, color = color, textAlign = textAlign,
                    modifier = Modifier.fillMaxWidth(),
                    style = if (miuix) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                description?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(text = it, color = detail.copy(alpha = contentAlpha),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (LocalDensity.current.fontScale > 1.2f) 2 else 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            if (showSelectedMark) {
                Spacer(Modifier.width(10.dp))
                // Display-only native marks: the whole native row is the single action.
                if (miuix) {
                    MiuixNativeRadioButton(selected = selected, onClick = null, enabled = enabled,
                        colors = MiuixNativeRadioButtonDefaults.radioButtonColors(
                            selectedColor = palette.accent, disabledSelectedColor = palette.accent.copy(alpha = .42f)))
                } else {
                    RadioButton(selected = selected, onClick = null, enabled = enabled,
                        colors = RadioButtonDefaults.colors(selectedColor = palette.accent,
                            unselectedColor = primary, disabledSelectedColor = palette.accent.copy(alpha = .42f)))
                }
            }
        }
    }
    if (miuix) {
        val cardColors = MiuixCardDefaults.defaultColors(color = container, contentColor = color)
        if (miuixRadioChoice) {
            // Passive native Card: only its selectable content row owns input.
            MiuixCard(modifier = rowModifier, cornerRadius = actionRadius,
                insideMargin = PaddingValues(0.dp), colors = cardColors) { rowContent() }
        } else if (enabled) MiuixCard(modifier = rowModifier, cornerRadius = actionRadius,
            insideMargin = PaddingValues(0.dp), colors = cardColors, onClick = onClick) { rowContent() }
        else MiuixCard(modifier = rowModifier, cornerRadius = actionRadius,
            insideMargin = PaddingValues(0.dp), colors = cardColors) { rowContent() }
    } else if (showSelectedMark) {
        Surface(selected = selected, onClick = onClick, enabled = enabled, modifier = rowModifier,
            shape = RoundedCornerShape(actionRadius), color = container, contentColor = color,
            tonalElevation = 0.dp, shadowElevation = 0.dp, content = rowContent)
    } else {
        Surface(onClick = onClick, enabled = enabled, modifier = rowModifier,
            shape = RoundedCornerShape(actionRadius), color = container, contentColor = color,
            tonalElevation = 0.dp, shadowElevation = 0.dp, content = rowContent)
    }
}

private object LegadoMiuixCenterPopupPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val x = ((windowSize.width - popupContentSize.width) / 2)
            .coerceIn(0, max(0, windowSize.width - popupContentSize.width))
        val y = ((windowSize.height - popupContentSize.height) / 2)
            .coerceIn(0, max(0, windowSize.height - popupContentSize.height))
        return IntOffset(x, y)
    }
}

@Composable
fun <T> LegadoMiuixSelectField(
    label: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    optionDescription: ((T) -> String)? = null,
    onSelected: (T) -> Unit,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    cornerRadius: Dp? = null,
    compact: Boolean = false,
    showSelectedMark: Boolean = true,
    popupTitle: String? = label,
    popupWidth: Dp = 304.dp
) {
    val resolvedCornerRadius = cornerRadius ?: palette.actionRadius ?: LocalContext.current.composeActionRadius()
    var expanded by remember { mutableStateOf(false) }
    var panelVisible by remember { mutableStateOf(false) }
    var transitionVersion by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    fun dismissOptions() {
        val version = ++transitionVersion
        panelVisible = false
        scope.launch {
            delay(MIUIX_PANEL_DISMISS_MS)
            if (transitionVersion == version) {
                expanded = false
            }
        }
    }
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "miuixSelectArrow"
    )
    val labelSpacing = if (compact) 5.dp else 7.dp
    val fieldHorizontalPadding = if (compact) 12.dp else 13.dp
    val fieldVerticalPadding = if (compact) 9.dp else 11.dp
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(labelSpacing)
    ) {
        Text(
            text = label,
            color = palette.secondaryText,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        LegadoMiuixCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    if (expanded) {
                        dismissOptions()
                    } else {
                        transitionVersion++
                        expanded = true
                    }
            },
            color = palette.surface,
            contentColor = palette.primaryText,
            cornerRadius = resolvedCornerRadius,
            insidePadding = PaddingValues(
                horizontal = fieldHorizontalPadding,
                vertical = fieldVerticalPadding
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = optionLabel(selected),
                        color = palette.primaryText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    optionDescription?.invoke(selected)?.takeIf { it.isNotBlank() }?.let {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = it,
                            color = palette.secondaryText,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier.width(30.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_expand_more),
                        contentDescription = null,
                        tint = palette.secondaryText,
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer { rotationZ = arrowRotation }
                    )
                }
            }
        }
    }
    if (expanded) {
        Popup(
            popupPositionProvider = LegadoMiuixCenterPopupPositionProvider,
            onDismissRequest = { dismissOptions() },
            properties = PopupProperties(focusable = true)
        ) {
            LaunchedEffect(Unit) {
                panelVisible = true
            }
            LegadoMiuixFloatingPanel(
                visible = panelVisible,
                palette = palette,
                width = popupWidth,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
            ) {
                popupTitle?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        color = palette.primaryText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    options.forEach { option ->
                        val isSelected = option == selected
                        LegadoMiuixChoiceRow(
                            text = optionLabel(option),
                            selected = isSelected,
                            palette = palette,
                            onClick = {
                                onSelected(option)
                                dismissOptions()
                            },
                            description = optionDescription?.invoke(option),
                            minHeight = if (compact) 38.dp else 42.dp,
                            compact = compact,
                            showSelectedMark = showSelectedMark
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LegadoMiuixSection(
    title: String,
    palette: LegadoMiuixPalette,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    LegadoMiuixCard(
        modifier = modifier.fillMaxWidth(),
        color = palette.surfaceVariant,
        contentColor = palette.primaryText,
        cornerRadius = cornerRadius,
        insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = title,
            color = palette.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        content()
    }
}

@Composable
fun LegadoMiuixActionRow(
    text: String,
    palette: LegadoMiuixPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    danger: Boolean = false,
    cornerRadius: Dp? = null
) {
    val resolvedCornerRadius = cornerRadius ?: palette.actionRadius ?: LocalContext.current.composeActionRadius()
    LegadoMiuixCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = if (danger) palette.danger.copy(alpha = 0.12f) else palette.surfaceVariant,
        contentColor = if (danger) palette.danger else palette.primaryText,
        cornerRadius = resolvedCornerRadius,
        insidePadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Column {
            Text(
                text = text,
                color = if (danger) palette.danger else palette.primaryText,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            description?.takeIf { it.isNotBlank() }?.let {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = it,
                    color = palette.secondaryText,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
