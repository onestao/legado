package io.legado.app.ui.book.read.config

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleOwner
import io.legado.app.R
import io.legado.app.ui.book.read.smoothPlayerBackdropAcquisition
import io.legado.app.BuildConfig
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.model.ReadAloud
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.rememberUiGlassBlurStrength
import io.legado.app.lib.theme.rememberUiReaderGlassOpacity
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.rememberUiGlassSurface
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.AppPredictiveBackHandler
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoBackdrop
import io.legado.app.ui.widget.compose.LegadoBackdropLayer
import io.legado.app.ui.widget.compose.legadoBackdropInteraction
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.ui.widget.compose.safeBackdropTint
import java.util.function.Consumer
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.SliderDefaults as MiuixSliderDefaults

internal fun applyPopupWindowSize(window: Window, width: Int) {
    window.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}

/** Register Back on the actual hosting window, not the Activity behind a ComponentDialog. */
@Composable
private fun InlineSpeechRateBackHandler(onDismiss: () -> Unit) {
    val view = LocalView.current
    val latestDismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(view) {
        var callback: OnBackPressedCallback? = null
        fun unregister() {
            callback?.remove()
            callback = null
        }
        fun register() {
            if (callback != null) return
            val owner = view.findViewTreeOnBackPressedDispatcherOwner() ?: return
            val next = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = latestDismiss()
            }
            val dispatcher = owner.onBackPressedDispatcher
            if (owner is LifecycleOwner) dispatcher.addCallback(owner, next)
            else dispatcher.addCallback(next)
            callback = next
        }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = register()
            override fun onViewDetachedFromWindow(v: View) = unregister()
        }
        // The Activity and ComponentDialog install this owner in their own view tree.
        // Wait for attach when necessary; do not accidentally route to a parent Activity.
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) register()
        onDispose {
            view.removeOnAttachStateChangeListener(listener)
            unregister()
        }
    }
}

/** One real system dialog window. Compose 1.12 does not expose the newer backgroundBlurRadius/windowShape properties. */
@Composable
internal fun SpeechRatePopupDialog(onDismiss: () -> Unit, content: @Composable (Window) -> Unit) =
    SpeechRatePopupDialog(onDismiss, inlineHost = false) { window, _ -> content(checkNotNull(window)) }

@Composable
internal fun SpeechRatePopupDialog(onDismiss: () -> Unit, inlineHost: Boolean,
    inlineBackdrop: LegadoBackdrop? = null, predictiveDestination: Any? = null,
    content: @Composable (Window?, LegadoBackdrop?) -> Unit) =
    PlayerControlPopupDialog(onDismiss, inlineHost, inlineBackdrop, "语速设置", "关闭语速设置",
        predictiveDestination = predictiveDestination, content = content)

/** Numeric debug evidence only: actual local modal source/consumer state, exact tint
 * policy and foreground roles. Never expose the source pixels or user text here. */
internal data class RatePopupOpticsSnapshot(
    val captures:Int, val consumerDraws:Int, val rendered:Boolean,
    val currentStatic:Boolean, val captureRect:IntRect?, val recordedSize:IntSize?,
    val captureBudget:Int, val tintArgb:Int?, val foregrounds:List<Int>
)
internal val RatePopupOpticsDiagnosticsKey =
    SemanticsPropertyKey<() -> RatePopupOpticsSnapshot>("RatePopupOpticsDiagnostics")

/** Numeric presentation evidence only, scoped to debug native tests. */
internal val InlineRateBackPreviewKey = SemanticsPropertyKey<PredictiveBackPreview>("InlineRateBackPreview")
internal val RatePopupInlineScrimAlphaKey = SemanticsPropertyKey<Float>("RatePopupInlineScrimAlpha")
/** Debug-only evidence of the exact application callback passed to the native
 * action. A detached Compose clickable's semantic wrapper is not a callable
 * action: it may read a missing CompositionLocal before reaching onClick.
 * This is a private diagnostic property, never an accessibility action. */
internal val RatePopupRetainedActionKey = SemanticsPropertyKey<() -> Unit>("RatePopupRetainedAction")

private fun Modifier.ratePopupActionEvidence(action: () -> Unit): Modifier =
    if (BuildConfig.DEBUG) semantics { this[RatePopupRetainedActionKey] = action } else this

private val LocalInlineRateBackActive = staticCompositionLocalOf { false }

/** Non-optical shared popup host. Each caller supplies its actual action names. */
@Composable
internal fun PlayerControlPopupDialog(onDismiss: () -> Unit, inlineHost: Boolean,
    inlineBackdrop: LegadoBackdrop? = null, modalLabel: String, dismissLabel: String,
    predictiveDestination: Any? = null, content: @Composable (Window?, LegadoBackdrop?) -> Unit) {
    if (inlineHost) {
        // A real in-place modal, sibling of the caller's actual recorded page content.
        // A separate ComponentDialog has a different window token and cannot use this source.
        // Only the explicitly admitted retained-underlay route uses native progress.
        // Other inline and separate-window callers keep the exact original Back path.
        val preview = if (predictiveDestination != null) {
            AppPredictiveBackHandler(enabled = true, destinationKey = predictiveDestination,
                onBack = onDismiss)
        } else {
            InlineSpeechRateBackHandler(onDismiss)
            PredictiveBackPreview.Idle
        }
        val retainedProgress = if (preview.active) preview.progress else 0f
        val scrimAlpha = .22f * (1f - retainedProgress)
        val focus = remember { FocusRequester() }
        LaunchedEffect(focus) { focus.requestFocus() }
        Box(Modifier.fillMaxSize().testTag("speed-popup-inline-host").semantics {
            dialog()
            paneTitle = modalLabel
            isTraversalGroup = true
            if (BuildConfig.DEBUG) {
                this[RatePopupInlineScrimAlphaKey] = scrimAlpha
                if (predictiveDestination != null) this[InlineRateBackPreviewKey] = preview
            }
        }.then(if (predictiveDestination != null) Modifier.pointerInput(preview.active) {
            if (preview.active) {
                // The prior page is only a visual preview, not a second interaction
                // target. Keep this full-screen shield while Android owns the gesture.
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        } else Modifier)) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = scrimAlpha))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClickLabel = dismissLabel, onClick = { if (!preview.active) onDismiss() }))
            // Padding belongs to the actual hosting Box: ordinary child width/height
            // modifiers must obey these reduced constraints in split-screen/landscape.
            Box(Modifier.align(Alignment.Center).padding(horizontal = 16.dp, vertical = 24.dp)
                .focusRequester(focus).focusable()
                // Fade the actual bounded modal against its actual retained sibling.
                // Keep its coordinates and dimensions fixed: moving/scaling the
                // glass consumer would change the source sample geometry mid-gesture.
                // No additional backdrop, image or prior-page composition is created.
                .then(if (preview.active) Modifier.graphicsLayer { alpha = 1f - retainedProgress } else Modifier)
                .pointerInput(Unit) {
                    // Make the panel's blank space a hit-test target too; never pass a
                    // pointer through to the scrim or playback controls underneath it.
                    // Observe at Final without eating the panel's real slider/buttons.
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Final)
                    }
                }) {
                    CompositionLocalProvider(LocalInlineRateBackActive provides preview.active) {
                        content(null, inlineBackdrop)
                    }
                }
        }
        return
    }
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val render by rememberUpdatedState(content)
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val width = with(density) { speedPopupWidthDp(config.screenWidthDp).dp.roundToPx() }
    // Create only on explicit entry; dispose the single native window and its composition on close.
    DisposableEffect(context, width) {
        val dialog = ComponentDialog(context, R.style.Theme_Legado_SpeedPopup)
        val window = checkNotNull(dialog.window)
        val host = ComposeView(dialog.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { render(window, null) } }
        }
        dialog.setContentView(host)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { dismiss() }
        dialog.show()
        applyPopupWindowSize(window, width)
        onDispose {
            dialog.setOnDismissListener(null)
            host.disposeComposition()
            dialog.dismiss()
        }
    }
}

/** Set a window-level background, not a bitmap copy or blur effect applied to the reader tree.
 * https://source.android.com/docs/core/display/window-blurs
 */
@Composable
private fun SpeedPopupWindowBackground(window: Window, style: AppDialogStyle,
    translucent: SpeedPopupColors, solid: SpeedPopupColors): Boolean {
    val context = LocalContext.current
    val density = LocalDensity.current
    val cornerPx = with(density) { style.panelRadius.toPx() }
    val strength = rememberUiGlassBlurStrength()
    val blurPx = with(density) { strength.blurDp.dp.roundToPx() }.coerceAtMost(96)
    val design = rememberUiDesignSettings()
    val eligible = speedPopupGlassAllowed(Build.VERSION.SDK_INT, AppConfig.isEInkMode,
        design.glass && strength != UiGlassBlurStrength.OFF, true) &&
        translucent.translucent
    val opaqueSurface = solid.surface
    var glassActive by remember(window) { mutableStateOf(false) }
    DisposableEffect(window, eligible, cornerPx, blurPx, translucent.surface, opaqueSurface) {
        val shape = GradientDrawable().apply { cornerRadius = cornerPx }
        val manager = window.context.getSystemService(WindowManager::class.java)
        var disposed = false
        fun update(systemEnabled: Boolean) {
            if (disposed) return
            // Surface remains opaque unless every vendor Window call succeeds.
            val blur = eligible && systemEnabled
            val success = runCatching {
                if (Build.VERSION.SDK_INT >= 31)
                    window.setBackgroundBlurRadius(if (blur) blurPx else 0)
                shape.setColor(if (blur) translucent.surface else opaqueSurface)
                window.setBackgroundDrawable(shape)
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.setDimAmount(if (blur) .24f else .38f)
            }.isSuccess
            if (!success) {
                // OEM errors must not expose readable text on an unblurred transparent background.
                // Compose multiplies no blur effect and independently paints the opaque surface.
                runCatching { if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(0) }
                runCatching {
                    shape.setColor(opaqueSurface)
                    window.setBackgroundDrawable(shape)
                    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    window.setDimAmount(.38f)
                }
            }
            glassActive = blur && success
        }
        var listener: Consumer<Boolean>? = null
        // Default to opaque first; a platform without supported blur must never receive a translucent overlay.
        update(false)
        if (Build.VERSION.SDK_INT >= 31 && eligible && manager != null) {
            val candidate = Consumer<Boolean> { enabled -> update(enabled) }
            listener = candidate
            runCatching {
                manager.addCrossWindowBlurEnabledListener(window.context.mainExecutor, candidate)
                update(manager.isCrossWindowBlurEnabled)
            }.onFailure { update(false) }
        }
        onDispose {
            disposed = true
            // Restore the opaque background before dropping the listener/effect, without
            // writing Compose state during disposal or reusing a stale callback.
            runCatching {
                shape.setColor(opaqueSurface)
                window.setBackgroundDrawable(shape)
                window.setDimAmount(.38f)
            }
            if (Build.VERSION.SDK_INT >= 31) {
                listener?.let { callback -> runCatching { manager?.removeCrossWindowBlurEnabledListener(callback) } }
                runCatching { window.setBackgroundBlurRadius(0) }
            }
        }
    }
    return glassActive
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechRatePopupFrame(window: Window, title: String, valueLabel: String, onDismiss: () -> Unit,
    content: @Composable (AppDialogStyle) -> Unit) = SpeechRatePopupFrame(window, title, valueLabel, onDismiss, null, content)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechRatePopupFrame(window: Window?, title: String, valueLabel: String, onDismiss: () -> Unit,
    inlineBackdrop: LegadoBackdrop?, content: @Composable (AppDialogStyle) -> Unit) =
    PlayerControlPopupFrame(window, title, valueLabel, onDismiss, inlineBackdrop, "完成", R.drawable.ic_check,
        // Inline player dialogs share the independently adjustable PLAYER_SHEET
        // surface; standalone dialogs keep their pre-existing window behavior.
        readerOpacityPercent = if (window == null) rememberUiGlassSurface(UiGlassSurface.PLAYER_SHEET).opacityPercent
            else rememberUiReaderGlassOpacity(), content = content)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerControlPopupFrame(window: Window?, title: String, valueLabel: String, onDismiss: () -> Unit,
    inlineBackdrop: LegadoBackdrop?, closeLabel: String, closeIcon: Int,
    readerOpacityPercent: Int? = null,
    smoothAcquisition: Boolean = false,
    content: @Composable (AppDialogStyle) -> Unit) {
    val requested = rememberAppDialogStyle()
    val config = LocalConfiguration.current
    val palettes = remember(requested.surface, requested.fieldSurface, requested.primaryText,
        requested.secondaryText, requested.accent, requested.danger, readerOpacityPercent) {
        fun palette(allowGlass: Boolean) = SpeedPopupMaterial.resolve(
            requested.surface.toArgb(), requested.fieldSurface.toArgb(), requested.primaryText.toArgb(),
            requested.secondaryText.toArgb(), requested.accent.toArgb(), requested.danger.toArgb(), allowGlass, readerOpacityPercent)
        palette(true) to palette(false)
    }
    val windowGlass = if (window != null) SpeedPopupWindowBackground(window, requested, palettes.first, palettes.second)
        && readerOpacityPercent != 100 else false
    val localGlass = window == null && inlineBackdrop != null &&
        (readerOpacityPercent == null || (readerOpacityPercent in 0..99 && palettes.first.translucent))
    val glassActive = windowGlass || localGlass
    val paired = if (glassActive) palettes.first else palettes.second
    val style = requested.copy(
        surface = Color(paired.surface),
        fieldSurface = Color(paired.field),
        primaryText = Color(paired.primary),
        secondaryText = Color(paired.secondary),
        accent = Color(paired.accent),
        onAccent = Color(paired.onAccent),
        danger = Color(paired.danger)
    )
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = style.bodyFontFamily)) {
        val shape = RoundedCornerShape(style.panelRadius)
        val popupForegrounds = listOf(style.primaryText, style.secondaryText, style.accent, style.danger)
        val opaqueSurface = Color(palettes.second.surface)
        // Debug-only proof uses the same unknown black/white source bounds and actual
        // selected foregrounds as the material; PixelCopy is still required to show
        // the real text-bearing source passes through, not just a reported capability.
        val opticalEvidence = if (BuildConfig.DEBUG && localGlass && inlineBackdrop != null) {
            val tint = remember(opaqueSurface, popupForegrounds, style.surface.alpha, readerOpacityPercent) {
                safeBackdropTint(opaqueSurface, popupForegrounds, style.surface.alpha, emptyList(),
                    listOf(Color.Black, Color.White), readerOpacityPercent)
            }
            Modifier.semantics {
                this[RatePopupOpticsDiagnosticsKey] = {
                    val plan = inlineBackdrop.recordedPlan
                    RatePopupOpticsSnapshot(inlineBackdrop.captureCount, inlineBackdrop.consumerDrawCount,
                        inlineBackdrop.renderedThisPass, inlineBackdrop.isCurrentStaticCaptureForTest(),
                        plan?.rect, plan?.recorded, inlineBackdrop.capturePixelBudget,
                        tint?.toArgb(), popupForegrounds.map { it.toArgb() })
                }
            }
        } else Modifier
        val frame = Modifier.width(speedPopupWidthDp(config.screenWidthDp).dp)
            .heightIn(max = speedPopupHeightDp(config.screenHeightDp).dp)
            .testTag("speed-popup-frame").then(opticalEvidence)
            .legadoBackdropInteraction(if (readerOpacityPercent == null) inlineBackdrop else inlineBackdrop.takeIf { localGlass })
        Box(frame) {
        if (localGlass) {
            val layer = if (smoothAcquisition) Modifier.matchParentSize().smoothPlayerBackdropAcquisition(
                inlineBackdrop, shape, opaqueSurface) else Modifier.matchParentSize()
            LegadoBackdropLayer(layer, inlineBackdrop, shape,
            containerColor = opaqueSurface, foregrounds = popupForegrounds, tintAlpha = style.surface.alpha,
            readerOpacityPercent = readerOpacityPercent)
        }
        Surface(modifier = Modifier.fillMaxWidth(),
            color = if (glassActive) Color.Transparent else style.surface,
            shape = shape,
            border = if (localGlass) null else BorderStroke(1.dp, style.stroke)) {
            Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, color = style.primaryText, modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, fontFamily = style.titleFontFamily,
                        fontSize = 21.sp, fontWeight = FontWeight(650))
                    val focus = SpeedPopupMaterial.focus(style.fieldSurface.toArgb(), requested.accent.toArgb())
                    if (valueLabel.isNotBlank()) Text(valueLabel, color = Color(focus.second), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.widthIn(max = 124.dp).background(Color(focus.first), RoundedCornerShape(12.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp).testTag("speed-popup-value"),
                        fontSize = if (valueLabel == "跟随系统") 16.sp else 24.sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, maxLines = 2)
                    RatePopupIcon(closeIcon, closeLabel, "speed-popup-close", style,
                        enabled = !LocalInlineRateBackActive.current, emphasized = true, onClick = onDismiss)
                }
                // Bounded scroll, including advanced controls; the close action remains outside it.
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .testTag("speed-popup-scroll"), verticalArrangement = Arrangement.spacedBy(6.dp)) { content(style) }
            }
        }
        }
    }
}

/** Real Material icon buttons with an explicit 48dp hit box; icon artwork is 20dp. */
@Composable
internal fun RatePopupIcon(icon: Int, label: String, tag: String, style: AppDialogStyle,
    enabled: Boolean = true, onClick: () -> Unit) = RatePopupIcon(icon, label, tag, style, enabled, false, onClick)

@Composable
internal fun RatePopupIcon(icon: Int, label: String, tag: String, style: AppDialogStyle,
    enabled: Boolean = true, emphasized: Boolean, onClick: () -> Unit) {
    val isMaterial = !AppConfig.isEInkMode && rememberUiDesignSettings().engine == UiDesignEngine.MATERIAL_EXPRESSIVE
    val confirmBackground = if (isMaterial) MaterialTheme.colorScheme.primaryContainer else style.accent
    val confirmForeground = if (isMaterial) MaterialTheme.colorScheme.onPrimaryContainer else style.onAccent
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(42.dp).background(
            if (emphasized) confirmBackground else style.fieldSurface.copy(alpha = if (enabled) .67f else .35f),
            CircleShape))
        AppChromeIconAction(iconRes = icon, label = label,
            tint = if (emphasized) confirmForeground else style.primaryText,
            onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag).then(
                if (BuildConfig.DEBUG && (tag == "speed-global-plus" || tag == "speed-global-reset" ||
                    tag == "speed-popup-close")) Modifier.ratePopupActionEvidence(onClick) else Modifier))
    }
}

/** Preserve actual native gesture/semantics/steps; replace only the oversized visual rail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactRateSlider(value: Float, onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit, style: AppDialogStyle, valueRange: ClosedFloatingPointRange<Float>,
    steps: Int, enabled: Boolean = true, modifier: Modifier = Modifier,
    label: String, valueLabel: String) {
    val slider = modifier.fillMaxWidth().semantics {
        contentDescription = label
        stateDescription = valueLabel
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(.001f)).coerceIn(0f, 1f)
    val focus = SpeedPopupMaterial.focus(style.fieldSurface.toArgb(), rememberAppDialogStyle().accent.toArgb())
    val thumbColor = if (enabled) Color(focus.second) else style.secondaryText.copy(alpha = .50f)
    val trackColor = if (enabled) Color(focus.first) else style.secondaryText.copy(alpha = .20f)
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        MiuixSlider(value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
            modifier = slider.heightIn(min = 48.dp).drawWithContent {
                drawContent()
                val radius = 6.dp.toPx()
                val position = (size.width * if (rtl) 1f - fraction else fraction)
                    .coerceIn(radius, (size.width - radius).coerceAtLeast(radius))
                drawCircle(thumbColor, radius = radius, center = Offset(position, size.height / 2f))
            }, valueRange = valueRange, steps = steps, enabled = enabled, height = 5.dp, showKeyPoints = false,
            colors = MiuixSliderDefaults.sliderColors(foregroundColor = thumbColor,
                backgroundColor = trackColor, thumbColor = thumbColor,
                disabledForegroundColor = thumbColor, disabledBackgroundColor = trackColor,
                disabledThumbColor = thumbColor))
    } else {
        val nativeState = remember(valueRange, steps) { SliderState(value, steps, valueRange) }
        nativeState.value = value
        Slider(state = nativeState, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
            modifier = slider.heightIn(min = 48.dp), enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = thumbColor, activeTrackColor = thumbColor),
            thumb = { Box(Modifier.size(14.dp).clip(CircleShape).background(thumbColor)) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                    val rounded = CornerRadius(size.height / 2f)
                    drawRoundRect(trackColor, cornerRadius = rounded)
                    val activeWidth = size.width * fraction
                    if (activeWidth > 0f) drawRoundRect(thumbColor,
                        topLeft = Offset(if (rtl) size.width - activeWidth else 0f, 0f),
                        size = Size(activeWidth, size.height), cornerRadius = rounded)
                }
            })
    }
}

@Composable
internal fun RatePopupRangeLabels(min: String, middle: String, max: String, style: AppDialogStyle) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(min, middle, max).forEach { Text(it, color = style.secondaryText,
            style = MaterialTheme.typography.labelSmall) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlobalSpeechRateDialog(rate: Int, followSystem: Boolean, onApply: (Int, Boolean) -> Unit, onDismiss: () -> Unit,
    route: SpeechRoute? = ReadAloud.speechRoute) = GlobalSpeechRateDialog(rate, followSystem, onApply, onDismiss,
    route, inlineHost = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlobalSpeechRateDialog(rate: Int, followSystem: Boolean, onApply: (Int, Boolean) -> Unit, onDismiss: () -> Unit,
    route: SpeechRoute? = ReadAloud.speechRoute, inlineHost: Boolean,
    inlineBackdrop: LegadoBackdrop? = null) {
    // Scope is global (not the selected role or engine correction); slider commits only on release.
    var draft by remember { mutableStateOf(rate.coerceIn(25, 500)) }
    var sliderEdited by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(followSystem) }
    // A stable token for this actual global-rate modal instance, not a mutable
    // rate, voice, localized title or current playback chapter.
    val predictiveDestination = remember { Any() }
    SpeechRatePopupDialog(onDismiss, inlineHost, inlineBackdrop,
        predictiveDestination = predictiveDestination.takeIf { inlineHost }) { window, backdrop ->
        val previewActive = LocalInlineRateBackActive.current
        val latestPreviewActive by rememberUpdatedState(previewActive)
        // Guard retained accessibility/keyboard callbacks as well as the visual
        // pointer shield. A previously composed action sees the current lease.
        fun apply(value: Int, system: Boolean) {
            if (latestPreviewActive) return
            draft = value.coerceIn(25, 500)
            sliderEdited = false
            follow = system
            onApply(draft, follow)
        }
        val valueLabel = if (follow) "跟随系统" else GlobalSpeechRateScale.format(draft)
        SpeechRatePopupFrame(window, "全局语速", valueLabel,
            { if (!latestPreviewActive) onDismiss() }, backdrop) { style ->
            val actionColors = ButtonDefaults.textButtonColors(contentColor = style.accent,
                disabledContentColor = style.secondaryText.copy(alpha = .65f))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("跟随系统语速", color = style.primaryText, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f))
                LegadoMiuixSwitch(follow, { apply(draft, it) }, style.toMiuixPalette(),
                    Modifier.testTag("speed-global-follow"), enabled = !previewActive)
            }
            if (follow) Text("仅系统直读跟随；其他音源默认 1.00×。", color = style.secondaryText,
                style = MaterialTheme.typography.bodySmall)
            val main = GlobalSpeechRateScale.main
            CompactRateSlider(value = GlobalSpeechRateScale.nearestMainIndex(draft).toFloat(),
                onValueChange = { raw ->
                    if (!latestPreviewActive) {
                        val index = raw.roundToInt().coerceIn(0, main.lastIndex)
                        if (main[index] != draft) { draft = main[index]; sliderEdited = true }
                    }
                }, onValueChangeFinished = { if (!latestPreviewActive && sliderEdited && !follow) apply(draft, false) },
                style = style, valueRange = 0f..main.lastIndex.toFloat(), steps = main.size - 2,
                enabled = !previewActive && !follow, modifier = Modifier.testTag("speed-global-slider"),
                label = "全局语速", valueLabel = valueLabel)
            RatePopupRangeLabels("0.50×", "1.00×", "2.00×", style)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RatePopupIcon(R.drawable.ic_reduce, "减一档", "speed-global-minus", style,
                    enabled = !previewActive && !follow && GlobalSpeechRateScale.step(draft, -1) != draft) {
                    apply(GlobalSpeechRateScale.step(draft, -1), false)
                }
                RatePopupIcon(R.drawable.ic_add, "加一档", "speed-global-plus", style,
                    enabled = !previewActive && !follow && GlobalSpeechRateScale.step(draft, 1) != draft) {
                    apply(GlobalSpeechRateScale.step(draft, 1), false)
                }
                RatePopupIcon(R.drawable.ic_restore, "恢复 1.00×", "speed-global-reset", style, enabled = !previewActive) {
                    apply(AppConfig.defaultSpeechRatePercent, false)
                }
                Spacer(Modifier.weight(1f))
                val advancedAction: () -> Unit = { if (!latestPreviewActive) advanced = !advanced }
                TextButton(onClick = advancedAction, enabled = !previewActive && !follow, colors = actionColors,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-global-advanced")
                        .ratePopupActionEvidence(advancedAction),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
                    Text(if (advanced) "收起" else "高级", style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium)
                    Icon(painterResource(if (advanced) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                        contentDescription = if (advanced) "收起高级档位" else "展开高级档位", modifier = Modifier.size(18.dp))
                }
            }
            if (advanced && !follow) {
                val choices = (GlobalSpeechRateScale.advancedLow + GlobalSpeechRateScale.advancedHigh)
                    .filter { GlobalSpeechRateScale.advancedAllowed(route, it) }
                if (choices.isEmpty()) Text("当前音源无可确认高级档位", color = style.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    choices.forEach { percent ->
                        TextButton(onClick = { apply(percent, false) }, enabled = !previewActive, colors = actionColors,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("speed-global-advanced-$percent"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                            Text(GlobalSpeechRateScale.format(percent))
                        }
                    }
                }
            }
        }
    }
}
