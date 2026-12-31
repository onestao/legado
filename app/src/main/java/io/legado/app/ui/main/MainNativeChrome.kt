package io.legado.app.ui.main

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Build
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.rawNativeBackdrop
import io.legado.app.ui.widget.compose.RawBackdropReader
import io.legado.app.ui.widget.compose.LegadoBackdrop
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppChromeNavigationSurface
import io.legado.app.ui.widget.compose.chromeEffectsSpec
import kotlin.math.roundToInt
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
    val shortTitle: String = title,
)

internal data class MainChromeSnapshot(
    val tabs: List<MainChromeTab> = emptyList(),
    val selectedMenuId: Int = 0,
    val standard: Boolean = false,
    val animate: Boolean = true,
    val pagerProgress: MainChromePagerProgress? = null,
    val liquidLensReady: Boolean = false,
    val lensDepthDp: Float = 10f,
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

    /** Floating, non-scrolling navigation already has one real common lens. */
    fun slotOwnsSelectionIndicator(standard: Boolean, localFloatingIndicator: Boolean): Boolean =
        standard || localFloatingIndicator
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
internal fun MainNativeChrome(snapshot: MainChromeSnapshot, onClick: (Int) -> Unit,
    onLongClick: (Int) -> Unit, rawHost: StableLiquidGlassView? = null,
    onDragCommit: (Int) -> Unit = {},
    onRawReader: ((RawBackdropReader?) -> Unit)? = null,
    chromatic: Boolean = true,
    routeOwnedMaterial: Boolean = false,
    routeBackdrop: LegadoBackdrop? = null,
    routeMotion: MainChromeOpticalMotion? = null,
    routePressure: State<Float>? = null,
    onDockForegroundRecording: ((HomeDockOpticsProbe?) -> Unit)? = null,
    routeLensTint: Float = .35f,
) {
    LegadoComposeTheme {
        if (snapshot.tabs.isEmpty()) return@LegadoComposeTheme
        val miuix = rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
        // The existing host owns the glass/opacity/wallpaper and the system navigation inset.
        // The Miuix native bar exposes a RowScope slot; arbitrary user icons/badges require that slot
        // rather than its ImageVector-only NavigationBarItem. The 48dp floating bar similarly needs
        // a compact slot instead of stretching the existing Floating Search geometry to 64dp.
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight()) {
        val text = rememberTextMeasurer()
        val density = LocalDensity.current
        val titles = snapshot.tabs.map { it.shortTitle }
        val labelWidth = remember(titles, density, text) {
            titles.maxOf { title ->
                with(density) {
                    text.measure(AnnotatedString(title), style = TextStyle(fontSize = 11.sp),
                        maxLines = 1, softWrap = false).size.width.toDp() + 4.dp
                }
            }
        }
        val slotWidth = if (snapshot.standard) (if (!miuix) 56.dp else 48.dp)
            else maxOf(48.dp, labelWidth)
        val scrollNeeded = maxWidth < slotWidth * snapshot.tabs.size
        val localMotion = remember(miuix, snapshot.tabs.map { it.menuId to it.enabled }) { MainChromeOpticalMotion() }
        val motion = routeMotion ?: localMotion
        val view = LocalView.current
        require(!routeOwnedMaterial || rawHost == null) { "One route may not own two material engines" }
        require(routeOwnedMaterial || (routeBackdrop == null && routeMotion == null && routePressure == null))
        // A route-owned pressed lens reads a SUBREGION of the already recorded
        // dock material. Existing raw reader has no recorder/geometry ownership.
        // Do not change either route capture count or shared budget.
        val optical = (rawHost != null || routeBackdrop != null) &&
            snapshot.liquidLensReady && !snapshot.standard && !scrollNeeded
        val reader = when {
            optical && routeBackdrop != null -> remember(routeBackdrop) { routeBackdrop.rawSubregionReader() }
            optical && rawHost != null -> remember(rawHost, view) { rawNativeBackdrop(rawHost, view) }
            else -> null
        }
        if (onRawReader != null) SideEffect { onRawReader(reader) }
        if (routeOwnedMaterial) {
            // Readiness can change while the finger is down; do not cancel
            // press-only state just because the real strip became drawable.
            DisposableEffect(motion) { onDispose { motion.cancel() } }
            DisposableEffect(reader,onRawReader) { onDispose { onRawReader?.invoke(null) } }
        } else DisposableEffect(optical, motion, reader) {
            onDispose { motion.cancel(); onRawReader?.invoke(null) }
        }
        val longAction: (Int) -> Unit = { id -> motion.longPressed = true; motion.cancel(); onLongClick(id) }
        val surface = if (miuix) MiuixTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainer
        val ink = if (miuix) MiuixTheme.colorScheme.onSurfaceContainer else MaterialTheme.colorScheme.onSurface
        val accent = if (miuix) MiuixTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
        val active = remember(accent, surface) { mainChromeReadableAccent(accent, surface) }
        val inactive = if (miuix) ink.copy(alpha = .70f) else MaterialTheme.colorScheme.onSurfaceVariant
        if (scrollNeeded) {
            // Foldables / very narrow multi-window: don't shrink tap areas or hide destinations.
            val scroll = rememberScrollState()
            val density = LocalDensity.current
            val selectedIndex = snapshot.tabs.indexOfFirst { it.menuId == snapshot.selectedMenuId }
            LaunchedEffect(selectedIndex, maxWidth) {
                if (selectedIndex >= 0) {
                    val target = with(density) { (slotWidth * selectedIndex - (maxWidth - slotWidth) / 2).roundToPx() }
                    scroll.scrollTo(target.coerceIn(0, scroll.maxValue))
                }
            }
            Row(Modifier.fillMaxWidth().fillMaxHeight().horizontalScroll(scroll).selectableGroup()) {
                snapshot.tabs.forEach { tab -> key(tab.menuId) {
                    MainChromeSlot(tab, snapshot.selectedMenuId, snapshot.standard, snapshot.animate,
                        snapshot.pagerProgress, miuix, Modifier.width(slotWidth), onClick, longAction,
                        localFloatingIndicator = !snapshot.standard)
                } }
            }
        } else if (!snapshot.standard) {
            Box(Modifier.fillMaxWidth().fillMaxHeight()
                .onGloballyPositioned {
                    motion.origin = it.localToWindow(Offset.Zero)
                }
                .mainChromeDrag(if (routeOwnedMaterial) snapshot.animate else optical,
                    motion, snapshot, onDragCommit, allowDragCommit = optical)) {
                val glyphRecording = if(routeOwnedMaterial && snapshot.animate &&
                    routeBackdrop!=null && Build.VERSION.SDK_INT>=33) rememberHomeDockForegroundRecording() else null
                if(onDockForegroundRecording!=null) DisposableEffect(glyphRecording,onDockForegroundRecording) {
                    // Observer receives the genuine row and is notified only
                    // on lifecycle change, not each rendered frame.
                    onDockForegroundRecording(glyphRecording)
                    onDispose { onDockForegroundRecording(null) }
                }
                val interactions=if(glyphRecording!=null) remember(snapshot.tabs.map { it.menuId }) {
                    snapshot.tabs.associate { it.menuId to MutableInteractionSource() }
                } else emptyMap()
                val interactionStates=snapshot.tabs.map { tab -> key(tab.menuId) {
                    val source=interactions[tab.menuId]
                    Triple(tab.menuId,source?.collectIsFocusedAsState()?.value==true,
                        source?.collectIsHoveredAsState()?.value==true)
                } }
                val focused=interactionStates.firstOrNull { it.second }?.first
                val hovered=interactionStates.firstOrNull { it.third }?.first
                val foreground: @Composable () -> Unit = {
                    // Actual committed glyphs are immutable through motion.
                    // Only the real optical overlay filters spatial pixels;
                    // failure cannot suppress accent, filled icon or bold.
                    val glyphKey=listOf(snapshot.tabs,snapshot.selectedMenuId,
                        miuix,surface,active,ink,inactive,density.density,density.fontScale,
                        LocalTextStyle.current,MaterialTheme.typography)
                    val slots: @Composable RowScope.() -> Unit = {
                        snapshot.tabs.forEach { tab -> key(tab.menuId) {
                            MainChromeSlot(tab, snapshot.selectedMenuId, standard=false,
                                animate=false,pagerProgress=null,miuix=miuix,modifier=Modifier.weight(1f)
                                .onGloballyPositioned { motion.slot(tab.menuId,tab.enabled,it) },
                                onClick=onClick,onLongClick=longAction,
                                routeFloatingStyle=routeOwnedMaterial,
                                recordableGlyph=glyphRecording!=null,
                                recordableInteractionSource=interactions[tab.menuId])
                        } }
                    }
                    val row: @Composable () -> Unit = {
                        if (!miuix) ShortNavigationBar(modifier=Modifier.fillMaxWidth().fillMaxHeight(),
                            containerColor=Color.Transparent,windowInsets=WindowInsets(0,0,0,0),
                            arrangement=ShortNavigationBarArrangement.EqualWeight) {
                            Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup(),content=slots)
                        } else AppChromeNavigationSurface(false,content=slots)
                    }
                    if(glyphRecording!=null) {
                        // This is the one actual semantic row. It is drawn
                        // through the bounded glyph layer, never duplicated.
                        Box(Modifier.fillMaxWidth().fillMaxHeight().then(glyphRecording.modifier(glyphKey))) { row() }
                    } else row()
                }
                if(routeOwnedMaterial) this@BoxWithConstraints.MainChromeGlassLens(
                    motion,snapshot,reader,surface,active,ink,inactive,chromatic,
                    routeOwned=true,routeTintAlpha=routeLensTint,foregroundRecording=glyphRecording,
                    routePressure=routePressure,
                    foreground=foreground,
                    interactionFeedback={actualOptical ->
                        if(glyphRecording!=null) {
                            // Independent feedback above the actual cached row
                            // and optics; never another semantic or hit target.
                            val enabled=remember(snapshot.tabs.map { it.menuId to it.enabled }) {
                                snapshot.tabs.filter { it.enabled }.map { it.menuId }.toSet()
                            }
                            Canvas(Modifier.matchParentSize()) {
                                val press=motion.pressedMenuId.takeIf { motion.pressure>0f }
                                val targets=HomeDockMotionPolicy.feedbackTargets(focused,hovered,press,actualOptical,enabled)
                                targets.forEach { (id,kind) ->
                                    val slot=motion.slots[id]?.takeIf { it.valid() && it.enabled } ?: return@forEach
                                    val inset=3.dp.toPx()
                                    val x=(slot.left-motion.origin.x+inset).coerceAtLeast(0f)
                                    val y=(slot.top-motion.origin.y+inset).coerceAtLeast(0f)
                                    val right=(slot.right-motion.origin.x-inset).coerceAtMost(size.width)
                                    val bottom=(slot.bottom-motion.origin.y-inset).coerceAtMost(size.height)
                                    if(right>x && bottom>y) {
                                        val alpha=when(kind) {
                                            HomeDockMotionPolicy.Feedback.Focus -> 1f
                                            HomeDockMotionPolicy.Feedback.Hover -> .58f
                                            HomeDockMotionPolicy.Feedback.Press -> .48f
                                        }
                                        val stroke=if(kind==HomeDockMotionPolicy.Feedback.Focus) 2.dp.toPx() else 1.dp.toPx()
                                        drawRoundRect(active.copy(alpha=alpha),topLeft=Offset(x,y),
                                            size=Size(right-x,bottom-y),cornerRadius=CornerRadius(16.dp.toPx()),
                                            style=Stroke(stroke))
                                    }
                                }
                            }
                        }
                    })
                else {
                    this@BoxWithConstraints.MainChromeGlassLens(
                        motion,snapshot,reader,surface,active,ink,inactive,chromatic)
                    foreground()
                }
            }
        } else {
            AppChromeNavigationSurface(snapshot.standard) {
                snapshot.tabs.forEach { tab -> key(tab.menuId) {
                    if (snapshot.standard && !miuix && !tab.longPress) {
                        MaterialStandardChromeItem(tab, snapshot, onClick)
                    } else {
                        MainChromeSlot(tab, snapshot.selectedMenuId, snapshot.standard, snapshot.animate,
                            snapshot.pagerProgress, miuix, Modifier.weight(1f), onClick, onLongClick)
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

/** Preserve the supplied theme hue, gently tone it only if text contrast
 * needs a darker/lighter pair against the native opaque fallback surface. */
internal fun mainChromeReadableAccent(accent: Color, surface: Color): Color {
    val opaque = surface.copy(alpha = 1f)
    val bg = opaque.luminance()
    // Bound the actual selected label over the glass tint without requiring a
    // nearly opaque fallback for an accent that's just barely AA on paper.
    val tint = opaque.copy(alpha = .78f)
    val backgrounds = listOf(opaque, tint.compositeOver(Color.Black), tint.compositeOver(Color.White))
    fun contrast(color: Color): Float = backgrounds.minOf { background ->
        val visible = background.luminance()
        val fg = color.compositeOver(background).luminance()
        (maxOf(visible, fg) + .05f) / (minOf(visible, fg) + .05f)
    }
    if (contrast(accent) >= 4.5f) return accent
    val target = if (bg > .179f) Color.Black else Color.White
    for (i in 1..20) {
        val candidate = lerp(accent.copy(alpha = 1f), target, i / 20f)
        if (contrast(candidate) >= 4.5f) return candidate
    }
    return target
}

/** 48dp compact target, independent stable keys, and motion only for visual selection, never pager state. */
@Composable
private fun MainChromeSlot(
    tab: MainChromeTab, selectedMenuId: Int, standard: Boolean, animate: Boolean,
    pagerProgress: MainChromePagerProgress?, miuix: Boolean, modifier: Modifier,
    onClick: (Int) -> Unit, onLongClick: (Int) -> Unit,
    localFloatingIndicator: Boolean = false,
    routeFloatingStyle: Boolean = false,
    recordableGlyph: Boolean = false,
    recordableInteractionSource: MutableInteractionSource? = null,
) {
    val selected = MainChromeNavigationPolicy.isSelected(tab.menuId, selectedMenuId)
    // The committed selection is the only filled/colored/bold state.
    val visualSelected = selected
    val indicator = if (MainChromeNavigationPolicy.slotOwnsSelectionIndicator(standard, localFloatingIndicator)) {
        val animatedIndicator by animateFloatAsState(
            if (selected) 1f else 0f,
            animationSpec = if (animate && pagerProgress == null) chromeEffectsSpec<Float>() else snap(),
            label = "mainChromeSelection",
        )
        pagerProgress?.indicator(tab.menuId) ?: animatedIndicator
    } else 0f // The common floating lens is the sole visible indicator.
    val ink = if (miuix) MiuixTheme.colorScheme.onSurfaceContainer else MaterialTheme.colorScheme.onSurface
    val inactive = if (miuix) ink.copy(alpha = .70f) else MaterialTheme.colorScheme.onSurfaceVariant
    val surface = if (miuix) MiuixTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainer
    val accent = if (miuix) MiuixTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
    val active = remember(accent, surface) { mainChromeReadableAccent(accent, surface) }
    // The confirmed M3 Expressive design uses the active accent family, not an
    // unrelated default secondary-purple container mixed with legacy blue icons.
    val pill = if (miuix) MiuixTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
    val activeIcon = if (!standard) active else if (miuix) ink else MaterialTheme.colorScheme.onPrimaryContainer
    val iconColor = if (visualSelected) activeIcon else inactive
    val stockTint = if (tab.tint != null) iconColor.copy(alpha = iconColor.alpha * if (tab.enabled) 1f else .38f).toArgb() else null
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier.fillMaxHeight().clip(shape)
            .then(if (localFloatingIndicator) Modifier.background(lerp(surface, active, .22f).copy(alpha = indicator * .82f), shape) else Modifier)
            .then(if(recordableGlyph) {
                // One whole-dock pressure/mask response. A per-slot ripple
                // would invalidate the cached glyph layer on every frame.
                Modifier.combinedClickable(interactionSource=recordableInteractionSource ?: remember { MutableInteractionSource() },
                    indication=null,role=Role.Tab,enabled=tab.enabled,
                    onClick={onClick(tab.menuId)},
                    onLongClick=if(tab.longPress) ({onLongClick(tab.menuId)}) else null)
            } else Modifier.combinedClickable(role=Role.Tab,enabled=tab.enabled,
                onClick={onClick(tab.menuId)},
                onLongClick=if(tab.longPress) ({onLongClick(tab.menuId)}) else null))
            .semantics {
                this.selected = selected
                contentDescription = if (tab.badge > 0) "${tab.title} · ${tab.badge}" else tab.title
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.height(32.dp)) {
            if (standard) {
                Box(Modifier.width(if (standard && !miuix) 64.dp else 54.dp)
                    .height(if (standard) 30.dp else 28.dp).clip(RoundedCornerShape(50))
                    .background(pill.copy(alpha = indicator * .88f)))
            }
            MainChromeIcon(tab, if (!standard && visualSelected) 26 else 24,
                visualSelected,stockTint,forceVisualSelectionState=routeFloatingStyle,
                recordableGlyph=recordableGlyph)
        }
        // Same label baseline; selected route uses a distinct weight.
        // The full localized title remains the accessibility description.
        Text(
            if (standard) tab.title else tab.shortTitle,
            color = if (visualSelected) active else ink,
            fontWeight = if (!standard && visualSelected) {
                if (routeFloatingStyle) FontWeight.Bold else FontWeight.SemiBold
            } else FontWeight.Normal,
            fontSize = if (standard) 12.sp else 11.sp,
            lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

@Composable
private fun MainChromeIcon(tab: MainChromeTab, iconDp: Int, selected: Boolean, themeTint: Int? = tab.tint,
                           forceVisualSelectionState: Boolean = false, recordableGlyph: Boolean = false) {
    BadgedBox(badge = {
        if (tab.badge > 0) Badge { Text(tab.badge.toString(), maxLines = 1) }
    }) {
        if(recordableGlyph) MainChromeDrawableGlyph(tab,iconDp,selected,themeTint)
        else AndroidView(
            factory = { context -> MainChromeIconView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isFocusable = false
                isClickable = false
            } },
            update = { view ->
                view.isSelected = selected
                view.isEnabled = tab.enabled
                val drawable = tab.icon?.constantState?.newDrawable(view.resources)?.mutate() ?: tab.icon
                drawable?.state = if (forceVisualSelectionState) {
                    if (selected) intArrayOf(android.R.attr.state_checked,android.R.attr.state_selected) else intArrayOf()
                } else tab.icon?.state ?: intArrayOf()
                view.setImageDrawable(drawable)
                if (themeTint != null) view.setColorFilter(themeTint) else view.clearColorFilter()
            },
            onRelease = { it.setImageDrawable(null) },
            modifier = Modifier.size(iconDp.dp),
        )
    }
}

/** Actual original route drawable, rendered into the bounded glyph layer
 * as native Canvas drawing. No ImageView interop surface or invented icon. */
@Composable
private fun MainChromeDrawableGlyph(tab: MainChromeTab, iconDp:Int, selected:Boolean, themeTint:Int?) {
    val context=LocalContext.current
    // Snapshot/clone only when actual icon or style changes, never per lens frame.
    val drawable=remember(tab.icon,selected,themeTint,tab.enabled,context) {
        tab.icon.snapshotMainChromeIcon(context,selected)?.apply {
            state=buildList<Int> {
                if(tab.enabled) add(android.R.attr.state_enabled)
                if(selected) {
                    add(android.R.attr.state_checked);add(android.R.attr.state_selected)
                }
            }.toIntArray()
            if(themeTint!=null) colorFilter=PorterDuffColorFilter(themeTint,PorterDuff.Mode.SRC_IN)
            else clearColorFilter()
        }
    }
    Canvas(Modifier.size(iconDp.dp)) {
        val glyph=drawable ?: return@Canvas
        val intrinsicW=glyph.intrinsicWidth.takeIf { it>0 } ?: size.width.roundToInt().coerceAtLeast(1)
        val intrinsicH=glyph.intrinsicHeight.takeIf { it>0 } ?: size.height.roundToInt().coerceAtLeast(1)
        val factor=minOf(size.width/intrinsicW,size.height/intrinsicH)
        val w=(intrinsicW*factor).roundToInt().coerceAtLeast(1)
        val h=(intrinsicH*factor).roundToInt().coerceAtLeast(1)
        val left=((size.width-w)/2f).roundToInt()
        val top=((size.height-h)/2f).roundToInt()
        val oldBounds=Rect(glyph.bounds)
        try {
            glyph.setBounds(left,top,left+w,top+h)
            drawIntoCanvas { glyph.draw(it.nativeCanvas) }
        } finally { glyph.bounds=oldBounds }
    }
}

/** Stock menus use state_checked (not state_selected) for the filled glyph. Keep both
 * states for theme-supplied selectors, without replacing their drawables. */
internal class MainChromeIconView(context: Context) : ImageView(context) {
    override fun onCreateDrawableState(extraSpace: Int): IntArray {
        val state = super.onCreateDrawableState(extraSpace + 1)
        if (isSelected) mergeDrawableStates(state, intArrayOf(android.R.attr.state_checked))
        return state
    }
}
