package io.legado.app.ui.main.bookshelf.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.utils.ColorUtils
import androidx.compose.ui.graphics.toArgb
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixProgress
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults

internal fun BookshelfListPalette.nativeActions() = LegadoMiuixPalette(
    accent = accent, surface = Color(rowColor), surfaceVariant = Color(rowColor),
    primaryText = primaryText, secondaryText = secondaryText, danger = Color(0xffb3261e),
    onAccent = if (ColorUtils.prefersDarkForeground(accent.toArgb())) Color.Black else Color.White,
    panelRadius = panelRadius, actionRadius = actionRadius
)

@Composable
internal fun DailyPageProgress(color: Color, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 24.dp) {
    if (AppConfig.isEInkMode) {
        // E-ink does not continuously animate the loading affordance.
        Text("…", color = color, modifier = modifier, fontSize = 16.sp)
    } else if (rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        MiuixProgress(
            modifier = modifier.size(size), size = size, strokeWidth = 2.dp,
            colors = ProgressIndicatorDefaults.progressIndicatorColors(
                foregroundColor = color,
                backgroundColor = color.copy(alpha = 0.15f)
            )
        )
    } else {
        CircularProgressIndicator(modifier = modifier.size(size), strokeWidth = 2.dp, color = color)
    }
}

@Composable
internal fun BookshelfContentState(
    state: DailyPageLayoutPolicy.ContentState,
    filtered: Boolean,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = rememberBookshelfListPalette()
    if (state == DailyPageLayoutPolicy.ContentState.CONTENT) return
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (state) {
            DailyPageLayoutPolicy.ContentState.LOADING -> {
                DailyPageProgress(palette.accent, size = 28.dp)
                Text(stringResource(R.string.loading), color = palette.secondaryText, fontFamily = palette.bodyFontFamily)
            }
            DailyPageLayoutPolicy.ContentState.ERROR -> {
                Text(stringResource(R.string.error), color = palette.primaryText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                LegadoMiuixActionButton(stringResource(R.string.retry), palette.nativeActions(), onRetry,
                    primary = true, minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp))
            }
            DailyPageLayoutPolicy.ContentState.EMPTY -> {
                Icon(painterResource(R.drawable.ic_bottom_books_e), contentDescription = null,
                    tint = palette.accent, modifier = Modifier.size(42.dp))
                Text(
                    if (filtered) stringResource(R.string.content_empty) else stringResource(R.string.bookshelf_empty),
                    color = palette.primaryText, fontSize = 16.sp,
                    fontFamily = palette.bodyFontFamily, textAlign = TextAlign.Center
                )
                if (!filtered) {
                    LegadoMiuixActionButton(stringResource(R.string.search), palette.nativeActions(), onSearch,
                        primary = true, minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp))
                }
            }
            DailyPageLayoutPolicy.ContentState.CONTENT -> Unit
        }
    }
}
