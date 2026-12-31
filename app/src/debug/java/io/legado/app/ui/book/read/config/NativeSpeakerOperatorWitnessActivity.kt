package io.legado.app.ui.book.read.config

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.BuildConfig
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import io.legado.app.lib.theme.LocalUiDesignSettings
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.compose.LegadoComposeTheme

/**
 * DEBUG ONLY. Explicit physical operator witness when the dedicated emulator's
 * instrumentation launcher is unavailable. No provider/synthesis/DB/prefs,
 * no real voice data, no automatic touches or fake popup. Positive callback
 * receipt is not proof an operator tapped a disabled control; that observation
 * must be recorded independently before and after the actual physical touch.
 */
class NativeSpeakerOperatorWitnessActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "NativeSpeakerWitness"
        private const val EXTRA_FIXTURE = "legadoNativeSpeakerWitness"
        private const val EXTRA_FINGERPRINT = "legadoNativeSpeakerFingerprint"
        private const val FIXTURE = "disposable-emulator-only"
        private val expected = listOf("preview:a", "preview:a", "tune:a",
            "toggle:a", "remove:b", "toggle:b", "toggle:gone")
        private val steps = listOf("试听 冰糖", "停止试听 冰糖", "调音 冰糖",
            "管理 冰糖 → 停用", "管理 白桦 → 从本地目录移除", "恢复 白桦", "恢复 gone")
    }

    private data class Variant(val engine: UiDesignEngine, val width: Int, val large: Boolean) {
        val label: String get() = "${engine.name} ${width}dp ${if (large) "大字" else "常规"}"
    }
    private val variants = listOf(Variant(UiDesignEngine.MATERIAL_EXPRESSIVE, 360, false),
        Variant(UiDesignEngine.MIUIX, 360, false), Variant(UiDesignEngine.MIUIX, 280, true))

    private fun admitted(): Boolean {
        val fingerprint = intent.getStringExtra(EXTRA_FINGERPRINT)
        return BuildConfig.DEBUG && packageName == "io.legado.app.tts.test" &&
            android.os.Process.myUid() == applicationInfo.uid &&
            Build.VERSION.SDK_INT == 35 && intent.getStringExtra(EXTRA_FIXTURE) == FIXTURE &&
            !fingerprint.isNullOrBlank() && fingerprint.length <= 256 && fingerprint == Build.FINGERPRINT &&
            ReadBook.book == null && !BaseReadAloudService.isRun && !AudioPlayService.isRun &&
            !AppConfig.isEInkMode
    }

    private fun failClosed() {
        Log.w(TAG, "HOLD_OPERATOR_WITNESS_ADMISSION")
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!admitted()) {
            failClosed()
            return
        }
        // No display adjustment or global configuration write. Operator must ensure
        // the actual dedicated viewport can display the normal 360dp witness.
        val dm = resources.displayMetrics
        if (dm.widthPixels + 1 < 360f * dm.density) {
            Log.w(TAG, "HOLD_OPERATOR_WITNESS_VIEWPORT")
            finish()
            return
        }
        Log.i(TAG, "ADMITTED_OPERATOR_WITNESS_SYNTHETIC_UI_ONLY")
        setContentView(ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                var variantIndex by remember { mutableStateOf(0) }
                val variant = variants[variantIndex]
                // Keyed local states deliberately do not survive Activity recreation.
                key(variantIndex) {
                    CompositionLocalProvider(
                        LocalUiDesignSettings provides UiDesignSettings(engine = variant.engine, glass = false)
                    ) {
                        LegadoComposeTheme {
                            val nativeDensity = LocalDensity.current.density
                            CompositionLocalProvider(
                                LocalDensity provides Density(nativeDensity, if (variant.large) 1.5f else 1f)
                            ) {
                                var playing by remember { mutableStateOf<String?>(null) }
                                var observed by remember { mutableStateOf(emptyList<String>()) }
                                var pendingCallbacks by remember { mutableStateOf(0) }
                                var fault by remember { mutableStateOf(false) }
                                var widthVerified by remember { mutableStateOf(false) }
                                fun event(value: String) {
                                    // These fixed values are synthetic callbacks only.
                                    if (!admitted() || !widthVerified) {
                                        fault = true
                                        Log.w(TAG, "HOLD_OPERATOR_WITNESS_ADMISSION_CHANGED")
                                        return
                                    }
                                    if (value.endsWith(":legacy")) pendingCallbacks++
                                    if (fault || expected.getOrNull(observed.size) != value) {
                                        fault = true
                                        Log.w(TAG, "HOLD_OPERATOR_WITNESS_UNEXPECTED_CALLBACK variant=${variant.label} event=${value}")
                                    }
                                    observed = observed + value
                                    Log.i(TAG, "OPERATOR_WITNESS_CALLBACK variant=${variant.label} event=${value} count=${observed.size}")
                                }
                                val complete = widthVerified && !fault && pendingCallbacks == 0 && observed == expected && playing == null
                                LaunchedEffect(complete) {
                                    if (complete) Log.i(TAG,
                                        "OPERATOR_WITNESS_POSITIVE_SEQUENCE_COMPLETE variant=${variant.label} pendingCallbackCount=0")
                                }
                                val colors = rememberTtsPluginColors()
                                val active = remember { PluginSpeakerManagementItem("a", voice("a", "冰糖"), PluginSpeakerStatus.ENABLED) }
                                val disabled = remember { PluginSpeakerManagementItem("b", voice("b", "白桦"), PluginSpeakerStatus.DISABLED) }
                                val vanished = remember { PluginSpeakerManagementItem("gone", null, PluginSpeakerStatus.REMOVED) }
                                val pending = remember { PluginSpeakerManagementItem("legacy", voice("legacy", "历史音色"), PluginSpeakerStatus.ENABLED) }
                                Column(Modifier.fillMaxSize().background(colors.page).verticalScroll(rememberScrollState())) {
                                    Column(Modifier.padding(8.dp)) {
                                        Text("测试专用 · 本地合成回调", color = colors.text, fontSize = 14.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("组 ${variantIndex + 1}/${variants.size} · ${variant.label}", color = colors.text, fontSize = 13.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("正向回调：${observed.size}/${expected.size} · 当前试听：${playing ?: "无"}",
                                            color = colors.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("待核对回调：${pendingCallbacks}（需实际点按前后检查）",
                                            color = colors.subText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("最近回调：${observed.lastOrNull() ?: "无"}",
                                            color = colors.subText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(when {
                                            fault -> "HOLD：操作顺序、布局或回调不符"
                                            !widthVerified -> "等待真实布局"
                                            complete -> "正向回调通过；请独立记录待核对行实际点按"
                                            else -> "下一步：${steps[observed.size]}"
                                        }, color = if (fault) colors.danger else colors.text, fontSize = 13.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    // Actual same production row/action/real popup, no replacement controls.
                                    Column(Modifier.width(variant.width.dp).onSizeChanged { size ->
                                        if (size.width > 0) {
                                            val exact = kotlin.math.abs(size.width - variant.width * nativeDensity) <= 2f
                                            widthVerified = exact
                                            if (!exact) {
                                                fault = true
                                                Log.w(TAG, "HOLD_OPERATOR_WITNESS_CLIPPED_WIDTH variant=${variant.label} actualPx=${size.width}")
                                            } else Log.i(TAG, "OPERATOR_WITNESS_REAL_WIDTH variant=${variant.label} actualPx=${size.width}")
                                        }
                                    }) {
                                        listOf(active, disabled, vanished, pending).forEach { item ->
                                            PluginSpeakerManagementRow(item, emptyList(), colors, busy = false,
                                                previewing = playing == item.code, pendingReview = item.code == "legacy",
                                                onPreview = {
                                                    event("preview:${item.code}")
                                                    playing = if (playing == item.code) null else item.code
                                                },
                                                onTune = { event("tune:${item.code}") },
                                                onToggle = { event("toggle:${item.code}") },
                                                onRemove = { event("remove:${item.code}") })
                                        }
                                    }
                                    if (complete && variantIndex < variants.lastIndex) {
                                        TextButton(onClick = {
                                            if (complete && admitted()) {
                                                Log.i(TAG, "OPERATOR_WITNESS_OPERATOR_ADVANCE variant=${variant.label}")
                                                variantIndex++
                                            } else failClosed()
                                        }) { Text("下一组") }
                                    } else if (complete) {
                                        Text("三组正向回调已完成；待核对实际点按须由操作者独立记录",
                                            color = colors.text, fontSize = 13.sp,
                                            modifier = Modifier.padding(8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (!admitted()) failClosed()
    }

    private fun voice(code: String, name: String) =
        TtsVoicePackSpeaker("native-operator-fixture:${code}", "synthetic_native_speaker_witness",
            code, name, groupName = "合成音色")
}
