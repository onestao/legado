package io.legado.app.ui.book.read.config

import io.legado.app.ui.widget.compose.setLegadoContent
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
import androidx.compose.ui.window.Dialog
import io.legado.app.base.BaseDialogFragment
import io.legado.app.help.config.AppConfig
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

class VoiceSpeedCorrectionDialogFragment : BaseDialogFragment(0) {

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
            setLegadoContent {
                VoiceSpeedCorrectionDialog(
                    target = target,
                    onDismiss = ::dismissAllowingStateLoss,
                    onChanged = {}
                )
            }
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) = Unit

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
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val accent = Color(context.accentColor)
    val pageColor = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt())
    val cardColor = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt())
    val textColor = Color(context.primaryTextColor)
    val subTextColor = Color(context.secondaryTextColor)
    val strokeColor = Color(if (night) 0x26ffffff else 0x18000000)
    val dangerColor = Color(ColorUtils.blendColors(0xffff4444.toInt(), context.accentColor, 0.08f))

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
        ReadAloudConfigChangeNotifier.notifyAudio()
        onChanged()
    }

    fun clearScope() {
        when (editScope) {
            SpeedEditScope.VOICE -> SpeechSpeedManager.clearVoiceCorrection(lockedTarget.route)
            SpeedEditScope.ENGINE -> SpeechSpeedManager.clearEngineCorrection(lockedTarget.route)
        }
        ReadAloudConfigChangeNotifier.notifyAudio()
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
        "全局语速：${SpeechSpeedManager.formatMultiplier((AppConfig.ttsSpeechRate + 5) / 10f)}"
    }
    val speakerDisplay = lockedTarget.speakerName.ifBlank { lockedTarget.route.speakerName }
    val showFollowSystemWarning = followSystem && lockedTarget.isDirectSystemTts

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                color = pageColor,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, strokeColor)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "语速校正（已锁定当前目标）",
                                color = textColor,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildList {
                                    add(lockedTarget.engineName)
                                    if (hasExplicitSpeaker && speakerDisplay.isNotBlank()) {
                                        add(speakerDisplay)
                                    }
                                    if (lockedTarget.isFallback) add("回退音源")
                                }.joinToString(" · "),
                                color = subTextColor,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        TextButton(onClick = onDismiss) {
                            Text("关闭", color = subTextColor)
                        }
                    }

                    Surface(
                        color = cardColor,
                        shape = RoundedCornerShape(context.composeActionRadius()),
                        border = BorderStroke(1.dp, strokeColor)
                    ) {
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
                                    "当前开启跟随系统语速，系统直读无法叠加校正，请关闭后生效。",
                                    color = dangerColor,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    AppConfig.ttsFlowSys = false
                                    followSystem = false
                                    ReadAloud.upTtsSpeechRate(context)
                                    ReadAloudConfigChangeNotifier.notifyAudio()
                                    onChanged()
                                }) {
                                    Text("关闭跟随", color = dangerColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(
                            onClick = { commit(draftMultiplier - SpeechSpeedManager.STEP) },
                            enabled = draftMultiplier > SpeechSpeedManager.MIN_CORRECTION + 0.001f
                        ) {
                            Text("−0.05×", color = accent, fontSize = 12.sp)
                        }
                        Slider(
                            value = draftMultiplier,
                            onValueChange = { draftMultiplier = SpeechSpeedManager.normalizeMultiplier(it) },
                            onValueChangeFinished = { commit(draftMultiplier) },
                            valueRange = SpeechSpeedManager.MIN_CORRECTION..SpeechSpeedManager.MAX_CORRECTION,
                            steps = 29,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { commit(draftMultiplier + SpeechSpeedManager.STEP) },
                            enabled = draftMultiplier < SpeechSpeedManager.MAX_CORRECTION - 0.001f
                        ) {
                            Text("+0.05×", color = accent, fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "当前设定：${SpeechSpeedManager.formatMultiplier(draftMultiplier)}",
                            color = textColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            enabled = hasScopeOverride,
                            onClick = ::clearScope
                        ) {
                            Text("恢复继承", color = if (hasScopeOverride) accent else subTextColor)
                        }
                    }
                    Text(
                        text = "音色覆盖优先于引擎默认，二者不相乘；调整仅影响播放速度，不重新合成或重识别角色。",
                        color = subTextColor,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}
