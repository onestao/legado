package io.legado.app.ui.book.read.config

import io.legado.app.ui.widget.compose.setLegadoContent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import androidx.lifecycle.lifecycleScope
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.speech.KnownPluginEngine
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.utils.ColorUtils
import org.json.JSONArray
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsDynamicSpeakerProvider
import io.legado.tts.plugin.api.TtsEngineHealth
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsRichConfigField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Standalone DialogFragment wrapper so any screen (ReadAloudConfigDialog, ReadAloudPlayerPanel,
 * SpeakEngineDialog) can open TTS Plugin Management with built-in multi-zip import support.
 */
class TtsPluginManageDialogFragment : BaseDialogFragment(0) {

    private var importBusy by mutableStateOf(false)
    private var importStatusMessage by mutableStateOf("")

    private val importVoicePacksLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val context = requireContext().applicationContext
        importBusy = true
        importStatusMessage = "正在导入 ${uris.size} 个语音包…"
        lifecycleScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    TtsVoicePackRepository.importFromUris(context, uris)
                }
                val baseMsg = "已导入 ${summary.engineCount} 个引擎、${summary.speakerCount} 个发言人（${summary.importerName}）"
                val warnMsg = if (summary.packWarnings.isNotEmpty()) {
                    "\n提示：${summary.packWarnings.joinToString("；")}"
                } else {
                    ""
                }
                importStatusMessage = baseMsg + warnMsg
                toastOnUi(baseMsg + warnMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Throwable) {
                val err = "导入语音包失败：${e.message ?: e.javaClass.simpleName}"
                AppLog.put(err, e)
                importStatusMessage = err
                toastOnUi(err)
            } finally {
                importBusy = false
            }
        }
    }

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.9f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) = Unit

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setLegadoContent {
                TtsPluginManageDialog(
                    onDismiss = ::dismissAllowingStateLoss,
                    onImportVoicePack = {
                        importVoicePacksLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    externalBusy = importBusy,
                    externalStatus = importStatusMessage
                )
            }
        }
    }
}

@Composable
internal fun TtsPluginManageDialog(
    onDismiss: () -> Unit,
    onImportVoicePack: () -> Unit,
    externalBusy: Boolean = false,
    externalStatus: String = ""
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    val plugins by TtsPluginManager.pluginsFlow.collectAsState()
    val catalogVersion by TtsPluginManager.catalogVersion.collectAsState()
    val metadataVersion by TtsEngineMetadataStore.version.collectAsState()
    val packEngines by remember {
        appDb.ttsPluginDao.flowAllEngines()
            .catch { emit(emptyList()) }
            .flowOn(Dispatchers.IO)
    }.collectAsState(initial = emptyList())
    val packSpeakers by remember {
        appDb.ttsPluginDao.flowAllSpeakers()
            .catch { emit(emptyList()) }
            .flowOn(Dispatchers.IO)
    }.collectAsState(initial = emptyList())

    var selectedTab by remember { mutableIntStateOf(0) }
    var pendingTrust by remember { mutableStateOf<InstalledTtsPluginInfo?>(null) }
    var pendingDeletePack by remember { mutableStateOf<TtsVoicePackEngine?>(null) }
    var configTarget by remember { mutableStateOf<Triple<String, String, List<TtsRichConfigField>>?>(null) }
    var createInstanceTarget by remember { mutableStateOf<Triple<String, String, List<TtsRichConfigField>>?>(null) }
    var renameTarget by remember { mutableStateOf<TtsVoicePackEngine?>(null) }
    var speakersTarget by remember { mutableStateOf<TtsVoicePackEngine?>(null) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    val diagResults = remember { mutableStateMapOf<String, TtsEngineHealth>() }
    val diagBusy = remember { mutableStateMapOf<String, Boolean>() }

    val refreshSpeakersAction: (String, String) -> Unit = { code, title ->
        diagBusy[code] = true
        statusMessage = "正在刷新「$title」音色列表…"
        scope.launch {
            runCatching {
                TtsPluginManager.refreshDynamicSpeakers(code)
            }.onSuccess { count ->
                statusMessage = "已刷新「$title」$count 个音色"
                context.toastOnUi("已刷新 $count 个音色")
            }.onFailure { err ->
                val msg = "刷新音色失败：${err.message ?: err.javaClass.simpleName}"
                statusMessage = msg
                context.toastOnUi(msg)
            }
            diagBusy[code] = false
        }
    }

    val effectiveBusy = busy || externalBusy
    val displayedStatus = statusMessage.ifBlank { externalStatus }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            TtsPluginManager.refreshPlugins()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "TTS 插件管理",
                            color = colors.text,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    Text(
                        text = "插件 APK 以同进程方式运行，首次启用或证书变化时需手动确认签名指纹。",
                        color = colors.subText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    // Segmented tabs
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .background(colors.card, RoundedCornerShape(context.composeActionRadius()))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PluginTabPill(
                            text = "已安装插件 (${plugins.size})",
                            selected = selectedTab == 0,
                            colors = colors,
                            modifier = Modifier.weight(1f)
                        ) { selectedTab = 0 }
                        PluginTabPill(
                            text = "语音包 (${packEngines.size})",
                            selected = selectedTab == 1,
                            colors = colors,
                            modifier = Modifier.weight(1f)
                        ) { selectedTab = 1 }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PluginActionPill("重新扫描", colors, enabled = !effectiveBusy) {
                            busy = true
                            statusMessage = ""
                            scope.launch {
                                val list = withContext(Dispatchers.IO) {
                                    TtsPluginManager.refreshPlugins(notifyReadAloud = true)
                                }
                                statusMessage = "已扫描 ${list.size} 个插件"
                                busy = false
                            }
                        }
                        PluginActionPill("导入语音包 (.zip)", colors, enabled = !effectiveBusy) {
                            onImportVoicePack()
                        }
                        PluginActionPill("清理插件缓存", colors, enabled = !effectiveBusy) {
                            busy = true
                            scope.launch {
                                val freed = withContext(Dispatchers.IO) {
                                    TtsPluginManager.clearPluginCache(context = context)
                                }
                                statusMessage = "已清理插件缓存（释放 ${formatBytes(freed)}）"
                                busy = false
                            }
                        }
                    }
                    if (displayedStatus.isNotBlank()) {
                        Text(
                            text = displayedStatus,
                            color = colors.subText,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 440.dp)
                            .padding(top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (selectedTab == 0) {
                            if (plugins.isEmpty()) {
                                item {
                                    Text(
                                        text = "未检测到已安装的 TTS 插件 APK。\n可安装实现 io.legado.tts.plugin.ACTION_TTS_PLUGIN 的伴生插件，或直接导入 MultiTTS 语音包。",
                                        color = colors.subText,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        modifier = Modifier.padding(vertical = 18.dp)
                                    )
                                }
                            } else {
                                items(plugins, key = { it.packageName }) { plugin ->
                                    PluginCard(
                                        plugin = plugin,
                                        catalogVersion = catalogVersion,
                                        metadataVersion = metadataVersion,
                                        colors = colors,
                                        busy = effectiveBusy,
                                        diagResults = diagResults,
                                        diagBusy = diagBusy,
                                        onCopyFingerprint = {
                                            context.sendToClip(plugin.certSha256)
                                            context.toastOnUi("已复制签名 SHA-256")
                                        },
                                        onToggle = { checked ->
                                            if (checked) {
                                                pendingTrust = plugin
                                            } else {
                                                busy = true
                                                scope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        TtsPluginManager.setPluginEnabled(plugin.packageName, false)
                                                    }
                                                    busy = false
                                                }
                                            }
                                        },
                                        onToggleSubEngine = { pkg, code, enabled ->
                                            busy = true
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    TtsPluginManager.setSubEngineEnabled(pkg, code, enabled)
                                                }
                                                statusMessage = if (enabled) "已开启引擎：$code" else "已停用引擎：$code"
                                                busy = false
                                            }
                                        },
                                        onRetrust = { pendingTrust = plugin },
                                        onRetryLoad = {
                                            busy = true
                                            statusMessage = "正在重试加载 ${plugin.displayName}…"
                                            scope.launch {
                                                val updated = withContext(Dispatchers.IO) {
                                                    TtsPluginManager.reloadPlugin(plugin.packageName)
                                                }
                                                statusMessage = if (updated?.status == TtsPluginStatus.LOADED) {
                                                    "已加载：${plugin.displayName}"
                                                } else {
                                                    "加载失败：${updated?.errorMessage.orEmpty()}"
                                                }
                                                busy = false
                                            }
                                        },
                                        onOpenConfig = { code, title, fields ->
                                            configTarget = Triple(code, title, fields)
                                        },
                                        onCreateInstance = { code, title, fields ->
                                            createInstanceTarget = Triple(code, title, fields)
                                        },
                                        onDiagnose = { code ->
                                            diagBusy[code] = true
                                            scope.launch {
                                                val result = TtsPluginManager.checkEngineHealth(code)
                                                diagResults[code] = result
                                                diagBusy[code] = false
                                            }
                                        },
                                        onRefreshSpeakers = refreshSpeakersAction
                                    )
                                }
                            }
                        } else {
                            if (packEngines.isEmpty()) {
                                item {
                                    Text(
                                        text = "尚未导入任何语音包。\n点击上方「导入语音包 (.zip)」可批量导入 MultiTTS 在线/离线语音包。",
                                        color = colors.subText,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        modifier = Modifier.padding(vertical = 18.dp)
                                    )
                                }
                            } else {
                                val speakersByCode = packSpeakers.groupBy { it.engineCode.lowercase() }
                                items(packEngines, key = { it.engineCode }) { engine ->
                                    val speakers = speakersByCode[engine.engineCode.lowercase()].orEmpty()
                                    VoicePackCard(
                                        engine = engine,
                                        speakerCount = speakers.size,
                                        catalogVersion = catalogVersion,
                                        metadataVersion = metadataVersion,
                                        colors = colors,
                                        busy = effectiveBusy,
                                        diagResult = diagResults[engine.engineCode],
                                        isDiagnosing = diagBusy[engine.engineCode] == true,
                                        onOpenSpeakers = { speakersTarget = engine },
                                        onOpenConfig = { code, title, fields ->
                                            configTarget = Triple(code, title, fields)
                                        },
                                        onRename = { renameTarget = engine },
                                        onRefreshSpeakers = refreshSpeakersAction,
                                        onDiagnose = { code ->
                                            diagBusy[code] = true
                                            scope.launch {
                                                val result = TtsPluginManager.checkEngineHealth(code)
                                                diagResults[code] = result
                                                diagBusy[code] = false
                                            }
                                        },
                                        onClearCache = { code, title ->
                                            scope.launch {
                                                val freed = withContext(Dispatchers.IO) {
                                                    TtsPluginManager.clearPluginCache(code, context)
                                                }
                                                statusMessage = "已清理「$title」缓存（${formatBytes(freed)}）"
                                            }
                                        },
                                        onDelete = { pendingDeletePack = engine }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingTrust?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!effectiveBusy) pendingTrust = null },
            title = { Text("确认信任插件：${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("包名：${target.packageName}", fontSize = 12.sp)
                    Text("版本：${target.versionName} (${target.versionCode}) · API v${target.apiVersion}", fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "签名 SHA-256：",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (target.certSha256.isNotBlank()) {
                            TextButton(onClick = {
                                context.sendToClip(target.certSha256)
                                context.toastOnUi("已复制完整指纹")
                            }) {
                                Text("复制指纹", color = colors.accent, fontSize = 11.sp)
                            }
                        }
                    }
                    Text(
                        target.certSha256.ifBlank { "(无法读取签名)" },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        "启用后，该插件的 DEX 与原生库将在 Legado 进程内加载运行。仅在确认插件来源可信时启用。",
                        fontSize = 12.sp,
                        color = colors.subText
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !effectiveBusy && target.certSha256.isNotBlank(),
                    onClick = {
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                TtsPluginManager.setPluginEnabled(target.packageName, true)
                            }
                            busy = false
                            pendingTrust = null
                        }
                    }
                ) {
                    Text("信任并启用", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(enabled = !effectiveBusy, onClick = { pendingTrust = null }) {
                    Text("取消", color = colors.subText)
                }
            }
        )
    }

    pendingDeletePack?.let { target ->
        val isInstance = target.engineType == TtsPluginManager.ENGINE_TYPE_PLUGIN_INSTANCE
        AlertDialog(
            onDismissRequest = { if (!effectiveBusy) pendingDeletePack = null },
            title = { Text(if (isInstance) "删除实例" else "删除语音包") },
            text = {
                Text(
                    if (isInstance) {
                        "确定删除实例「${target.name.ifBlank { target.engineCode }}」及其音色和配置吗？不影响主引擎与其他实例。"
                    } else {
                        "确定删除「${target.name.ifBlank { target.engineCode }}」及其发音人数据吗？已引用该引擎的角色/书籍将被重置。"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !effectiveBusy,
                    onClick = {
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                TtsVoicePackRepository.deletePack(target.engineCode, context)
                            }
                            statusMessage = if (isInstance) {
                                "已删除实例：${target.name.ifBlank { target.engineCode }}"
                            } else {
                                "已删除语音包：${target.name.ifBlank { target.engineCode }}"
                            }
                            busy = false
                            pendingDeletePack = null
                        }
                    }
                ) {
                    Text("确认删除", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(enabled = !effectiveBusy, onClick = { pendingDeletePack = null }) {
                    Text("取消", color = colors.subText)
                }
            }
        )
    }

    createInstanceTarget?.let { (templateCode, templateTitle, fields) ->
        TtsCreateEngineInstanceDialog(
            templateEngineCode = templateCode,
            templateTitle = templateTitle,
            fields = fields,
            onDismiss = { createInstanceTarget = null },
            onCreated = { created ->
                createInstanceTarget = null
                selectedTab = 1
                statusMessage = "已创建实例「${created.name}」（${created.engineCode}）"
                context.toastOnUi("已创建实例「${created.name}」，可点击刷新音色")
            }
        )
    }

    renameTarget?.let { target ->
        var nameInput by remember(target.engineCode) {
            mutableStateOf(target.name.ifBlank { target.engineCode })
        }
        var renameError by remember(target.engineCode) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!effectiveBusy) renameTarget = null },
            title = { Text("重命名引擎 / 实例") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = {
                            nameInput = it
                            if (renameError.isNotBlank()) renameError = ""
                        },
                        label = { Text("显示名称") },
                        singleLine = true,
                        isError = renameError.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = target.engineCode,
                        color = colors.subText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (renameError.isNotBlank()) {
                        Text(renameError, color = colors.danger, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !effectiveBusy,
                    onClick = {
                        val clean = nameInput.trim()
                        if (clean.isEmpty()) {
                            renameError = "名称不能为空"
                            return@TextButton
                        }
                        busy = true
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    TtsPluginManager.renameEngineInstance(target.engineCode, clean)
                                }
                            }.onSuccess {
                                statusMessage = "已重命名为「$clean」"
                                renameTarget = null
                            }.onFailure { err ->
                                renameError = err.message ?: err.javaClass.simpleName
                            }
                            busy = false
                        }
                    }
                ) {
                    Text("保存", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(enabled = !effectiveBusy, onClick = { renameTarget = null }) {
                    Text("取消", color = colors.subText)
                }
            }
        )
    }

    configTarget?.let { (code, title, fields) ->
        TtsPluginEngineConfigDialog(
            engineCode = code,
            engineTitle = title,
            fields = fields,
            onDismiss = { configTarget = null },
            onSaved = {
                configTarget = null
                diagResults.remove(code)
                statusMessage = "已保存「$title」配置"
                context.toastOnUi("已保存引擎配置")
            }
        )
    }

    speakersTarget?.let { engine ->
        val speakers = packSpeakers.filter { it.engineCode.equals(engine.engineCode, ignoreCase = true) }
        TtsVoicePackSpeakersDialog(
            engine = engine,
            speakers = speakers,
            onDismiss = { speakersTarget = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TtsPluginEngineConfigDialog(
    engineCode: String,
    engineTitle: String,
    fields: List<TtsRichConfigField>,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    val values = remember(engineCode) { mutableStateMapOf<String, String>() }
    val secretVisible = remember(engineCode) { mutableStateMapOf<String, Boolean>() }
    var loading by remember(engineCode) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<TtsEngineHealth?>(null) }

    LaunchedEffect(engineCode, fields) {
        loading = true
        val current = withContext(Dispatchers.IO) {
            TtsPluginManager.getEngineConfig(engineCode)
        }
        values.clear()
        fields.forEach { field ->
            values[field.key] = current[field.key] ?: field.defaultValue
        }
        loading = false
    }

    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "配置 · $engineTitle",
                            color = colors.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    if (loading) {
                        Text("正在读取当前配置…", color = colors.subText, fontSize = 12.sp)
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(fields, key = { it.key }) { field ->
                                TtsRichConfigFieldItem(
                                    field = field,
                                    currentVal = values[field.key].orEmpty(),
                                    showRequiredError = validationError.isNotBlank(),
                                    revealed = secretVisible[field.key] == true,
                                    colors = colors,
                                    onValueChange = { values[field.key] = it },
                                    onToggleReveal = { secretVisible[field.key] = !(secretVisible[field.key] == true) }
                                )
                            }
                        }
                    }
                    if (validationError.isNotBlank()) {
                        Text(validationError, color = colors.danger, fontSize = 11.sp)
                    }
                    testResult?.let { result ->
                        val label = buildString {
                            append(if (result.ok) "诊断通过：" else "诊断失败：")
                            append(result.message)
                            if (result.latencyMs >= 0L) append("（${result.latencyMs}ms）")
                        }
                        Text(
                            text = label,
                            color = if (result.ok) colors.accent else colors.danger,
                            fontSize = 11.sp
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(
                            enabled = !saving && !testing && !loading,
                            onClick = {
                                fields.forEach { values[it.key] = it.defaultValue }
                                validationError = ""
                                testResult = null
                            }
                        ) { Text("恢复默认", color = colors.subText) }
                        TextButton(
                            enabled = !saving && !testing && !loading,
                            onClick = {
                                testing = true
                                testResult = null
                                val snapshot = values.toMap()
                                scope.launch {
                                    testResult = TtsPluginManager.checkEngineHealth(engineCode, configOverride = snapshot)
                                    testing = false
                                }
                            }
                        ) { Text(if (testing) "测试中…" else "测试连接", color = colors.accent) }
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("取消", color = colors.subText)
                        }
                        TextButton(
                            enabled = !saving && !loading,
                            onClick = {
                                val missing = fields.filter { it.required && values[it.key]?.trim().isNullOrEmpty() }
                                if (missing.isNotEmpty()) {
                                    validationError = "请填写必填项：${missing.joinToString("、") { it.label }}"
                                    return@TextButton
                                }
                                validationError = ""
                                saving = true
                                val snapshot = values.toMap()
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        TtsPluginManager.saveEngineConfig(engineCode, snapshot)
                                    }
                                    saving = false
                                    onSaved()
                                }
                            }
                        ) { Text("保存", color = colors.accent, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TtsRichConfigFieldItem(
    field: TtsRichConfigField,
    currentVal: String,
    showRequiredError: Boolean,
    revealed: Boolean,
    colors: TtsPluginColors,
    onValueChange: (String) -> Unit,
    onToggleReveal: () -> Unit
) {
    val context = LocalContext.current
    val isMissing = field.required && showRequiredError && currentVal.isBlank()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (field.type) {
            TtsConfigInputType.BOOLEAN -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = field.label + if (field.required) " *" else "",
                            color = colors.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (field.description.isNotBlank()) {
                            Text(field.description, color = colors.subText, fontSize = 11.sp)
                        }
                    }
                    Switch(
                        checked = currentVal.equals("true", ignoreCase = true) || currentVal == "1",
                        onCheckedChange = { onValueChange(it.toString()) }
                    )
                }
            }
            TtsConfigInputType.SELECT -> {
                Text(
                    text = field.label + if (field.required) " *" else "",
                    color = if (isMissing) colors.danger else colors.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                if (field.description.isNotBlank()) {
                    Text(field.description, color = colors.subText, fontSize = 11.sp)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    field.options.forEach { option ->
                        val selected = currentVal == option.value
                        Surface(
                            onClick = { onValueChange(option.value) },
                            color = if (selected) colors.accent.copy(alpha = 0.14f) else colors.card,
                            shape = RoundedCornerShape(context.composeActionRadius()),
                            border = BorderStroke(1.dp, if (selected) colors.accent else colors.stroke)
                        ) {
                            Text(
                                text = option.label,
                                color = if (selected) colors.accent else colors.text,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
            TtsConfigInputType.MULTILINE -> {
                OutlinedTextField(
                    value = currentVal,
                    onValueChange = onValueChange,
                    label = { Text(field.label + if (field.required) " *" else "") },
                    placeholder = if (field.hint.isNotBlank()) ({ Text(field.hint) }) else null,
                    isError = isMissing,
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                if (field.description.isNotBlank()) {
                    Text(field.description, color = colors.subText, fontSize = 11.sp)
                }
            }
            TtsConfigInputType.SECRET -> {
                OutlinedTextField(
                    value = currentVal,
                    onValueChange = onValueChange,
                    label = { Text(field.label + if (field.required) " *" else "") },
                    placeholder = if (field.hint.isNotBlank()) ({ Text(field.hint) }) else null,
                    isError = isMissing,
                    singleLine = true,
                    visualTransformation = if (revealed) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = onToggleReveal) {
                            Text(if (revealed) "隐藏" else "显示", color = colors.accent, fontSize = 11.sp)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (field.description.isNotBlank()) {
                    Text(field.description, color = colors.subText, fontSize = 11.sp)
                }
            }
            TtsConfigInputType.TEXT,
            TtsConfigInputType.NUMBER -> {
                OutlinedTextField(
                    value = currentVal,
                    onValueChange = onValueChange,
                    label = { Text(field.label + if (field.required) " *" else "") },
                    placeholder = if (field.hint.isNotBlank()) ({ Text(field.hint) }) else null,
                    isError = isMissing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (field.description.isNotBlank()) {
                    Text(field.description, color = colors.subText, fontSize = 11.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TtsCreateEngineInstanceDialog(
    templateEngineCode: String,
    templateTitle: String,
    fields: List<TtsRichConfigField>,
    onDismiss: () -> Unit,
    onCreated: (TtsVoicePackEngine) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    var instanceName by remember(templateEngineCode) { mutableStateOf("") }
    val values = remember(templateEngineCode, fields) {
        mutableStateMapOf<String, String>().apply {
            fields.forEach { put(it.key, it.defaultValue) }
        }
    }
    val secretVisible = remember(templateEngineCode) { mutableStateMapOf<String, Boolean>() }
    var saving by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf("") }

    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "新建实例 · $templateTitle",
                            color = colors.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 390.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item(key = "__instance_name__") {
                            OutlinedTextField(
                                value = instanceName,
                                onValueChange = { instanceName = it },
                                label = { Text("实例名称 *") },
                                placeholder = { Text("如：硅基流动 / 我的 Fish 中文") },
                                isError = validationError.isNotBlank() && instanceName.isBlank(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        items(fields, key = { it.key }) { field ->
                            TtsRichConfigFieldItem(
                                field = field,
                                currentVal = values[field.key].orEmpty(),
                                showRequiredError = validationError.isNotBlank(),
                                revealed = secretVisible[field.key] == true,
                                colors = colors,
                                onValueChange = { values[field.key] = it },
                                onToggleReveal = { secretVisible[field.key] = !(secretVisible[field.key] == true) }
                            )
                        }
                    }
                    if (validationError.isNotBlank()) {
                        Text(validationError, color = colors.danger, fontSize = 11.sp)
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("取消", color = colors.subText)
                        }
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                val cleanName = instanceName.trim()
                                if (cleanName.isEmpty()) {
                                    validationError = "请填写实例名称"
                                    return@TextButton
                                }
                                val missing = fields.filter { it.required && values[it.key]?.trim().isNullOrEmpty() }
                                if (missing.isNotEmpty()) {
                                    validationError = "请填写必填项：${missing.joinToString("、") { it.label }}"
                                    return@TextButton
                                }
                                validationError = ""
                                saving = true
                                val snapshot = values.toMap()
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            TtsPluginManager.createEngineInstance(templateEngineCode, cleanName, snapshot)
                                        }
                                    }.onSuccess { created ->
                                        saving = false
                                        onCreated(created)
                                    }.onFailure { err ->
                                        saving = false
                                        validationError = err.message ?: err.javaClass.simpleName
                                    }
                                }
                            }
                        ) { Text(if (saving) "创建中…" else "创建实例", color = colors.accent, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TtsVoicePackSpeakersDialog(
    engine: TtsVoicePackEngine,
    speakers: List<TtsVoicePackSpeaker>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = rememberTtsPluginColors()
    var query by remember(engine.engineCode) { mutableStateOf("") }
    var tuningTarget by remember { mutableStateOf<TtsVoicePackSpeaker?>(null) }
    val tagsBySpeakerId = remember(speakers) {
        speakers.associate { it.id to parseSpeakerTags(it.tagsJson) }
    }
    val filtered = remember(speakers, query, tagsBySpeakerId) {
        val term = query.trim()
        if (term.isEmpty()) {
            speakers
        } else {
            speakers.filter {
                it.name.contains(term, ignoreCase = true) ||
                    it.code.contains(term, ignoreCase = true) ||
                    it.desc.contains(term, ignoreCase = true) ||
                    it.groupName.contains(term, ignoreCase = true) ||
                    tagsBySpeakerId[it.id].orEmpty().any { tag -> tag.contains(term, ignoreCase = true) }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "发音人调音 · ${engine.name.ifBlank { engine.engineCode }}",
                            color = colors.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("搜索发音人名称 / ID / 标签 / 描述") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (filtered.isEmpty()) {
                            item {
                                Text("没有匹配的发音人", color = colors.subText, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                            }
                        } else {
                            items(filtered, key = { it.id }) { sp ->
                                val customized = !sp.speed.isDefaultTuning() ||
                                    !sp.pitch.isDefaultTuning() ||
                                    !sp.volume.isDefaultTuning()
                                Surface(
                                    onClick = { tuningTarget = sp },
                                    color = colors.card,
                                    shape = RoundedCornerShape(context.composeActionRadius()),
                                    border = BorderStroke(1.dp, if (customized) colors.accent else colors.stroke),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        PluginAvatarThumbnail(avatarPath = sp.avatarPath, size = 34.dp)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(sp.name.ifBlank { sp.code }, color = colors.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                listOf(sp.groupName, sp.code, sp.desc).filter { it.isNotBlank() }.joinToString(" · "),
                                                color = colors.subText,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val tags = tagsBySpeakerId[sp.id].orEmpty()
                                            if (tags.isNotEmpty()) {
                                                Text(
                                                    tags.take(6).joinToString(" · "),
                                                    color = colors.accent.copy(alpha = 0.85f),
                                                    fontSize = 10.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (customized) {
                                                Text(
                                                    "语速 ${formatFactor(sp.speed)} · 音高 ${formatFactor(sp.pitch)} · 音量 ${formatFactor(sp.volume)}",
                                                    color = colors.accent,
                                                    fontSize = 10.sp
                                                )
                                            }
                                        }
                                        Text("调音", color = colors.accent, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    tuningTarget?.let { sp ->
        TtsSpeakerTuningDialog(
            engineCode = sp.engineCode,
            speakerCode = sp.code,
            speakerName = sp.name.ifBlank { sp.code },
            sampleRate = sp.sampleRate,
            description = sp.desc,
            initialSpeed = sp.speed,
            initialPitch = sp.pitch,
            initialVolume = sp.volume,
            onDismiss = { tuningTarget = null },
            onSaved = { tuningTarget = null }
        )
    }
}

private fun parseSpeakerTags(tagsJson: String): List<String> {
    val raw = tagsJson.trim()
    if (raw.isEmpty() || raw == "[]") return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val value = arr.optString(i).trim()
                if (value.isNotEmpty()) add(value)
            }
        }
    }.getOrDefault(emptyList())
}

@Composable
internal fun TtsSpeakerTuningDialog(
    engineCode: String,
    speakerCode: String,
    speakerName: String,
    sampleRate: Int,
    description: String = "",
    initialSpeed: Float,
    initialPitch: Float,
    initialVolume: Float,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    var speed by remember(engineCode, speakerCode) {
        mutableFloatStateOf((if (initialSpeed.isFinite()) initialSpeed else 1.0f).coerceIn(0.5f, 2.0f))
    }
    var pitch by remember(engineCode, speakerCode) {
        mutableFloatStateOf((if (initialPitch.isFinite()) initialPitch else 1.0f).coerceIn(0.5f, 2.0f))
    }
    var volume by remember(engineCode, speakerCode) {
        mutableFloatStateOf((if (initialVolume.isFinite()) initialVolume else 1.0f).coerceIn(0.2f, 2.0f))
    }
    var previewJob by remember(engineCode, speakerCode) { mutableStateOf<Job?>(null) }
    var previewing by remember(engineCode, speakerCode) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    androidx.compose.runtime.DisposableEffect(engineCode, speakerCode) {
        onDispose {
            previewJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
        }
    }

    Dialog(onDismissRequest = {
        previewJob?.cancel()
        if (!saving) onDismiss()
    }) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "调音 · $speakerName",
                                color = colors.text,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$speakerCode · ${sampleRate}Hz",
                                color = colors.subText,
                                fontSize = 11.sp
                            )
                        }
                        TextButton(onClick = {
                            previewJob?.cancel()
                            onDismiss()
                        }) { Text("关闭", color = colors.subText) }
                    }
                    if (description.isNotBlank()) {
                        Text(description, color = colors.subText, fontSize = 12.sp)
                    }
                    TuningSliderRow("基准语速", speed, 0.5f..2.0f, colors) { speed = it }
                    TuningSliderRow("音高", pitch, 0.5f..2.0f, colors) { pitch = it }
                    TuningSliderRow("音量", volume, 0.2f..2.0f, colors) { volume = it }
                    if (message.isNotBlank()) {
                        Text(message, color = colors.subText, fontSize = 11.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                previewJob?.cancel()
                                if (previewing) {
                                    previewing = false
                                    return@TextButton
                                }
                                message = ""
                                previewing = true
                                val route = SpeechRoute(
                                    engineType = SpeechRoute.ENGINE_PLUGIN,
                                    engineValue = engineCode,
                                    speakerName = speakerName,
                                    toneID = speakerCode,
                                    source = SpeechRoute.SOURCE_MANUAL
                                )
                                previewJob = scope.launch {
                                    try {
                                        VoiceSamplePlayer.play(
                                            context = context,
                                            route = route,
                                            speedOverride = speed,
                                            pitchOverride = pitch,
                                            volumeOverride = volume
                                        )
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (e: Throwable) {
                                        message = "试听失败：${e.message?.take(80) ?: e.javaClass.simpleName}"
                                    } finally {
                                        previewing = false
                                    }
                                }
                            }
                        ) { Text(if (previewing) "停止试听" else "试听", color = colors.accent) }
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                speed = 1.0f
                                pitch = 1.0f
                                volume = 1.0f
                                message = "已重置为 1.00x（点击保存生效）"
                            }
                        ) { Text("恢复默认", color = colors.subText) }
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                previewJob?.cancel()
                                saving = true
                                val s = speed
                                val p = pitch
                                val v = volume
                                scope.launch {
                                    val updated = withContext(Dispatchers.IO) {
                                        TtsVoicePackRepository.updateSpeakerTuning(engineCode, speakerCode, s, p, v)
                                    }
                                    saving = false
                                    if (updated) {
                                        context.toastOnUi("已保存发音人调音")
                                        onSaved()
                                    } else {
                                        message = "仅已导入语音包的发音人支持持久化调音"
                                    }
                                }
                            }
                        ) { Text("保存", color = colors.accent, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TuningSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    colors: TtsPluginColors,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = colors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(formatFactor(value), color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun PluginAvatarThumbnail(
    avatarPath: String,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier
) {
    if (avatarPath.isBlank()) return
    var bitmap by remember(avatarPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(avatarPath) {
        bitmap = withContext(Dispatchers.IO) {
            decodeSampledBitmap(avatarPath, 96, 96)
        }
    }
    bitmap?.let { bmp ->
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
        )
    }
}

private fun decodeSampledBitmap(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
    val file = File(path)
    if (!file.exists() || !file.isFile) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outHeight / sample > reqHeight * 2 || bounds.outWidth / sample > reqWidth * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginCard(
    plugin: InstalledTtsPluginInfo,
    catalogVersion: Long,
    metadataVersion: Long,
    colors: TtsPluginColors,
    busy: Boolean,
    diagResults: Map<String, TtsEngineHealth>,
    diagBusy: Map<String, Boolean>,
    onCopyFingerprint: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onToggleSubEngine: (String, String, Boolean) -> Unit,
    onRetrust: () -> Unit,
    onRetryLoad: () -> Unit,
    onOpenConfig: (String, String, List<TtsRichConfigField>) -> Unit,
    onCreateInstance: (String, String, List<TtsRichConfigField>) -> Unit,
    onDiagnose: (String) -> Unit,
    onRefreshSpeakers: (String, String) -> Unit
) {
    val (statusText, statusColor) = when (plugin.status) {
        TtsPluginStatus.LOADED -> "已加载" to colors.accent
        TtsPluginStatus.DISABLED -> "未启用" to colors.subText
        TtsPluginStatus.CERT_MISMATCH -> "证书已变更" to colors.danger
        TtsPluginStatus.API_INCOMPATIBLE -> "API 不兼容" to colors.danger
        TtsPluginStatus.LOAD_ERROR -> "加载失败" to colors.danger
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, if (plugin.status == TtsPluginStatus.LOADED) colors.accent else colors.stroke)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plugin.displayName,
                        color = colors.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${plugin.packageName} · v${plugin.versionName}",
                        color = colors.subText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = plugin.enabled && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    enabled = !busy && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    onCheckedChange = onToggle
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(statusText, color = statusColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("API v${plugin.apiVersion}", color = colors.subText, fontSize = 11.sp)
                if (plugin.certSha256.isNotBlank()) {
                    Text(
                        "SHA256:${plugin.certSha256.take(12)}…",
                        color = colors.subText,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable(onClick = onCopyFingerprint)
                    )
                    Text(
                        "复制指纹",
                        color = colors.accent,
                        fontSize = 10.sp,
                        modifier = Modifier.clickable(onClick = onCopyFingerprint)
                    )
                }
            }
            if (plugin.description.isNotBlank()) {
                Text(plugin.description, color = colors.subText, fontSize = 11.sp)
            }
            if (plugin.errorMessage.isNotBlank()) {
                Text(plugin.errorMessage, color = colors.danger, fontSize = 11.sp)
            }
            if (plugin.status == TtsPluginStatus.CERT_MISMATCH) {
                TextButton(enabled = !busy, onClick = onRetrust) {
                    Text("重新确认并信任", color = colors.accent, fontSize = 12.sp)
                }
            }
            if (plugin.status == TtsPluginStatus.LOAD_ERROR) {
                TextButton(enabled = !busy, onClick = onRetryLoad) {
                    Text("重试加载", color = colors.accent, fontSize = 12.sp)
                }
            }
            val masterLoaded = plugin.status == TtsPluginStatus.LOADED
            val displayedEngines = remember(plugin.packageName, plugin.status, plugin.loadedEngineCodes, catalogVersion, metadataVersion) {
                if (masterLoaded && plugin.loadedEngineCodes.isNotEmpty()) {
                    plugin.loadedEngineCodes.map { code ->
                        val provider = TtsPluginManager.findProvider(code, includeDisabled = true)
                        KnownPluginEngine(
                            engineCode = provider?.descriptor?.engineCode?.trim()?.ifBlank { code } ?: code,
                            displayName = provider?.descriptor?.displayName?.ifBlank { code } ?: code,
                            mode = when (provider?.descriptor?.mode) {
                                TtsEngineMode.OFFLINE -> "offline"
                                TtsEngineMode.HYBRID -> "hybrid"
                                else -> "online"
                            },
                            maxConcurrency = provider?.descriptor?.maxConcurrency?.coerceIn(1, 8) ?: 1
                        )
                    }
                } else {
                    TtsEngineMetadataStore.knownPluginEngines(plugin.packageName)
                }
            }
            if (displayedEngines.isNotEmpty()) {
                Text(
                    text = "已加载引擎 (${displayedEngines.size})",
                    color = colors.subText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 4.dp)
                )
                displayedEngines.forEach { known ->
                    val code = known.engineCode
                    val provider = remember(code, catalogVersion, masterLoaded) {
                        if (masterLoaded) TtsPluginManager.findProvider(code, includeDisabled = true) else null
                    }
                    val fields = remember(code, catalogVersion, masterLoaded) {
                        if (masterLoaded) TtsPluginManager.effectiveConfigFields(code) else emptyList()
                    }
                    val missing = remember(code, catalogVersion, masterLoaded) {
                        if (masterLoaded) TtsPluginManager.missingRequiredConfigFields(code) else emptyList()
                    }
                    val subDisabled = remember(plugin.packageName, code, metadataVersion, catalogVersion) {
                        TtsPluginManager.isSubEngineDisabled(plugin.packageName, code)
                    }
                    val subEnabled = !subDisabled
                    val engineTitle = known.displayName.ifBlank { code }
                    val modeText = when (known.mode) {
                        "offline" -> "离线"
                        "hybrid" -> "混合"
                        else -> "在线"
                    }
                    val concurrency = known.maxConcurrency.coerceIn(1, 8)
                    val diag = diagResults[code]
                    val checking = diagBusy[code] == true
                    val stateLabel = when {
                        !masterLoaded -> "插件总开关已关闭 · 恢复后${if (subEnabled) "启用" else "保持停用"}"
                        subEnabled -> "已启用"
                        else -> "已停用（不参与选择与朗读）"
                    }

                    Surface(
                        color = colors.page,
                        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
                        border = BorderStroke(
                            1.dp,
                            if (masterLoaded && !subEnabled) colors.danger.copy(alpha = 0.35f) else colors.stroke
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        engineTitle,
                                        color = if (masterLoaded && subEnabled) colors.text else colors.subText,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "$code · $modeText · 并发 x$concurrency",
                                        color = colors.subText,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = subEnabled,
                                    enabled = !busy && masterLoaded,
                                    onCheckedChange = { checked ->
                                        onToggleSubEngine(plugin.packageName, code, checked)
                                    }
                                )
                            }
                            Text(
                                text = stateLabel,
                                color = when {
                                    !masterLoaded -> colors.subText
                                    subEnabled -> colors.accent
                                    else -> colors.danger
                                },
                                fontSize = 10.sp
                            )
                            if (missing.isNotEmpty()) {
                                Text(
                                    "缺少必填配置：${missing.joinToString("、") { it.label }}",
                                    color = colors.danger,
                                    fontSize = 10.sp
                                )
                            }
                            diag?.let { h ->
                                val msg = buildString {
                                    append(if (h.ok) "✓ " else "✗ ")
                                    append(h.message)
                                    if (h.latencyMs >= 0L) append(" (${h.latencyMs}ms)")
                                }
                                Text(msg, color = if (h.ok) colors.accent else colors.danger, fontSize = 10.sp)
                            }
                            if (masterLoaded) {
                                val supportsInstances = remember(code, catalogVersion) {
                                    TtsPluginManager.supportsCustomInstances(code)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (fields.isNotEmpty()) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { onOpenConfig(code, engineTitle, fields) }
                                        ) { Text("配置", color = colors.accent, fontSize = 11.sp) }
                                    }
                                    if (supportsInstances) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { onCreateInstance(code, engineTitle, fields) }
                                        ) { Text("+ 新建实例", color = colors.accent, fontSize = 11.sp) }
                                    }
                                    TextButton(
                                        enabled = !busy && !checking,
                                        onClick = { onDiagnose(code) }
                                    ) { Text(if (checking) "诊断中…" else "诊断", color = colors.accent, fontSize = 11.sp) }
                                    if (provider is TtsDynamicSpeakerProvider) {
                                        TextButton(
                                            enabled = !busy && !checking,
                                            onClick = { onRefreshSpeakers(code, engineTitle) }
                                        ) { Text("刷新音色", color = colors.accent, fontSize = 11.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePackCard(
    engine: TtsVoicePackEngine,
    speakerCount: Int,
    catalogVersion: Long,
    metadataVersion: Long,
    colors: TtsPluginColors,
    busy: Boolean,
    diagResult: TtsEngineHealth?,
    isDiagnosing: Boolean,
    onOpenSpeakers: () -> Unit,
    onOpenConfig: (String, String, List<TtsRichConfigField>) -> Unit,
    onRename: () -> Unit,
    onRefreshSpeakers: (String, String) -> Unit,
    onDiagnose: (String) -> Unit,
    onClearCache: (String, String) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val provider = remember(engine.engineCode, catalogVersion) {
        TtsPluginManager.findProvider(engine.engineCode, includeDisabled = true)
    }
    val manuallyDisabled = remember(engine.engineCode, catalogVersion, metadataVersion) {
        TtsPluginManager.isEngineManuallyDisabled(engine.engineCode)
    }
    val fields = remember(engine.engineCode, catalogVersion) { TtsPluginManager.effectiveConfigFields(engine.engineCode) }
    val packValid = remember(engine.engineCode, catalogVersion, provider) {
        provider != null && TtsPluginManager.isPackValid(engine.engineCode)
    }
    var sizeBytes by remember(engine.engineCode, engine.updatedAt) { mutableStateOf(0L) }
    LaunchedEffect(engine.engineCode, engine.updatedAt) {
        sizeBytes = withContext(Dispatchers.IO) {
            TtsVoicePackRepository.packDiskSizeBytes(engine.engineCode, context)
        }
    }
    val title = engine.name.ifBlank { engine.engineCode }
    val bindingLabel = when {
        provider == null -> "未安装/未启用对应插件" to colors.danger
        manuallyDisabled -> "已在插件管理中停用" to colors.danger
        !packValid -> "语音包校验未通过" to colors.danger
        else -> "已绑定 · ${provider.descriptor.displayName}" to colors.accent
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.card,
        shape = RoundedCornerShape(context.composeActionRadius()),
        border = BorderStroke(1.dp, if (provider != null && packValid) colors.stroke else colors.danger.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${engine.engineCode} · ${if (engine.isOffline) "离线" else "在线"} · ${speakerCount} 个发言人 · ${formatBytes(sizeBytes)}",
                        color = colors.subText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(bindingLabel.first, color = bindingLabel.second, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            diagResult?.let { h ->
                val msg = buildString {
                    append(if (h.ok) "✓ " else "✗ ")
                    append(h.message)
                    if (h.latencyMs >= 0L) append(" (${h.latencyMs}ms)")
                }
                Text(msg, color = if (h.ok) colors.accent else colors.danger, fontSize = 10.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !busy && speakerCount > 0, onClick = onOpenSpeakers) {
                    Text("调音/发言人", color = colors.accent, fontSize = 11.sp)
                }
                if (provider != null && fields.isNotEmpty()) {
                    TextButton(enabled = !busy, onClick = { onOpenConfig(engine.engineCode, title, fields) }) {
                        Text("配置", color = colors.accent, fontSize = 11.sp)
                    }
                }
                TextButton(enabled = !busy, onClick = onRename) {
                    Text("重命名", color = colors.accent, fontSize = 11.sp)
                }
                if (provider is TtsDynamicSpeakerProvider) {
                    TextButton(
                        enabled = !busy && !isDiagnosing,
                        onClick = { onRefreshSpeakers(engine.engineCode, title) }
                    ) {
                        Text("刷新音色", color = colors.accent, fontSize = 11.sp)
                    }
                }
                if (provider != null) {
                    TextButton(enabled = !busy && !isDiagnosing, onClick = { onDiagnose(engine.engineCode) }) {
                        Text(if (isDiagnosing) "诊断中…" else "诊断", color = colors.accent, fontSize = 11.sp)
                    }
                }
                TextButton(enabled = !busy, onClick = { onClearCache(engine.engineCode, title) }) {
                    Text("清缓存", color = colors.subText, fontSize = 11.sp)
                }
                TextButton(enabled = !busy, onClick = onDelete) {
                    Text("删除", color = colors.danger, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun PluginTabPill(
    text: String,
    selected: Boolean,
    colors: TtsPluginColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        color = if (selected) colors.page else Color.Transparent,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = if (selected) BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)) else null
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                color = if (selected) colors.accent else colors.subText,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PluginActionPill(
    text: String,
    colors: TtsPluginColors,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Text(
            text = text,
            color = if (enabled) colors.text else colors.subText,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

private fun Float.isDefaultTuning(): Boolean = kotlin.math.abs(this - 1.0f) < 0.005f

private fun formatFactor(value: Float): String = String.format(Locale.ROOT, "%.2fx", value)

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.ROOT, "%.1f MB", mb)
    return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0)
}

private data class TtsPluginColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberTtsPluginColors(): TtsPluginColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val accent = context.accentColor
    return TtsPluginColors(
        page = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = Color(if (night) 0x26ffffff else 0x18000000),
        accent = Color(accent),
        danger = Color(ColorUtils.blendColors(0xffff4444.toInt(), accent, 0.08f))
    )
}
