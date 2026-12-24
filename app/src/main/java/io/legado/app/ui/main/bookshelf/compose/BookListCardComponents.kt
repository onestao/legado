package io.legado.app.ui.main.bookshelf.compose

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.appSettingPanelBackground

data class BookListCardMetrics(
    val minHeight: Dp,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val coverWidth: Dp,
    val cornerRadius: Dp
)

fun BookshelfListRenderConfig.classicCardMetrics(compact: Boolean): BookListCardMetrics {
    return BookListCardMetrics(
        minHeight = if (compact) classicCompactMinHeight else classicMinHeight,
        horizontalPadding = 8.dp,
        verticalPadding = if (compact) 4.dp else 5.dp,
        coverWidth = if (compact) classicCompactCoverWidth else classicCoverWidth,
        cornerRadius = 2.dp
    )
}

fun BookshelfListRenderConfig.roundedCardMetrics(compact: Boolean): BookListCardMetrics {
    return BookListCardMetrics(
        minHeight = if (compact) roundedCompactMinHeight else roundedMinHeight,
        horizontalPadding = if (compact) 10.dp else 12.dp,
        verticalPadding = if (compact) 5.dp else 6.dp,
        coverWidth = if (compact) cardCompactCoverWidth else cardCoverWidth,
        cornerRadius = palette.actionRadius
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookListCardSurface(
    rounded: Boolean,
    compact: Boolean,
    renderConfig: BookshelfListRenderConfig,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.(BookListCardMetrics) -> Unit
) {
    val palette = renderConfig.palette
    val metrics = if (rounded) {
        renderConfig.roundedCardMetrics(compact)
    } else {
        renderConfig.classicCardMetrics(compact)
    }
    val shape = RoundedCornerShape(if (rounded) palette.panelRadius else metrics.cornerRadius)
    val row: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = metrics.minHeight)
                .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = metrics.horizontalPadding, vertical = metrics.verticalPadding),
            verticalAlignment = Alignment.CenterVertically
        ) { content(metrics) }
    }
    if (rounded && renderConfig.panelImage == null) {
        // Native dual-engine card, not a recreated shape with fake click animation.
        LegadoMiuixCard(
            modifier = modifier.fillMaxWidth().then(
                palette.borderColor?.let { Modifier.border(1.dp, Color(it), shape) } ?: Modifier
            ),
            color = Color(palette.rowColor), contentColor = palette.primaryText,
            cornerRadius = palette.panelRadius, insidePadding = PaddingValues(0.dp)
        ) { row() }
    } else {
        // Retain the user-selected classic style and existing image-backed card treatment.
        androidx.compose.foundation.layout.Box(
            modifier = modifier.fillMaxWidth().clip(shape).then(
                if (rounded) Modifier.appSettingPanelBackground(
                    normalColor = palette.rowColor, panelImage = renderConfig.panelImage,
                    borderColor = palette.borderColor, radiusPx = palette.panelRadiusPx
                ) else Modifier
            )
        ) { row() }
    }
}
