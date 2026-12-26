package io.legado.app.ui.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.RawBackdropReader
import io.legado.app.ui.widget.compose.rawInteractiveLens
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.PI

/** Existing slot owner stays responsible for taps/long presses. This parent
 * claims only real horizontal drags after slop. It never selects on a MOVE. */
internal class MainChromeOpticalMotion {
    val slots = mutableStateMapOf<Int, MainChromeGesturePolicy.Slot>()
    var origin by mutableStateOf(Offset.Zero)
    var pointerX by mutableFloatStateOf(0f)
    var pressure by mutableFloatStateOf(0f)
    var speed by mutableFloatStateOf(0f)
    var angle by mutableFloatStateOf(45f)
    var dragging by mutableStateOf(false)
    var longPressed = false
    fun cancel() {
        pressure = 0f
        speed = 0f
        dragging = false
    }
    fun slot(menuId: Int, enabled: Boolean, c: LayoutCoordinates) {
        val p = c.localToWindow(Offset.Zero)
        slots[menuId] = MainChromeGesturePolicy.Slot(menuId, p.x, p.y,
            p.x + c.size.width, p.y + c.size.height, enabled)
    }
}

@Composable
internal fun Modifier.mainChromeDrag(
    enabled: Boolean, motion: MainChromeOpticalMotion, snapshot: MainChromeSnapshot,
    onCommit: (Int) -> Unit
): Modifier {
    val latest by rememberUpdatedState(snapshot)
    val commit by rememberUpdatedState(onCommit)
    if (!enabled) return this
    // Theme/layout topology changes cancel the old pointer owner. Pager fraction
    // isn't a key: it never restarts pointer input per visual animation frame.
    val routes = snapshot.tabs.map { it.menuId to it.enabled }
    return pointerInput(routes, snapshot.selectedMenuId, enabled, motion) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val origin = motion.origin
                val slots = motion.slots.values.filter { s -> routes.any { it.first == s.menuId && it.second } }
                val start = MainChromeGesturePolicy.target(slots, down.position.x + origin.x,
                    down.position.y + origin.y) ?: return@awaitEachGesture
                val selectedAtDown = latest.selectedMenuId
                motion.longPressed = false
                motion.pointerX = start.center - origin.x
                motion.pressure = 1f
                var claimed = false
                var previous = down.position
                var previousTime = down.uptimeMillis
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.any { it.id != down.id && it.pressed } ||
                            motion.longPressed || latest.selectedMenuId != selectedAtDown ||
                            latest.pagerProgress != null || origin != motion.origin ||
                            slots.any { motion.slots[it.menuId] != it } ||
                            (!claimed && change.isConsumed)) break
                        val delta = change.position - down.position
                        if (!change.pressed) {
                            // Compose dispatches cancellation as a consumed synthetic up.
                            // Only a genuine, unconsumed release can commit a claimed drag.
                            if (claimed && change.changedToUp()) {
                                change.consume()
                                MainChromeGesturePolicy.commitTarget(slots,
                                    change.position.x + origin.x, change.position.y + origin.y,
                                    selectedAtDown, true, false)?.let(commit)
                            }
                            break
                        }
                        if (!claimed) when (MainChromeGesturePolicy.classify(delta.x, delta.y, viewConfiguration.touchSlop)) {
                            MainChromeGesturePolicy.Motion.Pending -> continue
                            MainChromeGesturePolicy.Motion.Rejected -> break
                            MainChromeGesturePolicy.Motion.Horizontal -> {
                                claimed = true
                                motion.dragging = true
                            }
                        }
                        change.consume()
                        motion.pointerX = change.position.x
                        val dt = (change.uptimeMillis - previousTime).coerceAtLeast(1)
                        motion.speed = (abs(change.position.x - previous.x) / dt / 2.5f).coerceIn(0f, 1f)
                        val step = change.position - previous
                        if (step != Offset.Zero) motion.angle = (atan2(step.y, step.x) * 180f / PI.toFloat())
                        previous = change.position
                        previousTime = change.uptimeMillis
                    }
                } finally {
                    motion.cancel()
                }
            }
        } finally { motion.cancel() }
    }
}

/** Draw one bounded selected lens behind the real row; no duplicate row/gesture. */
@Composable
internal fun BoxWithConstraintsScope.MainChromeGlassLens(
    motion: MainChromeOpticalMotion, snapshot: MainChromeSnapshot, reader: RawBackdropReader?,
    surface: Color, active: Color, ink: Color, inactive: Color, chromatic: Boolean,
) {
    val selected = motion.slots[snapshot.selectedMenuId] ?: return
    if (!selected.valid()) return
    val to = snapshot.pagerProgress?.let { motion.slots[it.toMenuId] }
    val from = snapshot.pagerProgress?.let { motion.slots[it.fromMenuId] }
    val center = when {
        motion.pressure > 0f -> motion.pointerX
        from != null && to != null -> from.center - motion.origin.x +
            (to.center - from.center) * snapshot.pagerProgress!!.fraction
        else -> selected.center - motion.origin.x
    }
    val p by animateFloatAsState(motion.pressure,
        animationSpec = if (snapshot.animate) spring(.78f,490f) else snap(), label = "Bottom lens pressure")
    val position by animateFloatAsState(center,
        animationSpec = if (motion.dragging || snapshot.pagerProgress != null || !snapshot.animate) snap()
            else spring(.79f,440f), label = "Bottom lens position")
    val density = LocalDensity.current
    val width = with(density) { selected.width.toDp() }
    val lensW = (width * (.93f + .03f * p + .02f * motion.speed * p)).coerceIn(38.dp, maxWidth)
    val lensH = (maxHeight * (.90f + .03f * p)).coerceAtMost(maxHeight)
    // Real physical position, not Layer scale/translation so raw sample maps exactly.
    val x = (with(density) { position.toDp() } - lensW / 2f).coerceIn(0.dp, maxWidth - lensW)
    val y = (maxHeight - lensH) / 2f
    val shape = RoundedCornerShape(50)
    val material = if (reader != null) Modifier.rawInteractiveLens(
        reader, shape, surface, foregrounds = listOf(active,ink),
        controlForegrounds = listOf(active,inactive), pressure = p,
        lightAngle = motion.angle, lensDp = snapshot.lensDepthDp,
        chromatic = chromatic) else Modifier
    // Distinguish selected glass even on low contrast ordinary book covers.
    // The underlying raw lens remains the optical owner, not a second capture.
    val selectedTone = lerp(surface, active, .23f)
    Box(Modifier.absoluteOffset(x = x, y = y).size(lensW, lensH).then(material)
        .background(selectedTone.copy(alpha = if (reader == null) .82f else .31f), shape)
        .border(1.dp, active.copy(alpha = .48f), shape))
}
