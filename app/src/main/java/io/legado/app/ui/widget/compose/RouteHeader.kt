package io.legado.app.ui.widget.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.elevation
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.lib.theme.transparentNavBar
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconView

internal data class RouteHeaderAction(
    val label: String,
    val icon: Painter? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.ALWAYS,
    val id: Int? = null,
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val children: List<RouteHeaderAction> = emptyList(),
    val onClick: () -> Unit = {},
)

/** Native route-owned header. Caller owns navigation and action callbacks; no
 * ActionBar/Menu/Toolbar is installed. Parent owns horizontal/bottom insets. */
@Composable
internal fun RouteHeader(
    title: String,
    onBack: () -> Unit,
    actions: List<RouteHeaderAction> = emptyList(),
    modifier: Modifier = Modifier,
    onOverflowOpening: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val eInk = AppConfig.isEInkMode
    val foreground = Color(context.titleTextColor)
    val background = when {
        eInk -> colorResource(R.color.white)
        context.transparentNavBar -> Color.Transparent
        else -> Color(context.primaryColor)
    }
    val iconColors = MenuIconColors(normal = foreground, selected = foreground)
    val overflowColors = MenuIconColors(normal = Color(context.primaryTextColor), selected = Color(context.primaryTextColor))
    val elevation = with(LocalDensity.current) { context.elevation.toDp() }
    val shadowModifier = if (!eInk && !context.transparentNavBar) Modifier.shadow(elevation) else Modifier
    val backLabel = stringResource(R.string.go_back)
    val overflowLabel = stringResource(R.string.more_menu)

    Column(modifier.fillMaxWidth().then(shadowModifier).background(background).windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Real visible constraint, not screenWidthDp: the parent has already
            // subtracted cutout/side/IME insets. Preserve title area and 48dp
            // accessible icon targets rather than scale the icons to fit.
            val density = LocalDensity.current
            val textMeasurer = rememberTextMeasurer()
            val actionStyle = MaterialTheme.typography.labelLarge
            val iconPx = with(density) { 48.dp.roundToPx() }.coerceAtLeast(1)
            val textPadPx = with(density) { 24.dp.roundToPx() }
            val widths = actions.map { action ->
                if (action.icon != null || !action.visible) iconPx else
                    (textMeasurer.measure(AnnotatedString(action.label), style = actionStyle,
                        maxLines = 1, softWrap = false).size.width + textPadPx).coerceAtLeast(iconPx)
            }
            val available = with(density) { (maxWidth - 48.dp - 72.dp).roundToPx() }
            val layout = routeHeaderMeasuredLayout(actions.mapIndexed { index, action ->
                RouteHeaderMeasure(action.placement, widths[index], action.visible)
            }, available, iconPx)
            // Explicit IDs retain authority through visibility/order changes. The
            // legacy About/BookInfo actions have fixed order and no dynamic IDs.
            val ids = routeHeaderKeys(actions.map { it.id })
            val childIds = actions.map { parent ->
                require(parent.children.none { it.children.isNotEmpty() }) { "Nested route header submenu depth exceeds one" }
                routeHeaderKeys(parent.children.map { it.id })
            }
            val currentActions by rememberUpdatedState(ids.zip(actions).toMap())
            val currentStates by rememberUpdatedState(ids.zip(actions.mapIndexed { index, action ->
                RouteHeaderActionState(action.visible, action.enabled, childIds[index].zip(
                    action.children.map { RouteHeaderActionState(it.visible, it.enabled) }
                ).toMap())
            }).toMap())
            val currentInline by rememberUpdatedState(layout.inline.mapTo(hashSetOf()) { ids[it] })
            val currentOverflow by rememberUpdatedState(layout.overflow.mapTo(hashSetOf()) { ids[it] })
            var ownerActive by remember { mutableStateOf(false) }
            DisposableEffect(Unit) {
                ownerActive = true
                onDispose { ownerActive = false }
            }
            // A change of menu membership or placement invalidates the old popup
            // and stale click closures. Check-state updates alone keep it open.
            val menuEpoch = remember(layout.inline.map { ids[it] }, layout.overflow.map { ids[it] },
                ids.zip(childIds), actions.map { Triple(it.visible, it.enabled, it.children.map { child -> child.visible to child.enabled }) }) { Any() }
            val currentEpoch by rememberUpdatedState(menuEpoch)
            var popup by remember(menuEpoch) { mutableStateOf<RouteHeaderPopup?>(null) }
            // Editor owners prepare their real menu state synchronously on the
            // user event. Keep a request outside menuEpoch so changes caused by
            // that preparation cannot erase the newly requested overflow.
            var openingRequest by remember { mutableStateOf<Any?>(null) }
            val requested = openingRequest
            if (requested != null) {
                SideEffect {
                    if (openingRequest === requested) {
                        openingRequest = null
                        if (routeHeaderCanFinishOverflowOpening(
                                ownerActive, currentOverflow.isNotEmpty(),
                                popup != null, menuEpoch === currentEpoch,
                            )
                        ) {
                            popup = RouteHeaderPopup(fromOverflow = true)
                        }
                    }
                }
            }
            fun rootKeys(fromOverflow: Boolean) = if (fromOverflow) currentOverflow else currentInline
            fun choose(id: RouteHeaderKey, fromOverflow: Boolean, expectedPopup: RouteHeaderPopup? = null) {
                if (openingRequest != null || menuEpoch !== currentEpoch || popup !== expectedPopup) return
                val state = routeHeaderActionAt(ownerActive, rootKeys(fromOverflow), currentStates, id) ?: return
                if (state.children.isNotEmpty()) {
                    if (state.children.values.any { it.visible }) popup = RouteHeaderPopup(fromOverflow, id)
                } else {
                    popup = null
                    if (routeHeaderCanDispatch(ownerActive, rootKeys(fromOverflow), currentStates, id)) {
                        currentActions[id]?.onClick?.invoke()
                    }
                }
            }
            fun chooseChild(parent: RouteHeaderKey, child: RouteHeaderKey, expected: RouteHeaderPopup) {
                if (menuEpoch !== currentEpoch || popup !== expected || expected.parent != parent) return
                if (!routeHeaderCanDispatch(ownerActive, rootKeys(expected.fromOverflow), currentStates, parent, child)) return
                val action = currentActions[parent] ?: return
                val index = routeHeaderKeys(action.children.map { it.id }).indexOf(child)
                if (index < 0) return
                popup = null
                action.children[index].onClick()
            }
            val submenuContent: @Composable (RouteHeaderKey, RouteHeaderPopup) -> Unit = { parentId, opened ->
                val parentIndex = ids.indexOf(parentId)
                if (parentIndex >= 0) {
                    val parent = actions[parentIndex]
                    if (parent.visible && parent.enabled) {
                        parent.children.forEachIndexed { index, action ->
                            if (action.visible) {
                                val id = childIds[parentIndex][index]
                                key(id) {
                                    RouteHeaderMenuItem(action, overflowColors) { chooseChild(parentId, id, opened) }
                                }
                            }
                        }
                    }
                }
            }
            val backAction: () -> Unit = {
                openingRequest = null
                onBack()
            }
            val titleContent: @Composable () -> Unit = {
                Text(
                    text = title,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    color = foreground,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val actionContent: @Composable () -> Unit = {
                layout.inline.forEach { index ->
                    val action = actions[index]
                    val id = ids[index]
                    key(id) {
                        Box {
                            val icon = action.icon
                            if (icon != null) RouteHeaderIcon(action.label, icon, iconColors,
                                enabled = action.enabled, checked = action.checked) { choose(id, false) }
                            else RouteHeaderText(action, with(density) { widths[index].toDp() }, foreground) {
                                choose(id, false)
                            }
                            val opened = popup?.takeIf { !it.fromOverflow && it.parent == id }
                            DropdownMenu(expanded = opened != null && action.visible && action.enabled,
                                onDismissRequest = { if (popup === opened) popup = null }) {
                                if (opened != null) submenuContent(id, opened)
                            }
                        }
                    }
                }
                if (layout.overflow.isNotEmpty()) {
                    Box {
                        RouteHeaderIcon(overflowLabel, painterResource(R.drawable.ic_more_vert), iconColors) {
                            if (routeHeaderCanFinishOverflowOpening(
                                    ownerActive, currentOverflow.isNotEmpty(),
                                    popup != null || openingRequest != null, menuEpoch === currentEpoch,
                                )
                            ) {
                                if (onOverflowOpening == null) {
                                    // Unchanged immediate path for existing route owners.
                                    popup = RouteHeaderPopup(fromOverflow = true)
                                } else {
                                    onOverflowOpening()
                                    openingRequest = Any()
                                }
                            }
                        }
                        val opened = popup?.takeIf { it.fromOverflow }
                        DropdownMenu(expanded = opened != null, onDismissRequest = {
                            if (popup === opened) popup = null
                        }) {
                            if (opened != null) {
                                val parent = opened.parent
                                if (parent == null) {
                                    layout.overflow.forEach { index ->
                                        val action = actions[index]
                                        val id = ids[index]
                                        key(id) {
                                            RouteHeaderMenuItem(action, overflowColors) { choose(id, true, opened) }
                                        }
                                    }
                                } else {
                                    submenuContent(parent, opened)
                                }
                            }
                        }
                    }
                }
            }
            val actionWidth = with(density) {
                (layout.inline.sumOf { widths[it] } + if (layout.overflow.isEmpty()) 0 else iconPx).toDp()
            }
            if (maxWidth < 48.dp + actionWidth) {
                // Pathologically narrow multi-window fallback: never squeeze
                // mandatory icon targets. Scroll only the action row if needed.
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        RouteHeaderIcon(backLabel, painterResource(R.drawable.ic_arrow_back), iconColors, onClick = backAction)
                        Box(Modifier.weight(1f)) { titleContent() }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { actionContent() }
                }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    RouteHeaderIcon(backLabel, painterResource(R.drawable.ic_arrow_back), iconColors, onClick = backAction)
                    Box(Modifier.weight(1f)) { titleContent() }
                    actionContent()
                }
            }
        }
        if (eInk) Box(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.divider)))
    }
}

private class RouteHeaderPopup(val fromOverflow: Boolean, val parent: RouteHeaderKey? = null)

@Composable
private fun RouteHeaderMenuItem(action: RouteHeaderAction, colors: MenuIconColors, onClick: () -> Unit) {
    val icon = action.icon
    val checked = action.checked
    DropdownMenuItem(
        text = { Text(action.label) },
        modifier = Modifier.semantics { checked?.let { selected = it } },
        enabled = action.enabled,
        leadingIcon = if (icon != null) ({
            MenuIconView(MenuIcon.Painted(icon), colors = colors, enabled = action.enabled)
        }) else null,
        trailingIcon = if (checked != null) ({
            if (checked) MenuIconView(
                MenuIcon.Painted(painterResource(R.drawable.ic_check)), colors = colors, enabled = action.enabled,
            ) else Box(Modifier.size(24.dp))
        }) else null,
        onClick = onClick,
    )
}

@Composable
private fun RouteHeaderIcon(
    label: String,
    painter: Painter,
    colors: MenuIconColors,
    enabled: Boolean = true,
    checked: Boolean? = null,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = label
            checked?.let { selected = it }
        },
    ) {
        MenuIconView(icon = MenuIcon.Painted(painter), colors = colors, enabled = enabled)
    }
}

@Composable
private fun RouteHeaderText(action: RouteHeaderAction, width: Dp, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.width(width).heightIn(min = 48.dp)
            .clickable(enabled = action.enabled, role = Role.Button, onClick = onClick)
            .semantics { action.checked?.let { selected = it } }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(action.label, style = MaterialTheme.typography.labelLarge,
            color = if (action.enabled) color else color.copy(alpha = .38f),
            maxLines = 1, softWrap = false)
    }
}
