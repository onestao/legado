package io.legado.app.ui.widget.compose

import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.help.config.ThemeConfig
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import kotlin.math.ceil
import kotlin.math.floor
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.lib.theme.toThemeTextColorOrNull
import io.legado.app.utils.ColorUtils
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.shouldRestoreStrictPopupFocus
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox as MiuixCheckbox

@Immutable
data class AppSettingPalette(
    val page: Color,
    val row: Int,
    val rowPressed: Int,
    val divider: Color,
    val bottomBar: Int,
    val bottomBarText: Color,
    val border: Int?,
    val primaryText: Color,
    val secondaryText: Color,
    val accent: Color,
    val danger: Color,
    val disabledText: Color,
    val onAccent: Color,
    val panelRadiusPx: Float,
    val bodyFontFamily: FontFamily,
    val titleFontFamily: FontFamily,
    val themeSignature: String,
    val materialHighlight: Int? = null
)

@Immutable
data class AppManagementPalette(
    val settings: AppSettingPalette,
    val miuix: LegadoMiuixPalette
)

@Immutable
data class AppManagementMenuAction(
    val text: CharSequence,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val danger: Boolean = false,
    val onClick: () -> Unit
)

/** Neutral tonal step for the existing-color M3 fallback; no accent tint at rest. */
internal fun neutralSettingSurface(page: Color, amount: Float): Color {
    val background = page.copy(alpha = 1f)
    val ink = if (background.luminance() > .45f) Color.Black else Color.White
    return ink.copy(alpha = amount.coerceIn(0f, 1f)).compositeOver(background)
}

internal data class OrdinarySettingMaterial(val color: Color, val visible: List<Color>) {
    fun contrast(fg: Color): Float = visible.minOf { bg ->
        val foreground = fg.compositeOver(bg).luminance()
        val background = bg.luminance()
        (maxOf(foreground, background) + .05f) / (minOf(foreground, background) + .05f)
    }

    fun readable(preferred: Color): Color {
        if (contrast(preferred) >= 4.5f) return preferred
        if (contrast(preferred.copy(alpha = 1f)) >= 4.5f) return preferred.copy(alpha = 1f)
        return if (contrast(Color.Black) >= contrast(Color.White)) Color.Black else Color.White
    }
}

internal fun ordinarySettingMaterial(base: Color, page: Color, variableBackdrop: Boolean): OrdinarySettingMaterial {
    val backdrops = if (variableBackdrop) listOf(Color.Black, Color.White)
        else listOf(page.copy(alpha = 1f))
    val requested = (base.alpha * 255f + .5f).toInt().coerceIn(0, 255)
    for (alpha in requested..255) {
        val candidate = base.copy(alpha = alpha / 255f)
        val material = OrdinarySettingMaterial(candidate, backdrops.map { candidate.compositeOver(it) })
        if (maxOf(material.contrast(Color.Black), material.contrast(Color.White)) >= 4.5f) return material
    }
    val opaque = base.copy(alpha = 1f)
    return OrdinarySettingMaterial(opaque, listOf(opaque))
}

@Composable
fun rememberAppSettingPalette(): AppSettingPalette {
    val context = LocalContext.current
    val dialogStyle = rememberAppDialogStyle()
    val themeUiPalette = rememberThemeUiPalette()
    val design = rememberUiDesignSettings()
    val materialEngine = !AppConfig.isEInkMode && design.engine == UiDesignEngine.MATERIAL_EXPRESSIVE
    val page = Color(context.backgroundColor)
    // MD3 reference groups use surfaceContainerLow, not an accented glass swatch.
    // Keep deliberate theme card colors and dynamic/seed surface roles unchanged.
    val rowBaseColor = if (materialEngine && !themeUiPalette.hasCustomCardColor) neutralSettingSurface(page, .045f).toArgb()
        else themeUiPalette.cardColor
    // 文字/强调前景色按实际背景明暗推导，避免随 night 标志产生深底深字/浅底白字
    val customUiText = AppConfig.uiFontColor.toThemeTextColorOrNull()
    val customTitleText = AppConfig.titleFontColor.toThemeTextColorOrNull()
    val rawSecondaryText = if (customUiText != null) {
        ColorUtils.withAlpha(customUiText, 0.72f)
    } else {
        context.secondaryTextColor
    }
    val initialRow = UiCorner.surfaceColor(rowBaseColor)
    // Ordinary cards retain user-selected opacity, but do not acquire a synthetic
    // accent tint when the independent glass permission changes. For a variable
    // wallpaper, raise alpha only enough for one readable neutral foreground.
    val ordinary = remember(context, themeUiPalette.signature, initialRow, page) {
        ordinarySettingMaterial(Color(initialRow), page, ThemeConfig.hasUsableBgImage(context))
    }
    val row = ordinary.color.toArgb()
    val secondaryText = ordinary.readable(Color(rawSecondaryText))
    val rowPressed = Color(context.accentColor).copy(alpha = .08f)
        .compositeOver(ordinary.color).toArgb()
    val divider = if (materialEngine) ordinary.readable(Color(rawSecondaryText)).copy(alpha = .12f)
        else Color(themeUiPalette.dividerColor)
    val bottomBarBase = if (materialEngine && design.colorMode != UiDesignColorMode.EXISTING) {
        themeUiPalette.tabBackgroundColor
    } else if (themeUiPalette.hasCustomCardColor || themeUiPalette.hasCustomMutedColor) {
        themeUiPalette.mutedColor
    } else {
        context.bottomBackground
    }
    val bottomBarText = Color(ColorUtils.readableForeground(customUiText ?: context.primaryTextColor, bottomBarBase))
    val border = UiCorner.panelBorderColor(context)
    val preferredTitle = customTitleText ?: customUiText ?: context.titleTextColor
    val primaryText = ordinary.readable(Color(preferredTitle))
    val accentArgb = ordinary.readable(Color(context.accentColor)).toArgb()
    val accent = Color(accentArgb)
    val onAccent = if (ColorUtils.prefersDarkForeground(accentArgb)) Color.Black else Color.White
    val danger = ordinary.readable(dialogStyle.danger)
    val panelRadiusPx = if (materialEngine) with(LocalDensity.current) {
        AppSettingDensity.MaterialGroupRadius.toPx() * UiCorner.scale()
    } else UiCorner.panelRadius(context)
    return remember(
        page,
        row,
        rowPressed,
        divider,
        bottomBarBase,
        bottomBarText,
        border,
        primaryText,
        secondaryText,
        accent,
        onAccent,
        danger,
        panelRadiusPx,
        dialogStyle.bodyFontFamily,
        dialogStyle.titleFontFamily,
        themeUiPalette.signature
    ) {
        AppSettingPalette(
            page = page,
            row = row,
            rowPressed = rowPressed,
            divider = divider,
            bottomBar = bottomBarBase,
            bottomBarText = bottomBarText,
            border = border,
            primaryText = primaryText,
            secondaryText = secondaryText,
            accent = accent,
            danger = danger,
            disabledText = secondaryText.copy(alpha = 0.48f),
            onAccent = onAccent,
            panelRadiusPx = panelRadiusPx,
            bodyFontFamily = dialogStyle.bodyFontFamily,
            titleFontFamily = dialogStyle.titleFontFamily,
            themeSignature = themeUiPalette.signature,
            materialHighlight = null
        )
    }
}

@Composable
fun rememberAppManagementPalette(): AppManagementPalette {
    val context = LocalContext.current
    val colors = rememberAppSettingPalette()
    val panelRadius = context.composePanelRadius()
    val actionRadius = context.composeActionRadius()
    return remember(colors, panelRadius, actionRadius) {
        AppManagementPalette(
            settings = colors,
            miuix = LegadoMiuixPalette(
                accent = colors.accent,
                surface = colors.page,
                surfaceVariant = Color(colors.row),
                primaryText = colors.primaryText,
                secondaryText = colors.secondaryText,
                danger = colors.danger,
                onAccent = colors.onAccent,
                panelRadius = panelRadius,
                actionRadius = actionRadius
            )
        )
    }
}

@Composable
fun AppManagementLazyColumn(
    palette: AppManagementPalette,
    modifier: Modifier = Modifier,
    state: androidx.compose.foundation.lazy.LazyListState =
        androidx.compose.foundation.lazy.rememberLazyListState(),
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(AppListSpacing.Normal),
    showFastScroller: Boolean = true,
    reserveFastScrollerSpace: Boolean = false,
    content: LazyListScope.() -> Unit
) {
    val fastScrollerSpace = if (showFastScroller && reserveFastScrollerSpace) {
        AppConfig.fastScrollerTouchTargetDp.dp
    } else {
        0.dp
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        LazyColumn(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                // Keep row actions outside the scrollbar's touch target.
                .padding(end = fastScrollerSpace),
            contentPadding = contentPadding,
            verticalArrangement = verticalArrangement,
            content = content
        )
        ComposeLazyListFastScroller(
            state = state,
            enabled = showFastScroller,
            modifier = Modifier.align(Alignment.CenterEnd),
            touchTargetWidth = AppConfig.fastScrollerTouchTargetDp.dp
        )
    }
}

/**
 * Shared native section surface used by ordinary settings and audio groups.
 * The reference HapeLee/legado-with-MD3 SplicedColumnGroup (GPLv3) chooses the
 * native Miuix card or a Material group; user artwork keeps its old drawable.
 * No backdrop capture or static glass tint on ordinary lists.
 */
@Composable
fun AppNativeSectionSurface(
    palette: AppSettingPalette,
    modifier: Modifier = Modifier,
    drawPanelImage: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val radius = with(LocalDensity.current) { palette.panelRadiusPx.toDp() }
    val image = if (drawPanelImage) remember(context, palette.panelRadiusPx, palette.themeSignature) {
        UiCorner.panelImageDrawable(context, palette.panelRadiusPx, alphaMultiplier = .15f)
    } else null
    val shape = RoundedCornerShape(radius)
    val cardColor = Color(palette.row)
    val border = palette.border?.let { BorderStroke(with(LocalDensity.current) { 1f.toDp() }, Color(it)) }
    if (image != null) {
        Column(modifier.fillMaxWidth().clip(shape).appSettingPanelBackground(
            normalColor = palette.row, panelImage = image, borderColor = palette.border,
            radiusPx = palette.panelRadiusPx), content = content)
    } else if (appUsesMiuix()) {
        MiuixCard(
            modifier = modifier.fillMaxWidth().then(border?.let { Modifier.border(it, shape) } ?: Modifier),
            cornerRadius = radius,
            insideMargin = PaddingValues(0.dp),
            colors = MiuixCardDefaults.defaultColors(color = cardColor, contentColor = palette.primaryText),
            content = content
        )
    } else {
        Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = cardColor,
            contentColor = palette.primaryText, border = border, tonalElevation = 0.dp) {
            Column(content = content)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppManagementCard(
    palette: AppManagementPalette,
    modifier: Modifier = Modifier,
    insidePadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    enabled: Boolean = true,
    drawPanelImage: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val panelRadiusPx = palette.settings.panelRadiusPx
    val panelImage = if (drawPanelImage) {
        remember(context, panelRadiusPx, palette.settings.themeSignature) {
            UiCorner.panelImageDrawable(context, panelRadiusPx)
        }
    } else {
        null
    }
    val miuix = appUsesMiuix()
    val radius = with(LocalDensity.current) { panelRadiusPx.toDp() }
    val shape = RoundedCornerShape(radius)
    val nativeModifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
        .then(if (onClick != null) Modifier.heightIn(min = AppSettingDensity.MinTouch) else Modifier)
    val border = palette.settings.border?.let { BorderStroke(with(LocalDensity.current) { 1f.toDp() }, Color(it)) }
    if (panelImage == null) {
        val container = Color(palette.settings.row)
        if (miuix) {
            val cardModifier = nativeModifier.then(border?.let { Modifier.border(it, shape) } ?: Modifier)
                .then(if (!enabled && onClick != null) Modifier.semantics { disabled() } else Modifier)
            val cardColors = MiuixCardDefaults.defaultColors(color = container, contentColor = palette.settings.primaryText)
            if (enabled && onClick != null) {
                MiuixCard(
                    modifier = cardModifier, cornerRadius = radius, insideMargin = insidePadding,
                    colors = cardColors, onClick = onClick, onLongPress = onLongClick, content = content
                )
            } else {
                MiuixCard(modifier = cardModifier, cornerRadius = radius, insideMargin = insidePadding,
                    colors = cardColors, content = content)
            }
        } else if (onClick != null && onLongClick == null) {
            Surface(onClick = onClick, enabled = enabled, modifier = nativeModifier,
                shape = shape, color = container, contentColor = palette.settings.primaryText,
                border = border, tonalElevation = 0.dp, interactionSource = interactionSource) {
                Column(Modifier.padding(insidePadding), content = content)
            }
        } else {
            Surface(modifier = nativeModifier, shape = shape, color = container,
                contentColor = palette.settings.primaryText, border = border, tonalElevation = 0.dp) {
                Column(
                    modifier = Modifier.then(if (onClick != null) Modifier.fillMaxWidth().heightIn(min = AppSettingDensity.MinTouch).combinedClickable(
                        enabled = enabled, interactionSource = interactionSource, indication = ripple(),
                        onClick = onClick, onLongClick = onLongClick) else Modifier)
                        .padding(insidePadding),
                    content = content
                )
            }
        }
        return
    }
    // Only explicitly configured panel imagery requires the original drawable path.
    val pressed by interactionSource.collectIsPressedAsState()
    val clickableModifier = when {
        onClick != null && onLongClick != null -> Modifier.combinedClickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = if (miuix) null else ripple(),
            onClick = onClick,
            onLongClick = onLongClick
        )
        onClick != null -> Modifier.clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = if (miuix) null else ripple(),
            onClick = onClick
        )
        else -> Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .then(if (onClick != null) Modifier.heightIn(min = AppSettingDensity.MinTouch) else Modifier)
            .clip(shape)
            .appSettingPanelBackground(
                normalColor = if (pressed) palette.settings.rowPressed else palette.settings.row,
                panelImage = panelImage.takeIf { drawPanelImage },
                borderColor = palette.settings.border,
                radiusPx = panelRadiusPx,
                materialHighlight = palette.settings.materialHighlight.takeIf { !pressed }
            )
            .then(clickableModifier)
            .padding(insidePadding),
        content = content
    )
}

@Composable
fun AppManagementListRow(
    title: String,
    palette: AppManagementPalette,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    selectionVisible: Boolean = true,
    animatedSelection: Boolean = false,
    reserveSelectionSlot: Boolean = false,
    onToggleSelection: (() -> Unit)? = null,
    switchChecked: Boolean? = null,
    onSwitchChange: ((Boolean) -> Unit)? = null,
    titleMaxLines: Int = 2,
    subtitleMaxLines: Int = 1,
    minHeight: Dp = 0.dp,
    drawPanelImage: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    moreActions: List<AppManagementMenuAction> = emptyList(),
    onDelete: (() -> Unit)? = null,
    moreIndicatorColor: Color? = null,
    headerContent: (@Composable ColumnScope.() -> Unit)? = null,
    trailingBeforeSwitch: (@Composable RowScope.() -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null
) {
    val miuix = appUsesMiuix()
    AppManagementCard(
        palette = palette,
        modifier = modifier.fillMaxWidth(),
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        drawPanelImage = drawPanelImage,
        onClick = onClick,
        onLongClick = onLongClick
    ) {
        headerContent?.invoke(this)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (minHeight > 0.dp) {
                        Modifier.defaultMinSize(minHeight = minHeight)
                    } else {
                        Modifier
                    }
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leadingContent?.invoke()
            AppManagementSelectionSlot(
                visible = selectionVisible && onToggleSelection != null,
                animated = animatedSelection,
                reserveSpace = reserveSelectionSlot,
                selected = selected,
                palette = palette,
                onToggleSelection = onToggleSelection
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(min = 0.dp)
            ) {
                Text(
                    text = title,
                    color = palette.settings.primaryText,
                    style = if (miuix) LocalTextStyle.current.copy(fontSize = 15.sp) else MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.settings.bodyFontFamily,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis
                )
                subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        color = palette.settings.secondaryText,
                        style = if (miuix) LocalTextStyle.current.copy(fontSize = 12.sp) else MaterialTheme.typography.bodySmall,
                        fontFamily = palette.settings.bodyFontFamily,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            trailingBeforeSwitch?.invoke(this)
            if (switchChecked != null && onSwitchChange != null) {
                LegadoMiuixSwitch(
                    checked = switchChecked,
                    onCheckedChange = onSwitchChange,
                    palette = palette.miuix
                )
            }
            onEdit?.let {
                AppManagementIconAction(
                    iconRes = R.drawable.ic_edit,
                    contentDescription = stringResource(R.string.edit),
                    tint = palette.settings.primaryText,
                    onClick = it
                )
            }
            if (moreActions.isNotEmpty()) {
                Box(
                    modifier = Modifier.size(AppSettingDensity.MinTouch),
                    contentAlignment = Alignment.Center
                ) {
                    AppManagementMoreActionButton(
                        actionsProvider = { moreActions },
                        palette = palette,
                        contentDescription = stringResource(R.string.more_menu),
                        modifier = Modifier.fillMaxSize()
                    )
                    moreIndicatorColor?.let { color ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(color)
                        )
                    }
                }
            } else {
                onMore?.let {
                    Box(
                        modifier = Modifier.size(AppSettingDensity.MinTouch),
                        contentAlignment = Alignment.Center
                    ) {
                        AppManagementIconAction(
                            iconRes = R.drawable.ic_more_vert,
                            contentDescription = stringResource(R.string.more_menu),
                            tint = palette.settings.primaryText,
                            onClick = it
                        )
                        moreIndicatorColor?.let { color ->
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(color)
                            )
                        }
                    }
                }
            }
            onDelete?.let {
                AppManagementIconAction(
                    iconRes = R.drawable.ic_outline_delete,
                    contentDescription = stringResource(R.string.delete),
                    tint = palette.settings.danger,
                    onClick = it
                )
            }
        }
    }
}

@Composable
private fun AppManagementSelectionSlot(
    visible: Boolean,
    animated: Boolean,
    reserveSpace: Boolean,
    selected: Boolean,
    palette: AppManagementPalette,
    onToggleSelection: (() -> Unit)?
) {
    if (!animated && !reserveSpace && !visible) {
        return
    }
    val targetWidth = if (visible || reserveSpace) AppSettingDensity.MinTouch else 0.dp
    val width by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = tween(durationMillis = 140),
        label = "managementSelectionSlotWidth"
    )
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
        label = "managementSelectionSlot"
    )
    Box(
        modifier = Modifier.width(if (animated) width else targetWidth),
        contentAlignment = Alignment.CenterStart
    ) {
        if (visible || progress > 0.01f) {
            AppManagementCheckbox(
                selected = selected,
                palette = palette,
                onToggleSelection = onToggleSelection.takeIf { visible },
                modifier = Modifier.graphicsLayer {
                    alpha = if (animated) progress else 1f
                    translationX = if (animated) (1f - progress) * -8.dp.toPx() else 0f
                }
            )
        }
    }
}

@Composable
private fun AppManagementCheckbox(
    selected: Boolean,
    palette: AppManagementPalette,
    onToggleSelection: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val checkedChange: ((Boolean) -> Unit)? = onToggleSelection?.let { callback -> { _ -> callback() } }
    // Native checkbox visuals are compact; a single real 48dp toggle target
    // owns interaction/semantics in both engines. Do not let the native 20–24dp
    // visual mark expose a second action or an undersized accessibility target.
    val target = if (checkedChange != null) Modifier.toggleable(
        value = selected, role = Role.Checkbox, onValueChange = checkedChange
    ) else Modifier
    Box(modifier.size(AppSettingDensity.MinTouch).then(target), contentAlignment = Alignment.Center) {
        if (appUsesMiuix()) {
            val state = if (selected) ToggleableState.On else ToggleableState.Off
            MiuixCheckbox(state = state, onClick = null, enabled = checkedChange != null)
        } else {
            Checkbox(checked = selected, onCheckedChange = null,
                enabled = checkedChange != null,
                colors = CheckboxDefaults.colors(checkedColor = palette.settings.accent,
                    checkmarkColor = palette.settings.onAccent,
                    uncheckedColor = palette.settings.secondaryText))
        }
    }
}

@Composable
fun AppManagementMoreActionButton(
    actionsProvider: () -> List<AppManagementMenuAction>,
    palette: AppManagementPalette,
    modifier: Modifier = Modifier,
    iconRes: Int = R.drawable.ic_more_vert,
    contentDescription: String? = null,
    tint: Color = palette.settings.primaryText
) {
    if (!appUsesMiuix() || !reducedChromeMotion()) {
        AppChromeOverflow(actionsProvider = actionsProvider, palette = palette,
            modifier = modifier.size(AppSettingDensity.MinTouch), iconRes = iconRes,
            label = contentDescription ?: stringResource(R.string.more_menu), tint = tint)
        return
    }
    // Keep the existing real, text-only ModernActionPopup and snap
    // presentation for reduced motion, but use the actual Compose target.
    val anchorHost = LocalView.current
    var coordinates by remember(anchorHost) { mutableStateOf<LayoutCoordinates?>(null) }
    var popupHandle by remember(anchorHost) { mutableStateOf<ModernActionPopup.Handle?>(null) }
    val lifetime = remember(anchorHost) { ReducedMenuLifetime() }
    val observer = LocalAppManagementMenuObserver.current
    val focusRequester = remember(anchorHost) { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val label = contentDescription ?: stringResource(R.string.more_menu)
    DisposableEffect(anchorHost, lifetime) {
        onDispose {
            lifetime.active = false
            coordinates = null
            popupHandle?.dismissForDetach()
            popupHandle = null
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier.size(AppSettingDensity.MinTouch)
            .onGloballyPositioned { coordinates = it }
            .clip(shape)
            .then(if (pressed) Modifier.background(Color(palette.settings.rowPressed), shape) else Modifier)
            .then(if (focused) Modifier.border(1.dp, tint, shape) else Modifier)
            .focusRequester(focusRequester)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                if (lifetime.token != null || !lifetime.active) return@clickable
                val anchor = coordinates?.takeIf { it.isAttached } ?: return@clickable
                val bounds = anchor.boundsInWindow()
                if (!bounds.left.isFinite() || !bounds.top.isFinite() ||
                    !bounds.right.isFinite() || !bounds.bottom.isFinite() ||
                    bounds.width <= 0f || bounds.height <= 0f) return@clickable
                val actions = actionsProvider().filter { it.text.isNotBlank() }
                if (actions.isEmpty()) return@clickable
                val token = Any()
                lifetime.token = token
                val restoreFocus = focused
                val focusWindow = anchorHost.windowToken
                val focusRoot = anchorHost.rootView
                val handle = ModernActionPopup.show(
                    anchorHost = anchorHost,
                    anchorBoundsInWindow = IntRect(floor(bounds.left).toInt(), floor(bounds.top).toInt(),
                        ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt()),
                    actions = actions.map { action ->
                        ModernActionPopup.Action(
                            title = action.text.toString(),
                            checked = action.checked,
                            enabled = action.enabled,
                            invoke = action.onClick
                        )
                    },
                    previousPopup = popupHandle,
                    onClosed = { reason ->
                        if (lifetime.token === token) {
                            // Keep ownership through action and close callback.
                            lifetime.token = null
                            if (lifetime.active) popupHandle = null
                            observer?.invoke(token, false)
                            if (shouldRestoreStrictPopupFocus(reason, restoreFocus,
                                    currentOwner = lifetime.active && lifetime.token == null &&
                                        coordinates?.isAttached == true,
                                    sameFocusedWindow = anchorHost.isAttachedToWindow && anchorHost.hasWindowFocus() &&
                                        anchorHost.rootView === focusRoot && anchorHost.windowToken == focusWindow)) {
                                focusRequester.requestFocus()
                            }
                        }
                    },
                    canDispatch = {
                        lifetime.active && lifetime.token === token && coordinates?.isAttached == true
                    }
                )
                if (handle != null) {
                    popupHandle = handle
                    observer?.invoke(token, true)
                } else if (lifetime.token === token) {
                    lifetime.token = null
                }
            }
            .semantics { this.contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        MenuIconView(
            icon = MenuIcon.Painted(painterResource(iconRes)),
            size = 24.dp,
            colors = MenuIconColors(tint, tint),
        )
    }

}

private class ReducedMenuLifetime(var active: Boolean = true, var token: Any? = null)

@Composable
fun AppManagementIconAction(
    iconRes: Int,
    contentDescription: String?,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AppNativeIconButton(
        onClick = onClick,
        modifier = modifier
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
fun AppSettingSectionTitle(
    title: CharSequence?,
    palette: AppSettingPalette,
    modifier: Modifier = Modifier
) {
    if (title.isNullOrBlank()) return
    Text(
        text = title.toString(),
        color = palette.accent,
        fontSize = AppSettingDensity.SectionTitleSize,
        fontWeight = FontWeight.Medium,
        fontFamily = palette.titleFontFamily,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = AppSettingDensity.RowHorizontal, top = AppSettingDensity.SectionTop,
                end = AppSettingDensity.RowHorizontal, bottom = AppSettingDensity.SectionBottom)
    )
}

fun Modifier.appSettingPanelBackground(
    normalColor: Int,
    panelImage: Drawable?,
    borderColor: Int?,
    radiusPx: Float,
    materialHighlight: Int? = null
): Modifier {
    return drawWithCache {
        val path = Path()
        val strokeWidth = 1f
        val inset = strokeWidth / 2f
        val rect = RectF(inset, inset, size.width - inset, size.height - inset)
        path.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = normalColor
            if (materialHighlight != null && size.height > 0f) {
                shader = android.graphics.LinearGradient(0f, 0f, 0f, size.height,
                    materialHighlight, normalColor, android.graphics.Shader.TileMode.CLAMP)
            }
        }
        val strokePaint = borderColor?.let { color ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                this.color = color
            }
        }
        onDrawBehind {
            drawIntoCanvas { canvas ->
                val nativeCanvas = canvas.nativeCanvas
                nativeCanvas.drawPath(path, fillPaint)
                panelImage?.let { drawable ->
                    drawable.bounds = Rect(0, 0, size.width.toInt(), size.height.toInt())
                    drawable.draw(nativeCanvas)
                }
                strokePaint?.let { nativeCanvas.drawPath(path, it) }
            }
        }
    }
}

fun Modifier.appSettingRowDecoration(
    pressed: Boolean,
    pressedColor: Int,
    dividerColor: Color,
    showDivider: Boolean,
    radiusPx: Float,
    isFirst: Boolean = false,
    isLast: Boolean,
    danger: Boolean = false,
    dangerColor: Color = Color.Transparent
): Modifier {
    return drawWithCache {
        val path = Path()
        val rect = RectF(0f, 0f, size.width, size.height)
        val top = if (isFirst) radiusPx else 0f
        val bottom = if (isLast) radiusPx else 0f
        path.addRoundRect(
            rect,
            floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom),
            Path.Direction.CW
        )
        val pressedPaint = if (pressed) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = pressedColor
            }
        } else {
            null
        }
        val dangerPaint = if (danger) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = dangerColor.copy(alpha = 0.10f).toArgb()
            }
        } else {
            null
        }
        val dividerInset = 16.dp.toPx()
        onDrawBehind {
            if (dangerPaint != null || pressedPaint != null) {
                drawIntoCanvas { canvas ->
                    val nativeCanvas = canvas.nativeCanvas
                    dangerPaint?.let { nativeCanvas.drawPath(path, it) }
                    pressedPaint?.let { nativeCanvas.drawPath(path, it) }
                }
            }
            if (showDivider) {
                val y = size.height - 1f
                drawLine(
                    color = dividerColor,
                    start = Offset(dividerInset, y),
                    end = Offset(size.width - dividerInset, y),
                    strokeWidth = 1f
                )
            }
        }
    }
}
