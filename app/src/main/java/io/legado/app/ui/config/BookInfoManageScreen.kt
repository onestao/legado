package io.legado.app.ui.config

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.BookInfoComponentItem
import io.legado.app.help.config.BookInfoPageStyle
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.AppListSpacing
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.appUsesMiuix
import io.legado.app.ui.widget.compose.AppNativeSectionSurface
import io.legado.app.ui.widget.compose.AppSettingDensity

@Composable
internal fun BookInfoManageScreen(
    style: BookInfoPageStyle,
    components: List<BookInfoComponentItem>,
    onStyleChanged: (BookInfoPageStyle) -> Unit,
    onComponentToggle: (Int, Boolean) -> Unit,
    onReset: () -> Unit,
    onMoveItem: (Int, Int) -> Unit
) {
    val palette = rememberAppManagementPalette()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.settings.page)
    ) {
        // Tab bar
        StyleTabBar(
            style = style,
            palette = palette,
            onStyleChanged = onStyleChanged
        )

        // The description remains accessible without reserving a large fixed header.
        // Summary text
        val summaryText = when (style) {
            BookInfoPageStyle.CLASSIC -> stringResource(R.string.book_info_components_hint)
            BookInfoPageStyle.IMMERSIVE_COMPOSE -> stringResource(R.string.book_info_style_immersive_hint)
        }
        Text(
            text = summaryText,
            color = palette.settings.secondaryText,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )

        when (style) {
            BookInfoPageStyle.CLASSIC -> {
                // Reuse the existing project reorderable library; the existing Activity
                // owns persist-on-move. Previously onMoveItem and the drag glyph were unconnected.
                val listState = rememberLazyListState()
                val reorderState = rememberReorderableLazyListState(listState) { from, to ->
                    if (from.index != to.index) onMoveItem(from.index, to.index)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(components, key = { _, item -> item.type.name }) { index, item ->
                        ReorderableItem(reorderState, key = item.type.name) {
                            val up = stringResource(R.string.move_up)
                            val down = stringResource(R.string.move_down)
                            val sort = stringResource(R.string.read_record_drag_sort)
                            val handle: @Composable () -> Unit = {
                                Box(
                                    Modifier.size(48.dp)
                                        .testTag("book-info-order-${item.type.name}")
                                        .draggableHandle()
                                        .semantics {
                                            customActions = buildList {
                                                if(index > 0) add(CustomAccessibilityAction(up) { onMoveItem(index, index - 1); true })
                                                if(index < components.lastIndex) add(CustomAccessibilityAction(down) { onMoveItem(index, index + 1); true })
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_drag_handle), sort,
                                        tint = palette.settings.secondaryText, modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            NativeBookInfoComponentRow(item, index, components.size, palette, handle) {
                                onComponentToggle(index, it)
                            }
                        }
                    }
                }
                LegadoMiuixActionButton(
                    text = stringResource(R.string.reset), palette = palette.miuix, onClick = onReset,
                    modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            BookInfoPageStyle.IMMERSIVE_COMPOSE -> {
                // Immersive info panel
                AppNativeSectionSurface(
                    palette = palette.settings,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                    Text(
                        text = stringResource(R.string.book_info_style_immersive_title),
                        color = palette.settings.primaryText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.book_info_style_immersive_desc),
                        color = palette.settings.secondaryText,
                        style = MaterialTheme.typography.bodySmall
                    )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StyleTabBar(
    style: BookInfoPageStyle, palette: AppManagementPalette,
    onStyleChanged: (BookInfoPageStyle) -> Unit
) {
    val styles = BookInfoPageStyle.entries
    val labels = listOf(stringResource(R.string.book_info_style_classic), stringResource(R.string.book_info_style_immersive))
    val index = styles.indexOf(style).coerceAtLeast(0)
    val scheme = MaterialTheme.colorScheme
    if(appUsesMiuix()) {
        TabRowWithContour(
            tabs = labels, selectedTabIndex = index, onTabSelected = { onStyleChanged(styles[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            height = 48.dp, minWidth = 96.dp, maxWidth = 180.dp, cornerRadius = 24.dp,
            colors = MiuixTabDefaults.tabRowColors(
                backgroundColor = Color.Transparent,
                contentColor = scheme.onSurfaceVariant,
                selectedBackgroundColor = scheme.onSurface,
                selectedContentColor = scheme.surface
            )
        )
    } else {
        PrimaryTabRow(selectedTabIndex = index, modifier = Modifier.fillMaxWidth(),
            containerColor = Color.Transparent, contentColor = palette.settings.accent, divider = {}) {
            labels.forEachIndexed { i,label ->
                Tab(selected = i == index, onClick = { onStyleChanged(styles[i]) },
                    selectedContentColor = palette.settings.accent,
                    unselectedContentColor = palette.settings.secondaryText,
                    text = { Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NativeBookInfoComponentRow(
    item: BookInfoComponentItem, index: Int, count: Int,
    palette: AppManagementPalette, handle: @Composable () -> Unit,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = palette.settings
    val title = stringResource(item.type.titleRes)
    val summary = stringResource(item.type.hintRes)
    val modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("book-info-row-${item.type.name}")
    if(appUsesMiuix()) {
        MiuixCard(modifier = Modifier.fillMaxWidth(),
            cornerRadius = if(index == 0 || index == count - 1) 16.dp else 4.dp,
            insideMargin = PaddingValues(0.dp),
            colors = MiuixCardDefaults.defaultColors(Color(colors.row), colors.primaryText)) {
            SuperSwitch(checked = item.enabled, onCheckedChange = onCheckedChange,
                title = title, modifier = modifier,
                titleColor = BasicComponentDefaults.titleColor(colors.primaryText, colors.disabledText),
                summary = summary, summaryColor = BasicComponentDefaults.summaryColor(colors.secondaryText, colors.disabledText),
                startAction = handle, insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
        }
    } else {
        val rowColor = Color(colors.row)
        SegmentedListItem(
            checked = item.enabled, onCheckedChange = onCheckedChange,
            modifier = modifier.semantics { role = Role.Switch },
            shapes = ListItemDefaults.segmentedShapes(index, count),
            colors = ListItemDefaults.segmentedColors(containerColor=rowColor,contentColor=colors.primaryText,
                supportingContentColor=colors.secondaryText,selectedContainerColor=rowColor,
                selectedContentColor=colors.primaryText,selectedSupportingContentColor=colors.secondaryText),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            leadingContent = handle,
            supportingContent = { Text(summary, color=colors.secondaryText, style=MaterialTheme.typography.bodySmall) },
            trailingContent = { Switch(checked=item.enabled,onCheckedChange=null,
                colors=SwitchDefaults.colors(checkedTrackColor=colors.accent, checkedThumbColor=palette.miuix.onAccent)) },
            content = { Text(title, color=colors.primaryText, style=MaterialTheme.typography.titleMedium) }
        )
    }
}
