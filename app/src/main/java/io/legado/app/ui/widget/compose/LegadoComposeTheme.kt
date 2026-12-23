package io.legado.app.ui.widget.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.lib.theme.titleTypeface
import io.legado.app.lib.theme.uiTypeface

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

/** Compose does not inherit its Material3 colors from the XML Activity theme automatically. */
@Composable
fun LegadoComposeTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val style = rememberAppDialogStyle()
    val fallback = if (night) Color(0xff121212) else Color.White
    val background = Color(context.bottomBackground).compositeOver(fallback)
    val surface = style.surface.compositeOver(background)
    val variant = style.fieldSurface.compositeOver(surface)
    val onBackground = readableForeground(background, style.primaryText)
    val onSurface = readableForeground(surface, style.primaryText)
    val onVariant = readableForeground(variant, style.secondaryText)
    val primary = readableAccent(style.accent, surface, onSurface)
    val error = readableAccent(style.danger, surface, onSurface)
    val inverse = if (night) Color(0xffeeeeee) else Color(0xff303030)
    val outline = readableForeground(surface, style.stroke, 3f)
    val colors = if (night) darkColorScheme(
        primary = primary, onPrimary = readableForeground(primary, style.onAccent),
        primaryContainer = variant, onPrimaryContainer = onVariant,
        secondary = primary, onSecondary = readableForeground(primary, style.onAccent),
        secondaryContainer = variant, onSecondaryContainer = onVariant,
        tertiary = primary, onTertiary = readableForeground(primary, style.onAccent),
        tertiaryContainer = variant, onTertiaryContainer = onVariant,
        background = background, onBackground = onBackground,
        surface = surface, onSurface = onSurface,
        surfaceDim = surface, surfaceBright = surface,
        surfaceContainerLowest = surface, surfaceContainerLow = surface, surfaceContainer = surface,
        surfaceContainerHigh = surface, surfaceContainerHighest = surface,
        surfaceVariant = variant, onSurfaceVariant = onVariant,
        inverseSurface = inverse, inverseOnSurface = readableForeground(inverse, onBackground),
        inversePrimary = readableAccent(style.accent, inverse, readableForeground(inverse, onBackground)),
        error = error, onError = readableForeground(error, Color.White),
        errorContainer = variant, onErrorContainer = onVariant,
        outline = outline, outlineVariant = outline,
        surfaceTint = Color.Transparent
    ) else lightColorScheme(
        primary = primary, onPrimary = readableForeground(primary, style.onAccent),
        primaryContainer = variant, onPrimaryContainer = onVariant,
        secondary = primary, onSecondary = readableForeground(primary, style.onAccent),
        secondaryContainer = variant, onSecondaryContainer = onVariant,
        tertiary = primary, onTertiary = readableForeground(primary, style.onAccent),
        tertiaryContainer = variant, onTertiaryContainer = onVariant,
        background = background, onBackground = onBackground,
        surface = surface, onSurface = onSurface,
        surfaceDim = surface, surfaceBright = surface,
        surfaceContainerLowest = surface, surfaceContainerLow = surface, surfaceContainer = surface,
        surfaceContainerHigh = surface, surfaceContainerHighest = surface,
        surfaceVariant = variant, onSurfaceVariant = onVariant,
        inverseSurface = inverse, inverseOnSurface = readableForeground(inverse, onBackground),
        inversePrimary = readableAccent(style.accent, inverse, readableForeground(inverse, onBackground)),
        error = error, onError = readableForeground(error, Color.White),
        errorContainer = variant, onErrorContainer = onVariant,
        outline = outline, outlineVariant = outline,
        surfaceTint = Color.Transparent
    )
    val themeSignature = rememberThemeUiPalette().signature
    val bodyFamily = remember(context, themeSignature) { FontFamily(context.uiTypeface()) }
    val titleFamily = remember(context, themeSignature) { FontFamily(context.titleTypeface()) }
    MaterialTheme(
        colorScheme = colors,
        shapes = MaterialTheme.shapes,
        typography = MaterialTheme.typography.withUiFontFamilies(bodyFamily, titleFamily)
    ) {
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = bodyFamily)) {
            content()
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
