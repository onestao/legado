package io.legado.app.ui.book.read

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** No underlap when a real adjacent bottom dock or a normal portrait body is absent. */
internal fun playerDockUnderlapHeight(
    landscape: Boolean, veryShort: Boolean, eInk: Boolean, bodyEligible: Boolean
): Dp = if (landscape || veryShort || eInk || !bodyEligible) 0.dp else 24.dp

internal val playerDockUnderlapStops = listOf(
    0f to 0f, .18f to .06f, .42f to .34f, .68f to .76f, .88f to .96f, 1f to 1f
)

/** Extend the existing body into the separately measured strip. Report its normal
 * weighted allocation, so the actual controls below the strip retain their bounds.
 * No recording, bitmap, graphics layer, duplicate content, or extra body composition. */
internal fun Modifier.playerDockUnderlapBody(strip: Dp): Modifier =
    if (strip <= 0.dp) this else layout { measurable, constraints ->
        val extra = strip.roundToPx().coerceAtLeast(0)
        if (!constraints.hasBoundedHeight || constraints.maxHeight > Constraints.Infinity - extra) {
            val body = measurable.measure(constraints)
            layout(body.width, body.height) { body.placeRelative(0, 0) }
        } else {
            val body = measurable.measure(constraints.copy(
                minHeight = constraints.minHeight + extra,
                maxHeight = constraints.maxHeight + extra
            ))
            layout(body.width, (body.height - extra).coerceAtLeast(0)) { body.placeRelative(0, 0) }
        }
    }

/** Full item starts in the decorative, noninteractive portion (layout offsets
 * relative to the same LazyListInfo viewport). Partly visible items remain reachable. */
internal fun playerCueHiddenByDock(itemOffset: Int, viewportEnd: Int, stripPx: Int): Boolean =
    stripPx > 0 && itemOffset.toLong() >= viewportEnd.toLong() - stripPx

/** A real sibling covers only the underlapping pixels, not any control. It is
 * deliberately not clickable or accessible. Its pointer shield applies ONLY to
 * this decorative strip so a faded cue cannot be triggered by tapping it. */
@Composable
internal fun PlayerDockTransitionStrip(
    strip: Dp, sideInset: Dp, solidColor: Color, liveEndColor: Color = solidColor,
    modifier: Modifier = Modifier
) {
    if (strip <= 0.dp) return
    Box(modifier.fillMaxWidth().height(strip)
        .testTag("player-dock-transition-strip")
        .semantics { hideFromAccessibility() }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
        .drawWithCache {
            val inset = sideInset.toPx().coerceIn(0f, size.width / 2)
            val width = size.width - inset * 2
            fun brush(end: Color) = Brush.verticalGradient(
                *playerDockUnderlapStops.map { (position, alpha) -> position to end.copy(alpha = alpha) }.toTypedArray(),
                startY = 0f, endY = size.height.coerceAtLeast(1f)
            )
            val solid = brush(solidColor)
            val live = if (liveEndColor == solidColor) solid else brush(liveEndColor)
            onDrawBehind {
                if (width > 0f && size.height > 0f) {
                    // Cached tiny strip brushes, no per-frame allocation, recording or layer.
                    val paint = if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) live else solid
                    drawRect(paint, topLeft = Offset(inset, 0f), size = Size(width, size.height))
                }
            }
        })
}
