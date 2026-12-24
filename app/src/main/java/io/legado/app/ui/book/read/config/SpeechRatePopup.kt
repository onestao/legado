package io.legado.app.ui.book.read.config

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.lib.theme.UiGlassPolicy
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.AppDialogStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import java.util.function.Consumer
import kotlin.math.roundToInt

internal fun speedPopupWidthDp(screenWidthDp: Int): Int = (screenWidthDp - 32).coerceIn(1, 420)
internal fun speedPopupHeightDp(screenHeightDp: Int): Int = (screenHeightDp - 48).coerceIn(1, 560)

/** Deliberately stricter than other glass surfaces: the actual reader previously OOMed at a 256MiB heap. */
internal fun speedPopupGlassAllowed(sdk: Int, eInk: Boolean, lowRam: Boolean, memoryClass: Int,
    enabled: Boolean, animationsEnabled: Boolean, crossWindowBlurEnabled: Boolean): Boolean =
    UiGlassPolicy.allowed(sdk, eInk, lowRam, enabled) && memoryClass >= 384 &&
        animationsEnabled && crossWindowBlurEnabled

internal fun applyPopupWindowSize(window: Window, width: Int) {
    window.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}

/** One real system dialog window. Compose 1.12 does not expose the newer backgroundBlurRadius/windowShape properties. */
@Composable
internal fun SpeechRatePopupDialog(onDismiss: () -> Unit, content: @Composable (Window) -> Unit) {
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
            setContent { LegadoComposeTheme { render(window) } }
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
private fun SpeedPopupWindowBackground(window: Window, style: AppDialogStyle): Boolean {
    val context = LocalContext.current
    val density = LocalDensity.current
    val cornerPx = with(density) { style.panelRadius.toPx() }
    val blurPx = with(density) { 16.dp.roundToPx() }.coerceAtMost(48)
    val design = rememberUiDesignSettings()
    val am = context.getSystemService(ActivityManager::class.java)
    val eligible = speedPopupGlassAllowed(Build.VERSION.SDK_INT, AppConfig.isEInkMode,
        am?.isLowRamDevice ?: true, am?.memoryClass ?: 0, design.glass,
        Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled(), true)
    val opaqueSurface = style.surface.copy(alpha = 1f)
    var glassActive by remember(window) { mutableStateOf(false) }
    DisposableEffect(window, eligible, cornerPx, blurPx, opaqueSurface) {
        val shape = GradientDrawable().apply { cornerRadius = cornerPx }
        val manager = window.context.getSystemService(WindowManager::class.java)
        var disposed = false
        fun update(systemEnabled: Boolean) {
            if (disposed) return
            // Surface remains opaque unless every vendor Window call succeeds.
            glassActive = false
            val blur = eligible && systemEnabled
            val success = runCatching {
                if (Build.VERSION.SDK_INT >= 31)
                    window.setBackgroundBlurRadius(if (blur) blurPx else 0)
                shape.setColor(opaqueSurface.copy(alpha = if (blur) .92f else 1f).toArgb())
                window.setBackgroundDrawable(shape)
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.setDimAmount(if (blur) .24f else .38f)
            }.isSuccess
            if (!success) {
                // OEM errors must not expose readable text on an unblurred transparent background.
                // Compose multiplies no blur effect and independently paints the opaque surface.
                runCatching { if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(0) }
                runCatching {
                    shape.setColor(opaqueSurface.toArgb())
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
            runCatching {
                manager.addCrossWindowBlurEnabledListener(window.context.mainExecutor, candidate)
                listener = candidate
                update(manager.isCrossWindowBlurEnabled)
            }.onFailure { update(false) }
        }
        onDispose {
            disposed = true
            if (Build.VERSION.SDK_INT >= 31) {
                listener?.let { callback -> runCatching { manager?.removeCrossWindowBlurEnabledListener(callback) } }
                runCatching { window.setBackgroundBlurRadius(0) }
            }
        }
    }
    return glassActive
}

@Composable
internal fun SpeechRatePopupFrame(window: Window, title: String, onDismiss: () -> Unit,
    content: @Composable () -> Unit) {
    val style = rememberAppDialogStyle()
    val config = LocalConfiguration.current
    val glassActive = SpeedPopupWindowBackground(window, style)
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = style.bodyFontFamily)) {
        Surface(modifier = Modifier.width(speedPopupWidthDp(config.screenWidthDp).dp)
            .heightIn(max = speedPopupHeightDp(config.screenHeightDp).dp).testTag("speed-popup-frame"),
            color = if (glassActive) Color.Transparent else style.surface.copy(alpha = 1f),
            shape = RoundedCornerShape(style.panelRadius), border = BorderStroke(1.dp, style.stroke)) {
            Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, color = style.primaryText, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
                    fontFamily = style.titleFontFamily)
                // Finite height, non-filling weight: small popups wrap, short screens scroll.
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .testTag("speed-popup-scroll"), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
                LegadoMiuixActionButton("完成", style.toMiuixPalette(), onDismiss,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("speed-popup-close"), primary = true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlobalSpeechRateDialog(rate: Int, followSystem: Boolean, onApply: (Int, Boolean) -> Unit, onDismiss: () -> Unit) {
    // Scope is global (not the selected role or engine correction); slider commits only on release.
    var draft by remember { mutableStateOf(rate.coerceIn(0, 45)) }
    var follow by remember { mutableStateOf(followSystem) }
    fun apply(value: Int, system: Boolean) {
        draft = value.coerceIn(0, 45)
        follow = system
        onApply(draft, follow)
    }
    SpeechRatePopupDialog(onDismiss) { window ->
        val style = rememberAppDialogStyle()
        SpeechRatePopupFrame(window, "全局语速", onDismiss) {
            Text("作用于全局默认朗读速度。音色与引擎校正仍单独保留。", color = style.secondaryText, fontSize = 13.sp)
            Text(if (follow) "跟随系统" else SpeechSpeedManager.formatMultiplier((draft + 5) / 10f),
                color = style.primaryText, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("跟随系统语速", color = style.primaryText, modifier = Modifier.weight(1f))
                LegadoMiuixSwitch(follow, { apply(draft,it) }, style.toMiuixPalette(),
                    Modifier.testTag("speed-global-follow"))
            }
            if (follow) Text("系统直读使用系统语速；其他音源使用默认 1.00×。", color = style.secondaryText, fontSize = 12.sp)
            LegadoMiuixSlider(value = draft.toFloat(), onValueChange = { draft = it.roundToInt().coerceIn(0,45) },
                onValueChangeFinished = { apply(draft,false) }, valueRange = 0f..45f, steps = 44,
                enabled = !follow, palette = style.toMiuixPalette(),
                modifier = Modifier.fillMaxWidth().testTag("speed-global-slider"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { apply(draft - 1,false) }, enabled = !follow && draft > 0,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-global-minus")) { Text("−0.10×") }
                TextButton(onClick = { apply(draft + 1,false) }, enabled = !follow && draft < 45,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-global-plus")) { Text("+0.10×") }
                TextButton(onClick = { apply(AppConfig.defaultSpeechRate,false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-global-reset")) { Text("恢复 1.00×") }
            }
        }
    }
}
