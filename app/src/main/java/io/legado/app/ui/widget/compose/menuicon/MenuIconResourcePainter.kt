package io.legado.app.ui.widget.compose.menuicon

import android.content.res.Resources
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import androidx.annotation.AnyRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Packaged named icons include real AdaptiveIconDrawable and StateListDrawable,
 * not all of which can be loaded by painterResource. Own one actual resource
 * instance per composable; draw the native Drawable into Compose's Canvas.
 * No ImageView, bitmap copy, extra cache or local user-file decoding.
 *
 * No animated packaged menu resources are currently admitted by this adapter.
 * A future animated resource needs an explicit lifetime-aware renderer rather
 * than pretending a static frame is animation.
 */
@Composable
internal fun rememberPackagedMenuIcon(
    @AnyRes resourceId: Int,
    enabled: Boolean = true,
    selected: Boolean = false,
): MenuIcon.Builtin? {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, resourceId, enabled, selected) {
        if (resourceId == 0) return@remember null
        val resource = try {
            ContextCompat.getDrawable(context, resourceId)
        } catch (_: Resources.NotFoundException) {
            null
        } ?: return@remember null
        if (resource is Animatable) return@remember null
        val drawable = resource.mutate()
        drawable.state = buildList {
            if (enabled) add(android.R.attr.state_enabled)
            if (selected) {
                add(android.R.attr.state_checked)
                add(android.R.attr.state_selected)
            }
        }.toIntArray()
        MenuIcon.Painted(PackagedMenuDrawablePainter(drawable), tintPolicy = BuiltinTint.Original)
    }
}

internal class PackagedMenuDrawablePainter(private val drawable: Drawable) : Painter() {
    override val intrinsicSize: Size
        get() = if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0)
            Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())
        else Size.Unspecified

    override fun DrawScope.onDraw() {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width <= 0 || height <= 0) return
        val bounds = Rect(drawable.bounds)
        try {
            drawable.setBounds(0, 0, width, height)
            drawIntoCanvas { drawable.draw(it.nativeCanvas) }
        } finally {
            drawable.bounds = bounds
        }
    }
}
