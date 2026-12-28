package io.legado.app.ui.book.read.config

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils as ContrastUtils
import android.graphics.drawable.GradientDrawable
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.UiCorner
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx

/** Small exact-value memo; no Context, Views, mutable UI state or renderer ownership.
 * Null values are cached too (the contrast solver can reject an opacity).
 * A changed input always recomputes, and capacity is fixed at construction. */
internal class ReaderExactMemo<K, V>(private val capacity: Int = 2) {
    init { require(capacity > 0) }
    private data class Entry<V>(val value: V)
    private val values = LinkedHashMap<K, Entry<V>>(capacity, 0.75f, true)
    @Synchronized
    fun get(key: K, compute: () -> V): V {
        values[key]?.let { return it.value }
        return compute().also {
            values[key] = Entry(it)
            if (values.size > capacity) values.remove(values.keys.first())
        }
    }
}

object ReaderSheetStyle {
    private data class PaletteKey(val base: Int, val card: Int, val primary: Int,
        val accent: Int, val text: Int, val secondary: Int)
    private val paletteMemo = ReaderExactMemo<PaletteKey, Palette>()

    data class Palette(
        val surface: Int,
        val panel: Int,
        val panelStrong: Int,
        val stroke: Int,
        val textColor: Int,
        val secondaryTextColor: Int,
        val primaryColor: Int,
        val accentColor: Int
    )

    fun resolve(context: Context, baseColor: Int = context.bottomBackground): Palette {
        return resolvePalette(
            baseColor = baseColor,
            cardColor = context.themeCardColorOrDefault(),
            primaryColor = context.primaryColor,
            accentColor = context.accentColor,
            textColor = context.primaryTextColor,
            secondaryTextColor = context.secondaryTextColor,
        )
    }

    /** The chosen page/app chrome color owns the polarity, not the other theme's card color. */
    internal fun resolvePalette(
        baseColor: Int, cardColor: Int, primaryColor: Int,
        accentColor: Int, textColor: Int, secondaryTextColor: Int,
    ): Palette = paletteMemo.get(PaletteKey(baseColor, cardColor, primaryColor, accentColor,
        textColor, secondaryTextColor)) {
        calculatePalette(baseColor, cardColor, primaryColor, accentColor, textColor, secondaryTextColor)
    }

    private fun calculatePalette(
        baseColor: Int, cardColor: Int, primaryColor: Int,
        accentColor: Int, textColor: Int, secondaryTextColor: Int,
    ): Palette {
        val base = opaque(baseColor)
        val light = ContrastUtils.calculateLuminance(base) > 0.179
        fun matchesBase(color: Int): Boolean = (ContrastUtils.calculateLuminance(opaque(color)) > 0.179) == light
        val neutral = if (light) Color.BLACK else Color.WHITE
        // Keep the user's selected base dominant; never lighten dark reader chrome with light app cards.
        val card = if (matchesBase(cardColor)) opaque(cardColor) else base
        val primary = if (matchesBase(primaryColor)) opaque(primaryColor) else base
        val mixedSurface = solidBlend(solidBlend(base, card, 0.20f), primary, 0.08f)
        val backgroundPole = if (light) Color.WHITE else Color.BLACK
        // Near-mid-tone themes need a little room for readable text and differentiated panels.
        val surface = (0..20).asSequence()
            .map { solidBlend(mixedSurface, backgroundPole, it / 20f) }
            .first { ContrastUtils.calculateContrast(neutral, it) >= 5.5 }
        fun panelTone(amount: Float): Int {
            val candidate = solidBlend(surface, neutral, amount)
            return if (ContrastUtils.calculateContrast(neutral, candidate) >= 4.5) candidate
            else solidBlend(surface, backgroundPole, amount)
        }
        val panel = panelTone(if (light) 0.055f else 0.075f)
        val panelStrong = panelTone(if (light) 0.10f else 0.14f)
        val backgrounds = intArrayOf(surface, panel, panelStrong)
        val foreground = readableColor(textColor, backgrounds)
        val secondary = readableColor(secondaryTextColor, backgrounds)
        val accent = readableColor(accentColor, backgrounds)
        val stroke = solidBlend(surface, foreground, if (light) 0.16f else 0.23f)
        return Palette(
            surface = surface, panel = panel, panelStrong = panelStrong, stroke = stroke,
            textColor = foreground, secondaryTextColor = secondary,
            primaryColor = primary, accentColor = accent,
        )
    }

    private fun opaque(color: Int): Int = ContrastUtils.setAlphaComponent(color, 255)

    // Floating-point channel interpolation can truncate two opaque inputs to alpha 254.
    // These are actual opaque sheet surfaces, so enforce that invariant before contrast checks.
    private fun solidBlend(from: Int, to: Int, amount: Float): Int =
        opaque(ColorUtils.blendColors(opaque(from), opaque(to), amount))

    /** Preserve custom pigment when possible, but dark text on a dark sheet must never leak through. */
    internal fun readableColor(requested: Int, backgrounds: IntArray): Int {
        fun minContrast(color: Int) = backgrounds.minOf { ContrastUtils.calculateContrast(opaque(color), opaque(it)) }
        val solid = opaque(requested)
        if (minContrast(solid) >= 4.5) return solid
        val pole = if (minContrast(Color.WHITE) > minContrast(Color.BLACK)) Color.WHITE else Color.BLACK
        for (i in 1..20) {
            val mixed = solidBlend(solid, pole, i / 20f)
            if (minContrast(mixed) >= 4.5) return mixed
        }
        return pole
    }

    fun topSheetDrawable(palette: Palette, radiusDp: Float = 10f): GradientDrawable {
        val radius = UiCorner.scaledDp(radiusDp)
        return GradientDrawable().apply {
            cornerRadii = floatArrayOf(
                radius, radius,
                radius, radius,
                0f, 0f,
                0f, 0f
            )
            setColor(palette.surface)
            setStroke(1.dpToPx(), palette.stroke)
        }
    }

    fun blockDrawable(fillColor: Int, strokeColor: Int, radiusDp: Float = 10f): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = UiCorner.scaledDp(radiusDp)
            setColor(fillColor)
            setStroke(1.dpToPx(), strokeColor)
        }
    }
}
