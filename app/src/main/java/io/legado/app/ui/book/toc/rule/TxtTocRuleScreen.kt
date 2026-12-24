package io.legado.app.ui.book.toc.rule

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun TxtTocRuleScreen(
    rules: List<TxtTocRule>,
    selectedIds: Set<Long>,
    isSelectMode: Boolean,
    onReorder: (List<TxtTocRule>) -> Unit,
    onToggleSelect: (TxtTocRule) -> Unit,
    onToggleEnable: (TxtTocRule, Boolean) -> Unit,
    onEdit: (TxtTocRule) -> Unit,
    ruleMenuActions: (TxtTocRule) -> List<AppManagementMenuAction>,
    modifier: Modifier = Modifier
) {
    val palette = rememberAppManagementPalette()
    val lazyListState = rememberLazyListState()
    val rulesSnapshot = rules.toList()
    val rulesSignature = rulesSnapshot.joinToString(separator = "\u001F") { it.toString() }
    var orderedRules by remember {
        mutableStateOf(rulesSnapshot, referentialEqualityPolicy())
    }
    LaunchedEffect(rulesSignature) {
        orderedRules = rulesSnapshot
    }
    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        orderedRules = orderedRules.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
    RemainingPageSummary(rules.size, rules.count { it.enable }, palette)
    if (rules.isEmpty()) {
        RemainingPageEmpty(palette, stringResource(R.string.p8a_empty_toc_rules))
    } else AppManagementLazyColumn(
        palette = palette,
        state = lazyListState,
        modifier = Modifier.weight(1f).fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        items(
            items = orderedRules,
            key = { rule -> rule.id },
            contentType = { "txtTocRule" }
        ) { rule ->
            ReorderableItem(reorderState, key = rule.id) {
                TxtTocRuleItemRow(
                    name = rule.name,
                    example = rule.example,
                    pattern = rule.rule,
                    enabled = rule.enable,
                    isSelected = selectedIds.contains(rule.id),
                    isSelectMode = isSelectMode,
                    palette = palette,
                    onToggleSelect = { onToggleSelect(rule) },
                    onToggleEnable = { enabled -> onToggleEnable(rule, enabled) },
                    onEdit = { onEdit(rule) },
                    moreActions = ruleMenuActions(rule),
                    dragHandle = {
                        Box(Modifier.size(48.dp).draggableHandle(onDragStopped = { onReorder(orderedRules) }),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_drag_handle), contentDescription = stringResource(R.string.sort),
                                tint = palette.settings.secondaryText, modifier = Modifier.size(22.dp))
                        }
                    }
                )
            }
        }
    }
    }
    }
}

@Composable
private fun TxtTocRuleItemRow(
    name: String,
    example: String?,
    pattern: String,
    enabled: Boolean,
    isSelected: Boolean,
    isSelectMode: Boolean,
    palette: AppManagementPalette,
    onToggleSelect: () -> Unit,
    onToggleEnable: (Boolean) -> Unit,
    onEdit: () -> Unit,
    moreActions: List<AppManagementMenuAction>,
    dragHandle: @Composable () -> Unit
) {
    AppManagementListRow(
        title = name,
        subtitle = if (!example.isNullOrBlank()) {
            stringResource(R.string.p8a_rule_example, RemainingPageUiPolicy.preview(example, 100))
        } else {
            stringResource(R.string.p8a_rule_pattern, RemainingPageUiPolicy.preview(pattern, 100))
        },
        palette = palette,
        selected = isSelected,
        selectionVisible = isSelectMode,
        animatedSelection = true,
        reserveSelectionSlot = false,
        onToggleSelection = onToggleSelect,
        switchChecked = enabled,
        onSwitchChange = onToggleEnable,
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
