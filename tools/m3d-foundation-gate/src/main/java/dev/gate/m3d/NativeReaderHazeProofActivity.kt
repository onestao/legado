package dev.gate.m3d

import android.os.Bundle
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.chrisbanes.haze.*
import dev.chrisbanes.haze.blur.*
import kotlin.math.roundToInt

class NativeReaderHazeProofActivity : ComponentActivity() {
    var requested by mutableFloatStateOf(0f)
        private set
    var swapped by mutableStateOf(false)
        private set
    @Volatile var observedProgress = 0f
        private set
    @Volatile var sourceAttached = false
        private set
    lateinit var contentView: MarkerView
        private set
    fun moveTo(value: Float) { require(value in 0f..1f); requested = value }
    fun swapRegions(value: Boolean) { swapped = value }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        contentView = MarkerView(this)
        setContent { Proof() }
    }
    @Composable private fun Proof() {
        val haze = rememberHazeState()
        val progress = remember { Animatable(0f) }
        val target = requested
        val p = progress.value
        val captureNeeded = target > 0f || p > 0f
        val railPx = with(LocalDensity.current) { 96.dp.roundToPx() }
        val style = remember { HazeBlurStyle {
            blurEnabled(true)
            blurRadius(24.dp)
            noiseFactor(0f)
            backgroundColor(Color.Transparent)
            colorEffects(emptyList())
            fallbackColorEffect(HazeColorEffect.tint(Color.Magenta))
        } }
        LaunchedEffect(target) { progress.animateTo(target, tween(1800, easing = LinearEasing)) }
        SideEffect { observedProgress = p }
        if (captureNeeded) DisposableEffect(haze) {
            sourceAttached = true
            onDispose { sourceAttached = false }
        }
        Box(Modifier.fillMaxSize().clipToBounds()) {
            Box(Modifier.fillMaxSize().then(if (captureNeeded) Modifier.hazeSource(haze) else Modifier)) {
                AndroidView(factory = { contentView }, modifier = Modifier.fillMaxSize(),
                    update = { it.setSwapped(swapped) })
            }
            if (captureNeeded) {
                val input = HazeInput.Sources(state = haze, retention = HazeSourceRetention.ClearWhenUnavailable)
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(96.dp)
                    .offset { IntOffset(0, ((p - 1f) * railPx).roundToInt()) }
                    .hazeBlur(input = input, style = style, performanceMode = HazePerformanceMode.Quality)) {
                    Box(Modifier.align(Alignment.BottomStart).size(12.dp, 8.dp).background(Color.White))
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(96.dp)
                    .offset { IntOffset(0, ((1f - p) * railPx).roundToInt()) }
                    .hazeBlur(input = input, style = style, performanceMode = HazePerformanceMode.Quality)) {
                    Box(Modifier.align(Alignment.TopStart).size(12.dp, 8.dp).background(Color.White))
                }
            }
        }
    }
    class MarkerView(context: Context) : View(context) {
        private val paint = Paint().apply { isAntiAlias = false }
        private var swapBands = false
        fun setSwapped(value: Boolean) { if (swapBands != value) { swapBands = value; invalidate() } }
        override fun onDraw(canvas: Canvas) {
            val stripe = maxOf(1, (4f * resources.displayMetrics.density).roundToInt())
            for (i in 0..width / stripe) {
                val x = i * stripe.toFloat()
                val g = if (i % 2 == 0) 0 else 255
                val warm = android.graphics.Color.rgb(255, g, 0)
                val cool = android.graphics.Color.rgb(0, g, 255)
                paint.color = if (swapBands) cool else warm
                canvas.drawRect(x, 0f, x + stripe, height / 2f, paint)
                paint.color = if (swapBands) warm else cool
                canvas.drawRect(x, height / 2f, x + stripe, height.toFloat(), paint)
            }
        }
    }
}
