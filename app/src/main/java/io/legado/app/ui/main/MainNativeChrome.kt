package io.legado.app.ui.main

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarArrangement
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppChromeNavigationSurface
import io.legado.app.ui.widget.compose.chromeEffectsSpec
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** A read-only snapshot of the existing Android menu. The pager remains the only route owner. */
internal data class MainChromeTab(
    val menuId: Int,
    val title: String,
    val icon: Drawable?,
    val tint: Int?,
    val badge: Int = 0,
    val longPress: Boolean = false,
    val enabled: Boolean = true,
)

internal data class MainChromeSnapshot(
    val tabs: List<MainChromeTab> = emptyList(),
    val selectedMenuId: Int = 0,
    val standard: Boolean = false,
    val animate: Boolean = true,
    val pagerProgress: MainChromePagerProgress? = null,
)

/** Visual progress follows actual ViewPager content scroll; never selects a route. */
internal data class MainChromePagerProgress(val fromMenuId: Int, val toMenuId: Int, val fraction: Float) {
    fun indicator(menuId: Int): Float = when {
        fromMenuId == toMenuId -> if (menuId == fromMenuId) 1f else 0f
        menuId == fromMenuId -> 1f - fraction
        menuId == toMenuId -> fraction
        else -> 0f
    }
}
internal object MainChromeNavigationPolicy {
    fun progress(fromMenuId: Int, toMenuId: Int, fraction: Float): MainChromePagerProgress? =
        if (!fraction.isFinite()) null else MainChromePagerProgress(fromMenuId, toMenuId, fraction.coerceIn(0f, 1f))

    /** Preserve the selected logical destination when visible tabs reorder; if hidden, go to bookshelf. */
    fun selectedPosition(oldRoute: Int?, routes: List<Int>, bookshelfRoute: Int): Int =
        oldRoute?.let(routes::indexOf)?.takeIf { it >= 0 }
            ?: routes.indexOf(bookshelfRoute).takeIf { it >= 0 }
            ?: 0

    fun isSelected(menuId: Int, selectedMenuId: Int): Boolean = menuId == selectedMenuId
}

/** Snapshot the stateful icon without altering the Menu-owned drawable or its callback. */
internal fun Drawable?.snapshotMainChromeIcon(context: Context, selected: Boolean): Drawable? {
    val original = this ?: return null
    val state = if (selected) intArrayOf(android.R.attr.state_checked, android.R.attr.state_selected) else intArrayOf()
    original.constantState?.newDrawable(context.resources)?.mutate()?.let { copy ->
        copy.state = state
        return copy
    }
    // Some custom provider drawables have no ConstantState. Preserve them as an isolated bitmap.
    val oldBounds = Rect(original.bounds)
    val oldState = original.state.clone()
    return try {
        val width = original.intrinsicWidth.coerceIn(1, 128)
        val height = original.intrinsicHeight.coerceIn(1, 128)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        original.state = state
        original.setBounds(0, 0, width, height)
        original.draw(Canvas(image))
        BitmapDrawable(context.resources, image)
    } finally {
        original.bounds = oldBounds
        original.state = oldState
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MainNativeChrome(snapshot: MainChromeSnapshot, onClick: (Int) -> Unit, onLongClick: (Int) -> Unit) {
    LegadoComposeTheme {
        if (snapshot.tabs.isEmpty()) return@LegadoComposeTheme
        val miuix = rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
        // The existing host owns the glass/opacity/wallpaper and the system navigation inset.
        // The Miuix native bar exposes a RowScope slot; arbitrary user icons/badges require that slot
        // rather than its ImageVector-only NavigationBarItem. The 48dp floating bar similarly needs
        // a compact slot instead of stretching the existing Floating Search geometry to 64dp.
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight()) {
        val scrollNeeded = maxWidth < (if (snapshot.standard && !miuix) 56.dp else 48.dp) * snapshot.tabs.size
        if (scrollNeeded) {
            // Foldables / very narrow multi-window: don't shrink tap areas or hide destinations.
            val scroll = rememberScrollState()
            val density = LocalDensity.current
            val selectedIndex = snapshot.tabs.indexOfFirst { it.menuId == snapshot.selectedMenuId }
            LaunchedEffect(selectedIndex, maxWidth) {
                if (selectedIndex >= 0) {
                    val target = with(density) { (48.dp * selectedIndex - (maxWidth - 48.dp) / 2).roundToPx() }
                    scroll.scrollTo(target.coerceIn(0, scroll.maxValue))
                }
            }
            Row(Modifier.fillMaxWidth().fillMaxHeight().horizontalScroll(scroll).selectableGroup()) {
                snapshot.tabs.forEach { tab -> key(tab.menuId) {
                    MainChromeSlot(tab, snapshot, miuix, Modifier.width(48.dp), onClick, onLongClick)
                } }
            }
        } else if (!snapshot.standard && !miuix) {
            // Real M3 Expressive floating bar shell. Keep existing progress-aware slots
            // because the native item has no long-press API for the merged discovery route.
            ShortNavigationBar(modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                containerColor = Color.Transparent, windowInsets = WindowInsets(0, 0, 0, 0),
                arrangement = ShortNavigationBarArrangement.EqualWeight) {
                // ShortNavigationBar's item measurement expects native item internals;
                // use a single full-width Row to share width for arbitrary legacy icons.
                Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
                    snapshot.tabs.forEach { tab -> key(tab.menuId) {
                        MainChromeSlot(tab, snapshot, miuix = false, Modifier.weight(1f), onClick, onLongClick)
                    } }
                }
            }
        } else {
            AppChromeNavigationSurface(snapshot.standard) {
                snapshot.tabs.forEach { tab -> key(tab.menuId) {
                    if (snapshot.standard && !miuix && !tab.longPress) {
                        MaterialStandardChromeItem(tab, snapshot, onClick)
                    } else {
                        MainChromeSlot(tab, snapshot, miuix, Modifier.weight(1f), onClick, onLongClick)
                    }
                } }
            }
        }
        } // BoxWithConstraints
    }
}

/** Native Material3 item supports arbitrary composable icons and badges, but not long press. */
@Composable
private fun RowScope.MaterialStandardChromeItem(tab: MainChromeTab, snapshot: MainChromeSnapshot, onClick: (Int) -> Unit) {
    val selected = MainChromeNavigationPolicy.isSelected(tab.menuId, snapshot.selectedMenuId)
    NavigationBarItem(
        selected = selected, onClick = { onClick(tab.menuId) }, enabled = tab.enabled,
        icon = { MainChromeIcon(tab, 24, selected) },
        modifier = Modifier.semantics {
            contentDescription = if (tab.badge > 0) "${tab.title} · ${tab.badge}" else tab.title
        },
        label = { Text(tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        alwaysShowLabel = true
    )
}

/** 48dp compact target, independent stable keys, and motion only for visual selection, never pager state. */
@Composable
private fun MainChromeSlot(
    tab: MainChromeTab, snapshot: MainChromeSnapshot, miuix: Boolean, modifier: Modifier,
    onClick: (Int) -> Unit, onLongClick: (Int) -> Unit,
) {
    val selected = MainChromeNavigationPolicy.isSelected(tab.menuId, snapshot.selectedMenuId)
    val animatedIndicator by animateFloatAsState(
        if (selected) 1f else 0f,
        animationSpec = if (snapshot.animate && snapshot.pagerProgress == null) chromeEffectsSpec<Float>() else snap(),
        label = "mainChromeSelection",
    )
    val indicator = snapshot.pagerProgress?.indicator(tab.menuId) ?: animatedIndicator
    val ink = if (miuix) MiuixTheme.colorScheme.onSurfaceContainer else MaterialTheme.colorScheme.onSurface
    val inactive = if (miuix) ink.copy(alpha = .70f) else MaterialTheme.colorScheme.onSurfaceVariant
    val active = if (miuix) ink else MaterialTheme.colorScheme.primary
    // The confirmed M3 Expressive design uses the active accent family, not an
    // unrelated default secondary-purple container mixed with legacy blue icons.
    val pill = if (miuix) MiuixTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
    val activeIcon = if (miuix) ink else MaterialTheme.colorScheme.onPrimaryContainer
    val iconColor = if (selected) activeIcon else inactive
    val stockTint = if (tab.tint != null) iconColor.copy(alpha = iconColor.alpha * if (tab.enabled) 1f else .38f).toArgb() else null
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier.fillMaxHeight().clip(shape)
            .combinedClickable(
                role = Role.Tab,
                enabled = tab.enabled,
                onClick = { onClick(tab.menuId) },
                onLongClick = if (tab.longPress) ({ onLongClick(tab.menuId) }) else null,
            )
            .semantics {
                this.selected = selected
                contentDescription = if (tab.badge > 0) "${tab.title} · ${tab.badge}" else tab.title
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.height(32.dp)) {
            if (!miuix || snapshot.standard) {
                Box(Modifier.width(if (snapshot.standard && !miuix) 64.dp else 54.dp)
                    .height(if (snapshot.standard) 30.dp else 28.dp).clip(RoundedCornerShape(50))
                    .background(pill.copy(alpha = indicator * .88f)))
            }
            MainChromeIcon(tab, 24, selected, stockTint)
        }
        // In floating mode reserve the same label baseline for every destination;
        // only the selected label is visible, preserving pager/long-press hit geometry.
        if (snapshot.standard || selected) Text(
            tab.title,
            color = if (selected && !miuix) active else ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = if (snapshot.standard) 12.sp else 11.sp,
            lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        ) else Spacer(Modifier.height(with(LocalDensity.current) { 14.sp.toDp() }))
    }
}

@Composable
private fun MainChromeIcon(tab: MainChromeTab, iconDp: Int, selected: Boolean, themeTint: Int? = tab.tint) {
    BadgedBox(badge = {
        if (tab.badge > 0) Badge { Text(tab.badge.toString(), maxLines = 1) }
    }) {
        AndroidView(
            factory = { context -> ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isFocusable = false
                isClickable = false
            } },
            update = { view ->
                view.isSelected = selected
                view.isEnabled = tab.enabled
                val drawable = tab.icon?.constantState?.newDrawable(view.resources)?.mutate() ?: tab.icon
                drawable?.state = tab.icon?.state ?: intArrayOf()
                view.setImageDrawable(drawable)
                if (themeTint != null) view.setColorFilter(themeTint) else view.clearColorFilter()
            },
            onRelease = { it.setImageDrawable(null) },
            modifier = Modifier.size(iconDp.dp),
        )
    }
}
