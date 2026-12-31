package io.legado.app.ui.widget.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.unit.IntRect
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
import kotlin.math.ceil
import kotlin.math.floor
import android.view.View

internal data class RouteHeaderAction(
    val label: String,
    val icon: Painter? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.ALWAYS,
    val id: Int? = null,
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val children: List<RouteHeaderAction> = emptyList(),
    val iconTint: Color? = null,
    val onClick: () -> Unit = {},
    val onAnchoredClick: ((RouteHeaderAnchor) -> Unit)? = null,
    val onAnchoredLongClick: ((RouteHeaderAnchor) -> Unit)? = null,
)

/** A real Compose action's exact bounds in its actual window, not a dummy
 * platform image view. Leases can outlive an asynchronous data request. */
internal class RouteHeaderAnchor internal constructor(
    val host: View,
    val boundsInWindow: IntRect,
    private val current: () -> Boolean,
) {
    fun isCurrent(): Boolean = current()
}

private class RouteHeaderGeometry {
    var coordinates: LayoutCoordinates? = null
    var lastBounds: IntRect? = null
}

private fun routeHeaderBounds(coordinates: LayoutCoordinates?): IntRect? {
    val layout = coordinates?.takeIf { it.isAttached } ?: return null
    val bounds = layout.boundsInWindow()
    if (!bounds.left.isFinite() || !bounds.top.isFinite() ||
        !bounds.right.isFinite() || !bounds.bottom.isFinite() ||
        bounds.width <= 0f || bounds.height <= 0f) return null
    return IntRect(floor(bounds.left).toInt(), floor(bounds.top).toInt(),
        ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt())
}

/** Native route-owned header. Caller owns navigation and action callbacks; no
 * ActionBar/Menu/Toolbar is installed. Parent owns horizontal/bottom insets. */
@Composable
internal fun RouteHeader(
    title: String,
    onBack: () -> Unit,
    actions: List<RouteHeaderAction> = emptyList(),
    modifier: Modifier = Modifier,
    onOverflowOpening: (() -> Unit)? = null,
    subtitle: String? = null,
    foregroundOverride: Color? = null,
    backgroundOverride: Color? = null,
    forceOpaque: Boolean = false,
    onTitleClick: (() -> Unit)? = null,
    titleContentOverride: @Composable (() -> Unit)? = null,
    showOverflowIcons: Boolean = true,
    showBack: Boolean = true,
    includeStatusBarInsets: Boolean = true,
) {
    val context = LocalContext.current
    val anchorHost = LocalView.current
    val eInk = AppConfig.isEInkMode
    val foreground = foregroundOverride ?: Color(context.titleTextColor)
    val background = backgroundOverride ?: when {
        eInk -> colorResource(R.color.white)
        context.transparentNavBar && !forceOpaque -> Color.Transparent
        else -> Color(context.primaryColor)
    }
    val iconColors = MenuIconColors(normal = foreground, selected = foreground)
    val overflowColors = MenuIconColors(normal = Color(context.primaryTextColor), selected = Color(context.primaryTextColor))
    val elevation = with(LocalDensity.current) { context.elevation.toDp() }
    val shadowModifier = if (!eInk && (backgroundOverride?.let { it.alpha > 0f }
            ?: (!context.transparentNavBar || forceOpaque))) Modifier.shadow(elevation) else Modifier
    val backLabel = stringResource(R.string.go_back)
    val overflowLabel = stringResource(R.string.more_menu)

    val statusInsets = if (includeStatusBarInsets)
        Modifier.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)) else Modifier
    val backWidth = if (showBack) 48.dp else 0.dp
    Column(modifier.fillMaxWidth().then(shadowModifier).background(background).then(statusInsets)) {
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
            val available = with(density) { (maxWidth - backWidth - 72.dp).roundToPx() }
            val layout = routeHeaderMeasuredLayout(actions.mapIndexed { index, action ->
                RouteHeaderMeasure(action.placement, widths[index], action.visible)
            }, available, iconPx)
            // Explicit IDs retain authority through visibility/order changes. The
            // legacy About/BookInfo actions have fixed order and no dynamic IDs.
            val ids = routeHeaderKeys(actions.map { it.id })
            val childIds = actions.map { parent ->
                // Only actual inline leaf icons can provide a spatial anchor.
                if (parent.onAnchoredClick != null || parent.onAnchoredLongClick != null) {
                    require(parent.placement == RouteHeaderPlacement.ALWAYS &&
                        parent.icon != null && parent.children.isEmpty() && parent.id != null) {
                        "Anchored route header actions require a stable inline leaf icon"
                    }
                }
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
            val anchorLease = remember(anchorHost) { RouteHeaderAnchorLease() }
            DisposableEffect(anchorHost, anchorLease) {
                ownerActive = true
                onDispose {
                    anchorLease.revoke()
                    ownerActive = false
                }
            }
            // A change of menu membership or placement invalidates the old popup
            // and stale click closures. Check-state updates alone keep it open.
            val menuEpoch = remember(layout.inline.map { ids[it] }, layout.overflow.map { ids[it] },
                ids.zip(childIds), actions.map { Triple(it.visible, it.enabled, it.children.map { child -> child.visible to child.enabled }) },
                actions.map { (it.onAnchoredClick != null) to (it.onAnchoredLongClick != null) }) { Any() }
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
                anchorLease.revoke()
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
                anchorLease.revoke()
                popup = null
                action.children[index].onClick()
            }
            fun anchoredAction(
                id: RouteHeaderKey,
                longPress: Boolean,
                coordinates: () -> LayoutCoordinates?,
            ) {
                if (openingRequest != null || popup != null || menuEpoch !== currentEpoch ||
                    !routeHeaderCanDispatch(ownerActive, currentInline, currentStates, id)) return
                val action = currentActions[id] ?: return
                val callback = if (longPress) action.onAnchoredLongClick else action.onAnchoredClick
                if (callback == null || !anchorHost.isAttachedToWindow || !anchorHost.isShown) return
                val window = anchorHost.windowToken ?: return
                val root = anchorHost.rootView
                val bounds = routeHeaderBounds(coordinates()) ?: return
                val token = anchorLease.issue()
                val anchor = RouteHeaderAnchor(anchorHost, bounds) {
                    val latest = currentActions[id]
                    val stillAnchored = if (longPress) latest?.onAnchoredLongClick != null else latest?.onAnchoredClick != null
                    anchorLease.isCurrent(token) && menuEpoch === currentEpoch &&
                        routeHeaderCanDispatch(ownerActive, currentInline, currentStates, id) &&
                        stillAnchored && popup == null && openingRequest == null &&
                        anchorHost.isAttachedToWindow && anchorHost.isShown &&
                        anchorHost.rootView === root && anchorHost.windowToken == window &&
                        routeHeaderBounds(coordinates()) == bounds
                }
                if (anchor.isCurrent()) callback(anchor)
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
                                    RouteHeaderMenuItem(action, overflowColors, showIcon = showOverflowIcons) { chooseChild(parentId, id, opened) }
                                }
                            }
                        }
                    }
                }
            }
            val backAction: () -> Unit = {
                anchorLease.revoke()
                openingRequest = null
                onBack()
            }
            val titleContent: @Composable () -> Unit = {
                if (titleContentOverride != null) {
                    titleContentOverride()
                } else if (subtitle.isNullOrEmpty()) {
                    Text(
                        text = title,
                        modifier = Modifier.padding(horizontal = 8.dp),
                        color = foreground,
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Column(Modifier.padding(horizontal = 8.dp)) {
                        Text(title, color = foreground,
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, color = foreground,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            // Only the actual title region owns title taps; a native input
            // slot retains its own focus, IME and interaction owner.
            val titleInteraction = if (onTitleClick != null && titleContentOverride == null)
                Modifier.heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onTitleClick)
            else Modifier
            val actionContent: @Composable () -> Unit = {
                layout.inline.forEach { index ->
                    val action = actions[index]
                    val id = ids[index]
                    key(id) {
                        val hasAnchor = action.onAnchoredClick != null || action.onAnchoredLongClick != null
                        val geometry = if (hasAnchor) remember(anchorHost, id) { RouteHeaderGeometry() } else null
                        if (geometry != null) {
                            DisposableEffect(geometry) {
                                onDispose {
                                    geometry.coordinates = null
                                    geometry.lastBounds = null
                                    anchorLease.revoke()
                                }
                            }
                        }
                        Box(if (geometry != null) Modifier.onGloballyPositioned {
                            val bounds = routeHeaderBounds(it)
                            // Invalidate even A→B→A layout changes, not only
                            // a different geometry at the eventual callback.
                            if (geometry.lastBounds != bounds) anchorLease.revoke()
                            geometry.lastBounds = bounds
                            geometry.coordinates = it
                        } else Modifier) {
                            val icon = action.icon
                            if (icon != null) RouteHeaderIcon(action.label, icon, iconColors.withActionTint(action.iconTint),
                                enabled = action.enabled, checked = action.checked,
                                onLongClick = if (action.onAnchoredLongClick != null) {
                                    { anchoredAction(id, true) { geometry?.coordinates } }
                                } else null) {
                                    if (action.onAnchoredClick != null) anchoredAction(id, false) { geometry?.coordinates }
                                    else choose(id, false)
                                }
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
                                anchorLease.revoke()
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
                                            RouteHeaderMenuItem(action, overflowColors, showIcon = showOverflowIcons) { choose(id, true, opened) }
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
            if (maxWidth < backWidth + actionWidth) {
                // Pathologically narrow multi-window fallback: never squeeze
                // mandatory icon targets. Scroll only the action row if needed.
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (showBack) RouteHeaderIcon(backLabel, painterResource(R.drawable.ic_arrow_back), iconColors, onClick = backAction)
                        Box(Modifier.weight(1f).then(titleInteraction), contentAlignment = Alignment.CenterStart) { titleContent() }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { actionContent() }
                }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showBack) RouteHeaderIcon(backLabel, painterResource(R.drawable.ic_arrow_back), iconColors, onClick = backAction)
                    Box(Modifier.weight(1f).then(titleInteraction), contentAlignment = Alignment.CenterStart) { titleContent() }
                    actionContent()
                }
            }
        }
        if (eInk) Box(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.divider)))
    }
}

private class RouteHeaderPopup(val fromOverflow: Boolean, val parent: RouteHeaderKey? = null)

@Composable
private fun RouteHeaderMenuItem(action: RouteHeaderAction, colors: MenuIconColors, showIcon: Boolean = true, onClick: () -> Unit) {
    val icon = action.icon
    val checked = action.checked
    DropdownMenuItem(
        text = { Text(action.label) },
        modifier = Modifier.semantics { checked?.let { selected = it } },
        enabled = action.enabled,
        leadingIcon = if (showIcon && icon != null) ({
            MenuIconView(MenuIcon.Painted(icon), colors = colors.withActionTint(action.iconTint), enabled = action.enabled)
        }) else null,
        trailingIcon = if (checked != null) ({
            if (checked) MenuIconView(
                MenuIcon.Painted(painterResource(R.drawable.ic_check)), colors = colors, enabled = action.enabled,
            ) else Box(Modifier.size(24.dp))
        }) else null,
        onClick = onClick,
    )
}

private fun MenuIconColors.withActionTint(tint: Color?): MenuIconColors =
    tint?.let { copy(normal = it, selected = it) } ?: this

@Composable
private fun RouteHeaderIcon(
    label: String,
    painter: Painter,
    colors: MenuIconColors,
    enabled: Boolean = true,
    checked: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val semantics = Modifier.size(48.dp).semantics {
        contentDescription = label
        checked?.let { selected = it }
    }
    if (onLongClick == null) {
        IconButton(onClick = onClick, enabled = enabled, modifier = semantics) {
            MenuIconView(icon = MenuIcon.Painted(painter), colors = colors, enabled = enabled)
        }
    } else {
        // One real target, including TalkBack long-click semantics. Do not
        // overlay a click-only IconButton or a platform actionView.
        Box(semantics.combinedClickable(enabled = enabled, role = Role.Button,
            onClick = onClick, onLongClick = onLongClick),
            contentAlignment = Alignment.Center) {
            MenuIconView(icon = MenuIcon.Painted(painter), colors = colors, enabled = enabled)
        }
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
