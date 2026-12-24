package io.legado.app.ui.book.cache

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabRowDefaults

/** Cache category UI shares the existing Activity mode, not its own navigation history. */
@Composable
internal fun CacheModeTabs(mode: CacheManageMode, onSelect: (CacheManageMode) -> Unit) {
    val modes = CacheManageMode.entries
    val labels = modes.map { stringResource(it.titleRes) }
    val selected = modes.indexOf(mode)
    val select: (Int) -> Unit = { index -> modes.getOrNull(index)?.let(onSelect) }
    val palette = rememberAppManagementPalette()
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            val width = ((maxWidth - 16.dp) / modes.size).coerceAtLeast(48.dp)
            MiuixTabRowWithContour(
                tabs = labels, selectedTabIndex = selected, onTabSelected = select,
                modifier = Modifier.fillMaxWidth(),
                height = (52 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp,
                minWidth = width, maxWidth = width, itemSpacing = 4.dp,
                colors = MiuixTabRowDefaults.tabRowColors(
                    backgroundColor = palette.miuix.surfaceVariant, contentColor = palette.miuix.primaryText,
                    selectedBackgroundColor = palette.miuix.accent, selectedContentColor = palette.miuix.onAccent,
                ),
            )
        }
    } else {
        PrimaryTabRow(selectedTabIndex = selected, modifier = Modifier.fillMaxWidth(),
            containerColor = palette.miuix.surface, contentColor = palette.miuix.accent,
            indicator = { TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selected, matchContentSize = true),
                color = palette.miuix.accent,
            ) }
        ) {
            labels.forEachIndexed { index, label ->
                Tab(selected = selected == index, onClick = { select(index) }, modifier = Modifier.heightIn(min = 52.dp),
                    selectedContentColor = palette.miuix.accent, unselectedContentColor = palette.miuix.secondaryText,
                    text = { Text(label, maxLines = 2) })
            }
        }
    }
}
