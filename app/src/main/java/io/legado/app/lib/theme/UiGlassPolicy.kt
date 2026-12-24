package io.legado.app.lib.theme

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import io.legado.app.help.config.AppConfig

/** Permission gate only: existing per-surface configuration still decides whether to use glass. */
object UiGlassPolicy {
    /** Static tint and edge lighting are deliberately not backdrop blur. No bitmaps,
     * RenderEffect, sampling, animation or hardware requirement. E-ink retains its solid design. */
    fun materialAllowed(eInk: Boolean, enabled: Boolean): Boolean = enabled && !eInk

    data class Material(val surface: Int, val highlight: Int, val edge: Int) {
        fun contrast(foreground: Int): Double = minOf(
            contrastRatio(foreground, surface), contrastRatio(foreground, highlight)
        )
        fun readableForeground(preferred: Int): Int {
            if (contrast(preferred) >= 4.5) return preferred
            val opaque = preferred or 0xff000000.toInt()
            if (contrast(opaque) >= 4.5) return opaque
            return if (contrast(0xff000000.toInt()) >= contrast(0xffffffff.toInt()))
                0xff000000.toInt() else 0xffffffff.toInt()
        }
    }

    /** Opaque precomposited color rather than making text depend on content behind the card. */
    fun staticMaterial(base: Int, page: Int, accent: Int): Material {
        val opaque = blendOpaque(page, base, (base ushr 24) / 255.0)
        val neutral = if (luminance(opaque) >= 0.45) 0xff000000.toInt() else 0xffffffff.toInt()
        val surface = blendOpaque(blendOpaque(opaque, accent, 0.09), neutral, 0.08)
        val lit = blendOpaque(surface, 0xffffffff.toInt(), 0.08)
        // Avoid gradients that straddle the threshold where a single text color cannot
        // reach 4.5:1 at both ends, even for arbitrary custom seed colors.
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        val highlight = if (minOf(contrastRatio(black, surface), contrastRatio(black, lit)) >= 4.5 ||
            minOf(contrastRatio(white, surface), contrastRatio(white, lit)) >= 4.5) lit else surface
        val edge = blendOpaque(surface, neutral, 0.19)
        return Material(surface, highlight, edge)
    }

    private fun blendOpaque(from: Int, to: Int, ratio: Double): Int {
        fun c(shift: Int): Int {
            val a = (from ushr shift) and 255
            val b = (to ushr shift) and 255
            return (a + (b - a) * ratio + 0.5).toInt().coerceIn(0, 255)
        }
        return 0xff000000.toInt() or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    private fun luminance(color: Int): Double {
        fun c(shift: Int): Double {
            val v = ((color ushr shift) and 255) / 255.0
            return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return c(16) * 0.2126 + c(8) * 0.7152 + c(0) * 0.0722
    }

    private fun contrastRatio(foreground: Int, background: Int): Double {
        val visible = blendOpaque(background, foreground, (foreground ushr 24) / 255.0)
        val fg = luminance(visible)
        val bg = luminance(background)
        return (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
    }

    fun allowed(sdkInt: Int, eInk: Boolean, lowRam: Boolean, enabled: Boolean): Boolean =
        sdkInt >= 33 && !eInk && !lowRam && enabled

    fun allowed(context: Context): Boolean {
        val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: true
        return allowed(Build.VERSION.SDK_INT, AppConfig.isEInkMode, lowRam, UiDesignPreferences.read(context).glass)
    }
}
