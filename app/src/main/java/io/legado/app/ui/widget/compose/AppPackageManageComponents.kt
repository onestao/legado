package io.legado.app.ui.widget.compose

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R

@Composable
fun AppPackageManageScreen(
    isNightMode: Boolean,
    summaryText: String,
    addText: String,
    onSwitchDayNight: (Boolean) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    showDayNightTabs: Boolean = true,
    headerContent: LazyListScope.(AppManagementPalette) -> Unit = {},
    listContent: LazyListScope.(AppManagementPalette) -> Unit
) {
    val palette = rememberAppManagementPalette()
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = palette.settings.bodyFontFamily)
    ) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = palette.settings.page,
            contentColor = palette.settings.primaryText
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                if (showDayNightTabs) {
                    AppPackageManageTabs(
                        isNightMode = isNightMode,
                        palette = palette,
                        onSwitch = onSwitchDayNight
                    )
                }
                if (summaryText.isNotBlank()) {
                    Text(
                        text = summaryText,
                        color = palette.settings.secondaryText,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 10.dp, end = 16.dp)
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(AppListSpacing.Normal)
                ) {
                    headerContent(palette)
                    listContent(palette)
                }
                LegadoMiuixActionButton(
                    text = addText,
                    palette = palette.miuix,
                    onClick = onAdd,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    primary = false,
                    cornerRadius = palette.miuix.actionRadius,
                    minHeight = AppSettingDensity.MinTouch
                )
            }
        }
    }
}

@Composable
fun AppPackageManageSettingCard(
    title: String,
    info: String,
    valueText: String,
    palette: AppManagementPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AppManagementCard(
        palette = palette,
        modifier = modifier.fillMaxWidth(),
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = palette.settings.primaryText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = info,
                    color = palette.settings.secondaryText,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            AppPackageManageActionButton(
                text = valueText,
                palette = palette.miuix,
                selected = false,
                onClick = onClick
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppPackageManageItemCard(
    title: String,
    info: String,
    isActive: Boolean,
    canEdit: Boolean,
    applyText: String,
    editText: String,
    moreActions: List<AppManagementMenuAction>,
    palette: AppManagementPalette,
    onApply: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null
) {
    AppManagementCard(
        palette = palette,
        modifier = modifier.fillMaxWidth(),
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // Artwork remains its original size, but accessibility text/narrow
            // widths must not squeeze the controls into a hidden 118dp rail.
            val stackActions = maxWidth < (300f * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
            val actions: @Composable () -> Unit = {
                AppPackageManageActionButton(
                    text = applyText, palette = palette.miuix,
                    selected = isActive, onClick = onApply
                )
                if (canEdit) {
                    AppPackageManageActionButton(
                        text = editText, palette = palette.miuix, onClick = onEdit
                    )
                }
                if (moreActions.any { it.text.isNotBlank() }) {
                    AppManagementMoreActionButton(
                        actionsProvider = { moreActions }, palette = palette,
                        contentDescription = stringResource(R.string.more)
                    )
                }
            }
            val description: @Composable () -> Unit = {
                Text(
                    text = title, color = palette.settings.primaryText,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = if (stackActions) 2 else 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = info, color = palette.settings.secondaryText,
                    fontSize = 12.sp, maxLines = if (stackActions) 3 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (stackActions) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        leadingContent?.let {
                            it()
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) { description() }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) { actions() }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    leadingContent?.let {
                        it()
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        description()
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) { actions() }
                    }
                }
            }
        }
    }
}

@Composable
fun AppPackageManageActionButton(
    text: String,
    palette: LegadoMiuixPalette,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    // Native dispatch preserves single ownership of pointer/action semantics,
    // and makes the old 34dp surface a real 48dp touch target.
    // Only the chosen action is tinted; ordinary options use neutral text.
    val actionPalette = if (selected) palette.copy(
        surfaceVariant = palette.accent.copy(alpha = 0.14f),
        primaryText = palette.accent
    ) else palette
    LegadoMiuixActionButton(
        text = text,
        palette = actionPalette,
        onClick = onClick,
        modifier = modifier.semantics { this.selected = selected },
        minWidth = AppSettingDensity.MinTouch,
        minHeight = AppSettingDensity.MinTouch,
        insidePadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPackageManageTabs(
    isNightMode: Boolean,
    palette: AppManagementPalette,
    onSwitch: (Boolean) -> Unit
) {
    val labels = listOf(stringResource(R.string.theme_day), stringResource(R.string.theme_night))
    val index = if (isNightMode) 1 else 0
    val scheme = MaterialTheme.colorScheme
    if (appUsesMiuix()) {
        TabRowWithContour(
            tabs = labels, selectedTabIndex = index, onTabSelected = { onSwitch(it == 1) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            height = AppSettingDensity.MinTouch, minWidth = 96.dp, maxWidth = 180.dp,
            cornerRadius = 24.dp,
            colors = MiuixTabDefaults.tabRowColors(
                backgroundColor = Color.Transparent,
                contentColor = scheme.onSurfaceVariant,
                selectedBackgroundColor = scheme.onSurface,
                selectedContentColor = scheme.surface
            )
        )
    } else {
        PrimaryTabRow(
            selectedTabIndex = index, modifier = Modifier.fillMaxWidth(),
            containerColor = Color.Transparent, contentColor = palette.settings.accent,
            divider = {}
        ) {
            labels.forEachIndexed { i, label ->
                Tab(
                    selected = i == index, onClick = { onSwitch(i == 1) },
                    modifier = Modifier.heightIn(min = if (LocalDensity.current.fontScale > 1.2f) 64.dp else AppSettingDensity.MinTouch),
                    selectedContentColor = palette.settings.accent,
                    unselectedContentColor = palette.settings.secondaryText,
                    text = { Text(label, style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
    }
}
