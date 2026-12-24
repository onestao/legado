package io.legado.app.ui.config.compose

import android.view.View
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R
import io.legado.app.lib.theme.UiCorner
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.compose.AppSettingPalette
import io.legado.app.ui.widget.compose.LegadoResourceIcon
import io.legado.app.ui.widget.compose.appSettingPanelBackground
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import io.legado.app.ui.widget.compose.toMiuixPalette


@Composable
fun SettingSpecScreen(
    page: SettingPageSpec,
    scrollTargetKey: String?,
    drawPanelImage: Boolean = true,
    compactDialog: Boolean = false,
    compactDialogKey: String = "default",
    onTargetReady: (String) -> Unit,
    onTargetMissing: () -> Unit,
    onItemClick: (SettingItemSpec) -> Unit
) {
    if (compactDialog) {
        val scrollStateHolder = rememberSaveableStateHolder()
        scrollStateHolder.SaveableStateProvider(compactDialogKey) {
            CompactSettingSpecScreen(page, scrollTargetKey, onTargetReady, onTargetMissing, onItemClick)
        }
        return
    }
    FullPageSettingSpecScreen(page, scrollTargetKey, drawPanelImage, onTargetReady, onTargetMissing, onItemClick)
}

internal fun findSettingTargetIndex(entries: List<CompactSettingEntry>, targetKey: String): Int =
    entries.indexOfFirst { entry -> entry.setting?.let { it.key == targetKey || targetKey in it.searchKeys } == true }

@Composable
internal fun rememberReadableFullPageSettingPalette(): AppSettingPalette {
    val base = rememberAppSettingPalette()
    val surface = Color(base.row).compositeOver(base.page.copy(alpha = 1f))
    val primary = readableSettingColor(base.primaryText, surface)
    val secondary = readableSettingColor(base.secondaryText, surface)
    val accent = readableSettingColor(base.accent, surface)
    return base.copy(row = surface.toArgb(),
        primaryText = primary, secondaryText = secondary,
        disabledText = readableSettingColor(base.disabledText, surface), accent = accent,
        onAccent = readableSettingColor(base.onAccent, accent),
        danger = readableSettingColor(base.danger, surface))
}

@Composable
private fun FullPageSettingSpecScreen(
    page: SettingPageSpec, scrollTargetKey: String?, drawPanelImage: Boolean,
    onTargetReady: (String) -> Unit, onTargetMissing: () -> Unit, onItemClick: (SettingItemSpec) -> Unit
) {
    val entries = remember(page) { compactSettingEntries(page) }
    val colors = rememberReadableFullPageSettingPalette()
    val listState = rememberLazyListState()
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    LaunchedEffect(scrollTargetKey, entries) {
        val target = scrollTargetKey?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val index = findSettingTargetIndex(entries, target)
        if (index >= 0) {
            if (AppConfig.isEInkMode) listState.scrollToItem(index) else listState.animateScrollToItem(index)
            onTargetReady(target)
        } else onTargetMissing()
    }
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = colors.bodyFontFamily)) {
        Box(Modifier.fillMaxSize().background(colors.page).navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(state = listState, modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                itemsIndexed(entries, key = { index, entry ->
                    entry.setting?.let { "row:${entry.sectionIndex}:${it.key}:$index" } ?: "heading:${entry.sectionIndex}:$index"
                }) { index, entry ->
                    val setting = entry.setting
                    if (setting == null) {
                        Text(entry.title.toString(),
                            color = readableSettingColor(colors.secondaryText, colors.page.copy(alpha = 1f)),
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = colors.titleFontFamily,
                            modifier = Modifier.fillMaxWidth().semantics { heading() }.padding(
                                start = 12.dp, end = 12.dp, top = if (index == 0) 6.dp else 24.dp, bottom = 10.dp))
                    } else {
                        NativeFullPageSettingRow(setting, colors, compactRowPosition(entries, index), useMiuix,
                            drawPanelImage = drawPanelImage, anchoredChoices = true, onItemClick = onItemClick)
                    }
                }
            }
            if (listState.isScrollInProgress && (listState.canScrollBackward || listState.canScrollForward)) {
                CompactSettingScrollCue(listState, colors.secondaryText,
                    Modifier.align(Alignment.CenterEnd).padding(end = 2.dp, top = 6.dp, bottom = 6.dp).width(4.dp).fillMaxHeight())
            }
        }
    }
}

@Composable
internal fun fullPageSettingSurface(colors: AppSettingPalette, drawPanelImage: Boolean, groupMaterial: Boolean = false): Modifier {
    val context = LocalContext.current
    val image = if (drawPanelImage) remember(context, colors.panelRadiusPx, colors.themeSignature) {
        UiCorner.panelImageDrawable(context, colors.panelRadiusPx, alphaMultiplier = .15f)
    } else null
    val highlight = colors.materialHighlight.takeIf { groupMaterial }
    return if (image != null || highlight != null)
        Modifier.appSettingPanelBackground(colors.row, image, colors.border.takeIf { highlight != null },
            colors.panelRadiusPx, materialHighlight = highlight)
        else Modifier.background(Color(colors.row))
}

@Composable
internal fun NativeFullPageSettingRow(
    item: SettingItemSpec, colors: AppSettingPalette, position: CompactRowPosition, useMiuix: Boolean,
    drawPanelImage: Boolean = true, anchoredChoices: Boolean = false, onItemClick: (SettingItemSpec) -> Unit
) {
    val radius = with(LocalDensity.current) { colors.panelRadiusPx.toDp() }
    val decoration = fullPageSettingSurface(colors, drawPanelImage)
    var anchor by remember(item.key) { mutableStateOf<View?>(null) }
    var handle by remember(item.key) { mutableStateOf<ModernActionPopup.Handle?>(null) }
    DisposableEffect(item.key) { onDispose { handle?.dismiss(); handle = null } }
    Box(Modifier.fillMaxWidth()) {
        CompactSettingRow(item, colors, position, useMiuix, onItemClick = { clicked ->
            val view = anchor
            if (anchoredChoices && clicked is SettingChoiceSpec && view != null) {
                handle = ModernActionPopup.show(anchor = view, actions = clicked.toPopupActions(), previousPopup = handle)
            } else onItemClick(clicked)
        }, surfaceOverride = decoration, outerRadiusOverride = radius)
        if (anchoredChoices && item is SettingChoiceSpec) {
            AndroidView(factory = { context -> View(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isClickable = false; isFocusable = false
                } }, update = { anchor = it }, modifier = Modifier.align(Alignment.BottomEnd).size(1.dp))
        }
    }
}

private fun SettingChoiceSpec.toPopupActions(): List<ModernActionPopup.Action> = options.map { option ->
    ModernActionPopup.Action(title = option.label.toString(), description = option.description?.toString(),
        iconName = option.iconName, checked = option.value == selectedValue, enabled = enabled) { onSelected(option.value) }
}

// A flat lazy list with connected section shapes: no nested scroll containers.
internal val LocalSettingSliderTouch = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

internal data class CompactRowPosition(val first: Boolean, val last: Boolean)

internal data class CompactSettingEntry(
    val sectionIndex: Int,
    val title: CharSequence? = null,
    val setting: SettingItemSpec? = null
)

internal fun compactSettingEntries(page: SettingPageSpec): List<CompactSettingEntry> = buildList {
    page.sections.forEachIndexed { index, section ->
        val visible = section.items.filter { it.visible }
        if (visible.isNotEmpty()) {
            section.title?.takeIf { it.isNotBlank() }?.let { add(CompactSettingEntry(index, title = it)) }
            visible.forEach { add(CompactSettingEntry(index, setting = it)) }
        }
    }
}

internal fun compactRowPosition(entries: List<CompactSettingEntry>, index: Int): CompactRowPosition {
    val row = entries[index]
    require(row.setting != null)
    fun sameSection(neighbor: CompactSettingEntry?) =
        neighbor?.setting != null && neighbor.sectionIndex == row.sectionIndex
    return CompactRowPosition(
        first = !sameSection(entries.getOrNull(index - 1)),
        last = !sameSection(entries.getOrNull(index + 1))
    )
}

/** WCAG relative luminance including the actual composited foreground on an opaque surface. */
internal fun settingContrastRatio(foreground: Color, background: Color): Float {
    val surface = background.copy(alpha = 1f)
    val fore = foreground.compositeOver(surface).luminance()
    val back = surface.luminance()
    return (maxOf(fore, back) + 0.05f) / (minOf(fore, back) + 0.05f)
}

internal fun readableSettingColor(preferred: Color, background: Color): Color {
    if (settingContrastRatio(preferred, background) >= 4.5f) return preferred
    val opaque = preferred.copy(alpha = 1f)
    if (settingContrastRatio(opaque, background) >= 4.5f) return opaque
    return if (settingContrastRatio(Color.Black, background) >= settingContrastRatio(Color.White, background))
        Color.Black else Color.White
}

@Composable
private fun CompactSettingSpecScreen(
    page: SettingPageSpec,
    scrollTargetKey: String?,
    onTargetReady: (String) -> Unit,
    onTargetMissing: () -> Unit,
    onItemClick: (SettingItemSpec) -> Unit
) {
    val entries = remember(page) { compactSettingEntries(page) }
    val listState = rememberLazyListState()
    val baseColors = rememberAppSettingPalette()
    val dialogStyle = rememberAppDialogStyle()
    val surface = dialogStyle.surface.copy(alpha = 1f)
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    // Different tone, rather than more borders: keep custom theme polarity and text roles.
    val card = dialogStyle.primaryText.copy(alpha = if (useMiuix) .045f else .065f)
        .compositeOver(surface)
    val primary = readableSettingColor(dialogStyle.primaryText, card)
    val secondary = readableSettingColor(dialogStyle.secondaryText, card)
    val disabled = readableSettingColor(secondary.copy(alpha = .72f), card)
    val colors = baseColors.copy(
        page = surface,
        row = card.toArgb(),
        rowPressed = primary.copy(alpha = .07f).compositeOver(card).toArgb(),
        divider = secondary.copy(alpha = .12f),
        primaryText = primary,
        secondaryText = secondary,
        disabledText = disabled,
        accent = readableSettingColor(dialogStyle.accent, card)
    )

    LaunchedEffect(scrollTargetKey, entries) {
        val targetKey = scrollTargetKey?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val index = entries.indexOfFirst { entry ->
            entry.setting?.let { it.key == targetKey || targetKey in it.searchKeys } == true
        }
        if (index >= 0) {
            listState.animateScrollToItem(index)
            onTargetReady(targetKey)
        } else onTargetMissing()
    }

    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = colors.bodyFontFamily)) {
        Box(Modifier.fillMaxSize().background(surface).navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
            ) {
                itemsIndexed(entries, key = { index, entry ->
                    entry.setting?.let { "row:${entry.sectionIndex}:${it.key}" }
                        ?: "heading:${entry.sectionIndex}:$index"
                }) { index, entry ->
                    if (entry.setting == null) {
                        Text(
                            text = entry.title.toString(),
                            color = readableSettingColor(dialogStyle.secondaryText, surface),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = colors.titleFontFamily,
                            modifier = Modifier.fillMaxWidth().semantics { heading() }.padding(
                                start = 12.dp, end = 12.dp, top = if (index == 0) 6.dp else 24.dp, bottom = 10.dp
                            )
                        )
                    } else {
                        CompactSettingRow(
                            item = entry.setting,
                            colors = colors,
                            position = compactRowPosition(entries, index),
                            useMiuix = useMiuix,
                            onItemClick = onItemClick
                        )
                    }
                }
            }
            // Always-visible, non-intercepting scroll cue; list remains the native gesture target.
            if (listState.isScrollInProgress && (listState.canScrollBackward || listState.canScrollForward)) {
                CompactSettingScrollCue(
                    state = listState,
                    color = colors.secondaryText,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp, top = 6.dp, bottom = 6.dp)
                        .width(4.dp).fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun CompactSettingScrollCue(state: LazyListState, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo
        val total = info.totalItemsCount
        if (visible.isEmpty() || total <= 0) return@Canvas
        val first = visible.first()
        val visibleRows = visible.sumOf { row ->
            val shown = minOf(row.offset + row.size, info.viewportEndOffset) -
                maxOf(row.offset, info.viewportStartOffset)
            (shown.coerceAtLeast(0).toDouble() / row.size.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        }.toFloat()
        val thumbHeight = (size.height * (visibleRows / total))
            .coerceIn(minOf(24.dp.toPx(), size.height), size.height)
        val fraction = if (!state.canScrollForward) 1f else if (!state.canScrollBackward) 0f else {
            val firstOffset = (state.firstVisibleItemScrollOffset.toFloat() / first.size.coerceAtLeast(1))
            ((state.firstVisibleItemIndex + firstOffset) / (total - visibleRows).coerceAtLeast(1f)).coerceIn(0f, 1f)
        }
        drawRoundRect(
            color = color.copy(alpha = .16f), size = size,
            cornerRadius = CornerRadius(size.width / 2)
        )
        drawRoundRect(
            color = color.copy(alpha = .70f),
            topLeft = Offset(0f, (size.height - thumbHeight) * fraction),
            size = Size(size.width, thumbHeight),
            cornerRadius = CornerRadius(size.width / 2)
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompactSettingRow(
    item: SettingItemSpec,
    colors: AppSettingPalette,
    position: CompactRowPosition,
    useMiuix: Boolean,
    onItemClick: (SettingItemSpec) -> Unit,
    surfaceOverride: Modifier? = null,
    outerRadiusOverride: Dp? = null
) {
    val style = rememberAppDialogStyle()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val outer = outerRadiusOverride ?: (if (useMiuix) 18.dp else 24.dp)
    val inner = if (useMiuix) 0.dp else minOf(5.dp, outer)
    val corner by animateDpAsState(
        targetValue = if (pressed && !useMiuix) minOf(14.dp, outer) else inner,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "setting row press"
    )
    val shape = RoundedCornerShape(
        topStart = if (position.first) outer else corner,
        topEnd = if (position.first) outer else corner,
        bottomStart = if (position.last) outer else corner,
        bottomEnd = if (position.last) outer else corner
    )
    val surface = Color(colors.row)
    val summary = item.summary?.toString()?.takeIf { it.isNotBlank() }
    val titleColor = if (item.enabled) colors.primaryText else colors.disabledText
    val detailColor = if (item.enabled) colors.secondaryText else colors.disabledText
    val rowModifier = Modifier.fillMaxWidth()
        .padding(bottom = if (position.last) 6.dp else if (useMiuix) 1.dp else 2.dp)
        .clip(shape)
        .then(surfaceOverride ?: Modifier.background(surface))
    if (item is SettingSliderSpec) {
        Column(rowModifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(item.title.toString(), color = titleColor,
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(item.valueFormatter(item.value.coerceIn(item.valueRange)),
                    color = if (item.enabled) colors.accent else colors.disabledText,
                    style = MaterialTheme.typography.titleMedium)
            }
            summary?.let {
                Text(it, color = detailColor, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 5.dp))
            }
            val sliderTouch = rememberUpdatedState(LocalSettingSliderTouch.current)
            val palette = style.toMiuixPalette().copy(
                surface = surface,
                accent = colors.accent,
                onAccent = readableSettingColor(style.onAccent, colors.accent)
            )
            val value = item.value.coerceIn(item.valueRange)
            fun changeBy(delta: Int) {
                val next = (value + delta).coerceIn(item.valueRange)
                if (next != value) item.onValueChange(next)
                item.onValueChangeFinished?.invoke()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { changeBy(-item.step.coerceAtLeast(1)) },
                    enabled = item.enabled && value > item.valueRange.first,
                    modifier = Modifier.semantics { contentDescription = "减少${item.title}" }) {
                    Text("−", style = MaterialTheme.typography.titleLarge, color = detailColor)
                }
                if (item.valueRange.first != item.valueRange.last) {
                    Box(Modifier.weight(1f).pointerInput(item.enabled) {
                        if (!item.enabled) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            sliderTouch.value(true)
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                sliderTouch.value(false)
                            }
                        }
                    }) {
                        val step = item.step.coerceAtLeast(1)
                        LegadoMiuixSlider(
                            value = value.toFloat(),
                            onValueChange = { raw ->
                                val next = when {
                                    raw >= item.valueRange.last -> item.valueRange.last
                                    raw <= item.valueRange.first -> item.valueRange.first
                                    else -> item.valueRange.first +
                                        ((raw - item.valueRange.first) / step).roundToInt() * step
                                }.coerceIn(item.valueRange)
                                if (next != value) item.onValueChange(next)
                            },
                            palette = palette,
                            valueRange = item.valueRange.first.toFloat()..item.valueRange.last.toFloat(),
                            enabled = item.enabled,
                            onValueChangeFinished = item.onValueChangeFinished
                        )
                    }
                } else Spacer(Modifier.weight(1f))
                IconButton(onClick = { changeBy(item.step.coerceAtLeast(1)) },
                    enabled = item.enabled && value < item.valueRange.last,
                    modifier = Modifier.semantics { contentDescription = "增加${item.title}" }) {
                    Text("+", style = MaterialTheme.typography.titleLarge, color = detailColor)
                }
            }
        }
        return
    }

    if (useMiuix) {
        val nativeTitle = BasicComponentDefaults.titleColor(color = colors.primaryText, disabledColor = colors.disabledText)
        val nativeSummary = BasicComponentDefaults.summaryColor(color = colors.secondaryText, disabledColor = colors.disabledText)
        val margins = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
        when (item) {
            is SettingSwitchSpec -> {
                SuperSwitch(
                    checked = item.checked, onCheckedChange = item.onCheckedChange,
                    title = item.title.toString(), modifier = rowModifier,
                    titleColor = nativeTitle, summary = summary, summaryColor = nativeSummary,
                    insideMargin = margins, enabled = item.enabled
                )
                return
            }
            is SettingChoiceSpec -> {
                SuperArrow(
                    title = item.title.toString(), modifier = rowModifier,
                    titleColor = nativeTitle, summary = summary, summaryColor = nativeSummary,
                    bottomAction = {
                        CompactSettingChoiceValue(item, colors, Modifier.padding(top = 5.dp))
                    },
                    insideMargin = margins,
                    enabled = item.enabled, onClick = { onItemClick(item) }
                )
                return
            }
            is SettingActionSpec -> if (item.onLongClick == null) {
                SuperArrow(
                    title = item.title.toString(), modifier = rowModifier,
                    titleColor = nativeTitle, summary = summary, summaryColor = nativeSummary,
                    insideMargin = margins, enabled = item.enabled, onClick = { onItemClick(item) }
                )
                return
            }
            else -> Unit
        }
    }

    // Native Material list item and ripple; one toggle target, not nested click listeners.
    val interaction = when (item) {
        is SettingSwitchSpec -> Modifier.toggleable(
            value = item.checked, enabled = item.enabled, role = Role.Switch,
            interactionSource = source, indication = ripple(), onValueChange = item.onCheckedChange
        )
        is SettingActionSpec -> Modifier.combinedClickable(
            enabled = item.enabled, role = Role.Button, interactionSource = source,
            indication = ripple(), onClick = { onItemClick(item) }, onLongClick = item.onLongClick
        )
        else -> Modifier.clickable(
            enabled = item.enabled, role = Role.Button, interactionSource = source,
            indication = ripple(), onClick = { onItemClick(item) }
        )
    }
    ListItem(
        modifier = rowModifier.then(interaction),
        headlineContent = { Text(item.title.toString(), color = titleColor, style = MaterialTheme.typography.bodyLarge) },
        supportingContent = if (summary != null || item is SettingChoiceSpec) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (item is SettingChoiceSpec) CompactSettingChoiceValue(item, colors)
                    summary?.let { Text(it, color = detailColor, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        } else null,
        trailingContent = {
            if (item is SettingSwitchSpec) {
                Switch(
                    checked = item.checked, onCheckedChange = null, enabled = item.enabled,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = style.accent,
                        checkedThumbColor = readableSettingColor(style.onAccent, style.accent),
                        uncheckedTrackColor = style.fieldSurface.copy(alpha = 1f),
                        uncheckedThumbColor = readableSettingColor(colors.secondaryText, style.fieldSurface.copy(alpha = 1f))
                    )
                )
            } else {
                Icon(painterResource(R.drawable.ic_arrow_right), null, tint = detailColor,
                    modifier = Modifier.size(20.dp))
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun CompactSettingChoiceValue(
    item: SettingChoiceSpec,
    colors: AppSettingPalette,
    modifier: Modifier = Modifier
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        item.selectedOption?.iconName?.let { icon ->
            LegadoResourceIcon(iconName = icon, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(item.selectedLabel.toString(),
            color = if (item.enabled) colors.accent else colors.disabledText,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f))
    }
}
