package io.legado.app.ui.main.bookshelf.compose

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.useMiuixChrome
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults

internal data class ShelfGroupTab(val id: Long, val title: String)

/**
 * UI structure adapted from GPL-3.0 Legado references:
 * Autsunset/legado-vox@5e560860d82d9aba3568922229cbb8e3280700e8,
 * app/src/main/java/io/legado/app/ui/widget/components/tabRow/AppTabRow.kt.
 * Rechecked against Vox 2fd9ffbe20c550c33954a64afc142d6b56ae06e8 and HapeLee/legado-with-MD3
 * 4c55607b9514ee7681f4d2937f5e1e1abd0156af, BookshelfScreen.kt (AppTabRow and group pager).
 * The host's existing Miuix 0.8.8 supports TabRowWithContour (not Vox's RC glass).
 * Only stable group IDs leave this component; existing pager owns the route.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookshelfGroupRail(
    groups: List<ShelfGroupTab>,
    selectedId: Long?,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    if (groups.isEmpty()) return
    val index = groups.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    val select: (Int) -> Unit = { i -> groups.getOrNull(i)?.let { onSelect(it.id) } }
    val scheme = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    if (useMiuixChrome()) {
        key(groups.map { it.id }) {
            TabRowWithContour(tabs = groups.map { it.title }, selectedTabIndex = index, onTabSelected = select,
                modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
                height = maxOf(48f, 46f * fontScale).dp,
                minWidth = maxOf(76f, 48f * fontScale).dp,
                maxWidth = maxOf(180f, 100f * fontScale).dp,
                colors = MiuixTabDefaults.tabRowColors(
                    backgroundColor = Color.Transparent, contentColor = scheme.onSurfaceVariant,
                    selectedBackgroundColor = scheme.secondaryContainer, selectedContentColor = scheme.onSecondaryContainer))
        }
    } else {
        PrimaryScrollableTabRow(selectedTabIndex = index, modifier = modifier.fillMaxWidth(),
            containerColor = Color.Transparent, contentColor = scheme.primary, edgePadding = 8.dp,
            divider = {}, minTabWidth = 64.dp) {
            groups.forEachIndexed { i, group ->
                key(group.id) {
                    Tab(selected = i == index, onClick = { select(i) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("shelf-group-${group.id}"),
                        selectedContentColor = scheme.primary, unselectedContentColor = scheme.onSurfaceVariant,
                        text = { Text(group.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
    }
}
