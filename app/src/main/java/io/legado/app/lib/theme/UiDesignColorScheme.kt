package io.legado.app.lib.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeNeutral
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.adapter.LegacyThemeAdapter

/** Both component engines consume the same Material color roles. No theme data is rewritten. */
object UiDesignColorSchemes {
    private data class SeedKey(val argb: Int, val night: Boolean, val style: String)
    private data class SystemKey(val fingerprint: Long, val night: Boolean)
    private val systemCache = object : LinkedHashMap<SystemKey, ColorScheme>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SystemKey, ColorScheme>?): Boolean = size > 4
    }

    @Synchronized
    fun system(context: Context, night: Boolean, fingerprint: Long): ColorScheme =
        systemCache.getOrPut(SystemKey(fingerprint, night)) {
            (if (night) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context))
                .withOrdinaryNeutralSurfaces()
        }
    private val seedCache = object : LinkedHashMap<SeedKey, ColorScheme>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SeedKey, ColorScheme>?): Boolean = size > 16
    }

    @Synchronized
    fun seed(seedArgb: Int, night: Boolean, style: String): ColorScheme {
        val key = SeedKey(UiDesignPreferences.opaqueSeed(seedArgb), night, UiDesignPreferences.normalizedStyle(style))
        return seedCache.getOrPut(key) { generate(key) }
    }

    private fun generate(key: SeedKey): ColorScheme {
        val hct = Hct.fromInt(key.argb)
        val scheme = when (key.style) {
            "NEUTRAL" -> SchemeNeutral(hct, key.night, 0.0)
            "VIBRANT" -> SchemeVibrant(hct, key.night, 0.0)
            "EXPRESSIVE" -> SchemeExpressive(hct, key.night, 0.0)
            else -> SchemeTonalSpot(hct, key.night, 0.0)
        }
        val base = if (key.night) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = Color(scheme.primary), onPrimary = Color(scheme.onPrimary),
            primaryContainer = Color(scheme.primaryContainer), onPrimaryContainer = Color(scheme.onPrimaryContainer),
            inversePrimary = Color(scheme.inversePrimary),
            secondary = Color(scheme.secondary), onSecondary = Color(scheme.onSecondary),
            secondaryContainer = Color(scheme.secondaryContainer), onSecondaryContainer = Color(scheme.onSecondaryContainer),
            tertiary = Color(scheme.tertiary), onTertiary = Color(scheme.onTertiary),
            tertiaryContainer = Color(scheme.tertiaryContainer), onTertiaryContainer = Color(scheme.onTertiaryContainer),
            background = Color(scheme.background), onBackground = Color(scheme.onBackground),
            surface = Color(scheme.surface), onSurface = Color(scheme.onSurface),
            surfaceVariant = Color(scheme.surfaceVariant), onSurfaceVariant = Color(scheme.onSurfaceVariant),
            surfaceTint = Color(scheme.surfaceTint),
            inverseSurface = Color(scheme.inverseSurface), inverseOnSurface = Color(scheme.inverseOnSurface),
            error = Color(scheme.error), onError = Color(scheme.onError),
            errorContainer = Color(scheme.errorContainer), onErrorContainer = Color(scheme.onErrorContainer),
            outline = Color(scheme.outline), outlineVariant = Color(scheme.outlineVariant), scrim = Color(scheme.scrim),
            surfaceBright = Color(scheme.surfaceBright), surfaceDim = Color(scheme.surfaceDim),
            surfaceContainer = Color(scheme.surfaceContainer), surfaceContainerHigh = Color(scheme.surfaceContainerHigh),
            surfaceContainerHighest = Color(scheme.surfaceContainerHighest),
            surfaceContainerLow = Color(scheme.surfaceContainerLow), surfaceContainerLowest = Color(scheme.surfaceContainerLowest),
            primaryFixed = Color(scheme.primaryFixed), primaryFixedDim = Color(scheme.primaryFixedDim),
            onPrimaryFixed = Color(scheme.onPrimaryFixed), onPrimaryFixedVariant = Color(scheme.onPrimaryFixedVariant),
            secondaryFixed = Color(scheme.secondaryFixed), secondaryFixedDim = Color(scheme.secondaryFixedDim),
            onSecondaryFixed = Color(scheme.onSecondaryFixed), onSecondaryFixedVariant = Color(scheme.onSecondaryFixedVariant),
            tertiaryFixed = Color(scheme.tertiaryFixed), tertiaryFixedDim = Color(scheme.tertiaryFixedDim),
            onTertiaryFixed = Color(scheme.onTertiaryFixed), onTertiaryFixedVariant = Color(scheme.onTertiaryFixedVariant),
        ).withOrdinaryNeutralSurfaces()
    }
}

/** Native Material You action tones stay intact. Ordinary background/surface roles
 * reuse the original HCT tone and hue with restrained chroma, avoiding an entire
 * pink/blue/etc page when only the selected action is meant to be accented.
 * Applied once in the existing palette caches; legacy explicit user themes still
 * return null below and keep their stored background/card/muted settings. */
private fun ColorScheme.withOrdinaryNeutralSurfaces(): ColorScheme {
    fun neutral(color: Color): Color {
        if (color.alpha != 1f) return color
        fun channelSpread(argb: Int): Int {
            val channels = listOf(argb ushr 16 and 255, argb ushr 8 and 255, argb and 255)
            return channels.max() - channels.min()
        }
        val argb = color.toArgb()
        val hct = Hct.fromInt(argb)
        if (hct.chroma <= 4.0 && channelSpread(argb) <= 8) return color
        // At very high lightness CAM16 chroma=4 can still yield a clearly
        // pink #FFF0F0-like field. Limit visible channel spread as well, never
        // replace the user's chosen accent or change the original palette tone.
        val restrained = Hct.from(hct.hue, minOf(hct.chroma, 1.0), hct.tone).toInt()
        return Color(if (channelSpread(restrained) <= 8) restrained
            else Hct.from(hct.hue, 0.0, hct.tone).toInt())
    }
    return copy(
        background = neutral(background), surface = neutral(surface),
        surfaceVariant = neutral(surfaceVariant),
        surfaceBright = neutral(surfaceBright), surfaceDim = neutral(surfaceDim),
        surfaceContainerLowest = neutral(surfaceContainerLowest),
        surfaceContainerLow = neutral(surfaceContainerLow),
        surfaceContainer = neutral(surfaceContainer),
        surfaceContainerHigh = neutral(surfaceContainerHigh),
        surfaceContainerHighest = neutral(surfaceContainerHighest),
        inverseSurface = neutral(inverseSurface)
    )
}

/** null means the existing user theme owns colors (also forced on e-ink). */
fun Context.uiDesignColorSchemeOrNull(
    settings: UiDesignSettings = UiDesignPreferences.read(this),
    night: Boolean = AppConfig.isNightTheme,
    eInk: Boolean = AppConfig.isEInkMode,
): ColorScheme? {
    val palette = LegacyThemeAdapter.resolvePalette(eInk, Build.VERSION.SDK_INT, settings.colorMode.name)
    return generateUiDesignScheme(palette, settings, night, settings.seedArgb, settings.paletteStyle)
}

/** Single existing color generator; Compose passes the same pure plan that owns its density/style. */
internal fun Context.uiDesignColorSchemeOrNull(
    runtime: LegacyThemeAdapter.RuntimePlan,
    settings: UiDesignSettings,
): ColorScheme? = generateUiDesignScheme(runtime.palette, settings, runtime.night,
    runtime.seedArgb, runtime.paletteStyle)

private fun Context.generateUiDesignScheme(
    palette: LegacyThemeAdapter.Palette,
    settings: UiDesignSettings,
    night: Boolean,
    seedArgb: Int,
    paletteStyle: String,
): ColorScheme? = when (palette) {
    LegacyThemeAdapter.Palette.EXISTING -> null
    LegacyThemeAdapter.Palette.SYSTEM -> UiDesignColorSchemes.system(this, night, uiDesignSystemPaletteFingerprint(settings))
    LegacyThemeAdapter.Palette.SEED -> UiDesignColorSchemes.seed(seedArgb, night, paletteStyle)
}

/** Wallpaper/overlay changes may not alter the stored settings; use system color resources as a stamp. */
internal fun Context.uiDesignSystemPaletteFingerprint(settings: UiDesignSettings): Long {
    if (settings.colorMode != UiDesignColorMode.SYSTEM || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0L
    return listOf(
        android.R.color.system_accent1_500, android.R.color.system_accent2_500,
        android.R.color.system_accent3_500, android.R.color.system_neutral1_500,
        android.R.color.system_neutral2_500,
    ).fold(0L) { hash, id -> hash * 31L + getColor(id) }
}
