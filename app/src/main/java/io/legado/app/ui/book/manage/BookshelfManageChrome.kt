package io.legado.app.ui.book.manage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.rememberAppManagementPalette

@Composable
internal fun BookshelfManageSummary(total: Int, selected: Int) {
    Text(stringResource(R.string.p8b_selected_books, total, selected),
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("shelf-manage-summary"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun BookshelfManageEmpty() {
    Text(stringResource(R.string.p8b_no_books),
        Modifier.fillMaxWidth().padding(24.dp).testTag("shelf-manage-empty"),
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** The existing RecyclerView owns selection, drag range and ordering. Only chrome is migrated.
 * Select-all must remain reachable before the first selected book (unlike contextual action bars).
 */
@Composable
internal fun BookshelfManageActions(
    total: Int, selectedUrls: List<String>, onSelectAll: (Boolean) -> Unit,
    onInvert: () -> Unit, onMove: () -> Unit, onAction: (Int) -> Unit
) {
    val palette = rememberAppManagementPalette()
    val active = selectedUrls.isNotEmpty()
    val all = total > 0 && selectedUrls.size == total
    val currentSelection by rememberUpdatedState(selectedUrls)
    val currentAction by rememberUpdatedState(onAction)
    val actionLabels = listOf(
        R.id.menu_del_selection to stringResource(R.string.delete),
        R.id.menu_update_enable to stringResource(R.string.allow_update),
        R.id.menu_update_disable to stringResource(R.string.disable_update),
        R.id.menu_add_to_group to stringResource(R.string.add_to_group),
        R.id.menu_remove_to_group to stringResource(R.string.remove_group),
        R.id.menu_change_source to stringResource(R.string.change_source_batch),
        R.id.menu_clear_cache to stringResource(R.string.clear_cache),
        R.id.menu_check_selected_interval to stringResource(R.string.check_selected_interval),
        R.id.menu_batch_auto_task_update to stringResource(R.string.batch_auto_task_update)
    )
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(horizontal = 8.dp, vertical = 4.dp).testTag("shelf-manage-actions")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = all, onCheckedChange = onSelectAll, enabled = total > 0,
                modifier = Modifier.testTag("shelf-manage-select-all"))
            Text(stringResource(if (all) R.string.select_cancel_count else R.string.select_all_count,
                selectedUrls.size, total), Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onInvert, enabled = active,
                modifier = Modifier.weight(1f).testTag("shelf-manage-invert")) {
                Text(stringResource(R.string.revert_selection), textAlign = TextAlign.Center)
            }
            TextButton(onClick = onMove, enabled = active,
                modifier = Modifier.weight(1f).testTag("shelf-manage-move")) {
                Text(stringResource(R.string.move_to_group), textAlign = TextAlign.Center)
            }
            AppChromeOverflow(actionsProvider = {
                val captured = selectedUrls.toList()
                actionLabels.map { (id, label) ->
                    AppManagementMenuAction(label, danger = id == R.id.menu_del_selection,
                        onClick = {
                            // A delayed popup action must not affect a changed selection.
                            if (captured.isNotEmpty() && captured == currentSelection) currentAction(id)
                        })
                }
            }, palette = palette, modifier = Modifier.testTag("shelf-manage-more"), enabled = active)
        }
    }
}
