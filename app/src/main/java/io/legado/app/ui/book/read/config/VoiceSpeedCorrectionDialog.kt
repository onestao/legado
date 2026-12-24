package io.legado.app.ui.book.read.config

import androidx.compose.foundation.layout.heightIn
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.DialogFragment
import androidx.activity.ComponentDialog
import android.app.Dialog
import android.view.Window
import androidx.compose.ui.platform.testTag
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeedCorrectionSource
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.model.ReadAloud
import io.legado.app.utils.ColorUtils
import kotlin.math.abs
import kotlin.math.roundToInt

data class VoiceSpeedTarget(
    val route: SpeechRoute,
    val engineName: String,
    val speakerName: String = "",
    val isFallback: Boolean = false,
    val isDirectSystemTts: Boolean = false,
    val pluginBaseSpeed: Float = 1.0f
)

private enum class SpeedEditScope {
    VOICE,
    ENGINE
}

class VoiceSpeedCorrectionDialogFragment : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        ComponentDialog(requireContext(), io.legado.app.R.style.Theme_Legado_SpeedPopup)

    override fun onStart() {
        super.onStart()
        val width = (speedPopupWidthDp(resources.configuration.screenWidthDp) * resources.displayMetrics.density).toInt()
        dialog?.window?.let { applyPopupWindowSize(it, width) }
        dialog?.setCanceledOnTouchOutside(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val args = arguments
        val target = VoiceSpeedTarget(
            route = SpeechRoute.fromJson(args?.getString(ARG_ROUTE_JSON)),
            engineName = args?.getString(ARG_ENGINE_NAME).orEmpty().ifBlank { "当前引擎" },
            speakerName = args?.getString(ARG_SPEAKER_NAME).orEmpty(),
            isFallback = args?.getBoolean(ARG_IS_FALLBACK, false) ?: false,
            isDirectSystemTts = args?.getBoolean(ARG_IS_DIRECT_SYS, false) ?: false,
            pluginBaseSpeed = args?.getFloat(ARG_PLUGIN_BASE_SPEED, 1.0f) ?: 1.0f
        )
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    dialog?.window?.let { window ->
                        VoiceSpeedCorrectionContent(window, target, ::dismissAllowingStateLoss) {
                            (parentFragment as? CallBack)?.onVoiceSpeedCorrectionChanged()
                        }
                    }
                }
            }
        }
    }

    interface CallBack { fun onVoiceSpeedCorrectionChanged() }

    companion object {
        private const val ARG_ROUTE_JSON = "routeJson"
        private const val ARG_ENGINE_NAME = "engineName"
        private const val ARG_SPEAKER_NAME = "speakerName"
        private const val ARG_IS_FALLBACK = "isFallback"
        private const val ARG_IS_DIRECT_SYS = "isDirectSys"
        private const val ARG_PLUGIN_BASE_SPEED = "pluginBaseSpeed"

        fun newInstance(target: VoiceSpeedTarget): VoiceSpeedCorrectionDialogFragment {
            return VoiceSpeedCorrectionDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_ROUTE_JSON, target.route.toJson())
                    putString(ARG_ENGINE_NAME, target.engineName)
                    putString(ARG_SPEAKER_NAME, target.speakerName)
                    putBoolean(ARG_IS_FALLBACK, target.isFallback)
                    putBoolean(ARG_IS_DIRECT_SYS, target.isDirectSystemTts)
                    putFloat(ARG_PLUGIN_BASE_SPEED, target.pluginBaseSpeed)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceSpeedCorrectionDialog(
    target: VoiceSpeedTarget,
    onDismiss: () -> Unit,
    onChanged: () -> Unit = {}
) {
    // Lock the actual route before its next spoken segment changes.
    val lockedOpenTarget = remember { target }
    SpeechRatePopupDialog(onDismiss) { window ->
        VoiceSpeedCorrectionContent(window, lockedOpenTarget, onDismiss, onChanged)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSpeedCorrectionContent(window: Window, target: VoiceSpeedTarget, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val style = rememberAppDialogStyle()
    val accent = style.accent
    val cardColor = style.fieldSurface.copy(alpha = 1f)
    val textColor = style.primaryText
    val subTextColor = style.secondaryText
    val dangerColor = style.danger
    val palette = style.toMiuixPalette()

    // Lock the editing target at open time so switching speakers on next sentence never shifts it.
    val lockedTarget = remember { target }
    val hasExplicitSpeaker = lockedTarget.route.toneID.isNotBlank()
    val metaVersion by TtsEngineMetadataStore.version.collectAsState()
    var editScope by remember {
        mutableStateOf(if (hasExplicitSpeaker) SpeedEditScope.VOICE else SpeedEditScope.ENGINE)
    }
    var followSystem by remember { mutableStateOf(AppConfig.ttsFlowSys) }

    val resolution = remember(lockedTarget, metaVersion) {
        SpeechSpeedManager.resolve(lockedTarget.route)
    }
    val currentScopeValue = when (editScope) {
        SpeedEditScope.VOICE -> resolution.voiceOverride ?: resolution.engineOverride ?: 1.00f
        SpeedEditScope.ENGINE -> resolution.engineOverride ?: 1.00f
    }
    val hasScopeOverride = when (editScope) {
        SpeedEditScope.VOICE -> resolution.voiceOverride != null
        SpeedEditScope.ENGINE -> resolution.engineOverride != null
    }
    var draftMultiplier by remember(editScope, currentScopeValue) {
        mutableFloatStateOf(SpeechSpeedManager.normalizeMultiplier(currentScopeValue))
    }

    fun commit(rawValue: Float) {
        val normalized = SpeechSpeedManager.normalizeMultiplier(rawValue)
        draftMultiplier = normalized
        when (editScope) {
            SpeedEditScope.VOICE -> SpeechSpeedManager.setVoiceCorrection(lockedTarget.route, normalized)
            SpeedEditScope.ENGINE -> SpeechSpeedManager.setEngineCorrection(lockedTarget.route, normalized)
        }
        ReadAloudConfigChangeNotifier.notifyRate()
        onChanged()
    }

    fun clearScope() {
        when (editScope) {
            SpeedEditScope.VOICE -> SpeechSpeedManager.clearVoiceCorrection(lockedTarget.route)
            SpeedEditScope.ENGINE -> SpeechSpeedManager.clearEngineCorrection(lockedTarget.route)
        }
        ReadAloudConfigChangeNotifier.notifyRate()
        onChanged()
    }

    val sourceLabel = when (resolution.source) {
        SpeedCorrectionSource.VOICE_OVERRIDE -> "仅此音色覆盖"
        SpeedCorrectionSource.ENGINE_DEFAULT -> "继承此引擎默认"
        SpeedCorrectionSource.INHERITED_NONE -> "未设置（1.00×）"
    }
    val globalLabel = if (followSystem) {
        "全局语速：跟随系统"
    } else {
        "全局语速：${GlobalSpeechRateScale.format(AppConfig.ttsSpeechRatePercent)}"
    }
    val speakerDisplay = lockedTarget.speakerName.ifBlank { lockedTarget.route.speakerName }
    val showFollowSystemWarning = followSystem && lockedTarget.isDirectSystemTts

    SpeechRatePopupFrame(window, "语速校正", onDismiss) {
                    Text("作用范围：当前引擎或音色（非全局）", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(buildList {
                        add(lockedTarget.engineName)
                        if (hasExplicitSpeaker && speakerDisplay.isNotBlank()) add(speakerDisplay)
                        if (lockedTarget.isFallback) add("回退音源")
                    }.joinToString(" · "), color = textColor, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text("已锁定本次调整目标；拖动结束或点击加减即生效。", color = subTextColor, fontSize = 13.sp)

                    LegadoMiuixCard(color = cardColor, contentColor = textColor,
                        cornerRadius = context.composeActionRadius(), modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(globalLabel, color = subTextColor, fontSize = 11.sp)
                            if (lockedTarget.route.engineType == SpeechRoute.ENGINE_PLUGIN &&
                                abs(lockedTarget.pluginBaseSpeed - 1.0f) > 0.005f
                            ) {
                                Text(
                                    "插件音色基准：${SpeechSpeedManager.formatMultiplier(lockedTarget.pluginBaseSpeed)}",
                                    color = subTextColor,
                                    fontSize = 11.sp
                                )
                            }
                            Text(
                                "生效校正：${SpeechSpeedManager.formatMultiplier(resolution.effectiveMultiplier)} · 来源：$sourceLabel",
                                color = accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    if (showFollowSystemWarning) {
                        Surface(
                            color = dangerColor.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(context.composeActionRadius()),
                            border = BorderStroke(1.dp, dangerColor.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "当前全局跟随系统语速，系统直读无法叠加校正。关闭全局跟随后生效。",
                                    color = dangerColor,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    AppConfig.ttsFlowSys = false
                                    followSystem = false
                                    // Existing global rate command already refreshes service; do not trigger AUDIO/replay.
                                    ReadAloud.upTtsSpeechRate(context)
                                    onChanged()
                                }) {
                                    Text("关闭全局跟随", color = dangerColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    if (hasExplicitSpeaker) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = editScope == SpeedEditScope.VOICE,
                                onClick = { editScope = SpeedEditScope.VOICE },
                                label = { Text("仅此音色") }
                            )
                            FilterChip(
                                selected = editScope == SpeedEditScope.ENGINE,
                                onClick = { editScope = SpeedEditScope.ENGINE },
                                label = { Text("此引擎默认") }
                            )
                        }
                    } else {
                        Text("作用范围：此引擎默认（无独立音色）", color = subTextColor, fontSize = 11.sp)
                    }

                    Text("当前设定：${SpeechSpeedManager.formatMultiplier(draftMultiplier)}",
                        color = textColor, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    // Correction is a multiplier, not the absolute global rate. Keep storage 0.05 grid.
                    val correctionSteps = listOf(50,55,65,70,75,80,85,90,95,100,105,110,120,125,135,145,155,180,200)
                    fun indexOfCorrection() = correctionSteps.indices.minByOrNull {
                        abs(correctionSteps[it] - draftMultiplier * 100f)
                    } ?: 9
                    var correctionEdited by remember(editScope,currentScopeValue) { mutableStateOf(false) }
                    fun adjacent(delta:Int): Float = if(delta<0)
                        (correctionSteps.lastOrNull{it < (draftMultiplier*100f).roundToInt()} ?: correctionSteps.first()) / 100f
                    else (correctionSteps.firstOrNull{it > (draftMultiplier*100f).roundToInt()} ?: correctionSteps.last()) / 100f
                    LegadoMiuixSlider(value = indexOfCorrection().toFloat(),
                        onValueChange = { value ->
                            val index = value.roundToInt().coerceIn(0,correctionSteps.lastIndex)
                            if(abs(correctionSteps[index]/100f-draftMultiplier)>0.001f) {draftMultiplier=correctionSteps[index]/100f; correctionEdited=true}
                        },
                        onValueChangeFinished = { if(correctionEdited){correctionEdited=false;commit(draftMultiplier)} },
                        valueRange = 0f..correctionSteps.lastIndex.toFloat(),
                        steps = correctionSteps.size-2, palette = palette, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { commit(adjacent(-1)) },
                            enabled = draftMultiplier > SpeechSpeedManager.MIN_CORRECTION + 0.001f,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("speed-correction-minus")) { Text("− 一档") }
                        TextButton(onClick = { commit(adjacent(1)) },
                            enabled = draftMultiplier < SpeechSpeedManager.MAX_CORRECTION - 0.001f,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("speed-correction-plus")) { Text("+ 一档") }
                        TextButton(enabled = hasScopeOverride, onClick = ::clearScope,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("speed-correction-clear")) { Text("恢复继承") }
                    }
                    Text(
                        text = "音色覆盖优先于引擎默认，二者不相乘。合成语速或播放补偿取决于音源能力；后续语句采用新语速，不重识别角色。",
                        color = subTextColor,
                        fontSize = 11.sp
                    )
    }
}
