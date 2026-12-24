package io.legado.app.ui.book.read

import kotlin.math.pow

/** Choose the more readable solid black/white system-bar foreground for the actual opaque chrome. */
internal object ReaderChromeContrast {
    fun luminance(argb: Int): Double {
        fun linear(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear((argb ushr 16) and 255) +
            0.7152 * linear((argb ushr 8) and 255) + 0.0722 * linear(argb and 255)
    }

    fun prefersDarkIcons(opaqueBackground: Int): Boolean {
        val luminance = luminance(opaqueBackground)
        return (luminance + 0.05) / 0.05 >= 1.05 / (luminance + 0.05)
    }
}
