package io.legado.app.ui.widget.compose

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor

data class AppManagementAction(
    val text: String,
    @param:DrawableRes val iconRes: Int? = null,
    val primary: Boolean = false,
    val danger: Boolean = false,
    val onClick: () -> Unit = {},
    val menuActions: (() -> List<AppManagementMenuAction>)? = null
)

private fun AppManagementAction.role() = ChromeActionRole(primary, danger, menuActions != null)

private fun AppManagementAction.menuItems(): List<AppManagementMenuAction> =
    menuActions?.invoke() ?: listOf(AppManagementMenuAction(text, danger = danger, onClick = onClick))

@Composable
fun AppManagementScaffold(
    title: String,
    selectedCount: Int,
    totalCount: Int,
    modifier: Modifier = Modifier,
    palette: AppManagementPalette = rememberAppManagementPalette(),
    searchQuery: String? = null,
    searchHint: String? = null,
    onSearchChange: ((String) -> Unit)? = null,
    topActions: List<AppManagementAction> = emptyList(),
    bottomActions: List<AppManagementAction> = emptyList(),
    onBack: (() -> Unit)? = null,
    onSelectAll: (() -> Unit)? = null,
    onInvertSelection: (() -> Unit)? = null,
    content: @Composable (AppManagementPalette) -> Unit
) {
    LegadoComposeTheme {
        Column(modifier.fillMaxSize().background(Color.Transparent)) {
            AppManagementTopBar(title, palette, searchQuery, searchHint, onSearchChange, topActions, onBack)
            Box(Modifier.weight(1f)) { content(palette) }
            AppManagementSelectionBottomBar(selectedCount, totalCount, palette, bottomActions, onSelectAll, onInvertSelection)
        }
    }
}

@Composable
private fun AppManagementTopBar(
    title: String,
    palette: AppManagementPalette,
    searchQuery: String?,
    searchHint: String?,
    onSearchChange: ((String) -> Unit)?,
    actions: List<AppManagementAction>,
    onBack: (() -> Unit)?
) {
    val context = LocalContext.current
    val pageColor = palette.settings.page
    val requested = Color(if (AppConfig.immersiveManageBar) context.backgroundColor else context.primaryColor)
    val color = opaqueChromeSurface(requested, pageColor, AppConfig.isNightTheme)
    val foreground = readableChromeColor(Color(context.titleTextColor), color)
    Column(
        Modifier.fillMaxWidth().background(color)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val slots = AppChromeActionPolicy.topSlots(maxWidth.value, LocalDensity.current.fontScale, onBack != null)
            val plan = AppChromeActionPolicy.topPlan(actions.map { it.role() }, slots)
            AppChromeTopBar(title, color, foreground, palette, onBack) {
                plan.direct.forEach { index ->
                    val action = actions[index]
                    val icon = action.iconRes ?: R.drawable.ic_more_vert
                    val tint = readableChromeColor(if (action.danger) palette.settings.danger else foreground, color)
                    if (action.menuActions != null) {
                        AppChromeOverflow(action.menuActions, palette, iconRes = icon, label = action.text, tint = tint)
                    } else {
                        AppChromeIconAction(
                            iconRes = icon,
                            label = action.text,
                            tint = if (action.primary && !action.danger)
                                readableChromeColor(palette.settings.onAccent, palette.settings.accent) else tint,
                            primary = action.primary && !action.danger,
                            container = palette.settings.accent,
                            onClick = action.onClick
                        )
                    }
                }
                if (plan.overflow.isNotEmpty()) {
                    AppChromeOverflow(
                        actionsProvider = { plan.overflow.flatMap { actions[it].menuItems() } },
                        palette = palette,
                        tint = foreground
                    )
                }
            }
        }
        onSearchChange?.let {
            AppChromeSearch(
                query = searchQuery.orEmpty(), hint = searchHint.orEmpty(), palette = palette,
                onQueryChange = it,
                modifier = Modifier.padding(start = AppChromeSpacing.Horizontal, end = AppChromeSpacing.Horizontal, bottom = 8.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppManagementSelectionBottomBar(
    selectedCount: Int,
    totalCount: Int,
    palette: AppManagementPalette,
    actions: List<AppManagementAction>,
    onSelectAll: (() -> Unit)?,
    onInvertSelection: (() -> Unit)?
) {
    val active = selectedCount > 0
    val currentActive by rememberUpdatedState(active)
    val spatial = chromeSpatialSpec<IntSize>(fast = true)
    val effects = chromeEffectsSpec<Float>()
    // Keep callbacks guarded even while an exiting selection bar is still on screen.
    AnimatedVisibility(
        visible = active,
        enter = expandVertically(spatial, expandFrom = Alignment.Bottom) + fadeIn(effects),
        exit = shrinkVertically(spatial, shrinkTowards = Alignment.Bottom) + fadeOut(effects)
    ) {
        val colors = palette.settings
        val surface = opaqueChromeSurface(Color(colors.bottomBar), colors.page, AppConfig.isNightTheme)
        val foreground = readableChromeColor(colors.bottomBarText, surface)
        val mainIndex = AppChromeActionPolicy.batchPrimary(actions.map { it.role() })
        val mainAction = mainIndex?.let(actions::get)
        val others = actions.filterIndexed { index, _ -> index != mainIndex }
        Column(
            Modifier.fillMaxWidth().background(surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = AppChromeSpacing.Horizontal, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.select_all_count, selectedCount, totalCount),
                    color = foreground,
                    fontSize = 15.sp,
                    fontFamily = colors.bodyFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).heightIn(min = AppChromeSpacing.TouchTarget)
                        .clickable(enabled = active && onSelectAll != null, role = Role.Button) {
                            if (currentActive) onSelectAll?.invoke()
                        }.padding(vertical = 10.dp)
                )
                onInvertSelection?.let { action ->
                    CompactSelectionButton(
                        stringResource(R.string.revert_selection), palette,
                        enabled = active, onClick = { if (currentActive) action() }
                    )
                }
            }
            if (mainAction != null || others.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    mainAction?.let { action ->
                        CompactSelectionButton(
                            action.text, palette, primary = action.primary, enabled = active,
                            onClick = { if (currentActive) action.onClick() }
                        )
                    }
                    if (others.isNotEmpty()) {
                        AppChromeOverflow(
                            actionsProvider = {
                                others.flatMap { it.menuItems() }.map { item ->
                                    item.copy(onClick = { if (currentActive && item.enabled) item.onClick() })
                                }
                            },
                            palette = palette,
                            tint = foreground,
                            enabled = active
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSelectionButton(
    text: String,
    palette: AppManagementPalette,
    primary: Boolean = false,
    enabled: Boolean,
    onClick: () -> Unit
) {
    if (enabled) {
        LegadoMiuixActionButton(
            text = text, palette = palette.miuix, onClick = onClick, primary = primary,
            minWidth = 0.dp, minHeight = AppChromeSpacing.TouchTarget,
            insidePadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        )
    } else {
        TextButton(onClick = {}, enabled = false, modifier = Modifier.heightIn(min = AppChromeSpacing.TouchTarget)) {
            Text(text)
        }
    }
}
