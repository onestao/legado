package io.legado.app.ui.book.read.config

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import io.legado.app.ui.widget.compose.AppChromeBackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.speech.HttpTtsArchiveRecord
import io.legado.app.help.readaloud.speech.HttpTtsCustomGroup
import io.legado.app.help.readaloud.speech.HttpTtsProbeRecord
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.HttpTtsServiceSuggestion
import io.legado.app.help.readaloud.speech.HttpTtsServiceSuggestions
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSelection
import io.legado.app.help.readaloud.speech.SpeechSelectionScope
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.association.ImportHttpTtsDialog
import io.legado.app.ui.association.showShibbolethDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.LegadoBackdropRegion
import io.legado.app.ui.widget.compose.rememberLegadoBackdrop
import io.legado.app.ui.widget.compose.legadoBackdropSource
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeOverflow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.config.compose.rememberReadableFullPageSettingPalette
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeSuggestionTextInputDialog
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.utils.ACache
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.ShibbolethCodec
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.postEvent
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.splitNotBlank
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.tts.plugin.api.TtsDynamicSpeakerProvider
import io.legado.tts.plugin.api.TtsRichConfigField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import kotlin.math.abs

private const val HTTP_FILTER_ALL = "__ALL__"
private const val HTTP_FILTER_UNGROUPED = "__UNGROUPED__"

/**
 * TTS 引擎管理。
 */
internal class SpeakEngineDialog : BaseDialogFragment(0), SpeakEngineDialogActions {

    private val viewModel: SpeakEngineViewModel by viewModels()
    private val ttsUrlKey = "ttsUrlKey"
    private val callBack: CallBack? get() = parentFragment as? CallBack
    private val entryMode: String
        get() = arguments?.getString(ARG_ENTRY_MODE) ?: ENTRY_READER
    private val isGlobalEntry: Boolean
        get() = entryMode != ENTRY_READER
    private var expectedBookUrl: String? = null
    private var selectionScope by mutableStateOf(SpeechSelectionScope.CURRENT_BOOK)
    private var pickerAllowsSelection by mutableStateOf(false)
    private var selectingRoute by mutableStateOf(false)
    private var hasBookOverride by mutableStateOf(false)

    private var ttsEngine by mutableStateOf<String?>(null)
    private var httpTtsList by mutableStateOf<List<HttpTTS>>(emptyList())
    private var pluginEngines by mutableStateOf<List<TtsVoicePackEngine>>(emptyList())
    private var pluginSpeakers by mutableStateOf<List<TtsVoicePackSpeaker>>(emptyList())
    private var pickerGroupKey by mutableStateOf<String?>(null)
    private var pendingBatchExport: List<HttpTTS>? = null
    private var lastLoginHttpTtsId: Long? = null

    private val importDocResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri -> showDialogFragment(ImportHttpTtsDialog(uri.toString())) }
    }

    private val exportDirResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            val url = uri.toString()
            showComposeTextInputDialog(
                title = getString(R.string.export_success),
                hint = getString(R.string.path),
                initialValue = url,
                message = DirectLinkUpload.getSummary().takeIf { url.isAbsUrl() },
                readOnly = true,
                positiveText = getString(R.string.copy_text),
                neutralText = getString(R.string.shibboleth)
                    .takeIf { ShibbolethCodec.canEncodeUrl(url) },
                onPositive = { requireContext().sendToClip(url) },
                onNeutral = { showShibbolethDialog(url, ShibbolethCodec.TTS_RULE) }
            )
        }
    }

    private val batchExportResult = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val engines = pendingBatchExport
        pendingBatchExport = null
        if (uri != null && !engines.isNullOrEmpty()) {
            val context = requireContext().applicationContext
            lifecycleScope.launch {
                try {
                    withContext(IO) {
                        val json = GSON.toJson(engines)
                        val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "w"))
                        stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                    }
                    context.toastOnUi("已导出 ${engines.size} 个音源")
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    context.toastOnUi("未能保存音源文件")
                }
            }
        } else if (uri != null) {
            toastOnUi("导出选择已失效，请重新选择")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_Legado_FullPageManagement)
        expectedBookUrl = if (savedInstanceState != null) savedInstanceState.getString("audioBookUrl")
            else ReadBook.book?.bookUrl
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("audioBookUrl", expectedBookUrl)
        super.onSaveInstanceState(outState)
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

    override fun onResume() {
        super.onResume()
        val loginId = lastLoginHttpTtsId
        if (loginId != null) {
            lastLoginHttpTtsId = null
            TtsEngineMetadataStore.markHttpProbeStale(loginId)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        ttsEngine = if (isGlobalEntry) AppConfig.ttsEngine else ReadAloud.ttsEngine
        hasBookOverride = !ReadBook.book?.getTtsEngine().isNullOrBlank()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val pageColor = rememberSpeakEngineColors().page.toArgb()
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
                    SpeakEngineScreen(
                        isGlobalEntry = isGlobalEntry,
                        selectionScope = selectionScope,
                        pickerAllowsSelection = pickerAllowsSelection,
                        selectingRoute = selectingRoute,
                        hasBookOverride = hasBookOverride,
                        ttsEngine = ttsEngine,
                        httpTtsList = httpTtsList,
                        pluginEngines = pluginEngines,
                        pluginSpeakers = pluginSpeakers,
                        pickerGroupKey = pickerGroupKey,
                        actions = this@SpeakEngineDialog
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Full-page Surface, not the rounded legacy dialog drawable, owns the screen.
        view.clipToOutline = false
        view.background = null
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        lifecycleScope.launch {
            appDb.httpTTSDao.flowAll()
                .catch { AppLog.put("朗读引擎界面获取数据失败\n${it.localizedMessage}", it) }
                .flowOn(IO)
                .conflate()
                .collect {
                    httpTtsList = it
                }
        }
        lifecycleScope.launch {
            appDb.ttsPluginDao.flowAllEngines()
                .catch { AppLog.put("插件引擎列表获取失败\n${it.localizedMessage}", it) }
                .flowOn(IO)
                .conflate()
                .collect {
                    pluginEngines = it
                }
        }
        lifecycleScope.launch {
            appDb.ttsPluginDao.flowAllSpeakers()
                .catch { AppLog.put("插件发音人列表获取失败\n${it.localizedMessage}", it) }
                .flowOn(IO)
                .conflate()
                .collect {
                    pluginSpeakers = it
                }
        }
    }

    override fun openSpeakerPicker(group: SpeechVoiceEngineGroup) {
        pickerAllowsSelection = !isGlobalEntry
        pickerGroupKey = group.key
    }

    override fun chooseGlobalDefault() {
        if (selectingRoute) return
        selectionScope = SpeechSelectionScope.GLOBAL_DEFAULT
        pickerAllowsSelection = true
        pickerGroupKey = ALL_ENGINES_PICKER
    }

    override fun setReaderScope(scope: SpeechSelectionScope) {
        if (isGlobalEntry || selectingRoute) return
        if (scope == SpeechSelectionScope.FOLLOW_GLOBAL) {
            showComposeConfirmDialog(
                title = "恢复跟随全局默认",
                message = "清除本书独立音色，改为使用全局默认。其他书籍不受影响。",
                positiveText = "恢复跟随", negativeText = getString(R.string.cancel),
                onPositive = { applySelection(SpeechSelectionScope.FOLLOW_GLOBAL, null) }
            )
        } else selectionScope = scope
    }

    override fun closeSpeakerPicker() {
        pickerGroupKey = null
        pickerAllowsSelection = false
    }

    override fun selectRoute(route: SpeechRoute) {
        if (!pickerAllowsSelection) return
        applySelection(if (isGlobalEntry) SpeechSelectionScope.GLOBAL_DEFAULT else selectionScope, route)
    }

    private fun applySelection(scope: SpeechSelectionScope, route: SpeechRoute?) {
        if (selectingRoute || (isGlobalEntry && scope != SpeechSelectionScope.GLOBAL_DEFAULT)) return
        if (isGlobalEntry && !pickerAllowsSelection) return
        selectingRoute = true
        lifecycleScope.launch {
            try {
                val result = SpeechSelection.apply(scope, route, expectedBookUrl)
                if (!result.applied) {
                    toastOnUi(result.message)
                    result.loginSourceId?.let { id ->
                        lastLoginHttpTtsId = id
                        startActivity<SourceLoginActivity> {
                            putExtra("type", "httpTts")
                            putExtra("key", id.toString())
                        }
                    }
                    return@launch
                }
                ttsEngine = if (isGlobalEntry) AppConfig.ttsEngine else ReadAloud.ttsEngine
                hasBookOverride = !ReadBook.book?.getTtsEngine().isNullOrBlank()
                closeSpeakerPicker()
                if (!isGlobalEntry) {
                    callBack?.upSpeakEngineSummary()
                    // Service already owns restart/rebuild preserving pause and text position
                    // (BaseReadAloudService.restartOrRebuildReadAloud); no duplicate start logic.
                    if (result.effectiveChanged && result.bookUrl == expectedBookUrl &&
                        SpeechSelection.mayResync(result.bookUrl, ReadBook.book?.bookUrl,
                            BaseReadAloudService.isRun, BaseReadAloudService.activeBookUrl)) {
                        notifyReadAloudEngineChanged()
                    }
                }
                toastOnUi(result.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastOnUi(e.localizedMessage ?: "未能保存朗读音色")
            } finally {
                selectingRoute = false
                if (scope == SpeechSelectionScope.FOLLOW_GLOBAL) selectionScope = SpeechSelectionScope.CURRENT_BOOK
            }
        }
    }

    override fun addHttpTts() {
        showDialogFragment<HttpTtsGatewayDialog>()
    }

    override fun editHttpTts(id: Long) {
        if (TtsEngineMetadataStore.httpGatewayProfileJson(id) != null) {
            showDialogFragment(HttpTtsGatewayDialog(id))
        } else {
            showDialogFragment(HttpTtsEditDialog(id))
        }
    }

    override fun deleteHttpTts(httpTTS: HttpTTS) {
        deleteHttpTtsBatch(listOf(httpTTS))
    }

    override fun deleteHttpTtsBatch(engines: List<HttpTTS>) {
        if (engines.isEmpty()) return
        val summary = engines.take(6).joinToString("、") { it.name } +
            if (engines.size > 6) " 等" else ""
        showComposeConfirmDialog(
            title = "删除 ${engines.size} 个音源",
            message = "$summary\n已被书籍、角色、发言人分组或朗读设置引用的音源不会被删除；有冲突时整批保持不变。",
            positiveText = "确认删除",
            negativeText = getString(R.string.cancel),
            onPositive = {
                lifecycleScope.launch {
                    try {
                        withContext(IO) {
                            appDb.runInTransaction(Callable {
                                val dao = appDb.httpTTSDao
                                requireUnreferencedHttpTtsBatch(engines, protectedHttpTtsIds(), dao::get)
                                dao.delete(*engines.toTypedArray())
                            })
                            TtsEngineMetadataStore.onHttpTtsDeleted(engines.map { it.id })
                        }
                        ReadAloudConfigChangeNotifier.notifyAvailability()
                        toastOnUi("已删除 ${engines.size} 个未引用音源")
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (error: IllegalStateException) {
                        toastOnUi(error.message ?: "未能删除音源")
                    } catch (_: Exception) {
                        toastOnUi("未能删除音源")
                    }
                }
            }
        )
    }

    override fun moveHttpTtsToGroup(
        engines: List<HttpTTS>,
        targetGroupId: String?,
        targetGroupName: String,
        onDone: (Boolean) -> Unit
    ) {
        lifecycleScope.launch {
            val result = withContext(IO) {
                TtsEngineMetadataStore.moveHttpSourcesToGroup(
                    expectedSources = engines,
                    targetGroupId = targetGroupId,
                    lookup = appDb.httpTTSDao::get
                )
            }
            result.onSuccess { count ->
                toastOnUi("已将 $count 个音源移至「$targetGroupName」")
                onDone(true)
            }.onFailure { err ->
                toastOnUi(err.message ?: "移动分组失败，请刷新后重试")
                onDone(false)
            }
        }
    }

    override fun moveHttpTtsToNewGroup(
        engines: List<HttpTTS>,
        rawName: String,
        requireUngrouped: Boolean,
        onDone: (Boolean) -> Unit
    ) {
        lifecycleScope.launch {
            val result = withContext(IO) {
                TtsEngineMetadataStore.moveHttpSourcesToNewGroup(
                    expectedSources = engines,
                    rawName = rawName,
                    requireUngrouped = requireUngrouped,
                    lookup = appDb.httpTTSDao::get
                )
            }
            result.onSuccess { group ->
                toastOnUi("已新建「${group.name}」并移入 ${engines.size} 个音源")
                onDone(true)
            }.onFailure { err ->
                toastOnUi(if (requireUngrouped) "归组条件已变更，未修改任何音源，请重新审核"
                    else err.message ?: "新建分组失败")
                onDone(false)
            }
        }
    }

    override fun undoHttpGrouping(onDone: (Boolean) -> Unit) {
        lifecycleScope.launch {
            val result = withContext(IO) {
                TtsEngineMetadataStore.undoLastHttpGroupingChange(appDb.httpTTSDao::get)
            }
            result.onSuccess {
                toastOnUi("已撤销上次音源归组操作")
                onDone(true)
            }.onFailure {
                // Avoid surfacing source lookup details in service grouping UI.
                toastOnUi("归组已发生变化，无法安全撤销，请刷新后重试")
                onDone(false)
            }
        }
    }

    override fun archiveHttpTts(engines: List<HttpTTS>, onDone: (Boolean) -> Unit) {
        if (engines.isEmpty()) return
        val summary = engines.take(5).joinToString("、") { it.name } +
            if (engines.size > 5) " 等" else ""
        showComposeConfirmDialog(
            title = "移入失效归档（${engines.size}）",
            message = "$summary\n归档后不再参与普通选择与朗读，配置与历史绑定均保留，可在「失效归档」中复测或恢复。",
            positiveText = "移入归档",
            negativeText = getString(R.string.cancel),
            onPositive = {
                lifecycleScope.launch {
                    val result = withContext(IO) {
                        TtsEngineMetadataStore.archiveHttpSources(
                            expectedSources = engines,
                            lookup = appDb.httpTTSDao::get
                        )
                    }
                    result.onSuccess { count ->
                        TtsPluginManager.bumpCatalogVersion()
                        ReadAloud.refreshReadAloudClass()
                        ReadAloudConfigChangeNotifier.notifyAvailability()
                        toastOnUi("已将 $count 个音源移入失效归档")
                        onDone(true)
                    }.onFailure { err ->
                        toastOnUi(err.message ?: "归档失败，请刷新后重试")
                        onDone(false)
                    }
                }
            }
        )
    }

    override fun restoreArchivedHttpTts(httpTTS: HttpTTS) {
        lifecycleScope.launch {
            val result = withContext(IO) {
                TtsEngineMetadataStore.restoreArchivedHttpSource(httpTTS.id)
            }
            result.onSuccess { info ->
                TtsPluginManager.bumpCatalogVersion()
                ReadAloud.refreshReadAloudClass()
                ReadAloudConfigChangeNotifier.notifyAvailability()
                val dest = info.restoredGroupName?.let { "「$it」" } ?: "未分组"
                toastOnUi("已恢复「${httpTTS.name}」至$dest")
            }.onFailure { err ->
                toastOnUi(err.message ?: "恢复失败")
            }
        }
    }

    private fun protectedHttpTtsIds(): Set<Long> = buildSet {
        fun addRoute(route: SpeechRoute) {
            if (route.engineType == SpeechRoute.ENGINE_HTTP) {
                route.engineValue.toLongOrNull()?.let { add(it) }
            }
        }
        addRoute(SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine))
        addRoute(SpeechRoute.fromTtsEngineValue(ReadBook.book?.getTtsEngine()))
        if (BaseReadAloudService.isRun) ReadAloud.httpTTS?.id?.let { add(it) }
        if (AppConfig.aiReadAloudRoleEnabled) {
            appDb.httpTTSDao.all
                .firstOrNull { !TtsEngineMetadataStore.isHttpArchived(it.id) }
                ?.id?.let { add(it) }
        }
        appDb.bookDao.all.forEach { addRoute(SpeechRoute.fromTtsEngineValue(it.getTtsEngine())) }
        appDb.bookCharacterDao.allCharacters().forEach { addRoute(SpeechRoute.fromJson(it.speechRouteJson)) }
        appDb.readAloudSpeakerGroupDao.items().forEach {
            if (it.engineType == SpeechRoute.ENGINE_HTTP) it.engineValue.toLongOrNull()?.let { id -> add(id) }
        }
    }

    private fun notifyReadAloudEngineChanged() {
        ReadAloud.refreshReadAloudClass()
        postEvent(
            EventBus.READ_ALOUD_CONFIG_CHANGED,
            Bundle().apply {
                putString(
                    EventBus.READ_ALOUD_CONFIG_SCOPE,
                    EventBus.READ_ALOUD_CONFIG_SCOPE_ENGINE
                )
            }
        )
    }

    override fun login(group: SpeechVoiceEngineGroup) {
        group.loginKey.takeIf { it.isNotBlank() }?.let { key ->
            lastLoginHttpTtsId = key.toLongOrNull()
            startActivity<SourceLoginActivity> {
                putExtra("type", "httpTts")
                putExtra("key", key)
            }
        }
    }

    override fun importDefault() {
        viewModel.importDefault()
    }

    override fun importLocal() {
        importDocResult.launch {
            mode = HandleFileContract.FILE
            allowExtensions = arrayOf("txt", "json")
        }
    }

    override fun importOnline() {
        val aCache = ACache.get(cacheDir = false)
        val cacheUrls = aCache.getAsString(ttsUrlKey)
            ?.splitNotBlank(",")
            ?.toMutableList()
            ?: mutableListOf()
        showDialogFragment(ComposeSuggestionTextInputDialog.createFiltered(
            title = getString(R.string.import_on_line),
            hint = "url",
            suggestions = cacheUrls.toList(),
            positiveText = getString(android.R.string.ok),
            negativeText = getString(android.R.string.cancel),
            onSuggestionDeleted = { url ->
                cacheUrls.remove(url)
                aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
            },
            onPositive = { url ->
                if (url.isAbsUrl() && !cacheUrls.contains(url)) {
                    cacheUrls.add(0, url)
                    aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
                }
                showDialogFragment(ImportHttpTtsDialog(url))
            }
        ))
    }

    override fun exportAll() {
        exportDirResult.launch {
            mode = HandleFileContract.EXPORT
            fileData = HandleFileContract.FileData(
                "httpTts.json",
                GSON.toJson(httpTtsList).toByteArray(),
                "application/json"
            )
        }
    }

    override fun exportHttpTtsBatch(engines: List<HttpTTS>) {
        if (engines.isEmpty() || pendingBatchExport != null) return
        showComposeConfirmDialog(
            title = "导出 ${engines.size} 个音源",
            message = "导出的 JSON 可能包含接口地址、请求头或密钥。请保存到可信位置，不要公开分享。",
            positiveText = "选择保存位置",
            negativeText = getString(R.string.cancel),
            onPositive = {
                if (pendingBatchExport == null) {
                    pendingBatchExport = engines.toList()
                    batchExportResult.launch("httpTts-selected.json")
                }
            }
        )
    }

    override fun exportSelected() {
        val route = SpeechRoute.fromTtsEngineValue(ttsEngine)
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            toastOnUi("插件引擎无需导出 HTTP 规则")
            return
        }
        val id = route.engineValue.toLongOrNull()
        val tts = id?.let { appDb.httpTTSDao.get(it) }
        if (tts == null) {
            toastOnUi(R.string.is_system_tts_no_export)
            return
        }
        exportHttpTts(tts)
    }

    override fun exportHttpTts(httpTTS: HttpTTS) {
        exportDirResult.launch {
            mode = HandleFileContract.EXPORT
            fileData = HandleFileContract.FileData(
                "httpTts_${httpTTS.name}.json",
                GSON.toJson(httpTTS).toByteArray(),
                "application/json"
            )
        }
    }

    override fun clearCache() {
        execute {
            if (!isGlobalEntry) notifyReadAloudEngineChanged()
            val cacheRoot = requireContext().cacheDir
            val ttsFolderPath = "${cacheRoot.absolutePath}${File.separator}httpTTS${File.separator}"
            FileUtils.listDirsAndFiles(ttsFolderPath)?.forEach {
                runCatching { FileUtils.delete(it.absolutePath) }
            }
            if (!BaseReadAloudService.isRun) {
                runCatching { File(cacheRoot, "httpTTS_cache").deleteRecursively() }
            }
            TtsPluginManager.clearPluginCache(context = requireContext())
            toastOnUi(R.string.clear_cache_success)
        }
    }

    override fun close() {
        VoiceSamplePlayer.stopCurrent()
        (activity as? AudioResourceManagementActivity)?.returnFromSection(this) ?: dismissAllowingStateLoss()
    }

    interface CallBack {
        fun upSpeakEngineSummary()
    }

    companion object {
        const val ARG_ENTRY_MODE = "entryMode"
        const val ENTRY_READER = "reader"
        const val ENTRY_MY_GLOBAL = "my_global"
        private const val ALL_ENGINES_PICKER = "__audio_pick_all__"

        fun newInstance(entryMode: String = ENTRY_READER): SpeakEngineDialog {
            return SpeakEngineDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_ENTRY_MODE, entryMode)
                }
            }
        }
    }
}

private interface SpeakEngineDialogActions {
    fun openSpeakerPicker(group: SpeechVoiceEngineGroup)
    fun closeSpeakerPicker()
    fun selectRoute(route: SpeechRoute)
    fun chooseGlobalDefault()
    fun setReaderScope(scope: SpeechSelectionScope)
    fun addHttpTts()
    fun editHttpTts(id: Long)
    fun deleteHttpTts(httpTTS: HttpTTS)
    fun deleteHttpTtsBatch(engines: List<HttpTTS>)
    fun moveHttpTtsToGroup(
        engines: List<HttpTTS>,
        targetGroupId: String?,
        targetGroupName: String,
        onDone: (Boolean) -> Unit
    )
    fun moveHttpTtsToNewGroup(
        engines: List<HttpTTS>,
        rawName: String,
        requireUngrouped: Boolean = false,
        onDone: (Boolean) -> Unit
    )
    fun undoHttpGrouping(onDone: (Boolean) -> Unit)
    fun archiveHttpTts(engines: List<HttpTTS>, onDone: (Boolean) -> Unit)
    fun restoreArchivedHttpTts(httpTTS: HttpTTS)
    fun login(group: SpeechVoiceEngineGroup)
    fun importDefault()
    fun importLocal()
    fun importOnline()
    fun exportAll()
    fun exportSelected()
    fun exportHttpTts(httpTTS: HttpTTS)
    fun exportHttpTtsBatch(engines: List<HttpTTS>)
    fun clearCache()
    fun close()
}

internal fun selectPreviewRouteForHttpGroup(
    group: SpeechVoiceEngineGroup,
    currentRoute: SpeechRoute
): SpeechRoute {
    val explicit = group.options.filter { it.explicitSpeaker }
    if (explicit.isEmpty()) {
        return group.options.first().toRoute()
    }
    if (currentRoute.engineType == SpeechRoute.ENGINE_HTTP &&
        currentRoute.engineValue == group.engineValue &&
        currentRoute.toneID.isNotBlank()
    ) {
        val currentOption = explicit.firstOrNull { opt ->
            opt.toneID == currentRoute.toneID &&
                !runCatching { SpeechVoiceGroupRepository.isBlockedRoute(opt.toRoute()) }.getOrDefault(false)
        }
        if (currentOption != null) {
            val validEmotion = currentRoute.emotionTag
                .takeIf { tag -> tag.isNotBlank() }
                ?.let { tag -> group.emotions.firstOrNull { it.emotionTag == tag } }
            return currentOption.toRoute(validEmotion)
        }
    }
    val firstValid = explicit.firstOrNull { opt ->
        !runCatching { SpeechVoiceGroupRepository.isBlockedRoute(opt.toRoute()) }.getOrDefault(false)
    } ?: explicit.first()
    return firstValid.toRoute()
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SpeakEngineScreen(
    isGlobalEntry: Boolean,
    selectionScope: SpeechSelectionScope,
    pickerAllowsSelection: Boolean,
    selectingRoute: Boolean,
    hasBookOverride: Boolean,
    ttsEngine: String?,
    httpTtsList: List<HttpTTS>,
    pluginEngines: List<TtsVoicePackEngine>,
    pluginSpeakers: List<TtsVoicePackSpeaker>,
    pickerGroupKey: String?,
    actions: SpeakEngineDialogActions
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val colors = rememberSpeakEngineColors()
    val pluginCatalogVersion by TtsPluginManager.catalogVersion.collectAsState()
    val metadataVersion by TtsEngineMetadataStore.version.collectAsState()
    val activeGroups = rememberSpeechGroups(httpTtsList, pluginEngines, pluginSpeakers, pluginCatalogVersion, metadataVersion)
    val allCatalogGroups = rememberAllCatalogGroups(httpTtsList, pluginEngines, pluginSpeakers, pluginCatalogVersion, metadataVersion)
    val currentRoute = SpeechRoute.fromTtsEngineValue(ttsEngine)

    val customGroups = remember(metadataVersion) { TtsEngineMetadataStore.httpCustomGroups() }
    val groupMembership = remember(metadataVersion) { TtsEngineMetadataStore.httpGroupMembership() }
    val archivedRecords = remember(metadataVersion) { TtsEngineMetadataStore.archivedHttpRecords() }
    val validCustomGroupIds = remember(customGroups) { customGroups.map { it.id }.toSet() }
    val groupById = remember(customGroups) { customGroups.associateBy { it.id } }

    var importDialogVisible by remember { mutableStateOf(false) }
    var activeQuery by remember { mutableStateOf("") }
    var archiveQuery by remember { mutableStateOf("") }
    var batchMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    var viewTab by remember { mutableIntStateOf(0) } // 0 = available; 1 = archive management
    val query = if (viewTab == 0) activeQuery else archiveQuery
    val activeListState = rememberLazyListState()
    val archivedListState = rememberLazyListState()
    var httpGroupFilter by remember { mutableStateOf(HTTP_FILTER_ALL) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var showMoveGroupDialog by remember { mutableStateOf(false) }
    var showManageGroupsDialog by remember { mutableStateOf(false) }
    var expandedServices by remember { mutableStateOf(emptySet<String>()) }
    var showServiceSuggestions by remember { mutableStateOf(false) }
    var suggestionReviews by remember { mutableStateOf<List<HttpServiceSuggestionReview>?>(null) }
    var serviceSuggestionError by remember { mutableStateOf(false) }
    var groupingBusy by remember { mutableStateOf(false) }
    val canUndoGrouping = remember(metadataVersion) { TtsEngineMetadataStore.canUndoHttpGroupingChange() }
    var speedTarget by remember { mutableStateOf<VoiceSpeedTarget?>(null) }

    // Single active preview slot with generation counter to prevent stale callbacks.
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewGroupKey by remember { mutableStateOf<String?>(null) }
    var previewPhase by remember { mutableStateOf<VoiceSamplePlayer.PreviewPhase?>(null) }
    var previewSpeakerLabel by remember { mutableStateOf("") }
    var previewGeneration by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            previewGeneration++
            previewJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
        }
    }

    LaunchedEffect(validCustomGroupIds) {
        if (httpGroupFilter != HTTP_FILTER_ALL &&
            httpGroupFilter != HTTP_FILTER_UNGROUPED &&
            httpGroupFilter !in validCustomGroupIds
        ) {
            httpGroupFilter = HTTP_FILTER_ALL
        }
    }

    val httpById = remember(httpTtsList) { httpTtsList.associateBy { it.id } }
    val activeHttpList = remember(httpTtsList, archivedRecords) {
        httpTtsList.filter { it.id !in archivedRecords }
    }
    val archivedHttpList = remember(httpTtsList, archivedRecords) {
        httpTtsList.filter { it.id in archivedRecords }
    }
    val archivedGroups = remember(archivedHttpList, metadataVersion) {
        SpeechVoiceCatalogRepository.httpGroups(archivedHttpList, includeArchived = true)
    }
    val ungroupedCount = remember(activeHttpList, groupMembership, validCustomGroupIds) {
        activeHttpList.count { src ->
            val gid = groupMembership[src.id]
            gid == null || gid !in validCustomGroupIds
        }
    }
    val groupCounts = remember(activeHttpList, groupMembership) {
        activeHttpList.mapNotNull { groupMembership[it.id] }.groupingBy { it }.eachCount()
    }
    val shownActiveGroups = remember(activeGroups, activeQuery, batchMode, httpGroupFilter, groupMembership, validCustomGroupIds, groupById) {
        activeGroups.filter { group ->
            if (batchMode && group.engineType != SpeechRoute.ENGINE_HTTP) return@filter false
            if (httpGroupFilter != HTTP_FILTER_ALL) {
                if (group.engineType != SpeechRoute.ENGINE_HTTP) return@filter false
                val id = group.loginKey.toLongOrNull() ?: return@filter false
                val memberGroupId = groupMembership[id]?.takeIf { it in validCustomGroupIds }
                val matchesFilter = when (httpGroupFilter) {
                    HTTP_FILTER_UNGROUPED -> memberGroupId == null
                    else -> memberGroupId == httpGroupFilter
                }
                if (!matchesFilter) return@filter false
            }
            group.matchesHttpServiceSearch(activeQuery, groupMembership, groupById)
        }
    }
    val shownArchivedGroups = remember(archivedGroups, archiveQuery) { archivedGroups.filter { it.matchesEngineSearch(archiveQuery) } }
    val activeServiceEntries = remember(shownActiveGroups, activeGroups, customGroups, groupMembership,
        expandedServices, activeQuery, batchMode, httpGroupFilter) {
        buildHttpServiceEntries(
            shown = shownActiveGroups, all = activeGroups, customGroups = customGroups,
            membership = groupMembership, expandedServiceIds = expandedServices,
            revealMatches = activeQuery.isNotBlank() || batchMode || httpGroupFilter in validCustomGroupIds
        )
    }
    LaunchedEffect(showServiceSuggestions) {
        if (!showServiceSuggestions) return@LaunchedEffect
        suggestionReviews = null
        serviceSuggestionError = false
        // Snapshot only unarchived, ungrouped entries. The classifier never performs network or JS.
        val sources = activeHttpList.map { it.copy() }
        val membership = groupMembership.filterValues { it in validCustomGroupIds }
        try {
            suggestionReviews = withContext(IO) {
                val byId = sources.associateBy { it.id }
                HttpTtsServiceSuggestions.suggest(sources, membership).mapNotNull { suggestion ->
                    val members = suggestion.sourceIds.distinct().mapNotNull(byId::get)
                    if (members.size < 2 || members.size != suggestion.sourceIds.distinct().size) null
                    else HttpServiceSuggestionReview(suggestion, members)
                }
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            serviceSuggestionError = true
            suggestionReviews = emptyList()
        }
    }
    val shownIds = remember(shownActiveGroups, httpById, archivedRecords, viewTab) {
        if (viewTab != 0) emptySet()
        else shownActiveGroups.mapNotNull { group ->
            if (group.engineType == SpeechRoute.ENGINE_HTTP)
                group.loginKey.toLongOrNull()?.takeIf { it in httpById && it !in archivedRecords }
            else null
        }.toSet()
    }
    val chosen = remember(selectedIds, activeHttpList) {
        activeHttpList.filter { it.id in selectedIds }
    }

    LaunchedEffect(activeHttpList) {
        val validActiveIds = activeHttpList.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(validActiveIds)
    }

    fun toggleId(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun clearTabInteractions() {
        previewGeneration++
        previewJob?.cancel()
        VoiceSamplePlayer.stopCurrent()
        previewGroupKey = null
        previewPhase = null
        previewSpeakerLabel = ""
        selectedIds = emptySet()
        batchMode = false
    }
    fun switchTab(nextTab: Int) {
        if (nextTab == viewTab || (nextTab == 1 && (!isGlobalEntry || batchMode))) return
        clearTabInteractions()
        focusManager.clearFocus()
        filterMenuExpanded = false
        archiveQuery = ""
        viewTab = nextTab
        if (nextTab == 1) scope.launch { archivedListState.scrollToItem(0) }
    }
    AppChromeBackHandler(enabled = viewTab == 1) { switchTab(0) }

    fun startOrStopPreview(group: SpeechVoiceEngineGroup, isArchivedRow: Boolean) {
        val stop = previewGroupKey == group.key
        val generation = ++previewGeneration
        previewJob?.cancel()
        VoiceSamplePlayer.stopCurrent()
        previewGroupKey = null
        previewPhase = null
        previewSpeakerLabel = ""
        if (stop) return
        val route = selectPreviewRouteForHttpGroup(group, currentRoute)
        val speakerLabel = route.speakerName.ifBlank { group.title }
        previewGroupKey = group.key
        previewPhase = VoiceSamplePlayer.PreviewPhase.SYNTHESIZING
        previewSpeakerLabel = speakerLabel
        previewJob = scope.launch {
            try {
                VoiceSamplePlayer.play(
                    context = context,
                    route = route,
                    allowArchivedHttp = isArchivedRow,
                    onPhase = { phase ->
                        if (previewGeneration == generation) {
                            previewPhase = phase
                        }
                    }
                )
            } catch (_: TimeoutCancellationException) {
                if (previewGeneration == generation) {
                    context.toastOnUi("试听超时，未切换其他音色")
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (e: Throwable) {
                if (previewGeneration == generation) {
                    context.toastOnUi(e.message?.takeIf { it.isNotBlank() }?.take(60) ?: "试听失败")
                }
            } finally {
                if (previewGeneration == generation) {
                    previewGroupKey = null
                    previewPhase = null
                    previewSpeakerLabel = ""
                }
            }
        }
    }

    val currentFilterLabel = when (httpGroupFilter) {
        HTTP_FILTER_ALL -> "全部 (${activeHttpList.size})"
        HTTP_FILTER_UNGROUPED -> "未分组 ($ungroupedCount)"
        else -> {
            val g = groupById[httpGroupFilter]
            "${g?.name ?: "分组"} (${groupCounts[httpGroupFilter] ?: 0})"
        }
    }

    val headerSummary = remember(currentRoute, allCatalogGroups, isGlobalEntry, hasBookOverride, metadataVersion) {
        val base = speechRouteSummary(currentRoute, activeGroups, defaultText = "系统默认", allCatalogGroups = allCatalogGroups)
        if (isGlobalEntry) {
            if (hasBookOverride) "全局默认：$base · 当前书籍有独立覆盖" else "全局默认：$base"
        } else {
            if (hasBookOverride) "当前书籍覆盖：$base" else "当前阅读生效：$base"
        }
    }

    val speedBackdrop = if (speedTarget != null) rememberLegadoBackdrop(
        allowBoundedStripCapture = true, captureRegion = LegadoBackdropRegion.CENTER) else null
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = colors.page) {
            Column(modifier = Modifier.fillMaxSize().legadoBackdropSource(speedBackdrop)
                .background(colors.page).then(if (speedTarget != null) Modifier.semantics { hideFromAccessibility() } else Modifier)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp)) {
                AppChromeTopBar(
                    title = if (viewTab == 1) "失效归档 (${archivedHttpList.size})"
                        else if (isGlobalEntry) "音源与引擎" else "选择朗读音色",
                    color = colors.page, contentColor = colors.text,
                    palette = rememberAppManagementPalette(), onBack = {
                        if (viewTab == 1) switchTab(0) else actions.close()
                    }
                ) {
                    if (isGlobalEntry && viewTab == 0 && !batchMode) {
                    EngineTopActions(
                        colors = colors,
                        onAdd = actions::addHttpTts,
                        onImport = { importDialogVisible = true },
                        onBatch = { batchMode = true },
                        onSuggest = {
                            suggestionReviews = null
                            serviceSuggestionError = false
                            showServiceSuggestions = true
                        },
                        canUndoGrouping = canUndoGrouping,
                        onUndoGrouping = {
                            if (!groupingBusy) {
                                groupingBusy = true
                                actions.undoHttpGrouping { groupingBusy = false }
                            }
                        },
                        onExportAll = actions::exportAll,
                        onClearCache = actions::clearCache,
                        archiveCount = archivedHttpList.size,
                        onArchive = { switchTab(1) },
                        modifier = Modifier
                    )
                }
                }
                when {
                    viewTab == 1 -> TextButton(
                        onClick = { switchTab(0) },
                        modifier = Modifier.testTag("engine-archive-return")
                    ) { Text("返回可用项") }
                    isGlobalEntry -> AppManagementCard(
                        palette = rememberAppManagementPalette(),
                        modifier = Modifier.testTag("engine-global-default"),
                        insidePadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        enabled = !selectingRoute,
                        drawPanelImage = false,
                        onClick = actions::chooseGlobalDefault
                    ) {
                        Text("设置全局默认", color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(headerSummary, color = colors.subText, fontSize = 12.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    else -> Column {
                        Text(headerSummary, color = colors.subText, fontSize = 12.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("音色应用范围", color = colors.subText, fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(enabled = !selectingRoute, onClick = { actions.setReaderScope(SpeechSelectionScope.CURRENT_BOOK) }) {
                                Text(if (selectionScope == SpeechSelectionScope.CURRENT_BOOK) "✓ 仅本书" else "仅本书")
                            }
                            TextButton(enabled = !selectingRoute, onClick = { actions.setReaderScope(SpeechSelectionScope.GLOBAL_DEFAULT) }) {
                                Text(if (selectionScope == SpeechSelectionScope.GLOBAL_DEFAULT) "✓ 全局默认" else "全局默认")
                            }
                            TextButton(enabled = !selectingRoute && hasBookOverride,
                                onClick = { actions.setReaderScope(SpeechSelectionScope.FOLLOW_GLOBAL) }) { Text("恢复跟随全局") }
                        }
                    }
                }
                // Search + vertical dropdown HTTP custom group filter
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppChromeSearch(
                        query = query,
                        onQueryChange = { if (viewTab == 1) archiveQuery = it else activeQuery = it },
                        hint = if (viewTab == 1) "搜索归档音源" else "搜索引擎、音色或音色 ID",
                        palette = rememberAppManagementPalette(),
                        modifier = Modifier.weight(1f)
                    )
                    if (viewTab == 0) {
                        Box {
                            Surface(
                                onClick = { filterMenuExpanded = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                                color = if (httpGroupFilter != HTTP_FILTER_ALL) colors.accent.copy(alpha = 0.14f) else colors.card,
                                shape = RoundedCornerShape(context.composeActionRadius()),
                                border = BorderStroke(
                                    1.dp,
                                    if (httpGroupFilter != HTTP_FILTER_ALL) colors.accent else colors.stroke
                                )
                            ) {
                                Text(
                                    text = "$currentFilterLabel ▼",
                                    color = if (httpGroupFilter != HTTP_FILTER_ALL) colors.accent else colors.text,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .widthIn(max = 132.dp)
                                        .padding(horizontal = 10.dp, vertical = 14.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = filterMenuExpanded,
                                onDismissRequest = { filterMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("全部 (${activeHttpList.size})") },
                                    onClick = {
                                        httpGroupFilter = HTTP_FILTER_ALL
                                        filterMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("未分组 ($ungroupedCount)") },
                                    onClick = {
                                        httpGroupFilter = HTTP_FILTER_UNGROUPED
                                        filterMenuExpanded = false
                                    }
                                )
                                customGroups.forEach { g ->
                                    DropdownMenuItem(
                                        text = { Text("${g.name} (${groupCounts[g.id] ?: 0})") },
                                        onClick = {
                                            httpGroupFilter = g.id
                                            filterMenuExpanded = false
                                        }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("管理 HTTP 服务分组…", color = colors.accent) },
                                    onClick = {
                                        filterMenuExpanded = false
                                        showManageGroupsDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("撤销上次归组") },
                                    enabled = canUndoGrouping && !groupingBusy,
                                    onClick = {
                                        filterMenuExpanded = false
                                        groupingBusy = true
                                        actions.undoHttpGrouping { groupingBusy = false }
                                    }
                                )
                            }
                        }
                    }
                }

                if (viewTab == 0 && batchMode) {
                    val hiddenCount = chosen.count { it.id !in shownIds }
                    val summary = if (hiddenCount > 0) {
                        "已选 ${chosen.size} 个，其中 $hiddenCount 个不在当前筛选结果中"
                    } else {
                        "已选 ${chosen.size} 个 HTTP 音源"
                    }
                    Text(summary, color = colors.subText, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    var batchMenu by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val allVisibleSelected = shownIds.isNotEmpty() && selectedIds.containsAll(shownIds)
                        TextButton(
                            onClick = { selectedIds = if (allVisibleSelected) selectedIds - shownIds else selectedIds + shownIds },
                            enabled = shownIds.isNotEmpty()
                        ) { Text(if (allVisibleSelected) "取消当前" else "全选当前") }
                        Box(Modifier.weight(1f)) {
                            TextButton(onClick = { batchMenu = true }, enabled = chosen.isNotEmpty()) {
                                Text("处理已选", color = colors.accent)
                            }
                            DropdownMenu(expanded = batchMenu, onDismissRequest = { batchMenu = false }) {
                                DropdownMenuItem(text = { Text("取消全选") }, onClick = { batchMenu = false; selectedIds = emptySet() })
                                DropdownMenuItem(text = { Text("移至分组") }, onClick = { batchMenu = false; showMoveGroupDialog = true })
                                DropdownMenuItem(text = { Text("导出选中") }, onClick = { batchMenu = false; actions.exportHttpTtsBatch(chosen) })
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("移入归档", color = colors.danger) }, onClick = {
                                    batchMenu = false
                                    actions.archiveHttpTts(chosen) { ok ->
                                        if (ok) selectedIds = selectedIds - chosen.map { it.id }.toSet()
                                    }
                                })
                                DropdownMenuItem(text = { Text("删除选中", color = colors.danger) }, onClick = {
                                    batchMenu = false
                                    actions.deleteHttpTtsBatch(chosen)
                                })
                            }
                        }
                        TextButton(onClick = { batchMode = false; selectedIds = emptySet() }) { Text("退出批量") }
                    }
                }

                // Separate navigation destination, not a swipeable equal-width tab.
                val page = viewTab
                androidx.compose.runtime.key(page) {
                val entries = if (page == 0) activeServiceEntries else shownArchivedGroups.map {
                    HttpServiceListEntry.Source(it, nested = false)
                }
                val pageBatchMode = batchMode && page == 0
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp)
                        .testTag(if (page == 0) "engine-available-list" else "engine-archive-list"),
                    state = if (page == 0) activeListState else archivedListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (entries.isEmpty()) item {
                        Text(
                            when {
                                page == 1 && query.isBlank() -> "暂无失效归档音源"
                                query.isNotBlank() -> "没有匹配的朗读引擎"
                                else -> "当前筛选下没有可管理的引擎"
                            },
                            color = colors.subText,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    items(entries, key = { it.key }) { entry ->
                        if (entry is HttpServiceListEntry.Header) {
                            val hasCurrent = entry.members.any { routeMatchesGroup(currentRoute, it) }
                            HttpServiceHeader(
                                name = entry.service.name,
                                sourceCount = entry.totalSourceCount,
                                voiceCount = entry.totalVoiceCount,
                                matchCount = entry.members.size,
                                expanded = entry.expanded,
                                alwaysExpanded = entry.forcedExpanded,
                                selected = hasCurrent,
                                onToggle = {
                                    val id = entry.service.id
                                    expandedServices = if (id in expandedServices) expandedServices - id else expandedServices + id
                                }
                            )
                        } else {
                            entry as HttpServiceListEntry.Source
                        val group = entry.group
                        val httpTts = if (group.engineType == SpeechRoute.ENGINE_HTTP)
                            group.loginKey.toLongOrNull()?.let { httpById[it] }
                        else null
                        val isHttp = httpTts != null
                        val isArchivedRow = page == 1 && httpTts != null
                        val probeRecord = remember(httpTts, metadataVersion) {
                            httpTts?.let(TtsEngineMetadataStore::probeRecordFor)
                        }
                        val archiveRecord = httpTts?.let { archivedRecords[it.id] }
                        val customGroupName = remember(httpTts?.id, groupMembership, groupById) {
                            httpTts?.id?.let { groupMembership[it] }?.let { groupById[it]?.name }
                        }
                        val isPreviewingThis = previewGroupKey == group.key
                        val rowSpeedRoute = remember(group, currentRoute) {
                            selectPreviewRouteForHttpGroup(group, currentRoute)
                        }
                        val speedRes = remember(rowSpeedRoute, metadataVersion) {
                            SpeechSpeedManager.resolve(rowSpeedRoute)
                        }
                        val hasCustomSpeed = abs(speedRes.effectiveMultiplier - 1.0f) >= 0.005f
                        val retestPassed = isArchivedRow && httpTts != null &&
                            probeRecord != null && !probeRecord.stale && probeRecord.status == HttpTtsProbeStatus.AVAILABLE
                        val probeFailed = !isArchivedRow && httpTts != null &&
                            probeRecord != null && !probeRecord.stale &&
                            probeRecord.status in setOf(
                                HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG,
                                HttpTtsProbeStatus.TRANSIENT_FAILURE,
                                HttpTtsProbeStatus.UNAVAILABLE
                            )
                        val hasExplicitSpeakers = group.options.any { it.explicitSpeaker }

                        EngineGroupRow(
                            group = group,
                            selected = !isArchivedRow && routeMatchesGroup(currentRoute, group),
                            colors = colors,
                            customGroupName = if (!isArchivedRow && !entry.nested) customGroupName else null,
                            modifier = if (entry.nested) Modifier.padding(start = 14.dp) else Modifier,
                            probeRecord = probeRecord,
                            archiveRecord = archiveRecord,
                            isPreviewing = isPreviewingThis,
                            previewPhase = if (isPreviewingThis) previewPhase else null,
                            previewSpeakerLabel = if (isPreviewingThis) previewSpeakerLabel else "",
                            retestPassed = retestPassed,
                            speedLabel = if (hasCustomSpeed) "语速 ${SpeechSpeedManager.formatMultiplier(speedRes.effectiveMultiplier)}" else "语速",
                            speedHighlighted = hasCustomSpeed,
                            onClick = when {
                                pageBatchMode -> null
                                isArchivedRow -> null
                                else -> ({ actions.openSpeakerPicker(group) })
                            },
                            batchChecked = if (pageBatchMode && !isArchivedRow) httpTts?.id?.let { it in selectedIds } else null,
                            onBatchToggle = if (pageBatchMode && !isArchivedRow) httpTts?.let { tts -> { toggleId(tts.id) } } else null,
                            onSetGlobalDefault = null,
                            onPreview = if (!pageBatchMode && isHttp) {
                                { startOrStopPreview(group, isArchivedRow) }
                            } else null,
                            previewActionLabel = when {
                                isPreviewingThis -> "停止"
                                isArchivedRow -> "复测"
                                probeFailed -> "重试"
                                else -> "试听"
                            },
                            onArchive = if (isGlobalEntry && !pageBatchMode && probeFailed && httpTts != null) {
                                { actions.archiveHttpTts(listOf(httpTts)) {} }
                            } else null,
                            onRestore = if (isGlobalEntry && !pageBatchMode && isArchivedRow && httpTts != null) {
                                {
                                    if (previewGroupKey == group.key) clearTabInteractions()
                                    actions.restoreArchivedHttpTts(httpTts)
                                }
                            } else null,
                            onSpeed = if (!pageBatchMode && !isArchivedRow) {
                                {
                                    val baseSpd = group.options.firstOrNull()?.speed ?: 1.0f
                                    speedTarget = VoiceSpeedTarget(
                                        route = rowSpeedRoute.copy(toneID = ""),
                                        engineName = group.title,
                                        isDirectSystemTts = group.engineType == SpeechRoute.ENGINE_SYSTEM,
                                        pluginBaseSpeed = baseSpd
                                    )
                                }
                            } else null,
                            onDirectory = if (!pageBatchMode && !isArchivedRow && hasExplicitSpeakers) {
                                { actions.openSpeakerPicker(group) }
                            } else null,
                            onLogin = if (!pageBatchMode && !group.loginUrl.isNullOrBlank()) {
                                { actions.login(group) }
                            } else null,
                            onConfig = null,
                            onTest = null,
                            onRefreshSpeakers = null,
                            onEdit = httpTts?.takeUnless { pageBatchMode || !isGlobalEntry }?.let { { actions.editHttpTts(it.id) } },
                            onExport = httpTts?.takeUnless { pageBatchMode || isArchivedRow || !isGlobalEntry }?.let { { actions.exportHttpTts(it) } },
                            onDelete = if (isGlobalEntry && !pageBatchMode && httpTts != null) {
                                { actions.deleteHttpTts(httpTts) }
                            } else null
                        )
                        }
                    }
                }
                }
            }

            pickerGroupKey?.let { key ->
                SpeechVoiceRoutePickerDialog(
                    title = if (!pickerAllowsSelection) "音色目录" else "选择朗读音色",
                    groups = activeGroups,
                    currentRoute = currentRoute,
                    initialGroupKey = key,
                    selectActionLabel = if (isGlobalEntry || selectionScope == SpeechSelectionScope.GLOBAL_DEFAULT)
                        "设为全局默认" else "仅本书",
                    allowSelection = pickerAllowsSelection && !selectingRoute,
                    onDismiss = actions::closeSpeakerPicker,
                    onRouteSelected = actions::selectRoute,
                    onLogin = actions::login
                )
            }

            if (importDialogVisible) {
                ImportChoiceDialog(
                    colors = colors,
                    onDismiss = { importDialogVisible = false },
                    onDefault = {
                        importDialogVisible = false
                        actions.importDefault()
                    },
                    onLocal = {
                        importDialogVisible = false
                        actions.importLocal()
                    },
                    onOnline = {
                        importDialogVisible = false
                        actions.importOnline()
                    }
                )
            }

            if (showMoveGroupDialog) {
                MoveToHttpGroupDialog(
                    selectedCount = chosen.size,
                    customGroups = customGroups,
                    colors = colors,
                    onDismiss = { showMoveGroupDialog = false },
                    onCreateAndMove = { name ->
                        actions.moveHttpTtsToNewGroup(chosen, name) { ok ->
                            if (ok) showMoveGroupDialog = false
                        }
                    },
                    onMoveToGroup = { gid, gname ->
                        actions.moveHttpTtsToGroup(chosen, gid, gname) { ok ->
                            if (ok) showMoveGroupDialog = false
                        }
                    }
                )
            }

            if (showServiceSuggestions) {
                val review = suggestionReviews?.firstOrNull()
                HttpServiceSuggestionDialog(
                    review = review,
                    remaining = suggestionReviews?.size ?: 0,
                    loading = suggestionReviews == null,
                    error = serviceSuggestionError,
                    busy = groupingBusy,
                    colors = colors,
                    onDismiss = { if (!groupingBusy) showServiceSuggestions = false },
                    onReject = {
                        if (!groupingBusy) suggestionReviews = suggestionReviews?.drop(1)
                    },
                    onAccept = { name ->
                        if (!groupingBusy && review != null) {
                            // Require the reviewed configs and grouping state to remain valid.
                            val stillValid = review.sources.all { source ->
                                source == httpById[source.id] && source.id !in archivedRecords &&
                                    groupMembership[source.id] !in validCustomGroupIds
                            }
                            if (!stillValid) {
                                context.toastOnUi("音源或服务分组已变更，请关闭并重新生成建议")
                            } else {
                                groupingBusy = true
                                actions.moveHttpTtsToNewGroup(review.sources, name, requireUngrouped = true) { ok ->
                                    groupingBusy = false
                                    if (ok) {
                                        suggestionReviews = suggestionReviews?.drop(1)
                                        httpGroupFilter = HTTP_FILTER_ALL
                                        // Smart grouping applies only to available sources.
                                        activeQuery = ""
                                    }
                                }
                            }
                        }
                    }
                )
            }

            if (showManageGroupsDialog) {
                HttpCustomGroupManageDialog(
                    customGroups = customGroups,
                    groupCounts = groupCounts,
                    colors = colors,
                    onDismiss = { showManageGroupsDialog = false }
                )
            }

            speedTarget?.let { target ->
                VoiceSpeedCorrectionDialog(
                    target = target,
                    onDismiss = { speedTarget = null },
                    inlineHost = true,
                    inlineBackdrop = speedBackdrop
                )
            }

        }
    }
}

/** UI-only grouping: the original catalog groups and routes are never reconstructed. */
internal sealed interface HttpServiceListEntry {
    val key: String

    data class Header(
        val service: HttpTtsCustomGroup,
        val members: List<SpeechVoiceEngineGroup>,
        val totalSourceCount: Int,
        val totalVoiceCount: Int,
        val expanded: Boolean,
        val forcedExpanded: Boolean
    ) : HttpServiceListEntry {
        override val key = "service:${service.id}"
    }

    data class Source(val group: SpeechVoiceEngineGroup, val nested: Boolean) : HttpServiceListEntry {
        override val key = "source:${group.key}"
    }
}

/** A flattened LazyColumn keeps each original source lazily composed, even in huge services. */
internal fun buildHttpServiceEntries(
    shown: List<SpeechVoiceEngineGroup>,
    all: List<SpeechVoiceEngineGroup>,
    customGroups: List<HttpTtsCustomGroup>,
    membership: Map<Long, String>,
    expandedServiceIds: Set<String> = emptySet(),
    revealMatches: Boolean = false
): List<HttpServiceListEntry> {
    val services = customGroups.associateBy { it.id }
    fun serviceOf(group: SpeechVoiceEngineGroup): String? =
        if (group.engineType == SpeechRoute.ENGINE_HTTP)
            group.loginKey.toLongOrNull()?.let(membership::get)?.takeIf { it in services }
        else null
    val byService = shown.mapNotNull { source -> serviceOf(source)?.let { it to source } }
        .groupBy({ it.first }, { it.second })
    val totals = all.mapNotNull { source -> serviceOf(source)?.let { it to source } }
        .groupBy({ it.first }, { it.second })
    val emitted = mutableSetOf<String>()
    return buildList {
        shown.forEach { source ->
            val id = serviceOf(source)
            if (id == null) {
                add(HttpServiceListEntry.Source(source, false))
            } else if (emitted.add(id)) {
                val members = byService.getValue(id)
                val full = totals[id].orEmpty()
                val expanded = revealMatches || id in expandedServiceIds
                add(HttpServiceListEntry.Header(
                    service = services.getValue(id),
                    members = members,
                    totalSourceCount = full.size,
                    totalVoiceCount = full.sumOf { it.options.size },
                    expanded = expanded,
                    forcedExpanded = revealMatches
                ))
                if (expanded) members.forEach { add(HttpServiceListEntry.Source(it, true)) }
            }
        }
    }
}

@Composable
internal fun HttpServiceHeader(
    name: String,
    sourceCount: Int,
    voiceCount: Int,
    matchCount: Int,
    expanded: Boolean,
    alwaysExpanded: Boolean,
    selected: Boolean,
    onToggle: () -> Unit
) {
    val colors = rememberSpeakEngineColors()
    AppManagementCard(
        palette = rememberAppManagementPalette(),
        modifier = Modifier.fillMaxWidth()
            .semantics {
                stateDescription = if (expanded) "已展开" else "已折叠"
                if (!alwaysExpanded) contentDescription = "${if (expanded) "收起" else "展开"} HTTP 服务 $name"
            },
        drawPanelImage = false,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        onClick = if (alwaysExpanded) null else onToggle
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(name, color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "HTTP 服务 · $sourceCount 个音源 · $voiceCount 个音色配置" +
                        if (matchCount < sourceCount) " · 匹配 $matchCount 个" else "",
                    color = colors.subText, fontSize = 12.sp
                )
                if (selected) Text("含当前音色", color = colors.accent, fontSize = 11.sp)
            }
            Text(if (alwaysExpanded) "已展开" else if (expanded) "收起 ▴" else "展开 ▾",
                color = colors.accent, fontSize = 12.sp)
        }
    }
}

private data class HttpServiceSuggestionReview(
    val suggestion: HttpTtsServiceSuggestion,
    val sources: List<HttpTTS>
)

/** Only user labels are displayed; suspicious request-like labels fall back to the stable ID. */
internal fun httpServiceReviewLabel(source: HttpTTS): String {
    val name = source.name.trim()
    val looksLikeRequest = Regex(
        "(?i)(https?:|://|[?&][^= ]+=|authorization|bearer\\s|^sk[-_]|(?:token|secret|api[-_ ]?key|cookie|password)\\s*[:=])"
    ).containsMatchIn(name)
    // Avoid echoing a credential accidentally pasted into the name input.
    val looksLikeOpaqueSecret = name.length >= 16 && name.none(Char::isWhitespace) &&
        name.any(Char::isDigit) && name.all { (it.isLetterOrDigit() && it.code < 128) || it in "-_." }
    val label = name.takeIf { it.isNotBlank() && !looksLikeRequest && !looksLikeOpaqueSecret }
    return if (label == null) "音源 #${source.id}" else label.take(80) + " · #${source.id}"
}

@Composable
private fun HttpServiceSuggestionDialog(
    review: HttpServiceSuggestionReview?,
    remaining: Int,
    loading: Boolean,
    error: Boolean,
    busy: Boolean,
    colors: SpeakEngineColors,
    onDismiss: () -> Unit,
    onReject: () -> Unit,
    onAccept: (String) -> Unit
) {
    var name by remember(review) { mutableStateOf(review?.suggestion?.suggestedName.orEmpty()) }
    var errorText by remember(review) { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                item {
                    Text("智能归组", color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("仅建议已导入的 HTTP 音源归组。不会请求服务、合并参数或改变任何朗读与角色配置。",
                        color = colors.subText, fontSize = 12.sp)
                }
                if (review == null) {
                    item {
                        Text(when {
                            loading -> "正在分析已导入的音源…"
                            error -> "分析未完成，仍可使用批量管理手动归组。"
                            else -> "没有更多可靠的同服务建议。仍可使用批量管理手动归组。"
                        }, color = colors.subText, fontSize = 13.sp)
                    }
                } else {
                    item {
                        Text("待审核 $remaining 组 · 本组 ${review.sources.size} 个音源",
                            color = colors.accent, fontSize = 13.sp)
                        // Matcher returns a generic reason, without URLs or query values.
                        Text(review.suggestion.reason, color = colors.subText, fontSize = 12.sp)
                        OutlinedTextField(
                            value = name, onValueChange = { name = it; errorText = "" },
                            modifier = Modifier.fillMaxWidth(), label = { Text("服务名称") },
                            singleLine = true, enabled = !busy
                        )
                        if (errorText.isNotBlank()) Text(errorText, color = colors.danger, fontSize = 12.sp)
                    }
                    items(review.sources, key = { it.id }) { source ->
                        Text(httpServiceReviewLabel(source), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            color = colors.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                }
                AudioCompactActions(modifier = Modifier.padding(top = 8.dp)) {
                        AudioCompactAction(if (review == null) "关闭" else "退出", colors.toAudioPalette(),
                            enabled = !busy, onClick = onDismiss)
                        if (review != null) {
                            AudioCompactAction("跳过此组", colors.toAudioPalette(), enabled = !busy, onClick = onReject)
                            AudioCompactAction("确认归组", colors.toAudioPalette(), enabled = !busy, emphasized = true) {
                                TtsEngineMetadataStore.validateCustomGroupName(name).onSuccess(onAccept).onFailure {
                                    errorText = "请输入不重复的有效服务名称"
                                }
                            }
                        }
                    }
            }
        }
    }
}

@Composable
private fun MoveToHttpGroupDialog(
    selectedCount: Int,
    customGroups: List<HttpTtsCustomGroup>,
    colors: SpeakEngineColors,
    onDismiss: () -> Unit,
    onCreateAndMove: (String) -> Unit,
    onMoveToGroup: (String?, String) -> Unit
) {
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 400.dp),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "移至分组（已选 $selectedCount 个）",
                    color = colors.text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (creating) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = {
                            newName = it
                            errorText = ""
                        },
                        label = { Text("新分组名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (errorText.isNotBlank()) {
                        Text(errorText, color = colors.danger, fontSize = 11.sp)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { creating = false; errorText = "" }) {
                            Text("返回", color = colors.subText)
                        }
                        TextButton(onClick = {
                            val check = TtsEngineMetadataStore.validateCustomGroupName(newName)
                            check.onSuccess { valid ->
                                onCreateAndMove(valid)
                            }.onFailure { err ->
                                errorText = err.message ?: "名称无效"
                            }
                        }) {
                            Text("新建并移入", color = colors.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            ImportChoiceRow("＋ 新建分组", "创建自定义分组并移入当前所选音源", colors) {
                                creating = true
                            }
                        }
                        item {
                            ImportChoiceRow("移回未分组", "清除所选音源的自定义分组归属", colors) {
                                onMoveToGroup(null, "未分组")
                            }
                        }
                        items(customGroups, key = { it.id }) { g ->
                            ImportChoiceRow(g.name, "移入此分组", colors) {
                                onMoveToGroup(g.id, g.name)
                            }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("取消", color = colors.subText) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HttpCustomGroupManageDialog(
    customGroups: List<HttpTtsCustomGroup>,
    groupCounts: Map<String, Int>,
    colors: SpeakEngineColors,
    onDismiss: () -> Unit
) {
    var inputName by remember { mutableStateOf("") }
    var editingGroup by remember { mutableStateOf<HttpTtsCustomGroup?>(null) }
    var pendingDelete by remember { mutableStateOf<HttpTtsCustomGroup?>(null) }
    var errorText by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "管理 HTTP 服务分组",
                        color = colors.text,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text("关闭", color = colors.subText) }
                }
                Text(
                    "删除分组仅解除归属，不会删除音源、归档状态、语速校正或角色引用。",
                    color = colors.subText,
                    fontSize = 11.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = inputName,
                        onValueChange = {
                            inputName = it
                            errorText = ""
                        },
                        label = { Text(if (editingGroup != null) "重命名：${editingGroup?.name}" else "新建分组名称") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        val target = editingGroup
                        val result = if (target == null) {
                            TtsEngineMetadataStore.createHttpGroup(inputName)
                        } else {
                            TtsEngineMetadataStore.renameHttpGroup(target.id, inputName)
                        }
                        result.onSuccess {
                            inputName = ""
                            editingGroup = null
                            errorText = ""
                        }.onFailure { err ->
                            errorText = err.message ?: "操作失败"
                        }
                    }) {
                        Text(if (editingGroup != null) "保存" else "新建", color = colors.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (editingGroup != null) {
                    TextButton(onClick = { editingGroup = null; inputName = ""; errorText = "" }) {
                        Text("取消重命名", color = colors.subText, fontSize = 11.sp)
                    }
                }
                if (errorText.isNotBlank()) {
                    Text(errorText, color = colors.danger, fontSize = 11.sp)
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (customGroups.isEmpty()) {
                        item {
                            Text("暂无自定义分组", color = colors.subText, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                        }
                    }
                    items(customGroups, key = { it.id }) { g ->
                        Surface(
                            color = colors.card,
                            shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
                            border = BorderStroke(1.dp, colors.stroke),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(g.name, color = colors.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${groupCounts[g.id] ?: 0} 个音源", color = colors.subText, fontSize = 11.sp)
                                }
                                TextButton(onClick = { editingGroup = g; inputName = g.name; errorText = "" }) {
                                    Text("改名", color = colors.accent, fontSize = 12.sp)
                                }
                                TextButton(onClick = { pendingDelete = g }) {
                                    Text("删除", color = colors.danger, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { g ->
        Dialog(onDismissRequest = { pendingDelete = null }) {
            Surface(
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
                color = colors.page,
                shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("删除分组「${g.name}」", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("组内 ${groupCounts[g.id] ?: 0} 个音源将回到未分组，不会删除音源或引用。", color = colors.subText, fontSize = 12.sp)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { pendingDelete = null }) { Text("取消", color = colors.subText) }
                        TextButton(onClick = {
                            TtsEngineMetadataStore.deleteHttpGroup(g.id)
                            if (editingGroup?.id == g.id) {
                                editingGroup = null
                                inputName = ""
                            }
                            pendingDelete = null
                        }) { Text("确认删除", color = colors.danger, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberSpeechGroups(
    httpTtsList: List<HttpTTS>,
    pluginEngines: List<TtsVoicePackEngine>,
    pluginSpeakers: List<TtsVoicePackSpeaker>,
    pluginCatalogVersion: Long,
    metadataVersion: Long
): List<SpeechVoiceEngineGroup> {
    val context = LocalContext.current
    val system = remember(context) { SpeechVoiceCatalogRepository.systemGroups(context) }
    val plugin = remember(pluginEngines, pluginSpeakers, pluginCatalogVersion, metadataVersion) {
        SpeechVoiceCatalogRepository.pluginGroups(
            engines = pluginEngines,
            speakers = pluginSpeakers,
            providers = TtsPluginManager.safeAllProviders(includeDisabled = true),
            includeDisabled = false
        )
    }
    return remember(system, httpTtsList, plugin, metadataVersion) {
        system + SpeechVoiceCatalogRepository.httpGroups(httpTtsList, includeArchived = false) + plugin
    }
}

@Composable
private fun rememberAllCatalogGroups(
    httpTtsList: List<HttpTTS>,
    pluginEngines: List<TtsVoicePackEngine>,
    pluginSpeakers: List<TtsVoicePackSpeaker>,
    pluginCatalogVersion: Long,
    metadataVersion: Long
): List<SpeechVoiceEngineGroup> {
    val context = LocalContext.current
    val system = remember(context) { SpeechVoiceCatalogRepository.systemGroups(context) }
    val plugin = remember(pluginEngines, pluginSpeakers, pluginCatalogVersion, metadataVersion) {
        SpeechVoiceCatalogRepository.pluginGroups(
            engines = pluginEngines,
            speakers = pluginSpeakers,
            providers = TtsPluginManager.safeAllProviders(includeDisabled = true),
            includeDisabled = true,
            includeSuppressedSpeakers = true
        )
    }
    return remember(system, httpTtsList, plugin, metadataVersion) {
        system + SpeechVoiceCatalogRepository.httpGroups(httpTtsList, includeArchived = true) + plugin
    }
}

internal fun SpeechVoiceEngineGroup.matchesEngineSearch(query: String): Boolean {
    val term = query.trim()
    if (term.isEmpty()) return true
    return title.contains(term, ignoreCase = true) ||
        engineValue.contains(term, ignoreCase = true) ||
        options.any {
            it.speakerName.contains(term, ignoreCase = true) ||
                it.groupName.contains(term, ignoreCase = true) ||
                it.toneID.contains(term, ignoreCase = true)
        }
}

/** Search member voice labels/IDs and the UI-only service name, never request fields. */
internal fun SpeechVoiceEngineGroup.matchesHttpServiceSearch(
    query: String,
    membership: Map<Long, String>,
    services: Map<String, HttpTtsCustomGroup>
): Boolean = matchesEngineSearch(query) ||
    (query.isNotBlank() && engineType == SpeechRoute.ENGINE_HTTP &&
        loginKey.toLongOrNull()?.let(membership::get)?.let(services::get)
            ?.name?.contains(query.trim(), ignoreCase = true) == true)

internal fun requireUnreferencedHttpTtsBatch(
    expected: List<HttpTTS>,
    protectedIds: Set<Long>,
    lookup: (Long) -> HttpTTS?
) {
    check(expected.all { lookup(it.id) == it }) { "音源在确认前已变更，请刷新后重新选择" }
    val blocked = expected.filter { it.id in protectedIds }
    check(blocked.isEmpty()) {
        val names = blocked.take(3).joinToString("、") { it.name.take(40) }
        "有 ${blocked.size} 个音源仍在使用：$names。未删除任何音源。"
    }
}

@Composable
private fun EngineTopActions(
    colors: SpeakEngineColors,
    onAdd: () -> Unit,
    onImport: () -> Unit,
    onBatch: () -> Unit,
    onSuggest: () -> Unit,
    canUndoGrouping: Boolean,
    onUndoGrouping: () -> Unit,
    onExportAll: () -> Unit,
    onClearCache: () -> Unit,
    archiveCount: Int,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = rememberAppManagementPalette()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AppChromeIconAction(R.drawable.ic_add, "新增音源", colors.text, onClick = onAdd)
        AppChromeOverflow(
            actionsProvider = { listOf(
                AppManagementMenuAction("失效归档 ($archiveCount)", onClick = onArchive),
                AppManagementMenuAction("导入", onClick = onImport),
                AppManagementMenuAction("智能归组", onClick = onSuggest),
                AppManagementMenuAction("批量管理", onClick = onBatch),
                AppManagementMenuAction("撤销上次归组", enabled = canUndoGrouping, onClick = onUndoGrouping),
                AppManagementMenuAction("导出全部", onClick = onExportAll),
                AppManagementMenuAction("清缓存", onClick = onClearCache)
            ) },
            palette = palette
        )
    }
}

@Composable
private fun ImportChoiceDialog(
    colors: SpeakEngineColors,
    onDismiss: () -> Unit,
    onDefault: () -> Unit,
    onLocal: () -> Unit,
    onOnline: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "导入朗读规则",
                        color = colors.text,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text("关闭", color = colors.subText) }
                }
                ImportChoiceRow("默认规则", "导入内置 HTTP TTS 规则", colors, onDefault)
                ImportChoiceRow("本地导入", "从本机 txt/json 文件导入", colors, onLocal)
                ImportChoiceRow("在线导入", "通过 URL 导入朗读规则", colors, onOnline)
            }
        }
    }
}

@Composable
private fun ImportChoiceRow(
    title: String,
    subtitle: String,
    colors: SpeakEngineColors,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
            Text(title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = colors.subText, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun EngineGroupRow(
    group: SpeechVoiceEngineGroup,
    selected: Boolean,
    colors: SpeakEngineColors,
    customGroupName: String? = null,
    modifier: Modifier = Modifier,
    probeRecord: HttpTtsProbeRecord? = null,
    archiveRecord: HttpTtsArchiveRecord? = null,
    isPreviewing: Boolean = false,
    previewPhase: VoiceSamplePlayer.PreviewPhase? = null,
    previewSpeakerLabel: String = "",
    retestPassed: Boolean = false,
    speedLabel: String = "语速",
    speedHighlighted: Boolean = false,
    onClick: (() -> Unit)?,
    batchChecked: Boolean?,
    onBatchToggle: (() -> Unit)?,
    onSetGlobalDefault: (() -> Unit)? = null,
    onPreview: (() -> Unit)? = null,
    previewActionLabel: String = "试听",
    onArchive: (() -> Unit)? = null,
    onRestore: (() -> Unit)? = null,
    onSpeed: (() -> Unit)? = null,
    onDirectory: (() -> Unit)?,
    onLogin: (() -> Unit)?,
    onConfig: (() -> Unit)? = null,
    onTest: (() -> Unit)? = null,
    onRefreshSpeakers: (() -> Unit)? = null,
    onEdit: (() -> Unit)?,
    onExport: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    AppManagementCard(
        palette = rememberAppManagementPalette(),
        modifier = modifier,
        onClick = onClick,
        drawPanelImage = false,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (batchChecked != null && onBatchToggle != null) {
                    Checkbox(
                        checked = batchChecked,
                        onCheckedChange = { onBatchToggle() },
                        modifier = Modifier.semantics { contentDescription = "选择 ${group.title}" }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(group.title, color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(group.subtitle, color = colors.subText, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (selected) {
                    Text("当前", color = colors.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (group.warning.isNotBlank()) {
                Text(
                    text = group.warning,
                    color = colors.danger,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (archiveRecord != null) {
                val archLine = buildList {
                    if (archiveRecord.reason.isNotBlank()) add("归档原因：${archiveRecord.reason}")
                    if (archiveRecord.archivedAt > 0L) add("归档时间：${formatShortTime(archiveRecord.archivedAt)}")
                    if (archiveRecord.previousGroupName.isNotBlank()) add("原分组：${archiveRecord.previousGroupName}")
                }.joinToString(" · ")
                if (archLine.isNotBlank()) {
                    Text(archLine, color = colors.subText, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            // Preview / probe inline status
            val statusInfo: Pair<String, Color>? = when {
                isPreviewing && previewPhase == VoiceSamplePlayer.PreviewPhase.SYNTHESIZING ->
                    "正在合成（${previewSpeakerLabel.ifBlank { "默认音色" }}）…" to colors.accent
                isPreviewing && previewPhase == VoiceSamplePlayer.PreviewPhase.PLAYING ->
                    "播放中（${previewSpeakerLabel.ifBlank { "默认音色" }}）" to colors.accent
                retestPassed ->
                    "复测可用，可恢复使用" to colors.accent
                probeRecord != null && probeRecord.stale ->
                    "待复测（配置已变更）" to colors.subText
                probeRecord != null -> {
                    val voice = probeRecord.speakerName.ifBlank { "默认音色" }
                    val time = if (probeRecord.testedAt > 0L) " · ${formatShortTime(probeRecord.testedAt)}" else ""
                    val reasonSuffix = probeRecord.reason.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
                    when (probeRecord.status) {
                        HttpTtsProbeStatus.AVAILABLE ->
                            "可用 · $voice$time" to colors.accent
                        HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG ->
                            "需登录或配置（$voice$time）$reasonSuffix" to colors.danger
                        HttpTtsProbeStatus.TRANSIENT_FAILURE ->
                            "暂时失败（$voice$time）$reasonSuffix" to colors.danger
                        HttpTtsProbeStatus.UNAVAILABLE ->
                            "不可用（$voice$time）$reasonSuffix" to colors.danger
                        HttpTtsProbeStatus.UNCHECKED -> null
                    }
                }
                else -> null
            }
            statusInfo?.let { (label, tint) ->
                Text(
                    text = label,
                    color = tint,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            val explicitCount = group.options.count { it.explicitSpeaker }
            if (explicitCount > 0 || group.emotions.isNotEmpty() || !customGroupName.isNullOrBlank()) {
                FlowRow(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (!customGroupName.isNullOrBlank()) {
                        InfoPill("组：$customGroupName", colors)
                    }
                    if (explicitCount > 0) {
                        InfoPill("${explicitCount}发言人", colors)
                    }
                    if (group.emotions.isNotEmpty()) {
                        InfoPill("${group.emotions.size}情绪", colors)
                    }
                }
            }
            if (speedHighlighted) {
                Text(speedLabel, color = colors.accent, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
            val mainAction = onRestore ?: onDirectory ?: onSetGlobalDefault ?: onClick
            val mainLabel = when {
                onRestore != null -> "恢复使用"
                onDirectory != null -> "音色目录"
                onSetGlobalDefault != null -> "设为全局默认"
                else -> "选择"
            }
            val otherActions = buildList<Pair<String, () -> Unit>> {
                onSpeed?.let { add(speedLabel to it) }
                onLogin?.let { add("登录" to it) }
                onConfig?.let { add("参数配置" to it) }
                onTest?.let { add("诊断" to it) }
                onRefreshSpeakers?.let { add("刷新音色" to it) }
                onEdit?.let { add("编辑" to it) }
                onExport?.let { add("导出" to it) }
                if (onDirectory != null && onSetGlobalDefault != null) add("设为全局默认" to onSetGlobalDefault)
            }
            var menuExpanded by remember(group.key) { mutableStateOf(false) }
            if (mainAction != null || onPreview != null || otherActions.isNotEmpty() || onArchive != null || onDelete != null) {
                FlowRow(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    mainAction?.let {
                        AudioCompactAction(mainLabel, colors.toAudioPalette(), emphasized = selected || retestPassed, onClick = it)
                    }
                    onPreview?.let {
                        AudioCompactAction(previewActionLabel, colors.toAudioPalette(), emphasized = isPreviewing, onClick = it)
                    }
                    if (otherActions.isNotEmpty() || onArchive != null || onDelete != null) {
                        Box {
                            TextButton(onClick = { menuExpanded = true }) { Text("更多", color = colors.subText) }
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                otherActions.forEach { (label, action) ->
                                    DropdownMenuItem(text = { Text(label) }, onClick = { menuExpanded = false; action() })
                                }
                                if (otherActions.isNotEmpty() && (onArchive != null || onDelete != null)) HorizontalDivider()
                                onArchive?.let { action ->
                                    DropdownMenuItem(text = { Text("移入失效归档", color = colors.danger) },
                                        onClick = { menuExpanded = false; action() })
                                }
                                onDelete?.let { action ->
                                    DropdownMenuItem(text = { Text("删除", color = colors.danger) },
                                        onClick = { menuExpanded = false; action() })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatShortTime(millis: Long): String {
    if (millis <= 0L) return ""
    return runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("")
}

@Composable
private fun InfoPill(text: String, colors: SpeakEngineColors) {
    Surface(
        color = colors.page,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Text(text, color = colors.subText, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

private fun SpeakEngineColors.toAudioPalette() = LegadoMiuixPalette(
    accent = accent, surface = page, surfaceVariant = card, primaryText = text, secondaryText = subText,
    danger = danger, onAccent = if (ColorUtils.prefersDarkForeground(accent.toArgb())) Color.Black else Color.White
)

private data class SpeakEngineColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberSpeakEngineColors(): SpeakEngineColors {
    val colors = rememberReadableFullPageSettingPalette()
    return SpeakEngineColors(
        page = colors.page, card = Color(colors.row),
        text = colors.primaryText, subText = colors.secondaryText,
        stroke = colors.divider, accent = colors.accent, danger = colors.danger
    )
}
