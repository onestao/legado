package io.legado.app.ui.book.read

import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.BuildConfig
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import io.legado.app.ui.widget.ReaderMenuDirectGradientConsumer
import io.legado.app.ui.widget.ReaderRouteCaptureCharge
import io.legado.app.ui.widget.ReaderRouteMaterialRegion
import io.legado.app.ui.widget.ReaderNativeRecordTiming
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.safeBackdropTint

internal enum class ReaderMenuGlassSlot { TOP, BOTTOM }

internal data class ReaderMenuOpeningRecording(val revision: Long,val pixels: Int,val captures: Int,
    val debugTiming: ReaderNativeRecordTiming? = null)

internal enum class ReaderMenuGlassReason {
    DISABLED, SOLID_OPACITY, UNSUPPORTED, NO_SOURCE, TRANSITION, CONTRAST, NOT_MEASURED,
    INITIAL_FALLBACK, INITIAL_TIMEOUT,
    BOTH, BOTTOM_ONLY_BUDGET, TOP_ONLY_BUDGET, OVER_BUDGET, ADAPTIVE_BOTH, ADAPTIVE_TOP, ADAPTIVE_BOTTOM, MOTION_RECOVERY
}

/** Fresh opening admission. No wait for intentional solid settings, no old
 * sample across close. For an optical opening, a real ready slot wins
 * immediately; the maximum wait merely bounds failure so controls return. */
internal const val READER_MENU_MAX_INITIAL_WAIT_MS = 1_000L
internal enum class ReaderMenuOpeningPhase { LEGACY_SOLID, WAITING, GLASS, COMMIT_SOLID, SOLID }

/** The original trigger owns a single deadline even across a reversed
 * close; a GLASS commit is still pending until its first permitted draw. */
internal fun readerMenuInitialWaitRemaining(phase: ReaderMenuOpeningPhase,
    withheld: Boolean, closing: Boolean, startedMs: Long, nowMs: Long): Long? =
    if (withheld && !closing && (phase == ReaderMenuOpeningPhase.WAITING ||
            phase == ReaderMenuOpeningPhase.GLASS))
        (READER_MENU_MAX_INITIAL_WAIT_MS - (nowMs-startedMs).coerceAtLeast(0L)).coerceAtLeast(0L)
    else null

internal data class ReaderMenuVisibleFrame(
    val phase: ReaderMenuOpeningPhase, val topReady: Boolean, val bottomReady: Boolean,
    val topSurfaceArgb: Int, val bottomSurfaceArgb: Int,
    val topPrimaryArgb: Int, val bottomPrimaryArgb: Int,
    val topSecondaryArgb: Int, val bottomSecondaryArgb: Int,
    val topAccentArgb: Int, val bottomAccentArgb: Int,
    val topTintArgb: Int?, val bottomTintArgb: Int?,
    val reason: ReaderMenuGlassReason
)
internal data class ReaderMenuOpeningReceipt(
    val epoch: Long, val phase: ReaderMenuOpeningPhase, val withheld: Boolean,
    val suppressedDraws: Int, val visibleDraws: Int,
    val firstVisible: ReaderMenuVisibleFrame?, val committed: ReaderMenuVisibleFrame?,
    val fallbackReason: ReaderMenuGlassReason?, val startedMs: Long, val firstVisibleMs: Long?,
    val firstVisibleTopRevision: Long?, val firstVisibleBottomRevision: Long?
)
internal fun readerMenuOpeningDecision(
    phase: ReaderMenuOpeningPhase, unavailable: ReaderMenuGlassReason?,
    allocation: ReaderMenuGlassPlan, topReady: Boolean, bottomReady: Boolean
): ReaderMenuOpeningPhase = when (phase) {
    ReaderMenuOpeningPhase.WAITING -> when {
        unavailable != null -> ReaderMenuOpeningPhase.COMMIT_SOLID
        allocation.reason == ReaderMenuGlassReason.NOT_MEASURED -> phase
        allocation.totalPixels <= 0 -> ReaderMenuOpeningPhase.COMMIT_SOLID
        (allocation.topPixels == 0 || topReady) && (allocation.bottomPixels == 0 || bottomReady) ->
            ReaderMenuOpeningPhase.GLASS
        else -> phase
    }
    ReaderMenuOpeningPhase.COMMIT_SOLID ->
        if (allocation.totalPixels == 0) ReaderMenuOpeningPhase.SOLID else phase
    else -> phase // Visible mode is never reset by a late initial recording.
}

/** A requested, still-withheld slot may measure an inert host before both
 * dimensions are known. Allocation remains zero, so controller.bind(null)
 * creates no renderer or source observation. Never mount an unadmitted slot
 * after opening/timeout/unsupported geometry. */
internal fun readerMenuMountSlot(phase: ReaderMenuOpeningPhase, allocation: ReaderMenuGlassPlan,
    slot: ReaderMenuGlassSlot, requested: Boolean): Boolean =
    requested && (allocation.pixels(slot) > 0 ||
        phase == ReaderMenuOpeningPhase.WAITING && allocation.reason == ReaderMenuGlassReason.NOT_MEASURED)

/** Prepare the prospective foreground and tint before native measurement.
 * This only affects the wholly withheld first layout, never grants pixels or
 * permits a draw. An exact canonical plan must later match these slots. */
internal fun readerMenuPrepareSlot(phase: ReaderMenuOpeningPhase, withheld: Boolean,
    allocation: ReaderMenuGlassPlan, slot: ReaderMenuGlassSlot, requested: Boolean): Boolean =
    requested && (allocation.pixels(slot) > 0 ||
        (withheld && phase == ReaderMenuOpeningPhase.WAITING &&
            allocation.reason == ReaderMenuGlassReason.NOT_MEASURED))

internal fun readerMenuPreparedSlotsMatch(plan: ReaderMenuGlassPlan, topPrepared: Boolean,
    bottomPrepared: Boolean): Boolean = plan.totalPixels > 0 &&
    topPrepared == (plan.topPixels > 0) && bottomPrepared == (plan.bottomPixels > 0)

internal fun readerMenuPreparedRevisionsMatch(plan: ReaderMenuGlassPlan, top: Long?, bottom: Long?): Boolean =
    plan.totalPixels > 0 && (plan.topPixels > 0) == (top != null) &&
        (plan.bottomPixels > 0) == (bottom != null) &&
        (top == null || bottom == null || top == bottom)

/** Identical canonical adaptive plan, only inside the original withheld
 * opening deadline. Real host placement and current source/epoch/preferences
 * are checked by the caller. This cannot admit a visible draw. */
internal fun readerMenuEarlyMeasuredPlan(phase: ReaderMenuOpeningPhase, withheld: Boolean, closing: Boolean,
    inputsCurrent: Boolean, startedMs: Long, nowMs: Long, top: IntSize, bottom: IntSize,
    topStrength: UiGlassBlurStrength, bottomStrength: UiGlassBlurStrength,
    unavailable: ReaderMenuGlassReason?): ReaderMenuGlassPlan? {
    if (phase != ReaderMenuOpeningPhase.WAITING || !inputsCurrent || unavailable != null ||
        (readerMenuInitialWaitRemaining(phase,withheld,closing,startedMs,nowMs) ?: 0L) <= 0L)
        return null
    return ReaderMenuGlassPlan.allocateAdaptive(top,bottom,topStrength,bottomStrength)
        .takeIf { it.totalPixels > 0 }
}

/** One allocation for the actual measured pixel areas, not dp guesses.
 * If both cannot fit, prefer the bottom interaction card; the other stays
 * opaque. No allocation before both measured regions are available. */
internal data class ReaderMenuGlassPlan(
    val topPixels: Int = 0,
    val bottomPixels: Int = 0,
    val topRequested: Long = 0,
    val bottomRequested: Long = 0,
    val reason: ReaderMenuGlassReason = ReaderMenuGlassReason.NOT_MEASURED,
    val adaptive: Boolean = false
) {
    val totalPixels: Int get() = topPixels + bottomPixels

    fun pixels(slot: ReaderMenuGlassSlot): Int =
        if (slot == ReaderMenuGlassSlot.TOP) topPixels else bottomPixels

    companion object {
        /** Allocate logical pixel-plane charge; renderer independently scales
         * actual target plus halo to this charge. Reserve existing capsule cap
         * from aggregate menu budget even when capsule isn't mounted. */
        fun allocateAdaptive(
            top: IntSize, bottom: IntSize,
            topStrength: UiGlassBlurStrength, bottomStrength: UiGlassBlurStrength,
            unavailableReason: ReaderMenuGlassReason? = null,
            requireBothGeometry: Boolean = true
        ): ReaderMenuGlassPlan {
            val t = top.width.coerceAtLeast(0).toLong() * top.height.coerceAtLeast(0)
            val b = bottom.width.coerceAtLeast(0).toLong() * bottom.height.coerceAtLeast(0)
            fun none(reason: ReaderMenuGlassReason) =
                ReaderMenuGlassPlan(topRequested = t, bottomRequested = b, reason = reason, adaptive = true)
            if (unavailableReason != null) return none(unavailableReason)
            // Ordinary menu proves geometry of both rails. A single-card
            // owner instead proves only its actual requested native host.
            if (requireBothGeometry && (t <= 0 || b <= 0) ||
                topStrength != UiGlassBlurStrength.OFF && t <= 0 ||
                bottomStrength != UiGlassBlurStrength.OFF && b <= 0)
                return none(ReaderMenuGlassReason.NOT_MEASURED)
            val ta = if (topStrength == UiGlassBlurStrength.OFF) 0L else t
            val ba = if (bottomStrength == UiGlassBlurStrength.OFF) 0L else b
            if (ta+ba==0L) return none(ReaderMenuGlassReason.DISABLED)
            val cap = (maxOf(topStrength.capturePixels,bottomStrength.capturePixels)-600_000).coerceAtLeast(0)
            if (cap<8) return none(ReaderMenuGlassReason.OVER_BUDGET)
            val topShare=if(ta==0L) 0 else if(ba==0L) cap else
                (cap.toDouble()*ta/(ta+ba)).toInt().coerceIn(4,cap-4)
            val bottomShare=if(ba==0L) 0 else cap-topShare
            return ReaderMenuGlassPlan(topShare,bottomShare,t,b,
                if(topShare>0 && bottomShare>0) ReaderMenuGlassReason.ADAPTIVE_BOTH
                else if(topShare>0) ReaderMenuGlassReason.ADAPTIVE_TOP else ReaderMenuGlassReason.ADAPTIVE_BOTTOM,
                adaptive=true)
        }

        fun allocate(
            enabled: Boolean, top: IntSize, bottom: IntSize, strength: UiGlassBlurStrength,
            unavailableReason: ReaderMenuGlassReason = ReaderMenuGlassReason.DISABLED
        ): ReaderMenuGlassPlan {
            val t = top.width.coerceAtLeast(0).toLong() * top.height.coerceAtLeast(0)
            val b = bottom.width.coerceAtLeast(0).toLong() * bottom.height.coerceAtLeast(0)
            fun noGlass(reason: ReaderMenuGlassReason) =
                ReaderMenuGlassPlan(topRequested = t, bottomRequested = b, reason = reason)
            if (!enabled || strength == UiGlassBlurStrength.OFF) return noGlass(unavailableReason)
            if (t <= 0 || b <= 0) return noGlass(ReaderMenuGlassReason.NOT_MEASURED)
            val budget = strength.capturePixels.toLong().coerceIn(0L, 1_600_000L)
            return when {
                b <= budget && t <= budget - b ->
                    ReaderMenuGlassPlan(t.toInt(), b.toInt(), t, b, ReaderMenuGlassReason.BOTH)
                b <= budget ->
                    ReaderMenuGlassPlan(0, b.toInt(), t, b, ReaderMenuGlassReason.BOTTOM_ONLY_BUDGET)
                t <= budget ->
                    ReaderMenuGlassPlan(t.toInt(), 0, t, b, ReaderMenuGlassReason.TOP_ONLY_BUDGET)
                else -> noGlass(ReaderMenuGlassReason.OVER_BUDGET)
            }
        }
    }
}

/** Real native sibling-source consumer owner, scoped to one menu composition.
 * The plan is reconfigured atomically on the UI thread: release both old
 * allocations before binding either new allocation. Each renderer rejects
 * any actual layout area larger than its assigned budget. No active ticker. */
internal class ReaderMenuGlassController(private val directionalMotion: ReaderMenuDirectionalMotion? = null,
    val directComposition:Boolean=false) {
    private val directSlots=mutableMapOf<ReaderMenuGlassSlot,ReaderMenuDirectLayerState>()
    var onDirectPlacement: (()->Unit)?=null
    fun noteDirectPlacement(slot:ReaderMenuGlassSlot,layer:ReaderMenuDirectLayerState) {
        if(!directComposition||directSlots[slot]!==layer)return
        val content=source
        if(plan.pixels(slot)>0&&content!=null&&!layer.consumer.isBound&&
            layer.consumer.placedSize(content)!=null)bindDirect(slot,layer)
        onDirectPlacement?.invoke()
    }
    fun registerDirect(slot:ReaderMenuGlassSlot,layer:ReaderMenuDirectLayerState) {
        check(directComposition&&views.isEmpty())
        if(directSlots[slot]===layer)return
        directSlots.remove(slot)?.consumer?.release()
        directSlots[slot]=layer
        bindDirect(slot,layer)
    }
    fun unregisterDirect(slot:ReaderMenuGlassSlot,layer:ReaderMenuDirectLayerState) {
        if(directSlots[slot]===layer)directSlots.remove(slot)
        layer.consumer.release()
    }
    private fun bindDirect(slot:ReaderMenuGlassSlot,layer:ReaderMenuDirectLayerState) {
        val pixels=if(directionalMotion?.pairLatched==true)0 else plan.pixels(slot)
        val content=source
        if(pixels<=0||content==null){layer.consumer.release();return}
        val selected=if(slot==ReaderMenuGlassSlot.TOP)strength else secondaryStrength
        layer.consumer.bind(content,pixels,selected.intervalMs,layer.blurPx)
    }
    private val views = mutableMapOf<ReaderMenuGlassSlot, StableLiquidGlassView>()
    private var source: ViewGroup? = null
    private var strength = UiGlassBlurStrength.OFF
    private var secondaryStrength = UiGlassBlurStrength.OFF
    private var plan = ReaderMenuGlassPlan()

    fun configure(newSource: ViewGroup?, newStrength: UiGlassBlurStrength, newPlan: ReaderMenuGlassPlan,
        newBottomStrength: UiGlassBlurStrength = newStrength) {
        val accepted = newPlan.takeIf {
            directionalMotion?.pairLatched!=true && newSource != null && (newStrength != UiGlassBlurStrength.OFF || newBottomStrength != UiGlassBlurStrength.OFF) &&
                it.topPixels >= 0 && it.bottomPixels >= 0 &&
                it.topPixels.toLong() + it.bottomPixels.toLong() <= maxOf(newStrength.capturePixels,newBottomStrength.capturePixels)
        } ?: newPlan.copy(topPixels = 0, bottomPixels = 0,
            reason=if(directionalMotion?.pairLatched==true)ReaderMenuGlassReason.MOTION_RECOVERY else newPlan.reason)
        if (source === newSource && strength == newStrength && secondaryStrength == newBottomStrength && plan == accepted) return
        // A cross-composition geometry or strength change must never retain a
        // previous region beside its new allocation beyond the selected cap.
        views.values.forEach { it.bind(null) }
        directSlots.values.forEach { it.consumer.release() }
        source = newSource
        strength = newStrength
        secondaryStrength = newBottomStrength
        if(directionalMotion?.sharedLiveSource?.usesRouteFixture()!=true) {
            plan=accepted
            directionalMotion?.configure(plan.topPixels > 0, plan.bottomPixels > 0)
        } else {
        directionalMotion?.configure(accepted.topPixels > 0, accepted.bottomPixels > 0)
        val routeCap=maxOf(newStrength.capturePixels,newBottomStrength.capturePixels)
        val requests=buildMap {
            if(accepted.topPixels>0)put(ReaderRouteMaterialRegion.TOP,ReaderRouteCaptureCharge(accepted.topPixels,routeCap))
            if(accepted.bottomPixels>0)put(ReaderRouteMaterialRegion.BOTTOM,ReaderRouteCaptureCharge(accepted.bottomPixels,routeCap))
        }
        val routeAdmitted=directionalMotion?.sharedLiveSource?.configureAllocations(requests)!=false
        plan=if(routeAdmitted)accepted else accepted.copy(topPixels=0,bottomPixels=0,
            reason=ReaderMenuGlassReason.OVER_BUDGET)
        if(!routeAdmitted)directionalMotion?.configure(false,false)
        }
        if (BuildConfig.DEBUG) Log.d("LegadoReaderMenuGlass",
            "admission=${plan.reason} strength=$strength requested=${plan.topRequested}+${plan.bottomRequested} " +
                "allocated=${plan.topPixels}+${plan.bottomPixels} budget=${strength.capturePixels}")
        views.forEach { (slot, view) -> bind(slot, view) }
        directSlots.forEach{(slot,layer)->bindDirect(slot,layer)}
    }

    fun register(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        check(!directComposition&&directSlots.isEmpty())
        if (views[slot] === view) return
        views.remove(slot)?.bind(null)
        views[slot] = view
        bind(slot, view)
    }

    fun unregister(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        if (views[slot] === view) views.remove(slot)
        view.bind(null)
    }

    /** The passive AndroidView hosts must actually be placed at the exact
     * measured card sizes. An already-admitted plan needs no early work.
     * This check itself cannot bind a renderer or allocate pixels. */
    fun hasOpeningMeasuredHosts(candidate: ReaderMenuGlassPlan, top: IntSize, bottom: IntSize,
        expectedSource:ViewGroup?=source): Boolean {
        return plan.totalPixels == 0 && candidate.totalPixels > 0 &&
            hasPlacedHosts(candidate,top,bottom,expectedSource)
    }

    /** Opening draw lease must still describe the exact current canonical
     * plan, source, strengths and laid-out host geometry. No binding here. */
    fun hasOpeningCurrentPlan(expectedSource: ViewGroup?, candidate: ReaderMenuGlassPlan,
        top: IntSize, bottom: IntSize, topStrength: UiGlassBlurStrength,
        bottomStrength: UiGlassBlurStrength): Boolean =
        expectedSource != null && source === expectedSource && candidate.totalPixels > 0 &&
            plan == candidate && strength == topStrength && secondaryStrength == bottomStrength &&
            hasPlacedHosts(candidate,top,bottom,expectedSource)

    private fun hasPlacedHosts(candidate: ReaderMenuGlassPlan,top: IntSize,bottom: IntSize,
        expectedSource:ViewGroup?): Boolean =
        ReaderMenuGlassSlot.entries.all { slot ->
            if (candidate.pixels(slot) == 0) true else {
                val size = if (slot == ReaderMenuGlassSlot.TOP) top else bottom
                val view = views[slot]
                if(directComposition)expectedSource!=null&&size.width>0&&size.height>0&&
                    directSlots[slot]?.consumer?.placedSize(expectedSource)==(size.width to size.height)
                else view != null && view.isAttachedToWindow && view.isShown && view.isLaidOut &&
                    size.width > 0 && size.height > 0 && view.width == size.width && view.height == size.height
            }
        }

    internal fun searchDiagnostic():String {
        val expectedSource=source
        if(directComposition)return "plan="+plan+" source="+(expectedSource!=null)+" direct="+
            directSlots.entries.joinToString(";"){(slot,layer)->
                val c=layer.consumer
                slot.name+": ready="+c.isReady+" pixels="+c.capturePixels+" captures="+c.captureCount+
                    " recorded="+c.diagnostics.recordedRevision+" current="+
                    (expectedSource!=null&&c.currentOpeningRecording(expectedSource))
            }
        return "plan="+plan+" source="+(expectedSource!=null)+" views="+views.entries.joinToString(";"){(slot,view)->
            slot.name+":"+view.readerMenuCaptureStatus()+" shown="+view.isShown+
                " attached="+view.isAttachedToWindow+" geometry="+view.width+"x"+view.height+
                " ready="+view.glassReady+" pixels="+view.nativeCapturePixels+
                " captures="+view.nativeCaptureCount+" recorded="+view.nativeCaptureDiagnostics?.recordedRevision+
                " current="+(expectedSource!=null&&view.hasCurrentReaderOpeningRecording(expectedSource))
        }
    }

    fun isReady(slot: ReaderMenuGlassSlot): Boolean =
        plan.pixels(slot) > 0 && (if(directComposition)directSlots[slot]?.consumer?.isReady else views[slot]?.glassReady)==true

    /** Reader's initial display only; do not alter the live interval policy.
     * The adaptive renderer supplies its actual revision receipt on all builds. */
    fun currentRevision(slot: ReaderMenuGlassSlot, expectedSource: ViewGroup?): Long? {
        if (expectedSource == null || source !== expectedSource || !isReady(slot)) return null
        val receipt = (if(directComposition)directSlots[slot]?.consumer?.diagnostics else views[slot]?.nativeCaptureDiagnostics) ?: return null
        return receipt.producerRevision?.takeIf { it == receipt.recordedRevision }
    }

    /** Exact current recorded native host, not the asynchronous UI callback. */
    fun currentOpeningRecording(slot: ReaderMenuGlassSlot, expectedSource: ViewGroup?): ReaderMenuOpeningRecording? {
        val currentSource = expectedSource ?: return null
        val revision = currentRevision(slot,currentSource) ?: return null
        if(directComposition) {
            val c=directSlots[slot]?.consumer?:return null
            if(!c.currentOpeningRecording(currentSource)||revision<0||c.capturePixels<=0||
                c.capturePixels>plan.pixels(slot)||c.captureCount<=0)return null
            return ReaderMenuOpeningRecording(revision,c.capturePixels,c.captureCount,
                if(BuildConfig.DEBUG)c.diagnostics.readerRecordTiming else null)
        }
        val view = views[slot] ?: return null
        if (!view.hasCurrentReaderOpeningRecording(currentSource)) return null
        val pixels = view.nativeCapturePixels
        val captures = view.nativeCaptureCount
        if (revision < 0 || pixels <= 0 || pixels > plan.pixels(slot) || captures <= 0) return null
        return ReaderMenuOpeningRecording(revision,pixels,captures,
            if (BuildConfig.DEBUG) view.nativeCaptureDiagnostics?.readerRecordTiming else null)
    }

    fun clear() {
        views.values.forEach { it.bind(null) }
        views.clear()
        directSlots.values.forEach{it.consumer.release()}
        directSlots.clear();onDirectPlacement=null
        source = null
        strength = UiGlassBlurStrength.OFF
        secondaryStrength = UiGlassBlurStrength.OFF
        plan = ReaderMenuGlassPlan()
        directionalMotion?.configure(false, false)
    }

    private fun bind(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        val pixels = if(directionalMotion?.pairLatched==true)0 else plan.pixels(slot)
        if (pixels <= 0 || source == null) {
            view.bind(null)
        } else {
            val slotStrength = if (slot == ReaderMenuGlassSlot.TOP) strength else secondaryStrength
            view.setReaderMenuCapturePolicy(slotStrength.intervalMs, pixels)
            view.bind(source)
        }
    }
}

/** Keep real theme foregrounds and status icons readable over arbitrary
 * page/image colors. If safe tint is impossible, use the existing solid style. */
internal fun readerMenuGlassTint(style: AppDialogStyle, requestedAlpha: Float, requestedOpacity: Int? = null): Color? {
    val statusInk = if (ReaderChromeContrast.prefersDarkIcons(style.surface.toArgb())) Color.Black else Color.White
    val texts = listOf(style.primaryText, style.secondaryText, statusInk)
    val controls = listOf(style.accent, style.primaryText)
    return if (requestedOpacity == null) safeBackdropTint(style.surface.copy(alpha = 1f),
        texts, requestedAlpha, controlForegrounds = controls)
    else readerMenuBareGlassTint(style.surface, requestedOpacity, texts, controls)
}

internal data class ReaderMenuGlassAppearance(
    val style: AppDialogStyle,
    val tint: Color,
    val adjustedForeground: Boolean
)

/** Preserve every original theme role whenever the existing solver admits it.
 * If a marginal custom text/accent color would disable BOTH menu samplers,
 * repair only transient foregrounds for the live optical surface. Never
 * lower the requested opacity, relax contrast, or write theme preferences.
 */
internal fun readerMenuGlassAppearance(
    style: AppDialogStyle, requestedAlpha: Float, requestedOpacity: Int? = null
): ReaderMenuGlassAppearance? {
    readerMenuGlassTint(style, requestedAlpha, requestedOpacity)?.let {
        return ReaderMenuGlassAppearance(style, it, false)
    }
    if (requestedOpacity == 100) return null
    val pole = if (ReaderChromeContrast.prefersDarkIcons(style.surface.toArgb())) Color.Black else Color.White
    val neutral = style.copy(primaryText = pole, secondaryText = pole, accent = pole)
    val tint = readerMenuGlassTint(neutral, requestedAlpha, requestedOpacity) ?: return null
    // Unknown source: test BOTH actual extreme composites and existing solid
    // field/background roles. The text solver already enforces 4.5:1; do not
    // simply drop secondary text or the accent from its input list.
    val backgrounds = intArrayOf(tint.compositeOver(Color.Black).toArgb(),
        tint.compositeOver(Color.White).toArgb(), style.surface.copy(alpha = 1f).toArgb(),
        style.fieldSurface.copy(alpha = 1f).toArgb())
    fun readable(color: Color) = Color(ReaderSheetStyle.readableColor(color.toArgb(), backgrounds))
    val accent = readable(style.accent)
    val adjusted = style.copy(
        primaryText = readable(style.primaryText),
        secondaryText = readable(style.secondaryText),
        accent = accent,
        onAccent = Color(ReaderSheetStyle.readableColor(style.onAccent.toArgb(), intArrayOf(accent.toArgb())))
    )
    val checked = readerMenuGlassTint(adjusted, requestedAlpha, requestedOpacity) ?: return null
    return ReaderMenuGlassAppearance(adjusted, checked, true)
}

/** Prefer the requested opacity over marginal custom ink. Both candidates
 * still pass the unchanged extreme-composite contrast solver. No theme write. */
internal fun readerAdaptiveAppearance(style: AppDialogStyle, opacityPercent: Int): ReaderMenuGlassAppearance? {
    if (opacityPercent == 100) return null
    val original = readerMenuGlassAppearance(style,opacityPercent/100f,opacityPercent)
    val ink = if (ReaderChromeContrast.prefersDarkIcons(style.surface.toArgb()))
        Color.Black else Color.White
    val neutral = style.copy(primaryText=ink,secondaryText=ink,accent=ink,
        onAccent=if(ink==Color.Black)Color.White else Color.Black)
    val safer=readerMenuGlassAppearance(neutral,opacityPercent/100f,opacityPercent)
        ?.copy(adjustedForeground=true)
    val chosen = listOfNotNull(original,safer).minByOrNull { it.tint.alpha } ?: return null
    if (chosen.style.accent == style.accent) return chosen
    // Keep the exact winning optical tint, but do not discard a theme accent
    // simply because the neutral text palette allowed a clearer backdrop.
    // Recheck the candidate through the original solver; a different tint
    // (even a stronger opacity) is not permission to modify this material.
    fun solidContrast(foreground: Color, background: Color): Boolean =
        foreground.alpha == 1f &&
            androidx.core.graphics.ColorUtils.calculateContrast(foreground.toArgb(),
                background.copy(alpha=1f).toArgb()) >= 4.5
    fun withAccent(accent: Color): ReaderMenuGlassAppearance? {
        // Existing solid reader palette requires 4.5:1 on every field role;
        // the glass-only control check is independently 3:1. Neither can be
        // bypassed merely because the original pigment looks acceptable.
        if (!solidContrast(accent,style.surface) || !solidContrast(accent,style.fieldSurface)) return null
        val pairedInk = Color(ReaderSheetStyle.readableColor(
            style.onAccent.toArgb(),intArrayOf(accent.toArgb())))
        if (!solidContrast(pairedInk,accent)) return null
        val candidate = chosen.style.copy(accent=accent,onAccent=pairedInk)
        if (candidate == chosen.style) return chosen
        val checked = readerMenuGlassTint(candidate,opacityPercent/100f,opacityPercent)
        return if (checked == chosen.tint) chosen.copy(style=candidate,
            adjustedForeground=candidate != style) else null
    }
    withAccent(style.accent)?.let { return it }
    val backgrounds = intArrayOf(chosen.tint.compositeOver(Color.Black).toArgb(),
        chosen.tint.compositeOver(Color.White).toArgb(),style.surface.copy(alpha=1f).toArgb(),
        style.fieldSurface.copy(alpha=1f).toArgb())
    val adjustedAccent = Color(ReaderSheetStyle.readableColor(style.accent.toArgb(),backgrounds))
    return withAccent(adjustedAccent) ?: chosen
}

/** Actual native LiquidGlass underneath original Compose controls.
 * A visible translucent tint requires renderer readiness. The wholly withheld
 * initial composition may prepare it prospectively; its owner checks current
 * native readiness and exact source revisions before allowing any draw.
 * Opaque native underlay remains installed; no alpha-only fake glass.
 * This full-size passive backdrop never participates in layout/input. */
@Composable
internal fun BoxScope.ReaderMenuGlassLayer(
    controller: ReaderMenuGlassController,
    slot: ReaderMenuGlassSlot,
    strength: UiGlassBlurStrength,
    opaque: Color,
    tint: Color,
    radius: Dp,
    ready: Boolean,
    onNativeReadyNotificationForTest: ((Boolean) -> Unit)? = null,
    prepareUnboundChildForTest: Boolean = false,
    directionalMotion: ReaderMenuDirectionalMotion? = null,
    directEpoch:Long=0L,
    onReadyChanged: (Boolean) -> Unit
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { radius.toPx() }
    val blurPx = strength.blurDp * density.density
    val refractPx = 14 * density.density
    val offsetPx = 26 * density.density
    if(controller.directComposition) {
        check(directionalMotion!=null)
        ReaderMenuDirectGlassLayer(controller,slot,directionalMotion,directEpoch,blurPx,opaque,tint,ready,
            onNativeReadyNotificationForTest,onReadyChanged)
        return
    }
    val latestStatus = remember(controller, slot) { arrayOfNulls<String>(1) }
    fun report(view: StableLiquidGlassView) {
        if (!BuildConfig.DEBUG) return
        val status = view.readerMenuCaptureStatus()
        if (latestStatus[0] != status) {
            latestStatus[0] = status
            Log.d("LegadoReaderMenuGlass", "region=$slot status=$status pixels=${view.nativeCapturePixels}")
        }
    }
    // The first AndroidView update can precede real placement. Capture
    // geometry rejection after the actual layout even when readiness never
    // transitions (for example an out-of-source menu edge).
    val layoutReporter = remember(controller, slot) {
        View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            report(view as StableLiquidGlassView)
        }
    }
    fun styleView(view: StableLiquidGlassView) {
        val solid = opaque.copy(alpha = 1f).toArgb()
        // Underlay stays opaque even during the one frame between renderer
        // readiness loss and the Compose callback. No sharp-page tint-only frame.
        if ((view.background as? ColorDrawable)?.color != solid) view.setBackgroundColor(solid)
        view.setCornerRadius(radiusPx)
        view.setBlurRadius(blurPx)
        view.setRefractionHeight(refractPx)
        view.setRefractionOffset(offsetPx)
        view.setDispersion(.10f)
        view.setTintAlpha(0f) // exactly one foreground-contrast tint below
    }
    AndroidView(
        modifier = Modifier.matchParentSize().testTag("reader-menu-native-glass-${slot.name.lowercase()}"),
        factory = { ctx ->
            StableLiquidGlassView(ctx).apply {
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setDraggableEnabled(false)
                setElasticEnabled(false)
                setTouchEffectEnabled(false)
                enableReaderMenuAdaptiveRenderer(slot == ReaderMenuGlassSlot.BOTTOM,
                    prepareUnboundChildForTest, directionalMotion)
                styleView(this)
                onGlassReadyChanged = { onReadyChanged(it); report(this) }
                if (BuildConfig.DEBUG) {
                    onReaderNativeReadyNotificationForTest = onNativeReadyNotificationForTest
                    addOnLayoutChangeListener(layoutReporter)
                }
                controller.register(slot, this)
                report(this)
            }
        },
        update = { view ->
            if (!prepareUnboundChildForTest) view.revokeReaderPassivePreparation()
            styleView(view)
            onReadyChanged(view.glassReady)
            report(view)
        },
        onRelease = { view ->
            view.revokeReaderPassivePreparation()
            if (BuildConfig.DEBUG) {
                view.removeOnLayoutChangeListener(layoutReporter)
                view.onReaderNativeReadyNotificationForTest = null
            }
            view.onGlassReadyChanged = null
            controller.unregister(slot, view)
            onReadyChanged(controller.isReady(slot))
        }
    )
    Box(Modifier.matchParentSize().background(if (ready) tint else opaque.copy(alpha = 1f)))
}
