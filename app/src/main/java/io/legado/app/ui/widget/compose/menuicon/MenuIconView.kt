package io.legado.app.ui.widget.compose.menuicon

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import android.graphics.drawable.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.size.Scale
import coil3.size.Precision

internal enum class MenuIconResultPhase { Loading, StaticSuccess, AnimatedSuccess, Error, Disposed }
internal data class MenuIconResultState(val requestKey: String, val phase: MenuIconResultPhase, val warm: Boolean = false)

/**
 * The one image surface for menu icons. The caller owns meaningful semantics,
 * selection, badge, touch target and interactions. These fixed constraints are
 * the visual icon size, not the owner row/button dimensions.
 *
 * Builtins draw a Compose painter directly. Only Local uses our dedicated
 * Coil loader, never the app/global loader or a new bitmap cache. Loading,
 * error and success occupy the same size and do not animate the transition.
 */
@Composable
internal fun MenuIconView(
    icon: MenuIcon,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 24.dp,
    colors: MenuIconColors = MenuIconColors(
        normal = MaterialTheme.colorScheme.onSurfaceVariant,
        selected = MaterialTheme.colorScheme.primary,
    ),
    widthDp: Dp = size,
    heightDp: Dp = size,
    scale: MenuIconScale = MenuIconScale.Fit,
    onResultChanged: ((MenuIconResultState) -> Unit)? = null,
) {
    val width = requireMenuIconSize(widthDp)
    val height = requireMenuIconSize(heightDp)
    val visualModifier = modifier.requiredSize(width = width, height = height)
    val contentScale = when (scale) {
        MenuIconScale.Fit -> ContentScale.Fit
        MenuIconScale.Inside -> ContentScale.Inside
        MenuIconScale.Crop -> ContentScale.Crop
    }
    val alpha = colors.alpha(enabled)
    when (icon) {
        is MenuIcon.Builtin -> {
            val painter = builtinPainter(icon, selected)
            val tint = colors.themeTint(icon.tintPolicy, selected)
            Image(
                painter = painter,
                contentDescription = null,
                modifier = visualModifier,
                contentScale = contentScale,
                alpha = alpha,
                colorFilter = tint?.let { ColorFilter.tint(it) },
            )
        }

        is MenuIcon.Local -> {
            val context = LocalContext.current
            val pixels = menuIconTargetPixels(width, height, LocalDensity.current.density)
            val decodeScale = if (scale.decodeFills) Scale.FILL else Scale.FIT
            // Static pixel decoders use INEXACT to avoid upscaling for Inside.
            // SVG/animated source behaviour still requires actual decoder QA.
            val precision = if (scale.decodeExact) Precision.EXACT else Precision.INEXACT
            val loader = remember(context) { MenuIconDependencies.get(context) }
            val request = remember(context, icon.asset, pixels, decodeScale, precision) {
                menuIconRequest(context, icon.asset, pixels.width, pixels.height, decodeScale, precision)
            }
            val fallbackPainter = builtinPainter(icon.fallback, selected)
            val tint = colors.themeTint(icon.fallback.tintPolicy, selected)
            val fallback = remember(fallbackPainter, tint) {
                if (tint == null) fallbackPainter
                else TintedBuiltinPainter(fallbackPainter, ColorFilter.tint(tint))
            }

            // Coil's exact memory key, only already-decoded static BitmapImage.
            // The shared cache owns pixels (no copy/extra bitmap cache/recycle).
            // Do not turn an animated or other Drawable-backed image into a
            // thumbnail, and never use another revision or extent's fallback.
            val memoryKey = remember(icon.asset, pixels, decodeScale, precision) {
                MemoryCache.Key(menuIconMemoryKey(icon.asset, pixels.width, pixels.height, decodeScale, precision))
            }
            val warmPainter = remember(loader, memoryKey) {
                (loader.memoryCache?.get(memoryKey)?.image as? BitmapImage)?.let {
                    BitmapPainter(it.bitmap.asImageBitmap())
                }
            }

            // Optional owner-only invalidation for recorded foregrounds. Warm cache
            // already draws the same static pixels, so success is not a second generation.
            val currentCallback by rememberUpdatedState(onResultChanged)
            var phase by remember(memoryKey) { mutableStateOf(
                if (warmPainter != null) MenuIconResultPhase.StaticSuccess else MenuIconResultPhase.Loading) }
            if (onResultChanged != null) {
                LaunchedEffect(memoryKey,phase) { currentCallback?.invoke(MenuIconResultState(memoryKey.key,phase,warmPainter != null && phase == MenuIconResultPhase.StaticSuccess)) }
                DisposableEffect(memoryKey) {
                    onDispose { currentCallback?.invoke(MenuIconResultState(memoryKey.key,MenuIconResultPhase.Disposed)) }
                }
            }

            AsyncImage(
                model = request,
                imageLoader = loader,
                contentDescription = null,
                modifier = visualModifier,
                placeholder = warmPainter ?: fallback,
                error = fallback,
                fallback = fallback,
                contentScale = contentScale,
                alpha = alpha,
                colorFilter = null,
                onLoading = if (onResultChanged == null) null else { _ ->
                    if (warmPainter == null) phase = MenuIconResultPhase.Loading
                },
                onSuccess = if (onResultChanged == null) null else { state ->
                    val image = state.result.image
                    phase = if (image is DrawableImage && image.drawable is Animatable)
                        MenuIconResultPhase.AnimatedSuccess else MenuIconResultPhase.StaticSuccess
                },
                onError = if (onResultChanged == null) null else { _ -> phase = MenuIconResultPhase.Error },
            )
        }
    }
}

@Composable
private fun builtinPainter(icon: MenuIcon.Builtin, selected: Boolean): Painter = when (icon) {
    is MenuIcon.Vector -> rememberVectorPainter(icon.glyph(selected))
    is MenuIcon.Painted -> icon.glyph(selected)
}

/** Only the local asset's built-in placeholder/error receives theme tint.
 * Successful user images and static warm placeholders keep their own colours.
 * This delegates painter drawing; it neither rasterizes nor copies pixels. */
private class TintedBuiltinPainter(
    private val delegate: Painter,
    private val tint: ColorFilter,
) : Painter() {
    override val intrinsicSize: Size get() = delegate.intrinsicSize

    override fun DrawScope.onDraw() {
        val extent = size
        with(delegate) { draw(size = extent, colorFilter = tint) }
    }
}
