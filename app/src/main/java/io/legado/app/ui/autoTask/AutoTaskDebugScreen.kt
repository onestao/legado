package io.legado.app.ui.autoTask

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import io.legado.app.ui.management.RemainingToolsUiPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.model.AutoTaskRunStatus
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import androidx.compose.ui.res.stringResource

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AutoTaskDebugScreen(
    state: AutoTaskDebugState,
    onCancel: () -> Unit,
    onClearLogs: () -> Unit
) {
    val palette = rememberAppManagementPalette()
    val listState = rememberLazyListState()
    val logs = when (state) {
        is AutoTaskDebugState.Running -> state.logs
        is AutoTaskDebugState.Finished -> state.logs
        is AutoTaskDebugState.Cancelled -> state.logs
        else -> emptyList()
    }
    var followLatest by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lineCount = logs.size
    LaunchedEffect(followLatest, lineCount) {
        if (RemainingToolsUiPolicy.shouldFollowLogs(followLatest, lineCount)) {
            listState.scrollToItem(lineCount - 1)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            // Keep task controls/status reachable even during a long scrolling log stream.
            DebugStatusCard(state, palette, onCancel, onClearLogs, lineCount, followLatest,
                onFollowLatest = { followLatest = !followLatest },
                onJumpLatest = { scope.launch { if (lineCount > 0) listState.scrollToItem(lineCount - 1) } })
            if (logs.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.auto_task_debug_no_logs), color = palette.settings.secondaryText,
                        fontSize = 14.sp, modifier = Modifier.padding(24.dp))
                }
            } else AppManagementLazyColumn(
                palette = palette,
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                showFastScroller = false,
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(items = logs, key = { index, _ -> "log-$index" }) { index, line ->
                    AppManagementCard(palette = palette, drawPanelImage = false,
                        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("${index + 1}", color = palette.settings.secondaryText, fontSize = 11.sp)
                        SelectionContainer {
                            Text(text = line, color = palette.settings.primaryText, fontSize = 13.sp,
                                lineHeight = 18.sp, fontFamily = palette.settings.bodyFontFamily, overflow = TextOverflow.Clip)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DebugStatusCard(
    state: AutoTaskDebugState,
    palette: AppManagementPalette,
    onCancel: () -> Unit,
    onClearLogs: () -> Unit,
    lineCount: Int,
    followLatest: Boolean,
    onFollowLatest: () -> Unit,
    onJumpLatest: () -> Unit,
) {
    val taskName = when (state) {
        is AutoTaskDebugState.Running -> state.task.name
        is AutoTaskDebugState.Finished -> state.task.name
        is AutoTaskDebugState.Cancelled -> state.task.name
        else -> ""
    }
    AppManagementCard(
        palette = palette,
        drawPanelImage = false,
        insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = taskName.ifBlank { stringResource(R.string.auto_task_debug_title) },
            color = palette.settings.primaryText,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stateLabel(state),
            color = stateColor(state, palette),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 5.dp)
        )
        stateResult(state)?.let { resultText ->
            Text(
                text = resultText,
                color = palette.settings.secondaryText,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 4.dp).heightIn(max = 112.dp).verticalScroll(rememberScrollState())
            )
        }
        Text(stringResource(R.string.p7b_debug_lines, lineCount), color = palette.settings.secondaryText,
            fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (state is AutoTaskDebugState.Running) {
                LegadoMiuixActionButton(
                    text = stringResource(R.string.auto_task_debug_cancel),
                    palette = palette.miuix,
                    danger = true,
                    onClick = onCancel,
                    minHeight = 48.dp,
                    insidePadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                    cornerRadius = palette.miuix.actionRadius
                )
            }
            LegadoMiuixActionButton(
                text = stringResource(R.string.auto_task_debug_clear),
                palette = palette.miuix,
                onClick = onClearLogs,
                minHeight = 48.dp,
                insidePadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                cornerRadius = palette.miuix.actionRadius
            )
            LegadoMiuixActionButton(
                text = stringResource(if (followLatest) R.string.p7b_debug_stop_follow else R.string.p7b_debug_follow),
                palette = palette.miuix, onClick = onFollowLatest, primary = followLatest, minHeight = 48.dp,
                insidePadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp), cornerRadius = palette.miuix.actionRadius,
            )
            if (lineCount > 0) LegadoMiuixActionButton(
                text = stringResource(R.string.p7b_debug_latest), palette = palette.miuix,
                onClick = onJumpLatest, minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                cornerRadius = palette.miuix.actionRadius,
            )
        }
    }
}

@Composable
private fun stateLabel(state: AutoTaskDebugState): String = when (state) {
    AutoTaskDebugState.Idle -> stringResource(R.string.auto_task_debug_idle)
    is AutoTaskDebugState.Loading -> stringResource(R.string.auto_task_debug_loading)
    is AutoTaskDebugState.Running -> stringResource(R.string.auto_task_debug_running)
    is AutoTaskDebugState.Cancelled -> stringResource(R.string.auto_task_debug_cancelled)
    is AutoTaskDebugState.Missing -> stringResource(R.string.auto_task_debug_missing)
    is AutoTaskDebugState.Finished -> when (state.result.status) {
        AutoTaskRunStatus.SUCCESS -> stringResource(R.string.auto_task_debug_success)
        AutoTaskRunStatus.NO_ACTION -> stringResource(R.string.auto_task_debug_no_action)
        AutoTaskRunStatus.INVALID -> stringResource(R.string.auto_task_debug_invalid)
        AutoTaskRunStatus.FAILED -> stringResource(R.string.auto_task_debug_failed)
        AutoTaskRunStatus.TIMED_OUT -> stringResource(R.string.auto_task_debug_timed_out)
    }
}

@Composable
private fun stateResult(state: AutoTaskDebugState): String? {
    val result = (state as? AutoTaskDebugState.Finished)?.result ?: return null
    val detail = result.error ?: result.detail ?: result.summaries.joinToString(" | ")
    return buildString {
        append(stringResource(R.string.auto_task_debug_duration, result.durationMs))
        if (detail.isNotBlank()) {
            append("\n")
            append(stringResource(R.string.auto_task_debug_result, detail))
        }
    }
}

private fun stateColor(
    state: AutoTaskDebugState,
    palette: AppManagementPalette
) = when (state) {
    is AutoTaskDebugState.Finished -> when (state.result.status) {
        AutoTaskRunStatus.SUCCESS, AutoTaskRunStatus.NO_ACTION -> palette.settings.accent
        else -> palette.settings.danger
    }
    is AutoTaskDebugState.Cancelled -> palette.settings.secondaryText
    is AutoTaskDebugState.Running, is AutoTaskDebugState.Loading -> palette.settings.accent
    else -> palette.settings.secondaryText
}
