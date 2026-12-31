package io.legado.app.ui.widget.compose.menuicon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/**
 * The icon is presentation only: selection, click/long-click, focus, badge,
 * description and minimum touch size belong to the existing menu owner.
 * No Android View, resource decoding or asset loading is performed here.
 */
internal sealed interface MenuIcon {
    sealed interface Builtin : MenuIcon {
        val tintPolicy: BuiltinTint
    }

    data class Vector(
        val normal: ImageVector,
        val selected: ImageVector? = null,
        override val tintPolicy: BuiltinTint = BuiltinTint.Theme,
    ) : Builtin {
        fun glyph(isSelected: Boolean): ImageVector =
            if (isSelected) selected ?: normal else normal
    }

    /** Caller supplies an already resolved Compose Painter (e.g. a vector).
     * This is not a wrapper around an Android Drawable or an image decoder. */
    data class Painted(
        val normal: Painter,
        val selected: Painter? = null,
        override val tintPolicy: BuiltinTint = BuiltinTint.Theme,
    ) : Builtin {
        fun glyph(isSelected: Boolean): Painter =
            if (isSelected) selected ?: normal else normal
    }

    /** Full-colour, local user asset. The owner resolves the revision and the
     * fallback before composition; none is inferred from the filesystem here. */
    data class Local(
        val asset: MenuIconLocalAsset,
        val fallback: Builtin,
    ) : MenuIcon
}

internal enum class BuiltinTint { Theme, Original }

internal data class MenuIconColors(
    val normal: Color,
    val selected: Color,
    val disabledAlpha: Float = .38f,
) {
    init {
        require(disabledAlpha.isFinite() && disabledAlpha in 0f..1f)
    }

    fun themeTint(policy: BuiltinTint, isSelected: Boolean): Color? = when (policy) {
        BuiltinTint.Theme -> if (isSelected) selected else normal
        BuiltinTint.Original -> null
    }

    /** Uniform opacity, never recolour a user asset or discard its alpha. */
    fun alpha(enabled: Boolean): Float = if (enabled) 1f else disabledAlpha
}

internal fun requireMenuIconSize(size: Dp): Dp {
    require(size.value.isFinite() && size.value > 0f) { "Menu icon size must be finite and positive" }
    return size
}

/** Actual drawing policy; caller selects one intentionally for its surface. */
internal enum class MenuIconScale(val decodeFills: Boolean, val decodeExact: Boolean) {
    Fit(false, true),
    Inside(false, false),
    Crop(true, true),
}

internal data class MenuIconTargetPixels(val width: Int, val height: Int)

/** Density converts each independent dimension; invalid or oversized local
 * requests fail explicitly rather than silently changing their identity. */
internal fun menuIconTargetPixels(widthDp: Dp, heightDp: Dp, density: Float): MenuIconTargetPixels {
    require(density.isFinite() && density > 0f) { "Menu icon density must be positive" }
    fun pixels(extent: Dp): Int {
        val actual = requireMenuIconSize(extent).value * density
        require(actual.isFinite()) { "Menu icon pixel size must be finite" }
        return actual.roundToInt().coerceAtLeast(1).also {
            require(it <= MAX_MENU_ICON_TARGET_PX) { "Menu icon target exceeds local decode size limit" }
        }
    }
    return MenuIconTargetPixels(pixels(widthDp), pixels(heightDp))
}
