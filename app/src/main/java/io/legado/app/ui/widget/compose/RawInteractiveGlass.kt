package io.legado.app.ui.widget.compose

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

private class RawInteractiveEffectPass {
    var appliedChromatic: Boolean? = null
}

/** Real local optical surface, no input owner and no source registration.
 * The caller supplies actual pressed motion from its existing pointer/interaction
 * owner, and the actual foregrounds painted by the control. A failed/unsupported
 * read is a normal opaque surface in that very draw.
 */
@Composable
internal fun Modifier.rawInteractiveLens(
    reader: RawBackdropReader?,
    shape: Shape,
    containerColor: Color,
    foregrounds: List<Color> = emptyList(),
    controlForegrounds: List<Color> = emptyList(),
    sourceBackgrounds: List<Color> = listOf(Color.Black, Color.White),
    pressure: Float,
    lightAngle: Float,
    lensDp: Float = 10f,
    chromatic: Boolean = true,
    tintAlpha: Float = .35f,
    // Ordinary nav/fixture callers keep their exact previous idle and held response.
    // A bounded player primary control can opt into a stronger real idle lens.
    idleDepthFraction:Float = .30f,
    idleOffsetFraction:Float = .42f,
    readerOpacityPercent: Int? = null,
): Modifier {
    val opaque = containerColor.copy(alpha = 1f)
    val tint = remember(opaque, foregrounds, tintAlpha, controlForegrounds, sourceBackgrounds, readerOpacityPercent) {
        safeBackdropTint(opaque, foregrounds, tintAlpha, controlForegrounds, sourceBackgrounds, readerOpacityPercent)
    }
    if (reader == null || Build.VERSION.SDK_INT < 33 || tint == null ||
        (shape !is RoundedCornerShape && shape !is AbsoluteRoundedCornerShape))
        return background(opaque, shape)
    var hardware by remember(reader) { mutableStateOf(true) }
    val effect = remember(reader) { RawInteractiveEffectPass() }
    val p = pressure.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
    val angle = lightAngle.takeIf(Float::isFinite) ?: 45f
    val depth = lensDp.takeIf(Float::isFinite)?.coerceIn(0f, 14f) ?: 0f
    val idleDepth=idleDepthFraction.takeIf(Float::isFinite)?.coerceIn(.30f,1f) ?: .30f
    val idleOffset=idleOffsetFraction.takeIf(Float::isFinite)?.coerceIn(.42f,1.4f) ?: .42f
    val depthGain=if(idleDepth==.30f).70f else 1f-idleDepth
    val offsetGain=if(idleOffset==.42f).98f else 1.4f-idleOffset
    // These captured values must also invalidate the local draw node when the
    // effect changes; Kyant 1.0.6 effects observer alone updates the effect,
    // not necessarily the actual consumer GraphicsLayer. Proven in G0.
    return drawWithContent {
        val actual = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (hardware != actual) hardware = actual
        // Deliberately capture the mode even when the scalar geometry stays fixed.
        // The two branches draw identically but establish distinct local draw input.
        val validMode = if (chromatic) p >= 0f else p <= 1f
        if (validMode && angle.isFinite() && depth >= 0f && idleDepth >= .30f && idleOffset >= .42f) drawContent()
    }.drawBackdrop(
        backdrop = reader, shape = { shape },
        effects = {
            effect.appliedChromatic = null
            if (hardware) {
                lens((depth * (idleDepth + depthGain * p)).dp.toPx(),
                    (depth * idleOffset + depth * offsetGain * p).dp.toPx(),
                    chromaticAberration = chromatic)
                if (renderEffect != null) effect.appliedChromatic = chromatic
            }
        },
        highlight = {
            if (hardware && reader.lastSampleAvailable) Highlight.Default.copy(
                alpha = .18f + .82f * p, style = HighlightStyle.Default(angle = angle)) else null
        },
        shadow = {
            if (hardware && reader.lastSampleAvailable) Shadow(radius = 8.dp, alpha = p) else null
        },
        innerShadow = {
            if (hardware && reader.lastSampleAvailable) InnerShadow(radius = 6.dp * p, alpha = p) else null
        },
        onDrawBehind = { reader.beginDraw() },
        onDrawBackdrop = { drawSource -> if (hardware) drawSource() },
        onDrawSurface = {
            drawRect(if (hardware && reader.sampledThisPass) tint else opaque)
            reader.endDraw(effect.appliedChromatic)
        },
    )
}
