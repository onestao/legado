package io.legado.app.ui.widget.compose

import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import com.kyant.backdrop.Backdrop
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.BuildConfig
import kotlin.math.abs

/** A single optional, read-only consumer of an already recorded raw source.
 * Never owns an effect's capture geometry, a bitmap, or a new graphics layer.
 * Only the draw call may inspect [sampledThisPass]; it is not UI state.
 */
internal abstract class RawBackdropReader : Backdrop {
    final override val isCoordinatesDependent = true
    var sampledThisPass: Boolean = false
        private set
    private var drawing = false
    internal var lastSampleAvailable by mutableStateOf(false)
        private set
    internal var successfulDraws: Int = 0
        private set

    internal var lastSampleWindowBounds: IntRect? = null
        private set

    internal fun beginDraw() { sampledThisPass = false }

    internal var lastSuccessfulChromatic: Boolean? = null
        private set

    internal fun endDraw(appliedChromatic: Boolean?) {
        if (BuildConfig.DEBUG && sampledThisPass) lastSuccessfulChromatic = appliedChromatic
        if (lastSampleAvailable != sampledThisPass) lastSampleAvailable = sampledThisPass
    }

    final override fun DrawScope.drawBackdrop(
        density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        if (drawing) return
        sampledThisPass = false
        if (layerBlock != null || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
            coordinates?.isAttached != true || !validExtent(coordinates)) return
        val origin = unitWindowOrigin(coordinates) ?: return
        drawing = true
        try {
            sampledThisPass = sample(this, density, coordinates)
            if (BuildConfig.DEBUG && sampledThisPass) {
                successfulDraws++
                val left = origin.x.roundToInt()
                val top = origin.y.roundToInt()
                val right = left + coordinates.size.width
                val bottom = top + coordinates.size.height
                val old = lastSampleWindowBounds
                if (old == null || old.left != left || old.top != top ||
                    old.right != right || old.bottom != bottom)
                    lastSampleWindowBounds = IntRect(left, top, right, bottom)
            }
        } finally {
            drawing = false
        }
    }

    protected abstract fun sample(scope: DrawScope, density: Density, coordinates: LayoutCoordinates): Boolean

    companion object {
        internal fun validExtent(coordinates: LayoutCoordinates): Boolean =
            coordinates.size.width > 0 && coordinates.size.height > 0 &&
                coordinates.size.width.toLong() * coordinates.size.height <= 120_000L

        internal fun root(coordinates: LayoutCoordinates): LayoutCoordinates {
            var node = coordinates
            while (true) node = node.parentLayoutCoordinates ?: return node
        }

        /** Reject transforms rather than misalign the raw captured pixels. */
        internal fun unitWindowOrigin(coordinates: LayoutCoordinates): Offset? {
            if (!coordinates.isAttached) return null
            return runCatching {
                val p = coordinates.localToWindow(Offset.Zero)
                val x = coordinates.localToWindow(Offset(coordinates.size.width.toFloat(), 0f))
                val y = coordinates.localToWindow(Offset(0f, coordinates.size.height.toFloat()))
                p.takeIf {
                    p.x.isFinite() && p.y.isFinite() && x.x.isFinite() && x.y.isFinite() &&
                        y.x.isFinite() && y.y.isFinite() &&
                        abs(x.x - p.x - coordinates.size.width) <= .5f &&
                        abs(x.y - p.y) <= .5f &&
                        abs(y.y - p.y - coordinates.size.height) <= .5f &&
                        abs(y.x - p.x) <= .5f
                }
            }.getOrNull()
        }
    }
}

internal fun rawNativeBackdrop(host: StableLiquidGlassView, consumer: View): RawBackdropReader =
    object : RawBackdropReader() {
        override fun sample(scope: DrawScope, density: Density, coordinates: LayoutCoordinates): Boolean {
            val p = RawBackdropReader.unitWindowOrigin(coordinates) ?: return false
            return host.drawCachedRawBackdrop(scope.drawContext.canvas.nativeCanvas, consumer,
                p.x, p.y, coordinates.size.width, coordinates.size.height)
        }
    }
