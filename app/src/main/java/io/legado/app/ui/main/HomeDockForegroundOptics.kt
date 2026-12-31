package io.legado.app.ui.main

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import io.legado.app.ui.widget.compose.RawBackdropReader
import io.legado.app.ui.widget.compose.safeBackdropTint
import kotlin.math.roundToInt

/**
 * One bounded local layer for the ACTUAL displayed home foreground. It is not
 * a screen recording, a hidden row, or a new page-source owner. Cache the
 * untransformed glyphs/labels and present this layer normally; the optical
 * consumer may read it again only inside the moving lens.
 */
internal data class HomeDockOpticsStats(
    val recordAttempts:Int,val recordings:Int,val sampleAttempts:Int,val samples:Int,
    val retainedGlyphPixels:Long,val peakSamplePixels:Long,
    val completedOpticalDraws:Int,val failedOpticalDraws:Int,
    val lastOpticalFrame: HomeDockOpticalFrame? = null
)

/** Actual successful sampled consumer footprint and original glyph positions
 * in window coordinates. Diagnostic only; no geometry/state input to renderer. */
internal data class HomeDockOpticalFrame(
    val lensWindowBounds: Rect,
    val glyphWindowBounds: Map<Int, Rect>,
    val chromatic: Boolean,
    val sampleOrdinal: Int
)

/** Read-only debug handle, never a capture or gesture owner. */
internal fun interface HomeDockOpticsProbe { fun snapshot():HomeDockOpticsStats }

internal class HomeDockForegroundRecording(private val layer: GraphicsLayer,
    private val trackPhysicalEvidence: Boolean = false):HomeDockOpticsProbe {
    private val gate=HomeDockMotionPolicy.GlyphCacheGate()
    private var coordinates: LayoutCoordinates? = null
    private data class CoordinateKey(val root:LayoutCoordinates,val extent:IntSize,val origin:Offset)
    private var coordinateKey:CoordinateKey?=null
    private var desiredContent:Any?=null
    private var originalIconIds = emptySet<Int>()
    private var badgeIds = emptySet<Int>()
    private var recordingActualGlyphs=false
    private val stockDrawnThisRecording=mutableSetOf<Int>()
    private var recordedStockFallbackIds=emptySet<Int>()
    fun stockFallbackDrawn(id:Int) {
        if(recordingActualGlyphs) stockDrawnThisRecording+=id
    }
    private data class GlyphPosition(val coordinates: LayoutCoordinates, val origin: Offset?, val size: IntSize)
    private val iconPositions = mutableMapOf<Int,GlyphPosition>()
    private val badgePositions = mutableMapOf<Int,GlyphPosition>()
    private fun position(target: MutableMap<Int,GlyphPosition>,id:Int,c:LayoutCoordinates) {
        val value = GlyphPosition(c,RawBackdropReader.unitWindowOrigin(c),c.size)
        if(target.put(id,value)!=value) revision++
    }
    internal fun iconPosition(id:Int,c:LayoutCoordinates) = position(iconPositions,id,c)
    internal fun badgePosition(id:Int,c:LayoutCoordinates) = position(badgePositions,id,c)
    private var revision by mutableIntStateOf(0)
    private var recordAttempts=0
    private var recordingCount=0
    private var sampleAttempts=0
    private var sampleCount=0
    private var peakSamplePixels=0L
    private var completedOpticalDraws=0
    private var failedOpticalDraws=0
    private var pendingOpticalBounds: Rect? = null
    private var pendingGlyphBounds: Map<Int, Rect> = emptyMap()
    private var lastOpticalFrame: HomeDockOpticalFrame? = null
    internal fun observeOpticalResult(success:Boolean, chromatic:Boolean?) {
        completedOpticalDraws++
        if(!success) failedOpticalDraws++
        lastOpticalFrame = if (success && chromatic != null) pendingOpticalBounds?.let {
            HomeDockOpticalFrame(it, pendingGlyphBounds, chromatic, sampleCount)
        } else null
        pendingOpticalBounds = null
        pendingGlyphBounds = emptyMap()
    }
    internal fun clearOpticalFrame() {
        lastOpticalFrame = null
        pendingOpticalBounds = null
        pendingGlyphBounds = emptyMap()
    }
    private fun recordedPixels():Long=gate.captured?.let { it.width.toLong()*it.height } ?: 0L
    override fun snapshot()=HomeDockOpticsStats(recordAttempts,recordingCount,sampleAttempts,sampleCount,
        recordedPixels(),peakSamplePixels,completedOpticalDraws,failedOpticalDraws,lastOpticalFrame)

    internal fun clear() {
        clearOpticalFrame()
        coordinates = null
        coordinateKey=null
        desiredContent=null
        iconPositions.clear(); badgePositions.clear()
        originalIconIds=emptySet(); badgeIds=emptySet()
        recordedStockFallbackIds=emptySet(); stockDrawnThisRecording.clear()
        gate.clear()
        revision++
    }

    @Composable
    internal fun modifier(contentKey: Any, live: Boolean = false, originalIconIds: Set<Int> = emptySet(), badgeIds: Set<Int> = emptySet()): Modifier {
        // Publish the composed key, not only the last completed display list.
        // An old layer must never be sampled while a changed row is pending.
        SideEffect { if(desiredContent!=contentKey || this.originalIconIds!=originalIconIds || this.badgeIds!=badgeIds) {
            desiredContent=contentKey
            this.originalIconIds=originalIconIds
            this.badgeIds=badgeIds
            revision++
        } }
        return Modifier.onGloballyPositioned {
            coordinates=it
            val origin=RawBackdropReader.unitWindowOrigin(it)
            val next=origin?.let { point -> CoordinateKey(RawBackdropReader.root(it),it.size,point) }
            if(coordinateKey!=next) { coordinateKey=next;revision++ }
        }
        .drawWithContent {
            val extent = IntSize(size.width.roundToInt(),size.height.roundToInt())
            // Software screenshots remain real foreground draws; they never
            // advertise new hardware-recorded material or erase a valid cache.
            if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
                !HomeDockMotionPolicy.glyphRecordingAllowed(extent.width,extent.height)) {
                drawContent()
                return@drawWithContent
            }
            val key = HomeDockMotionPolicy.GlyphKey(contentKey,extent.width,extent.height,layoutDirection.name)
            if (live || gate.needsRecord(key)) {
                recordAttempts++
                val previous = gate.captured
                stockDrawnThisRecording.clear()
                val good = runCatching {
                    recordingActualGlyphs=true
                    try { layer.record(size=extent) { this@drawWithContent.drawContent() } }
                    finally { recordingActualGlyphs=false }
                }.isSuccess && layer.size == extent
                recordedStockFallbackIds=if(good) stockDrawnThisRecording.toSet() else emptySet()
                gate.recordResult(key,good)
                if (good) recordingCount++
                if (!live || previous != gate.captured) revision++
            }
            if (gate.captured == key && layer.size == extent) drawLayer(layer) else drawContent()
        }
    }

    // A real current recording, never an initial false sample flag. Observe
    // one revision per actual content/extent change, not pressure/drag.
    internal fun hasCurrentRecording():Boolean {
        revision
        val source=coordinates?.takeIf { it.isAttached && coordinateKey!=null } ?: return false
        val key=gate.captured?.takeIf { it.content==desiredContent } ?: return false
        val extent=IntSize(key.width,key.height)
        return layer.size==extent && source.size==extent
    }

    // Window geometry is actual and untranslated/unscaled. The consumer may
    // protrude: transparent pixels outside the glyph recording are legitimate.
    private data class Plan(val offsetX: Float, val offsetY: Float)
    private fun plan(consumer: LayoutCoordinates): Plan? {
        revision // true content/geometry invalidates the local optical consumer
        val source = coordinates?.takeIf { it.isAttached } ?: return null
        val key = gate.captured?.takeIf { it.content==desiredContent } ?: return null
        val extent=IntSize(key.width,key.height)
        if (layer.size != extent || source.size != extent ||
            RawBackdropReader.root(source) !== RawBackdropReader.root(consumer) ||
            RawBackdropReader.unitWindowOrigin(source) == null ||
            RawBackdropReader.unitWindowOrigin(consumer) == null) return null
        val offset = runCatching { source.localPositionOf(consumer) }.getOrNull() ?: return null
        if (!offset.x.isFinite() || !offset.y.isFinite() ||
            offset.x >= key.width || offset.y >= key.height ||
            offset.x+consumer.size.width <= 0f || offset.y+consumer.size.height <= 0f) return null
        return Plan(offset.x,offset.y)
    }

    /** Actual custom glyph rectangle, excluding the independently positioned badge.
     * If any required layout source is not current, decline the optical pass rather
     * than tint a custom icon or blanket-disable stock accent. */
    private fun originalRegions(p: Plan): List<Rect>? {
        val actualExclusions=homeDockConservativeOriginalIds(originalIconIds,recordedStockFallbackIds)
        if(actualExclusions.isEmpty()) return emptyList()
        val source=coordinates ?: return null
        fun local(position: GlyphPosition?):Rect? {
            val child=position?.coordinates?.takeIf { it.isAttached } ?: return null
            if(RawBackdropReader.root(child)!==RawBackdropReader.root(source) ||
                RawBackdropReader.unitWindowOrigin(child)==null) return null
            return runCatching { source.localBoundingBoxOf(child,clipBounds=true).translate(Offset(-p.offsetX,-p.offsetY)) }
                .getOrNull()?.takeIf { !it.isEmpty }
        }
        return actualExclusions.flatMap { id ->
            val icon=local(iconPositions[id]) ?: return null
            val badge=if(id in badgeIds) local(badgePositions[id]) ?: return null else null
            subtractHomeDockRect(icon,badge)
        }
    }

    /** Composite page from the original route recording, then tint ONLY the
     * foreground alpha inside the lens. The temporary saveLayer is restricted
     * to this lens extent, never an additional retained foreground recording. */
    internal fun sample(scope: DrawScope, density: Density, consumer: LayoutCoordinates,
                        page: RawBackdropReader, tint: Color, glyphTint: Paint): Boolean {
        sampleAttempts++
        pendingOpticalBounds = null
        pendingGlyphBounds = emptyMap()
        val p = plan(consumer) ?: return false
        val original = originalRegions(p) ?: return false
        with(page) { with(scope) { drawBackdrop(density,consumer,null) } }
        if (!page.sampledThisPass) return false
        with(scope) {
            drawRect(tint)
            val bounds=Rect(0f,0f,consumer.size.width.toFloat(),consumer.size.height.toFloat())
            clipRect(0f,0f,bounds.right,bounds.bottom) {
                val canvas=drawContext.canvas
                // One bounded tinted pass, excluding only actual successful
                // custom icon areas. Reuse that same recorded display list
                // unfiltered inside those disjoint regions; no new bitmap/layer.
                canvas.save()
                try {
                    original.forEach { canvas.clipRect(it,ClipOp.Difference) }
                    canvas.saveLayer(bounds,glyphTint)
                    try { translate(left=-p.offsetX,top=-p.offsetY) { drawLayer(layer) } }
                    finally { canvas.restore() }
                } finally { canvas.restore() }
                original.forEach { region ->
                    clipRect(region.left,region.top,region.right,region.bottom) {
                        translate(left=-p.offsetX,top=-p.offsetY) { drawLayer(layer) }
                    }
                }
            }
        }
        // The physical consumer location is read from the actual draw
        // coordinates, not the nominal menu slot or a guessed press offset.
        // Only a successfully rendered RuntimeShader later seals this frame.
        if (trackPhysicalEvidence) {
            pendingOpticalBounds = RawBackdropReader.unitWindowOrigin(consumer)?.let { origin ->
                Rect(origin.x, origin.y, origin.x + consumer.size.width, origin.y + consumer.size.height)
            }
            pendingGlyphBounds = iconPositions.mapNotNull { (id, position) ->
                val actual = position.coordinates.takeIf { it.isAttached } ?: return@mapNotNull null
                if (RawBackdropReader.root(actual) !== RawBackdropReader.root(consumer)) return@mapNotNull null
                val origin = RawBackdropReader.unitWindowOrigin(actual) ?: return@mapNotNull null
                id to Rect(origin.x, origin.y, origin.x + actual.size.width, origin.y + actual.size.height)
            }.toMap()
        }
        sampleCount++
        peakSamplePixels=maxOf(peakSamplePixels,consumer.size.width.toLong()*consumer.size.height)
        return true
    }
}

/** Never trust a delayed success/error callback to classify pixels already
 * drawn. Candidate mask persists until a terminal stock draw in THIS record. */
internal fun homeDockConservativeOriginalIds(candidates:Set<Int>,sameRecordStock:Set<Int>):Set<Int> =
    candidates - sameRecordStock

/** Subtract the actual badge extent without touching labels or neighbour slots. */
internal fun subtractHomeDockRect(icon: Rect, badge: Rect?): List<Rect> {
    if(badge==null || !icon.overlaps(badge)) return listOf(icon)
    val b=icon.intersect(badge)
    return listOf(Rect(icon.left,icon.top,icon.right,b.top),
        Rect(icon.left,b.bottom,icon.right,icon.bottom),
        Rect(icon.left,b.top,b.left,b.bottom),
        Rect(b.right,b.top,icon.right,b.bottom)).filter { !it.isEmpty }
}

@Composable
internal fun rememberHomeDockForegroundRecording(trackPhysicalEvidence: Boolean = false): HomeDockForegroundRecording {
    val layer=rememberGraphicsLayer()
    val recording=remember(layer, trackPhysicalEvidence) { HomeDockForegroundRecording(layer, trackPhysicalEvidence) }
    DisposableEffect(recording) { onDispose { recording.clear() } }
    return recording
}

@Composable
internal fun rememberHomeDockOpticalReader(page: RawBackdropReader?,
    recording: HomeDockForegroundRecording?, surface: Color, accent: Color,
    ink: Color, inactive: Color, requestedTint: Float): RawBackdropReader? {
    if (page == null || recording == null || Build.VERSION.SDK_INT < 33) return null
    val tint=remember(surface,accent,ink,inactive,requestedTint) {
        safeBackdropTint(surface,listOf(accent,ink),requestedTint,listOf(accent,inactive))
    } ?: return null
    return remember(page,recording,tint,accent,ink) {
        // Map neutral foreground to the selected theme accent while anchoring
        // the opposite polarity (badge/text contrast); preserve alpha. Custom
        // icon colors outside the lens are never changed.
        val values=HomeDockMotionPolicy.glyphTintMatrix(
            floatArrayOf(ink.red,ink.green,ink.blue),
            floatArrayOf(accent.red,accent.green,accent.blue),ink.luminance()>.5f)
        val paint=Paint().apply { colorFilter=ColorFilter.colorMatrix(ColorMatrix(values)) }
        object:RawBackdropReader() {
            override fun sample(scope: DrawScope,density: Density,coordinates: LayoutCoordinates): Boolean =
                recording.sample(scope,density,coordinates,page,tint,paint)
        }
    }
}

/**
 * Actual optical shader over the page+local glyph sample. Unlike a base
 * material the safe fallback is TRANSPARENT: the ordinary pill and the live
 * original row are already underneath, so no failed pass can cover icons.
 */
private class HomeDockEffectPass { var chromaticApplied: Boolean?=null }

@Composable
internal fun Modifier.homeDockOpticalOverlay(reader: RawBackdropReader,
    shape: Shape, pressure: () -> Float, lightAngle: () -> Float, depthDp: Float, chromatic: Boolean,
    onOpticalResult: (Boolean, Boolean?)->Unit): Modifier {
    var hardware by remember(reader) { mutableStateOf(true) }
    fun currentPressure()=pressure().takeIf(Float::isFinite)?.coerceIn(0f,1f) ?: 0f
    val depth=depthDp.takeIf(Float::isFinite)?.coerceIn(0f,14f) ?: 0f
    val pass=remember(reader) { HomeDockEffectPass() }
    return drawWithContent {
        val actual=drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (hardware!=actual) hardware=actual
        // Local shader reads motion during effect evaluation/draw; the
        // foreground content key and route source revision never read motion.
        drawContent()
    }.drawBackdrop(backdrop=reader,shape={shape},
        effects={
            pass.chromaticApplied=null
            if(hardware){
                val p=currentPressure()
                lens((depth*(.30f+.70f*p)).dp.toPx(),(depth*(.42f+.98f*p)).dp.toPx(),
                    chromaticAberration=chromatic)
                if(renderEffect!=null) pass.chromaticApplied=chromatic
            }
        },
        highlight={
            if(hardware && reader.lastSampleAvailable) Highlight.Default.copy(
                alpha=.18f+.82f*currentPressure(),
                style=HighlightStyle.Default(angle=lightAngle().takeIf(Float::isFinite) ?: 45f)) else null
        },
        shadow=null,innerShadow=null,
        onDrawBehind={reader.beginDraw()},
        // No bare, undistorted tinted snapshot may be counted as the
        // real optical mask: require the actual RuntimeShader RenderEffect.
        onDrawBackdrop={drawSource->if(hardware && pass.chromaticApplied!=null)drawSource()},
        // The source tint is applied BEFORE glyphs and shader; do not put a
        // second opaque tint over the distorted text/icons.
        onDrawSurface={
            val success=reader.sampledThisPass && pass.chromaticApplied!=null
            reader.endDraw(if(success)pass.chromaticApplied else null)
            // This is an actual completed effect draw. Initial false, waiting
            // for a layer, or composition alone cannot trip the circuit.
            onOpticalResult(success, if (success) pass.chromaticApplied else null)
        })
}
