package io.legado.app.ui.book.read.config

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.ui.widget.compose.AppManagementAction
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementScaffold
import io.legado.app.ui.widget.compose.LocalAppManagementMenuObserver
import io.legado.app.ui.widget.compose.LocalAppManagementSearchFocusObserver
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Shared native list chrome, no copy of rule filtering/storage/validation logic. */
@Composable
internal fun HighlightRuleManageScreen(
    allRules: List<HighlightRule>,
    visibleRules: List<HighlightRule>,
    query: String,
    bookUrl: String?,
    loaded: Boolean,
    loading: Boolean,
    busy: Boolean,
    dragging: Boolean,
    onBack: () -> Unit,
    onQuery: (String) -> Unit,
    onAdd: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onHelp: () -> Unit,
    onAssets: () -> Unit,
    onEdit: (HighlightRule) -> Unit,
    onToggle: (HighlightRule) -> Unit,
    onActions: (HighlightRule) -> Unit,
    onBeginDrag: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onEndDrag: () -> Unit,
    rootFrameEpoch: Int = 0,
    onRootFrame: (Int, Boolean) -> Unit = { _, _ -> },
    onMenuLease: ((Any, Boolean) -> Unit)? = null,
    onSearchFocus: ((Any, Boolean) -> Unit)? = null,
) {
    val canChangeData = loaded && !loading && !busy && !dragging
    val focus = LocalFocusManager.current
    val palette = rememberAppManagementPalette()
    val context = LocalContext.current
    val useImage = remember(context, palette.settings.themeSignature, AppConfig.isEInkMode) {
        !AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context)
    }
    val lazyState = rememberLazyListState()
    val orderKeys = remember(visibleRules) { visibleRules.map { it.id } }
    var settledKeys by remember { mutableStateOf<List<String>?>(null) }
    val layoutMatches by remember(lazyState, orderKeys) {
        derivedStateOf {
            val visible = lazyState.layoutInfo.visibleItemsInfo
            orderKeys.isEmpty() || visible.isNotEmpty() &&
                visible.all { item -> orderKeys.getOrNull(item.index) == item.key }
        }
    }
    // No polling or fixed timeout: block stale row positions until this model's
    // first frame is committed and LazyList's real visible keys/indexes agree.
    // Ordinary scrolling does not restart this effect.
    LaunchedEffect(orderKeys, dragging) {
        if (dragging) {
            settledKeys = null
        } else {
            withFrameNanos { }
            settledKeys = orderKeys
        }
    }
    val canInteract = canChangeData && settledKeys == orderKeys && layoutMatches
    // A committed composition with current layout keys, not a hardware
    // draw receipt. Actual Android window evidence is verified separately.
    SideEffect { onRootFrame(rootFrameEpoch, canInteract) }
    var lastQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (lastQuery != query) {
            lastQuery = query
            lazyState.scrollToItem(0)
        }
    }
    val reorderState = rememberReorderableLazyListState(lazyState) { from, to -> onMove(from.index, to.index) }
    val menu = listOf(
        AppManagementMenuAction(stringResource(R.string.import_str), enabled = canChangeData, onClick = onImport),
        AppManagementMenuAction(stringResource(R.string.export_str), enabled = canChangeData && allRules.isNotEmpty(), onClick = onExport),
        AppManagementMenuAction(stringResource(R.string.help), onClick = onHelp),
        AppManagementMenuAction(stringResource(R.string.reader_assets_title), onClick = onAssets)
    )
    CompositionLocalProvider(LocalAppManagementSearchFocusObserver provides onSearchFocus,
        LocalAppManagementMenuObserver provides onMenuLease) {
    AppManagementScaffold(
        title = stringResource(R.string.highlight_rule_manage),
        selectedCount = 0, totalCount = allRules.size,
        modifier = Modifier.background(if (useImage) Color.Transparent else palette.settings.page),
        palette = palette,
        searchQuery = query,
        searchHint = stringResource(R.string.highlight_rule_search_hint),
        onSearchChange = { if (!busy && !dragging) onQuery(it.take(512)) },
        topActions = listOfNotNull(
            if (canChangeData) AppManagementAction(stringResource(R.string.add), R.drawable.ic_add,
                onClick = { focus.clearFocus(); onAdd() }) else null,
            AppManagementAction(stringResource(R.string.more_menu), R.drawable.ic_more_vert,
                menuActions = { menu })
        ),
        onBack = onBack
    ) { palette ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                val summary = if (query.isBlank()) stringResource(R.string.highlight_rule_summary,
                    allRules.size, allRules.count { it.enabled })
                else stringResource(R.string.highlight_rule_search_summary, visibleRules.size, allRules.size)
                Text(summary, color = palette.settings.secondaryText,
                    fontFamily = palette.settings.bodyFontFamily, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("highlight-summary"))
                // Keep the actual LazyColumn hosted even while the async store load is empty.
                // This allows its normal restored state to settle before the records arrive.
                Box(Modifier.weight(1f).fillMaxSize()) {
                    AppManagementLazyColumn(
                    palette = palette, state = lazyState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                    showFastScroller = visibleRules.size > 15,
                    reserveFastScrollerSpace = visibleRules.size > 15
                ) {
                    items(visibleRules, key = { it.id }, contentType = { "highlightRule" }) { rule ->
                        ReorderableItem(
                            reorderState,
                            key = rule.id,
                            // Keep the library's neighbor motion during an actual gesture.
                            // Once dropped, release the lazy placement animation so the durable
                            // key's visual/touch location cannot remain in its previous slot.
                            animateItemModifier = if (dragging && !AppConfig.isEInkMode) Modifier.animateItem() else Modifier
                        ) {
                            val scopeLabel = stringResource(when {
                                rule.global -> R.string.highlight_rule_global
                                rule.bookUrl == bookUrl && bookUrl != null -> R.string.highlight_rule_this_book
                                rule.bookUrl == null -> R.string.highlight_rule_unbound
                                else -> R.string.highlight_rule_other_book
                            })
                            val subtitle = listOf(rule.groupName, scopeLabel,
                                if (rule.titleOnly) stringResource(R.string.highlight_rule_title) else "",
                                if (rule.importWarning.isNotBlank()) stringResource(R.string.highlight_rule_has_notice) else ""
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            val index = visibleRules.indexOfFirst { it.id == rule.id }
                            val moveUp = stringResource(R.string.move_up)
                            val moveDown = stringResource(R.string.move_down)
                            val accessibleMoves = if (canInteract) buildList {
                                fun move(delta: Int): Boolean {
                                    focus.clearFocus()
                                    onBeginDrag()
                                    onMove(index, index + delta)
                                    onEndDrag()
                                    return true
                                }
                                if (index > 0) add(CustomAccessibilityAction(moveUp) { move(-1) })
                                if (index < visibleRules.lastIndex) add(CustomAccessibilityAction(moveDown) { move(1) })
                            } else emptyList()
                            AppManagementListRow(
                                title = rule.displayName(), subtitle = subtitle, palette = palette,
                                modifier = Modifier.testTag("highlight-rule:${rule.id}")
                                    .semantics { if (!canInteract) disabled() },
                                selectionVisible = false, titleMaxLines = 2, subtitleMaxLines = 3,
                                minHeight = 64.dp, drawPanelImage = false,
                                // Preserve the native interactive Card subtree while a drag is active.
                                // Switching to a passive Card detaches the pointer handler mid-gesture.
                                onClick = { if (canInteract) { focus.clearFocus(); onEdit(rule) } },
                                onMore = { if (canInteract) { focus.clearFocus(); onActions(rule) } },
                                trailingBeforeSwitch = {
                                    LegadoMiuixSwitch(rule.enabled, { if (canInteract) onToggle(rule) },
                                        palette.miuix, enabled = canInteract,
                                        modifier = Modifier.testTag("highlight-toggle:${rule.id}"))
                                },
                                leadingContent = {
                                    Box(
                                        Modifier.size(48.dp)
                                            .longPressDraggableHandle(
                                                enabled = canInteract || dragging,
                                                onDragStarted = { focus.clearFocus(); onBeginDrag() },
                                                onDragStopped = { onEndDrag() }
                                            )
                                            .semantics { customActions = accessibleMoves }
                                            .testTag("highlight-drag:${rule.id}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(painterResource(R.drawable.ic_drag_handle),
                                            stringResource(R.string.sort),
                                            tint = palette.settings.secondaryText, modifier = Modifier.size(22.dp))
                                    }
                                }
                            )
                        }
                    }
                    }
                    if (visibleRules.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(when {
                                !loaded && loading -> R.string.highlight_rule_loading
                                !loaded -> R.string.highlight_rule_load_failed
                                query.isNotBlank() -> R.string.highlight_rule_search_empty
                                else -> R.string.highlight_rule_empty
                            }), color = palette.settings.secondaryText,
                                fontFamily = palette.settings.bodyFontFamily, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    }
    }
}
