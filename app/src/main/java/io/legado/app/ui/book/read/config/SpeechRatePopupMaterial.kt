package io.legado.app.ui.book.read.config

import kotlin.math.pow
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Independent of the API 33 AGSL gate: this small modal uses compositor window blur,
 * not a second render tree or bitmap of the reader. Keep low-memory devices conservative. */
internal fun speedPopupGlassAllowed(sdk: Int, eInk: Boolean, enabled: Boolean,
    crossWindowBlurEnabled: Boolean): Boolean = sdk >= 31 && !eInk && enabled && crossWindowBlurEnabled

internal fun speedPopupWidthDp(screenWidthDp: Int): Int = (screenWidthDp - 32).coerceIn(1, 420)
internal fun speedPopupHeightDp(screenHeightDp: Int): Int = (screenHeightDp - 48).coerceIn(1, 560)

/** A paired, local popup palette. No preferences or app-wide theme colors are changed. */
internal data class SpeedPopupColors(
    val surface: Int,
    val field: Int,
    val primary: Int,
    val secondary: Int,
    val accent: Int,
    val onAccent: Int,
    val danger: Int,
) {
    val translucent: Boolean get() = surface ushr 24 < 255
}

/** Check independent black/white backdrop extremes, even though the window also dims behind it.
 * If the requested theme cannot reach AA with visible translucency, use a solid surface. */
internal object SpeedPopupMaterial {
    private const val BLACK = 0xff000000.toInt()
    private const val WHITE = 0xffffffff.toInt()
    private const val OPAQUE = 0xff000000.toInt()
    private const val FIRST_ALPHA = 112 // ~44%, matching confirmed glass and increasing only for contrast.
    private const val LAST_ALPHA = 229 // ~88%; do not label near-opaque fallback as glass.

    fun resolve(surface: Int, field: Int, primary: Int, secondary: Int, accent: Int,
        danger: Int, allowTranslucency: Boolean, readerOpacityPercent: Int? = null): SpeedPopupColors {
        val base = surface or OPAQUE
        val card = field or OPAQUE
        fun candidate(alpha: Int, fieldColor: Int): SpeedPopupColors? {
            val layer = (base and 0x00ffffff) or (alpha shl 24)
            val backgrounds = listOf(composite(layer, BLACK), composite(layer, WHITE), fieldColor)
            val p = readable(primary, backgrounds) ?: return null
            val s = readable(secondary, backgrounds) ?: return null
            val a = readable(accent, backgrounds) ?: return null
            val d = readable(danger, backgrounds) ?: return null
            val onAccent = readable(WHITE, listOf(a)) ?: return null
            return SpeedPopupColors(layer, fieldColor, p, s, a, onAccent, d)
        }
        if (allowTranslucency && (readerOpacityPercent == null || readerOpacityPercent in 0..99)) {
            // Null preserves the historical palette window exactly. Explicit
            // reader opacity is a minimum, not the former 44–90% clamp.
            val first = readerOpacityPercent?.let { ceil(it * 255.0 / 100.0).toInt() } ?: FIRST_ALPHA
            val last = if (readerOpacityPercent == null) LAST_ALPHA else 254
            for (alpha in first..last) {
                // Preserve custom field surfaces whenever they admit the same readable roles.
                // Otherwise use a matching opaque field so selected/warning rows stay legible.
                (candidate(alpha, card) ?: candidate(alpha, base))?.let { return it }
            }
        }
        return checkNotNull(candidate(255, card) ?: candidate(255, base))
    }

    /** A small opaque local chip, not a change to the surrounding glass alpha.
     * Keep the requested accent as close as possible while ensuring AA on its own fill. */
    fun focus(field: Int, requestedAccent: Int): Pair<Int, Int> {
        val fill = composite((requestedAccent and 0x00ffffff) or (28 shl 24), field or OPAQUE)
        return fill to checkNotNull(readable(requestedAccent, listOf(fill)))
    }

    /** Find the nearest opaque tint toward a contrast-safe black or white while retaining hue as
     * far as possible. Entirely neutral fallbacks only when the requested theme requires them. */
    private fun readable(preferred: Int, backgrounds: List<Int>): Int? {
        val opaque = preferred or OPAQUE
        fun safe(color: Int) = backgrounds.all { contrast(color, it) >= 4.5 }
        if (safe(opaque)) return opaque
        val endpoints = listOf(BLACK, WHITE).filter(::safe)
        for (step in 1..255) {
            for (target in endpoints) {
                val color = mix(opaque, target, step / 255.0)
                if (safe(color)) return color
            }
        }
        return null
    }

    internal fun composite(foreground: Int, background: Int): Int =
        mix(background or OPAQUE, foreground, (foreground ushr 24) / 255.0)

    internal fun contrast(foreground: Int, background: Int): Double {
        val fg = luminance(composite(foreground, background))
        val bg = luminance(background)
        return (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
    }

    private fun mix(from: Int, to: Int, ratio: Double): Int {
        fun channel(shift: Int): Int {
            val a = (from ushr shift) and 255
            val b = (to ushr shift) and 255
            return (a + (b - a) * ratio).roundToInt().coerceIn(0, 255)
        }
        return OPAQUE or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val v = ((color ushr shift) and 255) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }
}
