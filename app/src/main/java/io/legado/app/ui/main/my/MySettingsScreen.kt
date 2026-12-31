package io.legado.app.ui.main.my

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import io.legado.app.ui.book.read.readerMotionEnabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.config.compose.readableSettingColor
import io.legado.app.ui.config.compose.rememberReadableFullPageSettingPalette
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.extra.SuperArrow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.ui.widget.compose.AppNativeSectionSurface
import io.legado.app.ui.widget.compose.AppSettingPalette
import io.legado.app.ui.widget.compose.AppSettingDensity
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch

internal enum class MySettingsRowKind {
    Action,
    ThemeMode,
    WebService,
    AutoTaskService
}

internal data class MySettingsThemeOption(
    val value: String,
    val label: String,
    val summary: String = ""
)

internal data class MySettingsSubSearchItem(
    val ownerKey: String,
    val title: String,
    val summary: String,
    val key: String,
    val ownerConfigTag: String
) {
    val searchText: String = listOf(title, summary, key).joinToString(" ").lowercase()
}

internal data class MySettingsRowModel(
    val key: String,
    val title: String,
    val summary: String? = null,
    val kind: MySettingsRowKind = MySettingsRowKind.Action,
    val danger: Boolean = false,
    val searchAliases: List<String> = emptyList()
)

internal data class MySettingsSectionModel(
    val title: String,
    val rows: List<MySettingsRowModel>
)

internal data class MyWebServiceUiState(
    val checked: Boolean,
    val summary: String
)

internal data class VisibleSection(
    val title: String,
    val rows: List<VisibleRow>,
    val key: String
)

internal data class VisibleRow(
    val row: MySettingsRowModel,
    val summary: String,
    val searchTarget: MySettingsSubSearchItem?
)


@Composable
internal fun MySettingsScreen(
    sections: List<MySettingsSectionModel>,
    subSearchItems: List<MySettingsSubSearchItem>,
    searchQuery: String,
    themeModeLabel: String,
    presentation: MyPagePresentation,
    interactive: Boolean,
    interactionGeneration: Long,
    webServiceState: MyWebServiceUiState,
    autoTaskServiceState: MyWebServiceUiState,
    onThemeModeClick: () -> Unit,
    onWebServiceCheckedChange: (Boolean) -> Unit,
    onWebServiceClick: () -> Unit,
    onAutoTaskServiceCheckedChange: (Boolean) -> Unit,
    onAutoTaskServiceClick: () -> Unit,
    onRowClick: (String, MySettingsSubSearchItem?) -> Unit
) {
    val colors = rememberReadableFullPageSettingPalette()
    val visibleSections = buildVisibleSections(sections, subSearchItems, searchQuery, webServiceState, autoTaskServiceState, themeModeLabel)
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    val keys = visibleSections.map { it.key }.ifEmpty { listOf("empty") }
    val listState = rememberMySettingsListState(presentation, keys)
    val motionEnabled = readerMotionEnabled(LocalContext.current, true)
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = colors.bodyFontFamily)) {
        Box(Modifier.fillMaxSize().background(colors.page), contentAlignment = Alignment.TopCenter) {
            LazyColumn(state = listState, userScrollEnabled = interactive, modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp,
                    bottom = dimensionResource(R.dimen.main_content_bottom_bar_padding) + 24.dp)) {
                visibleSections.forEachIndexed { sectionIndex, section ->
                    item(section.key) {
                        // Layout strategy adapted from HapeLee/legado-with-MD3 b63553c9 SplicedColumnGroup (GPLv3).
                        Text(section.title, color = readableSettingColor(colors.secondaryText, colors.page.copy(alpha = 1f)),
                            fontSize = AppSettingDensity.SectionTitleSize, fontWeight = FontWeight.SemiBold, fontFamily = colors.titleFontFamily,
                            modifier = Modifier.fillMaxWidth().semantics { heading() }.padding(start = 16.dp, end = 12.dp,
                                top = if (sectionIndex == 0) AppSettingDensity.FirstSectionTop else AppSettingDensity.SectionTop, bottom = AppSettingDensity.SectionBottom))
                        AppNativeSectionSurface(colors,
                            modifier = Modifier.fillMaxWidth().testTag("my-section:$sectionIndex")
                                .then(if (motionEnabled) Modifier.animateContentSize() else Modifier)) {
                            section.rows.forEachIndexed { index, item ->
                                if (index > 0) {
                                    if (useMiuix) HorizontalDivider(Modifier.padding(start = 60.dp, end = 16.dp), color = colors.divider)
                                    else HorizontalDivider(thickness = 2.dp, color = colors.page)
                                }
                                val service = when (item.row.kind) {
                                    MySettingsRowKind.WebService -> webServiceState
                                    MySettingsRowKind.AutoTaskService -> autoTaskServiceState
                                    else -> null
                                }
                                val action = when (item.row.kind) {
                                    MySettingsRowKind.WebService -> onWebServiceClick
                                    MySettingsRowKind.AutoTaskService -> onAutoTaskServiceClick
                                    MySettingsRowKind.ThemeMode -> onThemeModeClick
                                    else -> { { onRowClick(item.row.key, item.searchTarget) } }
                                }
                                val switchAction = when (item.row.kind) {
                                    MySettingsRowKind.WebService -> onWebServiceCheckedChange
                                    MySettingsRowKind.AutoTaskService -> onAutoTaskServiceCheckedChange
                                    else -> null
                                }
                                // Revoke an in-flight click/press even if interaction
                                // is lost and regained before Compose sees a false frame.
                                key(item.row.key, interactionGeneration) {
                                    MySplicedRow(item, service, colors, useMiuix, index, section.rows.size,
                                        if (item.row.kind == MySettingsRowKind.ThemeMode) themeModeLabel else item.displaySummary(searchQuery),
                                        action, switchAction)
                                }
                            }
                        }
                    }
                }
                if (visibleSections.isEmpty()) item("empty") {
                    Text("没有匹配的设置", color = readableSettingColor(colors.secondaryText, colors.page.copy(alpha = 1f)),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().padding(20.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MySplicedRow(item: VisibleRow, service: MyWebServiceUiState?, colors: AppSettingPalette,
    useMiuix: Boolean, index: Int, count: Int,
    summary: String, onClick: () -> Unit, onCheckedChange: ((Boolean) -> Unit)?) {
    val titleColor = if (item.row.danger) colors.danger else colors.primaryText
    val actualSummary = service?.summary ?: summary
    val rowIcon: @Composable () -> Unit = {
        Icon(painterResource(myRowIcon(item.row.key)), contentDescription = null,
            tint = if (item.row.danger) colors.danger else colors.secondaryText, modifier = Modifier.size(22.dp))
    }
    val nativeSwitch: @Composable () -> Unit = {
        if (service != null && onCheckedChange != null) LegadoMiuixSwitch(service.checked, onCheckedChange,
            colors.toMiuixPalette(), Modifier.testTag("my-switch:${item.row.key}"))
    }
    val modifier = Modifier.fillMaxWidth().heightIn(min = AppSettingDensity.MinTouch).testTag("my-row:${item.row.key}")
    if (useMiuix) {
        SuperArrow(title = item.row.title, summary = actualSummary.takeIf { it.isNotBlank() },
            modifier = modifier, startAction = rowIcon,
            titleColor = BasicComponentDefaults.titleColor(color = titleColor, disabledColor = colors.disabledText),
            summaryColor = BasicComponentDefaults.summaryColor(color = colors.secondaryText, disabledColor = colors.disabledText),
            insideMargin = PaddingValues(horizontal = AppSettingDensity.RowHorizontal, vertical = AppSettingDensity.NativeRowVertical),
            endActions = { nativeSwitch() }, onClick = onClick)
    } else {
        val supporting: (@Composable () -> Unit)? = if (actualSummary.isBlank()) null else {
            { Text(actualSummary, color = colors.secondaryText, style = MaterialTheme.typography.bodySmall) }
        }
        SegmentedListItem(onClick = onClick, modifier = modifier,
            shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
            leadingContent = rowIcon,
            supportingContent = supporting,
            trailingContent = { if (service != null) nativeSwitch() else Icon(painterResource(R.drawable.ic_arrow_right), null, tint = colors.secondaryText, modifier = Modifier.size(20.dp)) },
            contentPadding = PaddingValues(horizontal = AppSettingDensity.RowHorizontal, vertical = AppSettingDensity.MaterialRowVertical),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)) {
            Text(item.row.title, color = titleColor, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Reference MD3 uses single lines for self-explanatory destinations; the original
 * descriptions remain indexed and are displayed for search results. Dynamic status
 * and broad destinations (Appearance / AI / audio resources) keep their summaries. */
internal fun VisibleRow.displaySummary(query: String): String =
    if (query.isBlank() && row.key in setOf(
            "rssSourceManage", "txtTocRuleManage", "replaceManage", "dictRuleManage",
            "bookmark", "readRecord", "fileManage", "theme_setting", "ai_setting"
        ) && row.kind == MySettingsRowKind.Action) "" else summary

private fun myRowIcon(key: String): Int = when (key) {
    "bookSourceManage" -> R.drawable.ic_cfg_source
    "rssSourceManage" -> R.drawable.ic_bottom_rss_feed_e
    "speakEngineManage" -> R.drawable.ic_read_aloud
    "txtTocRuleManage" -> R.drawable.ic_toc
    "replaceManage" -> R.drawable.ic_find_replace
    "dictRuleManage" -> R.drawable.ic_book_has
    "appearanceKit", "theme_setting", "themeMode" -> R.drawable.ic_cfg_theme
    "ai_setting" -> R.drawable.ic_bottom_ai_e
    "web_dav_setting" -> R.drawable.ic_backup
    "cacheManage" -> R.drawable.ic_download
    "publicWebRelay", "webService" -> R.drawable.ic_web_outline
    "autoTaskManage", "autoTaskService" -> R.drawable.ic_auto_page
    "bookmark" -> R.drawable.ic_bookmark
    "readRecord" -> R.drawable.ic_history
    "fileManage" -> R.drawable.ic_folder
    "about" -> R.drawable.ic_cfg_about
    "exit" -> R.drawable.ic_exit
    else -> R.drawable.ic_settings
}

internal fun buildVisibleSections(
    sections: List<MySettingsSectionModel>,
    subSearchItems: List<MySettingsSubSearchItem>,
    searchQuery: String,
    webServiceState: MyWebServiceUiState,
    autoTaskServiceState: MyWebServiceUiState,
    themeModeLabel: String
): List<VisibleSection> {
    val query = searchQuery.trim().lowercase()
    return sections.mapIndexedNotNull { sectionIndex, section ->
        val rows = section.rows.mapNotNull { row ->
            val summary = row.effectiveSummary(
                webServiceState = webServiceState,
                autoTaskServiceState = autoTaskServiceState,
                themeModeLabel = themeModeLabel
            )
            val matchedSubItems = if (query.isBlank()) {
                emptyList()
            } else {
                subSearchItems.filter { item ->
                    item.ownerKey == row.key && item.searchText.contains(query)
                }
            }
            val visible = query.isBlank()
                || row.title.lowercase().contains(query)
                || summary.lowercase().contains(query)
                || row.key.lowercase().contains(query)
                || row.searchAliases.any { it.lowercase().contains(query) }
                || matchedSubItems.isNotEmpty()
            if (visible) {
                VisibleRow(
                    row = row,
                    summary = matchedSubItems.firstOrNull()?.title ?: summary,
                    searchTarget = matchedSubItems.firstOrNull()
                )
            } else {
                null
            }
        }
        rows.takeIf { it.isNotEmpty() }?.let { VisibleSection(section.title, it, "section:$sectionIndex:${section.rows.firstOrNull()?.key.orEmpty()}") }
    }
}

private fun MySettingsRowModel.effectiveSummary(
    webServiceState: MyWebServiceUiState,
    autoTaskServiceState: MyWebServiceUiState,
    themeModeLabel: String
): String {
    return when (kind) {
        MySettingsRowKind.ThemeMode -> themeModeLabel
        MySettingsRowKind.WebService -> webServiceState.summary
        MySettingsRowKind.AutoTaskService -> autoTaskServiceState.summary
        MySettingsRowKind.Action -> summary.orEmpty()
    }
}

private fun AppSettingPalette.toMiuixPalette(): LegadoMiuixPalette {
    return LegadoMiuixPalette(
        accent = accent,
        surface = Color(row),
        surfaceVariant = Color(row),
        primaryText = primaryText,
        secondaryText = secondaryText,
        danger = danger,
        onAccent = onAccent
    )
}
