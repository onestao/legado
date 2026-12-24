package io.legado.app.ui.rss.source.manage

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import io.legado.app.ui.management.RemainingPageSummary
import io.legado.app.ui.management.RemainingPageEmpty
import io.legado.app.ui.management.RemainingPageUiPolicy
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.data.entities.RssSource
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun RssSourceScreen(
    sources: List<RssSource>,
    selectedUrls: Set<String>,
    isSelectMode: Boolean,
    reorderEnabled: Boolean,
    onReorder: (List<RssSource>) -> Unit,
    onToggleSelect: (RssSource) -> Unit,
    onToggleEnabled: (RssSource, Boolean) -> Unit,
    onEdit: (RssSource) -> Unit,
    sourceMenuActions: (RssSource) -> List<AppManagementMenuAction>
) {
    val palette = rememberAppManagementPalette()
    val lazyListState = rememberLazyListState()
    val sourceSnapshot = sources.toList()
    val sourcesSignature = sourceSnapshot.joinToString(separator = "\u001F") {
        listOf(
            it.sourceUrl,
            it.sourceName,
            it.sourceGroup.orEmpty(),
            it.sourceComment.orEmpty(),
            it.enabled,
            it.customOrder,
            it.loginUrl.orEmpty(),
            it.type
        ).joinToString(separator = "\u001E")
    }
    var orderedSources by remember { mutableStateOf(sourceSnapshot, referentialEqualityPolicy()) }
    LaunchedEffect(reorderEnabled, sourcesSignature) {
        orderedSources = sourceSnapshot
    }
    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        orderedSources = orderedSources.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    @Composable
    fun itemRow(source: RssSource, dragHandle: (@Composable () -> Unit)? = null) {
        RssSourceItemRow(
            source = source,
            palette = palette,
            isSelected = source.sourceUrl in selectedUrls,
            isSelectMode = isSelectMode,
            onToggleSelect = { onToggleSelect(source) },
            onToggleEnabled = { enabled -> onToggleEnabled(source, enabled) },
            onEdit = { onEdit(source) },
            moreActions = sourceMenuActions(source),
            dragHandle = dragHandle
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
        RemainingPageSummary(sources.size, sources.count { it.enabled }, palette)
        if (sources.isEmpty()) {
            RemainingPageEmpty(palette, stringResource(R.string.p7_empty_rss_sources))
        } else AppManagementLazyColumn(
        palette = palette,
        modifier = Modifier.weight(1f).fillMaxSize(),
        state = lazyListState,
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        if (reorderEnabled) {
            items(
                items = orderedSources,
                key = { it.sourceUrl },
                contentType = { "rssSource" }
            ) { source ->
                ReorderableItem(reorderState, key = source.sourceUrl) {
                    itemRow(source) {
                        Box(Modifier.size(48.dp).draggableHandle(onDragStopped = { onReorder(orderedSources) }),
                            contentAlignment = Alignment.Center) {
                            Icon(painter = painterResource(R.drawable.ic_drag_handle),
                                contentDescription = stringResource(R.string.sort), tint = palette.settings.secondaryText,
                                modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        } else {
            items(
                items = sources,
                key = { it.sourceUrl },
                contentType = { "rssSource" }
            ) { source ->
                itemRow(source)
            }
        }
    }
    }
    }
}

@Composable
private fun RssSourceItemRow(
    source: RssSource,
    palette: AppManagementPalette,
    isSelected: Boolean,
    isSelectMode: Boolean,
    onToggleSelect: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    moreActions: List<AppManagementMenuAction>,
    dragHandle: (@Composable () -> Unit)? = null
) {
    AppManagementListRow(
        title = source.sourceName,
        subtitle = listOfNotNull(
            source.sourceGroup?.takeIf { it.isNotBlank() }?.let { RemainingPageUiPolicy.preview(it, 80) },
            source.sourceComment?.takeIf { it.isNotBlank() }?.let { RemainingPageUiPolicy.preview(it, 120) },
            if (!source.loginUrl.isNullOrBlank()) stringResource(R.string.p7_source_login_configured) else null,
        ).joinToString(" · "),
        palette = palette,
        selected = isSelected,
        selectionVisible = isSelectMode,
        animatedSelection = true,
        reserveSelectionSlot = isSelectMode,
        onToggleSelection = onToggleSelect,
        switchChecked = source.enabled,
        onSwitchChange = onToggleEnabled,
        titleMaxLines = 2,
        subtitleMaxLines = 3,
        minHeight = 64.dp,
        drawPanelImage = false,
        onClick = {
            if (isSelectMode) onToggleSelect() else onEdit()
        },
        onLongClick = onToggleSelect,
        onEdit = onEdit,
        moreActions = moreActions,
        leadingContent = dragHandle
    )
}
