package io.legado.app.ui.rss.subscription

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.management.SourceManagementUiPolicy
import io.legado.app.data.entities.RuleSub
import io.legado.app.ui.widget.compose.AppManagementLazyColumn
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.rememberAppManagementPalette

@Composable
internal fun RuleSubScreen(
    subscriptions: List<RuleSub>,
    typeLabels: List<String>,
    emptyMessage: String,
    dragEnabled: Boolean,
    onOpen: (RuleSub) -> Unit,
    onEdit: (RuleSub) -> Unit,
    ruleSubMenuActions: (RuleSub) -> List<AppManagementMenuAction>,
    onMoveBy: (RuleSub, Int) -> Unit,
    onMoveFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = rememberAppManagementPalette()

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
        Text(stringResource(R.string.p8a_subscription_summary, subscriptions.size, subscriptions.count { it.autoUpdate }),
            color = palette.settings.primaryText, fontFamily = palette.settings.bodyFontFamily,
            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        if (subscriptions.isNotEmpty()) AppManagementLazyColumn(
            palette = palette,
            modifier = Modifier.weight(1f).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            itemsIndexed(
                items = subscriptions,
                key = { _, item -> item.id },
                contentType = { _, _ -> "ruleSub" }
            ) { _, item ->
                RuleSubItemRow(
                    ruleSub = item,
                    typeLabel = typeLabels.getOrNull(item.type).orEmpty(),
                    palette = palette,
                    dragEnabled = dragEnabled,
                    onOpen = { onOpen(item) },
                    onEdit = { onEdit(item) },
                    moreActions = ruleSubMenuActions(item),
                    onMoveBy = { delta -> onMoveBy(item, delta) },
                    onMoveFinished = onMoveFinished
                )
            }
        }
        else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = emptyMessage,
                color = palette.settings.secondaryText,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontFamily = palette.settings.bodyFontFamily,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
            )
        }
    }
    }
}

@Composable
private fun RuleSubItemRow(
    ruleSub: RuleSub,
    typeLabel: String,
    palette: AppManagementPalette,
    dragEnabled: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    moreActions: List<AppManagementMenuAction>,
    onMoveBy: (Int) -> Unit,
    onMoveFinished: () -> Unit
) {
    var rowHeightPx by remember { mutableIntStateOf(0) }
    val automatic = stringResource(if (ruleSub.autoUpdate) R.string.p8a_subscription_auto else R.string.p8a_subscription_manual)
    AppManagementListRow(
        title = ruleSub.name.ifBlank { ruleSub.url },
        modifier = Modifier.onSizeChanged { rowHeightPx = it.height },
        subtitle = listOfNotNull(typeLabel.takeIf { it.isNotBlank() }, automatic,
            ruleSub.url.takeIf { ruleSub.name.isNotBlank() }).joinToString("\n"),
        palette = palette,
        titleMaxLines = 2,
        subtitleMaxLines = 3,
        minHeight = 64.dp,
        drawPanelImage = false,
        onClick = onOpen,
        onEdit = onEdit,
        moreActions = moreActions,
        trailingBeforeSwitch = {
            if (dragEnabled) {
                RuleSubDragHandle(
                    palette = palette,
                    rowHeightPx = rowHeightPx,
                    onMoveBy = onMoveBy,
                    onMoveFinished = onMoveFinished
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
        }
    )
}

@Composable
private fun RuleSubDragHandle(
    palette: AppManagementPalette,
    rowHeightPx: Int,
    onMoveBy: (Int) -> Unit,
    onMoveFinished: () -> Unit
) {
    val density = LocalDensity.current
    val thresholdPx by rememberUpdatedState(maxOf(rowHeightPx.toFloat(), with(density) { 64.dp.toPx() }))
    val moveBy by rememberUpdatedState(onMoveBy)
    val moveFinished by rememberUpdatedState(onMoveFinished)
    var accumulatedY by remember { mutableFloatStateOf(0f) }
    Icon(
        painter = painterResource(R.drawable.ic_menu),
        contentDescription = stringResource(R.string.sort),
        tint = palette.settings.secondaryText,
        modifier = Modifier
            .size(48.dp)
            .padding(8.dp)
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragEnd = {
                        accumulatedY = 0f
                        moveFinished()
                    },
                    onDragCancel = {
                        accumulatedY = 0f
                        moveFinished()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val step = SourceManagementUiPolicy.dragStep(accumulatedY, dragAmount.y, thresholdPx)
                        accumulatedY = step.remainingPx
                        if (step.offset != 0) moveBy(step.offset)
                    }
                )
            }
    )
}
