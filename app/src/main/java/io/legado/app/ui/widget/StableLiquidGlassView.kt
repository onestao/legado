package io.legado.app.ui.widget

import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.qmdeve.liquidglass.Config
import com.qmdeve.liquidglass.LiquidGlass
import io.legado.app.utils.dpToPx

/**
 * Stable wrapper for com.qmdeve.liquidglass.LiquidGlass.
 *
 * The library's LiquidGlassView posts parameter updates that dereference an
 * internal glass field later. If the view detaches before that runnable runs,
 * the field becomes null and the app can crash or keep a stale bound state.
 */
internal interface StableGlassRenderer {
    val view: View
    fun init(source: ViewGroup)
    fun updateParameters()
}
private class NativeStableGlassRenderer(context: Context, config: Config) : StableGlassRenderer {
    private val native = LiquidGlass(context, config)
    override val view: View get() = native
    override fun init(source: ViewGroup) = native.init(source)
    override fun updateParameters() = native.updateParameters()
}

class StableLiquidGlassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var sampleSource: ViewGroup? = null
    private var boundSource: ViewGroup? = null
    private var glass: StableGlassRenderer? = null
    // Internal seam for validating host attach/visibility/frame scheduling without a GPU.
    // Production always uses the existing native LiquidGlass renderer.
    internal var rendererFactory: (Context, Config) -> StableGlassRenderer =
        { ctx, cfg -> NativeStableGlassRenderer(ctx, cfg) }
    internal var hardwareAvailable: (View) -> Boolean = { it.isHardwareAccelerated }
    private var config: Config? = null
    private var configScheduled = false
    private var failedForSource = false
    private var creating = false
    private var hostWindowVisible = true
    private var observedSource: ViewGroup? = null
    private var sourceObserver: ViewTreeObserver? = null
    internal val observingSourceLayout: Boolean get() = sourceObserver?.isAlive == true
    // Visibility/layout events only, not an additional pre-draw capture. A sibling may
    // become GONE while the host is still shown; the native listener must be detached.
    private val sourceLayoutChanged = ViewTreeObserver.OnGlobalLayoutListener {
        val source = sampleSource
        if (source != null && observedSource === source) {
            if (validSource(source)) ensureGlass() else if (glass != null) removeGlass()
        }
    }
    private val sourceAttachment = object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            if (v === sampleSource) {
                failedForSource = false
                startSourceLayoutObserver(v)
                ensureGlass()
            }
        }
        override fun onViewDetachedFromWindow(v: View) {
            if (v === sampleSource) {
                stopSourceLayoutObserver()
                removeGlass()
            }
        }
    }
    private val configureFrame = Runnable {
        configScheduled = false
        applyConfigNow()
    }
    var onGlassReadyChanged: ((Boolean) -> Unit)? = null
    val glassReady: Boolean get() = glass != null && boundSource === sampleSource

    private var cornerRadius = 40f.dpToPx()
    private var refractionHeight = 20f.dpToPx()
    private var refractionOffset = 70f.dpToPx()
    private var tintAlpha = 0f
    private var tintColorRed = 1f
    private var tintColorGreen = 1f
    private var tintColorBlue = 1f
    private var blurRadius = 0.01f
    private var dispersion = 0.5f
    private var pixelSafePill = false
    private val roundedOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        applyRoundedOutline()
    }

    fun bind(source: ViewGroup?) {
        if (sampleSource !== source) {
            stopObservingSource()
            removeGlass()
            sampleSource = source
            failedForSource = false
            observeSource()
        }
        if (source == null) {
            removeGlass()
            return
        }
        ensureGlass()
    }

    fun setCornerRadius(value: Float) {
        val next = value.coerceIn(0f, (height.takeIf { it > 0 } ?: Int.MAX_VALUE).toFloat() / 2f)
        if (cornerRadius == next) return
        cornerRadius = next
        applyRoundedOutline()
        applyConfig()
    }

    fun setRefractionHeight(value: Float) {
        val next = value.coerceIn(12f.dpToPx(), 50f.dpToPx())
        if (refractionHeight == next) return
        refractionHeight = next
        applyConfig()
    }

    fun setRefractionOffset(value: Float) {
        val next = value.coerceIn(20f.dpToPx(), 120f.dpToPx())
        if (refractionOffset == next) return
        refractionOffset = next
        applyConfig()
    }

    fun setTintColorRed(value: Float) {
        val next = value
        if (tintColorRed == next) return
        tintColorRed = next
        applyConfig()
    }

    fun setTintColorGreen(value: Float) {
        val next = value
        if (tintColorGreen == next) return
        tintColorGreen = next
        applyConfig()
    }

    fun setTintColorBlue(value: Float) {
        val next = value
        if (tintColorBlue == next) return
        tintColorBlue = next
        applyConfig()
    }

    fun setTintAlpha(value: Float) {
        val next = value
        if (tintAlpha == next) return
        tintAlpha = next
        applyConfig()
    }

    fun setDispersion(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (dispersion == next) return
        dispersion = next
        applyConfig()
    }

    fun setBlurRadius(value: Float) {
        val next = value.coerceIn(0.01f, 50f)
        if (blurRadius == next) return
        blurRadius = next
        applyConfig()
    }

    fun setPixelSafePillEnabled(enabled: Boolean) {
        if (pixelSafePill == enabled) return
        pixelSafePill = enabled
        applyConfig()
        invalidate()
    }

    fun setDraggableEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    fun setElasticEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    fun setTouchEffectEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) = Unit

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hostWindowVisible = windowVisibility == View.VISIBLE
        failedForSource = false
        observeSource()
        ensureGlass()
    }

    override fun onDetachedFromWindow() {
        stopObservingSource()
        removeGlass()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) {
            stopObservingSource()
            if (glass != null) removeGlass()
        } else if (sampleSource != null) {
            if (changedView === this && visibility == View.VISIBLE) failedForSource = false
            observeSource()
            ensureGlass()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        hostWindowVisible = visibility == View.VISIBLE
        if (!hostWindowVisible) {
            stopObservingSource()
            if (glass != null) removeGlass()
        } else if (sampleSource != null) {
            failedForSource = false
            observeSource()
            ensureGlass()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyRoundedOutline()
        if (w != oldw || h != oldh) {
            applyConfig()
        }
    }

    private fun applyRoundedOutline() {
        if (cornerRadius <= 0f) {
            outlineProvider = null
            clipToOutline = false
            return
        }
        outlineProvider = roundedOutlineProvider
        clipToOutline = true
        invalidateOutline()
    }

    private fun observeSource() {
        val source = sampleSource ?: return
        if (!isAttachedToWindow || !isShown || !hostWindowVisible ||
            windowVisibility != View.VISIBLE || observedSource === source) return
        observedSource = source
        source.addOnAttachStateChangeListener(sourceAttachment)
        if (source.isAttachedToWindow) startSourceLayoutObserver(source)
    }

    private fun startSourceLayoutObserver(source: View) {
        val observer = source.viewTreeObserver
        if (sourceObserver === observer || !observer.isAlive) return
        stopSourceLayoutObserver()
        observer.addOnGlobalLayoutListener(sourceLayoutChanged)
        sourceObserver = observer
    }

    private fun stopSourceLayoutObserver() {
        sourceObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(sourceLayoutChanged)
        sourceObserver = null
    }

    private fun stopObservingSource() {
        stopSourceLayoutObserver()
        observedSource?.removeOnAttachStateChangeListener(sourceAttachment)
        observedSource = null
    }

    private fun validSource(source: ViewGroup): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33 || !isAttachedToWindow ||
            !source.isAttachedToWindow || !source.isShown || !isShown || !hostWindowVisible ||
            source.alpha <= 0f || windowVisibility != View.VISIBLE || source.windowVisibility != View.VISIBLE ||
            windowToken != source.windowToken || source.width <= 0 || source.height <= 0 ||
            !hardwareAvailable(this) || !hardwareAvailable(source)) return false
        // A source containing this effect would recursively record itself.
        var ancestor = parent
        while (ancestor != null) {
            if (ancestor === source) return false
            ancestor = ancestor.parent
        }
        return source !== this
    }

    private fun ensureGlass() {
        val source = sampleSource ?: return
        if (creating || failedForSource || !validSource(source) || width <= 0 || height <= 0) return
        if (glassReady) return
        creating = true
        val created = runCatching {
            val nextConfig = createConfig()
            val nextGlass = rendererFactory(context, nextConfig)
            config = nextConfig
            glass = nextGlass
            addView(nextGlass.view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            nextGlass.init(source)
            boundSource = source
        }.isSuccess
        creating = false
        if (!created) {
            failedForSource = true
            removeGlass()
        } else {
            onGlassReadyChanged?.invoke(true)
            invalidate()
        }
    }

    /** Config.updateParameters() in the real core1.0.3 library records the source immediately.
     * Coalesce a batch of setters into one animation-frame update, and skip unchanged values.
     * Its own attached pre-draw listener still refreshes the actual moving backdrop. */
    private fun applyConfig() {
        val source = sampleSource ?: return
        if (!validSource(source) || failedForSource) return
        if (glass == null) {
            ensureGlass()
            return
        }
        if (!configScheduled) {
            configScheduled = true
            postOnAnimation(configureFrame)
        }
    }

    private fun applyConfigNow() {
        val source = sampleSource ?: return
        if (!validSource(source) || !glassReady || failedForSource) return
        val updated = runCatching {
            config?.configure(overrides())
            glass?.updateParameters()
            invalidate()
        }.isSuccess
        if (!updated) {
            // Repeated shader init/record failures must not create a permanent retry loop.
            failedForSource = true
            removeGlass()
        }
    }

    private fun removeGlass() {
        removeCallbacks(configureFrame)
        configScheduled = false
        val wasReady = glassReady
        val child = glass
        glass = null
        config = null
        boundSource = null
        child?.let { runCatching { removeView(it.view) } }
        if (wasReady) onGlassReadyChanged?.invoke(false)
    }

    private fun createConfig(): Config {
        return Config().apply {
            configure(overrides())
        }
    }

    private fun overrides(): Config.Overrides {
        val width = width.coerceAtLeast(1)
        val height = height.coerceAtLeast(1)
        val shaderCornerRadius = effectiveShaderCornerRadius(width, height)
        val shaderRefractionHeight = effectiveRefractionHeight(width, height)
        return Config.Overrides()
            .noFilter()
            .contrast(0f)
            .whitePoint(0f)
            .chromaMultiplier(1f)
            .blurRadius(blurRadius)
            .cornerRadius(shaderCornerRadius)
            .refractionHeight(shaderRefractionHeight)
            .refractionOffset(-refractionOffset)
            .tintAlpha(tintAlpha)
            .tintColorRed(tintColorRed)
            .tintColorGreen(tintColorGreen)
            .tintColorBlue(tintColorBlue)
            .dispersion(dispersion)
            .size(width, height)
    }

    private fun effectiveShaderCornerRadius(width: Int, height: Int): Float {
        val maxRadius = height / 2f
        return cornerRadius.coerceIn(0f, maxRadius)
    }

    private fun effectiveRefractionHeight(width: Int, height: Int): Float {
        if (!pixelSafePill || width <= height * 2) {
            return refractionHeight
        }
        val maxSafeHeight = height * 0.42f
        return refractionHeight.coerceAtMost(maxSafeHeight.coerceAtLeast(1f))
    }
}
