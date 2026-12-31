package io.legado.app.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.LegadoBackdropLayer
import io.legado.app.ui.widget.compose.LegadoBackdropRegion
import io.legado.app.ui.widget.compose.legadoBackdropInteraction
import io.legado.app.ui.widget.compose.legadoBackdropSources
import io.legado.app.ui.widget.compose.reducedChromeMotion
import io.legado.app.ui.widget.compose.rememberLegadoBackdrop
import io.legado.app.ui.widget.compose.useMiuixChrome
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Debug observer identifies logical slots, never positional capture counters.
internal enum class HomeMaterialSlot { TOP, DOCK, SEARCH }

/**
 * One route, one real body producer, material consumers are its later siblings.
 * The owner supplies the real business screen (not a duplicate Compose tree or
 * Android screenshot), top controls, and existing navigation/search callbacks.
 * No handles or pixels survive this route's disposal. Never pass a body which
 * contains its own visible top/bottom chrome. All three consumers are in this
 * same Compose layout owner, even when a foreground slot hosts native controls.
 *
 * Caller installs the canonical LegadoComposeTheme at the route root.
 * Integration prerequisite: render/mount actual native page content (including
 * wallpaper) through this body slot and verify its hardware recording, then
 * transfer the existing root ownership atomically. Do not overlay this shell on
 * the live legacy MainActivity renderer.
 */
@Composable
internal fun MainHomeRouteChrome(
    sourceVersion: Any?,
    bodyMoving: Boolean,
    navSnapshot: MainChromeSnapshot,
    topProfile: UiGlassSurfaceSettings,
    navProfile: UiGlassSurfaceSettings,
    topVisible: Boolean,
    dockVisible: Boolean,
    searchVisible: Boolean,
    onTabClick: (Int) -> Unit,
    onTabLongClick: (Int) -> Unit,
    onTabDragCommit: (Int) -> Unit,
    topForegrounds: List<Color>,
    topControlForegrounds: List<Color>,
    topContainer: Color,
    bottomInset: Dp,
    body: @Composable BoxScope.() -> Unit,
    topControls: @Composable BoxScope.() -> Unit,
    searchControl: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    topShape: Shape = RoundedCornerShape(0.dp),
    floatingDockHeight: Dp = 63.dp,
    floatingSearchSize: Dp = 56.dp,
    // Debug-only owner can observe actual handles, never supply a recorded image.
    onMaterialHandles: ((Map<HomeMaterialSlot, LegadoBackdrop>) -> Unit)? = null,
    onDockForegroundRecording: ((HomeDockOpticsProbe?) -> Unit)? = null,
) {
    val reduced = reducedChromeMotion() || !navSnapshot.animate
    val miuix = useMiuixChrome()
    val surface = if (miuix) MiuixTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainer
    val ink = if (miuix) MiuixTheme.colorScheme.onSurfaceContainer else MaterialTheme.colorScheme.onSurface
    val accent = if (miuix) MiuixTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
    val active = remember(accent, surface) { mainChromeReadableAccent(accent, surface) }
    val inactive = if (miuix) ink.copy(alpha = .70f) else MaterialTheme.colorScheme.onSurfaceVariant
    val topTransition = remember { MutableTransitionState(topVisible) }
    topTransition.targetState = topVisible
    val dockTarget = dockVisible && navSnapshot.tabs.isNotEmpty()
    val dockTransition = remember { MutableTransitionState(dockTarget) }
    dockTransition.targetState = dockTarget
    val topGlass = (topTransition.currentState || topTransition.targetState) && topProfile.routeGlassEnabled()
    val navGlass = (dockTransition.currentState || dockTransition.targetState) &&
        !navSnapshot.standard && navProfile.routeGlassEnabled()
    // Keep handles for genuine exit motion, but a permanent hidden destination
    // must not retain a layer. Shared admission divides the whole route budget.
    val useSearch = !navSnapshot.standard && searchVisible
    val topHandle = if (topGlass) rememberHomeMaterial(topProfile,
        LegadoBackdropRegion.CENTER, homeMaterialDivisor(topGlass, navGlass, navGlass && useSearch)) else null
    val navHandle = if (navGlass) rememberHomeMaterial(navProfile,
        LegadoBackdropRegion.BOTTOM, homeMaterialDivisor(topGlass, navGlass, navGlass && useSearch)) else null
    val searchHandle = if (navGlass && useSearch) rememberHomeMaterial(navProfile,
        LegadoBackdropRegion.BOTTOM, homeMaterialDivisor(topGlass, navGlass, navGlass && useSearch)) else null
    val handles = listOfNotNull(topHandle, navHandle, searchHandle)
    SideEffect {
        onMaterialHandles?.invoke(buildMap {
            topHandle?.let { put(HomeMaterialSlot.TOP, it) }
            navHandle?.let { put(HomeMaterialSlot.DOCK, it) }
            searchHandle?.let { put(HomeMaterialSlot.SEARCH, it) }
        })
    }
    DisposableEffect(onMaterialHandles) { onDispose { onMaterialHandles?.invoke(emptyMap()) } }
    val enterTop = if (reduced) EnterTransition.None else slideInVertically(tween(220)) { -it }
    val exitTop = if (reduced) ExitTransition.None else slideOutVertically(tween(180)) { -it }
    val enterBottom = if (reduced) EnterTransition.None else slideInVertically(tween(220)) { it }
    val exitBottom = if (reduced) ExitTransition.None else slideOutVertically(tween(180)) { it }
    Box(modifier.fillMaxSize().clipToBounds()) {
        // This is the *only* content producer. Changes to optical settings, tab
        // press or material availability are not a fake body revision.
        Box(Modifier.fillMaxSize().legadoBackdropSources(handles,
            sourceVersion = sourceVersion, animated = bodyMoving), content = body)
        AnimatedVisibility(visibleState = topTransition, modifier = Modifier.align(Alignment.TopCenter),
            enter = enterTop, exit = exitTop) {
            Box(Modifier.fillMaxWidth().legadoBackdropInteraction(topHandle)) {
                LegadoBackdropLayer(Modifier.matchParentSize(), topHandle, topShape,
                    topContainer, foregrounds = topForegrounds, controlForegrounds = topControlForegrounds,
                    lensEnabled = false, tintAlpha = topProfile.opacityPercent / 100f)
                topControls()
            }
        }
        AnimatedVisibility(visibleState = dockTransition,
            modifier = Modifier.align(Alignment.BottomCenter), enter = enterBottom, exit = exitBottom) {
            val height = if (navSnapshot.standard) 80.dp else floatingDockHeight + 4.dp
            Row(Modifier.fillMaxWidth()
                .padding(start = if (navSnapshot.standard) 0.dp else if (miuix) 18.dp else 12.dp,
                    end = if (navSnapshot.standard) 0.dp else 14.dp,
                    bottom = bottomInset + if (navSnapshot.standard) 0.dp else 10.dp)
                .height(height),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeRouteDock(Modifier.weight(1f).height(height), navHandle, navProfile,
                    navSnapshot, surface, ink, active, inactive, reduced, onTabClick,
                    onTabLongClick, onTabDragCommit,onDockForegroundRecording)
                if (useSearch) {
                    Box(Modifier.size(floatingSearchSize).legadoBackdropInteraction(searchHandle),
                        contentAlignment = Alignment.Center) {
                        LegadoBackdropLayer(Modifier.matchParentSize(), searchHandle, RoundedCornerShape(50),
                            surface, foregrounds = emptyList(), controlForegrounds = listOf(ink, active),
                            tintAlpha = navProfile.opacityPercent / 100f)
                        searchControl()
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberHomeMaterial(profile: UiGlassSurfaceSettings, region: LegadoBackdropRegion,
    divisor: Int): LegadoBackdrop? = rememberLegadoBackdrop(
    allowBoundedStripCapture = true, captureRegion = region, strengthOverride = profile.strength,
    budgetDivisor = divisor, stableSharedBudget = true)

internal fun UiGlassSurfaceSettings.routeGlassEnabled(): Boolean =
    strength != UiGlassBlurStrength.OFF && opacityPercent < 100

internal fun homeMaterialDivisor(top: Boolean, dock: Boolean, search: Boolean): Int =
    listOf(top, dock, search).count { it }.coerceAtLeast(1)

/** Whole bar reserves actual width and height, never scales the foreground
 * or records another source. The visible slots and hit areas remain anchored. */
internal fun homeDockScale(pressure: Float, restingWidth: Float, maxWidth: Float): Float =
    HomeDockMotionPolicy.expansion(pressure,restingWidth,maxWidth,HomeDockMotionPolicy.WIDTH_GAIN)

private class HomeDockCaptureAnchor { var coordinates:LayoutCoordinates?=null }

@Composable
private fun HomeRouteDock(
    modifier: Modifier, backdrop: LegadoBackdrop?, profile: UiGlassSurfaceSettings,
    snapshot: MainChromeSnapshot, surface: Color, ink: Color, active: Color, inactive: Color,
    reduced: Boolean, onClick: (Int) -> Unit, onLongClick: (Int) -> Unit, onDragCommit: (Int) -> Unit,
    onDockForegroundRecording: ((HomeDockOpticsProbe?) -> Unit)?
) {
    val animateDock = !reduced && !snapshot.standard
    // The real slot-gesture owner drives both material geometry and the selected
    // lens. No second press recognizer or transformed foreground coordinates.
    val motion = remember(snapshot.tabs.map { it.menuId to it.enabled }) { MainChromeOpticalMotion() }
    val pressure = animateFloatAsState(if (animateDock) motion.pressure else 0f,
        animationSpec = if (animateDock) spring(.70f, 500f) else snap(), label = "home dock pressure")
    // Real maximum slot is the single capture geometry owner for the entire
    // press. The moving outer material still uses its actual layout and shape;
    // its true subregions (including the pressed lens) are sampled from this
    // stable bounded recording, not recorded again each spring frame.
    val anchor=remember(backdrop) { HomeDockCaptureAnchor() }
    val anchorModifier=if(backdrop!=null) Modifier.onGloballyPositioned {
        anchor.coordinates=it
        backdrop.consumerCoordinates=it
        backdrop.updateCapturePlan()
    } else Modifier
    DisposableEffect(backdrop,anchor) {
        onDispose {
            if(backdrop!=null && backdrop.consumerCoordinates===anchor.coordinates) {
                backdrop.consumerCoordinates=null
                backdrop.updateCapturePlan()
            }
            anchor.coordinates=null
        }
    }
    BoxWithConstraints(modifier.then(anchorModifier), contentAlignment = Alignment.Center) {
        val restingWidth = if (snapshot.standard) maxWidth else
            HomeDockMotionPolicy.resting(maxWidth.value,HomeDockMotionPolicy.WIDTH_GAIN).dp.coerceAtLeast(1.dp)
        val restingHeight = if (snapshot.standard) maxHeight else
            HomeDockMotionPolicy.resting(maxHeight.value,HomeDockMotionPolicy.HEIGHT_GAIN).dp.coerceAtLeast(48.dp)
        val maximumWidth=maxWidth
        val maximumHeight=maxHeight
        val shape = if (snapshot.standard) RoundedCornerShape(0.dp) else RoundedCornerShape(50)
        // Read the same pressure State as the moving lens during layout, not
        // in route composition. Only this material child changes measured
        // extent; row and capture anchor remain fixed and untranslated.
        val expandingMaterial=Modifier.layout { measurable,constraints ->
            val x=homeDockScale(pressure.value,restingWidth.value,maximumWidth.value)
            val y=HomeDockMotionPolicy.expansion(pressure.value,restingHeight.value,
                maximumHeight.value,HomeDockMotionPolicy.HEIGHT_GAIN)
            val anchorWidth=constraints.constrainWidth(maximumWidth.roundToPx())
            val anchorHeight=constraints.constrainHeight(maximumHeight.roundToPx())
            val w=(restingWidth*x).roundToPx().coerceIn(0,anchorWidth)
            val h=(restingHeight*y).roundToPx().coerceIn(0,anchorHeight)
            val placeable=measurable.measure(Constraints.fixed(w,h))
            layout(anchorWidth,anchorHeight) {
                placeable.place((anchorWidth-w)/2,(anchorHeight-h)/2)
            }
        }
        LegadoBackdropLayer(expandingMaterial, backdrop, shape, surface, foregrounds = listOf(ink, active),
            controlForegrounds = listOf(inactive, active), tintAlpha = profile.opacityPercent / 100f,
            consumerGeometryManagedExternally = backdrop!=null)
        Box(Modifier.width(restingWidth).height(restingHeight).align(Alignment.Center)
            .legadoBackdropInteraction(backdrop)) {
            MainNativeChrome(snapshot.copy(animate = !reduced && snapshot.animate,
                liquidLensReady = backdrop?.hasRecordedSource() == true),
                onClick = onClick, onLongClick = onLongClick, onDragCommit = onDragCommit,
                routeOwnedMaterial = true, routeBackdrop = backdrop, routeMotion = motion,
                routePressure = pressure,
                onDockForegroundRecording=onDockForegroundRecording,
                routeLensTint = profile.opacityPercent / 100f)
        }
    }
}
