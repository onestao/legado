package io.legado.app.ui.dict.rule

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import io.legado.app.ui.management.RemainingPageSummary
import io.legado.app.ui.management.RemainingPageEmpty
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.data.entities.DictRule
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun DictRuleScreen(
    rules: List<DictRule>,
    selectedNames: Set<String>,
    isSelectMode: Boolean,
    onReorder: (List<DictRule>) -> Unit,
    onToggleSelection: (DictRule) -> Unit,
    onToggleEnabled: (DictRule, Boolean) -> Unit,
    onEdit: (DictRule) -> Unit,
    onDelete: (DictRule) -> Unit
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
        if (from.index in orderedRules.indices && to.index in orderedRules.indices) {
            orderedRules = orderedRules.toMutableList().apply { add(to.index, removeAt(from.index)) }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
        RemainingPageSummary(rules.size, rules.count { it.enabled }, palette)
        if (rules.isEmpty()) RemainingPageEmpty(palette, stringResource(R.string.p7b_dict_empty))
        else AppManagementLazyColumn(
        palette = palette,
        state = lazyListState,
        modifier = Modifier.weight(1f).fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        items(
            items = orderedRules,
            key = { rule -> rule.name },
            contentType = { "dictRule" }
        ) { rule ->
            ReorderableItem(reorderState, key = rule.name) {
                DictRuleItemRow(
                    name = rule.name,
                    // Never display provider URLs, embedded credentials or rule script contents.
                    subtitle = stringResource(if (rule.urlRule.isBlank()) R.string.p7b_dict_no_lookup
                        else if (rule.showRule.isBlank()) R.string.p7b_dict_raw_result else R.string.p7b_dict_parsed_result),
                    enabled = rule.enabled,
                    isSelected = rule.name in selectedNames,
                    isSelectMode = isSelectMode,
                    palette = palette,
                    onToggleSelection = { onToggleSelection(rule) },
                    onToggleEnabled = { enabled -> onToggleEnabled(rule, enabled) },
                    onEdit = { onEdit(rule) },
                    onDelete = { onDelete(rule) },
                    dragHandle = {
                        Box(Modifier.size(48.dp).draggableHandle(onDragStopped = { onReorder(orderedRules) }),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.sort),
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
private fun DictRuleItemRow(
    name: String,
    subtitle: String,
    enabled: Boolean,
    isSelected: Boolean,
    isSelectMode: Boolean,
    palette: AppManagementPalette,
    onToggleSelection: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    dragHandle: @Composable () -> Unit
) {
    AppManagementListRow(
        title = name,
        subtitle = subtitle,
        palette = palette,
        selected = isSelected,
        selectionVisible = isSelectMode,
        animatedSelection = true,
        reserveSelectionSlot = false,
        onToggleSelection = onToggleSelection,
        switchChecked = enabled,
        onSwitchChange = onToggleEnabled,
        titleMaxLines = 2,
        subtitleMaxLines = 2,
        minHeight = 64.dp,
        drawPanelImage = false,
        onClick = {
            if (isSelectMode) onToggleSelection() else onEdit()
        },
        onLongClick = onToggleSelection,
        onEdit = onEdit,
        onDelete = onDelete,
        leadingContent = dragHandle
    )
}
