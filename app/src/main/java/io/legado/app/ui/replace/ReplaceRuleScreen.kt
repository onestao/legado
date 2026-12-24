package io.legado.app.ui.replace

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
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun ReplaceRuleScreen(
    rules: List<ReplaceRule>,
    selected: Set<Long>,
    isSelectMode: Boolean,
    reorderEnabled: Boolean,
    onReorder: (List<ReplaceRule>) -> Unit,
    onSelectToggle: (ReplaceRule) -> Unit,
    onToggleEnabled: (ReplaceRule, Boolean) -> Unit,
    onEdit: (ReplaceRule) -> Unit,
    ruleMenuActions: (ReplaceRule) -> List<AppManagementMenuAction>
) {
    val palette = rememberAppManagementPalette()
    val lazyListState = rememberLazyListState()
    val rulesSnapshot = rules.toList()
    val rulesSignature = rulesSnapshot.joinToString(separator = "\u001F") { it.toString() }
    var orderedRules by remember {
        mutableStateOf(rulesSnapshot, referentialEqualityPolicy())
    }
    LaunchedEffect(reorderEnabled, rulesSignature) {
        orderedRules = rulesSnapshot
    }
    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        orderedRules = orderedRules.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    @Composable
    fun itemRow(rule: ReplaceRule, dragHandle: (@Composable () -> Unit)? = null) {
        ReplaceRuleItemRow(
            title = rule.getDisplayNameGroup(),
            subtitle = ruleSubtitle(rule),
            enabled = rule.isEnabled,
            isSelected = rule.id in selected,
            isSelectMode = isSelectMode,
            palette = palette,
            onSelectToggle = { onSelectToggle(rule) },
            onToggleEnabled = { onToggleEnabled(rule, it) },
            onEdit = { onEdit(rule) },
            moreActions = ruleMenuActions(rule),
            dragHandle = dragHandle
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
        RemainingPageSummary(rules.size, rules.count { it.isEnabled }, palette)
        if (rules.isEmpty()) {
            RemainingPageEmpty(palette, stringResource(R.string.p7_empty_replace_rules))
        } else AppManagementLazyColumn(
        palette = palette,
        state = lazyListState,
        modifier = Modifier.weight(1f).fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        val displayedRules = if (reorderEnabled) orderedRules else rulesSnapshot
        items(
            items = displayedRules,
            key = { rule -> rule.id },
            contentType = { "replaceRule" }
        ) { rule ->
            if (reorderEnabled) {
                ReorderableItem(reorderState, key = rule.id) {
                    itemRow(rule) {
                        Box(Modifier.size(48.dp).draggableHandle(onDragStopped = { onReorder(orderedRules) }),
                            contentAlignment = Alignment.Center) {
                            Icon(painter = painterResource(R.drawable.ic_drag_handle),
                                contentDescription = stringResource(R.string.sort), tint = palette.settings.secondaryText,
                                modifier = Modifier.size(22.dp))
                        }
                    }
                }
            } else {
                itemRow(rule)
            }
        }
    }
    }
    }
}

@Composable
private fun ReplaceRuleItemRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    isSelected: Boolean,
    isSelectMode: Boolean,
    palette: AppManagementPalette,
    onSelectToggle: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    moreActions: List<AppManagementMenuAction>,
    dragHandle: (@Composable () -> Unit)? = null
) {
    AppManagementListRow(
        title = title,
        subtitle = subtitle,
        palette = palette,
        selected = isSelected,
        selectionVisible = isSelectMode,
        animatedSelection = true,
        reserveSelectionSlot = false,
        onToggleSelection = onSelectToggle,
        switchChecked = enabled,
        onSwitchChange = onToggleEnabled,
        titleMaxLines = 2,
        subtitleMaxLines = 3,
        minHeight = 64.dp,
        drawPanelImage = false,
        onClick = {
            if (isSelectMode) onSelectToggle() else onEdit()
        },
        onLongClick = onSelectToggle,
        onEdit = onEdit,
        moreActions = moreActions,
        leadingContent = dragHandle
    )
}

@Composable
private fun ruleSubtitle(rule: ReplaceRule): String {
    val format = stringResource(if (rule.isRegex) R.string.p7_rule_regex else R.string.p7_rule_literal)
    val title = stringResource(R.string.p7_rule_title)
    val body = stringResource(R.string.p7_rule_body)
    val limited = stringResource(R.string.p7_rule_limited)
    val locations = buildList {
        if (rule.scopeTitle) add(title)
        if (rule.scopeContent) add(body)
        if (!rule.scope.isNullOrBlank() || !rule.excludeScope.isNullOrBlank()) add(limited)
    }.joinToString(" · ")
    val preview = RemainingPageUiPolicy.preview(rule.pattern, 72)
    val replacement = if (rule.replacement.isEmpty()) stringResource(R.string.p7_rule_remove) else RemainingPageUiPolicy.preview(rule.replacement, 72)
    return listOf(format, locations, "$preview → $replacement").filter { it.isNotBlank() }.joinToString("\n")
}
