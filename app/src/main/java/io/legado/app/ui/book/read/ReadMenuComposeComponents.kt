package io.legado.app.ui.book.read

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.help.book.library.LibraryCloudState
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import io.legado.app.ui.widget.compose.toMiuixPalette

private val READ_MENU_BUTTON_MIN_HEIGHT = 52.dp
private val READ_MENU_TITLE_ICON_SIZE = 22.dp
private val READ_MENU_TITLE_TOUCH_SIZE = 48.dp
private val READ_MENU_TITLE_ICON_SPACING = 2.dp

data class ReadMenuTitleBarState(
    val bookName: String?,
    val isLocalBook: Boolean,
    val isEpub: Boolean,
    val supportsReplaceRules: Boolean
)

data class ReadMenuTitleBarActions(
    val onBackClick: () -> Unit,
    val onBookClick: () -> Unit,
    val onChangeSourceClick: () -> Unit,
    val onChangeSourceLongClick: () -> Unit,
    val onRefreshClick: () -> Unit,
    val onRefreshLongClick: () -> Unit,
    val onCacheClick: () -> Unit,
    val onAddBookmarkClick: () -> Unit,
    val onEditContentClick: () -> Unit,
    val onPageAnimClick: () -> Unit,
    val onMenuEditClick: () -> Unit,
    val onGetProgressClick: () -> Unit,
    val onCoverProgressClick: () -> Unit,
    val onReverseContentClick: () -> Unit,
    val onSimulatedReadingClick: () -> Unit,
    val onChangeReplaceRuleClick: () -> Unit,
    val onSameTitleRemovedClick: () -> Unit,
    val onReSegmentClick: () -> Unit,
    val onImageStyleClick: () -> Unit,
    val onUpdateTocClick: () -> Unit,
    val onParagraphRuleClick: () -> Unit,
    val onHighlightRuleClick: () -> Unit,
    val onEffectiveReplacesClick: () -> Unit,
    val onLogClick: () -> Unit,
    val onHelpClick: () -> Unit
)

data class ReadMenuActionBarState(
    val chapterName: String?,
    val isLocalBook: Boolean,
    val sourceName: String?,
    val showCustomButton: Boolean,
    val showCloudIcon: Boolean,
    val cloudState: LibraryCloudState,
    val hasLogin: Boolean,
    val hasVipChapter: Boolean
)

data class ReadMenuActionBarActions(
    val onChapterClick: () -> Unit,
    val onChapterLongClick: () -> Unit,
    val onLoginClick: () -> Unit,
    val onPayClick: () -> Unit,
    val onEditSourceClick: () -> Unit,
    val onDisableSourceClick: () -> Unit,
    val onCustomButtonClick: () -> Unit,
    val onCustomButtonLongClick: () -> Unit,
    val onCloudClick: () -> Unit,
    val onCloudLongClick: () -> Unit
)

@Composable
fun ReadMenuTitleBar(
    state: ReadMenuTitleBarState,
    actions: ReadMenuTitleBarActions,
    style: AppDialogStyle,
    modifier: Modifier = Modifier,
    surfaceColor: Color = style.surface
) {
    val context = LocalContext.current
    var popupHandle by remember { mutableStateOf<ModernActionPopup.Handle?>(null) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = surfaceColor,
        contentColor = style.primaryText,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = actions.onBookClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 返回按钮
            ReadMenuTitleIconButton(
                painterRes = R.drawable.ic_arrow_back,
                contentDescription = null,
                tint = style.primaryText,
                style = style,
                onClick = actions.onBackClick
            )
            Spacer(modifier = Modifier.width(4.dp))
            // 书名
            Text(
                text = state.bookName ?: "",
                color = style.primaryText,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // 换源图标
            if (!state.isLocalBook) {
                ReadMenuTitleIconButton(
                    painterRes = R.drawable.ic_exchange,
                    contentDescription = "换源",
                    tint = style.primaryText,
                    style = style,
                    onLongClick = actions.onChangeSourceLongClick,
                    onClick = actions.onChangeSourceClick
                )
                Spacer(modifier = Modifier.width(READ_MENU_TITLE_ICON_SPACING))
            }
            // 刷新图标
            ReadMenuTitleIconButton(
                painterRes = R.drawable.ic_refresh_black_24dp,
                contentDescription = "刷新",
                tint = style.primaryText,
                style = style,
                onLongClick = actions.onRefreshLongClick,
                onClick = actions.onRefreshClick
            )
            Spacer(modifier = Modifier.width(READ_MENU_TITLE_ICON_SPACING))
            // 缓存图标
            if (!state.isLocalBook) {
                ReadMenuTitleIconButton(
                    painterRes = R.drawable.ic_download_line,
                    contentDescription = "缓存",
                    tint = style.primaryText,
                    style = style,
                    onClick = actions.onCacheClick
                )
                Spacer(modifier = Modifier.width(READ_MENU_TITLE_ICON_SPACING))
            }
            // 三点菜单（overflow menu）- 使用 ModernActionPopup
            var anchorBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
            Box(
                modifier = Modifier
                    .size(READ_MENU_TITLE_TOUCH_SIZE)
                    .clip(RoundedCornerShape(style.actionRadius))
                    .onGloballyPositioned { coordinates ->
                        val pos = coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                        val size = coordinates.size
                        anchorBounds = androidx.compose.ui.geometry.Rect(
                            pos.x, pos.y,
                            pos.x + size.width, pos.y + size.height
                        )
                    }
                    .clickable {
                        val overflowActions = buildOverflowActions(
                            isLocalBook = state.isLocalBook,
                            isEpub = state.isEpub,
                            supportsReplaceRules = state.supportsReplaceRules,
                            onAddBookmarkClick = actions.onAddBookmarkClick,
                            onEditContentClick = actions.onEditContentClick,
                            onPageAnimClick = actions.onPageAnimClick,
                            onMenuEditClick = actions.onMenuEditClick,
                            onGetProgressClick = actions.onGetProgressClick,
                            onCoverProgressClick = actions.onCoverProgressClick,
                            onReverseContentClick = actions.onReverseContentClick,
                            onSimulatedReadingClick = actions.onSimulatedReadingClick,
                            onChangeReplaceRuleClick = actions.onChangeReplaceRuleClick,
                            onSameTitleRemovedClick = actions.onSameTitleRemovedClick,
                            onReSegmentClick = actions.onReSegmentClick,
                            onImageStyleClick = actions.onImageStyleClick,
                            onUpdateTocClick = actions.onUpdateTocClick,
                            onParagraphRuleClick = actions.onParagraphRuleClick,
                            onHighlightRuleClick = actions.onHighlightRuleClick,
                            onEffectiveReplacesClick = actions.onEffectiveReplacesClick,
                            onLogClick = actions.onLogClick,
                            onHelpClick = actions.onHelpClick
                        )
                        popupHandle = ModernActionPopup.show(
                            context,
                            anchorBounds.left.toInt(),
                            anchorBounds.top.toInt(),
                            anchorBounds.right.toInt(),
                            anchorBounds.bottom.toInt(),
                            overflowActions,
                            popupHandle
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_more_vert),
                    contentDescription = "更多选项",
                    tint = style.primaryText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun ReadMenuTitleIconButton(
    painterRes: Int,
    contentDescription: String?,
    tint: Color,
    style: AppDialogStyle,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.clickable(onClick = onClick)
    }

    Box(
        modifier = modifier
            .size(READ_MENU_TITLE_TOUCH_SIZE)
            .clip(RoundedCornerShape(style.actionRadius))
            .then(clickModifier),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(painterRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(READ_MENU_TITLE_ICON_SIZE)
        )
    }
}

@Composable
fun ReadMenuActionBar(
    state: ReadMenuActionBarState,
    actions: ReadMenuActionBarActions,
    style: AppDialogStyle,
    modifier: Modifier = Modifier,
    surfaceColor: Color = style.surface,
    knownCardWidthPx:Int?=null,
    onWidthMismatch:(()->Unit)?=null
) {
    val context = LocalContext.current
    var sourcePopupHandle by remember { mutableStateOf<ModernActionPopup.Handle?>(null) }
    var sourceAnchorBounds by remember { mutableStateOf(Rect.Zero) }
    val bookSourceTitle = stringResource(R.string.book_source)
    val loginTitle = stringResource(R.string.login)
    val chapterPayTitle = stringResource(R.string.chapter_pay)
    val editSourceTitle = stringResource(R.string.edit_source)
    val disableSourceTitle = stringResource(R.string.disable_source)

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = surfaceColor,
        contentColor = style.primaryText,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        val rowContent: @Composable (Dp) -> Unit = { sourceMaxWidth ->
            Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 章节信息（只显示章节名，不显示URL）
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = actions.onChapterClick)
            ) {
                state.chapterName?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        color = style.primaryText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 云端图标（无背景）
            if (state.showCloudIcon) {
                val cloudAlpha = when (state.cloudState) {
                    LibraryCloudState.READY -> 1f
                    LibraryCloudState.ERROR -> 0.9f
                    LibraryCloudState.DISABLED -> 0.35f
                }
                Icon(
                    painter = painterResource(R.drawable.ic_outline_cloud_24),
                    contentDescription = null,
                    tint = style.primaryText.copy(alpha = cloudAlpha),
                    modifier = Modifier
                        .size(22.dp)
                        .combinedClickable(
                            onClick = actions.onCloudClick,
                            onLongClick = actions.onCloudLongClick
                        )
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            // 自定义按钮（无背景）
            if (state.showCustomButton) {
                Icon(
                    painter = painterResource(R.drawable.ic_custom),
                    contentDescription = null,
                    tint = style.accent,
                    modifier = Modifier
                        .size(22.dp)
                        .combinedClickable(
                            onClick = actions.onCustomButtonClick,
                            onLongClick = actions.onCustomButtonLongClick
                        )
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            // 书源操作（带弹出菜单）
            if (!state.isLocalBook) {
                Box(
                    modifier = Modifier
                        .widthIn(max = sourceMaxWidth)
                        .height(34.dp)
                        .clip(RoundedCornerShape(style.actionRadius))
                        .background(style.fieldSurface)
                        .onGloballyPositioned { coordinates ->
                            val pos = coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                            val size = coordinates.size
                            sourceAnchorBounds = Rect(
                                pos.x,
                                pos.y,
                                pos.x + size.width,
                                pos.y + size.height
                            )
                        }
                        .clickable {
                            val menuActions = buildList {
                                if (state.hasLogin) {
                                    add(ModernActionPopup.Action(title = loginTitle, invoke = actions.onLoginClick))
                                }
                                if (state.hasVipChapter) {
                                    add(ModernActionPopup.Action(title = chapterPayTitle, invoke = actions.onPayClick))
                                }
                                add(ModernActionPopup.Action(title = editSourceTitle, invoke = actions.onEditSourceClick))
                                add(ModernActionPopup.Action(title = disableSourceTitle, invoke = actions.onDisableSourceClick))
                            }
                            sourcePopupHandle = ModernActionPopup.show(
                                context,
                                sourceAnchorBounds.left.toInt(),
                                sourceAnchorBounds.top.toInt(),
                                sourceAnchorBounds.right.toInt(),
                                sourceAnchorBounds.bottom.toInt(),
                                menuActions,
                                sourcePopupHandle
                            )
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.sourceName ?: bookSourceTitle,
                        color = style.primaryText,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        }
        if (state.isLocalBook) {
            // The source-width cap is never read by this branch. Compose the
            // same row in a regular Box rather than subcomposing it in measure.
            Box(modifier = Modifier.fillMaxWidth()) { rowContent(0.dp) }
        } else {
            // Source controls still use the exact actual viewport constraint.
            ReaderMenuWidthBox(Modifier.fillMaxWidth(),knownCardWidthPx,onWidthMismatch) { actualWidth ->
                rowContent((actualWidth / 3f).coerceIn(72.dp, 180.dp))
            }
        }
    }
}

@Composable
fun ReadMenuSeekBarRow(
    seekProgress: Int,
    seekMax: Int,
    isPageProgress: Boolean,
    canGoPrev: Boolean,
    canGoNext: Boolean,
    style: AppDialogStyle,
    onPrevClick: () -> Unit,
    onNextClick: () -> Unit,
    onSeekStart: () -> Unit,
    onSeekStop: (Int) -> Unit,
    modifier: Modifier = Modifier,
    inactivePrime:Boolean=false
) {
    val max = seekMax.coerceAtLeast(0)
    var localProgress by remember { mutableIntStateOf(seekProgress.coerceIn(0, max)) }
    if(!inactivePrime)LaunchedEffect(seekProgress, max) { localProgress = seekProgress.coerceIn(0, max) }
    val unit = if (isPageProgress) "页" else "章"
    val position = "${localProgress + 1} / ${max + 1} $unit"
    fun step(delta: Int) {
        val next = (localProgress + delta).coerceIn(0, max)
        if (next != localProgress) {
            onSeekStart()
            localProgress = next
            onSeekStop(next)
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        // Actual chapter navigation is separate from the progress slider (which may represent pages).
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("阅读进度", color = style.primaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(position, color = style.secondaryText, fontSize = 12.sp, maxLines = 1)
            }
            ReadMenuControlButton(style, "上一章", enabled = canGoPrev, icon = R.drawable.ic_skip_previous, onClick = onPrevClick)
            ReadMenuControlButton(style, "下一章", enabled = canGoNext, icon = R.drawable.ic_skip_next, onClick = onNextClick)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ReadMenuControlButton(style, "上一${unit}进度", label = "−", enabled = localProgress > 0, onClick = { step(-1) })
            LegadoMiuixSlider(
                value = localProgress.toFloat(), valueRange = 0f..max.coerceAtLeast(1).toFloat(),
                onValueChange = { value ->
                    val next = value.roundToInt().coerceIn(0, max)
                    if (next != localProgress) { onSeekStart(); localProgress = next }
                },
                onValueChangeFinished = { onSeekStop(localProgress) },
                palette = style.toMiuixPalette(), enabled = max > 0,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    contentDescription = "阅读进度"
                    stateDescription = position
                },
            )
            ReadMenuControlButton(style, "下一${unit}进度", label = "+", enabled = localProgress < max, onClick = { step(1) })
        }
    }
}

@Composable
fun ReadMenuBrightnessRow(
    brightness: Int,
    isAuto: Boolean,
    showBrightnessView: Boolean,
    style: AppDialogStyle,
    onAutoClick: () -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onBrightnessStop: (Int) -> Unit,
    modifier: Modifier = Modifier,
    inactivePrime:Boolean=false
) {
    if (!showBrightnessView) return
    var localBrightness by remember { mutableIntStateOf(brightness.coerceIn(0, 255)) }
    if(!inactivePrime)LaunchedEffect(brightness) { localBrightness = brightness.coerceIn(0, 255) }
    val percent = "${(localBrightness * 100f / 255f).roundToInt()}%"
    fun step(delta: Int) {
        val next = (localBrightness + delta).coerceIn(0, 255)
        if (next != localBrightness) {
            localBrightness = next
            onBrightnessChange(next)
            onBrightnessStop(next)
        }
    }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("屏幕亮度", color = style.primaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(if (isAuto) "系统自动" else percent, color = style.secondaryText, fontSize = 12.sp)
        }
        // Keep exact one-step adjustment and drag behavior; auto mode disables manual changes.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ReadMenuControlButton(
                style = style, description = if (isAuto) "切换为手动亮度" else "切换为自动亮度",
                icon = R.drawable.ic_brightness_auto, selected = isAuto, onClick = onAutoClick,
            )
            ReadMenuControlButton(style, "降低亮度", label = "−", enabled = !isAuto && localBrightness > 0, onClick = { step(-1) })
            LegadoMiuixSlider(
                value = localBrightness.toFloat(), valueRange = 0f..255f,
                onValueChange = {
                    localBrightness = it.roundToInt().coerceIn(0, 255)
                    onBrightnessChange(localBrightness)
                },
                onValueChangeFinished = { onBrightnessStop(localBrightness) },
                palette = style.toMiuixPalette(), enabled = !isAuto,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    contentDescription = "手动亮度"
                    stateDescription = if (isAuto) "系统自动" else percent
                },
            )
            ReadMenuControlButton(style, "提高亮度", label = "+", enabled = !isAuto && localBrightness < 255, onClick = { step(1) })
        }
    }
}

/** Full 48dp hit areas around compact glyphs; no tiny clickable icons or nested cards. */
@Composable
private fun ReadMenuControlButton(
    style: AppDialogStyle,
    description: String,
    enabled: Boolean = true,
    icon: Int? = null,
    label: String? = null,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> style.secondaryText.copy(alpha = 0.55f)
        selected -> style.accent
        else -> style.primaryText
    }
    Box(
        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(style.actionRadius))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        else Text(label.orEmpty(), color = tint, fontSize = 23.sp, maxLines = 1)
    }
}

@Composable
fun ReadMenuButtonGrid(
    firstRow: List<ReadMenuButtonConfig.ButtonRef>,
    secondRow: List<ReadMenuButtonConfig.ButtonRef>,
    customButtonMetadata: Map<Long, ReadMenuCustomButton>,
    autoPageActive: Boolean,
    isNightTheme: Boolean,
    style: AppDialogStyle,
    onClick: (ReadMenuButtonConfig.ButtonRef) -> Unit,
    onLongClick: (ReadMenuButtonConfig.ButtonRef) -> Boolean,
    modifier: Modifier = Modifier,
    inactivePrime:Boolean=false,
    onViewportObserved: (() -> Unit)? = null,
    knownViewportWidthPx:Int?=null,
    onWidthMismatch:(()->Unit)?=null
) {
    val hasFirstRow = firstRow.isNotEmpty()
    val hasSecondRow = secondRow.isNotEmpty()
    if (!hasFirstRow && !hasSecondRow) return

    // The actual root owns ordinary responsive width. Both rows use its
    // verified exact body constraints without another SubcomposeLayout.
    // Keep the real font-scale/width thresholds and independent pager behavior.
    ReaderMenuWidthBox(modifier.fillMaxWidth(),knownViewportWidthPx,onWidthMismatch,onViewportObserved) { actualWidth ->
        val perPage = readerMenuButtonsPerPage(actualWidth.value, LocalDensity.current.fontScale)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (hasFirstRow) {
                ReadMenuButtonRow(
                    perPage = perPage,
                    buttons = firstRow,
                    customButtonMetadata = customButtonMetadata,
                    autoPageActive = autoPageActive,
                    isNightTheme = isNightTheme,
                    style = style,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    inactivePrime=inactivePrime
                )
            }
            if (hasSecondRow) {
                ReadMenuButtonRow(
                    perPage = perPage,
                    buttons = secondRow,
                    customButtonMetadata = customButtonMetadata,
                    autoPageActive = autoPageActive,
                    isNightTheme = isNightTheme,
                    style = style,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    inactivePrime=inactivePrime
                )
            }
        }
    }
}

@Composable
private fun ReadMenuButtonRow(
    perPage: Int,
    buttons: List<ReadMenuButtonConfig.ButtonRef>,
    customButtonMetadata: Map<Long, ReadMenuCustomButton>,
    autoPageActive: Boolean,
    isNightTheme: Boolean,
    style: AppDialogStyle,
    onClick: (ReadMenuButtonConfig.ButtonRef) -> Unit,
    onLongClick: (ReadMenuButtonConfig.ButtonRef) -> Boolean,
    inactivePrime:Boolean=false
) {
    // ButtonRef and normalized row lists are value data from the config.
    val pages = remember(buttons, perPage) { buttons.chunked(perPage) }
    val rowContent: @Composable (List<ReadMenuButtonConfig.ButtonRef>, Boolean) -> Unit = { page, pad ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            page.forEach { ref ->
                ReadMenuButton(ref, customButtonMetadata, autoPageActive, isNightTheme, style,
                    { onClick(ref) }, { onLongClick(ref) }, Modifier.weight(1f))
            }
            if(pad)repeat(perPage-page.size){Spacer(Modifier.weight(1f))}
        }
    }
    if(pages.size<=1) rowContent(buttons,false)
    else {
        val pagerState=rememberPagerState(pageCount={pages.size})
        if(!inactivePrime)LaunchedEffect(pages.size) {
            if(pagerState.currentPage>=pages.size)pagerState.scrollToPage(pages.lastIndex)
        }
        Column {
            HorizontalPager(state=pagerState, modifier=Modifier.fillMaxWidth().testTag("reader-menu-pager")) { page ->
                pages.getOrNull(page)?.let { rowContent(it,true) }
            }
            Row(Modifier.fillMaxWidth().padding(top=2.dp,bottom=2.dp),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                repeat(pages.size) { index ->
                    Box(Modifier.padding(horizontal=2.dp).size(if(index==pagerState.currentPage) 7.dp else 5.dp)
                        .clip(CircleShape).background(if(index==pagerState.currentPage) style.accent else style.secondaryText.copy(alpha=.5f)))
                }
                Text(stringResource(R.string.p2_reader_menu_page,pagerState.currentPage.coerceIn(0,pages.lastIndex)+1,pages.size),
                    color=style.secondaryText,fontSize=11.sp,modifier=Modifier.padding(start=6.dp))
            }
        }
    }
}

@Composable
private fun ReadMenuButton(
    ref: ReadMenuButtonConfig.ButtonRef,
    customButtonMetadata: Map<Long, ReadMenuCustomButton>,
    autoPageActive: Boolean,
    isNightTheme: Boolean,
    style: AppDialogStyle,
    onClick: () -> Unit,
    onLongClick: () -> Boolean,
    modifier: Modifier = Modifier
) {
    val title = readMenuButtonTitle(ref, customButtonMetadata)
    val iconRes = readMenuButtonIconRes(ref, autoPageActive, isNightTheme)
    val customButton = if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) {
        ref.id.toLongOrNull()?.let { customButtonMetadata[it] }
    } else null

    Column(
        modifier = modifier
            .heightIn(min = READ_MENU_BUTTON_MIN_HEIGHT)
            .testTag("reader-action:${ref.id}")
            .combinedClickable(
                onClick = onClick,
                onLongClick = { onLongClick() }
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ReaderMenuActionIcon(ref,iconRes,customButton?.iconPath,customButton?.updateTime?:0L,
            isNightTheme,style.primaryText)
        Text(
            text = title,
            color = style.primaryText,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
        )
    }
}

private data class ReaderMenuDecodedIcon(val request:ReaderMenuIconRequest,val bitmap:android.graphics.Bitmap)

@Composable
private fun ReaderMenuActionIcon(ref:ReadMenuButtonConfig.ButtonRef,iconRes:Int,customIconPath:String?,
    revision:Long,isNightTheme:Boolean,tint:Color) {
    val path=readerMenuIconPath(ref,customIconPath,isNightTheme)
    val modifier=Modifier.size(22.dp)
    val colorFilter=ColorFilter.tint(tint,BlendMode.SrcIn)
    // Builtin vectors take the ordinary Compose draw path; no ImageView,
    // native layout child, file read or effect per stock button.
    if(path==null) {
        Image(painterResource(readerMenuComposeFallbackRes(iconRes)),contentDescription=null,
            modifier=modifier,contentScale=ContentScale.Inside,colorFilter=colorFilter)
        return
    }
    val request=ReaderMenuIconRequest(path,revision)
    val decoded by produceState<ReaderMenuDecodedIcon?>(initialValue=null,request) {
        value=null
        val bitmap=ReadMenuButtonIconHelper.composeBitmap(request.path,revision=request.revision)
        value=bitmap?.let{ReaderMenuDecodedIcon(request,it)}
    }
    // A previous request cannot draw after a theme/icon path change, even
    // before the new producer runs. Fixed size preserves the actual row geometry.
    val current=decoded?.takeIf{it.request==request}?.bitmap
    if(current!=null)Image(current.asImageBitmap(),contentDescription=null,
        modifier=modifier,contentScale=ContentScale.Inside,colorFilter=colorFilter)
    else Image(painterResource(readerMenuComposeFallbackRes(iconRes)),contentDescription=null,
        modifier=modifier,contentScale=ContentScale.Inside,colorFilter=colorFilter)
}

@Composable
fun ReadMenuDivider(
    style: AppDialogStyle,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(style.stroke.copy(alpha = 0.3f))
    )
}

private fun readMenuButtonTitle(
    ref: ReadMenuButtonConfig.ButtonRef,
    customButtonMetadata: Map<Long, ReadMenuCustomButton>
): String {
    ref.titleOverride.trim().takeIf { it.isNotBlank() }?.let { return it }
    return when (ref.type) {
        ReadMenuButtonConfig.TYPE_CUSTOM -> {
            ref.id.toLongOrNull()
                ?.let { customButtonMetadata[it]?.displayName() }
                ?: ref.id
        }
        else -> when (ref.id) {
            ReadMenuButtonConfig.Builtin.SEARCH -> "搜索"
            ReadMenuButtonConfig.Builtin.AUTO_PAGE -> "自动"
            ReadMenuButtonConfig.Builtin.REPLACE_RULE -> "替换"
            ReadMenuButtonConfig.Builtin.NIGHT_THEME -> "夜间"
            ReadMenuButtonConfig.Builtin.CATALOG -> "目录"
            ReadMenuButtonConfig.Builtin.READ_ALOUD -> "朗读"
            ReadMenuButtonConfig.Builtin.READ_STYLE -> "界面"
            ReadMenuButtonConfig.Builtin.SETTING -> "设置"
            ReadMenuButtonConfig.Builtin.READ_ASSISTANT -> "助手"
            ReadMenuButtonConfig.Builtin.AI_SUMMARY -> "AI"
            ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES -> "段落"
            ReadMenuButtonConfig.Builtin.BUBBLE -> "气泡"
            ReadMenuButtonConfig.Builtin.CHARACTERS -> "角色"
            else -> ref.id
        }
    }
}

private fun readMenuButtonIconRes(
    ref: ReadMenuButtonConfig.ButtonRef,
    autoPageActive: Boolean,
    isNightTheme: Boolean
): Int {
    if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) return R.drawable.ic_custom
    return when (ref.id) {
        ReadMenuButtonConfig.Builtin.SEARCH -> R.drawable.ic_search
        ReadMenuButtonConfig.Builtin.AUTO_PAGE -> {
            if (autoPageActive) R.drawable.ic_auto_page_stop else R.drawable.ic_auto_page
        }
        ReadMenuButtonConfig.Builtin.REPLACE_RULE -> R.drawable.ic_find_replace
        ReadMenuButtonConfig.Builtin.NIGHT_THEME -> {
            if (isNightTheme) R.drawable.ic_daytime else R.drawable.ic_brightness
        }
        ReadMenuButtonConfig.Builtin.CATALOG -> R.drawable.ic_toc
        ReadMenuButtonConfig.Builtin.READ_ALOUD -> R.drawable.ic_read_aloud
        ReadMenuButtonConfig.Builtin.READ_STYLE -> R.drawable.ic_interface_setting
        ReadMenuButtonConfig.Builtin.SETTING -> R.drawable.ic_settings
        ReadMenuButtonConfig.Builtin.READ_ASSISTANT -> R.drawable.ic_bottom_ai_assistant
        ReadMenuButtonConfig.Builtin.AI_SUMMARY -> R.drawable.ic_bottom_ai
        ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES -> R.drawable.ic_code
        ReadMenuButtonConfig.Builtin.BUBBLE -> R.drawable.ic_bubble_chart
        ReadMenuButtonConfig.Builtin.CHARACTERS -> R.drawable.ic_bottom_person
        else -> R.drawable.ic_custom
    }
}

private fun buildOverflowActions(
    isLocalBook: Boolean,
    isEpub: Boolean,
    supportsReplaceRules: Boolean,
    onAddBookmarkClick: () -> Unit,
    onEditContentClick: () -> Unit,
    onPageAnimClick: () -> Unit,
    onMenuEditClick: () -> Unit,
    onGetProgressClick: () -> Unit,
    onCoverProgressClick: () -> Unit,
    onReverseContentClick: () -> Unit,
    onSimulatedReadingClick: () -> Unit,
    onChangeReplaceRuleClick: () -> Unit,
    onSameTitleRemovedClick: () -> Unit,
    onReSegmentClick: () -> Unit,
    onImageStyleClick: () -> Unit,
    onUpdateTocClick: () -> Unit,
    onParagraphRuleClick: () -> Unit,
    onHighlightRuleClick: () -> Unit,
    onEffectiveReplacesClick: () -> Unit,
    onLogClick: () -> Unit,
    onHelpClick: () -> Unit
): List<ModernActionPopup.Action> {
    val actions = mutableListOf<ModernActionPopup.Action>()
    actions.add(ModernActionPopup.Action(title = "添加书签", invoke = onAddBookmarkClick))
    if (!isEpub) actions.add(ModernActionPopup.Action(title = "编辑内容", invoke = onEditContentClick))
    actions.add(ModernActionPopup.Action(title = "翻页动画", invoke = onPageAnimClick))
    actions.add(ModernActionPopup.Action(title = "菜单编辑", invoke = onMenuEditClick))
    if (!isLocalBook) {
        actions.add(ModernActionPopup.Action(title = "拉取云端进度", invoke = onGetProgressClick))
        actions.add(ModernActionPopup.Action(title = "覆盖云端进度", invoke = onCoverProgressClick))
    }
    if (!isEpub) actions.add(ModernActionPopup.Action(title = "反转内容", invoke = onReverseContentClick))
    actions.add(ModernActionPopup.Action(title = "模拟追读", invoke = onSimulatedReadingClick))
    if (supportsReplaceRules) {
        val isReplaceEnabled = io.legado.app.model.ReadBook.book?.getUseReplaceRule() == true
        actions.add(ModernActionPopup.Action(
            title = "替换净化",
            checked = isReplaceEnabled,
            persistent = true,
            invoke = onChangeReplaceRuleClick
        ))
    }
    if (!isEpub) {
    val isSameTitleRemoved = io.legado.app.model.ReadBook.curTextChapter?.sameTitleRemoved == true
    actions.add(ModernActionPopup.Action(
        title = "移除重复标题",
        checked = isSameTitleRemoved,
        persistent = true,
        invoke = onSameTitleRemovedClick
    ))
    val isReSegment = io.legado.app.model.ReadBook.book?.getReSegment() == true
    actions.add(ModernActionPopup.Action(
        title = "重新分段",
        checked = isReSegment,
        persistent = true,
        invoke = onReSegmentClick
    ))
    actions.add(ModernActionPopup.Action(title = "图片样式", invoke = onImageStyleClick))
    }
    actions.add(ModernActionPopup.Action(title = "更新目录", invoke = onUpdateTocClick))
    if (!isEpub) {
        actions.add(ModernActionPopup.Action(title = "段落规则", invoke = onParagraphRuleClick))
    }
    actions.add(ModernActionPopup.Action(title = "高亮规则", invoke = onHighlightRuleClick))
    if (!isEpub) actions.add(ModernActionPopup.Action(title = "起效的替换", invoke = onEffectiveReplacesClick))
    actions.add(ModernActionPopup.Action(title = "日志", invoke = onLogClick))
    actions.add(ModernActionPopup.Action(title = "帮助", invoke = onHelpClick))
    return actions
}
