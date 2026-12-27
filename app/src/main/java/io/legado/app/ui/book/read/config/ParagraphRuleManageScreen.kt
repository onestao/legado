package io.legado.app.ui.book.read.config

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.ui.widget.compose.AppManagementAction
import io.legado.app.ui.widget.compose.AppManagementIconAction
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementScaffold
import io.legado.app.ui.widget.compose.LocalAppManagementMenuObserver
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Native shared list chrome; only the existing Activity performs DAO and reader operations. */
@Composable
internal fun ParagraphRuleManageScreen(
    rules: List<ParagraphRule>,
    enabledIds: Set<Long>,
    hasBook: Boolean,
    loaded: Boolean,
    loading: Boolean,
    busy: Boolean,
    dragging: Boolean,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    onHelp: () -> Unit,
    onToggle: (ParagraphRule, Boolean) -> Unit,
    onLogin: (ParagraphRule) -> Unit,
    onActions: (ParagraphRule, Boolean) -> Unit,
    onBeginDrag: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onEndDrag: () -> Unit,
    rootFrameEpoch: Int = 0,
    onRootFrame: (Int, Boolean) -> Unit = { _, _ -> },
    onMenuLease: ((Any, Boolean) -> Unit)? = null,
) {
    val canChangeData = loaded && !loading && !busy && !dragging
    val focus = LocalFocusManager.current
    val palette = rememberAppManagementPalette()
    val context = LocalContext.current
    val useImage = remember(context, palette.settings.themeSignature, AppConfig.isEInkMode) {
        !AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context)
    }
    val lazyState = rememberLazyListState()
    val orderKeys = remember(rules) { rules.map { it.id } }
    var settledKeys by remember { mutableStateOf<List<Long>?>(null) }
    val layoutMatches by remember(lazyState, orderKeys) {
        derivedStateOf {
            val visible = lazyState.layoutInfo.visibleItemsInfo
            orderKeys.isEmpty() || visible.isNotEmpty() &&
                visible.all { item -> orderKeys.getOrNull(item.index) == item.key }
        }
    }
    // Same validated relationship as HighlightRuleManage: keep one mounted LazyList,
    // retain its key identity during drag, and reopen actions only for the committed keys.
    LaunchedEffect(orderKeys, dragging) {
        if (dragging) settledKeys = null
        else {
            withFrameNanos { }
            settledKeys = orderKeys
        }
    }
    val canInteract = canChangeData && settledKeys == orderKeys && layoutMatches
    // A committed composition with current layout keys, not a hardware
    // draw receipt. Actual Android window evidence is verified separately.
    SideEffect { onRootFrame(rootFrameEpoch, canInteract) }
    val reorderState = rememberReorderableLazyListState(lazyState) { from, to -> onMove(from.index, to.index) }
    val menu = listOf(
        AppManagementMenuAction(stringResource(R.string.import_str), enabled = canChangeData, onClick = onImport),
        AppManagementMenuAction(stringResource(R.string.help), onClick = onHelp)
    )
    CompositionLocalProvider(LocalAppManagementMenuObserver provides onMenuLease) {
    AppManagementScaffold(
        title = stringResource(R.string.paragraph_rule_manage),
        selectedCount = 0,
        totalCount = rules.size,
        modifier = Modifier.background(if (useImage) Color.Transparent else palette.settings.page),
        palette = palette,
        topActions = listOfNotNull(
            if (canChangeData) AppManagementAction(stringResource(R.string.add), R.drawable.ic_add,
                onClick = { focus.clearFocus(); onAdd() }) else null,
            AppManagementAction(stringResource(R.string.more_menu), R.drawable.ic_more_vert, menuActions = { menu })
        ),
        onBack = onBack
    ) { colors ->
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            // Leave a usable text column on 320dp and large-font devices without losing login.
            // The same action moves into the existing More dialog on compact screens.
            val inlineLogin = maxWidth >= 380.dp && LocalDensity.current.fontScale <= 1.2f
            val showFastScroller = maxWidth >= 390.dp && rules.size > 15
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                val retry = !loaded && !loading && !busy
                val summary = stringResource(when {
                    !loaded && loading -> R.string.data_loading
                    retry -> R.string.load_error_retry
                    !hasBook -> R.string.paragraph_rule_no_book_hint
                    rules.isEmpty() -> R.string.paragraph_rule_empty
                    else -> R.string.paragraph_rule_manage_summary
                })
                Text(summary, color = colors.settings.secondaryText,
                    fontFamily = colors.settings.bodyFontFamily, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth()
                        .then(if (retry) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onRetry) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 8.dp).testTag("paragraph-summary"))
                Box(Modifier.weight(1f).fillMaxSize()) {
                    // Do not replace this subtree while Room data is empty on first load or recreation.
                    AppManagementLazyColumn(
                        palette = colors, state = lazyState, modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                        showFastScroller = showFastScroller, reserveFastScrollerSpace = showFastScroller
                    ) {
                        items(rules, key = { it.id }, contentType = { "paragraphRule" }) { rule ->
                            ReorderableItem(
                                reorderState, key = rule.id,
                                animateItemModifier = if (dragging && !AppConfig.isEInkMode) Modifier.animateItem() else Modifier
                            ) {
                                val index = rules.indexOfFirst { it.id == rule.id }
                                val enabled = rule.id in enabledIds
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
                                    if (index < rules.lastIndex) add(CustomAccessibilityAction(moveDown) { move(1) })
                                } else emptyList()
                                // Only the title and current-book state are rendered. Script, variables
                                // and login credentials never appear in list rows.
                                AppManagementListRow(
                                    title = rule.displayName(),
                                    subtitle = stringResource(if (enabled) R.string.paragraph_rule_enabled_for_book
                                        else R.string.paragraph_rule_disabled_for_book),
                                    palette = colors,
                                    modifier = Modifier.testTag("paragraph-rule:${rule.id}")
                                        .semantics { if (!canInteract) disabled() },
                                    selectionVisible = false, titleMaxLines = 2, subtitleMaxLines = 2,
                                    minHeight = 64.dp, drawPanelImage = false,
                                    // Always retain the interactive Card. Switching branch during a drag
                                    // removes its pointer handler; the callbacks themselves are guarded.
                                    onClick = { if (canInteract) { focus.clearFocus(); onActions(rule, !inlineLogin) } },
                                    onMore = { if (canInteract) { focus.clearFocus(); onActions(rule, !inlineLogin) } },
                                    trailingBeforeSwitch = {
                                        if (inlineLogin) AppManagementIconAction(
                                            iconRes = R.drawable.ic_bottom_person_e,
                                            contentDescription = stringResource(R.string.login),
                                            tint = colors.settings.primaryText,
                                            modifier = Modifier.testTag("paragraph-login:${rule.id}")
                                                .semantics { if (!canInteract) disabled() },
                                            onClick = { if (canInteract) { focus.clearFocus(); onLogin(rule) } }
                                        )
                                        LegadoMiuixSwitch(
                                            checked = enabled, onCheckedChange = { if (canInteract) onToggle(rule, it) },
                                            palette = colors.miuix, enabled = canInteract,
                                            modifier = Modifier.testTag("paragraph-toggle:${rule.id}")
                                        )
                                    },
                                    leadingContent = {
                                        Box(Modifier.size(48.dp)
                                            .longPressDraggableHandle(
                                                enabled = canInteract || dragging,
                                                onDragStarted = { focus.clearFocus(); onBeginDrag() },
                                                onDragStopped = { onEndDrag() }
                                            ).semantics { customActions = accessibleMoves }
                                            .testTag("paragraph-drag:${rule.id}"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.sort),
                                                tint = colors.settings.secondaryText, modifier = Modifier.size(22.dp))
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
