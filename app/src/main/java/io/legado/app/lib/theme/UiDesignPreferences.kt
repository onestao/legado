package io.legado.app.lib.theme

import android.app.ActivityManager
import android.os.Build
import android.content.Context
import android.content.res.Configuration
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.adapter.LegacyThemeAdapter
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.help.config.AppConfig

enum class UiDesignEngine { MIUIX, MATERIAL_EXPRESSIVE }
enum class UiDesignColorMode { EXISTING, SYSTEM, SEED }

/** The blur radius is independent of the existing permission, colors and
 * navigation opacity. OFF means ordinary native surfaces, not fake blur. */
enum class UiGlassBlurStrength(val blurDp: Float, val lensDp: Float,
    val intervalMs: Long, val capturePixels: Int) {
    OFF(0f, 0f, 0L, 0),
    LOW(8f, 7f, 100L, 800_000),
    MEDIUM(16f, 12f, 67L, 1_200_000),
    HIGH(24f, 16f, 50L, 1_600_000);

    companion object {
        fun fromPref(value: String?): UiGlassBlurStrength =
            entries.firstOrNull { it.name == value } ?: MEDIUM
    }
}

enum class UiGlassSurface { READER_TOP, READER_BOTTOM, PLAYER_DOCK, PLAYER_SHEET, MAIN_NAV, MAIN_TOP }

data class UiGlassSurfaceSettings(val strength: UiGlassBlurStrength, val opacityPercent: Int)

/** Compatibility controls only the new top material. Legacy package image/color
 * tokens are not settings of that material and must remain unchanged. */
data class MainTopGlassProfile(
    val settings: UiGlassSurfaceSettings,
    val explicit: Boolean,
    val legacyPackageCompatibility: Boolean
)

data class UiDesignSettings(
    val engine: UiDesignEngine = UiDesignEngine.MIUIX,
    val colorMode: UiDesignColorMode = UiDesignColorMode.EXISTING,
    val seedArgb: Int = 0xff6750a4.toInt(),
    val paletteStyle: String = "TONAL_SPOT",
    // Permission for existing individual glass effects, not a request to enable them.
    val glass: Boolean = true,
    /** 0: retain theme/system policy, -1: explicitly follow system, 8..16: size x10. */
    val uiFontScale: Int = 0,
)

/** These preferences use the regular config backup/restore path; original theme values are untouched. */
object UiDesignPreferences {
    const val ENGINE = "uiDesignEngine"
    const val COLOR_MODE = "uiDesignColorMode"
    const val SEED_ARGB = "uiDesignSeedArgb"
    const val PALETTE_STYLE = "uiDesignPaletteStyle"
    const val GLASS = "uiDesignGlass"
    const val FONT_SCALE = "uiDesignFontScale"
    const val GLASS_BLUR = "uiDesignGlassBlurStrength"
    const val READER_GLASS_OPACITY = "uiReaderGlassOpacityPercent"
    // Blur is independently observed by renderer roots; it is not a palette key,
    // so adjusting it must not rebuild every application theme or font wrapper.
    fun readGlassBlur(context: Context): UiGlassBlurStrength =
        UiGlassBlurStrength.fromPref(runCatching {
            context.defaultSharedPreferences.getString(GLASS_BLUR, null)
        }.getOrNull())
    fun writeGlassBlur(context: Context, value: UiGlassBlurStrength) {
        context.defaultSharedPreferences.edit().putString(GLASS_BLUR, value.name).apply()
    }
    /** Absent or malformed means the exact original per-surface opacity.
     * Explicit Int 0..100 is independent of radius and application palette. */
    fun readReaderGlassOpacity(context: Context): Int? =
        runCatching { context.defaultSharedPreferences.getInt(READER_GLASS_OPACITY, -1) }
            .getOrNull()?.takeIf { it in 0..100 }

    fun writeReaderGlassOpacity(context: Context, value: Int) {
        context.defaultSharedPreferences.edit().putInt(READER_GLASS_OPACITY, value.coerceIn(0, 100)).apply()
    }

    fun resetReaderGlassOpacity(context: Context) {
        context.defaultSharedPreferences.edit().remove(READER_GLASS_OPACITY).apply()
    }

    const val READER_GLASS_LINKED = "uiReaderGlassLinked"
    private const val SURFACE_PREFIX = "uiGlassSurface."
    fun surfaceStrengthKey(surface: UiGlassSurface) = SURFACE_PREFIX + surface.name + ".blur"
    fun surfaceOpacityKey(surface: UiGlassSurface) = SURFACE_PREFIX + surface.name + ".opacity"
    private val readerSurfaces = setOf(UiGlassSurface.READER_TOP, UiGlassSurface.READER_BOTTOM)
    val glassSurfaceKeys: Set<String> = setOf(READER_GLASS_LINKED) +
        UiGlassSurface.entries.flatMap { listOf(surfaceStrengthKey(it), surfaceOpacityKey(it)) }

    fun isGlassHardwareAllowed(context: Context): Boolean = UiGlassPolicy.allowed(
        Build.VERSION.SDK_INT, AppConfig.isEInkMode,
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: true,
        read(context).glass
    )

    fun isReaderGlassLinked(context: Context): Boolean =
        runCatching { context.defaultSharedPreferences.getBoolean(READER_GLASS_LINKED, true) }.getOrDefault(true)

    private fun readUnlinkedGlass(context: Context, surface: UiGlassSurface): UiGlassSurfaceSettings {
        val prefs = context.defaultSharedPreferences
        fun strength(key: String): UiGlassBlurStrength? {
            val name = runCatching { prefs.getString(key, null) }.getOrNull()
            return UiGlassBlurStrength.entries.firstOrNull { it.name == name }
        }
        val opacity = runCatching { prefs.getInt(surfaceOpacityKey(surface), -1) }.getOrNull()
            ?.takeIf { it in 0..100 }
            ?: if (surface in readerSurfaces) readReaderGlassOpacity(context) else null
        return UiGlassSurfaceSettings(
            strength(surfaceStrengthKey(surface)) ?: strength(GLASS_BLUR) ?: UiGlassBlurStrength.LOW,
            opacity ?: 39
        )
    }

    /** This owner-aware entry is used by the actual home route and package preview.
     * No legacy global strength, reader link or navigation opacity feeds MAIN_TOP. */
    fun readMainTopGlassProfile(context: Context, customPackageSelected: Boolean): MainTopGlassProfile {
        val prefs = context.defaultSharedPreferences
        val rawBlur = runCatching { prefs.getString(surfaceStrengthKey(UiGlassSurface.MAIN_TOP), null) }.getOrNull()
        val rawOpacity = runCatching { prefs.getInt(surfaceOpacityKey(UiGlassSurface.MAIN_TOP), -1) }.getOrNull()
        val resolved = LegacyThemeAdapter.resolveMainTop(customPackageSelected, rawBlur, rawOpacity)
        return MainTopGlassProfile(UiGlassSurfaceSettings(
            UiGlassBlurStrength.valueOf(resolved.setting.strength.name), resolved.setting.opacityPercent
        ), resolved.explicit, resolved.legacyPackageCompatibility)
    }

    private fun contextualTopPackageSelected(context: Context): Boolean {
        val prefs = context.defaultSharedPreferences
        val isNight = when (runCatching { prefs.getString(PreferKey.themeMode, null) }.getOrNull()) {
            "1", "3" -> false
            "2" -> true
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        val selection = runCatching { prefs.getString(
            if (isNight) PreferKey.topBarPackageNight else PreferKey.topBarPackageDay, null
        ) }.getOrNull()
        return LegacyThemeAdapter.customTopPackageSelected(selection)
    }

    fun readGlassSurface(context: Context, surface: UiGlassSurface): UiGlassSurfaceSettings =
        if (surface == UiGlassSurface.MAIN_TOP) readMainTopGlassProfile(context, contextualTopPackageSelected(context)).settings
        else readUnlinkedGlass(context, if (surface in readerSurfaces && isReaderGlassLinked(context))
            UiGlassSurface.READER_TOP else surface)

    private fun SharedPreferences.Editor.putSurface(surface: UiGlassSurface, value: UiGlassSurfaceSettings) {
        putString(surfaceStrengthKey(surface), value.strength.name)
        putInt(surfaceOpacityKey(surface), value.opacityPercent.coerceIn(0, 100))
    }

    fun writeGlassSurface(context: Context, surface: UiGlassSurface, value: UiGlassSurfaceSettings) {
        context.defaultSharedPreferences.edit().apply {
            if (surface in readerSurfaces && isReaderGlassLinked(context)) readerSurfaces.forEach { putSurface(it, value) }
            else putSurface(surface, value)
        }.apply()
    }

    fun resetGlassSurface(context: Context, surface: UiGlassSurface) {
        context.defaultSharedPreferences.edit().apply {
            val targets = if (surface in readerSurfaces && isReaderGlassLinked(context)) readerSurfaces else setOf(surface)
            targets.forEach { remove(surfaceStrengthKey(it)); remove(surfaceOpacityKey(it)) }
        }.apply()
    }

    /** Link intentionally adopts the currently visible top value. Unlink
     * freezes that value in both slots, so no hidden stale bottom setting jumps in. */
    fun setReaderGlassLinked(context: Context, linked: Boolean) {
        if (isReaderGlassLinked(context) == linked) return
        val top = readGlassSurface(context, UiGlassSurface.READER_TOP)
        context.defaultSharedPreferences.edit().apply {
            putBoolean(READER_GLASS_LINKED, linked)
            readerSurfaces.forEach { putSurface(it, top) }
        }.apply()
    }

    val keys: Set<String> = setOf(ENGINE, COLOR_MODE, SEED_ARGB, PALETTE_STYLE, GLASS, FONT_SCALE)
    val paletteStyles: Set<String> = setOf("TONAL_SPOT", "NEUTRAL", "VIBRANT", "EXPRESSIVE")

    fun read(context: Context): UiDesignSettings {
        val prefs = context.defaultSharedPreferences
        // Do not copy the entire preferences map in legacy View color getters.
        return decode(mapOf(
            ENGINE to runCatching { prefs.getString(ENGINE, null) }.getOrNull(),
            COLOR_MODE to runCatching { prefs.getString(COLOR_MODE, null) }.getOrNull(),
            SEED_ARGB to runCatching { prefs.getInt(SEED_ARGB, UiDesignSettings().seedArgb) }.getOrNull(),
            PALETTE_STYLE to runCatching { prefs.getString(PALETTE_STYLE, null) }.getOrNull(),
            GLASS to runCatching { prefs.getBoolean(GLASS, true) }.getOrNull(),
            FONT_SCALE to runCatching { prefs.getInt(FONT_SCALE, 0) }.getOrNull(),
        ))
    }

    internal fun decode(values: Map<String, *>): UiDesignSettings = UiDesignSettings(
        engine = enumValues<UiDesignEngine>().firstOrNull { it.name == values[ENGINE] } ?: UiDesignEngine.MIUIX,
        colorMode = enumValues<UiDesignColorMode>().firstOrNull { it.name == values[COLOR_MODE] } ?: UiDesignColorMode.EXISTING,
        seedArgb = opaqueSeed(values[SEED_ARGB] as? Int ?: UiDesignSettings().seedArgb),
        paletteStyle = normalizedStyle(values[PALETTE_STYLE] as? String),
        glass = values[GLASS] as? Boolean ?: true,
        uiFontScale = normalizedFontScale(values[FONT_SCALE] as? Int ?: 0),
    )

    fun write(context: Context, settings: UiDesignSettings) {
        context.defaultSharedPreferences.edit()
            .putString(ENGINE, settings.engine.name)
            .putString(COLOR_MODE, settings.colorMode.name)
            .putInt(SEED_ARGB, opaqueSeed(settings.seedArgb))
            .putString(PALETTE_STYLE, normalizedStyle(settings.paletteStyle))
            .putBoolean(GLASS, settings.glass)
            .putInt(FONT_SCALE, normalizedFontScale(settings.uiFontScale))
            .apply()
    }

    internal fun normalizedFontScale(value: Int): Int = if (value == -1 || value in 8..16) value else 0

    internal fun opaqueSeed(value: Int): Int = value or 0xff000000.toInt()
    internal fun normalizedStyle(value: String?): String = value?.takeIf { it in paletteStyles } ?: "TONAL_SPOT"
}

/** Theme roots provide a single observed snapshot for every descendant. */
val LocalUiDesignSettings = staticCompositionLocalOf<UiDesignSettings?> { null }

@Composable
fun rememberUiDesignSettings(): UiDesignSettings = LocalUiDesignSettings.current ?: observeUiDesignSettings()

@Composable
private fun observeUiDesignSettings(): UiDesignSettings {
    val context = LocalContext.current
    var settings by remember(context) { mutableStateOf(UiDesignPreferences.read(context)) }
    DisposableEffect(context) {
        val prefs = context.defaultSharedPreferences
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in UiDesignPreferences.keys) settings = UiDesignPreferences.read(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings = UiDesignPreferences.read(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}


/** Lightweight per-renderer subscription, disposed with the active glass surface. */
@Composable
fun rememberUiGlassBlurStrength(): UiGlassBlurStrength {
    val context = LocalContext.current
    var strength by remember(context) { mutableStateOf(UiDesignPreferences.readGlassBlur(context)) }
    DisposableEffect(context) {
        val prefs = context.defaultSharedPreferences
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == UiDesignPreferences.GLASS_BLUR)
                strength = UiDesignPreferences.readGlassBlur(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        strength = UiDesignPreferences.readGlassBlur(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return strength
}

/** Independent subscription: no whole-theme recompose or opacity default migration. */
@Composable
fun rememberUiReaderGlassOpacity(): Int? {
    val context = LocalContext.current
    var opacity by remember(context) { mutableStateOf(UiDesignPreferences.readReaderGlassOpacity(context)) }
    DisposableEffect(context) {
        val prefs = context.defaultSharedPreferences
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == UiDesignPreferences.READER_GLASS_OPACITY)
                opacity = UiDesignPreferences.readReaderGlassOpacity(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        opacity = UiDesignPreferences.readReaderGlassOpacity(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return opacity
}

/** Local observation; adjust surface settings without recreating the theme roots. */
@Composable
fun rememberUiGlassSurface(surface: UiGlassSurface): UiGlassSurfaceSettings {
    val context = LocalContext.current
    var settings by remember(context, surface) {
        mutableStateOf(UiDesignPreferences.readGlassSurface(context, surface))
    }
    DisposableEffect(context, surface) {
        val prefs = context.defaultSharedPreferences
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in UiDesignPreferences.glassSurfaceKeys ||
                key == UiDesignPreferences.GLASS_BLUR || key == UiDesignPreferences.READER_GLASS_OPACITY ||
                (surface == UiGlassSurface.MAIN_TOP && key in setOf(
                    PreferKey.topBarPackageDay, PreferKey.topBarPackageNight, PreferKey.themeMode
                )))
                settings = UiDesignPreferences.readGlassSurface(context, surface)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings = UiDesignPreferences.readGlassSurface(context, surface)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}
