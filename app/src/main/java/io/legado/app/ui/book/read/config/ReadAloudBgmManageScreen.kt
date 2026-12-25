package io.legado.app.ui.book.read.config

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.AppSettingDensity
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.appUsesMiuix
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadAloudBgmManageScreen(
    state: BgmManagementPresentation,
    onBack: () -> Unit,
    onAssetType: (String) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onAddGroup: () -> Unit,
    onManageGroups: () -> Unit,
    onToggleGroup: (String, Long) -> Unit,
    onSelectGroup: (String, Long) -> Unit,
    onTrackClick: (String, Long) -> Unit,
    onTrackLongClick: (String, Long) -> Unit,
    onToggleTrack: (String, Long) -> Unit,
    onMoveSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onCancelSelection: () -> Unit
) {
    val palette = rememberAppManagementPalette()
    val context = LocalContext.current
    // BaseActivity supplies the image/window background, but a normal page
    // uses the same native semantic surface as its app chrome. Only an
    // actually usable, explicitly configured wallpaper remains transparent.
    val page = if (!AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context))
        Color.Transparent else palette.settings.page
    val label = if (state.assetType == ReadAloudBgmTrack.TYPE_SFX) "音效" else "配乐"
    val listState = rememberLazyListState()
    // Keep one lazy host; reset its position on a real scope change. Keys
    // include scope and entity kind/ID, so no holder from BGM can become SFX.
    LaunchedEffect(state.assetType) { listState.scrollToItem(0) }
    Column(
        Modifier.fillMaxSize().background(page)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxWidth().background(palette.settings.page)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            AppChromeTopBar(
                title = "智能音频", color = palette.settings.page,
                contentColor = palette.settings.primaryText, palette = palette, onBack = onBack
            ) {
                AppChromeOverflow(
                    actionsProvider = {
                        listOf(
                            AppManagementMenuAction("导入", enabled = !state.importing, onClick = onImport),
                            AppManagementMenuAction("导出 ZIP", enabled = !state.importing, onClick = onExport),
                            AppManagementMenuAction("新增分组", enabled = !state.importing, onClick = onAddGroup),
                            AppManagementMenuAction("管理分组", enabled = !state.importing, onClick = onManageGroups)
                        )
                    }, palette = palette, enabled = !state.importing, label = "智能音频菜单"
                )
            }
            BgmAssetTabs(state.assetType, state.importing, palette, onAssetType)
        }
        if (state.summary.isNotBlank()) {
            Text(
                text = state.summary, color = palette.settings.secondaryText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("bgm-list-${state.assetType}"),
            contentPadding = PaddingValues(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(state.rows, key = { row -> when (row) {
                is BgmAudioRow.GroupHeader -> "${state.assetType}:group:${row.group.id}"
                is BgmAudioRow.TrackItem -> "${state.assetType}:track:${row.track.id}"
            } }, contentType = { if (it is BgmAudioRow.GroupHeader) "group" else "track" }) { row ->
                val usable = !state.importing
                when(row) {
                    is BgmAudioRow.GroupHeader -> AppManagementListRow(
                        title = row.group.displayName(),
                        subtitle = buildList {
                            add("${row.count} 个$label")
                            if (row.selectedCount > 0) add("已选 ${row.selectedCount}")
                        }.joinToString(" · "),
                        palette = palette,
                        modifier = Modifier.semantics {
                            stateDescription = if (row.expanded) "已展开" else "已折叠"
                            if (!usable) disabled()
                        },
                        leadingContent = {
                            Icon(painterResource(if (row.expanded) R.drawable.ic_expand_more else R.drawable.ic_arrow_right),
                                contentDescription = null, tint = palette.settings.secondaryText,
                                modifier = Modifier.size(24.dp))
                            Spacer(Modifier.size(8.dp))
                        },
                        selectionVisible = false, titleMaxLines = 3, subtitleMaxLines = 2,
                        minHeight = 48.dp, drawPanelImage = false,
                        onClick = if (usable) ({ onToggleGroup(state.assetType, row.group.id) }) else null,
                        onLongClick = if (usable) ({ onSelectGroup(state.assetType, row.group.id) }) else null
                    )
                    is BgmAudioRow.TrackItem -> {
                        val track = row.track
                        AppManagementListRow(
                            title = track.displayName(),
                            subtitle = buildList {
                                add(row.groupName)
                                add(track.assetTypeLabel())
                                if (track.tags.isNotBlank()) add(track.tags)
                                add("音量 ${(track.defaultVolume * 100).toInt().coerceIn(0,100)}%")
                                if (track.durationMs > 0) add("${track.durationMs / 1000}s")
                            }.joinToString(" · "),
                            palette = palette, modifier = Modifier.padding(start = 12.dp).semantics {
                                if (!usable) disabled()
                            },
                            selected = track.id in state.selectedIds,
                            selectionVisible = state.selectedIds.isNotEmpty(),
                            onToggleSelection = if (usable) ({ onToggleTrack(state.assetType, track.id) }) else null,
                            titleMaxLines = 3, subtitleMaxLines = Int.MAX_VALUE,
                            minHeight = 48.dp, drawPanelImage = false,
                            onClick = if (usable) ({ onTrackClick(state.assetType, track.id) }) else null,
                            onLongClick = if (usable) ({ onTrackLongClick(state.assetType, track.id) }) else null
                        )
                    }
                }
            }
        }
        if (state.selectedIds.isNotEmpty() && !state.importing) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().background(palette.settings.page)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LegadoMiuixActionButton("批量分组", palette.miuix, onMoveSelected,
                    minWidth = AppSettingDensity.MinTouch, minHeight = AppSettingDensity.MinTouch)
                LegadoMiuixActionButton("删除", palette.miuix, onDeleteSelected, danger = true,
                    minWidth = AppSettingDensity.MinTouch, minHeight = AppSettingDensity.MinTouch)
                LegadoMiuixActionButton("取消选择", palette.miuix, onCancelSelection,
                    minWidth = AppSettingDensity.MinTouch, minHeight = AppSettingDensity.MinTouch)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BgmAssetTabs(assetType: String, importing: Boolean, palette: AppManagementPalette, onAssetType: (String) -> Unit) {
    val entries = listOf(ReadAloudBgmTrack.TYPE_BGM, ReadAloudBgmTrack.TYPE_SFX)
    val labels = listOf("配乐", "音效")
    val selected = entries.indexOf(assetType).coerceAtLeast(0)
    if (appUsesMiuix()) {
        val scheme = MaterialTheme.colorScheme
        TabRowWithContour(
            tabs = labels, selectedTabIndex = selected,
            onTabSelected = { if (!importing) onAssetType(entries[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                .semantics { if (importing) disabled() },
            height = AppSettingDensity.MinTouch, minWidth = 96.dp, maxWidth = 180.dp, cornerRadius = 24.dp,
            colors = TabRowDefaults.tabRowColors(backgroundColor = Color.Transparent,
                contentColor = scheme.onSurfaceVariant, selectedBackgroundColor = scheme.onSurface,
                selectedContentColor = scheme.surface)
        )
    } else {
        PrimaryTabRow(selectedTabIndex = selected, containerColor = Color.Transparent,
            contentColor = palette.settings.accent, divider = {}) {
            labels.forEachIndexed { i, label ->
                Tab(selected = i == selected, onClick = { onAssetType(entries[i]) }, enabled = !importing,
                    selectedContentColor = palette.settings.accent,
                    unselectedContentColor = palette.settings.secondaryText,
                    modifier = Modifier.heightIn(min = AppSettingDensity.MinTouch)
                        .testTag("bgm-tab-${entries[i]}"),
                    text = { Text(label, style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis) })
            }
        }
    }
}
