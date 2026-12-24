package io.legado.app.ui.book.read.config

import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.lib.theme.UiDesignEngine
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GatewayKeyValue
import io.legado.app.help.readaloud.speech.GatewaySpeakerEntry
import io.legado.app.help.readaloud.speech.HttpTtsGatewayCompiler
import io.legado.app.help.readaloud.speech.HttpTtsGatewayConfig
import io.legado.app.help.readaloud.speech.HttpTtsGatewayPreset
import io.legado.app.help.readaloud.speech.HttpTtsGatewayVoiceFetcher
import io.legado.app.help.readaloud.speech.HttpTtsSingleRequestExecutor
import io.legado.app.help.readaloud.speech.HttpTtsSpeedMode
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogParser
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Visual, JSON-free dialog for adding or editing any HTTP/OpenAI-compatible TTS gateway.
 * Compiles down to a standard [HttpTTS] source so it integrates with groups, preview,
 * speed correction, archive/restore, backup, and streaming playback with zero extra API.
 */
class HttpTtsGatewayDialog() : BaseDialogFragment(0) {

    constructor(id: Long) : this() {
        arguments = Bundle().apply {
            putLong("id", id)
        }
    }

    private val viewModel by viewModels<HttpTtsEditViewModel>()
    private var config by mutableStateOf(HttpTtsGatewayConfig())
    private var initialSnapshotJson by mutableStateOf(HttpTtsGatewayConfig().toJson())
    private var isEditing by mutableStateOf(false)
    private var fetchingVoices by mutableStateOf(false)
    private var fetchStatus by mutableStateOf("")
    private var fetchIsError by mutableStateOf(false)
    private var streamEnabled by mutableStateOf(AppConfig.streamReadAloudAudio)

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    HttpTtsGatewayScreen(
                        isEditing = isEditing,
                        config = config,
                        fetchingVoices = fetchingVoices,
                        fetchStatus = fetchStatus,
                        fetchIsError = fetchIsError,
                        streamEnabled = streamEnabled,
                        onConfigChange = { config = it },
                        onToggleStream = { enabled ->
                            streamEnabled = enabled
                            requireContext().putPrefBoolean(PreferKey.streamReadAloudAudio, enabled)
                        },
                        onFetchVoices = ::fetchVoices,
                        onOpenAdvanced = ::switchToAdvanced,
                        onSave = ::save,
                        onClose = { dismiss() }
                    )
                }
            }
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        streamEnabled = AppConfig.streamReadAloudAudio
        val argId = arguments?.getLong("id") ?: 0L
        if (argId != 0L) {
            isEditing = true
        }
        viewModel.initData(arguments) { source ->
            val savedProfile = HttpTtsGatewayConfig.fromJson(
                TtsEngineMetadataStore.httpGatewayProfileJson(source.id)
            )
            val resolvedSpeakers = if (!savedProfile?.speakers.isNullOrEmpty()) {
                savedProfile!!.speakers
            } else {
                loadSpeakersFromSource(source)
            }
            val loaded = savedProfile?.copy(
                name = savedProfile.name.ifBlank { source.name },
                speakers = resolvedSpeakers
            ) ?: HttpTtsGatewayConfig(
                name = source.name,
                speakers = resolvedSpeakers,
                synthesisThreadCount = source.synthesisThreadCount.coerceIn(1, 8)
            )
            config = loaded
            initialSnapshotJson = loaded.toJson()
        }
    }

    private fun loadSpeakersFromSource(source: HttpTTS): List<GatewaySpeakerEntry> {
        if (source.speakersJson.isBlank()) return emptyList()
        return runCatching {
            SpeechVoiceCatalogParser.parseSpeakerGroups(source.speakersJson).flatMap { group ->
                val gName = group.groupName.takeUnless { it == "默认" || it == "全部" }.orEmpty()
                group.items.map { item ->
                    GatewaySpeakerEntry(
                        id = item.toneID,
                        name = item.speakerName.ifBlank { item.toneID },
                        groupName = gName
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchVoices() {
        if (fetchingVoices) return
        val snapshot = config
        fetchingVoices = true
        fetchIsError = false
        fetchStatus = "正在获取音色列表…"
        lifecycleScope.launch {
            try {
                val fetched = HttpTtsGatewayVoiceFetcher.fetchVoices(snapshot)
                config = config.copy(
                    speakers = fetched,
                    defaultVoice = config.defaultVoice.ifBlank { fetched.firstOrNull()?.id.orEmpty() }
                )
                fetchIsError = false
                fetchStatus = "已获取 ${fetched.size} 个音色"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fetchIsError = true
                fetchStatus = t.message ?: "获取音色失败"
            } finally {
                fetchingVoices = false
            }
        }
    }

    private fun save() {
        val compiled = try {
            HttpTtsGatewayCompiler.compile(config, existingId = viewModel.id)
        } catch (e: IllegalArgumentException) {
            toastOnUi(e.message ?: "请检查必填项")
            return
        }
        val profileJson = config.toJson()
        viewModel.save(compiled) { saved ->
            TtsEngineMetadataStore.setHttpGatewayProfileJson(saved.id, profileJson)
            toastOnUi("已保存语音服务：${saved.name}")
            dismissAllowingStateLoss()
        }
    }

    private fun switchToAdvanced() {
        val currentId = viewModel.id
        val compiledDraft = runCatching {
            HttpTtsGatewayCompiler.compile(config, existingId = currentId)
        }.getOrNull()
        val manager = parentFragmentManager
        super.dismissAllowingStateLoss()
        val target = if (currentId != null && currentId != 0L) {
            HttpTtsEditDialog.newInstance(id = currentId, initialJson = compiledDraft?.let(GSON::toJson))
        } else {
            HttpTtsEditDialog.newInstance(id = 0L, initialJson = compiledDraft?.let(GSON::toJson))
        }
        target.show(manager, target.javaClass.name)
    }

    override fun dismiss() {
        VoiceSamplePlayer.stopCurrent()
        if (config.toJson() != initialSnapshotJson) {
            showComposeConfirmDialog(
                title = getString(R.string.exit),
                message = getString(R.string.exit_no_save),
                positiveText = getString(R.string.yes),
                negativeText = getString(R.string.no),
                onPositive = {},
                onNegative = { super.dismiss() }
            )
        } else {
            super.dismiss()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HttpTtsGatewayScreen(
    isEditing: Boolean,
    config: HttpTtsGatewayConfig,
    fetchingVoices: Boolean,
    fetchStatus: String,
    fetchIsError: Boolean,
    streamEnabled: Boolean,
    onConfigChange: (HttpTtsGatewayConfig) -> Unit,
    onToggleStream: (Boolean) -> Unit,
    onFetchVoices: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberGatewayColors()

    var showApiKey by remember { mutableStateOf(false) }
    var showMapping by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showAllSpeakers by remember { mutableStateOf(false) }
    var showAddSpeaker by remember { mutableStateOf(false) }
    var showPasteSpeakers by remember { mutableStateOf(false) }

    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewPhase by remember { mutableStateOf<VoiceSamplePlayer.PreviewPhase?>(null) }
    var previewStatus by remember { mutableStateOf("") }
    var previewIsError by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            previewJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
        }
    }

    fun togglePreview() {
        if (previewJob?.isActive == true) {
            previewJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
            previewPhase = null
            previewStatus = "已停止试听"
            previewIsError = false
            return
        }
        val compiled = try {
            HttpTtsGatewayCompiler.compile(config, existingId = -1L)
        } catch (e: IllegalArgumentException) {
            previewIsError = true
            previewStatus = e.message ?: "请先填写服务名称和地址"
            return
        }
        val sampleSpeaker = config.speakers.firstOrNull()
        val toneId = sampleSpeaker?.id ?: config.defaultVoice.trim()
        val speakerName = sampleSpeaker?.name ?: toneId.ifBlank { "默认音色" }
        val route = SpeechRoute(
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = compiled.id.toString(),
            speakerName = speakerName,
            toneID = toneId
        )
        previewIsError = false
        previewStatus = "正在连接并合成试听…"
        previewPhase = VoiceSamplePlayer.PreviewPhase.SYNTHESIZING
        previewJob = scope.launch {
            try {
                VoiceSamplePlayer.play(
                    context = context,
                    route = route,
                    allowArchivedHttp = true,
                    httpSourceOverride = compiled,
                    onPhase = { phase ->
                        previewPhase = phase
                        previewStatus = when (phase) {
                            VoiceSamplePlayer.PreviewPhase.SYNTHESIZING -> "正在合成试听…"
                            VoiceSamplePlayer.PreviewPhase.PLAYING -> "正在播放：$speakerName"
                        }
                    }
                )
                previewIsError = false
                previewStatus = "试听完成：$speakerName"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                val (_, reason) = HttpTtsSingleRequestExecutor.classifyThrowable(t)
                previewIsError = true
                previewStatus = "试听失败：$reason"
            } finally {
                previewPhase = null
                previewJob = null
            }
        }
    }

    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.page,
            shape = RoundedCornerShape(context.composePanelRadius())
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp).imePadding()) {
                AppChromeTopBar(if (isEditing) "编辑语音服务" else "添加语音服务",
                    colors.page, colors.text, rememberAppManagementPalette(), onClose) {}
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Preset switcher
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.card, RoundedCornerShape(context.composeActionRadius()))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        HttpTtsGatewayPreset.entries.forEach { preset ->
                            val selected = config.preset == preset
                            Surface(
                                onClick = {
                                    if (!selected) {
                                        val next = when (preset) {
                                            HttpTtsGatewayPreset.OPENAI -> config.copy(
                                                preset = preset,
                                                model = config.model.ifBlank { "tts-1" },
                                                responseFormat = config.responseFormat.ifBlank { "mp3" },
                                                speedMode = HttpTtsSpeedMode.MULTIPLIER
                                            )
                                            HttpTtsGatewayPreset.GET_QUERY -> config.copy(
                                                preset = preset,
                                                textParam = config.textParam.ifBlank { "text" },
                                                voiceParam = config.voiceParam.ifBlank { "voice" },
                                                speedParam = config.speedParam.ifBlank { "speed" }
                                            )
                                            HttpTtsGatewayPreset.POST_JSON -> config.copy(
                                                preset = preset,
                                                textParam = config.textParam.ifBlank { "text" },
                                                voiceParam = config.voiceParam.ifBlank { "voice" },
                                                speedParam = config.speedParam.ifBlank { "speed" }
                                            )
                                        }
                                        onConfigChange(next)
                                    }
                                },
                                color = if (selected) colors.page else Color.Transparent,
                                shape = RoundedCornerShape(context.composeActionRadius()),
                                border = if (selected) BorderStroke(1.dp, colors.stroke) else null,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = preset.label,
                                    color = if (selected) colors.accent else colors.subText,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = config.preset.hint,
                        color = colors.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )

                    // Basic Connection Card
                    SectionCard("基础连接", colors) {
                        GatewayField(
                            value = config.name,
                            onValueChange = { onConfigChange(config.copy(name = it)) },
                            label = "服务名称 *",
                            placeholder = { Text("例如：本地焰TTS / 我的克隆音色") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        GatewayField(
                            value = config.endpoint,
                            onValueChange = { onConfigChange(config.copy(endpoint = it)) },
                            label = "服务地址 *",
                            placeholder = {
                                Text(
                                    when (config.preset) {
                                        HttpTtsGatewayPreset.OPENAI -> "https://api.openai.com/v1"
                                        HttpTtsGatewayPreset.GET_QUERY -> "http://127.0.0.1:61122/forward"
                                        HttpTtsGatewayPreset.POST_JSON -> "http://127.0.0.1:8080/api/tts"
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GatewayField(
                                value = config.apiKey,
                                onValueChange = { onConfigChange(config.copy(apiKey = it)) },
                                label = "API 密钥（可选）",
                                singleLine = true,
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "隐藏" else "显示", color = colors.subText)
                            }
                        }

                        when (config.preset) {
                            HttpTtsGatewayPreset.OPENAI -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.model,
                                        onValueChange = { onConfigChange(config.copy(model = it)) },
                                        label = "模型名称",
                                        placeholder = { Text("tts-1") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.defaultVoice,
                                        onValueChange = { onConfigChange(config.copy(defaultVoice = it)) },
                                        label = "默认音色",
                                        placeholder = { Text("alloy") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Text("音频格式", color = colors.subText, fontSize = 12.sp)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf("mp3", "wav", "opus", "aac", "flac").forEach { fmt ->
                                        val selected = config.responseFormat.equals(fmt, ignoreCase = true)
                                        ChipButton(
                                            label = fmt.uppercase(),
                                            selected = selected,
                                            colors = colors,
                                            onClick = { onConfigChange(config.copy(responseFormat = fmt)) }
                                        )
                                    }
                                }
                            }

                            HttpTtsGatewayPreset.GET_QUERY -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.textParam,
                                        onValueChange = { onConfigChange(config.copy(textParam = it)) },
                                        label = "文本参数名 *",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.voiceParam,
                                        onValueChange = { onConfigChange(config.copy(voiceParam = it)) },
                                        label = "音色参数名",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.speedParam,
                                        onValueChange = { onConfigChange(config.copy(speedParam = it)) },
                                        label = "语速参数名（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.defaultVoice,
                                        onValueChange = { onConfigChange(config.copy(defaultVoice = it)) },
                                        label = "默认音色（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            HttpTtsGatewayPreset.POST_JSON -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.textParam,
                                        onValueChange = { onConfigChange(config.copy(textParam = it)) },
                                        label = "文本字段名 *",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.voiceParam,
                                        onValueChange = { onConfigChange(config.copy(voiceParam = it)) },
                                        label = "音色字段名",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.speedParam,
                                        onValueChange = { onConfigChange(config.copy(speedParam = it)) },
                                        label = "语速字段名（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.defaultVoice,
                                        onValueChange = { onConfigChange(config.copy(defaultVoice = it)) },
                                        label = "默认音色（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                    GatewayField(
                                        value = config.modelParam,
                                        onValueChange = { onConfigChange(config.copy(modelParam = it)) },
                                        label = "模型字段名（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GatewayField(
                                        value = config.model,
                                        onValueChange = { onConfigChange(config.copy(model = it)) },
                                        label = "模型值（可选）",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    // Voices Card (no JSON!)
                    SectionCard("音色列表（${config.speakers.size}）", colors) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GatewayField(
                                value = config.voiceListUrl,
                                onValueChange = { onConfigChange(config.copy(voiceListUrl = it)) },
                                label = "音色列表地址（可选）",
                                placeholder = {
                                    Text(
                                        if (config.preset == HttpTtsGatewayPreset.OPENAI) {
                                            "留空自动探测 /v1/audio/voices"
                                        } else {
                                            "例如：http://127.0.0.1:61122/api/state"
                                        }
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                onClick = onFetchVoices,
                                enabled = !fetchingVoices,
                                color = colors.accent,
                                shape = RoundedCornerShape(context.composeActionRadius())
                            ) {
                                Text(
                                    text = if (fetchingVoices) "拉取中…" else "拉取音色",
                                    color = if (ColorUtils.prefersDarkForeground(colors.accent.toArgb())) Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                                )
                            }
                        }

                        if (fetchStatus.isNotBlank()) {
                            Text(
                                text = fetchStatus,
                                color = if (fetchIsError) colors.danger else colors.accent,
                                fontSize = 12.sp
                            )
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ChipButton(
                                label = "+ 添加音色",
                                selected = false,
                                colors = colors,
                                onClick = { showAddSpeaker = true }
                            )
                            ChipButton(
                                label = "批量粘贴",
                                selected = false,
                                colors = colors,
                                onClick = { showPasteSpeakers = true }
                            )
                            ChipButton(
                                label = if (showMapping) "收起字段映射" else "字段映射",
                                selected = showMapping,
                                colors = colors,
                                onClick = { showMapping = !showMapping }
                            )
                            if (config.speakers.isNotEmpty()) {
                                TextButton(onClick = { onConfigChange(config.copy(speakers = emptyList())) }) {
                                    Text("清空", color = colors.danger, fontSize = 12.sp)
                                }
                            }
                        }

                        if (showMapping) {
                            Text(
                                text = "一般无需填写；仅当自动拉取提示无法识别时按接口字段填写。",
                                color = colors.subText,
                                fontSize = 11.sp
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                GatewayField(
                                    value = config.voiceListPath,
                                    onValueChange = { onConfigChange(config.copy(voiceListPath = it)) },
                                    label = "列表路径",
                                    placeholder = { Text("voices / data.items") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                GatewayField(
                                    value = config.voiceIdField,
                                    onValueChange = { onConfigChange(config.copy(voiceIdField = it)) },
                                    label = "ID 字段",
                                    placeholder = { Text("id / code") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                GatewayField(
                                    value = config.voiceNameField,
                                    onValueChange = { onConfigChange(config.copy(voiceNameField = it)) },
                                    label = "名称字段",
                                    placeholder = { Text("name / label") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                GatewayField(
                                    value = config.voiceGroupField,
                                    onValueChange = { onConfigChange(config.copy(voiceGroupField = it)) },
                                    label = "分组字段",
                                    placeholder = { Text("可选") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        if (config.speakers.isEmpty()) {
                            Text(
                                text = "未添加音色时将作为单默认音色使用。",
                                color = colors.subText,
                                fontSize = 12.sp
                            )
                        } else {
                            val visibleCount = if (showAllSpeakers) config.speakers.size else minOf(config.speakers.size, 30)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                config.speakers.take(visibleCount).forEach { sp ->
                                    val label = if (sp.groupName.isNotBlank()) {
                                        "${sp.name} · ${sp.groupName} ×"
                                    } else {
                                        "${sp.name} ×"
                                    }
                                    Surface(
                                        onClick = {
                                            onConfigChange(
                                                config.copy(speakers = config.speakers.filterNot { it.id == sp.id })
                                            )
                                        },
                                        color = colors.page,
                                        shape = RoundedCornerShape(context.composeActionRadius()),
                                        border = BorderStroke(1.dp, colors.stroke)
                                    ) {
                                        Text(
                                            text = label,
                                            color = colors.text,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                            if (config.speakers.size > 30) {
                                TextButton(onClick = { showAllSpeakers = !showAllSpeakers }) {
                                    Text(
                                        if (showAllSpeakers) "收起" else "展开全部 ${config.speakers.size} 个音色",
                                        color = colors.accent,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }

                    // Preview & Streaming Card
                    SectionCard("试听与播放", colors) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                onClick = ::togglePreview,
                                color = if (previewPhase != null) colors.danger else colors.accent,
                                shape = RoundedCornerShape(context.composeActionRadius())
                            ) {
                                Text(
                                    text = if (previewPhase != null) "停止试听" else "试听测试",
                                    color = if (ColorUtils.prefersDarkForeground((if (previewPhase != null) colors.danger else colors.accent).toArgb())) Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                )
                            }
                            Text(
                                text = previewStatus.ifBlank { "保存前可直接用当前配置试听一声" },
                                color = if (previewIsError) colors.danger else colors.subText,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("流式边下边播（全局）", color = colors.text, fontSize = 14.sp)
                                Text(
                                    "开启后收到首段音频即开始播放，显著降低起播等待",
                                    color = colors.subText,
                                    fontSize = 11.sp
                                )
                            }
                            LegadoMiuixSwitch(
                                checked = streamEnabled,
                                onCheckedChange = onToggleStream,
                                palette = LegadoMiuixPalette(
                                    accent = colors.accent, surface = colors.page, surfaceVariant = colors.card,
                                    primaryText = colors.text, secondaryText = colors.subText, danger = colors.danger,
                                    onAccent = if (ColorUtils.prefersDarkForeground(colors.accent.toArgb())) Color.Black else Color.White
                                )
                            )
                        }
                    }

                    // Optional Extra Settings
                    Surface(
                        onClick = { showMore = !showMore },
                        color = colors.card,
                        shape = RoundedCornerShape(context.composeActionRadius()),
                        border = BorderStroke(1.dp, colors.stroke),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (showMore) "收起更多参数（可选） ▲" else "展开更多参数（语速格式、并发、额外参数） ▼",
                            color = colors.text,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }

                    if (showMore) {
                        SectionCard("更多参数", colors) {
                            Text("语速传参格式", color = colors.subText, fontSize = 12.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HttpTtsSpeedMode.entries.forEach { mode ->
                                    ChipButton(
                                        label = mode.label,
                                        selected = config.speedMode == mode,
                                        colors = colors,
                                        onClick = { onConfigChange(config.copy(speedMode = mode)) }
                                    )
                                }
                            }
                            Text("并发生成线程数：${config.synthesisThreadCount}", color = colors.text, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(1, 2, 3, 4).forEach { count ->
                                    ChipButton(
                                        label = "$count",
                                        selected = config.synthesisThreadCount == count,
                                        colors = colors,
                                        onClick = { onConfigChange(config.copy(synthesisThreadCount = count)) }
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                GatewayField(
                                    value = config.authHeaderName,
                                    onValueChange = { onConfigChange(config.copy(authHeaderName = it)) },
                                    label = "认证头名称",
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                GatewayField(
                                    value = config.authHeaderPrefix,
                                    onValueChange = { onConfigChange(config.copy(authHeaderPrefix = it)) },
                                    label = "密钥前缀",
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            KeyValueListEditor(
                                title = "额外固定参数（可选）",
                                addLabel = "+ 添加参数",
                                items = config.extraParams,
                                colors = colors,
                                onChange = { onConfigChange(config.copy(extraParams = it)) }
                            )
                            KeyValueListEditor(
                                title = "额外请求头（可选）",
                                addLabel = "+ 添加请求头",
                                items = config.extraHeaders,
                                colors = colors,
                                onChange = { onConfigChange(config.copy(extraHeaders = it)) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
                LegadoMiuixActionButton("保存", rememberAppManagementPalette().miuix, onClick = onSave,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp), primary = true, minHeight = 48.dp)
                TextButton(onClick = onOpenAdvanced, modifier = Modifier.fillMaxWidth()) { Text("高级规则") }
            }
        }
    }

    if (showAddSpeaker) {
        AddSpeakerDialog(
            colors = colors,
            onDismiss = { showAddSpeaker = false },
            onAdd = { entry ->
                val updated = config.speakers.filterNot { it.id == entry.id } + entry
                onConfigChange(
                    config.copy(
                        speakers = updated,
                        defaultVoice = config.defaultVoice.ifBlank { entry.id }
                    )
                )
                showAddSpeaker = false
            }
        )
    }

    if (showPasteSpeakers) {
        PasteSpeakersDialog(
            colors = colors,
            onDismiss = { showPasteSpeakers = false },
            onConfirm = { raw ->
                val parsed = HttpTtsGatewayVoiceFetcher.parseManualLines(raw)
                if (parsed.isNotEmpty()) {
                    val merged = LinkedHashMap<String, GatewaySpeakerEntry>()
                    config.speakers.forEach { merged[it.id] = it }
                    parsed.forEach { merged[it.id] = it }
                    val list = merged.values.toList()
                    onConfigChange(
                        config.copy(
                            speakers = list,
                            defaultVoice = config.defaultVoice.ifBlank { list.firstOrNull()?.id.orEmpty() }
                        )
                    )
                }
                showPasteSpeakers = false
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    colors: GatewayColors,
    content: @Composable () -> Unit
) {
    LegadoMiuixCard(
        color = colors.card, contentColor = colors.text,
        cornerRadius = LocalContext.current.composeActionRadius(), modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    colors: GatewayColors,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) colors.accent.copy(alpha = 0.14f) else colors.page,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.stroke)
    ) {
        Text(
            text = label,
            color = if (selected) colors.accent else colors.text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun KeyValueListEditor(
    title: String,
    addLabel: String,
    items: List<GatewayKeyValue>,
    colors: GatewayColors,
    onChange: (List<GatewayKeyValue>) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = colors.subText, fontSize = 12.sp)
            TextButton(onClick = { onChange(items + GatewayKeyValue()) }) {
                Text(addLabel, color = colors.accent, fontSize = 12.sp)
            }
        }
        items.forEachIndexed { index, pair ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GatewayField(
                    value = pair.key,
                    onValueChange = { nextKey ->
                        onChange(items.toMutableList().apply { this[index] = pair.copy(key = nextKey) })
                    },
                    label = "键",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                GatewayField(
                    value = pair.value,
                    onValueChange = { nextVal ->
                        onChange(items.toMutableList().apply { this[index] = pair.copy(value = nextVal) })
                    },
                    label = "值",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = {
                    onChange(items.toMutableList().apply { removeAt(index) })
                }) {
                    Text("删", color = colors.danger, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun AddSpeakerDialog(
    colors: GatewayColors,
    onDismiss: () -> Unit,
    onAdd: (GatewaySpeakerEntry) -> Unit
) {
    var id by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("添加音色", color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                GatewayField(
                    value = id,
                    onValueChange = { id = it },
                    label = "音色 ID / 别名 *",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                GatewayField(
                    value = name,
                    onValueChange = { name = it },
                    label = "显示名称（可选）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                GatewayField(
                    value = group,
                    onValueChange = { group = it },
                    label = "分组（可选）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消", color = colors.subText) }
                    TextButton(
                        enabled = id.trim().isNotEmpty(),
                        onClick = {
                            val cleanId = id.trim()
                            onAdd(
                                GatewaySpeakerEntry(
                                    id = cleanId,
                                    name = name.trim().ifEmpty { cleanId },
                                    groupName = group.trim()
                                )
                            )
                        }
                    ) { Text("添加", color = if (id.trim().isNotEmpty()) colors.accent else colors.subText) }
                }
            }
        }
    }
}

@Composable
private fun PasteSpeakersDialog(
    colors: GatewayColors,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var raw by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("批量粘贴音色", color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "每行一个，支持：\nzhll_f2=诗雨\nzhll_male=顾念|男声\n或直接写音色别名",
                    color = colors.subText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                GatewayField(
                    value = raw,
                    onValueChange = { raw = it },
                    minLines = 5,
                    maxLines = 10,
                    placeholder = { Text("shiyu=诗雨\ngunian=顾念") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消", color = colors.subText) }
                    TextButton(
                        enabled = raw.isNotBlank(),
                        onClick = { onConfirm(raw) }
                    ) { Text("导入", color = if (raw.isNotBlank()) colors.accent else colors.subText) }
                }
            }
        }
    }
}

private data class GatewayColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberGatewayColors(): GatewayColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val scheme = context.uiDesignColorSchemeOrNull(rememberUiDesignSettings())
    return GatewayColors(
        page = scheme?.background ?: Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = scheme?.surfaceContainerLow ?: Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = scheme?.outlineVariant ?: Color(if (night) 0x26ffffff else 0x18000000),
        accent = scheme?.primary ?: Color(ColorUtils.blendColors(context.accentColor, if (night) 0xffffffff.toInt() else 0xff000000.toInt(), 0.04f)),
        danger = scheme?.error ?: Color(if (night) 0xffef6c6c.toInt() else 0xffc62828.toInt())
    )
}

@Composable
private fun GatewayField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    val colors = rememberGatewayColors()
    val password = visualTransformation is PasswordVisualTransformation
    val keyboard = if (password || label == "API 密钥（可选）") KeyboardType.Password else KeyboardType.Text
    if (rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        Column(modifier) {
            MiuixTextField(value, onValueChange, modifier = Modifier.fillMaxWidth(),
                label = label, backgroundColor = colors.page, labelColor = colors.subText,
                borderColor = colors.accent, cornerRadius = LocalContext.current.composeActionRadius(),
                singleLine = singleLine, minLines = minLines, maxLines = maxLines,
                visualTransformation = visualTransformation, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                textStyle = LocalTextStyle.current.copy(color = colors.text))
            if (value.isEmpty()) placeholder?.let { content ->
                CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(color = colors.subText, fontSize = 12.sp)) { content() }
            }
        }
    } else {
        val labelContent: (@Composable () -> Unit)? = if (label.isBlank()) null else ({ Text(label) })
        OutlinedTextField(value, onValueChange, modifier = modifier,
            label = labelContent, placeholder = placeholder,
            singleLine = singleLine, minLines = minLines, maxLines = maxLines,
            visualTransformation = visualTransformation, keyboardOptions = KeyboardOptions(keyboardType = keyboard))
    }
}
