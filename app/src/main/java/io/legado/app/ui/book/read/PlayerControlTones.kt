package io.legado.app.ui.book.read

import kotlin.math.pow
import kotlin.math.roundToInt

/** Opaque tonal control surfaces derived from the actual reader palette, not a
 * saturated fill over unpredictable cover art. Selection keeps a paired ink. */
internal object PlayerControlTones {
    fun surface(panel: Int, accent: Int, amount: Float = 0.16f): Int {
        val a = amount.coerceIn(0f, 1f)
        fun mix(shift: Int): Int =
            (((panel ushr shift and 255) * (1 - a) + (accent ushr shift and 255) * a).roundToInt())
        return 0xff000000.toInt() or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    /** Historic reader primary action: exact opaque theme RGB and readable ink. */
    fun accentBlock(accent: Int, preferred: Int): Pair<Int, Int> {
        val fill = accent or 0xff000000.toInt()
        return fill to ink(preferred, fill)
    }

    fun ink(preferred: Int, background: Int): Int {
        val color = preferred or 0xff000000.toInt()
        if (contrast(color, background) >= 4.5) return color
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        return if (contrast(black, background) >= contrast(white, background)) black else white
    }

    internal fun contrast(first: Int, second: Int): Double {
        fun lum(color: Int): Double {
            fun channel(shift: Int): Double {
                val v = (color ushr shift and 255) / 255.0
                return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val a = lum(first)
        val b = lum(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }
}
