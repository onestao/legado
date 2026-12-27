package io.legado.app.ui.widget.compose

import android.os.Build
import android.animation.ValueAnimator
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiuixSmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar as MiuixLargeTopAppBar
import top.yukonga.miuix.kmp.basic.ScrollBehavior as MiuixChromeScrollBehavior
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField

@Composable
internal fun useMiuixChrome(): Boolean =
    AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX

@Composable
internal fun reducedChromeMotion(): Boolean {
    val context = LocalContext.current
    val scale = if (Build.VERSION.SDK_INT >= 26) {
        if (ValueAnimator.areAnimatorsEnabled()) 1f else 0f
    } else {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
    }
    return AppMotionPolicy.reduced(AppConfig.isEInkMode, scale)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> chromeSpatialSpec(fast: Boolean = false): FiniteAnimationSpec<T> = when {
    reducedChromeMotion() -> snap()
    useMiuixChrome() -> folmeSpring(damping = 1f, response = if (fast) 0.25f else 0.38f)
    fast -> MaterialTheme.motionScheme.fastSpatialSpec()
    else -> MaterialTheme.motionScheme.defaultSpatialSpec()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> chromeEffectsSpec(): FiniteAnimationSpec<T> = when {
    reducedChromeMotion() -> snap()
    useMiuixChrome() -> folmeSpring(damping = 1f, response = 0.26f)
    else -> MaterialTheme.motionScheme.fastEffectsSpec()
}

/** Adapted from GPL-3.0 Legado Vox AppNavigationBar.kt:111–149, commit
 * 5e560860d82d9aba3568922229cbb8e3280700e8. Native RowScope; no synthetic
 * ShortNavigationBarRowScope. Existing host owns glass and insets.
 */
@Composable
internal fun AppChromeNavigationSurface(standard: Boolean, content: @Composable RowScope.() -> Unit) {
    val modifier = Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()
    if (useMiuixChrome()) {
        MiuixNavigationBar(modifier = modifier, color = Color.Transparent, showDivider = false,
            defaultWindowInsetsPadding = false) { content() }
    } else if (standard) {
        NavigationBar(modifier = modifier, containerColor = Color.Transparent,
            tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) { content() }
    } else Row(modifier, verticalAlignment = Alignment.CenterVertically, content = content)
}

/** Chrome must supply its own stable contrast surface even above wallpaper/glass. */
internal fun opaqueChromeSurface(surface: Color, page: Color, night: Boolean): Color {
    val base = if (page.alpha == 1f) page else page.compositeOver(if (night) Color.Black else Color.White)
    return if (surface.alpha == 1f) surface else surface.compositeOver(base)
}

/** Preserve a supplied foreground where it is legible; otherwise choose the better neutral. */
internal fun readableChromeColor(color: Color, surface: Color): Color {
    val background = if (surface.alpha == 1f) surface else surface.compositeOver(Color.White)
    val bg = background.luminance()
    val fg = color.compositeOver(background).luminance()
    val ratio = (maxOf(bg, fg) + 0.05f) / (minOf(bg, fg) + 0.05f)
    return if (ratio >= 4.5f) color else if (bg > 0.179f) Color.Black else Color.White
}

/** Same font/theme roles, genuine native toolbar in each engine; inset belongs to the parent. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppChromeTopBar(
    title: String,
    color: Color,
    contentColor: Color,
    palette: AppManagementPalette,
    onBack: (() -> Unit)?,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) = AppChromeTopBar(title, color, contentColor, palette, onBack, largeTitle = false, actions = actions)

/** Explicit opt-in for approved large-heading pages only. The caller owns the
 * remembered native scroll behavior and applies its nestedScrollConnection to
 * the actual scrolling content; the existing compact ABI remains unchanged. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppChromeTopBar(
    title: String,
    color: Color,
    contentColor: Color,
    palette: AppManagementPalette,
    onBack: (() -> Unit)?,
    largeTitle: Boolean,
    miuixScrollBehavior: MiuixChromeScrollBehavior? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val navigation: @Composable () -> Unit = {
        onBack?.let {
            AppChromeIconAction(
                iconRes = R.drawable.ic_arrow_back,
                label = stringResource(R.string.back),
                tint = contentColor,
                onClick = it
            )
        }
    }
    if (useMiuixChrome() && largeTitle && !AppConfig.isEInkMode) {
        MiuixLargeTopAppBar(
            title = title, largeTitle = title, color = color,
            titleColor = contentColor, largeTitleColor = contentColor,
            navigationIcon = navigation, actions = actions,
            scrollBehavior = miuixScrollBehavior,
            defaultWindowInsetsPadding = false
        )
    } else if (useMiuixChrome()) {
        MiuixSmallTopAppBar(
            title = title,
            color = color,
            titleColor = contentColor,
            navigationIcon = navigation,
            actions = actions,
            defaultWindowInsetsPadding = false
        )
    } else {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = palette.settings.titleFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = navigation,
            actions = actions,
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = color,
                navigationIconContentColor = contentColor,
                titleContentColor = contentColor,
                actionIconContentColor = contentColor
            )
        )
    }
}

@Composable
internal fun AppChromeIconAction(
    @DrawableRes iconRes: Int,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    container: Color = Color.Transparent
) {
    val icon: @Composable () -> Unit = {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
            modifier = Modifier.size(AppChromeSpacing.IconSize)
        )
    }
    val target = modifier.size(AppChromeSpacing.TouchTarget)
    if (useMiuixChrome()) {
        MiuixIconButton(
            onClick = onClick,
            modifier = target,
            enabled = enabled,
            backgroundColor = if (primary) container else Color.Transparent,
            minWidth = AppChromeSpacing.TouchTarget,
            minHeight = AppChromeSpacing.TouchTarget,
            content = icon
        )
    } else if (primary) {
        FilledIconButton(
            onClick = onClick, modifier = target, enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = container, contentColor = tint),
            content = icon
        )
    } else {
        IconButton(onClick = onClick, modifier = target, enabled = enabled, content = icon)
    }
}

// Opt-in only for guarded reader-rule management. Other screens retain their exact modifier.
internal val LocalAppManagementSearchFocusObserver = staticCompositionLocalOf<((Any, Boolean) -> Unit)?> { null }
internal val LocalAppManagementMenuObserver = staticCompositionLocalOf<((Any, Boolean) -> Unit)?> { null }

@Composable
internal fun AppChromeSearch(
    query: String,
    hint: String,
    palette: AppManagementPalette,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val observer = LocalAppManagementSearchFocusObserver.current
    val searchModifier = if (observer == null) modifier else {
        val token = remember { Any() }
        DisposableEffect(observer, token) { onDispose { observer(token, false) } }
        modifier.onFocusChanged { observer(token, it.hasFocus) }
    }
    val colors = palette.settings
    val background = opaqueChromeSurface(Color(colors.row), colors.page, AppConfig.isNightTheme)
    val foreground = readableChromeColor(colors.primaryText, background)
    val muted = readableChromeColor(colors.secondaryText, background)
    val isMiuix = useMiuixChrome()
    val searchRadius = if (AppConfig.isEInkMode) palette.miuix.actionRadius ?: AppChromeSpacing.SearchRadius
        else (if (isMiuix) 12.dp else 24.dp) * UiCorner.scale()
    val leading: @Composable () -> Unit = {
        Icon(painterResource(R.drawable.ic_search), contentDescription = null,
            tint = muted, modifier = Modifier.size(AppChromeSpacing.IconSize))
    }
    val trailing: @Composable () -> Unit = {
        if (query.isNotEmpty()) AppChromeIconAction(
            iconRes = R.drawable.ic_baseline_close,
            label = stringResource(R.string.clear),
            tint = muted,
            onClick = { onQueryChange("") }
        )
    }
    if (isMiuix) {
        MiuixTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = searchModifier.fillMaxWidth().heightIn(min = AppChromeSpacing.TouchTarget),
            backgroundColor = background,
            cornerRadius = searchRadius,
            label = hint,
            labelColor = muted,
            borderColor = colors.accent,
            useLabelAsPlaceholder = true,
            textStyle = TextStyle(color = foreground, fontFamily = colors.bodyFontFamily, fontSize = 15.sp),
            leadingIcon = leading,
            trailingIcon = trailing,
            singleLine = true
        )
    } else {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = searchModifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(color = foreground, fontFamily = colors.bodyFontFamily, fontSize = 15.sp),
            placeholder = { Text(hint, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = leading,
            trailingIcon = trailing,
            shape = RoundedCornerShape(searchRadius),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = background, unfocusedContainerColor = background,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                cursorColor = colors.accent
            )
        )
    }
}

private data class PendingChromeMenuAction(val generation: Int, val action: () -> Unit)

private class ScopedChromeMenuLease(private val observer: (Any, Boolean) -> Unit) {
    private val token = Any()
    private var active = true
    init { observer(token, true) }
    fun close() { if (active) { active = false; observer(token, false) } }
}

@Composable
internal fun AppChromeOverflow(
    actionsProvider: () -> List<AppManagementMenuAction>,
    palette: AppManagementPalette,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int = R.drawable.ic_more_vert,
    label: String = stringResource(R.string.more_menu),
    tint: Color = palette.settings.primaryText,
    enabled: Boolean = true
) {
    var show by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<List<AppManagementMenuAction>>(emptyList()) }
    var generation by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<PendingChromeMenuAction?>(null) }
    val currentEnabled by rememberUpdatedState(enabled)
    val menuObserver = LocalAppManagementMenuObserver.current
    var menuLease by remember { mutableStateOf<ScopedChromeMenuLease?>(null) }
    fun releaseMenuLease(expected: ScopedChromeMenuLease? = menuLease) {
        expected?.close()
        if (menuLease === expected) menuLease = null
    }
    DisposableEffect(Unit) { onDispose { releaseMenuLease() } }
    val colors = palette.settings
    val miuix = useMiuixChrome()
    // E-ink and explicitly reduced motion retain the existing snap-opening anchored
    // popup, instead of switching accessibility mode to an animated menu.
    if (miuix && reducedChromeMotion()) {
        LaunchedEffect(Unit) {
            pending = null
            show = false
            releaseMenuLease()
        }
        if (enabled) {
            AppManagementMoreActionButton(actionsProvider = actionsProvider, palette = palette,
                modifier = modifier.size(AppChromeSpacing.TouchTarget), iconRes = iconRes, contentDescription = label, tint = tint)
        } else {
            AppChromeIconAction(iconRes, label, tint, {}, modifier, enabled = false)
        }
        return
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            pending = null
            show = false
            releaseMenuLease()
        }
    }
    LaunchedEffect(pending) {
        val selected = pending ?: return@LaunchedEffect
        // Selection removes the anchored popup in this composition; dispatch only
        // after that disposal/frame and before admitting another open.
        val selectedLease = menuLease
        try {
            withFrameNanos { }
            if (pending === selected) {
                pending = null
                if (currentEnabled && generation == selected.generation) selected.action()
            }
        } finally {
            // Selection may synchronously hand off to a dialog, external
            // window or work owner. Keep this exact lease until that admission.
            releaseMenuLease(selectedLease)
        }
    }
    val menuSurface = opaqueChromeSurface(Color(colors.row), colors.page, AppConfig.isNightTheme)
    val menuForeground = readableChromeColor(colors.primaryText, menuSurface)
    val menuDanger = readableChromeColor(colors.danger, menuSurface)
    val menuAccent = readableChromeColor(colors.accent, menuSurface)
    Box(modifier) {
        AppChromeIconAction(
            iconRes, label, tint, enabled = enabled && pending == null,
            onClick = {
                if (currentEnabled && pending == null && !show) {
                    // Evaluate exactly once per open, preserving dynamic checks/availability.
                    val items = actionsProvider().filter { it.text.isNotBlank() }
                    if (items.isNotEmpty()) {
                        snapshot = items.filterNot { it.danger } + items.filter { it.danger }
                        generation++
                        menuLease = menuObserver?.let { ScopedChromeMenuLease(it) }
                        show = true
                    }
                }
            }
        )
        /*
         * Miuix 0.8.8 WindowListPopup creates an AndroidDialog containing
         * NavigationBackHandler. The pinned Activity 1.11 ComponentDialog and
         * ComponentActivity only publish OnBackPressedDispatcherOwner; they do
         * not provide NavigationEventDispatcherOwner required by that handler.
         * A parent owner would route Back to a different window. Use the
         * existing anchored Compose Popup/DropdownMenu in BOTH engines instead:
         * its focusable popup owns Back/outside dismissal, including legacy and
         * nested reader hosts, while Miuix keeps its actual icon, palette and
         * rounded menu styling. Do not fabricate an owner or swallow failures.
         */
        if (pending == null) {
            val displayedGeneration = generation
            key(displayedGeneration) {
                DropdownMenu(
                    expanded = show && enabled,
                    onDismissRequest = {
                        if (displayedGeneration == generation) {
                            show = false
                            if (pending == null) releaseMenuLease()
                        }
                    },
                    shape = RoundedCornerShape(if (miuix) palette.miuix.panelRadius ?: 16.dp else 12.dp),
                    containerColor = menuSurface,
                    tonalElevation = 0.dp,
                    shadowElevation = if (miuix) 8.dp else 6.dp,
                    border = if (miuix) BorderStroke(0.5.dp, colors.divider) else null
                ) {
                    snapshot.forEachIndexed { index, action ->
                        if (action.danger && index > 0 && !snapshot[index - 1].danger) {
                            HorizontalDivider(color = colors.divider)
                        }
                        DropdownMenuItem(
                            text = {
                                Text(action.text.toString(), fontSize = if (miuix) 15.sp else 14.sp,
                                    color = if (!action.enabled) colors.disabledText
                                    else if (action.danger) menuDanger else menuForeground,
                                    fontFamily = colors.bodyFontFamily)
                            },
                            trailingIcon = if (action.checked) ({
                                Icon(painterResource(R.drawable.ic_check), null, tint = menuAccent)
                            }) else null,
                            enabled = show && enabled && action.enabled,
                            modifier = Modifier.heightIn(min = AppChromeSpacing.TouchTarget)
                                .semantics { selected = action.checked },
                            onClick = {
                                // Old semantic actions retained during an exit animation
                                // cannot select a new menu generation or dispatch twice.
                                if (show && currentEnabled && action.enabled && pending == null &&
                                    displayedGeneration == generation
                                ) {
                                    show = false
                                    pending = PendingChromeMenuAction(displayedGeneration, action.onClick)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}
