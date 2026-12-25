package io.legado.app.ui.book.read.config

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoBackdrop

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import androidx.fragment.app.DialogFragment
import androidx.activity.ComponentDialog
import android.app.Dialog
import android.view.Window
import androidx.compose.ui.platform.testTag
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeedCorrectionSource
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.ReadAloud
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
    target: VoiceSpeedTarget, onDismiss: () -> Unit, onChanged: () -> Unit = {}
) = VoiceSpeedCorrectionDialog(target, onDismiss, onChanged, inlineHost = false)

@Composable
internal fun VoiceSpeedCorrectionDialog(
    target: VoiceSpeedTarget,
    onDismiss: () -> Unit,
    onChanged: () -> Unit = {},
    inlineHost: Boolean,
    inlineBackdrop: LegadoBackdrop? = null
) {
    // Lock the actual route before its next spoken segment changes.
    val lockedOpenTarget = remember { target }
    SpeechRatePopupDialog(onDismiss, inlineHost, inlineBackdrop) { window, backdrop ->
        VoiceSpeedCorrectionContent(window, lockedOpenTarget, onDismiss, backdrop, onChanged)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSpeedCorrectionContent(window: Window?, target: VoiceSpeedTarget, onDismiss: () -> Unit,
    inlineBackdrop: LegadoBackdrop? = null, onChanged: () -> Unit) {
    val context = LocalContext.current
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
        SpeedCorrectionSource.VOICE_OVERRIDE -> "单音色"
        SpeedCorrectionSource.ENGINE_DEFAULT -> "引擎默认"
        SpeedCorrectionSource.INHERITED_NONE -> "未设置"
    }
    val globalLabel = if (followSystem) "全局 · 系统"
        else "全局 ${GlobalSpeechRateScale.format(AppConfig.ttsSpeechRatePercent)}"
    val speakerDisplay = lockedTarget.speakerName.ifBlank { lockedTarget.route.speakerName }
    val showFollowSystemWarning = followSystem && lockedTarget.isDirectSystemTts

    val valueLabel = SpeechSpeedManager.formatMultiplier(draftMultiplier)
    SpeechRatePopupFrame(window, "语速校正", valueLabel, onDismiss, inlineBackdrop) { style ->
        val focus = SpeedPopupMaterial.focus(style.fieldSurface.toArgb(), rememberAppDialogStyle().accent.toArgb())
        val accent = Color(focus.second)
        val focusFill = Color(focus.first)
        val cardColor = style.fieldSurface
        val textColor = style.primaryText
        val subTextColor = style.secondaryText
        val dangerColor = style.danger
        val chipColors = FilterChipDefaults.filterChipColors(
            containerColor = cardColor, labelColor = textColor,
            selectedContainerColor = focusFill, selectedLabelColor = accent)
        // Provider/voice identity remains visible and locked for the entire edit.
        Text(buildList {
            add(lockedTarget.engineName)
            if (hasExplicitSpeaker && speakerDisplay.isNotBlank()) add(speakerDisplay)
            if (lockedTarget.isFallback) add("回退音源")
        }.joinToString(" · "), color = accent, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.background(focusFill, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("speed-correction-target"), style = MaterialTheme.typography.bodyMedium)

        if (hasExplicitSpeaker) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                FilterChip(colors = chipColors, shape = RoundedCornerShape(50), selected = editScope == SpeedEditScope.VOICE,
                    onClick = { editScope = SpeedEditScope.VOICE }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("speed-correction-scope-voice"), label = { Text("单音色") })
                FilterChip(colors = chipColors, shape = RoundedCornerShape(50), selected = editScope == SpeedEditScope.ENGINE,
                    onClick = { editScope = SpeedEditScope.ENGINE }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("speed-correction-scope-engine"), label = { Text("引擎默认") })
            }
        } else {
            Text("引擎默认", color = accent, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.background(focusFill, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("speed-correction-scope-engine"), style = MaterialTheme.typography.labelMedium)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(globalLabel, color = subTextColor, style = MaterialTheme.typography.labelMedium)
            Text("生效 ${SpeechSpeedManager.formatMultiplier(resolution.effectiveMultiplier)} · $sourceLabel",
                color = subTextColor, style = MaterialTheme.typography.labelMedium)
            if (lockedTarget.route.engineType == SpeechRoute.ENGINE_PLUGIN &&
                abs(lockedTarget.pluginBaseSpeed - 1.0f) > 0.005f) {
                Text("插件基准 ${SpeechSpeedManager.formatMultiplier(lockedTarget.pluginBaseSpeed)}",
                    color = subTextColor, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (showFollowSystemWarning) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("系统直读跟随系统时不叠加校正", color = dangerColor,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    AppConfig.ttsFlowSys = false
                    followSystem = false
                    ReadAloud.upTtsSpeechRate(context)
                    onChanged()
                }, colors = ButtonDefaults.textButtonColors(contentColor = dangerColor),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-correction-unfollow")) {
                    Text("关闭跟随")
                }
            }
        }
        // Correction is a multiplier; keep the original 0.05 storage grid and release-to-commit.
        val correctionSteps = listOf(50,55,65,70,75,80,85,90,95,100,105,110,120,125,135,145,155,180,200)
        fun indexOfCorrection() = correctionSteps.indices.minByOrNull {
            abs(correctionSteps[it] - draftMultiplier * 100f)
        } ?: 9
        var correctionEdited by remember(editScope, currentScopeValue) { mutableStateOf(false) }
        fun adjacent(delta: Int): Float = if (delta < 0)
            (correctionSteps.lastOrNull { it < (draftMultiplier * 100f).roundToInt() } ?: correctionSteps.first()) / 100f
        else (correctionSteps.firstOrNull { it > (draftMultiplier * 100f).roundToInt() } ?: correctionSteps.last()) / 100f
        CompactRateSlider(value = indexOfCorrection().toFloat(),
            onValueChange = { value ->
                val index = value.roundToInt().coerceIn(0, correctionSteps.lastIndex)
                if (abs(correctionSteps[index] / 100f - draftMultiplier) > 0.001f) {
                    draftMultiplier = correctionSteps[index] / 100f
                    correctionEdited = true
                }
            }, onValueChangeFinished = { if (correctionEdited) { correctionEdited = false; commit(draftMultiplier) } },
            style = style, valueRange = 0f..correctionSteps.lastIndex.toFloat(), steps = correctionSteps.size - 2,
            modifier = Modifier.testTag("speed-correction-slider"), label = "语速校正", valueLabel = valueLabel)
        RatePopupRangeLabels("0.50×", "1.00×", "2.00×", style)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            RatePopupIcon(R.drawable.ic_reduce, "减一档", "speed-correction-minus", style,
                enabled = draftMultiplier > SpeechSpeedManager.MIN_CORRECTION + 0.001f) { commit(adjacent(-1)) }
            RatePopupIcon(R.drawable.ic_add, "加一档", "speed-correction-plus", style,
                enabled = draftMultiplier < SpeechSpeedManager.MAX_CORRECTION - 0.001f) { commit(adjacent(1)) }
            RatePopupIcon(R.drawable.ic_restore, "恢复继承", "speed-correction-clear", style,
                enabled = hasScopeOverride, onClick = ::clearScope)
        }
    }
}
