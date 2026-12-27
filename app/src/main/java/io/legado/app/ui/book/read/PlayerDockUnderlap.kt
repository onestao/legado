package io.legado.app.ui.book.read

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.safeBackdropTint
import io.legado.app.BuildConfig
import androidx.compose.ui.graphics.toArgb

/** Only the blank upper inside of the TTS dock, before its first visible
 * seek-thumb pixels (~21dp from top). Native audio time labels start at 4dp;
 * they do not have this safe visual area. */
internal fun playerDockUnderlapHeight(
    landscape: Boolean, veryShort: Boolean, eInk: Boolean, bodyEligible: Boolean
): Dp = if (landscape || veryShort || eInk || !bodyEligible) 0.dp else 18.dp

/** The real portrait body extends under the entire measured dock. A separate
 * small material feather is independent of the underlying text viewport. */
internal fun playerGlassBodyUnderlap(measuredDock: Dp, blocked: Boolean): Dp =
    if (blocked || !measuredDock.value.isFinite() || measuredDock <= 0.dp) 0.dp else measuredDock

internal val playerDockUnderlapStops = listOf(
    0f to .56f, .20f to .64f, .48f to .83f, .76f to .97f, 1f to 1f
)

internal fun playerDockMaskBudget(captureBudget: Int?): Int =
    minOf(900_000, (captureBudget ?: 1_000_000) / 2).coerceAtLeast(0)

internal fun playerDockMaskFits(width: Int, height: Int, budget: Int): Boolean =
    width > 0 && height > 0 && width.toLong() * height <= budget.toLong()

/** Measure the ONE existing body farther into the actual dock without increasing
 * its reported weight. Clip only the overlap to the same rounded upper dock;
 * no external strip, duplicate content or another backdrop capture. */
internal fun Modifier.playerDockUnderlapBody(
    underlap: Dp, dockRadius: Dp = 28.dp, dockOverhang: Dp = 0.dp
): Modifier = if (underlap <= 0.dp) this else layout { measurable, constraints ->
    val extra = underlap.roundToPx().coerceAtLeast(0)
    if (!constraints.hasBoundedHeight || constraints.maxHeight > Constraints.Infinity - extra) {
        val body = measurable.measure(constraints)
        layout(body.width, body.height) { body.placeRelative(0, 0) }
    } else {
        val body = measurable.measure(constraints.copy(
            minHeight = constraints.minHeight + extra, maxHeight = constraints.maxHeight + extra))
        layout(body.width, (body.height - extra).coerceAtLeast(0)) { body.placeRelative(0, 0) }
    }
}.drawWithCache {
    val clearHeight = (size.height - underlap.toPx()).coerceAtLeast(0f)
    val radius = dockRadius.toPx().coerceAtLeast(0f)
    val overhang = dockOverhang.toPx().coerceAtLeast(0f)
    val visible = Path().apply {
        addRect(Rect(0f, 0f, size.width, clearHeight))
        // Bottom corners are below the body; only the real dock's upper arc
        // can admit the extending content. Never expose it outside the shape.
        val corner=CornerRadius(radius)
        addRoundRect(RoundRect(left=-overhang,top=clearHeight,right=size.width+overhang,
            bottom=clearHeight+underlap.toPx()+2f*radius,topLeftCornerRadius=corner,
            topRightCornerRadius=corner,bottomRightCornerRadius=corner,bottomLeftCornerRadius=corner))
    }
    onDrawWithContent {
        val content = this
        clipPath(visible) { content.drawContent() }
    }
}

/** Full item starts beneath the dock; partly visible items remain reachable. */
internal fun playerCueHiddenByDock(itemOffset: Int, viewportEnd: Int, stripPx: Int): Boolean =
    stripPx > 0 && itemOffset.toLong() >= viewportEnd.toLong() - stripPx

/** Only the existing dock material (NOT control foregrounds) is composited.
 * Its top smoothly reveals the real body beneath, fading to its unchanged
 * optical/opaque material before the first visible control. The text itself
 * is tinted, not recorded/blurred by the cover-only canonical sampler.
 * Hard bounded material layer, no full-screen/second live backdrop recording. */
internal fun Modifier.playerDockMaterialUnderlap(underlap: Dp, budget: Int): Modifier =
    if (underlap <= 0.dp) this else testTag("player-dock-underlap-material")
        .pointerInput(Unit) {
            // Only gaps in the material receive this: real controls are later
            // siblings with their original hit targets. Do not click hidden cues.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
        .graphicsLayer {
            compositingStrategy = if (playerDockMaskFits(size.width.toInt(),size.height.toInt(),budget))
                CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .drawWithCache {
            val fade = underlap.toPx().coerceAtMost(size.height)
            val mask = Brush.verticalGradient(*playerDockUnderlapStops.map { (position, alpha) ->
                position to Color.Black.copy(alpha = alpha)
            }.toTypedArray(),startY=0f,endY=fade.coerceAtLeast(1f))
            onDrawWithContent {
                drawContent()
                if (fade > 0f && playerDockMaskFits(size.width.toInt(),size.height.toInt(),budget)) {
                    // DstIn affects this isolated material only, preserving its
                    // curved shape and continuous live sample under the fade.
                    drawRect(mask,size=Size(size.width,fade),blendMode=BlendMode.DstIn)
                }
            }
        }

/** Real canonical material fills the entire rounded dock. A small progressive
 * tint is drawn directly over the optical material (no full-size DstIn layer,
 * no second capture). Its controls are later siblings and remain sharp. */
internal fun Modifier.playerDockGlassMaterial(enabled: Boolean, tone: Color): Modifier =
    if (!enabled) this else testTag("player-dock-underlap-material")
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
            val corner = CornerRadius(28.dp.toPx())
            val outline = Path().apply { addRoundRect(RoundRect(Rect(0f,0f,size.width,size.height),corner)) }
            val gradient = Brush.verticalGradient(0f to tone.copy(alpha=0f),
                .28f to tone.copy(alpha=.02f), .72f to tone.copy(alpha=.10f),
                1f to tone.copy(alpha=.16f))
            onDrawWithContent {
                drawContent()
                clipPath(outline) { drawRect(gradient) }
            }
        }

/** Actual text is unbounded black/white content, unlike the atmosphere.
 * Prefer normal theme ink when it is safe without raising the whole surface
 * excessively. Otherwise strengthen ink locally to the panel polarity,
 * retaining the theme accent only when its contrast is also proven.
 * Requested opacity remains a minimum; safety may require more than 39%. */
internal fun playerRealGlassControlColors(colors: PlayerColors, opacity: Int): PlayerColors {
    if (opacity >= 100) return colors
    val bounds = listOf(Color.Black, Color.White)
    val maximumVisible = maxOf(.60f, opacity.coerceIn(0,100) / 100f)
    val preferred = safeBackdropTint(colors.panelStrong, listOf(colors.primaryText, colors.secondaryText),
        opacity / 100f, listOf(colors.accent), bounds, opacity)
    if (preferred != null && preferred.alpha <= maximumVisible) return colors
    val ink = if (colors.panelStrong.luminance() >= .179f) Color.Black else Color.White
    val accent = safeBackdropTint(colors.panelStrong,listOf(ink),opacity / 100f,
        listOf(colors.accent),bounds,opacity)?.takeIf {it.alpha <= maximumVisible}?.let { colors.accent } ?: ink
    return colors.copy(primaryText=ink,secondaryText=ink,subtleText=ink,accent=accent)
}

/** A static theme-derived continuity surface, never a stale screenshot.
 * The virtual source is clamped INSIDE the same conservative RGB envelope
 * used to validate the real optical tint, so mixing within that envelope
 * cannot invalidate the original text/control contrast test. */
internal fun playerDockContinuityColor(colors: PlayerColors, exposedDock: Boolean,
    readerOpacityPercent: Int? = null): Color {
    val solid = colors.panelStrong.copy(alpha=1f)
    val bounds = playerAtmosphereSourceBounds(colors, exposedDock=exposedDock)
    val tint = safeBackdropTint(solid,listOf(colors.primaryText,colors.secondaryText),.44f,
        listOf(colors.accent),bounds,readerOpacityPercent) ?: return solid
    val base = colors.accent.copy(alpha=.22f).compositeOver(colors.background)
    val source = Color(base.red.coerceIn(bounds.minOf{it.red},bounds.maxOf{it.red}),
        base.green.coerceIn(bounds.minOf{it.green},bounds.maxOf{it.green}),
        base.blue.coerceIn(bounds.minOf{it.blue},bounds.maxOf{it.blue}))
    return tint.compositeOver(source).copy(alpha=1f)
}

/** Numeric debug evidence of actual dock policy, not a capture or action. */
internal data class PlayerDockPresentationSnapshot(val underlapDp: Float, val modalContinuity: Boolean,
    val surfaceArgb: Int, val continuityArgb: Int)
internal val PlayerDockPresentationKey =
    SemanticsPropertyKey<PlayerDockPresentationSnapshot>("PlayerDockPresentation")

internal fun Modifier.playerDockPresentation(underlap: Dp, modal: Boolean,
    surface: Color, continuity: Color): Modifier = if (BuildConfig.DEBUG) semantics {
        this[PlayerDockPresentationKey] = PlayerDockPresentationSnapshot(
            underlap.value,modal,surface.toArgb(),continuity.toArgb())
    } else this

/** Actual control palette committed on the existing dock node (debug only). */
internal data class PlayerDockPaletteSnapshot(val primaryArgb: Int, val secondaryArgb: Int, val accentArgb: Int)
internal val PlayerDockPaletteKey = SemanticsPropertyKey<PlayerDockPaletteSnapshot>("PlayerDockPalette")
internal fun Modifier.playerDockPalette(colors: PlayerColors): Modifier =
    if (BuildConfig.DEBUG) semantics {
        this[PlayerDockPaletteKey] = PlayerDockPaletteSnapshot(colors.primaryText.toArgb(),
            colors.secondaryText.toArgb(),colors.accent.toArgb())
    } else this
