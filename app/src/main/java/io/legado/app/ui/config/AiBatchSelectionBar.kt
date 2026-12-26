package io.legado.app.ui.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixPalette

/** Shared native Material/Miuix controls; only shown during transient selection. */
@Composable
internal fun AiBatchSelectionBar(
    palette: LegadoMiuixPalette,
    onSelectVisible: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        LegadoMiuixActionButton(stringResource(R.string.ai_batch_select_visible), palette, onSelectVisible,
            modifier = Modifier.weight(1f).testTag("ai-batch-select-visible"), minWidth = 0.dp)
        LegadoMiuixActionButton(stringResource(R.string.cancel), palette, onCancel,
            modifier = Modifier.weight(1f).testTag("ai-batch-cancel"), minWidth = 0.dp)
        LegadoMiuixActionButton(stringResource(R.string.delete), palette, onDelete,
            modifier = Modifier.weight(1f).testTag("ai-batch-delete"), danger = true, minWidth = 0.dp)
    }
}
