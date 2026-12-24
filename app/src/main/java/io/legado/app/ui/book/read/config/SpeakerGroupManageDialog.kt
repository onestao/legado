package io.legado.app.ui.book.read.config

import io.legado.app.help.readaloud.speech.SpeechSelection

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.platform.LocalDensity
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.base.BaseActivity
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.SpeakerCastingGender
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.help.readaloud.speech.toSpeechRoute
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.util.concurrent.Callable

private const val PICKER_HTTP_ALL = "__ALL__"
private const val PICKER_HTTP_UNGROUPED = "__UNGROUPED__"
private const val GROUP_MEMBER_PAGE_INITIAL = 16
private const val GROUP_MEMBER_PAGE_STEP = 24

internal fun validateAndDeduplicateSpeakerSelection(
    selectedOptions: List<SpeechVoiceOption>,
    availableKeys: Set<String>
): Result<List<SpeechVoiceOption>> {
    val deduped = selectedOptions.distinctBy { SpeechVoiceGroupRepository.optionKey(it) }
    if (deduped.isEmpty()) {
        return Result.failure(IllegalStateException("请先选择发言人"))
    }
    val missing = deduped.filterNot { SpeechVoiceGroupRepository.optionKey(it) in availableKeys }
    if (missing.isNotEmpty()) {
        return Result.failure(
            IllegalStateException("有 ${missing.size} 个所选发言人所属引擎已停用、归档或失效，未添加，请刷新后重试")
        )
    }
    return Result.success(deduped)
}

private fun saveSpeakerGroupInternal(
    group: ReadAloudSpeakerGroup?,
    name: String,
    enabled: Boolean,
    castingGender: String
): Result<Long> {
    val value = name.trim()
    if (value.isBlank()) {
        return Result.failure(IllegalArgumentException("分组名称不能为空"))
    }
    val now = System.currentTimeMillis()
    val saved = (group ?: ReadAloudSpeakerGroup()).copy(
        name = value,
        enabled = if (SpeechVoiceGroupRepository.isInvalidGroupName(value)) false else enabled,
        castingGender = castingGender,
        sortOrder = group?.sortOrder ?: ((appDb.readAloudSpeakerGroupDao.maxGroupOrder() ?: -1) + 1),
        createdAt = group?.createdAt?.takeIf { it > 0L } ?: now,
        updatedAt = now
    )
    val id = if (saved.id > 0L) {
        appDb.readAloudSpeakerGroupDao.updateGroup(saved)
        saved.id
    } else {
        val insertedId = appDb.readAloudSpeakerGroupDao.insertGroup(saved)
        // Newly created groups automatically expand for immediate member addition.
        if (insertedId > 0L) {
            TtsEngineMetadataStore.setSpeakerGroupExpanded(insertedId, true)
        }
        insertedId
    }
    ReadAloudConfigChangeNotifier.notifySpeech()
    return Result.success(id)
}

private fun deleteSpeakerGroupInternal(group: ReadAloudSpeakerGroup) {
    appDb.readAloudSpeakerGroupDao.deleteItemsByGroup(group.id)
    appDb.readAloudSpeakerGroupDao.deleteGroup(group.id)
    TtsEngineMetadataStore.onSpeakerGroupDeleted(group.id)
    ReadAloudConfigChangeNotifier.notifySpeech()
}

private fun addSpeakersToGroupValidatedInternal(
    context: Context,
    group: ReadAloudSpeakerGroup,
    options: List<SpeechVoiceOption>
): Result<Int> {
    return runCatching {
        val liveCatalog = SpeechVoiceCatalogRepository.allGroups(
            context = context,
            httpTtsList = appDb.httpTTSDao.all,
            includeSystem = true,
            includeArchived = false,
            includeDisabledPlugins = false
        )
        val liveByKey = liveCatalog
            .flatMap { it.options }
            .associateBy { SpeechVoiceGroupRepository.optionKey(it) }
        val validated = validateAndDeduplicateSpeakerSelection(options, liveByKey.keys).getOrThrow()
        val gates = validated.map { picked ->
            SpeechSelection.prepareCatalogMemberWrite(liveByKey.getValue(SpeechVoiceGroupRepository.optionKey(picked)).toRoute())
        }
        val addedCount = appDb.runInTransaction(Callable {
            val dao = appDb.readAloudSpeakerGroupDao
            require(dao.groups().any { it.id == group.id && !SpeechVoiceGroupRepository.isInvalidGroup(it) }) {
                "目标发言人分组已不存在"
            }
            gates.forEach { it() }
            val now = System.currentTimeMillis()
            val existingKeys = dao.itemsByGroup(group.id)
                .map { SpeechVoiceGroupRepository.itemKey(it) }
                .toMutableSet()
            var sortOrder = (dao.maxItemOrder(group.id) ?: -1) + 1
            val newItems = validated.mapNotNull { picked ->
                val key = SpeechVoiceGroupRepository.optionKey(picked)
                val liveOption = liveByKey[key] ?: return@mapNotNull null
                if (!existingKeys.add(key)) {
                    null
                } else {
                    SpeechVoiceGroupRepository.itemFromOption(group.id, liveOption, sortOrder++, now)
                }
            }
            if (newItems.isNotEmpty()) {
                dao.insertItems(newItems)
            }
            newItems.size
        })
        if (addedCount > 0) {
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
        addedCount
    }
}

class SpeakerGroupManageActivity : BaseActivity<ViewBinding>(
    fullScreen = false,
    imageBg = false
), SpeakerGroupManageActions {

    private lateinit var composeView: ComposeView
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this)
        object : ViewBinding {
            override fun getRoot(): View = composeView
        }
    }

    private var groups by mutableStateOf<List<ReadAloudSpeakerGroup>>(emptyList())
    private var items by mutableStateOf<List<ReadAloudSpeakerGroupItem>>(emptyList())
    private var httpTtsList by mutableStateOf<List<HttpTTS>>(emptyList())
    private var editorTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var editingNew by mutableStateOf(false)
    private var pickerTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var deleteTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var submitting by mutableStateOf(false)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            SpeakerGroupManageScreen(
                groups = groups,
                speakerItems = items,
                httpTtsList = httpTtsList,
                editorTarget = editorTarget,
                editingNew = editingNew,
                pickerTarget = pickerTarget,
                deleteTarget = deleteTarget,
                submitting = submitting,
                actions = this@SpeakerGroupManageActivity
            )
        }
        lifecycleScope.launch {
            combine(
                appDb.readAloudSpeakerGroupDao.flowGroups(),
                appDb.readAloudSpeakerGroupDao.flowItems(),
                appDb.httpTTSDao.flowAll()
            ) { groupList, itemList, ttsList ->
                Triple(groupList, itemList, ttsList)
            }
                .catch { toastOnUi(it.localizedMessage ?: "读取发言人分组失败") }
                .flowOn(IO)
                .collect { (groupList, itemList, ttsList) ->
                    groups = groupList
                    items = itemList
                    httpTtsList = ttsList
                }
        }
    }

    override fun openNewGroupEditor() {
        editingNew = true
        editorTarget = null
    }

    override fun openGroupEditor(group: ReadAloudSpeakerGroup) {
        editingNew = false
        editorTarget = group
    }

    override fun closeGroupEditor() {
        editingNew = false
        editorTarget = null
    }

    override fun saveGroup(group: ReadAloudSpeakerGroup?, name: String, enabled: Boolean, castingGender: String) {
        if (submitting) return
        if (name.trim().isBlank()) {
            toastOnUi("分组名称不能为空")
            return
        }
        submitting = true
        lifecycleScope.launch(IO) {
            val result = saveSpeakerGroupInternal(group, name, enabled, castingGender)
            launch(Dispatchers.Main) {
                submitting = false
                result.onSuccess { closeGroupEditor() }
                    .onFailure { toastOnUi(it.message ?: "保存分组失败") }
            }
        }
    }

    override fun toggleGroup(group: ReadAloudSpeakerGroup) {
        if (SpeechVoiceGroupRepository.isInvalidGroup(group)) return
        lifecycleScope.launch(IO) {
            appDb.readAloudSpeakerGroupDao.updateGroup(
                group.copy(enabled = !group.enabled, updatedAt = System.currentTimeMillis())
            )
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
    }

    override fun requestDeleteGroup(group: ReadAloudSpeakerGroup) {
        deleteTarget = group
    }

    override fun closeDeleteGroup() {
        deleteTarget = null
    }

    override fun deleteGroup(group: ReadAloudSpeakerGroup) {
        lifecycleScope.launch(IO) {
            deleteSpeakerGroupInternal(group)
            launch(Dispatchers.Main) { closeDeleteGroup() }
        }
    }

    override fun openSpeakerPicker(group: ReadAloudSpeakerGroup) {
        pickerTarget = group
    }

    override fun closeSpeakerPicker() {
        pickerTarget = null
    }

    override fun addSpeakers(group: ReadAloudSpeakerGroup, options: List<SpeechVoiceOption>) {
        if (submitting) return
        if (options.isEmpty()) {
            toastOnUi("请先选择发言人")
            return
        }
        val appContext = applicationContext
        submitting = true
        lifecycleScope.launch(IO) {
            val result = addSpeakersToGroupValidatedInternal(appContext, group, options)
            launch(Dispatchers.Main) {
                submitting = false
                result.onSuccess { added ->
                    closeSpeakerPicker()
                    toastOnUi(if (added > 0) "已添加 $added 个发言人" else "所选发言人已在分组中")
                }.onFailure { err ->
                    toastOnUi(err.message ?: "添加发言人失败")
                }
            }
        }
    }

    override fun deleteItem(item: ReadAloudSpeakerGroupItem) {
        lifecycleScope.launch(IO) {
            appDb.readAloudSpeakerGroupDao.deleteItems(listOf(item.id))
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
    }

    override fun close() {
        finish()
    }
}

class SpeakerGroupManageDialog : BaseDialogFragment(0), SpeakerGroupManageActions {

    private var groups by mutableStateOf<List<ReadAloudSpeakerGroup>>(emptyList())
    private var items by mutableStateOf<List<ReadAloudSpeakerGroupItem>>(emptyList())
    private var httpTtsList by mutableStateOf<List<HttpTTS>>(emptyList())
    private var editorTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var editingNew by mutableStateOf(false)
    private var pickerTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var deleteTarget by mutableStateOf<ReadAloudSpeakerGroup?>(null)
    private var submitting by mutableStateOf(false)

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
                SpeakerGroupManageScreen(
                    groups = groups,
                    speakerItems = items,
                    httpTtsList = httpTtsList,
                    editorTarget = editorTarget,
                    editingNew = editingNew,
                    pickerTarget = pickerTarget,
                    deleteTarget = deleteTarget,
                submitting = submitting,
                    actions = this@SpeakerGroupManageDialog
                )
            }
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        lifecycleScope.launch {
            combine(
                appDb.readAloudSpeakerGroupDao.flowGroups(),
                appDb.readAloudSpeakerGroupDao.flowItems(),
                appDb.httpTTSDao.flowAll()
            ) { groupList, itemList, ttsList ->
                Triple(groupList, itemList, ttsList)
            }
                .catch { requireContext().toastOnUi(it.localizedMessage ?: "读取发言人分组失败") }
                .flowOn(IO)
                .collect { (groupList, itemList, ttsList) ->
                    groups = groupList
                    items = itemList
                    httpTtsList = ttsList
                }
        }
    }

    override fun openNewGroupEditor() {
        editingNew = true
        editorTarget = null
    }

    override fun openGroupEditor(group: ReadAloudSpeakerGroup) {
        editingNew = false
        editorTarget = group
    }

    override fun closeGroupEditor() {
        editingNew = false
        editorTarget = null
    }

    override fun saveGroup(group: ReadAloudSpeakerGroup?, name: String, enabled: Boolean, castingGender: String) {
        if (submitting) return
        if (name.trim().isBlank()) {
            requireContext().toastOnUi("分组名称不能为空")
            return
        }
        submitting = true
        lifecycleScope.launch(IO) {
            val result = saveSpeakerGroupInternal(group, name, enabled, castingGender)
            launch(Dispatchers.Main) {
                submitting = false
                result.onSuccess { closeGroupEditor() }
                    .onFailure { requireContext().toastOnUi(it.message ?: "保存分组失败") }
            }
        }
    }

    override fun toggleGroup(group: ReadAloudSpeakerGroup) {
        if (SpeechVoiceGroupRepository.isInvalidGroup(group)) return
        lifecycleScope.launch(IO) {
            appDb.readAloudSpeakerGroupDao.updateGroup(
                group.copy(enabled = !group.enabled, updatedAt = System.currentTimeMillis())
            )
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
    }

    override fun requestDeleteGroup(group: ReadAloudSpeakerGroup) {
        deleteTarget = group
    }

    override fun closeDeleteGroup() {
        deleteTarget = null
    }

    override fun deleteGroup(group: ReadAloudSpeakerGroup) {
        lifecycleScope.launch(IO) {
            deleteSpeakerGroupInternal(group)
            launch(Dispatchers.Main) { closeDeleteGroup() }
        }
    }

    override fun openSpeakerPicker(group: ReadAloudSpeakerGroup) {
        pickerTarget = group
    }

    override fun closeSpeakerPicker() {
        pickerTarget = null
    }

    override fun addSpeakers(group: ReadAloudSpeakerGroup, options: List<SpeechVoiceOption>) {
        if (submitting) return
        if (options.isEmpty()) {
            requireContext().toastOnUi("请先选择发言人")
            return
        }
        val appContext = requireContext().applicationContext
        submitting = true
        lifecycleScope.launch(IO) {
            val result = addSpeakersToGroupValidatedInternal(appContext, group, options)
            launch(Dispatchers.Main) {
                submitting = false
                result.onSuccess { added ->
                    closeSpeakerPicker()
                    requireContext().toastOnUi(if (added > 0) "已添加 $added 个发言人" else "所选发言人已在分组中")
                }.onFailure { err ->
                    requireContext().toastOnUi(err.message ?: "添加发言人失败")
                }
            }
        }
    }

    override fun deleteItem(item: ReadAloudSpeakerGroupItem) {
        lifecycleScope.launch(IO) {
            appDb.readAloudSpeakerGroupDao.deleteItems(listOf(item.id))
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
    }

    override fun close() {
        dismissAllowingStateLoss()
    }
}

private interface SpeakerGroupManageActions {
    fun openNewGroupEditor()
    fun openGroupEditor(group: ReadAloudSpeakerGroup)
    fun closeGroupEditor()
    fun saveGroup(group: ReadAloudSpeakerGroup?, name: String, enabled: Boolean, castingGender: String)
    fun toggleGroup(group: ReadAloudSpeakerGroup)
    fun requestDeleteGroup(group: ReadAloudSpeakerGroup)
    fun closeDeleteGroup()
    fun deleteGroup(group: ReadAloudSpeakerGroup)
    fun openSpeakerPicker(group: ReadAloudSpeakerGroup)
    fun closeSpeakerPicker()
    fun addSpeakers(group: ReadAloudSpeakerGroup, options: List<SpeechVoiceOption>)
    fun deleteItem(item: ReadAloudSpeakerGroupItem)
    fun close()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerGroupManageScreen(
    groups: List<ReadAloudSpeakerGroup>,
    speakerItems: List<ReadAloudSpeakerGroupItem>,
    httpTtsList: List<HttpTTS>,
    editorTarget: ReadAloudSpeakerGroup?,
    editingNew: Boolean,
    pickerTarget: ReadAloudSpeakerGroup?,
    deleteTarget: ReadAloudSpeakerGroup?,
    submitting: Boolean,
    actions: SpeakerGroupManageActions
) {
    LegadoComposeTheme {
    val colors = rememberSpeakerManageColors()
    val context = LocalContext.current
    val pluginCatalogVersion by TtsPluginManager.catalogVersion.collectAsState()
    val metadataVersion by TtsEngineMetadataStore.version.collectAsState()

    val engineGroups = remember(httpTtsList, pluginCatalogVersion, metadataVersion) {
        SpeechVoiceCatalogRepository.allGroups(
            context = context,
            httpTtsList = httpTtsList,
            includeSystem = true,
            includeArchived = false,
            includeDisabledPlugins = false
        )
    }

    // Aggregate once per recomposition; zero per-row DB queries!
    val itemsByGroup = remember(speakerItems) { speakerItems.groupBy { it.groupId } }
    val invalidGroupIds = remember(groups) {
        groups.filter(SpeechVoiceGroupRepository::isInvalidGroup).map { it.id }.toSet()
    }
    val blockedKeys = remember(speakerItems, invalidGroupIds) {
        speakerItems.asSequence()
            .filter { it.groupId in invalidGroupIds }
            .map(SpeechVoiceGroupRepository::itemKey)
            .toSet()
    }
    val httpById = remember(httpTtsList) { httpTtsList.associateBy { it.id } }
    val expandedIds = remember(metadataVersion) { TtsEngineMetadataStore.expandedSpeakerGroupIds() }
    val shownCountByGroup = remember { mutableStateMapOf<Long, Int>() }
    val listState = rememberLazyListState()
    val switchPalette = rememberAppDialogStyle().toMiuixPalette()

    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.page,
            shape = RoundedCornerShape(0.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
                AppChromeTopBar("发言人管理", colors.page, colors.text, rememberAppManagementPalette(), actions::close) {}
                Text("多角色自动分配会优先使用这里启用的发言人", color = colors.subText,
                    fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                TextButton(onClick = {
                    context.startActivity(android.content.Intent(context,
                        io.legado.app.ui.book.character.KnowledgeImportActivity::class.java)
                        .putExtra(io.legado.app.ui.book.character.KnowledgeImportActivity.EXTRA_MODE, "VOICE_REVIEWS"))
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("导入音色评测", color = colors.accent)
                }

                SpeakerActionButton("新建分组", colors, Modifier.fillMaxWidth(), onClick = actions::openNewGroupEditor)
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SpeakerSubActionButton("全部折叠", colors, onClick = {
                        TtsEngineMetadataStore.setAllSpeakerGroupsExpanded(groups.map { it.id }, false)
                        shownCountByGroup.clear()
                    })
                    SpeakerSubActionButton("全部展开", colors, onClick = {
                        TtsEngineMetadataStore.setAllSpeakerGroupsExpanded(groups.map { it.id }, true)
                    })
                }
                if (groups.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无发言人分组", color = colors.subText, fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        groups.forEach { group ->
                            val invalidGroup = SpeechVoiceGroupRepository.isInvalidGroup(group)
                            val groupItems = itemsByGroup[group.id].orEmpty()
                            val isExpanded = group.id in expandedIds
                            val castingLabel = SpeakerCastingGender.effective(group.castingGender, group.name)?.label ?: "未指定性别"

                            item(key = "group_header:${group.id}") {
                                LegadoMiuixCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = colors.card, contentColor = colors.text,
                                    cornerRadius = context.composePanelRadius()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 13.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Clicking group name / arrow toggles expand independent of the switch.
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable {
                                                    val next = !isExpanded
                                                    TtsEngineMetadataStore.setSpeakerGroupExpanded(group.id, next)
                                                    if (!next) shownCountByGroup.remove(group.id)
                                                },
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = if (isExpanded) "▼" else "▶",
                                                color = colors.subText,
                                                fontSize = 12.sp
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = group.displayName(),
                                                    color = colors.text,
                                                    fontSize = 16.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (invalidGroup) {
                                                        "${groupItems.size} 人 · 失效组 · 不参与自动分配"
                                                    } else {
                                                        "${groupItems.size} 人 · ${if (group.enabled) "已启用" else "已停用"} · $castingLabel"
                                                    },
                                                    color = colors.subText,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(top = 2.dp)
                                                )
                                            }
                                        }
                                        if (!invalidGroup) {
                                            LegadoMiuixSwitch(
                                                checked = group.enabled,
                                                onCheckedChange = { actions.toggleGroup(group) },
                                                palette = switchPalette
                                            )
                                        }
                                    }
                                }
                            }

                            // When collapsed, 0 member rows and 0 action rows are composed!
                            if (isExpanded) {
                                item(key = "group_actions:${group.id}") {
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!invalidGroup) {
                                            SpeakerActionButton("添加发言人", colors, Modifier) {
                                                actions.openSpeakerPicker(group)
                                            }
                                            SpeakerSubActionButton("编辑分组", colors, Modifier) {
                                                actions.openGroupEditor(group)
                                            }
                                        }
                                        SpeakerSubActionButton("删除", colors, Modifier, danger = true) {
                                            actions.requestDeleteGroup(group)
                                        }
                                    }
                                }

                                if (groupItems.isEmpty()) {
                                    item(key = "group_empty:${group.id}") {
                                        Text(
                                            text = if (invalidGroup) "没有被标记失效的发言人" else "这个分组还没有发言人",
                                            color = colors.subText,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                        )
                                    }
                                } else {
                                    val shownCount = (shownCountByGroup[group.id] ?: GROUP_MEMBER_PAGE_INITIAL)
                                        .coerceAtLeast(GROUP_MEMBER_PAGE_INITIAL)
                                    val visibleItems = groupItems.take(shownCount)
                                    items(
                                        items = visibleItems,
                                        key = { item -> "group_member:${group.id}:${item.id}" }
                                    ) { item ->
                                        val blocked = SpeechVoiceGroupRepository.itemKey(item) in blockedKeys
                                        val statusBadge = remember(item, httpById, pluginCatalogVersion, metadataVersion) {
                                            SpeechRouteAvailability.statusSuffixForDisplay(
                                                item.toSpeechRoute(),
                                                httpById
                                            )
                                        }
                                        SpeakerItemRow(
                                            item = item,
                                            blocked = blocked,
                                            statusBadge = statusBadge,
                                            colors = colors,
                                            onDelete = { actions.deleteItem(item) }
                                        )
                                    }
                                    if (shownCount < groupItems.size || shownCount > GROUP_MEMBER_PAGE_INITIAL) {
                                        item(key = "group_more:${group.id}") {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 4.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (shownCount < groupItems.size) {
                                                    TextButton(onClick = {
                                                        shownCountByGroup[group.id] = shownCount + GROUP_MEMBER_PAGE_STEP
                                                    }) {
                                                        Text(
                                                            "显示更多（剩余 ${groupItems.size - shownCount} 人）",
                                                            color = colors.accent,
                                                            fontSize = 12.sp
                                                        )
                                                    }
                                                }
                                                if (shownCount > GROUP_MEMBER_PAGE_INITIAL) {
                                                    TextButton(onClick = {
                                                        shownCountByGroup[group.id] = GROUP_MEMBER_PAGE_INITIAL
                                                    }) {
                                                        Text("收起部分成员", color = colors.subText, fontSize = 12.sp)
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
            }

            if (editingNew || editorTarget != null) {
                GroupEditorDialog(
                    group = editorTarget,
                    submitting = submitting,
                    colors = colors,
                    onDismiss = actions::closeGroupEditor,
                    onSave = { name, enabled, gender ->
                        actions.saveGroup(editorTarget, name, enabled, gender.stored)
                    }
                )
            }
            pickerTarget?.let { group ->
                SpeakerMultiSelectDialog(
                    targetGroup = group,
                    submitting = submitting,
                    engineGroups = engineGroups,
                    existingItems = itemsByGroup[group.id].orEmpty(),
                    colors = colors,
                    onDismiss = actions::closeSpeakerPicker,
                    onConfirm = { actions.addSpeakers(group, it) }
                )
            }
            deleteTarget?.let { group ->
                ConfirmDeleteGroupDialog(
                    group = group,
                    colors = colors,
                    onDismiss = actions::closeDeleteGroup,
                    onConfirm = { actions.deleteGroup(group) }
                )
            }
        }
    }
}

}

@Composable
private fun SpeakerItemRow(
    item: ReadAloudSpeakerGroupItem,
    blocked: Boolean,
    statusBadge: String?,
    colors: SpeakerManageColors,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 10.dp),
        color = colors.page,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName(),
                    color = colors.text,
                    fontSize = 13.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOfNotNull(
                        "已失效".takeIf { blocked } ?: statusBadge,
                        item.engineName.takeIf { it.isNotBlank() },
                        item.sourceGroupName.takeIf { it.isNotBlank() },
                        item.toneID.takeIf { it.isNotBlank() }
                    ).joinToString(" · "),
                    color = if (blocked || statusBadge != null) colors.danger else colors.subText,
                    fontSize = 11.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onDelete) { Text("移除", color = colors.danger, fontSize = 12.sp) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupEditorDialog(
    group: ReadAloudSpeakerGroup?,
    submitting: Boolean,
    colors: SpeakerManageColors,
    onDismiss: () -> Unit,
    onSave: (String, Boolean, SpeakerCastingGender) -> Unit
) {
    var name by remember(group?.id) { mutableStateOf(group?.name.orEmpty()) }
    var enabled by remember(group?.id) { mutableStateOf(group?.enabled ?: true) }
    var castingGender by remember(group?.id) { mutableStateOf(SpeakerCastingGender.fromStorage(group?.castingGender)) }
    val switchPalette = rememberAppDialogStyle().toMiuixPalette()
    val dirty = name != group?.name.orEmpty() || enabled != (group?.enabled ?: true) ||
        castingGender != SpeakerCastingGender.fromStorage(group?.castingGender)
    var askDiscard by remember { mutableStateOf(false) }
    val close = { if (!submitting) { if (dirty) askDiscard = true else onDismiss() } }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AppChromeTopBar(if (group == null) "新建分组" else "编辑分组", colors.page, colors.text,
                    rememberAppManagementPalette(), close) {}
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AudioRuleTextField(value = name, onValueChange = { if (!submitting) name = it }, label = "分组名称",
                    surface = colors.card, textColor = colors.text, subTextColor = colors.subText, accent = colors.accent,
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("自动配音性别", color = colors.text, fontSize = 14.sp)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SpeakerCastingGender.entries.forEach { option ->
                        androidx.compose.material3.FilterChip(
                            selected = castingGender == option,
                            onClick = { if (!submitting) castingGender = option },
                            label = { Text(option.label) }
                        )
                    }
                }
                if (castingGender == SpeakerCastingGender.AUTO &&
                    SpeakerCastingGender.effective(castingGender.stored, name) == null
                ) {
                    Text(
                        "当前名称无法识别性别。请指定男、女或中性以参与自动配音。",
                        color = colors.subText,
                        fontSize = 12.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用分组", color = colors.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    LegadoMiuixSwitch(
                        checked = enabled,
                        onCheckedChange = { if (!submitting) enabled = it },
                        palette = switchPalette
                    )
                }
                }
                SpeakerActionButton(if (submitting) "保存中…" else "保存分组", colors, Modifier.fillMaxWidth().padding(bottom = 12.dp), enabled = name.isNotBlank() && !submitting) {
                    onSave(name, enabled, castingGender)
                }
            }
        }
    }
    if (askDiscard) {
        AlertDialog(onDismissRequest = { askDiscard = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = { TextButton(onClick = { askDiscard = false; onDismiss() }) { Text("放弃") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("继续编辑") } })
    }
}

/**
 * Req 5: Two-level vertical speaker picker (Level 1 Engine -> Level 2 Speakers).
 * Wide screens show side-by-side panes sharing the exact same selection state.
 * Preserves selection, search query, and Level 1 scroll position across navigation & rotation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerMultiSelectDialog(
    targetGroup: ReadAloudSpeakerGroup,
    submitting: Boolean,
    engineGroups: List<SpeechVoiceEngineGroup>,
    existingItems: List<ReadAloudSpeakerGroupItem>,
    colors: SpeakerManageColors,
    onDismiss: () -> Unit,
    onConfirm: (List<SpeechVoiceOption>) -> Unit
) {
    val context = LocalContext.current
    val metadataVersion by TtsEngineMetadataStore.version.collectAsState()
    val httpCustomGroups = remember(metadataVersion) { TtsEngineMetadataStore.httpCustomGroups() }
    val httpMembership = remember(metadataVersion) { TtsEngineMetadataStore.httpGroupMembership() }
    val httpGroupById = remember(httpCustomGroups) { httpCustomGroups.associateBy { it.id } }

    var activeEngineKey by rememberSaveable(targetGroup.id) { mutableStateOf<String?>(null) }
    var engineQuery by rememberSaveable(targetGroup.id) { mutableStateOf("") }
    var httpGroupFilter by rememberSaveable(targetGroup.id) { mutableStateOf(PICKER_HTTP_ALL) }
    var speakerQuery by rememberSaveable(targetGroup.id) { mutableStateOf("") }
    var selectedKeyList by rememberSaveable(targetGroup.id) { mutableStateOf(emptyList<String>()) }
    val selectedKeys = remember(selectedKeyList) { selectedKeyList.toSet() }
    val selectedOptionCache = remember(targetGroup.id) { mutableStateMapOf<String, SpeechVoiceOption>() }
    var filterMenuExpanded by remember { mutableStateOf(false) }

    val engineListState = rememberLazyListState()
    var expandedSourceGroupKeys by remember(activeEngineKey) { mutableStateOf(emptySet<String>()) }

    val existingKeys = remember(existingItems) {
        existingItems.map { SpeechVoiceGroupRepository.itemKey(it) }.toSet()
    }
    val liveOptionsByKey = remember(engineGroups) {
        engineGroups.flatMap { it.options }.associateBy { SpeechVoiceGroupRepository.optionKey(it) }
    }
    LaunchedEffect(liveOptionsByKey, selectedKeys) {
        selectedKeys.forEach { key ->
            liveOptionsByKey[key]?.let { selectedOptionCache[key] = it }
        }
    }
    val unavailableKeys = remember(selectedKeys, liveOptionsByKey) {
        selectedKeys.filterNot { it in liveOptionsByKey }
    }

    fun toggleOption(option: SpeechVoiceOption) {
        val key = SpeechVoiceGroupRepository.optionKey(option)
        if (submitting || key in existingKeys) return
        if (key in selectedKeys) {
            selectedKeyList = selectedKeyList.filterNot { it == key }
            selectedOptionCache.remove(key)
        } else {
            selectedKeyList = (selectedKeyList + key).distinct()
            selectedOptionCache[key] = option
        }
    }

    fun setKeysSelected(keys: Collection<String>, select: Boolean, optionsLookup: Map<String, SpeechVoiceOption>) {
        if (submitting) return
        if (select) {
            val toAdd = keys.filter { it !in existingKeys && it !in selectedKeys }
            selectedKeyList = (selectedKeyList + toAdd).distinct()
            toAdd.forEach { k -> optionsLookup[k]?.let { selectedOptionCache[k] = it } }
        } else {
            val removeSet = keys.toSet()
            selectedKeyList = selectedKeyList.filterNot { it in removeSet }
            removeSet.forEach(selectedOptionCache::remove)
        }
    }

    val filteredEngines = remember(engineGroups, engineQuery, httpGroupFilter, httpMembership, httpGroupById) {
        val q = engineQuery.trim()
        engineGroups.filter { engine ->
            if (httpGroupFilter != PICKER_HTTP_ALL) {
                if (engine.engineType != SpeechRoute.ENGINE_HTTP) return@filter false
                val id = engine.engineValue.toLongOrNull() ?: return@filter false
                val gid = httpMembership[id]?.takeIf { it in httpGroupById }
                val ok = when (httpGroupFilter) {
                    PICKER_HTTP_UNGROUPED -> gid == null
                    else -> gid == httpGroupFilter
                }
                if (!ok) return@filter false
            }
            if (q.isEmpty()) return@filter true
            val groupName = if (engine.engineType == SpeechRoute.ENGINE_HTTP) {
                engine.engineValue.toLongOrNull()?.let { httpMembership[it] }?.let { httpGroupById[it]?.name }.orEmpty()
            } else {
                ""
            }
            engine.title.contains(q, ignoreCase = true) ||
                engine.engineValue.contains(q, ignoreCase = true) ||
                engineSourceLabel(engine, groupName).contains(q, ignoreCase = true)
        }
    }

    var askDiscard by remember { mutableStateOf(false) }
    val close = { if (!submitting) { if (selectedKeys.isNotEmpty()) askDiscard = true else onDismiss() } }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideScreen = useVoicePickerDualPane(maxWidth.value, LocalDensity.current.fontScale)
        val resolvedEngine = remember(activeEngineKey, engineGroups, isWideScreen) {
            activeEngineKey?.let { key -> engineGroups.firstOrNull { it.key == key } }
                ?: if (isWideScreen) engineGroups.firstOrNull() else null
        }

        val handleBack: () -> Unit = {
            if (submitting) Unit else if (!isWideScreen && activeEngineKey != null) {
                activeEngineKey = null
            } else {
                close()
            }
        }

        Dialog(
            onDismissRequest = handleBack,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    AppChromeTopBar("添加发言人", colors.page, colors.text, rememberAppManagementPalette(), handleBack) {}
                    Text("目标分组：${targetGroup.displayName()} · 已选 ${selectedKeys.size} 人", color = colors.subText,
                        fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                    // Unavailable selection warning (engine disabled/archived/refreshed while dialog open)
                    if (unavailableKeys.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            color = colors.danger.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(context.composeActionRadius()),
                            border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "有 ${unavailableKeys.size} 个已选发言人所属引擎已停用、归档或失效",
                                    color = colors.danger,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    val bad = unavailableKeys.toSet()
                                    selectedKeyList = selectedKeyList.filterNot { it in bad }
                                    bad.forEach(selectedOptionCache::remove)
                                }) {
                                    Text("移除不可用", color = colors.danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    // Main content area: two-level vertical on narrow, dual-pane on wide
                    val enginePane: @Composable (Modifier) -> Unit = { paneModifier ->
                        Column(modifier = paneModifier) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AppChromeSearch(engineQuery, "搜索引擎名称或代码", rememberAppManagementPalette(),
                                    { engineQuery = it }, Modifier.weight(1f))
                                if (httpCustomGroups.isNotEmpty() || httpGroupFilter != PICKER_HTTP_ALL) {
                                    val filterLabel = when (httpGroupFilter) {
                                        PICKER_HTTP_ALL -> "全部引擎"
                                        PICKER_HTTP_UNGROUPED -> "未分组"
                                        else -> httpGroupById[httpGroupFilter]?.name ?: "HTTP 组"
                                    }
                                    Box {
                                        Surface(
                                            onClick = { filterMenuExpanded = true },
                                            color = if (httpGroupFilter != PICKER_HTTP_ALL) colors.accent.copy(alpha = 0.14f) else colors.card,
                                            shape = RoundedCornerShape(context.composeActionRadius()),
                                            border = BorderStroke(1.dp, if (httpGroupFilter != PICKER_HTTP_ALL) colors.accent else colors.stroke)
                                        ) {
                                            Text(
                                                text = "$filterLabel ▼",
                                                color = if (httpGroupFilter != PICKER_HTTP_ALL) colors.accent else colors.text,
                                                fontSize = 12.sp,
                                                maxLines = 3,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp)
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = filterMenuExpanded,
                                            onDismissRequest = { filterMenuExpanded = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("全部引擎") },
                                                onClick = {
                                                    httpGroupFilter = PICKER_HTTP_ALL
                                                    filterMenuExpanded = false
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("HTTP 未分组") },
                                                onClick = {
                                                    httpGroupFilter = PICKER_HTTP_UNGROUPED
                                                    filterMenuExpanded = false
                                                }
                                            )
                                            httpCustomGroups.forEach { g ->
                                                DropdownMenuItem(
                                                    text = { Text(g.name) },
                                                    onClick = {
                                                        httpGroupFilter = g.id
                                                        filterMenuExpanded = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            LazyColumn(
                                state = engineListState,
                                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (filteredEngines.isEmpty()) {
                                    item {
                                        Box(
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("没有匹配的朗读引擎", color = colors.subText, fontSize = 13.sp)
                                        }
                                    }
                                } else {
                                    items(filteredEngines, key = { it.key }) { engine ->
                                        val optionKeys = engine.options.map { SpeechVoiceGroupRepository.optionKey(it) }
                                        val selectableCount = optionKeys.count { it !in existingKeys }
                                        val selectedCount = optionKeys.count { it in selectedKeys }
                                        val httpGroupName = if (engine.engineType == SpeechRoute.ENGINE_HTTP) {
                                            engine.engineValue.toLongOrNull()?.let { httpMembership[it] }?.let { httpGroupById[it]?.name }.orEmpty()
                                        } else {
                                            ""
                                        }
                                        val highlighted = isWideScreen && resolvedEngine?.key == engine.key
                                        Surface(
                                            onClick = {
                                                if (activeEngineKey != engine.key) {
                                                    speakerQuery = ""
                                                }
                                                activeEngineKey = engine.key
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = if (highlighted) colors.accent.copy(alpha = 0.14f) else colors.card,
                                            shape = RoundedCornerShape(context.composeActionRadius()),
                                            border = BorderStroke(
                                                1.dp,
                                                when {
                                                    highlighted -> colors.accent
                                                    selectedCount > 0 -> colors.accent.copy(alpha = 0.55f)
                                                    else -> colors.stroke
                                                }
                                            )
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = engine.title,
                                                        color = colors.text,
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 3,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier.padding(top = 3.dp)
                                                    ) {
                                                        Text(
                                                            text = engineSourceLabel(engine, httpGroupName),
                                                            color = colors.subText,
                                                            fontSize = 11.sp
                                                        )
                                                        Text(
                                                            text = "可选 $selectableCount",
                                                            color = colors.subText,
                                                            fontSize = 11.sp
                                                        )
                                                        if (selectedCount > 0) {
                                                            Text(
                                                                text = "已选 $selectedCount",
                                                                color = colors.accent,
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.SemiBold
                                                            )
                                                        }
                                                    }
                                                }
                                                Text("›", color = colors.subText, fontSize = 18.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val speakerPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        val engine = resolvedEngine
                        val sourceGroups = remember(engine, speakerQuery) {
                            buildSpeakerSourceGroups(engine, speakerQuery)
                        }
                        LaunchedEffect(engine?.key, sourceGroups.firstOrNull()?.key) {
                            if (expandedSourceGroupKeys.isEmpty() && sourceGroups.isNotEmpty()) {
                                expandedSourceGroupKeys = setOf(sourceGroups.first().key)
                            }
                        }
                        Column(modifier = paneModifier) {
                            if (engine == null) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("请在左侧选择一个引擎", color = colors.subText, fontSize = 13.sp)
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (!isWideScreen) {
                                        TextButton(onClick = { activeEngineKey = null }) {
                                            Text("← 返回引擎列表", color = colors.accent, fontSize = 13.sp)
                                        }
                                    }
                                    Text(
                                        text = engine.title,
                                        color = colors.text,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                                    )
                                }
                                AppChromeSearch(speakerQuery, "搜索发言人 / 来源分组 / toneID",
                                    rememberAppManagementPalette(), { speakerQuery = it }, Modifier.padding(top = 6.dp))
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (sourceGroups.isEmpty()) {
                                        item {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("没有匹配的发言人", color = colors.subText, fontSize = 13.sp)
                                            }
                                        }
                                    } else {
                                        sourceGroups.forEach { sourceGroup ->
                                            val optionMap = sourceGroup.options.associateBy {
                                                SpeechVoiceGroupRepository.optionKey(it)
                                            }
                                            val selectableKeys = optionMap.keys.filterNot { it in existingKeys }
                                            val allSelected = selectableKeys.isNotEmpty() && selectableKeys.all { it in selectedKeys }
                                            val expanded = speakerQuery.isNotBlank() || sourceGroup.key in expandedSourceGroupKeys
                                            item(key = "src_group:${sourceGroup.key}") {
                                                SpeakerSourceGroupHeaderRow(
                                                    sourceGroup = sourceGroup,
                                                    expanded = expanded,
                                                    allSelected = allSelected,
                                                    selectableCount = selectableKeys.size,
                                                    selectedCount = selectableKeys.count { it in selectedKeys },
                                                    colors = colors,
                                                    onExpandToggle = {
                                                        expandedSourceGroupKeys = if (expanded) {
                                                            expandedSourceGroupKeys - sourceGroup.key
                                                        } else {
                                                            expandedSourceGroupKeys + sourceGroup.key
                                                        }
                                                    },
                                                    onSelectToggle = {
                                                        setKeysSelected(selectableKeys, !allSelected, optionMap)
                                                    }
                                                )
                                            }
                                            if (expanded) {
                                                items(
                                                    items = sourceGroup.options,
                                                    key = { option ->
                                                        "src_opt:${sourceGroup.key}:${option.key}:${SpeechVoiceGroupRepository.optionKey(option)}"
                                                    }
                                                ) { option ->
                                                    val key = SpeechVoiceGroupRepository.optionKey(option)
                                                    val exists = key in existingKeys
                                                    val isSel = key in selectedKeys
                                                    SpeakerOptionSelectRow(
                                                        option = option,
                                                        selected = isSel,
                                                        exists = exists,
                                                        colors = colors,
                                                        onClick = { toggleOption(option) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (isWideScreen) {
                        Row(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            enginePane(Modifier.weight(0.42f).fillMaxHeight())
                            speakerPane(Modifier.weight(0.58f).fillMaxHeight())
                        }
                    } else if (activeEngineKey == null) {
                        enginePane(Modifier.fillMaxWidth().weight(1f))
                    } else {
                        speakerPane(Modifier.fillMaxWidth().weight(1f))
                    }

                    // Fixed bottom bar (remains above keyboard due to imePadding + weight(1f) list)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SpeakerSubActionButton(
                            text = "取消",
                            colors = colors,
                            modifier = Modifier.weight(1f),
                            onClick = close
                        )
                        SpeakerActionButton(
                            text = if (submitting) "添加中…" else "添加 ${selectedKeys.size} 人",
                            colors = colors,
                            enabled = !submitting && selectedKeys.isNotEmpty() && unavailableKeys.isEmpty(),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val picked = selectedKeyList.mapNotNull { key ->
                                    liveOptionsByKey[key] ?: selectedOptionCache[key]
                                }
                                onConfirm(picked)
                            }
                        )
                    }
                }
            }
        }
    }
    if (askDiscard) {
        AlertDialog(onDismissRequest = { askDiscard = false },
            title = { Text("放弃已选的发言人？") },
            text = { Text("还没有将这 ${selectedKeys.size} 个发言人加入分组。") },
            confirmButton = { TextButton(onClick = { askDiscard = false; onDismiss() }) { Text("放弃") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("继续选择") } })
    }
}

private fun engineSourceLabel(engine: SpeechVoiceEngineGroup, httpGroupName: String): String {
    return when (engine.engineType) {
        SpeechRoute.ENGINE_SYSTEM -> "系统"
        SpeechRoute.ENGINE_PLUGIN -> "插件"
        SpeechRoute.ENGINE_HTTP -> if (httpGroupName.isNotBlank()) "HTTP · $httpGroupName" else "HTTP"
        else -> "其他"
    }
}

private data class SpeakerSourceGroupUi(
    val key: String,
    val title: String,
    val subtitle: String,
    val options: List<SpeechVoiceOption>
)

@Composable
private fun SpeakerSourceGroupHeaderRow(
    sourceGroup: SpeakerSourceGroupUi,
    expanded: Boolean,
    allSelected: Boolean,
    selectableCount: Int,
    selectedCount: Int,
    colors: SpeakerManageColors,
    onExpandToggle: () -> Unit,
    onSelectToggle: () -> Unit
) {
    Surface(
        onClick = onExpandToggle,
        modifier = Modifier.fillMaxWidth(),
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    sourceGroup.title,
                    color = colors.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    buildList {
                        add(if (expanded) "已展开" else "已收起")
                        add(sourceGroup.subtitle)
                        if (selectedCount > 0) add("已选 $selectedCount")
                    }.filter { it.isNotBlank() }.joinToString(" · "),
                    color = colors.subText,
                    fontSize = 11.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            TextButton(
                enabled = selectableCount > 0,
                onClick = onSelectToggle
            ) {
                Text(
                    if (allSelected) "取消全选" else "全选",
                    color = if (selectableCount > 0) colors.accent else colors.subText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun SpeakerOptionSelectRow(
    option: SpeechVoiceOption,
    selected: Boolean,
    exists: Boolean,
    colors: SpeakerManageColors,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        color = when {
            exists -> colors.card.copy(alpha = 0.55f)
            selected -> colors.accent.copy(alpha = 0.14f)
            else -> colors.card
        },
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.stroke)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = selected || exists, onCheckedChange = { onClick() }, enabled = !exists)
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(option.speakerName, color = colors.text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    buildList {
                        add(option.engineName)
                        if (!option.explicitSpeaker) add("默认音色")
                        if (option.groupName.isNotBlank()) add(option.groupName)
                        if (option.toneID.isNotBlank()) add(option.toneID)
                    }.distinct().joinToString(" · "),
                    color = colors.subText,
                    fontSize = 11.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (exists) {
                Text("已在组内", color = colors.subText, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ConfirmDeleteGroupDialog(
    group: ReadAloudSpeakerGroup,
    colors: SpeakerManageColors,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 380.dp),
            color = colors.page,
            shape = RoundedCornerShape(LocalContext.current.composePanelRadius()),
            border = BorderStroke(1.dp, colors.stroke)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("删除分组", color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("确定删除“${group.displayName()}”？不会删除原始 TTS 引擎。", color = colors.subText, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SpeakerSubActionButton("取消", colors, Modifier.weight(1f), onClick = onDismiss)
                    SpeakerSubActionButton("删除", colors, Modifier.weight(1f), danger = true, onClick = onConfirm)
                }
            }
        }
    }
}

@Composable
private fun SpeakerActionButton(
    text: String, colors: SpeakerManageColors, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: () -> Unit
) {
    val palette = rememberAppDialogStyle().toMiuixPalette()
    if (enabled) {
        LegadoMiuixActionButton(text, palette, onClick, modifier, primary = true,
            minWidth = 0.dp, minHeight = 48.dp)
    } else if (rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        MiuixButton(onClick = onClick, enabled = false, modifier = modifier,
            minHeight = 48.dp, minWidth = 0.dp) { Text(text) }
    } else {
        Button(onClick = onClick, enabled = false, modifier = modifier.heightIn(min = 48.dp)) { Text(text) }
    }
}

@Composable
private fun SpeakerSubActionButton(
    text: String, colors: SpeakerManageColors, modifier: Modifier = Modifier,
    danger: Boolean = false, onClick: () -> Unit
) {
    LegadoMiuixActionButton(text, rememberAppDialogStyle().toMiuixPalette(), onClick,
        modifier, danger = danger, minWidth = 0.dp, minHeight = 48.dp)
}

private data class SpeakerManageColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberSpeakerManageColors(): SpeakerManageColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val accent = context.accentColor
    return SpeakerManageColors(
        page = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = Color.Transparent,
        accent = Color(accent),
        danger = Color(ColorUtils.blendColors(0xffff4444.toInt(), accent, 0.08f))
    )
}

private fun buildSpeakerSourceGroups(
    engine: SpeechVoiceEngineGroup?,
    query: String
): List<SpeakerSourceGroupUi> {
    if (engine == null) return emptyList()
    val normalizedQuery = query.trim()
    return engine.options
        .asSequence()
        .filter { option -> option.matchesSpeakerQuery(normalizedQuery) }
        .groupBy { option ->
            option.groupId.ifBlank { option.groupName.ifBlank { "default" } }
        }
        .map { (sourceGroupId, options) ->
            val sourceName = options.firstOrNull()?.groupName?.takeIf { it.isNotBlank() }
                ?: if (engine.engineType == SpeechRoute.ENGINE_SYSTEM) "系统默认" else "默认分组"
            SpeakerSourceGroupUi(
                key = "${engine.key}:$sourceGroupId",
                title = sourceName,
                subtitle = buildList {
                    add("${options.size} 个发言人")
                    engine.title.takeIf { it.isNotBlank() && it != sourceName }?.let(::add)
                }.joinToString(" · "),
                options = options.sortedWith(
                    compareBy<SpeechVoiceOption> { it.speakerName }
                        .thenBy { it.toneID }
                )
            )
        }
        .sortedWith(compareBy<SpeakerSourceGroupUi> { it.title == "默认分组" }.thenBy { it.title })
}

private fun SpeechVoiceOption.matchesSpeakerQuery(query: String): Boolean {
    if (query.isBlank()) return true
    return listOf(speakerName, groupName, groupId, toneID, engineName)
        .any { it.contains(query, ignoreCase = true) }
}
