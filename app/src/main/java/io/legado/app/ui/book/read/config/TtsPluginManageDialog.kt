package io.legado.app.ui.book.read.config

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.extra.SuperArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import io.legado.app.lib.theme.UiDesignEngine
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabRowDefaults
import top.yukonga.miuix.kmp.basic.IconButton as NativeMiuixIconButton
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.book.read.readerMotionEnabled
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabRowWithContour
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.LayoutDirection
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
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.plugin.PluginEngineInUseException
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import io.legado.app.help.readaloud.speech.KnownPluginEngine
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.config.compose.rememberReadableFullPageSettingPalette
import io.legado.app.ui.config.compose.readableSettingColor
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.ColorUtils
import org.json.JSONArray
import io.legado.app.utils.sendToClip
import io.legado.app.utils.toastOnUi
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsDynamicSpeakerProvider
import io.legado.tts.plugin.api.TtsEngineHealth
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsPluginContract
import io.legado.tts.plugin.api.TtsRichConfigField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    private var fileManagementBinding: FileTtsManagementPortBinding? = null


    private var importBusy by mutableStateOf(false)
    private var importStatusMessage by mutableStateOf("")
    private var pendingCustomConfigEngineCode: String? = null
    private var pendingCustomConfigEngineTitle: String? = null

    private val pluginConfigActivityLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val code = pendingCustomConfigEngineCode
        val title = pendingCustomConfigEngineTitle.orEmpty().ifBlank { code.orEmpty() }
        pendingCustomConfigEngineCode = null
        pendingCustomConfigEngineTitle = null
        if (result.resultCode != Activity.RESULT_OK || code.isNullOrBlank()) return@registerForActivityResult
        val data = result.data
        val resultJson = data?.getStringExtra(TtsPluginContract.EXTRA_RESULT_CONFIG_JSON).orEmpty()
        val resultMessage = data?.getStringExtra(TtsPluginContract.EXTRA_RESULT_MESSAGE).orEmpty().trim()
        if (resultJson.isBlank()) {
            if (resultMessage.isNotBlank()) {
                importStatusMessage = resultMessage
                toastOnUi(resultMessage)
            }
            return@registerForActivityResult
        }
        importBusy = true
        lifecycleScope.launch {
            try {
                val applied = withContext(Dispatchers.IO) {
                    TtsPluginManager.applyCustomConfigResult(code, resultJson)
                }
                val msg = when {
                    resultMessage.isNotBlank() -> resultMessage
                    applied -> "已更新「$title」配置"
                    else -> "「$title」返回的配置格式无效"
                }
                importStatusMessage = msg
                toastOnUi(msg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Throwable) {
                val err = "保存插件配置失败：${e.message ?: e.javaClass.simpleName}"
                AppLog.put(err, e)
                importStatusMessage = err
                toastOnUi(err)
            } finally {
                importBusy = false
            }
        }
    }

    private val launchCustomConfig: (String, String) -> Unit = { code, title ->
        val intent = TtsPluginManager.buildCustomConfigIntent(code, title)
        if (intent == null) {
            toastOnUi("未找到「$title」对应的原生配置页")
        } else {
            pendingCustomConfigEngineCode = code
            pendingCustomConfigEngineTitle = title
            runCatching {
                pluginConfigActivityLauncher.launch(intent)
            }.onFailure { err ->
                pendingCustomConfigEngineCode = null
                pendingCustomConfigEngineTitle = null
                val msg = "无法打开「$title」配置页：${err.message ?: err.javaClass.simpleName}"
                AppLog.put(msg, err)
                toastOnUi(msg)
            }
        }
    }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_Legado_FullPageManagement)
    }

    override fun onStart() {
        super.onStart()
        dialog?.setCanceledOnTouchOutside(false)
        dialog?.window?.let { window ->
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            window.setWindowAnimations(0)
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Full-page Surface, not the rounded legacy dialog drawable, owns the screen.
        view.clipToOutline = false
        view.background = null
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) = Unit

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        fileManagementBinding?.revoke()
        val binding = FileTtsManagementPortBinding()
        fileManagementBinding = binding
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val pageColor = rememberTtsPluginColors().page.toArgb()
                    SideEffect {
                        (dialog?.window ?: activity?.window)?.let { window ->
                            window.decorView.setBackgroundColor(pageColor)
                            val darkIcons = ColorUtils.prefersDarkForeground(pageColor)
                            window.navigationBarColor = if (darkIcons && Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
                                android.graphics.Color.BLACK else android.graphics.Color.TRANSPARENT
                            WindowCompat.getInsetsController(window, window.decorView).apply {
                                isAppearanceLightStatusBars = darkIcons
                                isAppearanceLightNavigationBars = darkIcons
                            }
                        }
                    }
                    CompositionLocalProvider(LocalPluginBackOwner provides ((dialog as? OnBackPressedDispatcherOwner) ?: (activity as? OnBackPressedDispatcherOwner))) {
                    TtsPluginManageDialog(
                        onDismiss = { (activity as? AudioResourceManagementActivity)?.returnFromSection(this@TtsPluginManageDialogFragment) ?: dismissAllowingStateLoss() },
                        onImportVoicePack = {
                            importVoicePacksLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                        onLaunchCustomConfig = launchCustomConfig,
                        externalBusy = importBusy,
                        externalStatus = importStatusMessage,
                        fileManagementPort = binding
                    )
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        // Invalidate view admission before composition disposal; an activity
        // result while the picker is open does not itself revoke the view.
        fileManagementBinding?.revoke()
        fileManagementBinding = null
        super.onDestroyView()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TtsPluginManageDialog(
    onDismiss: () -> Unit,
    onImportVoicePack: () -> Unit,
    onLaunchCustomConfig: (String, String) -> Unit = { _, _ -> },
    externalBusy: Boolean = false,
    externalStatus: String = "",
    fileManagementPort: FileTtsManagementPort? = null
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

    val pagerState = rememberPagerState(pageCount = { if (fileManagementPort == null) 2 else 3 })
    val selectedTab = pagerState.currentPage
    val fileController = remember(fileManagementPort, selectedTab) {
        if (selectedTab == 2) fileManagementPort?.let { FileTtsManagementController(it, scope) } else null
    }
    DisposableEffect(fileController) { onDispose { fileController?.close() } }
    var pluginDetail by remember { mutableStateOf<String?>(null) }
    var packDetail by remember { mutableStateOf<String?>(null) }
    val pluginListState = rememberLazyListState()
    val packListState = rememberLazyListState()
    val detailListState = androidx.compose.runtime.key(pluginDetail, packDetail) { rememberLazyListState() }

    var pendingTrust by remember { mutableStateOf<InstalledTtsPluginInfo?>(null) }
    var pendingDeletePack by remember { mutableStateOf<TtsVoicePackEngine?>(null) }
    var deleteFailure by remember { mutableStateOf("") }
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
            }.onSuccess { result ->
                val summary = "收到 ${result.received} 个，核对 ${result.accepted} 个，跳过归属未核对 ${result.skipped} 个；保留历史目录"
                statusMessage = "「$title」$summary（本次返回不保证完整）"
                context.toastOnUi(summary)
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

    LaunchedEffect(plugins, packEngines, pluginDetail, packDetail) {
        if (pluginDetail != null && plugins.none { it.packageName == pluginDetail }) pluginDetail = null
        if (packDetail != null && packEngines.none { it.engineCode == packDetail }) packDetail = null
    }
    val detail = pluginDetail != null || packDetail != null
    val parentVisible = configTarget == null && speakersTarget == null
    val navigationDepth = when {
        configTarget != null || speakersTarget != null -> 2
        detail -> 1
        else -> 0
    }
    val pageMotion = rememberAudioManagementMotion(navigationDepth)
    val navigateBack: () -> Unit = {
        when (pluginManagerBackAction(effectiveBusy, pluginDetail != null, packDetail != null)) {
            PluginManagerBackAction.STAY -> Unit
            PluginManagerBackAction.CLOSE_PLUGIN_DETAIL -> pluginDetail = null
            PluginManagerBackAction.CLOSE_PACK_DETAIL -> packDetail = null
            PluginManagerBackAction.CLOSE_MANAGER -> { fileController?.close(); onDismiss() }
        }
    }
    PluginBackHandler(enabled = parentVisible) { navigateBack() }
    if (parentVisible) {
        PluginPageHost(fullPage = true, onDismiss = navigateBack, colors = colors, maxWidth = 560) {
                Column(modifier = Modifier.fillMaxSize().then(pageMotion).padding(horizontal = 4.dp)) {
                    AppChromeTopBar(
                        title = when {
                            pluginDetail != null -> plugins.firstOrNull { it.packageName == pluginDetail }?.displayName ?: "插件与引擎设置"
                            packDetail != null -> packEngines.firstOrNull { it.engineCode == packDetail }?.let { it.name.ifBlank { it.engineCode } } ?: "语音包详情"
                            else -> "插件与扩展"
                        },
                        color = colors.page,
                        contentColor = colors.text,
                        palette = rememberAppManagementPalette(),
                        onBack = navigateBack
                    ) {
                        if (!detail) {
                            if (selectedTab == 0) {
                                AppChromeIconAction(R.drawable.ic_refresh_black_24dp, "重新扫描", colors.text, onClick = {
                                    busy = true
                                    statusMessage = ""
                                    scope.launch {
                                        val list = withContext(Dispatchers.IO) { TtsPluginManager.refreshPlugins(notifyReadAloud = true) }
                                        statusMessage = "已扫描 ${list.size} 个插件"
                                        busy = false
                                    }
                                }, enabled = !effectiveBusy)
                                AppChromeOverflow(actionsProvider = {
                                    listOf(AppManagementMenuAction("清理插件缓存", enabled = !effectiveBusy) {
                                        busy = true
                                        scope.launch {
                                            val freed = withContext(Dispatchers.IO) { TtsPluginManager.clearPluginCache(context = context) }
                                            statusMessage = "已清理插件缓存（释放 ${formatBytes(freed)}）"
                                            busy = false
                                        }
                                    })
                                }, palette = rememberAppManagementPalette(), enabled = !effectiveBusy)
                            } else if (selectedTab == 1) {
                                AppChromeIconAction(R.drawable.ic_import, "导入语音包 (.zip)", colors.text,
                                    onClick = onImportVoicePack, enabled = !effectiveBusy)
                            }
                        }
                    }
                    if (!detail) {
                        AudioManagementTabs(
                            labels = listOf("已安装插件 (${plugins.size})", "语音包与实例 (${packEngines.size})") +
                                if (fileManagementPort == null) emptyList() else listOf("文件插件"),
                            selected = selectedTab,
                            palette = colors.toAudioPalette(),
                            onSelect = { page ->
                                if (!effectiveBusy && selectedTab != page) {
                                    fileController?.close()
                                    scope.launch {
                                    if (AppConfig.isEInkMode || selectedTab == 2 || page == 2) pagerState.scrollToPage(page)
                                    else pagerState.animateScrollToPage(page)
                                    }
                                }
                            }
                        )
                    }
                    val listContent: @Composable (Int, Modifier) -> Unit = { page, modifier ->
                    LazyColumn(
                        modifier = modifier.fillMaxWidth().padding(top = 12.dp),
                        state = if (detail) detailListState else if (page == 0) pluginListState else packListState,
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (displayedStatus.isNotBlank()) {
                            item(key = "plugin-management-status") {
                                Text(displayedStatus, color = colors.subText, fontSize = 13.sp, lineHeight = 19.sp)
                            }
                        }
                        if (page == 0) {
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
                                items(plugins.filter { pluginDetail == null || it.packageName == pluginDetail }, key = { it.packageName }) { plugin ->
                                    PluginCard(
                                        plugin = plugin,
                                        showDetails = detail,
                                        onOpenDetails = { pluginDetail = plugin.packageName },
                                        catalogVersion = catalogVersion,
                                        metadataVersion = metadataVersion,
                                        colors = colors,
                                        busy = effectiveBusy,
                                        diagResults = diagResults,
                                        diagBusy = diagBusy,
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
                                        onLaunchCustomConfig = onLaunchCustomConfig,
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
                                        text = "尚无导入语音包或引擎实例。\n可在已安装插件中创建实例，或从 ZIP 导入语音包。",
                                        color = colors.subText,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        modifier = Modifier.padding(vertical = 18.dp)
                                    )
                                }
                            } else {
                                val speakersByCode = packSpeakers.groupBy { it.engineCode.lowercase() }
                                items(packEngines.filter { packDetail == null || it.engineCode == packDetail }, key = { it.engineCode }) { engine ->
                                    val speakers = speakersByCode[engine.engineCode.lowercase()].orEmpty()
                                    VoicePackCard(
                                        engine = engine,
                                        showDetails = detail,
                                        onOpenDetails = { packDetail = engine.engineCode },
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
                                        onLaunchCustomConfig = onLaunchCustomConfig,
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
                                        onDelete = { deleteFailure = ""; pendingDeletePack = engine }
                                    )
                                }
                            }
                        }
                        if (!detail) item(key = "manager-note") {
                            Text(
                                if (page == 0) "插件与应用同进程运行，首次启用或证书变化需确认签名。"
                                else "支持批量导入 MultiTTS 在线、离线语音包。",
                                color = colors.subText, fontSize = 12.sp, lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                    }
                    if (detail) {
                        listContent(if (pluginDetail != null) 0 else 1, Modifier.weight(1f))
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            userScrollEnabled = fileController == null && AudioManagementPresentationPolicy.canSwipe(busy = effectiveBusy)
                        ) { page ->
                            if (page == 2) fileController?.let { FileTtsManagementPage(it, colors, Modifier.fillMaxSize()) }
                            else listContent(page, Modifier.fillMaxSize())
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
        val importIds = remember(catalogVersion) { TtsPluginManager.allImporters().map { it.importerId }.toSet() }
        val kind = audioExtensionKind(target, importIds)
        AlertDialog(
            onDismissRequest = { if (!effectiveBusy) pendingDeletePack = null },
            title = { Text("删除${kind.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定删除「${target.name.ifBlank { target.engineCode }}」及其配置和音色记录吗？仍被书籍、角色、默认声音或配音分组引用时不会删除，请先解除引用或停用。")
                    if (deleteFailure.isNotBlank()) Text(deleteFailure, color = colors.danger)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !effectiveBusy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    TtsVoicePackRepository.deletePack(target.engineCode, context)
                                }
                                statusMessage = "已删除${kind.label}：${target.name.ifBlank { target.engineCode }}"
                                packDetail = null
                                pendingDeletePack = null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: PluginEngineInUseException) {
                                statusMessage = e.message ?: "该引擎仍被引用，请先解除引用或停用"
                                deleteFailure = statusMessage
                                context.toastOnUi(statusMessage)
                            } catch (e: Exception) {
                                statusMessage = e.localizedMessage ?: "删除失败，未确认删除"
                                deleteFailure = statusMessage
                                context.toastOnUi(statusMessage)
                            } finally {
                                busy = false
                            }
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
                pluginDetail = null
                packDetail = null
                scope.launch {
                    if (AppConfig.isEInkMode) pagerState.scrollToPage(1)
                    else pagerState.animateScrollToPage(1)
                }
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
            fullPage = true,
            pageMotion = pageMotion,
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
            fullPage = true,
            pageMotion = pageMotion,
            onDismiss = { speakersTarget = null }
        )
    }
}

private val LocalPluginBackOwner = staticCompositionLocalOf<OnBackPressedDispatcherOwner?> { null }

@Composable
private fun PluginBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val owner = LocalPluginBackOwner.current ?: return
    val latestBack by rememberUpdatedState(onBack)
    DisposableEffect(owner, enabled) {
        val callback = object : OnBackPressedCallback(enabled) {
            override fun handleOnBackPressed() = latestBack()
        }
        owner.onBackPressedDispatcher.addCallback(callback)
        onDispose { callback.remove() }
    }
}

/** Within plugin management this is one page in the fragment's native window.
 *  Other legacy callers keep their existing modal contract. */
@Composable
private fun PluginPageHost(
    fullPage: Boolean,
    onDismiss: () -> Unit,
    colors: TtsPluginColors,
    maxWidth: Int,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val themedContent: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) { content() }
    }
    if (fullPage) {
        Surface(modifier = Modifier.fillMaxSize(), color = colors.page) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) { themedContent() }
            }
        }
    } else {
        Dialog(onDismissRequest = onDismiss) {
            Surface(
                modifier = Modifier.fillMaxWidth().widthIn(max = maxWidth.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) { themedContent() }
        }
    }
}

@Composable
private fun DiscardPluginEditsDialog(onKeep: () -> Unit, onDiscard: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text("放弃未保存的修改？") },
        text = { Text("已保存的配置不会受到影响。") },
        confirmButton = { TextButton(onClick = onDiscard) { Text("放弃修改") } },
        dismissButton = { TextButton(onClick = onKeep) { Text("继续编辑") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TtsPluginEngineConfigDialog(
    engineCode: String,
    engineTitle: String,
    fields: List<TtsRichConfigField>,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    fullPage: Boolean = false,
    pageMotion: Modifier = Modifier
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
    var initialValues by remember(engineCode) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var confirmDiscard by remember(engineCode) { mutableStateOf(false) }
    val requestBack: () -> Unit = {
        when (pluginEditBackAction(saving, fullPage && !loading && values.toMap() != initialValues)) {
            PluginEditBackAction.STAY -> Unit
            PluginEditBackAction.CONFIRM_DISCARD -> confirmDiscard = true
            PluginEditBackAction.CLOSE -> onDismiss()
        }
    }
    PluginBackHandler(enabled = fullPage) { if (!confirmDiscard) requestBack() }

    LaunchedEffect(engineCode, fields) {
        loading = true
        val current = withContext(Dispatchers.IO) {
            TtsPluginManager.getEngineConfig(engineCode)
        }
        values.clear()
        fields.forEach { field ->
            values[field.key] = current[field.key] ?: field.defaultValue
        }
        initialValues = values.toMap()
        loading = false
    }

    PluginPageHost(fullPage, requestBack, colors, 500) {
                Column(modifier = (if (fullPage) Modifier.fillMaxSize().then(pageMotion) else Modifier).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "配置 · $engineTitle",
                            color = colors.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = if (fullPage) 3 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(enabled = !saving, onClick = requestBack) {
                            Text(if (fullPage) "返回" else "关闭", color = colors.subText)
                        }
                    }
                    if (loading) {
                        Text("正在读取当前配置…", color = colors.subText, fontSize = 14.sp, modifier = if (fullPage) Modifier.weight(1f) else Modifier)
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (fullPage) Modifier.weight(1f) else Modifier.heightIn(max = 380.dp)),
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
                        TextButton(enabled = !saving, onClick = requestBack) {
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
    if (confirmDiscard) DiscardPluginEditsDialog(
        onKeep = { confirmDiscard = false },
        onDiscard = { confirmDiscard = false; onDismiss() }
    )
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
                    LegadoMiuixSwitch(
                        checked = currentVal.equals("true", ignoreCase = true) || currentVal == "1",
                        onCheckedChange = { onValueChange(it.toString()) },
                        palette = colors.toAudioPalette()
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

/** Management-only entries include suppressed codes which a later provider refresh no longer returns. */
internal data class PluginSpeakerManagementItem(
    val code: String,
    val speaker: TtsVoicePackSpeaker?,
    val status: PluginSpeakerStatus
) {
    val name: String get() = speaker?.name?.ifBlank { code } ?: code
}

internal fun pluginSpeakerManagementItems(
    speakers: List<TtsVoicePackSpeaker>,
    suppressed: Map<String, PluginSpeakerStatus>
): List<PluginSpeakerManagementItem> = buildList {
    speakers.distinctBy { it.code }.forEach { speaker ->
        add(PluginSpeakerManagementItem(speaker.code, speaker, suppressed[speaker.code] ?: PluginSpeakerStatus.ENABLED))
    }
    val known = speakers.mapTo(hashSetOf()) { it.code }
    suppressed.filter { (code, status) -> code !in known && status != PluginSpeakerStatus.ENABLED }
        .forEach { (code, status) -> add(PluginSpeakerManagementItem(code, null, status)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TtsVoicePackSpeakersDialog(
    engine: TtsVoicePackEngine,
    speakers: List<TtsVoicePackSpeaker>,
    onDismiss: () -> Unit,
    fullPage: Boolean = false,
    pageMotion: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    val metadataVersion by TtsEngineMetadataStore.version.collectAsState()
    val catalogVersion by TtsPluginManager.catalogVersion.collectAsState()
    val previewUnavailable = remember(engine.engineCode, catalogVersion, metadataVersion) {
        pluginSpeakerPreviewUnavailable(engine.engineCode)
    }
    val dynamicView = remember(engine.engineCode, catalogVersion, metadataVersion, speakers) {
        TtsPluginManager.dynamicCatalogView(engine.engineCode)
    }
    val management = remember(engine.engineCode, speakers, metadataVersion) {
        pluginSpeakerManagementItems(speakers, TtsEngineMetadataStore.pluginSpeakerStatuses(engine.engineCode))
    }
    fun isPending(item: PluginSpeakerManagementItem): Boolean =
        item.speaker != null && dynamicView?.status(item.code)?.let {
            it != TtsPluginManager.DynamicVoiceStatus.VERIFIED
        } == true
    val reviewOwner = remember(engine.engineCode) { TtsPluginManager.newLegacyReviewOwner() }
    var pendingReview by remember(engine.engineCode) { mutableStateOf<TtsPluginManager.LegacyVoiceReview?>(null) }
    var reviewSelected by remember(engine.engineCode) { mutableStateOf(emptySet<String>()) }
    var reviewAccountConfirmed by remember(engine.engineCode) { mutableStateOf(false) }
    val reviewGate = remember(reviewOwner) { LegacyVoiceReviewUiGate<TtsPluginManager.LegacyVoiceReview>() }
    DisposableEffect(reviewOwner) { onDispose {
        reviewGate.close()
        TtsPluginManager.revokeLegacyReview(reviewOwner)
    } }
    var query by rememberSaveable(engine.engineCode) { mutableStateOf("") }
    var statusFilter by rememberSaveable(engine.engineCode) { mutableStateOf(PluginSpeakerStatus.ENABLED.name) }
    var tuningTarget by remember { mutableStateOf<TtsVoicePackSpeaker?>(null) }
    var removeTarget by remember { mutableStateOf<PluginSpeakerManagementItem?>(null) }
    var operationBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var previewJob by remember(engine.engineCode) { mutableStateOf<Job?>(null) }
    var previewCode by remember(engine.engineCode) { mutableStateOf<String?>(null) }
    var previewGeneration by remember(engine.engineCode) { mutableStateOf(0L) }
    val stopPreview: () -> Unit = {
        val wasPlaying = previewCode != null
        previewGeneration++
        previewCode = null
        previewJob?.cancel()
        previewJob = null
        if (wasPlaying) VoiceSamplePlayer.stopCurrent()
    }
    DisposableEffect(engine.engineCode) { onDispose { stopPreview() } }
    LaunchedEffect(management, previewCode, previewUnavailable, dynamicView) {
        if (previewCode != null && (previewUnavailable != null || management.none {
                it.code == previewCode && it.speaker != null && it.status != PluginSpeakerStatus.REMOVED && !isPending(it)
            })) stopPreview()
    }
    LaunchedEffect(management, tuningTarget, dynamicView) {
        val target = tuningTarget
        if (target != null && management.none {
                it.code == target.code && it.speaker != null && it.status == PluginSpeakerStatus.ENABLED && !isPending(it)
            }) tuningTarget = null
    }
    val closePage: () -> Unit = { if (!operationBusy) {
        reviewGate.close()
        TtsPluginManager.revokeLegacyReview(reviewOwner)
        stopPreview()
        onDismiss()
    } }
    val speakerListState = rememberLazyListState()
    val tuningMotion = rememberAudioManagementMotion(if (tuningTarget == null) 2 else 3)
    PluginBackHandler(enabled = fullPage && tuningTarget == null, onBack = closePage)
    val tagsByCode = remember(speakers) {
        speakers.associate { it.code to parseSpeakerTags(it.tagsJson) }
    }
    val filtered = remember(management, query, statusFilter, tagsByCode, dynamicView) {
        val term = query.trim()
        management.filter { item ->
            (if (statusFilter == "PENDING") isPending(item)
            else item.status.name == statusFilter && !isPending(item)) && (term.isEmpty() ||
                item.name.contains(term, ignoreCase = true) || item.code.contains(term, ignoreCase = true) ||
                item.speaker?.let { it.desc.contains(term, ignoreCase = true) || it.groupName.contains(term, ignoreCase = true) } == true ||
                tagsByCode[item.code].orEmpty().any { it.contains(term, ignoreCase = true) })
        }
    }
    LaunchedEffect(statusFilter, query) { speakerListState.scrollToItem(0) }

    fun mutate(item: PluginSpeakerManagementItem, remove: Boolean = false) {
        if (operationBusy) return
        if (previewCode == item.code) stopPreview()
        operationBusy = true
        message = ""
        scope.launch {
            try {
                val changed = withContext(Dispatchers.IO) {
                    when {
                        remove -> TtsVoicePackRepository.removePluginSpeakerFromCatalog(engine.engineCode, item.code)
                        item.status == PluginSpeakerStatus.ENABLED -> TtsVoicePackRepository.setPluginSpeakerEnabled(engine.engineCode, item.code, false)
                        else -> TtsVoicePackRepository.restorePluginSpeaker(engine.engineCode, item.code)
                    }
                }
                if (changed) message = when {
                    remove -> "已从本地目录移除，可在已移除中恢复"
                    item.status == PluginSpeakerStatus.ENABLED -> "已停用"
                    else -> "已恢复"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = error.message?.take(160) ?: "操作未完成，请重试"
            } finally {
                operationBusy = false
                removeTarget = null
            }
        }
    }

    fun preview(item: PluginSpeakerManagementItem) {
        val sp = item.speaker ?: return
        if (operationBusy || item.status == PluginSpeakerStatus.REMOVED) return
        if (TtsPluginManager.dynamicToneStatus(engine.engineCode, item.code)?.let {
                it != TtsPluginManager.DynamicVoiceStatus.VERIFIED
            } == true) { message = "来源未核对，无法试听"; return }
        if (previewCode == item.code) { stopPreview(); return }
        pluginSpeakerPreviewUnavailable(engine.engineCode)?.let { message = it; return }
        // VoiceSamplePlayer itself transfers/cancels the single preview session; do not
        // resume formal playback between two immediate previews.
        val generation = ++previewGeneration
        previewCode = item.code
        message = ""
        // Enter the player's generation/held-pause-token handoff synchronously on the UI
        // dispatcher, before another tap can queue a stale preview or let formal reading resume.
        previewJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (previewGeneration != generation) return@launch
            try {
                VoiceSamplePlayer.play(
                    context = context,
                    route = SpeechRoute(
                        engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = sp.engineCode,
                        speakerName = sp.name.ifBlank { sp.code }, toneID = sp.code,
                        source = SpeechRoute.SOURCE_MANUAL
                    ),
                    speedOverride = sp.speed, pitchOverride = sp.pitch, volumeOverride = sp.volume
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (previewGeneration == generation) message = "试听失败：${error.message?.take(100) ?: error.javaClass.simpleName}"
            } finally {
                if (previewGeneration == generation) { previewCode = null; previewJob = null }
            }
        }
    }

    if (!fullPage || tuningTarget == null) {
        PluginPageHost(fullPage, closePage, colors, 520) {
            Column(
                modifier = (if (fullPage) Modifier.fillMaxSize().then(pageMotion).then(tuningMotion) else Modifier).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val pagePalette = rememberAppManagementPalette()
                AppChromeTopBar(
                    "发言人管理", colors.page, colors.text, pagePalette, closePage
                ) {}
                Text(engine.name.ifBlank { engine.engineCode }, color = colors.subText,
                    fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp))
                AppChromeSearch(query = query, hint = "搜索名称 / ID / 标签 / 描述",
                    palette = pagePalette, onQueryChange = { if (query != it) stopPreview(); query = it })
                val statuses = listOf(
                    PluginSpeakerStatus.ENABLED.name to "可用",
                    PluginSpeakerStatus.DISABLED.name to "已停用",
                    PluginSpeakerStatus.REMOVED.name to "已移除"
                ) + if (management.any(::isPending)) listOf("PENDING" to "待核对") else emptyList()
                val labels = statuses.map { (status, label) -> "$label (${management.count {
                    if (status == "PENDING") isPending(it) else !isPending(it) && it.status.name == status
                }})" }
                val selectedStatus = statuses.indexOfFirst { it.first == statusFilter }.coerceAtLeast(0)
                // A busy mutation keeps the existing status selected and blocks changes.
                // Native tabs otherwise replace three heavy, independently framed buttons.
                if (operationBusy) {
                    AudioCompactActions {
                        labels.forEachIndexed { index, label ->
                            PluginControlButton(label, colors, enabled = false, primary = selectedStatus == index,
                                selectedState = selectedStatus == index, onClick = {})
                        }
                    }
                } else {
                    AudioManagementTabs(labels, selectedStatus, colors.toAudioPalette()) { index ->
                        statuses.getOrNull(index)?.let { (status, _) ->
                            if (statusFilter != status) { stopPreview(); statusFilter = status }
                        }
                    }
                }
                if (statusFilter == "PENDING" && management.any(::isPending)) {
                    Text("历史音色已保留；待核对或当前来源已缺失的音色不能试听或配音。仅待核对音色可以核对，本次查询当前音源一次。",
                        color = colors.subText, fontSize = 12.sp)
                    TextButton(enabled = !operationBusy && management.any {
                        it.speaker != null && dynamicView?.status(it.code) == TtsPluginManager.DynamicVoiceStatus.UNKNOWN
                    }, onClick = {
                        if (!operationBusy && pendingReview == null) reviewGate.begin()?.let { attempt ->
                            // Cancel only this page's audition, never another owner's global playback.
                            previewGeneration++
                            previewCode = null
                            previewJob?.cancel()
                            previewJob = null
                            operationBusy = true
                            scope.launch {
                                try {
                                    val receipt = TtsPluginManager.beginLegacyVoiceReview(reviewOwner, engine.engineCode)
                                    if (reviewGate.publish(attempt, receipt)) {
                                        reviewSelected = emptySet()
                                        reviewAccountConfirmed = false
                                        pendingReview = receipt
                                    } else TtsPluginManager.cancelLegacyReview(reviewOwner, receipt)
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { message = "未能安全核对历史音色；请检查当前音源、账户和配置，原目录已保留" }
                                finally { reviewGate.failed(attempt); operationBusy = false }
                            }
                        }
                    }) { Text("核对历史音色") }
                }
                LaunchedEffect(statuses, statusFilter) {
                    if (statuses.none { it.first == statusFilter }) statusFilter = PluginSpeakerStatus.ENABLED.name
                }
                if (previewUnavailable != null) {
                    Text(previewUnavailable, color = colors.subText, fontSize = 12.sp)
                }
                if (message.isNotBlank()) Text(message, color = colors.subText, fontSize = 12.sp)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (fullPage) Modifier.weight(1f) else Modifier.heightIn(min = 120.dp, max = 420.dp)),
                    state = speakerListState,
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    if (filtered.isEmpty()) {
                        item { Text("没有匹配的发言人", color = colors.subText, fontSize = 12.sp, modifier = Modifier.padding(12.dp)) }
                    } else {
                        itemsIndexed(filtered, key = { _, item -> item.code }) { index, item ->
                            val radius = if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) 20.dp else 16.dp
                            val shape = RoundedCornerShape(
                                topStart = if (index == 0) radius else 0.dp,
                                topEnd = if (index == 0) radius else 0.dp,
                                bottomStart = if (index == filtered.lastIndex) radius else 0.dp,
                                bottomEnd = if (index == filtered.lastIndex) radius else 0.dp
                            )
                            Box(Modifier.fillMaxWidth().clip(shape).background(colors.card)) {
                            PluginSpeakerManagementRow(
                                item = item, tags = tagsByCode[item.code].orEmpty(), colors = colors.copy(page = colors.card),
                                busy = operationBusy, previewing = previewCode == item.code,
                                previewUnavailable = when (dynamicView?.status(item.code)) {
                                    TtsPluginManager.DynamicVoiceStatus.MISSING -> "当前来源已缺失"
                                    TtsPluginManager.DynamicVoiceStatus.UNKNOWN -> "来源未核对"
                                    else -> previewUnavailable
                                },
                                pendingReview = isPending(item),
                                onPreview = { preview(item) },
                                onTune = {
                                    if (TtsPluginManager.dynamicToneStatus(engine.engineCode, item.code)?.let {
                                            it != TtsPluginManager.DynamicVoiceStatus.VERIFIED
                                        } != true) { stopPreview(); tuningTarget = item.speaker }
                                },
                                onToggle = { mutate(item) },
                                onRemove = { removeTarget = item }
                            )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingReview?.let { review ->
        val clearExactReview: () -> Unit = {
            if (pendingReview === review) {
                TtsPluginManager.cancelLegacyReview(reviewOwner, review)
                pendingReview = null
                reviewSelected = emptySet()
                reviewAccountConfirmed = false
            }
        }
        val dismissReview: () -> Unit = {
            if (!operationBusy && reviewGate.consume(review)) clearExactReview()
        }
        var expired by remember(review) { mutableStateOf(android.os.SystemClock.elapsedRealtime() >= review.expiresAtElapsedMs) }
        LaunchedEffect(review) {
            delay((review.expiresAtElapsedMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            expired = true
            if (!operationBusy && reviewGate.isCurrent(review)) TtsPluginManager.cancelLegacyReview(reviewOwner, review)
        }
        fun editableReview() = !operationBusy && !expired &&
            android.os.SystemClock.elapsedRealtime() < review.expiresAtElapsedMs && reviewGate.isCurrent(review)
        AlertDialog(
            onDismissRequest = dismissReview,
            title = { Text("确认历史音色来源") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("本次核对的当前音源（引擎实例、插件包及版本）：\n${review.currentSource}")
                    Text("所列历史音色的编号与已核对资料相符，但无法证明旧账户与当前账户相同。确认后仅所选历史音色恢复来源资格，原有绑定可能恢复播放；不会修改配音方案、调音或停用状态。跳过 ${review.skipped} 个无法核对的历史音色。")
                    if (expired) Text("本次核对已过期，请取消后重新核对。", color = colors.danger)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(reviewAccountConfirmed, onCheckedChange = { if (editableReview()) reviewAccountConfirmed = it },
                            enabled = !operationBusy && !expired)
                        Text("我同意所选历史绑定使用当前音源账户返回的对应音色")
                    }
                    TextButton(enabled = !operationBusy && !expired, onClick = {
                        if (!editableReview()) return@TextButton
                        reviewSelected = if (reviewSelected.size == review.candidates.size) emptySet()
                            else review.candidates.mapTo(hashSetOf()) { it.rowId }
                    }) { Text(if (reviewSelected.size == review.candidates.size) "取消全选" else "全选可核对音色") }
                    LazyColumn(Modifier.heightIn(max = 232.dp)) {
                        itemsIndexed(review.candidates, key = { _, item -> item.rowId }) { _, item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(item.rowId in reviewSelected, enabled = !operationBusy && !expired, onCheckedChange = {
                                    if (editableReview()) reviewSelected = if (it) reviewSelected + item.rowId else reviewSelected - item.rowId
                                })
                                Text("${item.name} · ${item.code}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !operationBusy && !expired && reviewAccountConfirmed && reviewSelected.isNotEmpty(), onClick = {
                    if (!editableReview() || !reviewAccountConfirmed || reviewSelected.isEmpty() || !reviewGate.consume(review)) return@TextButton
                    val selected = reviewSelected.toSet()
                    val acknowledged = reviewAccountConfirmed
                    operationBusy = true
                    scope.launch {
                        try {
                            val verified = withContext(Dispatchers.IO) {
                                TtsPluginManager.confirmLegacyVoiceReview(reviewOwner, review, selected, acknowledged)
                            }
                            message = "已核对 $verified 个音色；原有配音与停用状态已保留"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "核对已失效或来源有变更，请重新核对" }
                        finally { clearExactReview(); operationBusy = false }
                    }
                }) { Text("确认所选 (${reviewSelected.size})") }
            },
            dismissButton = { TextButton(enabled = !operationBusy, onClick = dismissReview) { Text("取消") } }
        )
    }

    removeTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!operationBusy) removeTarget = null },
            title = { Text("从本地目录移除发言人？") },
            text = {
                Text("「${item.name}」将不再出现在可用音色中。此操作不会删除服务端音色，仍有引用的发言人无法移除。可在「已移除」中恢复。")
            },
            confirmButton = { TextButton(enabled = !operationBusy, onClick = { mutate(item, remove = true) }) { Text("移除", color = colors.danger) } },
            dismissButton = { TextButton(enabled = !operationBusy, onClick = { removeTarget = null }) { Text("取消") } }
        )
    }

    tuningTarget?.let { sp ->
        TtsSpeakerTuningDialog(
            engineCode = sp.engineCode, speakerCode = sp.code, speakerName = sp.name.ifBlank { sp.code },
            sampleRate = sp.sampleRate, description = sp.desc,
            initialSpeed = sp.speed, initialPitch = sp.pitch, initialVolume = sp.volume,
            onDismiss = { tuningTarget = null }, onSaved = { tuningTarget = null },
            fullPage = fullPage, pageMotion = tuningMotion
        )
    }
}

internal fun pluginSpeakerPreviewUnavailable(engineCode: String): String? = when {
    TtsPluginManager.findProvider(engineCode, includeDisabled = true) == null -> "对应插件未加载，无法试听"
    TtsPluginManager.isEngineManuallyDisabled(engineCode) -> "引擎已停用，启用后可试听"
    else -> null
}

/** The actual target remains 48dp; its visible icon/low-emphasis shell is only 32dp.
 * A narrow row wraps once only when keeping the targets would starve the speaker name.
 */
internal fun pluginSpeakerUsesStackedActions(
    availableWidthDp: Float,
    fontScale: Float,
    actionCount: Int,
    hasAvatar: Boolean
): Boolean {
    val minTextWidth = 96f * fontScale.coerceAtLeast(1f) + if (hasAvatar) 34f else 0f
    return availableWidthDp < actionCount * 48f + minTextWidth + 4f
}

@Composable
private fun CompactSpeakerAction(
    label: String,
    enabled: Boolean,
    foreground: Color,
    backing: Color = Color.Transparent,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    // Explicit 48dp layout prevents adjacent hit slop from intersecting; the
    // 32dp inner shell defines the visible control, not its touch geometry.
    val target = Modifier.size(48.dp).semantics { contentDescription = label }
    val visual: @Composable () -> Unit = {
        Box(Modifier.size(32.dp).background(backing, CircleShape), contentAlignment = Alignment.Center) {
            icon(foreground)
        }
    }
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        NativeMiuixIconButton(onClick = onClick, enabled = enabled, modifier = target,
            minWidth = 48.dp, minHeight = 48.dp, backgroundColor = Color.Transparent,
            content = visual)
    } else {
        IconButton(onClick = onClick, enabled = enabled, modifier = target, content = visual)
    }
}

@Composable
private fun SpeakerTuningIcon(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.65.dp.toPx()
        val start = size.width * 0.10f
        val end = size.width * 0.90f
        listOf(0.20f to 0.36f, 0.50f to 0.70f, 0.80f to 0.46f).forEach { (y, knob) ->
            val cy = size.height * y
            val center = size.width * knob
            val gap = 3.dp.toPx()
            drawLine(color, Offset(start, cy), Offset(center - gap, cy), stroke, cap = StrokeCap.Round)
            drawLine(color, Offset(center + gap, cy), Offset(end, cy), stroke, cap = StrokeCap.Round)
            drawCircle(color, radius = 2.15.dp.toPx(), center = Offset(center, cy))
        }
    }
}

@Composable
internal fun PluginSpeakerManagementRow(
    item: PluginSpeakerManagementItem,
    tags: List<String>,
    colors: TtsPluginColors,
    busy: Boolean,
    previewing: Boolean,
    previewUnavailable: String? = null,
    pendingReview: Boolean = false,
    onPreview: () -> Unit,
    onTune: () -> Unit,
    onToggle: () -> Unit,
    onRemove: () -> Unit
) {
    val sp = item.speaker
    var menuOpen by remember(item.code, item.status) { mutableStateOf(false) }
    val hasPreview = sp != null && item.status != PluginSpeakerStatus.REMOVED
    val canPreview = hasPreview && previewUnavailable == null && !pendingReview
    val canTune = sp != null && item.status == PluginSpeakerStatus.ENABLED && !pendingReview
    val canRestore = item.status != PluginSpeakerStatus.ENABLED
    val hasMenu = sp != null && item.status != PluginSpeakerStatus.REMOVED
    val hasAvatar = !sp?.avatarPath.isNullOrBlank()
    val actionCount = listOf(hasPreview, canTune, canRestore, hasMenu).count { it }
    // List rows share the page surface instead of each drawing a large, filled
    // accent card. Recheck contrast against that actual background.
    val rowColors = remember(colors) {
        colors.copy(
            text = readableSettingColor(colors.text, colors.page),
            subText = readableSettingColor(colors.subText, colors.page),
            accent = readableSettingColor(colors.accent, colors.page)
        )
    }
    val meta = remember(sp, item.name, item.code, tags, item.status, pendingReview, previewUnavailable) {
        buildList {
            if (sp == null) add("不在当前音色目录中")
            if (pendingReview) add(previewUnavailable ?: "来源未核对")
            if (item.status == PluginSpeakerStatus.DISABLED) add("已停用")
            if (item.status == PluginSpeakerStatus.REMOVED) add("已移除")
            sp?.groupName?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (item.code.isNotBlank() && item.code != item.name.substringBefore(" · ").trim()) add(item.code)
            tags.asSequence().filter { it.isNotBlank() && !item.name.contains(it) }.take(3).forEach { add(it) }
        }.distinct().joinToString(" · ")
    }
    val tuned = sp != null && (!sp.speed.isDefaultTuning() || !sp.pitch.isDefaultTuning() || !sp.volume.isDefaultTuning())
    val info: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sp != null && hasAvatar) PluginAvatarThumbnail(avatarPath = sp.avatarPath, size = 28.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.name, color = rowColors.text, fontSize = 15.sp, lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (meta.isNotEmpty()) Text(meta, color = rowColors.subText, fontSize = 12.sp,
                    lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (tuned && sp != null) Text(
                    "语速 ${formatFactor(sp.speed)} · 音高 ${formatFactor(sp.pitch)} · 音量 ${formatFactor(sp.volume)}",
                    color = rowColors.subText, fontSize = 11.sp, lineHeight = 15.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val disabledTint = rowColors.subText.copy(alpha = 0.55f)
            if (hasPreview) {
                val backing = rowColors.accent.copy(alpha = if (canPreview && !busy) 0.10f else 0.025f)
                val tint = if (canPreview && !busy)
                    readableSettingColor(rowColors.accent, backing.compositeOver(colors.page)) else disabledTint
                CompactSpeakerAction(
                    label = (if (previewing) "停止试听 " else "试听 ") + item.name +
                        ((previewUnavailable ?: "来源未核对".takeIf { pendingReview })?.let { " · $it" } ?: ""),
                    enabled = !busy && canPreview, foreground = tint, backing = backing, onClick = onPreview
                ) { color ->
                    Icon(
                        painterResource(if (previewing) R.drawable.ic_stop_black_24dp else R.drawable.ic_play_24dp),
                        contentDescription = null, tint = color, modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (canTune) CompactSpeakerAction(
                label = "调音 ${item.name}", enabled = !busy,
                foreground = if (busy) disabledTint else rowColors.text, onClick = onTune
            ) { color -> SpeakerTuningIcon(color) }
            if (canRestore) CompactSpeakerAction(
                label = "恢复 ${item.name}", enabled = !busy,
                foreground = if (busy) disabledTint else rowColors.accent, onClick = onToggle
            ) { color ->
                Icon(painterResource(R.drawable.ic_restore), contentDescription = null,
                    tint = color, modifier = Modifier.size(20.dp))
            }
            if (hasMenu) Box {
                CompactSpeakerAction(
                    label = "管理 ${item.name}", enabled = !busy,
                    foreground = if (busy) disabledTint else rowColors.subText, onClick = { menuOpen = true }
                ) { color ->
                    Icon(painterResource(R.drawable.ic_more_vert), contentDescription = null,
                        tint = color, modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (item.status == PluginSpeakerStatus.ENABLED) DropdownMenuItem(
                        text = { Text("停用") }, enabled = !busy,
                        onClick = { menuOpen = false; onToggle() }
                    )
                    DropdownMenuItem(
                        text = { Text("从本地目录移除", color = colors.danger) },
                        enabled = !busy, onClick = { menuOpen = false; onRemove() }
                    )
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)) {
            if (pluginSpeakerUsesStackedActions(maxWidth.value, LocalDensity.current.fontScale, actionCount, hasAvatar)) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    info()
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { actions() }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { info() }
                    actions()
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 8.dp), thickness = 0.5.dp, color = rowColors.stroke.copy(alpha = 0.55f))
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
    onSaved: () -> Unit,
    fullPage: Boolean = false,
    pageMotion: Modifier = Modifier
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

    var confirmDiscard by remember(engineCode, speakerCode) { mutableStateOf(false) }
    val baseline = remember(engineCode, speakerCode) { Triple(speed, pitch, volume) }
    val requestBack: () -> Unit = {
        when (pluginEditBackAction(saving, fullPage && Triple(speed, pitch, volume) != baseline)) {
            PluginEditBackAction.STAY -> Unit
            PluginEditBackAction.CONFIRM_DISCARD -> confirmDiscard = true
            PluginEditBackAction.CLOSE -> { previewJob?.cancel(); onDismiss() }
        }
    }
    PluginBackHandler(enabled = fullPage) { if (!confirmDiscard) requestBack() }
    PluginPageHost(fullPage, requestBack, colors, 460) {
                Column(modifier = (if (fullPage) Modifier.fillMaxSize().then(pageMotion)
                    else Modifier.fillMaxWidth().heightIn(max = 560.dp)).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "调音 · $speakerName",
                                color = colors.text,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$speakerCode · ${sampleRate}Hz",
                                color = colors.subText,
                                fontSize = 11.sp
                            )
                        }
                        if (!saving) LegadoMiuixActionButton(
                            text = if (fullPage) "返回" else "关闭", palette = colors.toAudioPalette(),
                            onClick = requestBack, minWidth = 0.dp, minHeight = 48.dp
                        )
                    }
                    if (description.isNotBlank()) {
                        Text(description, color = colors.subText, fontSize = 12.sp)
                    }
                    TuningSliderRow("基准语速", speed, 0.5f..2.0f, colors, enabled = !saving) { speed = it }
                    TuningSliderRow("音高", pitch, 0.5f..2.0f, colors, enabled = !saving) { pitch = it }
                    TuningSliderRow("音量", volume, 0.2f..2.0f, colors, enabled = !saving) { volume = it }
                    if (message.isNotBlank()) {
                        Text(message, color = colors.subText, fontSize = 11.sp)
                    }
                    if (saving) {
                        Text("正在保存…", color = colors.subText, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    } else Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LegadoMiuixActionButton(
                            text = if (previewing) "停止试听" else "试听", palette = colors.toAudioPalette(),
                            modifier = Modifier.fillMaxWidth(), minHeight = 48.dp,
                            onClick = {
                                previewJob?.cancel()
                                if (previewing) {
                                    previewing = false
                                    return@LegadoMiuixActionButton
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
                        )
                        LegadoMiuixActionButton(
                            text = "恢复默认", palette = colors.toAudioPalette(), modifier = Modifier.fillMaxWidth(), minHeight = 48.dp,
                            onClick = {
                                speed = 1.0f
                                pitch = 1.0f
                                volume = 1.0f
                                message = "已重置为 1.00x（点击保存生效）"
                            }
                        )
                        LegadoMiuixActionButton(
                            text = "保存", palette = colors.toAudioPalette(), modifier = Modifier.fillMaxWidth(),
                            minHeight = 48.dp, primary = true,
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
                        )
                    }
                }
    }
    if (confirmDiscard) DiscardPluginEditsDialog(
        onKeep = { confirmDiscard = false },
        onDiscard = { confirmDiscard = false; previewJob?.cancel(); onDismiss() }
    )
}

@Composable
private fun TuningSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    colors: TtsPluginColors,
    enabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = colors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(formatFactor(value), color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        LegadoMiuixSlider(
            value = value,
            onValueChange = onValueChange,
            palette = colors.toAudioPalette(),
            valueRange = range,
            enabled = enabled,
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
internal fun PluginCard(
    plugin: InstalledTtsPluginInfo,
    showDetails: Boolean,
    onOpenDetails: () -> Unit,
    catalogVersion: Long,
    metadataVersion: Long,
    colors: TtsPluginColors,
    busy: Boolean,
    diagResults: Map<String, TtsEngineHealth>,
    diagBusy: Map<String, Boolean>,
    onToggle: (Boolean) -> Unit,
    onToggleSubEngine: (String, String, Boolean) -> Unit,
    onRetrust: () -> Unit,
    onRetryLoad: () -> Unit,
    onOpenConfig: (String, String, List<TtsRichConfigField>) -> Unit,
    onLaunchCustomConfig: (String, String) -> Unit,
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
    var showMetadata by rememberSaveable(plugin.packageName) { mutableStateOf(false) }
    AppManagementCard(
        palette = rememberAppManagementPalette(), drawPanelImage = false,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                    .background(colors.stroke.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_code), null, tint = colors.subText, modifier = Modifier.size(24.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plugin.displayName,
                        color = colors.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (showDetails) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "v${plugin.versionName} · API v${plugin.apiVersion} · $statusText",
                        color = colors.subText,
                        fontSize = 12.sp,
                        maxLines = if (showDetails) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                LegadoMiuixSwitch(
                    checked = plugin.enabled && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    enabled = !busy && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    onCheckedChange = onToggle,
                    palette = colors.toAudioPalette()
                )
            }
            if (plugin.status != TtsPluginStatus.LOADED && plugin.status != TtsPluginStatus.DISABLED)
                Text(statusText, color = statusColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (!showDetails) {
                HorizontalDivider(color = colors.stroke)
                PluginSettingsEntry(colors, enabled = !busy, icon = R.drawable.ic_settings, onClick = onOpenDetails)
                HorizontalDivider(color = colors.stroke)
                PluginSettingsEntry(colors, enabled = !busy, label = "基础信息", icon = R.drawable.ic_help,
                    emphasize = false, onClick = { showMetadata = !showMetadata })
                if (showMetadata) PluginBasicInformation(plugin, colors)
            } else {
            if (plugin.errorMessage.isNotBlank()) {
                Text(plugin.errorMessage, color = colors.danger, fontSize = 13.sp)
            }
            if (plugin.status == TtsPluginStatus.CERT_MISMATCH) {
                TextButton(enabled = !busy, onClick = onRetrust) {
                    Text("重新确认并信任", color = colors.accent, fontSize = 13.sp)
                }
            }
            if (plugin.status == TtsPluginStatus.LOAD_ERROR) {
                TextButton(enabled = !busy, onClick = onRetryLoad) {
                    Text("重试加载", color = colors.accent, fontSize = 13.sp)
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
            HorizontalDivider(Modifier.padding(top = 8.dp), color = colors.stroke)
            Text(
                text = "引擎设置 (${displayedEngines.size})",
                color = colors.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (displayedEngines.isEmpty()) {
                Text(
                    if (masterLoaded) "暂无可配置引擎" else "启用插件后可管理引擎",
                    color = colors.subText,
                    fontSize = 13.sp
                )
            } else {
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

                    HorizontalDivider(color = colors.stroke)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        engineTitle,
                                        color = if (masterLoaded && subEnabled) colors.text else colors.subText,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "$code · $modeText · 并发 x$concurrency",
                                        color = colors.subText,
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                LegadoMiuixSwitch(
                                    checked = subEnabled,
                                    enabled = !busy && masterLoaded,
                                    onCheckedChange = { checked ->
                                        onToggleSubEngine(plugin.packageName, code, checked)
                                    },
                                    palette = colors.toAudioPalette()
                                )
                            }
                            Text(
                                text = stateLabel,
                                color = when {
                                    !masterLoaded -> colors.subText
                                    subEnabled -> colors.accent
                                    else -> colors.danger
                                },
                                fontSize = 13.sp
                            )
                            if (missing.isNotEmpty()) {
                                Text(
                                    "缺少必填配置：${missing.joinToString("、") { it.label }}",
                                    color = colors.danger,
                                    fontSize = 13.sp
                                )
                            }
                            diag?.let { h ->
                                val msg = buildString {
                                    append(if (h.ok) "✓ " else "✗ ")
                                    append(h.message)
                                    if (h.latencyMs >= 0L) append(" (${h.latencyMs}ms)")
                                }
                                Text(msg, color = if (h.ok) colors.accent else colors.danger, fontSize = 13.sp)
                            }
                            if (masterLoaded) {
                                val supportsInstances = remember(code, catalogVersion) {
                                    TtsPluginManager.supportsCustomInstances(code)
                                }
                                AudioCompactActions {
                                if (fields.isNotEmpty()) {
                                    PluginActionPill("配置", colors, enabled = !busy, primary = true) {
                                        onOpenConfig(code, engineTitle, fields)
                                    }
                                }
                                if (supportsInstances) {
                                    PluginActionPill("+ 新建实例", colors, enabled = !busy, primary = true) { onCreateInstance(code, engineTitle, fields) }
                                }
                                val customConfig = remember(code, catalogVersion) {
                                    TtsPluginManager.resolveCustomConfigActivity(code)
                                }
                                if (customConfig != null) {
                                    PluginActionPill(customConfig.actionLabel, colors, enabled = !busy) {
                                        onLaunchCustomConfig(code, engineTitle)
                                    }
                                }
                                    PluginActionPill(if (checking) "诊断中…" else "诊断", colors, enabled = !busy && !checking) {
                                        onDiagnose(code)
                                    }
                                    if (provider is TtsDynamicSpeakerProvider) {
                                        PluginActionPill("刷新音色", colors, enabled = !busy && !checking) {
                                            onRefreshSpeakers(code, engineTitle)
                                        }
                                    }
                                }
                            }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp), color = colors.stroke)
            Text(
                "插件信息",
                color = colors.subText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp)
            )
            PluginBasicInformation(plugin, colors)
            }
        }
    }
}

@Composable
private fun PluginBasicInformation(plugin: InstalledTtsPluginInfo, colors: TtsPluginColors) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (plugin.description.isNotBlank()) Text(plugin.description, color = colors.subText, fontSize = 13.sp)
        Text("包名：${plugin.packageName}", color = colors.subText, fontSize = 12.sp)
        Text("版本：${plugin.versionName} (${plugin.versionCode}) · API v${plugin.apiVersion}", color = colors.subText, fontSize = 12.sp)
        Text("签名 SHA-256", color = colors.subText, fontSize = 12.sp)
        PluginSignatureInfo(plugin.certSha256, colors)
    }
}

/** Passive metadata: only a long press reveals the contextual full-signature copy action. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PluginSignatureInfo(signature: String, colors: TtsPluginColors) {
    if (signature.isBlank()) {
        Text("无法读取签名", color = colors.subText, fontSize = 12.sp)
        return
    }
    val context = LocalContext.current
    var copyMenu by remember(signature) { mutableStateOf(false) }
    Box {
        Text(
            signature, color = colors.subText, fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().combinedClickable(
                onClick = {},
                onLongClickLabel = "复制签名 SHA-256",
                onLongClick = { copyMenu = true }
            )
        )
        DropdownMenu(expanded = copyMenu, onDismissRequest = { copyMenu = false }) {
            DropdownMenuItem(text = { Text("复制") }, onClick = {
                copyMenu = false
                context.sendToClip(signature)
                context.toastOnUi("已复制签名 SHA-256")
            })
        }
    }
}

/** One prominent navigation target, distinct from the master enable switch. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PluginSettingsEntry(colors: TtsPluginColors, enabled: Boolean, label: String = "插件与引擎设置",
    @androidx.annotation.DrawableRes icon: Int = R.drawable.ic_settings, emphasize: Boolean = true, onClick: () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tint = if (enabled) readableSettingColor(if (emphasize) colors.text else colors.subText, colors.card) else colors.subText.copy(alpha = 0.65f)
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        SuperArrow(title = label, modifier = modifier, enabled = enabled,
            startAction = { Icon(painterResource(icon), null, tint = tint, modifier = Modifier.size(22.dp)) },
            titleColor = BasicComponentDefaults.titleColor(color = tint, disabledColor = colors.subText),
            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            onClick = onClick)
    } else {
        ListItem(onClick = onClick, enabled = enabled, modifier = modifier,
            leadingContent = { Icon(painterResource(icon), null, tint = tint, modifier = Modifier.size(22.dp)) },
            trailingContent = {
                Icon(painterResource(R.drawable.ic_arrow_right), contentDescription = null, tint = tint,
                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f })
            },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)) {
            Text(label, color = tint, fontSize = 14.sp, fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal)
        }
    }
}

/** Visibly interactive compact controls shared by engine and speaker management. */
@Composable
internal fun PluginControlButton(
    label: String,
    colors: TtsPluginColors,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    selectedState: Boolean? = null,
    onClick: () -> Unit
) {
    AudioCompactAction(label = label, palette = colors.toAudioPalette(), enabled = enabled,
        emphasized = primary, danger = danger,
        modifier = if (selectedState != null) Modifier.semantics { selected = selectedState } else Modifier,
        onClick = onClick)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicePackCard(
    engine: TtsVoicePackEngine,
    showDetails: Boolean,
    onOpenDetails: () -> Unit,
    speakerCount: Int,
    catalogVersion: Long,
    metadataVersion: Long,
    colors: TtsPluginColors,
    busy: Boolean,
    diagResult: TtsEngineHealth?,
    isDiagnosing: Boolean,
    onOpenSpeakers: () -> Unit,
    onOpenConfig: (String, String, List<TtsRichConfigField>) -> Unit,
    onLaunchCustomConfig: (String, String) -> Unit,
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
    val importIds = remember(catalogVersion) { TtsPluginManager.allImporters().map { it.importerId }.toSet() }
    val resourceKind = audioExtensionKind(engine, importIds)
    val bindingLabel = when {
        provider == null -> "未安装/未启用对应插件" to colors.danger
        manuallyDisabled -> "已在插件管理中停用" to colors.danger
        resourceKind == AudioExtensionKind.IMPORTED_PACK && !packValid -> "语音包校验未通过" to colors.danger
        else -> "已绑定 · ${provider.descriptor.displayName}" to colors.accent
    }
    AppManagementCard(
        palette = rememberAppManagementPalette(), drawPanelImage = false,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!showDetails) Text(
                title, color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${resourceKind.label} · ${if (engine.isOffline) "离线" else "在线"} · $speakerCount 个发言人 · ${formatBytes(sizeBytes)}",
                color = colors.subText, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
            Text(bindingLabel.first, color = bindingLabel.second, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            diagResult?.let { h ->
                val msg = buildString {
                    append(if (h.ok) "✓ " else "✗ ")
                    append(h.message)
                    if (h.latencyMs >= 0L) append(" (${h.latencyMs}ms)")
                }
                Text(msg, color = if (h.ok) colors.accent else colors.danger, fontSize = 13.sp)
            }
            if (!showDetails) {
                PluginSettingsEntry(colors, enabled = !busy, label = "引擎设置", onClick = onOpenDetails)
            } else {
                val suppressed = remember(engine.engineCode, metadataVersion) {
                    TtsEngineMetadataStore.pluginSpeakerStatuses(engine.engineCode).isNotEmpty()
                }
                PluginSettingsEntry(colors, enabled = !busy && (speakerCount > 0 || suppressed), label = "调音 / 发言人", onClick = onOpenSpeakers)
                val customConfig = remember(engine.engineCode, catalogVersion) {
                    if (provider != null) TtsPluginManager.resolveCustomConfigActivity(engine.engineCode) else null
                }
                if ((provider != null && fields.isNotEmpty()) || customConfig != null) {
                    Text("配置", color = colors.subText, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
                    AudioCompactActions {
                        if (provider != null && fields.isNotEmpty()) {
                            PluginControlButton("引擎配置", colors, enabled = !busy, primary = true) { onOpenConfig(engine.engineCode, title, fields) }
                        }
                        if (customConfig != null) {
                            PluginControlButton(customConfig.actionLabel, colors, enabled = !busy, primary = true) {
                                onLaunchCustomConfig(engine.engineCode, title)
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.stroke)
                Text("维护", color = colors.subText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                AudioCompactActions {
                    PluginControlButton("重命名", colors, enabled = !busy, onClick = onRename)
                    if (provider is TtsDynamicSpeakerProvider) {
                        PluginControlButton("刷新音色", colors, enabled = !busy && !isDiagnosing) { onRefreshSpeakers(engine.engineCode, title) }
                    }
                    if (provider != null) {
                        PluginControlButton(if (isDiagnosing) "诊断中…" else "诊断", colors, enabled = !busy && !isDiagnosing) { onDiagnose(engine.engineCode) }
                    }
                    PluginControlButton("清缓存", colors, enabled = !busy) { onClearCache(engine.engineCode, title) }
                }
                Text("引擎 ID：${engine.engineCode}", color = colors.subText, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.stroke)
                PluginControlButton("删除${resourceKind.label}", colors, enabled = !busy, danger = true, onClick = onDelete)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioManagementTabs(
    labels: List<String>,
    selected: Int,
    palette: LegadoMiuixPalette,
    onSelect: (Int) -> Unit
) {
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    if (useMiuix) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale
            val tabWidth = ((maxWidth - 12.dp) / labels.size).coerceAtLeast((64f * fontScale.coerceAtLeast(1f)).dp)
            val selectedBackground = MaterialTheme.colorScheme.surfaceContainerLowest
            MiuixTabRowWithContour(
                tabs = labels, selectedTabIndex = selected, onTabSelected = onSelect,
                modifier = Modifier.fillMaxWidth(), height = maxOf(48f, 46f * fontScale).dp,
                minWidth = tabWidth, maxWidth = tabWidth, itemSpacing = 4.dp,
                colors = MiuixTabRowDefaults.tabRowColors(
                    backgroundColor = palette.surfaceVariant,
                    contentColor = readableSettingColor(palette.secondaryText, palette.surfaceVariant),
                    selectedBackgroundColor = selectedBackground,
                    selectedContentColor = readableSettingColor(palette.primaryText, selectedBackground)
                )
            )
        }
    } else {
        val scheme = MaterialTheme.colorScheme
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
            labels.forEachIndexed { index, label ->
                SegmentedButton(
                    selected = selected == index, onClick = { onSelect(index) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp), icon = {},
                    border = BorderStroke(0.dp, Color.Transparent),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = scheme.secondaryContainer,
                        activeContentColor = scheme.onSecondaryContainer,
                        inactiveContainerColor = Color.Transparent,
                        inactiveContentColor = scheme.onSurfaceVariant
                    )
                ) { Text(label, maxLines = 2, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
    }
}

/** Compose native route animation, without composing duplicate outgoing forms / jobs. */
@Composable
private fun rememberAudioManagementMotion(depth: Int): Modifier {
    var previousDepth by remember { mutableIntStateOf(depth) }
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    val motionEnabled = readerMotionEnabled(LocalContext.current, true)
    val slide = remember(depth, motionEnabled) {
        Animatable(AudioManagementPresentationPolicy.entryDirection(previousDepth, depth, !motionEnabled))
    }
    LaunchedEffect(depth, motionEnabled) {
        previousDepth = depth
        if (motionEnabled) slide.animateTo(0f, tween(if (useMiuix) 240 else 320))
        else slide.snapTo(0f)
    }
    return Modifier.graphicsLayer {
        translationX = size.width * (if (useMiuix) 0.11f else 0.18f) * slide.value
        alpha = 1f - kotlin.math.abs(slide.value) * 0.24f
    }
}

@Composable
private fun PluginActionPill(
    text: String,
    colors: TtsPluginColors,
    enabled: Boolean,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    AudioCompactAction(text, colors.toAudioPalette(), enabled = enabled, emphasized = primary, onClick = onClick)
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

private fun TtsPluginColors.toAudioPalette() = LegadoMiuixPalette(
    accent = accent, surface = page, surfaceVariant = card,
    primaryText = text, secondaryText = subText, danger = danger,
    onAccent = if (ColorUtils.prefersDarkForeground(accent.toArgb())) Color.Black else Color.White
)

internal data class TtsPluginColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
internal fun rememberTtsPluginColors(): TtsPluginColors {
    val colors = rememberReadableFullPageSettingPalette()
    return TtsPluginColors(
        page = colors.page, card = Color(colors.row),
        text = colors.primaryText, subText = colors.secondaryText,
        stroke = colors.divider, accent = colors.accent, danger = colors.danger
    )
}
