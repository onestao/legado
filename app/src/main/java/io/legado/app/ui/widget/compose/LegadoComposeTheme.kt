package io.legado.app.ui.widget.compose

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.legado.app.base.AppContextWrapper
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.LocalUiDesignSettings
import io.legado.app.lib.theme.LocalThemeUiPalette
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiDesignColorSchemes
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.titleTypeface
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.uiTypeface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDarkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLightColorScheme

/** Preserve the chosen foreground whenever it meets readable contrast against its actual surface. */
internal fun readableForeground(background: Color, preferred: Color, minimum: Float = 4.5f): Color {
    val surface = if (background.alpha < 1f) background.compositeOver(Color.Black) else background
    fun contrast(foreground: Color): Float {
        val fg = foreground.compositeOver(surface).luminance()
        val bg = surface.luminance()
        return (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
    }
    if (contrast(preferred) >= minimum) return preferred
    return if (contrast(Color.White) >= contrast(Color.Black)) Color.White else Color.Black
}

private val LocalLegadoThemeInstalled = staticCompositionLocalOf { false }

@Composable
internal fun hasLegadoComposeTheme(): Boolean = LocalLegadoThemeInstalled.current

/** Common legacy window content needs one native theme root, not a second provider
 * when a modern host already installed the real theme (no movableContent). */
@Composable
internal fun EnsureLegadoComposeTheme(content: @Composable () -> Unit) {
    if (LocalLegadoThemeInstalled.current) content() else LegadoComposeTheme(content)
}

/** Both UI engines inherit the same color roles and existing user font choices. */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
fun LegadoComposeTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val settings = rememberUiDesignSettings()
    val palette = rememberThemeUiPalette()
    val platformDensity = LocalDensity.current
    // Explicit user override is UI-only; normal/system default uses the Android density
    // already configured by AppContextWrapper. Do not alter physical dp or reader paint.
    val resolvedUiFontScale = remember(context, settings.uiFontScale, palette.signature, configuration.fontScale) {
        AppContextWrapper.getFontScale(context)
    }
    // A reset must also work when this Activity was wrapped at an older override.
    // Keep deliberate scoped/local density when the Android context already matches
    // policy; never multiply fontScale in nested theme providers.
    val fontScale = if (settings.uiFontScale != 0 ||
        kotlin.math.abs(context.resources.configuration.fontScale - resolvedUiFontScale) > .001f)
        resolvedUiFontScale else platformDensity.fontScale
    val uiDensity = remember(platformDensity, fontScale) {
        if (fontScale == platformDensity.fontScale) platformDensity else Density(platformDensity.density, fontScale)
    }
    val night = AppConfig.isNightTheme
    val eInk = AppConfig.isEInkMode
    val bodyFamily = remember(context, palette.signature) { FontFamily(context.uiTypeface()) }
    val titleFamily = remember(context, palette.signature) { FontFamily(context.titleTypeface()) }
    val scheme = remember(context, configuration, settings, palette.signature, night, eInk) {
        context.uiDesignColorSchemeOrNull(settings, night, eInk) ?: run {
            // Existing themes still own every explicitly chosen legacy surface and foreground.
            // Complete only the missing native tonal roles from the same accent, rather
            // than accidentally inheriting the stock purple primary/secondary containers.
            val originalAccent = ThemeStore.originalAccentColor(context)
            val base = if (eInk) {
                if (night) darkColorScheme() else lightColorScheme()
            } else {
                UiDesignColorSchemes.seed(originalAccent, night, "TONAL_SPOT")
            }
            val background = Color(ThemeStore.originalBackgroundColor(context)).let { if (it.alpha == 1f) it else base.background }
            val materialEngine = settings.engine == UiDesignEngine.MATERIAL_EXPRESSIVE && !eInk
            val surface = if (materialEngine && !palette.hasCustomCardColor)
                neutralSettingSurface(background, .045f) else Color(palette.cardColor).compositeOver(background)
            val variant = if (materialEngine && !palette.hasCustomMutedColor)
                neutralSettingSurface(background, .075f) else Color(palette.mutedColor).compositeOver(surface)
            val preferred = Color(context.primaryTextColor)
            val onSurface = readableForeground(surface, preferred)
            val muted = readableForeground(variant, Color(context.secondaryTextColor))
            val accent = readableAccent(Color(originalAccent), surface, onSurface)
            base.copy(
                primary = accent, onPrimary = readableForeground(accent, Color.White),
                surfaceTint = if (eInk) base.surfaceTint else accent,
                background = background, onBackground = readableForeground(background, preferred),
                surface = surface, onSurface = onSurface,
                surfaceVariant = variant, onSurfaceVariant = muted,
                surfaceContainer = if (materialEngine && !palette.hasCustomMutedColor) variant else Color(palette.tabBackgroundColor),
                surfaceContainerLow = if (materialEngine) surface else Color(palette.cardColor),
                surfaceContainerHigh = Color(palette.searchFieldBackgroundColor),
                surfaceContainerHighest = Color(palette.searchFieldBackgroundColor),
                surfaceContainerLowest = background,
                outline = Color(palette.dividerColor), outlineVariant = Color(palette.dividerColor),
            )
        }
    }
    val miuixColors = remember(scheme, night) { scheme.toMiuixColors(night) }
    // TextStyles stores mutable snapshot state for individual styles. Observe the source
    // values as well as its identity; a parent theme may update the same instance in place.
    // Reuse the adapted styles when only the screen content changes.
    val sourceMiuixFonts = MiuixTheme.textStyles
    val sourceMiuixValues = listOf(
        sourceMiuixFonts.main, sourceMiuixFonts.paragraph, sourceMiuixFonts.body1,
        sourceMiuixFonts.body2, sourceMiuixFonts.button, sourceMiuixFonts.footnote1,
        sourceMiuixFonts.footnote2, sourceMiuixFonts.headline1, sourceMiuixFonts.headline2,
        sourceMiuixFonts.subtitle, sourceMiuixFonts.title1, sourceMiuixFonts.title2,
        sourceMiuixFonts.title3, sourceMiuixFonts.title4
    )
    val miuixFonts = remember(sourceMiuixFonts, sourceMiuixValues, bodyFamily, titleFamily) {
        sourceMiuixFonts.withUiFontFamilies(bodyFamily, titleFamily)
    }
    val sourceTypography = MaterialTheme.typography
    val typography = remember(sourceTypography, bodyFamily, titleFamily) {
        sourceTypography.withUiFontFamilies(bodyFamily, titleFamily)
    }
    // Keep ordinary composition under the selected native provider. Moving a wrapped
    // content lambda between theme roots is unnecessary for routine recomposition and
    // can enqueue additional movable-content insertions in nested ComposeView hosts.
    // A real engine switch rebuilds this provider subtree; external state remains owned
    // by the caller.
    CompositionLocalProvider(LocalUiDesignSettings provides settings, LocalThemeUiPalette provides palette,
        LocalDensity provides uiDensity, LocalLegadoThemeInstalled provides true) {
        MiuixTheme(colors = miuixColors, textStyles = miuixFonts, smoothRounding = !eInk) {
            if (settings.engine == UiDesignEngine.MATERIAL_EXPRESSIVE && !eInk) {
                // Match the reference's explicit native shape scale; legacy theme
                // dimensions must not replace standard Material component defaults.
                MaterialExpressiveTheme(colorScheme = scheme, typography = typography, shapes = Shapes(),
                    motionScheme = remember { MotionScheme.expressive() }) {
                    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = bodyFamily)) {
                        content()
                    }
                }
            } else {
                MaterialTheme(colorScheme = scheme, shapes = MaterialTheme.shapes, typography = typography) {
                    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = bodyFamily)) {
                        content()
                    }
                }
            }
        }
    }
}

/** Tone adjustment retains the hue of the user's accent instead of replacing it with a neutral text color. */
private fun readableAccent(accent: Color, background: Color, fallback: Color): Color {
    fun contrast(color: Color): Float {
        val fg = color.compositeOver(background).luminance()
        val bg = background.luminance()
        return (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
    }
    if (contrast(accent) >= 4.5f) return accent
    for (step in 1..10) {
        val mix = step / 10f
        val candidate = Color(
            red = accent.red + (fallback.red - accent.red) * mix,
            green = accent.green + (fallback.green - accent.green) * mix,
            blue = accent.blue + (fallback.blue - accent.blue) * mix
        )
        if (contrast(candidate) >= 4.5f) return candidate
    }
    return fallback
}

fun ComposeView.setLegadoContent(content: @Composable () -> Unit) {
    setContent { LegadoComposeTheme(content) }
}

private fun ColorScheme.toMiuixColors(night: Boolean): Colors {
    val base = if (night) miuixDarkColorScheme() else miuixLightColorScheme()
    return base.copy(
        primary = primary, onPrimary = onPrimary, primaryVariant = primary, onPrimaryVariant = onPrimary,
        primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
        secondary = secondary, onSecondary = onSecondary,
        secondaryVariant = secondaryContainer, onSecondaryVariant = onSecondaryContainer,
        secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
        secondaryContainerVariant = secondaryContainer, onSecondaryContainerVariant = onSecondaryContainer,
        tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
        tertiaryContainerVariant = tertiaryContainer,
        background = background, onBackground = onBackground, onBackgroundVariant = onSurfaceVariant,
        surface = surface, onSurface = onSurface, surfaceVariant = surfaceVariant,
        onSurfaceSecondary = onSurfaceVariant, onSurfaceVariantSummary = onSurfaceVariant,
        onSurfaceVariantActions = onSurfaceVariant,
        surfaceContainer = surfaceContainer, onSurfaceContainer = onSurface,
        onSurfaceContainerVariant = onSurfaceVariant, surfaceContainerHigh = surfaceContainerHigh,
        onSurfaceContainerHigh = onSurface, surfaceContainerHighest = surfaceContainerHighest,
        onSurfaceContainerHighest = onSurface, outline = outline, dividerLine = outlineVariant,
        error = error, onError = onError, errorContainer = errorContainer, onErrorContainer = onErrorContainer,
    )
}

private fun TextStyles.withUiFontFamilies(body: FontFamily, title: FontFamily): TextStyles = copy(
    main = main.copy(fontFamily = body), paragraph = paragraph.copy(fontFamily = body),
    body1 = body1.copy(fontFamily = body), body2 = body2.copy(fontFamily = body, fontSize = AppSettingDensity.SummarySize),
    button = button.copy(fontFamily = body), footnote1 = footnote1.copy(fontFamily = body),
    footnote2 = footnote2.copy(fontFamily = body), headline1 = headline1.copy(fontFamily = title, fontSize = AppSettingDensity.TitleSize),
    headline2 = headline2.copy(fontFamily = title), subtitle = subtitle.copy(fontFamily = title),
    title1 = title1.copy(fontFamily = title), title2 = title2.copy(fontFamily = title),
    title3 = title3.copy(fontFamily = title), title4 = title4.copy(fontFamily = title),
)

/** 把界面字体设为正文/标签默认，标题字体设为 display/headline/titleLarge。 */
private fun Typography.withUiFontFamilies(body: FontFamily, title: FontFamily): Typography = copy(
    displayLarge = displayLarge.copy(fontFamily = title),
    displayMedium = displayMedium.copy(fontFamily = title),
    displaySmall = displaySmall.copy(fontFamily = title),
    headlineLarge = headlineLarge.copy(fontFamily = title),
    headlineMedium = headlineMedium.copy(fontFamily = title),
    headlineSmall = headlineSmall.copy(fontFamily = title),
    titleLarge = titleLarge.copy(fontFamily = title),
    titleMedium = titleMedium.copy(fontFamily = body),
    titleSmall = titleSmall.copy(fontFamily = body),
    bodyLarge = bodyLarge.copy(fontFamily = body),
    bodyMedium = bodyMedium.copy(fontFamily = body),
    bodySmall = bodySmall.copy(fontFamily = body),
    labelLarge = labelLarge.copy(fontFamily = body),
    labelMedium = labelMedium.copy(fontFamily = body),
    labelSmall = labelSmall.copy(fontFamily = body)
)
