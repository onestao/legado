package io.legado.app.ui.book.read.config

import io.legado.app.ui.widget.compose.setLegadoContent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.speech.HttpTtsArchiveRecord
import io.legado.app.help.readaloud.speech.HttpTtsCustomGroup
import io.legado.app.help.readaloud.speech.HttpTtsProbeRecord
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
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
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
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
class SpeakEngineDialog : BaseDialogFragment(0), SpeakEngineDialogActions {

    private val viewModel: SpeakEngineViewModel by viewModels()
    private val ttsUrlKey = "ttsUrlKey"
    private val callBack: CallBack? get() = parentFragment as? CallBack
    private val entryMode: String
        get() = arguments?.getString(ARG_ENTRY_MODE) ?: ENTRY_READER
    private val isGlobalEntry: Boolean
        get() = entryMode == ENTRY_MY_GLOBAL

    private var ttsEngine by mutableStateOf<String?>(null)
    private var httpTtsList by mutableStateOf<List<HttpTTS>>(emptyList())
    private var pluginEngines by mutableStateOf<List<TtsVoicePackEngine>>(emptyList())
    private var pluginSpeakers by mutableStateOf<List<TtsVoicePackSpeaker>>(emptyList())
    private var pickerGroupKey by mutableStateOf<String?>(null)
    private var pendingBatchExport: List<HttpTTS>? = null
    private var pendingConfigEngineCode by mutableStateOf<String?>(null)
    private var lastLoginHttpTtsId: Long? = null

    private val importDocResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri -> showDialogFragment(ImportHttpTtsDialog(uri.toString())) }
    }

    private val importVoicePackResult = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val context = requireContext().applicationContext
        lifecycleScope.launch {
            try {
                val summary = withContext(IO) {
                    TtsVoicePackRepository.importFromUris(context, uris)
                }
                val baseMsg = "已导入 ${summary.engineCount} 个引擎、${summary.speakerCount} 个发言人（${summary.importerName}）"
                val warnMsg = if (summary.packWarnings.isNotEmpty()) {
                    "\n提示：${summary.packWarnings.joinToString("；")}"
                } else {
                    ""
                }
                toastOnUi(baseMsg + warnMsg)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (e: Throwable) {
                AppLog.put("导入语音包失败: ${e.localizedMessage}", e)
                toastOnUi("导入语音包失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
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

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.9f)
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
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setLegadoContent {
                SpeakEngineScreen(
                    isGlobalEntry = isGlobalEntry,
                    hasBookOverride = !ReadBook.book?.getTtsEngine().isNullOrBlank(),
                    ttsEngine = ttsEngine,
                    httpTtsList = httpTtsList,
                    pluginEngines = pluginEngines,
                    pluginSpeakers = pluginSpeakers,
                    pickerGroupKey = pickerGroupKey,
                    pendingConfigEngineCode = pendingConfigEngineCode,
                    onConsumePendingConfig = { pendingConfigEngineCode = null },
                    actions = this@SpeakEngineDialog
                )
            }
        }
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
        pickerGroupKey = group.key
    }

    override fun closeSpeakerPicker() {
        pickerGroupKey = null
    }

    override fun selectRoute(route: SpeechRoute) {
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            if (TtsPluginManager.isEngineManuallyDisabled(route.engineValue)) {
                toastOnUi("该引擎已在插件管理中停用，请先重新开启")
                return
            }
            if (TtsPluginManager.findProvider(route.engineValue) == null) {
                toastOnUi("该语音包对应的插件未安装或未启用，请先在「插件管理」中启用")
            } else if (TtsPluginManager.missingRequiredConfigFields(route.engineValue).isNotEmpty()) {
                toastOnUi("请先完成该引擎的必填参数配置")
                pendingConfigEngineCode = route.engineValue
                pickerGroupKey = null
                return
            }
        }
        if (route.engineType == SpeechRoute.ENGINE_HTTP) {
            val id = route.engineValue.toLongOrNull()
            if (id != null && TtsEngineMetadataStore.isHttpArchived(id)) {
                toastOnUi("该音源已在失效归档中，请先恢复使用")
                return
            }
        }
        val json = route.toJson()
        ttsEngine = json
        pickerGroupKey = null
        if (isGlobalEntry) {
            // Only update global default; never clear an open book's override and never start playback.
            AppConfig.ttsEngine = json
            ReadAloud.refreshReadAloudClass()
            if (ReadBook.book?.getTtsEngine().isNullOrBlank()) {
                notifyReadAloudEngineChanged()
            }
            toastOnUi("已设为全局默认引擎")
        } else {
            ReadBook.book?.setTtsEngine(null)
            AppConfig.ttsEngine = json
            callBack?.upSpeakEngineSummary()
            notifyReadAloudEngineChanged()
        }
        if (route.engineType == SpeechRoute.ENGINE_HTTP) {
            route.engineValue.toLongOrNull()
                ?.let { appDb.httpTTSDao.get(it) }
                ?.takeIf { !it.loginUrl.isNullOrBlank() && it.getLoginInfo().isNullOrBlank() }
                ?.let { loginKey ->
                    lastLoginHttpTtsId = loginKey.id
                    startActivity<SourceLoginActivity> {
                        putExtra("type", "httpTts")
                        putExtra("key", loginKey.id.toString())
                    }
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
        onDone: (Boolean) -> Unit
    ) {
        lifecycleScope.launch {
            val result = withContext(IO) {
                TtsEngineMetadataStore.moveHttpSourcesToNewGroup(
                    expectedSources = engines,
                    rawName = rawName,
                    lookup = appDb.httpTTSDao::get
                )
            }
            result.onSuccess { group ->
                toastOnUi("已新建「${group.name}」并移入 ${engines.size} 个音源")
                onDone(true)
            }.onFailure { err ->
                toastOnUi(err.message ?: "新建分组失败")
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

    override fun importVoicePack() {
        importVoicePackResult.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
    }

    override fun openPluginManager() {
        showDialogFragment(TtsPluginManageDialogFragment())
    }

    override fun openSpeakerManager() {
        startActivity<SpeakerGroupManageActivity>()
    }

    override fun onPluginConfigSaved() {
        callBack?.upSpeakEngineSummary()
        notifyReadAloudEngineChanged()
    }

    override fun diagnosePlugin(engineCode: String, engineName: String) {
        lifecycleScope.launch {
            val health = TtsPluginManager.checkEngineHealth(engineCode)
            val msg = buildString {
                append(if (health.ok) "诊断通过：$engineName · " else "诊断失败：$engineName · ")
                append(health.message)
                if (health.latencyMs >= 0L) append(" (${health.latencyMs}ms)")
            }
            toastOnUi(msg)
        }
    }

    override fun refreshPluginSpeakers(engineCode: String, engineName: String) {
        lifecycleScope.launch {
            runCatching {
                TtsPluginManager.refreshDynamicSpeakers(engineCode)
            }.onSuccess { count ->
                toastOnUi("已刷新「$engineName」$count 个音色")
            }.onFailure { err ->
                toastOnUi("刷新音色失败：${err.message ?: err.javaClass.simpleName}")
            }
        }
    }

    override fun deletePluginPack(engineCode: String, engineName: String) {
        showComposeConfirmDialog(
            title = "删除语音包",
            message = "确定删除「$engineName」及其发音人数据吗？已引用该引擎的角色/书籍将被重置。",
            positiveText = "确认删除",
            negativeText = getString(R.string.cancel),
            onPositive = {
                val context = requireContext().applicationContext
                lifecycleScope.launch {
                    withContext(IO) {
                        TtsVoicePackRepository.deletePack(engineCode, context)
                    }
                    notifyReadAloudEngineChanged()
                    toastOnUi("已删除语音包：$engineName")
                }
            }
        )
    }

    override fun importOnline() {
        val aCache = ACache.get(cacheDir = false)
        val cacheUrls = aCache.getAsString(ttsUrlKey)
            ?.splitNotBlank(",")
            ?.toMutableList()
            ?: mutableListOf()
        alert(R.string.import_on_line) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url"
                editView.setFilterValues(cacheUrls)
                editView.delCallBack = {
                    cacheUrls.remove(it)
                    aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
                }
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let { url ->
                    if (url.isAbsUrl() && !cacheUrls.contains(url)) {
                        cacheUrls.add(0, url)
                        aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
                    }
                    showDialogFragment(ImportHttpTtsDialog(url))
                }
            }
        }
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
            notifyReadAloudEngineChanged()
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
        dismissAllowingStateLoss()
    }

    interface CallBack {
        fun upSpeakEngineSummary()
    }

    companion object {
        const val ARG_ENTRY_MODE = "entryMode"
        const val ENTRY_READER = "reader"
        const val ENTRY_MY_GLOBAL = "my_global"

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
        onDone: (Boolean) -> Unit
    )
    fun archiveHttpTts(engines: List<HttpTTS>, onDone: (Boolean) -> Unit)
    fun restoreArchivedHttpTts(httpTTS: HttpTTS)
    fun login(group: SpeechVoiceEngineGroup)
    fun importDefault()
    fun importLocal()
    fun importVoicePack()
    fun openPluginManager()
    fun openSpeakerManager()
    fun onPluginConfigSaved()
    fun diagnosePlugin(engineCode: String, engineName: String)
    fun refreshPluginSpeakers(engineCode: String, engineName: String)
    fun importOnline()
    fun deletePluginPack(engineCode: String, engineName: String)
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
    hasBookOverride: Boolean,
    ttsEngine: String?,
    httpTtsList: List<HttpTTS>,
    pluginEngines: List<TtsVoicePackEngine>,
    pluginSpeakers: List<TtsVoicePackSpeaker>,
    pickerGroupKey: String?,
    pendingConfigEngineCode: String?,
    onConsumePendingConfig: () -> Unit,
    actions: SpeakEngineDialogActions
) {
    val context = LocalContext.current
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
    var configTargetGroup by remember { mutableStateOf<SpeechVoiceEngineGroup?>(null) }
    var query by remember { mutableStateOf("") }
    var batchMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    var viewTab by remember { mutableIntStateOf(0) } // 0 = 全部可用, 1 = 失效归档
    var httpGroupFilter by remember { mutableStateOf(HTTP_FILTER_ALL) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var showMoveGroupDialog by remember { mutableStateOf(false) }
    var showManageGroupsDialog by remember { mutableStateOf(false) }
    var speedTarget by remember { mutableStateOf<VoiceSpeedTarget?>(null) }

    // Single active preview slot with generation counter to prevent stale callbacks.
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewGroupKey by remember { mutableStateOf<String?>(null) }
    var previewPhase by remember { mutableStateOf<VoiceSamplePlayer.PreviewPhase?>(null) }
    var previewSpeakerLabel by remember { mutableStateOf("") }
    var previewGeneration by remember { mutableIntStateOf(0) }
    var archiveRetestSuccessIds by remember { mutableStateOf(emptySet<Long>()) }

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
    val pluginPackCodes = remember(pluginEngines) { pluginEngines.map { it.engineCode.lowercase() }.toSet() }

    LaunchedEffect(pendingConfigEngineCode, activeGroups) {
        val code = pendingConfigEngineCode ?: return@LaunchedEffect
        activeGroups.firstOrNull {
            it.engineType == SpeechRoute.ENGINE_PLUGIN && it.engineValue.equals(code, ignoreCase = true)
        }?.let { target ->
            configTargetGroup = target
        }
        onConsumePendingConfig()
    }

    val shownGroups = remember(activeGroups, archivedGroups, viewTab, query, batchMode, httpGroupFilter, groupMembership, validCustomGroupIds) {
        val base = if (viewTab == 1) archivedGroups else activeGroups
        base.filter { group ->
            if (viewTab == 0 && batchMode && group.engineType != SpeechRoute.ENGINE_HTTP) return@filter false
            if (viewTab == 0 && httpGroupFilter != HTTP_FILTER_ALL) {
                if (group.engineType != SpeechRoute.ENGINE_HTTP) return@filter false
                val id = group.loginKey.toLongOrNull() ?: return@filter false
                val memberGroupId = groupMembership[id]?.takeIf { it in validCustomGroupIds }
                val matchesFilter = when (httpGroupFilter) {
                    HTTP_FILTER_UNGROUPED -> memberGroupId == null
                    else -> memberGroupId == httpGroupFilter
                }
                if (!matchesFilter) return@filter false
            }
            group.matchesEngineSearch(query)
        }
    }
    val shownIds = remember(shownGroups, httpById, archivedRecords, viewTab) {
        if (viewTab != 0) emptySet()
        else shownGroups.mapNotNull { group ->
            group.loginKey.toLongOrNull()?.takeIf { it in httpById && it !in archivedRecords }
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

    fun switchTab(nextTab: Int) {
        if (viewTab != nextTab) {
            previewGeneration++
            previewJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
            previewGroupKey = null
            previewPhase = null
            selectedIds = emptySet()
            batchMode = false
            viewTab = nextTab
        }
    }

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
        val httpId = group.loginKey.toLongOrNull()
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
                if (previewGeneration == generation && isArchivedRow && httpId != null) {
                    archiveRetestSuccessIds = archiveRetestSuccessIds + httpId
                }
            } catch (_: TimeoutCancellationException) {
                if (previewGeneration == generation) {
                    context.toastOnUi("试听超时，未切换其他音色")
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (e: Throwable) {
                if (previewGeneration == generation) {
                    if (isArchivedRow && httpId != null) {
                        archiveRetestSuccessIds = archiveRetestSuccessIds - httpId
                    }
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

    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.page,
            shape = RoundedCornerShape(context.composePanelRadius())
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isGlobalEntry) "朗读引擎管理" else "朗读引擎",
                        color = colors.text,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = actions::close) { Text("关闭", color = colors.subText) }
                }
                Text(
                    text = headerSummary,
                    color = colors.subText,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )

                // Active / Archived switcher (always reachable)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .background(colors.card, RoundedCornerShape(context.composeActionRadius()))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    EngineTabPill(
                        text = "可用引擎 (${activeGroups.size})",
                        selected = viewTab == 0,
                        colors = colors,
                        modifier = Modifier.weight(1f),
                        onClick = { switchTab(0) }
                    )
                    EngineTabPill(
                        text = "失效归档 (${archivedHttpList.size})",
                        selected = viewTab == 1,
                        colors = colors,
                        modifier = Modifier.weight(1f),
                        onClick = { switchTab(1) }
                    )
                }

                if (viewTab == 0 && !batchMode) {
                    EngineTopActions(
                        colors = colors,
                        onAdd = actions::addHttpTts,
                        onImport = { importDialogVisible = true },
                        onPlugins = actions::openPluginManager,
                        onSpeakers = actions::openSpeakerManager,
                        onBatch = { batchMode = true },
                        onExportAll = actions::exportAll,
                        onClearCache = actions::clearCache,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }

                // Search + vertical dropdown HTTP custom group filter
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(if (viewTab == 1) "搜索归档音源" else "搜索引擎、音色或音色 ID") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (viewTab == 0) {
                        Box {
                            Surface(
                                onClick = { filterMenuExpanded = true },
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
                                    text = { Text("管理自定义分组…", color = colors.accent) },
                                    onClick = {
                                        filterMenuExpanded = false
                                        showManageGroupsDialog = true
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val allVisibleSelected = shownIds.isNotEmpty() && selectedIds.containsAll(shownIds)
                        TextButton(
                            onClick = {
                                selectedIds = if (allVisibleSelected) selectedIds - shownIds else selectedIds + shownIds
                            },
                            enabled = shownIds.isNotEmpty()
                        ) { Text(if (allVisibleSelected) "取消选择当前结果" else "全选当前结果") }
                        TextButton(onClick = { selectedIds = emptySet() }, enabled = chosen.isNotEmpty()) {
                            Text("取消全选")
                        }
                        TextButton(
                            onClick = { showMoveGroupDialog = true },
                            enabled = chosen.isNotEmpty()
                        ) { Text("移至分组", color = if (chosen.isNotEmpty()) colors.accent else colors.subText) }
                        TextButton(
                            onClick = {
                                actions.archiveHttpTts(chosen) { ok ->
                                    if (ok) selectedIds = selectedIds - chosen.map { it.id }.toSet()
                                }
                            },
                            enabled = chosen.isNotEmpty()
                        ) { Text("移入归档", color = if (chosen.isNotEmpty()) colors.danger else colors.subText) }
                        TextButton(onClick = { actions.exportHttpTtsBatch(chosen) }, enabled = chosen.isNotEmpty()) {
                            Text("导出选中")
                        }
                        TextButton(onClick = { actions.deleteHttpTtsBatch(chosen) }, enabled = chosen.isNotEmpty()) {
                            Text("删除选中", color = if (chosen.isNotEmpty()) colors.danger else colors.subText)
                        }
                        TextButton(onClick = { batchMode = false; selectedIds = emptySet() }) { Text("退出批量") }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (shownGroups.isEmpty()) item {
                        Text(
                            when {
                                viewTab == 1 && query.isBlank() -> "暂无失效归档音源"
                                query.isNotBlank() -> "没有匹配的朗读引擎"
                                else -> "当前筛选下没有可管理的引擎"
                            },
                            color = colors.subText,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    items(shownGroups, key = { it.key }) { group ->
                        val httpTts = group.loginKey.toLongOrNull()?.let { httpById[it] }
                        val isHttp = group.engineType == SpeechRoute.ENGINE_HTTP && httpTts != null
                        val isPlugin = group.engineType == SpeechRoute.ENGINE_PLUGIN
                        val isArchivedRow = viewTab == 1 && httpTts != null
                        val pluginProvider = remember(isPlugin, group.engineValue, pluginCatalogVersion) {
                            if (isPlugin) TtsPluginManager.findProvider(group.engineValue) else null
                        }
                        val pluginConfigFields = remember(isPlugin, group.engineValue, pluginCatalogVersion) {
                            if (isPlugin) TtsPluginManager.effectiveConfigFields(group.engineValue) else emptyList()
                        }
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
                            (httpTts.id in archiveRetestSuccessIds ||
                                (probeRecord != null && !probeRecord.stale && probeRecord.status == HttpTtsProbeStatus.AVAILABLE))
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
                            customGroupName = if (!isArchivedRow) customGroupName else null,
                            probeRecord = probeRecord,
                            archiveRecord = archiveRecord,
                            isPreviewing = isPreviewingThis,
                            previewPhase = if (isPreviewingThis) previewPhase else null,
                            previewSpeakerLabel = if (isPreviewingThis) previewSpeakerLabel else "",
                            retestPassed = retestPassed,
                            speedLabel = if (hasCustomSpeed) "语速 ${SpeechSpeedManager.formatMultiplier(speedRes.effectiveMultiplier)}" else "语速",
                            speedHighlighted = hasCustomSpeed,
                            onClick = when {
                                batchMode -> null
                                isArchivedRow -> null
                                else -> ({ actions.openSpeakerPicker(group) })
                            },
                            batchChecked = if (batchMode && !isArchivedRow) httpTts?.id?.let { it in selectedIds } else null,
                            onBatchToggle = if (batchMode && !isArchivedRow) httpTts?.let { tts -> { toggleId(tts.id) } } else null,
                            onSetGlobalDefault = if (isGlobalEntry && !batchMode && !isArchivedRow && !hasExplicitSpeakers) {
                                { actions.selectRoute(group.options.first().toRoute()) }
                            } else null,
                            onPreview = if (!batchMode && isHttp) {
                                { startOrStopPreview(group, isArchivedRow) }
                            } else null,
                            previewActionLabel = when {
                                isPreviewingThis -> "停止"
                                isArchivedRow -> "复测"
                                probeFailed -> "重试"
                                else -> "试听"
                            },
                            onArchive = if (!batchMode && probeFailed && httpTts != null) {
                                { actions.archiveHttpTts(listOf(httpTts)) {} }
                            } else null,
                            onRestore = if (!batchMode && isArchivedRow && httpTts != null) {
                                {
                                    archiveRetestSuccessIds = archiveRetestSuccessIds - httpTts.id
                                    actions.restoreArchivedHttpTts(httpTts)
                                }
                            } else null,
                            onSpeed = if (!batchMode && !isArchivedRow) {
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
                            onDirectory = if (!batchMode && !isArchivedRow && hasExplicitSpeakers) {
                                { actions.openSpeakerPicker(group) }
                            } else null,
                            onLogin = if (!batchMode && !group.loginUrl.isNullOrBlank()) {
                                { actions.login(group) }
                            } else null,
                            onConfig = if (!batchMode && pluginConfigFields.isNotEmpty()) {
                                { configTargetGroup = group }
                            } else null,
                            onTest = if (!batchMode && pluginProvider != null) {
                                { actions.diagnosePlugin(group.engineValue, group.title) }
                            } else null,
                            onRefreshSpeakers = if (!batchMode && pluginProvider is TtsDynamicSpeakerProvider) {
                                { actions.refreshPluginSpeakers(group.engineValue, group.title) }
                            } else null,
                            onEdit = httpTts?.takeUnless { batchMode }?.let { { actions.editHttpTts(it.id) } },
                            onExport = httpTts?.takeUnless { batchMode || isArchivedRow }?.let { { actions.exportHttpTts(it) } },
                            onDelete = when {
                                batchMode -> null
                                httpTts != null -> { { actions.deleteHttpTts(httpTts) } }
                                isPlugin && group.engineValue.lowercase() in pluginPackCodes -> {
                                    { actions.deletePluginPack(group.engineValue, group.title) }
                                }
                                else -> null
                            }
                        )
                    }
                }
            }

            pickerGroupKey?.let { key ->
                SpeechVoiceRoutePickerDialog(
                    title = if (isGlobalEntry) "选择全局默认音色" else "选择发言人",
                    groups = activeGroups,
                    currentRoute = currentRoute,
                    initialGroupKey = key,
                    selectActionLabel = if (isGlobalEntry) "设为全局默认" else "选择",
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
                    onVoicePack = {
                        importDialogVisible = false
                        actions.importVoicePack()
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
                    onDismiss = { speedTarget = null }
                )
            }

            configTargetGroup?.let { group ->
                val fields: List<TtsRichConfigField> = remember(group.engineValue, pluginCatalogVersion) {
                    TtsPluginManager.effectiveConfigFields(group.engineValue)
                }
                if (fields.isNotEmpty()) {
                    TtsPluginEngineConfigDialog(
                        engineCode = group.engineValue,
                        engineTitle = group.title,
                        fields = fields,
                        onDismiss = { configTargetGroup = null },
                        onSaved = {
                            configTargetGroup = null
                            actions.onPluginConfigSaved()
                            context.toastOnUi("已保存引擎配置")
                        }
                    )
                } else {
                    configTargetGroup = null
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
                        "管理 HTTP 自定义分组",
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
            includeDisabled = true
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
private fun EngineTabPill(
    text: String,
    selected: Boolean,
    colors: SpeakEngineColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(32.dp),
        color = if (selected) colors.accent else Color.Transparent,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius())
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                color = if (selected) Color.White else colors.subText,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EngineTopActions(
    colors: SpeakEngineColors,
    onAdd: () -> Unit,
    onImport: () -> Unit,
    onPlugins: () -> Unit,
    onSpeakers: () -> Unit,
    onBatch: () -> Unit,
    onExportAll: () -> Unit,
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SmallEngineAction("新增", onAdd, colors)
        SmallEngineAction("导入", onImport, colors)
        SmallEngineAction("插件管理", onPlugins, colors)
        SmallEngineAction("发言人管理", onSpeakers, colors)
        SmallEngineAction("批量管理", onBatch, colors)
        SmallEngineAction("导出全部", onExportAll, colors)
        SmallEngineAction("清缓存", onClearCache, colors)
    }
}

@Composable
private fun ImportChoiceDialog(
    colors: SpeakEngineColors,
    onDismiss: () -> Unit,
    onDefault: () -> Unit,
    onLocal: () -> Unit,
    onVoicePack: () -> Unit,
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
                ImportChoiceRow("导入语音包 (.zip)", "导入 MultiTTS 在线/离线语音包或插件语音包", colors, onVoicePack)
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
    Surface(
        modifier = Modifier.fillMaxWidth().then(
            onClick?.let { Modifier.clickable(onClick = it) } ?: Modifier
        ),
        color = if (selected) colors.accent.copy(alpha = 0.15f) else colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(
            1.dp,
            when {
                selected -> colors.accent
                retestPassed -> colors.accent.copy(alpha = 0.65f)
                else -> colors.stroke
            }
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (batchChecked != null && onBatchToggle != null) {
                    Checkbox(
                        checked = batchChecked,
                        onCheckedChange = { onBatchToggle() },
                        modifier = Modifier.semantics { contentDescription = "选择 ${group.title}" }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(group.title, color = colors.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(group.subtitle, color = colors.subText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            if (onSetGlobalDefault != null || onPreview != null || onArchive != null || onRestore != null ||
                onSpeed != null || onDirectory != null || onLogin != null || onConfig != null ||
                onTest != null || onRefreshSpeakers != null || onEdit != null || onExport != null || onDelete != null
            ) {
                FlowRow(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    onPreview?.let { InlineEngineAction(previewActionLabel, colors.accent, it) }
                    onRestore?.let {
                        InlineEngineAction(
                            "恢复使用",
                            if (retestPassed) colors.accent else colors.text,
                            it
                        )
                    }
                    onArchive?.let { InlineEngineAction("移入失效归档", colors.danger, it) }
                    onSetGlobalDefault?.let { InlineEngineAction("设为全局默认", colors.accent, it) }
                    onSpeed?.let { InlineEngineAction(speedLabel, if (speedHighlighted) colors.accent else colors.subText, it) }
                    onDirectory?.let { InlineEngineAction("音色目录", colors.accent, it) }
                    onLogin?.let { InlineEngineAction("登录", colors.accent, it) }
                    onConfig?.let { InlineEngineAction("参数配置", colors.accent, it) }
                    onTest?.let { InlineEngineAction("诊断", colors.accent, it) }
                    onRefreshSpeakers?.let { InlineEngineAction("刷新音色", colors.accent, it) }
                    onEdit?.let { InlineEngineAction("编辑", colors.accent, it) }
                    onExport?.let { InlineEngineAction("导出", colors.accent, it) }
                    onDelete?.let { InlineEngineAction("删除", colors.danger, it) }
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

@Composable
private fun InlineEngineAction(text: String, color: Color, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.height(32.dp)) {
        Text(text, color = color, fontSize = 12.sp)
    }
}

@Composable
private fun SmallEngineAction(text: String, onClick: () -> Unit, colors: SpeakEngineColors) {
    Surface(
        modifier = Modifier.height(34.dp).clickable(onClick = onClick),
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(text, color = colors.text, fontSize = 12.sp)
        }
    }
}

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
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val accent = context.accentColor
    val page = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt())
    val card = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt())
    val text = Color(context.primaryTextColor)
    val subText = Color(context.secondaryTextColor)
    val stroke = Color(if (night) 0x26ffffff else 0x18000000)
    return SpeakEngineColors(
        page = page,
        card = card,
        text = text,
        subText = subText,
        stroke = stroke,
        accent = Color(accent),
        danger = Color(ColorUtils.blendColors(0xffff4444.toInt(), accent, 0.08f))
    )
}
