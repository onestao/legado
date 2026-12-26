package io.legado.app.ui.book.read

import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.BuildConfig
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.safeReaderGlassTint
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.safeBackdropTint

internal enum class ReaderMenuGlassSlot { TOP, BOTTOM }

internal enum class ReaderMenuGlassReason {
    DISABLED, SOLID_OPACITY, UNSUPPORTED, NO_SOURCE, TRANSITION, CONTRAST, NOT_MEASURED,
    BOTH, BOTTOM_ONLY_BUDGET, TOP_ONLY_BUDGET, OVER_BUDGET
}

/** One allocation for the actual measured pixel areas, not dp guesses.
 * If both cannot fit, prefer the bottom interaction card; the other stays
 * opaque. No allocation before both measured regions are available. */
internal data class ReaderMenuGlassPlan(
    val topPixels: Int = 0,
    val bottomPixels: Int = 0,
    val topRequested: Long = 0,
    val bottomRequested: Long = 0,
    val reason: ReaderMenuGlassReason = ReaderMenuGlassReason.NOT_MEASURED
) {
    val totalPixels: Int get() = topPixels + bottomPixels

    fun pixels(slot: ReaderMenuGlassSlot): Int =
        if (slot == ReaderMenuGlassSlot.TOP) topPixels else bottomPixels

    companion object {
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
internal class ReaderMenuGlassController {
    private val views = mutableMapOf<ReaderMenuGlassSlot, StableLiquidGlassView>()
    private var source: ViewGroup? = null
    private var strength = UiGlassBlurStrength.OFF
    private var plan = ReaderMenuGlassPlan()

    fun configure(newSource: ViewGroup?, newStrength: UiGlassBlurStrength, newPlan: ReaderMenuGlassPlan) {
        val accepted = newPlan.takeIf {
            newSource != null && newStrength != UiGlassBlurStrength.OFF &&
                it.topPixels >= 0 && it.bottomPixels >= 0 &&
                it.topPixels.toLong() + it.bottomPixels.toLong() <= newStrength.capturePixels
        } ?: newPlan.copy(topPixels = 0, bottomPixels = 0)
        if (source === newSource && strength == newStrength && plan == accepted) return
        // A cross-composition geometry or strength change must never retain a
        // previous region beside its new allocation beyond the selected cap.
        views.values.forEach { it.bind(null) }
        source = newSource
        strength = newStrength
        plan = accepted
        if (BuildConfig.DEBUG) Log.d("LegadoReaderMenuGlass",
            "admission=${plan.reason} strength=$strength requested=${plan.topRequested}+${plan.bottomRequested} " +
                "allocated=${plan.topPixels}+${plan.bottomPixels} budget=${strength.capturePixels}")
        views.forEach { (slot, view) -> bind(slot, view) }
    }

    fun register(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        if (views[slot] === view) return
        views.remove(slot)?.bind(null)
        views[slot] = view
        bind(slot, view)
    }

    fun unregister(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        if (views[slot] === view) views.remove(slot)
        view.bind(null)
    }

    fun clear() {
        views.values.forEach { it.bind(null) }
        views.clear()
        source = null
        strength = UiGlassBlurStrength.OFF
        plan = ReaderMenuGlassPlan()
    }

    private fun bind(slot: ReaderMenuGlassSlot, view: StableLiquidGlassView) {
        val pixels = plan.pixels(slot)
        if (pixels <= 0 || source == null) {
            view.bind(null)
        } else {
            view.setReaderMenuCapturePolicy(strength.intervalMs, pixels)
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
    else safeReaderGlassTint(style.surface, requestedOpacity, texts, controls)
}

/** Actual native LiquidGlass underneath original Compose controls.
 * Only renderer readiness permits a translucent tint; no alpha-only fake
 * glass. This full-size passive backdrop never participates in layout/input. */
@Composable
internal fun BoxScope.ReaderMenuGlassLayer(
    controller: ReaderMenuGlassController,
    slot: ReaderMenuGlassSlot,
    strength: UiGlassBlurStrength,
    opaque: Color,
    tint: Color,
    radius: Dp
) {
    var ready by remember(controller, slot) { mutableStateOf(false) }
    val density = LocalDensity.current
    val radiusPx = with(density) { radius.toPx() }
    val blurPx = strength.blurDp * density.density
    val refractPx = 14 * density.density
    val offsetPx = 26 * density.density
    val latestStatus = remember(controller, slot) { arrayOfNulls<String>(1) }
    fun report(view: StableLiquidGlassView) {
        if (!BuildConfig.DEBUG) return
        val status = view.readerMenuCaptureStatus()
        if (latestStatus[0] != status) {
            latestStatus[0] = status
            Log.d("LegadoReaderMenuGlass", "region=$slot status=$status pixels=${view.nativeCapturePixels}")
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
                styleView(this)
                onGlassReadyChanged = { ready = it; report(this) }
                controller.register(slot, this)
                report(this)
            }
        },
        update = { view ->
            styleView(view)
            ready = view.glassReady
            report(view)
        },
        onRelease = { view ->
            view.onGlassReadyChanged = null
            controller.unregister(slot, view)
        }
    )
    Box(Modifier.matchParentSize().background(if (ready) tint else opaque.copy(alpha = 1f)))
}
