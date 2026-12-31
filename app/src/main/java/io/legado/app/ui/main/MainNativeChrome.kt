package io.legado.app.ui.main

import android.os.Build
import android.graphics.drawable.Drawable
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import io.legado.app.ui.widget.compose.menuicon.menuIconMemoryKey
import io.legado.app.ui.widget.compose.menuicon.menuIconTargetPixels
import coil3.size.Scale
import coil3.size.Precision
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.rawNativeBackdrop
import io.legado.app.ui.widget.compose.RawBackdropReader
import io.legado.app.ui.widget.compose.LegadoBackdrop
import androidx.compose.ui.res.dimensionResource
import io.legado.app.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultState
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultPhase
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
    val glyph: HomeMenuIconSpec? = null,
)

internal data class MainChromeSnapshot(
    val tabs: List<MainChromeTab> = emptyList(),
    val selectedMenuId: Int = 0,
    val standard: Boolean = false,
    val animate: Boolean = true,
    val pagerProgress: MainChromePagerProgress? = null,
    val liquidLensReady: Boolean = false,
    val lensDepthDp: Float = 10f,
    val eInk: Boolean = false,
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
    CompositionLocalProvider(LocalHomeMenuIconActive provides rememberHomeMenuHostVisible(LocalView.current)) {
    LegadoComposeTheme {
        if (snapshot.tabs.isEmpty()) return@LegadoComposeTheme
        if (snapshot.eInk) {
            // The native EInk shell owns only the opaque background and insets.
            // Never instantiate motion, material, capture or individual ripples.
            EInkHomeArtwork(snapshot,onClick,onLongClick)
            return@LegadoComposeTheme
        }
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
                    routeBackdrop!=null && Build.VERSION.SDK_INT>=33) rememberHomeDockForegroundRecording(
                        trackPhysicalEvidence = onDockForegroundRecording != null) else null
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
                var iconResults by remember(glyphRecording) { mutableStateOf<Map<Int,MenuIconResultState>>(emptyMap()) }
                val foreground: @Composable () -> Unit = {
                    // Actual committed glyphs are immutable through motion.
                    // Only the real optical overlay filters spatial pixels;
                    // failure cannot suppress accent, filled icon or bold.
                    val hostActive=LocalHomeMenuIconActive.current
                    val admission=homeDockGlyphAdmission(hostActive,snapshot.tabs.filter { tab ->
                        val selected=tab.menuId==snapshot.selectedMenuId
                        (tab.glyph ?: homeMenuIconSpec(homeMenuIconKey(tab.menuId),emptyMap())).candidates(selected).isNotEmpty()
                    }.map { it.menuId }.toSet())
                    // Visibility can change stock-only recording to a warm
                    // custom result without an async cold-success invalidation.
                    val glyphKey=listOf(snapshot.tabs,snapshot.selectedMenuId,
                        miuix,surface,active,ink,inactive,density.density,density.fontScale,
                        LocalTextStyle.current,MaterialTheme.typography,admission,iconResults.filterValues { !it.warm })
                    val slots: @Composable RowScope.() -> Unit = {
                        snapshot.tabs.forEach { tab -> key(tab.menuId) {
                            MainChromeSlot(tab, snapshot.selectedMenuId, standard=false,
                                animate=false,pagerProgress=null,miuix=miuix,modifier=Modifier.weight(1f)
                                .onGloballyPositioned { motion.slot(tab.menuId,tab.enabled,it) },
                                onClick=onClick,onLongClick=longAction,
                                routeFloatingStyle=routeOwnedMaterial,
                                recordableGlyph=glyphRecording!=null,
                                recordableInteractionSource=interactions[tab.menuId],
                                onIconPosition=if(glyphRecording==null) null else ({ coordinates: LayoutCoordinates -> glyphRecording.iconPosition(tab.menuId,coordinates) }),
                                onBadgePosition=if(glyphRecording==null) null else ({ coordinates: LayoutCoordinates -> glyphRecording.badgePosition(tab.menuId,coordinates) }),
                                onStockFallbackDrawn=if(glyphRecording==null) null else ({ glyphRecording.stockFallbackDrawn(tab.menuId) }),
                                onIconResultChanged=if(glyphRecording==null) null else { event ->
                                    iconResults = updateHomeDockIconResult(iconResults,tab.menuId,event)
                                })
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
                        val actualCustom = (if(hostActive) snapshot.tabs else emptyList()).mapNotNull { tab ->
                            val selected = tab.menuId == snapshot.selectedMenuId
                            val spec = tab.glyph ?: homeMenuIconSpec(homeMenuIconKey(tab.menuId),emptyMap())
                            val px = menuIconTargetPixels(if(selected)26.dp else 24.dp,if(selected)26.dp else 24.dp,density.density)
                            val result = iconResults[tab.menuId] ?: return@mapNotNull null
                            if(result.phase !in setOf(MenuIconResultPhase.StaticSuccess,MenuIconResultPhase.AnimatedSuccess) ||
                                spec.candidates(selected).none { menuIconMemoryKey(it,px.width,px.height,Scale.FIT,Precision.INEXACT)==result.requestKey }) null
                            else tab.menuId to result.phase
                        }.toMap()
                        Box(Modifier.fillMaxWidth().fillMaxHeight().then(glyphRecording.modifier(glyphKey,
                            live=actualCustom.values.any { it==MenuIconResultPhase.AnimatedSuccess },
                            originalIconIds=admission.second,
                            badgeIds=snapshot.tabs.filter { it.badge > 0 }.map { it.menuId }.toSet()))) { row() }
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
}

/** Dedicated artwork-only route. Actual pager still owns selected/reselected
 * logical IDs, the existing native shell owns size/insets, and no glass/motion
 * machinery is even composed in this path. */
@Composable
private fun EInkHomeArtwork(snapshot:MainChromeSnapshot,onClick:(Int)->Unit,onLongClick:(Int)->Unit) {
    val size=dimensionResource(if(snapshot.standard)R.dimen.main_bottom_standard_icon_size else R.dimen.main_bottom_nav_icon_size)
    Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
        snapshot.tabs.forEach { tab -> key(tab.menuId) {
            val selected=tab.menuId==snapshot.selectedMenuId
            Box(Modifier.weight(1f).fillMaxHeight()
                .combinedClickable(interactionSource=remember { MutableInteractionSource() },indication=null,
                    role=Role.Tab,enabled=tab.enabled,onClick={onClick(tab.menuId)},
                    onLongClick=if(tab.longPress) ({onLongClick(tab.menuId)}) else null)
                .semantics {
                    this.selected=selected
                    contentDescription=if(tab.badge>0) "${tab.title} · ${tab.badge}" else tab.title
                },contentAlignment=Alignment.Center) {
                BadgedBox(badge={if(tab.badge>0) Badge { Text(tab.badge.toString(),maxLines=1) }}) {
                    val spec=tab.glyph ?: homeMenuIconSpec(homeMenuIconKey(tab.menuId),emptyMap())
                    HomeMenuIconView(spec,size,selected,tab.enabled,
                        tint=tab.tint?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface)
                }
            }
        } }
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
    onIconResultChanged: ((MenuIconResultState)->Unit)? = null,
    onIconPosition: ((LayoutCoordinates)->Unit)? = null,
    onBadgePosition: ((LayoutCoordinates)->Unit)? = null,
    onStockFallbackDrawn:(()->Unit)? = null,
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
    val stockTint = if (tab.tint != null) iconColor.toArgb() else null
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
                recordableGlyph=recordableGlyph,onResultChanged=onIconResultChanged,
                onIconPosition=onIconPosition,onBadgePosition=onBadgePosition,onStockFallbackDrawn=onStockFallbackDrawn)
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
                           forceVisualSelectionState: Boolean = false, recordableGlyph: Boolean = false,
                           onResultChanged: ((MenuIconResultState)->Unit)? = null,
                           onIconPosition: ((LayoutCoordinates)->Unit)? = null,
                           onBadgePosition: ((LayoutCoordinates)->Unit)? = null,
                           onStockFallbackDrawn:(()->Unit)? = null) {
    BadgedBox(badge = {
        if (tab.badge > 0) Badge(modifier=if(onBadgePosition==null) Modifier else Modifier.onGloballyPositioned(onBadgePosition)) { Text(tab.badge.toString(), maxLines = 1) }
    }) {
        val spec=tab.glyph ?: homeMenuIconSpec(homeMenuIconKey(tab.menuId),emptyMap())
        HomeMenuIconView(spec,iconDp.dp,selected,tab.enabled,
            themeTint?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,onResultChanged,
            modifier=if(onIconPosition==null) Modifier else Modifier.onGloballyPositioned(onIconPosition),
            onStockFallbackDrawn=onStockFallbackDrawn)
    }
}
