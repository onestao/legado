package io.legado.app.ui.book.read

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import io.legado.app.BuildConfig
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.compose.RawBackdropReader
import io.legado.app.ui.widget.compose.rawInteractiveLens
import io.legado.app.ui.widget.compose.safeBackdropTint
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.LegadoBackdropRegion
import io.legado.app.ui.widget.compose.rememberLegadoBackdrop
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Only a real bottom-spanning dock may expose the source beneath its
 * material. A side-by-side/ambiguous control column retains the old scrim,
 * because the neighboring reader text still needs its original background. */
internal data class PlayerDockScrimRegion(val leftPx:Int,val topPx:Int,val sourceWidth:Int,
    val sourceHeight:Int,val dockWidth:Int,val dockHeight:Int) {
    companion object {
        fun from(sourceWidth:Int,sourceHeight:Int,left:Int,top:Int,width:Int,height:Int):PlayerDockScrimRegion? {
            if(sourceWidth<=0||sourceHeight<=0||width<=0||height<=0||left<0||top<=0||
                left.toLong()+width>sourceWidth||top.toLong()+height>sourceHeight)return null
            if(width.toLong()*100<sourceWidth.toLong()*75||
                (sourceHeight-top-height).toLong()*100>sourceHeight.toLong()*20)return null
            return PlayerDockScrimRegion(left,top,sourceWidth,sourceHeight,width,height)
        }
    }
    /** Original scrim unchanged above measured top, transition within dock. */
    fun transition(fadePx:Float):Pair<Float,Float> {
        val length=fadePx.coerceAtLeast(1f).coerceAtMost(dockHeight*.5f)
        return topPx.toFloat()/sourceHeight to (topPx+length)/sourceHeight
    }
}

/** Layout callbacks, no second source/consumer, no clock or animation input.
 * Pixel-rounded equality prevents unrelated layout or playback updates from
 * re-recording the same background geometry. */
internal class PlayerDockGeometry {
    private var source:LayoutCoordinates?=null
    private var dock:LayoutCoordinates?=null
    var region by mutableStateOf<PlayerDockScrimRegion?>(null)
        private set
    private val sourceTracking=Modifier.onGloballyPositioned{source=it;update()}
    private val dockTracking=Modifier.onGloballyPositioned{dock=it;update()}
    fun sourceModifier():Modifier=sourceTracking
    fun dockModifier():Modifier=dockTracking
    private fun update(){
        val src=source
        val dst=dock
        val next=if(src?.isAttached==true&&dst?.isAttached==true)runCatching{
            val start=src.localPositionOf(dst,Offset.Zero)
            val end=src.localPositionOf(dst,Offset(dst.size.width.toFloat(),dst.size.height.toFloat()))
            if(!start.x.isFinite()||!start.y.isFinite()||!end.x.isFinite()||!end.y.isFinite()||
                kotlin.math.abs(end.x-start.x-dst.size.width)>.5f||
                kotlin.math.abs(end.y-start.y-dst.size.height)>.5f)null
            else PlayerDockScrimRegion.from(src.size.width,src.size.height,start.x.roundToInt(),
                start.y.roundToInt(),dst.size.width,dst.size.height)
        }.getOrNull()else null
        if(next!=region)region=next
    }
}

/** Pure presentation input: no TTS, media service, cue, queue, or clock. */
internal data class PlayerAtmosphereInput(
    val coverUrl: String?, val sourceOrigin: String?, val coverForcePath: Boolean,
    val foregroundActive: Boolean, val playing: Boolean
)

internal data class PlayerCoverIdentity(
    val name: String, val author: String, val path: String?, val sourceOrigin: String?,
    val forcePath: Boolean, val allowNameOverlay: Boolean?
)

internal data class PlayerFeatureAction(
    val tag: String, val icon: Int, val text: String, val selected: Boolean,
    val selectedIcon: Int = icon, val enabled: Boolean = true, val onClick: () -> Unit
)

/** No overlay/card/background: the existing full-bleed atmosphere remains visible. */
@Composable
internal fun SharedPlayerHeaderFrame(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

/** Actual requested optical route per handle. The player may have multiple
 * visible consumers of one base; each is independently gated and budgeted. */
internal enum class PlayerBackdropOwner { NONE, DOCK, SHEET, MODAL }

internal val PlayerBackdropOwnerKey = SemanticsPropertyKey<String>("PlayerBackdropOwner")

internal data class PlayerBackdropRegionReceipt(
    val budgetPixels: Int, val recordedPixels: Int, val currentStatic: Boolean,
    val captureCount: Int, val sourceState: String,
    val featherReservedPixels: Int, val featherDrawnPixels: Int)
internal val PlayerBackdropRegionsKey =
    SemanticsPropertyKey<() -> List<PlayerBackdropRegionReceipt>>("PlayerBackdropRegions")

internal fun Modifier.playerBackdropRegions(backdrops: List<LegadoBackdrop>): Modifier =
    if (BuildConfig.DEBUG) semantics {
        this[PlayerBackdropRegionsKey] = {
            backdrops.map { handle ->
                val size = handle.recordedPlan?.recorded
                PlayerBackdropRegionReceipt(handle.capturePixelBudget,
                    size?.let { it.width * it.height } ?: 0,
                    handle.isCurrentStaticCaptureForTest(), handle.captureCount, handle.captureStateForTest(),
                    handle.leadingFeatherReservedPixels, handle.leadingFeatherDrawnPixels)
            }
        }
    } else this

internal fun Modifier.playerBackdropOwner(owner: PlayerBackdropOwner): Modifier =
    semantics { this[PlayerBackdropOwnerKey] = owner.name }

/** One consumer per handle. A shared base can serve several independently
 * bounded handles; the key retires an inactive handle and deferred capture. */
@Composable
internal fun rememberPlayerBackdrop(owner: PlayerBackdropOwner, readerOpacityPercent: Int? = null,
    strengthOverride: UiGlassBlurStrength? = null, budgetDivisor: Int = 1,
    leadingFeatherDp: Float = 0f): LegadoBackdrop? =
    // 100 means no acquisition, not a hidden glass layer behind an opaque tint.
    // Leaving this branch retires the actual handle and its pending capture.
    if (owner == PlayerBackdropOwner.NONE || readerOpacityPercent == 100) null else key(owner) {
        rememberLegadoBackdrop(allowBoundedStripCapture = true,
            captureRegion = if (owner == PlayerBackdropOwner.DOCK) LegadoBackdropRegion.BOTTOM
            else LegadoBackdropRegion.CENTER, strengthOverride = strengthOverride, budgetDivisor = budgetDivisor,
            leadingFeatherDp = leadingFeatherDp, stableSharedBudget = true)
    }

/** Debug-only, fixed-geometry chromatic A/B. No app preference or release
 * setting; instrumentation resets the override in finally. Only the local
 * material reads this State, never the source version or canonical recorder. */
internal object PlayerLensDeviceProbe {
    private val chromaticOverride = if (BuildConfig.DEBUG) mutableStateOf<Boolean?>(null) else null
    internal fun setChromatic(value: Boolean?) {
        check(BuildConfig.DEBUG)
        chromaticOverride?.value = value
    }
    internal fun chromatic(default: Boolean): Boolean = chromaticOverride?.value ?: default
}

internal data class PlayerLensDeviceSnapshot(
    val canonicalCaptures: Int,
    val localDraws: Int,
    val sampleAvailable: Boolean,
    val sampleWindowBounds: IntRect?,
    val actualChromatic: Boolean?,
    val materialTintAlpha:Float?,
    val materialFillArgb:Int,
    val materialInkArgb:Int,
    val ordinaryFillArgb:Int,
    val ordinaryInkArgb:Int,
    val pressure:Float,
    val lightAngle:Float,
    val sourceCurrentStatic:Boolean,
    val sourceCaptureState:String
)

internal val PlayerLensDiagnosticsKey = SemanticsPropertyKey<() -> PlayerLensDeviceSnapshot>("PlayerLensDiagnostics")

// Debug-only source identity: never expose the actual path or URI.
internal val PlayerCoverFallbackRequestedKey = SemanticsPropertyKey<Boolean>("PlayerCoverFallbackRequested")

/** Direct-touch combinedClickable cancels on consumption/out-of-bounds, but
 * does not itself cancel an in-bounds long press when travel exceeds slop.
 * Arbitrate only the long-press-capable transport's physical gesture before
 * its native Main-pass detector. Final-pass glass observers still see motion.
 * No DOWN is consumed; click/long-click/keyboard/accessibility remain native. */
internal fun Modifier.cancelTransportDrag(enabled:Boolean):Modifier =
    if(!enabled)this else pointerInput(Unit) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            val slop=viewConfiguration.touchSlop
            var cancelled=false
            while(true){
                val event=awaitPointerEvent(PointerEventPass.Initial)
                val tracked=event.changes.firstOrNull{it.id==down.id}
                if(tracked==null||event.changes.count{it.pressed}>1||
                    (tracked.position-down.position).getDistance()>slop||
                    tracked.position.x<0f||tracked.position.x>=size.width||
                    tracked.position.y<0f||tracked.position.y>=size.height)cancelled=true
                if(cancelled)event.changes.forEach{it.consume()}
                if(event.changes.none{it.pressed})break
            }
        }
    }

/** The native button keeps its original click/long-click/semantics/ripple. The
 * sole optional optical sibling reads its already-recorded dock sample, never
 * registers a second geometry or records another source. Final-pass pressure
 * observes (never consumes) the actual button input, including cancellation. */
@Composable
internal fun PlayerPrimaryOptic(
    size: Dp, shape: Shape, fill: Color, ink: Color, colors: PlayerColors,
    backdrop: LegadoBackdrop?, enabled: Boolean, exposedDock:Boolean = false,
    glassFill:Color=fill,glassInk:Color=ink,glassTintAlpha:Float=.35f,
    readerOpacityPercent: Int? = null,
    realTextSource: Boolean = false,
    content: @Composable BoxScope.(Color, Color, Modifier) -> Unit
) {
    val sourceBounds=if(backdrop!=null)remember(colors,exposedDock,realTextSource){
        if (realTextSource) listOf(Color.Black, Color.White)
        else playerAtmosphereSourceBounds(colors,exposedDock=exposedDock)
    }else emptyList()
    val tint=if(enabled&&backdrop!=null&&android.os.Build.VERSION.SDK_INT>=33)
        remember(glassFill,glassInk,glassTintAlpha,sourceBounds,readerOpacityPercent) {
            safeBackdropTint(glassFill,emptyList(),glassTintAlpha,listOf(glassInk),sourceBounds,readerOpacityPercent)
        }else null
    val reader: RawBackdropReader? = if(tint!=null)backdrop?.rawSubregionReader()else null
    val animate = readerMotionEnabled(LocalContext.current, reader != null)
    var pressed by remember(reader) { mutableStateOf(false) }
    val pressure by animateFloatAsState(if (animate && pressed) 1f else 0f,
        animationSpec = readerEffectsMotion(animate), label = "playerLocalLensPressure")
    val pressureObserver = if (reader != null && animate) Modifier.pointerInput(reader) {
        try {
            awaitPointerEventScope {
                var cancelled = false
                while (true) {
                    val changes = awaitPointerEvent(PointerEventPass.Final).changes
                    val pointer = changes.singleOrNull()
                    val active = changes.any { it.pressed }
                    if (!active) {
                        pressed = false
                        cancelled = false
                    } else {
                        if (pointer == null || !pointer.pressed ||
                            pointer.position.x < 0f || pointer.position.x >= this.size.width ||
                            pointer.position.y < 0f || pointer.position.y >= this.size.height) cancelled = true
                        pressed = !cancelled
                    }
                }
            }
        } finally {
            pressed = false
        }
    } else Modifier
    val diagnostic = if (BuildConfig.DEBUG && reader != null && backdrop != null) {
        // Same actual tint solver used by rawInteractiveLens; only debug builds
        // expose the chosen alpha/ink and real current pressure/direction.
        Modifier.semantics { this[PlayerLensDiagnosticsKey] = {
            PlayerLensDeviceSnapshot(backdrop.captureCount,reader.successfulDraws,
                reader.lastSampleAvailable,reader.lastSampleWindowBounds,reader.lastSuccessfulChromatic,
                tint?.alpha,glassFill.toArgb(),glassInk.toArgb(),fill.toArgb(),ink.toArgb(),
                pressure,if(animate)backdrop.lightDirection else 45f,
                backdrop.isCurrentStaticCaptureForTest(),backdrop.captureStateForTest())
        } }
    } else Modifier
    Box(Modifier.size(size).then(pressureObserver), contentAlignment = Alignment.Center) {
        if (reader != null && backdrop != null) {
            val lensDp = backdrop.strength.lensDp
            val chromatic = PlayerLensDeviceProbe.chromatic(backdrop.strength != UiGlassBlurStrength.LOW)
            // Known source is identical to the canonical dock's real atmosphere.
            // If contrast or coverage is insufficient the shared helper draws
            // the original opaque fill, never an invented decorative rim.
            Box(Modifier.matchParentSize().rawInteractiveLens(
                reader, shape, glassFill,
                controlForegrounds = listOf(glassInk),
                sourceBackgrounds = sourceBounds,
                tintAlpha=glassTintAlpha,
                pressure = pressure,
                lightAngle = if (animate) backdrop.lightDirection else 45f,
                lensDp = lensDp,
                chromatic = chromatic,
                // Material should remain visible even while playback is paused.
                // Still the same read-only local source and maximum held lens.
                idleDepthFraction = .65f,
                idleOffsetFraction = .80f,
                readerOpacityPercent = readerOpacityPercent
            ))
        }
        // Do not cover a genuine read with the old opaque container. Before
        // a confirmed sample (or on unavailable hardware) the real native
        // button itself keeps its original background and disabled behavior.
        val sampled=reader?.lastSampleAvailable==true
        content(if(sampled)Color.Transparent else fill,if(sampled)glassInk else ink,diagnostic)
    }
}
