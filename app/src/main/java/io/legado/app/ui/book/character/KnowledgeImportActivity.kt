package io.legado.app.ui.book.character

import io.legado.app.help.readaloud.speech.SpeechSelection

import io.legado.app.ui.widget.compose.LegadoComposeTheme
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.help.config.AppConfig
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.knowledge.*
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.PreparedCastingCatalog
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.ui.book.character.compose.*
import io.legado.app.ui.book.character.compose.KnowledgeVoiceMatch as UiVoiceMatch
import io.legado.app.ui.book.read.config.VoiceSamplePlayer
import io.legado.app.ui.book.read.config.SpeakerGroupManageActivity
import io.legado.app.ui.config.AiProviderManageActivity
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class KnowledgeImportActivity : BaseActivity<ViewBinding>(fullScreen = false, imageBg = false) {
    companion object { const val EXTRA_MODE = "knowledgeMode" }

    private lateinit var composeView: ComposeView
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this)
        SimpleViewBinding(composeView)
    }
    private var state by mutableStateOf(KnowledgeImportUiState())
    private val store get() = KnowledgeStore.instance
    private var book: Book? = null
    private var scope = KnowledgeStore.GLOBAL_SCOPE
    private var source: KnowledgeInputs.SourceFile? = null
    private var draft: KnowledgeDraft? = null
    private var catalog = emptyList<KnowledgeVoiceCatalog.Entry>()
    private var rows = emptyList<KnowledgeWorkflow.Row>()
    private var selected = emptySet<String>()
    private var undoBatch: KnowledgeStore.Batch? = null
    private var work: Job? = null
    private var audition: Job? = null
    private var manualRoles = mutableMapOf<Int, Long>()
    private var manualRoleVoices = mutableMapOf<Int, String>()
    private var reviewChoices = mutableMapOf<Int, KnowledgeVoiceWorkflow.ReviewChoice>()
    private data class CastingChoice(val role: BookCharacter, val key: String)
    private var castChoices = mutableMapOf<String, CastingChoice>()
    private data class CastingLease(
        val bookKey: String, val roles: List<BookCharacter>, val prepared: PreparedCastingCatalog,
        val roleMeta: List<KnowledgeRecord>, val reviews: List<KnowledgeRecord>,
        val manualTags: List<KnowledgeRecord>,
        val catalog: Map<String, KnowledgeVoiceCatalog.Entry>, val options: KnowledgeCastingOptions,
        val observedCatalogue: List<KnowledgeVoiceCatalog.Entry>, val verifiedKeys: Set<String>,
        val explicitChoices: Map<Long, String>,
        val proposalChanges: Map<KnowledgeStore.Target,KnowledgeStore.Change>
    )
    private var castingLease: CastingLease? = null
    private var castingAutoRoleIds = emptySet<Long>()
    private data class CastingPoolSnapshot(
        val prepared: PreparedCastingCatalog, val observed: List<KnowledgeVoiceCatalog.Entry>,
        val verifiedKeys: Set<String>, val effective: List<KnowledgeVoiceCatalog.Entry>
    )
    private var castingPoolSelection: CastingPoolSnapshot? = null
    private var excludedAllocationIds = emptySet<String>()
    private var castingReasonCounts = emptyMap<String,Int>()
    private var poolCatalog = emptyList<KnowledgeVoiceCatalog.Entry>()
    private var poolKeysBySource = emptyMap<String,Set<String>>()
    private var poolSourceMatches: (() -> Boolean)? = null
    private data class GroupLease(
        val catalog: List<KnowledgeVoiceCatalog.Entry>, val selectedKeys: Set<String>,
        val groups: List<Pair<Long,KnowledgeStore.VoiceGroupSnapshot>>,
        val metadata: List<KnowledgeRecord>, val sourceMatches: () -> Boolean,
        val proposalChanges: Map<KnowledgeStore.Target,KnowledgeStore.Change>
    )
    private var groupLease: GroupLease? = null
    private val manageGroupsResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (state.mode == KnowledgeUiMode.CASTING && !state.busy) refreshCastingGroups()
    }
    private var suggestions = emptyMap<String, KnowledgeAiVoiceRanker.Suggestion>()
    private var analyzedCaseIds = emptySet<String>()
    private var aiSummary = ""
    private var exportText: String? = null
    private var mismatchAcknowledged = false
    private var operationTitle = ""
    private val chooseFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { loadSource(it) }
    }
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = exportText
        exportText = null
        if (uri != null && text != null) runWork("正在导出", false) {
            withContext(IO) {
                contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    ?: error("无法写入文件")
            }
            state = state.copy(sourceSummary = "已导出可分享的 JSON 资料")
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val mode = runCatching { KnowledgeUiMode.valueOf(intent.getStringExtra(EXTRA_MODE).orEmpty()) }
            .getOrDefault(KnowledgeUiMode.ROLES)
        state = state.copy(mode = mode)
        refreshModelLabel()
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent { LegadoComposeTheme { KnowledgeImportScreen(state, ::action) } }
        onBackPressedDispatcher.addCallback(this) { back() }
        runWork("正在读取当前资料", true) {
            val data = withContext(IO) {
                val url = intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL).orEmpty()
                val current = url.takeIf(String::isNotBlank)?.let(appDb.bookDao::getBook)
                val key = if (mode == KnowledgeUiMode.VOICE_REVIEWS) KnowledgeStore.GLOBAL_SCOPE else
                    intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY).orEmpty().ifBlank {
                        BookCharacterIdentityMigrator.migrate(current)
                    }
                require(key.isNotBlank() && (mode == KnowledgeUiMode.VOICE_REVIEWS || current != null)) { "未找到当前书籍" }
                Triple(current, key, if(mode == KnowledgeUiMode.CASTING) emptyList() else KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity))
            }
            book = data.first
            scope = data.second
            catalog = data.third
            val saved = withContext(IO) { KnowledgeConditions.read(mode.name, scope) }
            state = state.copy(bookTitle = book?.name.orEmpty(), additionalConditions = saved, savedConditions = saved,
                chapterStart = "1", chapterEnd = (book?.durChapterIndex ?: 0).toString(),
                canAnalyze = mode == KnowledgeUiMode.RELATIONS)
            if(mode == KnowledgeUiMode.CASTING) installCastingPool(withContext(IO) { loadCastingPool() },initial=true)
        }
    }

    private fun runWork(label: String, cancellable: Boolean, block: suspend () -> Unit) {
        if (state.busy) return
        state = state.copy(busy = true, cancellable = cancellable, progressText = label, error = "")
        work = lifecycleScope.launch {
            try { block() }
            catch (cancel: CancellationException) {
                state = state.copy(error = "已取消，未确认的数据不会保存。")
                throw cancel
            }
            catch (e: Exception) { state = state.copy(error = e.message?.take(300) ?: "操作未完成") }
            finally { state = state.copy(busy = false, cancellable = false, progressText = ""); work = null }
        }
    }

    private fun knowledgeModelKey() = "knowledgeAiModel.${state.mode.name}"

    private fun configuredKnowledgeModels() = eligibleKnowledgeModels(
        AppConfig.aiModelConfigList, AppConfig.aiProviderList
    )

    private fun selectedKnowledgeModel(): AiModelConfig? = chooseKnowledgeModel(
        configuredKnowledgeModels(), getPrefString(knowledgeModelKey()), AppConfig.aiCurrentModelId
    )

    private fun refreshModelLabel() {
        if (state.mode == KnowledgeUiMode.CASTING) return
        val model = selectedKnowledgeModel()
        val provider = model?.let { AppConfig.aiProviderForModel(it) }
        state = state.copy(modelLabel = if(model == null) "未选择可用模型" else
            knowledgeModelLabel(model, provider),
            modelConfigured = model != null)
    }

    private fun selectAiModel() {
        val models = configuredKnowledgeModels()
        if (models.isEmpty()) {
            state = state.copy(error = "尚无已配置的 AI 模型，请先添加供应商和模型。")
            startActivity(Intent(this, AiProviderManageActivity::class.java))
            return
        }
        val providers = AppConfig.aiProviderList.associateBy { it.id }
        val selectedId = selectedKnowledgeModel()?.id
        selector("选择本功能的 AI 模型", models.map {
            (if (it.id == selectedId) "✓ " else "") + knowledgeModelLabel(it, providers[it.providerId])
        }) { _, _, index ->
            putPrefString(knowledgeModelKey(), models[index].id)
            suggestions = emptyMap()
            analyzedCaseIds = emptySet()
            aiSummary = ""
            refreshModelLabel()
            state = state.copy(error = "")
        }
    }

    override fun onResume() {
        super.onResume()
        // Provider configuration can have changed while the picker/settings was visible.
        if (!state.busy) refreshModelLabel()
    }

    private fun loadSource(uri: Uri) = runWork("正在读取文件", true) {
        val file = KnowledgeInputs.read(this@KnowledgeImportActivity, uri)
        replaceSource(file)
    }

    private fun replaceSource(file: KnowledgeInputs.SourceFile) {
        source = file; draft = null; rows = emptyList(); selected = emptySet()
        manualRoles.clear(); manualRoleVoices.clear(); reviewChoices.clear(); castChoices.clear()
        suggestions = emptyMap(); analyzedCaseIds = emptySet(); aiSummary = ""; mismatchAcknowledged = false
        state = state.copy(stage = KnowledgeUiStage.SOURCE, sourceName = file.name,
            sourceSummary = "${file.bytes.size / 1024} KB · 等待识别", canParse = true, canAnalyze = true,
            error = "", warnings = emptyList(), rows = emptyList(), canConfirm = false)
    }
    private fun targetBook() = KnowledgeBook(title = book?.name.orEmpty(), author = book?.author.orEmpty())

    private fun parse() = runWork("正在识别并准备预览", true) {
        if (state.mode != KnowledgeUiMode.CASTING) {
            val file = source ?: error("请选择或粘贴资料")
            val parsed = withContext(IO) { KnowledgeImportParser.parse(file.bytes, file.name, state.additionalConditions) }
            draft = parsed
            if (parsed.itemCount == 0) {
                state = state.copy(error = "未识别到可直接导入的内容，可使用 AI 辅助识别。",
                    warnings = parsed.issues.map { it.message }.take(20))
                return@runWork
            }
        }
        showPreview(resetSelection = true)
    }

    private fun analyze() = runWork("AI 正在识别候选资料（不会自动保存）", true) {
        val model = selectedKnowledgeModel()
            ?: error("请选择可用的 AI 模型后重试（附加要求及资料均保留）。")
        val conditions = state.additionalConditions
        val previousDraft = draft
        when (state.mode) {
            KnowledgeUiMode.RELATIONS -> {
                val current = book ?: error("没有当前书籍")
                val count = KnowledgeInputs.chapterCount(current)
                val range = when (state.relationScope) {
                    KnowledgeRelationScope.READ -> 0..(current.durChapterIndex - 1)
                    KnowledgeRelationScope.CUSTOM -> {
                        val start = state.chapterStart.toIntOrNull() ?: error("请输入起始章节")
                        val end = state.chapterEnd.toIntOrNull() ?: error("请输入结束章节")
                        (start-1)..(end-1)
                    }
                    KnowledgeRelationScope.FULL -> 0..(count-1)
                }
                require(range.first >= 0 && range.last >= range.first && range.last < count) {
                    if (state.relationScope == KnowledgeRelationScope.READ) "暂无完整已读章节，请选择指定章节范围。" else "所选章节范围无效，请重新选择。"
                }
                val batch = KnowledgeInputs.chapters(current,range.first,range.last)
                require(batch.chapters.isNotEmpty()) { "选定范围没有可用正文：" + batch.skipped.take(3).joinToString("；").ifBlank { "请先阅读或下载正文" } }
                var webWarning: KnowledgeIssue? = null
                val evidence = if (state.allowWeb) try {
                    withContext(IO) { KnowledgeWebEvidence.fetch(targetBook()) }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) {
                    webWarning = KnowledgeIssue("联网补充","未获得可用搜索结果，本批仍可基于已选正文分析。")
                    emptyList()
                } else emptyList()
                val extracted = withContext(IO) { KnowledgeAiDraftService.extract(targetBook(), batch.chapters.map {
                    KnowledgeAiDraftService.ChapterFragment(it.index,it.title,it.content)
                }, conditions, modelConfig = model, webEvidence = evidence, allowWebEvidence = state.allowWeb) }
                require(extracted.itemCount > 0) {
                    extracted.issues.take(3).joinToString("；") { it.message }.ifBlank { "AI 未识别到可核验的角色或关系，请调整模型或范围后重试。" }
                }
                draft = KnowledgeIdentityResolver.resolve(extracted.copy(sourceName = "AI 章节分析", issues = extracted.issues +
                    batch.skipped.map { KnowledgeIssue(it,"未分析") } +
                    listOfNotNull(webWarning) +
                    listOfNotNull(batch.continuationIndex?.let { KnowledgeIssue("章节范围", "本批有上限，请从第 ${it+1} 章继续分析") })))
            }
            KnowledgeUiMode.VOICE_REVIEWS, KnowledgeUiMode.ROLES -> {
                val file = source ?: error("请先选择或粘贴资料")
                val parsed = withContext(IO) { KnowledgeImportParser.parse(file.bytes, file.name, conditions) }
                // Unknown structures use an explicit AI action. Never send binary, macros, formulas or raw workbook.
                val recognized = if (parsed.itemCount > 0) parsed else {
                    val promptText = withContext(IO) { KnowledgeImportParser.textForAi(file.bytes,file.name,48_000) }
                    require(promptText.isNotBlank()) { "无法安全提取文本" }
                    withContext(IO) { KnowledgeAiDraftService.normalizeText(targetBook(), file.name, promptText, conditions, modelConfig = model) }
                }
                val recognizedCount = if (state.mode == KnowledgeUiMode.VOICE_REVIEWS) recognized.voiceReviews.size
                    else recognized.roles.size + recognized.relations.size
                require(recognizedCount > 0) {
                    recognized.issues.take(3).joinToString("；") { it.message }.ifBlank { "AI 未返回本功能可用的资料，请更换模型或调整输入后重试。" }
                }
                if (state.mode == KnowledgeUiMode.VOICE_REVIEWS) {
                    val entries = catalog
                    val cases = withContext(IO) {
                        val active = entries.filter { it.voice.available }
                        val localVoices = active.map { it.voice }
                        val byKey = active.associateBy { it.voice.key }
                        recognized.voiceReviews.mapIndexedNotNull { index, review ->
                            currentCoroutineContext().ensureActive()
                            val match = KnowledgeVoiceMatcher.match(review, localVoices)
                            if (match.status == KnowledgeMatchStatus.EXACT) null else {
                                val candidates = match.candidates.take(6).mapNotNull { candidate ->
                                    byKey[candidate.voiceKey]?.voice?.let {
                                        KnowledgeAiVoiceRanker.Candidate(it.key,it.hint,it.gender,it.age)
                                    }
                                }
                                KnowledgeAiVoiceRanker.Case("review:$index",review,candidates).takeIf { candidates.isNotEmpty() }
                            }
                        }
                    }
                    val pending = cases.filterNot { it.rowId in analyzedCaseIds }
                    val batch = pending.take(24)
                    if (batch.isNotEmpty()) {
                        val ranked = withContext(IO) { KnowledgeAiVoiceRanker.suggest(batch, conditions, modelConfig = model) }
                        currentCoroutineContext().ensureActive()
                        suggestions = suggestions + ranked.associateBy { it.rowId }
                        analyzedCaseIds = analyzedCaseIds + batch.map { it.rowId }
                    }
                    aiSummary = "AI 本批辅助排序 ${batch.size} 项；剩余 ${(pending.size-batch.size).coerceAtLeast(0)} 项可返回继续，未处理项保留本地候选。"
                } else if(parsed.itemCount>0) {
                    aiSummary = "此资料具有可直接识别的角色结构，保留原始事实；附加条件用于非标准资料的 AI 识别和关系分析。"
                }
                currentCoroutineContext().ensureActive()
                draft = recognized
            }
            KnowledgeUiMode.CASTING -> Unit
        }
        currentCoroutineContext().ensureActive()
        val sameDraft = previousDraft != null && previousDraft == draft
        if (!sameDraft) {
            manualRoles.clear()
            manualRoleVoices.clear()
            reviewChoices.clear()
        }
        showPreview(resetSelection = !sameDraft || rows.isEmpty())
    }

    private fun castingMode() = when (state.castingPolicy) {
        KnowledgeCastingPolicy.REASSIGN_AUTO -> KnowledgeCastingMode.REASSIGN_AUTO
        KnowledgeCastingPolicy.REASSIGN -> KnowledgeCastingMode.REASSIGN_EXPLICIT
        else -> KnowledgeCastingMode.FILL_BLANKS
    }

    private fun castingOptions(): KnowledgeCastingOptions = KnowledgeCastingOptions(
        allowReuse = state.allowReuse,
        replaceExisting = castingMode() != KnowledgeCastingMode.FILL_BLANKS,
        mode = castingMode(), autoRoleIds = castingAutoRoleIds,
        catalogScope=KnowledgeCastingCatalogScope.ALL_VERIFIED,
        excludedAllocationIds=excludedAllocationIds.toSet(), preferSelectedGroups=state.preferSelectedGroups,
        selectedGroupIds = state.groups.filter { it.selected }.map { it.id }.toSet(),
        preferredTags = state.additionalConditions.split("，",",","、").map(String::trim).filter(String::isNotBlank).take(12)
    )

    private fun castingRows(): List<KnowledgeWorkflow.Row> {
        castingLease = null
        val chars = appDb.bookCharacterDao.characters(scope).map { it.copy() }
        val roleMeta = store.records(KnowledgeStore.ROLE_META, scope).sortedBy { it.id }
        val reviews = store.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE).sortedBy { it.id }
        val manualTags = store.records(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE).sortedBy { it.id }
        // Only exact book + entity UUID metadata may influence a role. Legacy name-only
        // metadata is not a positive identity match for this automatic operation.
        val metadata = roleMeta.mapNotNull { record ->
            runCatching { io.legado.app.utils.GSON.fromJson(record.payload, KnowledgeRoleMetadata::class.java) }.getOrNull()
        }.filter { it.bookKey == scope && !it.entityUuid.isNullOrBlank() }.groupBy { it.entityUuid }
        val selectedPool = checkNotNull(castingPoolSelection)
        fun selectedStillValid() = selectedPool.prepared.matchesSource() &&
            selectedPool.prepared.validRouteKeysAtCommit() == selectedPool.verifiedKeys
        val staleMessage = "可用音色或分组已变化，请返回刷新可用音色并核对排除后再预览。"
        require(selectedStillValid()) { staleMessage }
        val snapshot = loadCastingPool()
        require(selectedStillValid() && snapshot.observed == selectedPool.observed &&
            snapshot.verifiedKeys == selectedPool.verifiedKeys) { staleMessage }
        val prepared = snapshot.prepared
        catalog = snapshot.effective
        require(prepared.matchesSource()) { "本地音色目录已变化，请重新预览。" }
        KnowledgeVoiceWorkflow.requireSameCastingRows(chars, appDb.bookCharacterDao.characters(scope))
        KnowledgeVoiceWorkflow.requireSameCastingMetadata(roleMeta + reviews + manualTags,
            store.records(KnowledgeStore.ROLE_META, scope) +
                store.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE) +
                store.records(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE))
        val local = catalog.filter { it.voice.available }.map { it.voice }
        require(local.any { KnowledgeVoiceAssignment.allocationIdentity(it) !in excludedAllocationIds }) {
            "没有剩余可用音色，请刷新或调整本次排除。"
        }
        val localKeys = local.map { it.key }.toSet()
        fun verified(row: BookCharacter): Boolean {
            val old = SpeechRoute.fromJson(row.speechRouteJson)
            return old.isConfigured && SpeechVoiceGroupRepository.routeKey(old) in localKeys &&
                old.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)
        }
        castingAutoRoleIds = if (castingMode() == KnowledgeCastingMode.REASSIGN_AUTO)
            chars.filter { KnowledgeVoiceWorkflow.castAccess(it, verified(it), castingMode(), autoSelected = true).editable }
                .map { it.id }.toSet() else emptySet()
        val options = castingOptions()
        val accessById = chars.associate { row -> row.id to KnowledgeVoiceWorkflow.castAccess(row, verified(row), options.mode,
            autoSelected = row.id in options.autoRoleIds,
            explicitChoice = castChoices[row.entityUuid]?.role == row) }
        castingReasonCounts = accessById.values.groupingBy { it.label }.eachCount()
        val explicitChoices = if (options.mode == KnowledgeCastingMode.REASSIGN_AUTO) emptyMap() else chars.mapNotNull { row ->
            castChoices[row.entityUuid]?.takeIf { it.role == row }?.let { row.id to it.key }
        }.toMap()
        val inputs = chars.map { row ->
            val old = SpeechRoute.fromJson(row.speechRouteJson)
            val oldKey = old.takeIf { it.isConfigured }?.let(SpeechVoiceGroupRepository::routeKey)
            val verified = oldKey != null && oldKey in localKeys && old.engineType in setOf(
                SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)
            val imported = metadata[row.entityUuid].orEmpty().singleOrNull()?.role
            val requested = explicitChoices[row.id]
            KnowledgeCastingRole(row.id.toString(),
                KnowledgeRole(name = row.name, gender = row.gender, age = BookCharacterProfileMeta.ageOf(row),
                    roleType = row.roleLabel(), identity = row.identity, voice = imported?.voice),
                oldKey, locked = !accessById.getValue(row.id).editable, requestedVoiceKey = requested,
                lockReason = accessById.getValue(row.id).label,
                existingAllocationId = old.takeIf { it.isConfigured }?.let(KnowledgeVoiceCatalog::physicalAllocationId)?.takeIf { it.isNotBlank() })
        }
        val plan = KnowledgeVoiceAssignment.plan(inputs, catalog.map { it.voice }, options)
        val byKey = inputs.associateBy { it.roleKey }
        val byId = chars.associateBy { it.id }
        val decisions = plan.entries.mapNotNull { entry ->
            val id = entry.roleKey.toLongOrNull() ?: return@mapNotNull null
            val input = byKey.getValue(entry.roleKey)
            val row = byId.getValue(id)
            val old = SpeechRoute.fromJson(row.speechRouteJson)
            val verified = input.existingVoiceKey != null && input.existingVoiceKey in localKeys &&
                old.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)
            // Manual reassignment displays alternatives without allocating or changing a bound
            // role until the user explicitly selects a candidate for that same entity snapshot.
            // AUTO reassign is a batch recommendation, not manual override. Only
            // explicit mode or eligible blank roles can offer individual choices.
            val canOffer = options.mode != KnowledgeCastingMode.REASSIGN_AUTO &&
                KnowledgeVoiceWorkflow.castAccess(row, verified, options.mode,
                    autoSelected = row.id in options.autoRoleIds, explicitChoice = true).editable
            val keys = if (canOffer || options.mode == KnowledgeCastingMode.REASSIGN_AUTO && accessById.getValue(row.id).editable)
                local.filter { KnowledgeVoiceAssignment.isEligible(input.role, it, options) }.map { it.key }
                else emptyList()
            val reason = if (input.locked && canOffer && keys.isNotEmpty())
                "当前配音不变；进入查看与调整，明确选择此角色的新音色。" else entry.reason
            KnowledgeVoiceWorkflow.CastDecision(id, keys, entry.proposedVoiceKey, reason,
                entry.status !in setOf(KnowledgeCastingStatus.ASSIGNED, KnowledgeCastingStatus.REUSED))
        }
        val proposedRows = KnowledgeVoiceWorkflow.castRows(scope, chars, decisions, catalog, explicitChoices,
            options.replaceExisting, mode = options.mode, autoRoleIds = options.autoRoleIds)
        castingLease = CastingLease(scope, chars, prepared, roleMeta, reviews, manualTags,
            catalog.associateBy { it.voice.key }, options, snapshot.observed, snapshot.verifiedKeys,
            explicitChoices, exactProposalChanges(proposedRows))
        return proposedRows
    }

    // Canonical immutable proposal bytes from the exact full-book preview.
    // UI filtering, deselection and later mutations cannot introduce an unpreviewed change.
    private fun exactProposalChanges(proposed: List<KnowledgeWorkflow.Row>): Map<KnowledgeStore.Target,KnowledgeStore.Change> {
        val changes = proposed.flatMap { it.changes }
        require(changes.map { it.target }.distinct().size == changes.size)
        return changes.associateBy { it.target }.toMap()
    }

    private fun requireExactSelectedProposal(proposed: Map<KnowledgeStore.Target,KnowledgeStore.Change>,
                                              actual: List<KnowledgeStore.Change>) {
        require(actual.isNotEmpty() && actual.map { it.target }.distinct().size == actual.size &&
            actual.all { proposed[it.target] == it }) { "所选修改已变化，请重新预览。" }
    }

    /** Runs inside KnowledgeStore's exact snapshot transaction; no engine/SDK/network lookup. */
    private fun validateCastingCommit(lease: CastingLease, changes: List<KnowledgeStore.Change>) {
        require(lease.bookKey == scope)
        requireExactSelectedProposal(lease.proposalChanges,changes)
        KnowledgeVoiceWorkflow.requireSameCastingRows(lease.roles, appDb.bookCharacterDao.characters(lease.bookKey))
        KnowledgeVoiceWorkflow.requireSameCastingMetadata(lease.roleMeta + lease.reviews + lease.manualTags,
            store.records(KnowledgeStore.ROLE_META, lease.bookKey) +
                store.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE) +
                store.records(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE))
        val validKeys = lease.prepared.validRouteKeysAtCommit()
        require(validKeys == lease.verifiedKeys) { "本地可用音色已变化，请重新预览。" }
        val changedIds = mutableSetOf<Long>()
        val newIdentities = mutableSetOf<String>()
        fun allocationIdentity(key: String) = lease.catalog[key]?.voice?.let(KnowledgeVoiceAssignment::allocationIdentity) ?: "key:$key"
        for(change in changes) {
            check(change.target.kind == KnowledgeStore.ROLE && change.target.scope == lease.bookKey)
            val after = io.legado.app.utils.GSON.fromJson(checkNotNull(change.after), BookCharacter::class.java)
            val before = lease.roles.single { it.entityUuid == after.entityUuid }
            val old = SpeechRoute.fromJson(before.speechRouteJson)
            val oldKey = old.takeIf { it.isConfigured }?.let(SpeechVoiceGroupRepository::routeKey)
            val oldVerified = oldKey != null && lease.catalog[oldKey]?.voice?.available == true &&
                old.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)
            val chosen = SpeechRoute.fromJson(after.speechRouteJson)
            val key = SpeechVoiceGroupRepository.routeKey(chosen)
            val explicit = lease.explicitChoices[before.id]
            check(KnowledgeVoiceWorkflow.castAccess(before, oldVerified, lease.options.mode,
                autoSelected = before.id in lease.options.autoRoleIds,
                explicitChoice = explicit == key).editable && chosen.isConfigured && key in validKeys)
            val source = if (lease.options.mode != KnowledgeCastingMode.REASSIGN_AUTO && key == explicit)
                SpeechRoute.SOURCE_MANUAL else SpeechRoute.SOURCE_AUTO
            check(lease.catalog.getValue(key).route.copy(source = source) == chosen &&
                allocationIdentity(key) !in lease.options.excludedAllocationIds)
            check(change.target.entityUuid == before.entityUuid && changedIds.add(before.id) &&
                after.copy(id = before.id, speechRouteJson = before.speechRouteJson, updatedAt = before.updatedAt) == before)
            if (!lease.options.allowReuse) {
                val identity = allocationIdentity(key)
                check(newIdentities.add(identity))
                // Keep every other pre-existing seat reserved, including a
                // deselected/offscreen auto role and provider aliases.
                check(lease.roles.none { other -> other.id != before.id &&
                    SpeechRoute.fromJson(other.speechRouteJson).let { it.isConfigured &&
                        (KnowledgeVoiceCatalog.physicalAllocationId(it).takeIf(String::isNotBlank)
                            ?: allocationIdentity(SpeechVoiceGroupRepository.routeKey(it))) == identity } })
            }
        }
    }

    private fun roleRows(d: KnowledgeDraft): List<KnowledgeWorkflow.Row> {
        val entries = catalog.filter { it.voice.available }.associateBy { it.voice.key }
        val overrides = manualRoleVoices.mapNotNull { (key,value) -> entries[value]?.route?.let { key to it } }.toMap()
        val proposals = KnowledgeWorkflow.roleRows(scope,d,manualRoles,overrides,
            readCutoff = book?.durChapterIndex?.minus(1))
        return proposals.map { row ->
            val index = row.id.removePrefix("role:").toIntOrNull()?.takeIf { row.id.startsWith("role:") }
                ?: return@map row
            val role = d.roles.getOrNull(index) ?: return@map row
            val hint = role.voice ?: return@map row
            val match = KnowledgeVoiceMatcher.match(hint, entries.values.map { it.voice }, role.gender,role.age)
            // Any manual replacement is explicitly selected; never overwrite a current voice implicitly.
            val keys = (match.candidates.map { it.voiceKey } + entries.keys).distinct()
            val voiceOptions = keys.mapNotNull { key -> entries[key]?.let {
                KnowledgeWorkflow.Option("voice:$key",it.option.speakerName.ifBlank { it.option.engineName },
                    "${it.option.engineName} · ${it.option.toneID}" + if (key == match.exactVoiceKey) " · 同款" else " · 本地替代")
            } }
            row.copy(details = listOf(row.details,match.reason,"请选择可用的本地音色；未选择会保留现有配音。")
                .filter(String::isNotBlank).joinToString("\n"),voiceOptions = voiceOptions)
        }
    }

    private suspend fun showPreview(resetSelection: Boolean) {
        operationTitle = state.mode.title
        val previous = selected
        val data = withContext(IO) {
            if (state.mode != KnowledgeUiMode.CASTING) {
                castingLease = null
                catalog = KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity)
            }
            when (state.mode) {
                KnowledgeUiMode.CASTING -> castingRows()
                KnowledgeUiMode.ROLES, KnowledgeUiMode.RELATIONS -> roleRows(draft ?: error("没有资料"))
                KnowledgeUiMode.VOICE_REVIEWS -> {
                    val d = draft ?: error("没有资料")
                    val list = d.voiceReviews.mapIndexed { index, review ->
                        val match = KnowledgeVoiceMatcher.match(review,catalog.map { it.voice })
                        val suggestion = suggestions["review:$index"]
                        val candidateKeys = match.candidates.map { it.voiceKey }
                        KnowledgeVoiceWorkflow.ReviewDecision(index,match.status.name,
                            if (suggestion != null) (listOf(suggestion.localKey) + candidateKeys).distinct() else candidateKeys,
                            match.reason + (suggestion?.let { "\nAI 建议：${it.reason}" } ?: ""),match.exactVoiceKey)
                    }
                    KnowledgeVoiceWorkflow.reviewRows(d,list,catalog,reviewChoices)
                }
            }
        }
        rows = data
        selected = if (resetSelection) rows.filter { it.defaultSelected }.map { it.id }.toSet()
            else previous.intersect(rows.filter { it.changes.isNotEmpty() }.map { it.id }.toSet())
        val d = draft
        val warnings = d?.issues.orEmpty().groupBy { it.message }.map { (reason, group) ->
            if (group.size == 1) "${group.first().location}：$reason"
            else "${group.size} 项：$reason（${group.take(3).joinToString("、") { it.location }} 等）"
        }.take(40).toMutableList()
        if (bookMismatch()) warnings.add("资料书名或作者与当前书籍不一致，确认时会再次提示。")
        if (d?.book?.coverage?.isNotBlank() == true) warnings.add("资料范围：${d.book.coverage}，可能含未读内容。")
        if (data.isEmpty()) warnings.add("本次没有可应用的数据，请检查资料类别或调整来源。")
        if(aiSummary.isNotBlank()) warnings.add(aiSummary)
        val castingSummary = if (state.mode == KnowledgeUiMode.CASTING) {
            val changed = data.count { it.changes.isNotEmpty() }
            listOf("本次方案：可应用 $changed 项 · 保留或待处理 ${data.size - changed} 项",
                "全部可用 ${state.voiceExclusions.size} 种 · 排除 ${state.voiceExclusions.count { it.excluded }} 种 · " +
                    if(state.preferSelectedGroups) "优先 ${state.groups.count { it.selected }} 组（不限制其它音色）" else "未设分组优先",
                castingReasonCounts.entries.joinToString(" · ") { "${it.key} ${it.value}" },
                if (changed == 0) when (castingMode()) {
                    KnowledgeCastingMode.FILL_BLANKS -> "无可补空时，返回选择重配已有自动配音或逐项换音色。"
                    KnowledgeCastingMode.REASSIGN_AUTO -> "没有符合条件的自动配音新方案。检查可用音色或排除范围；手选不受影响。"
                    KnowledgeCastingMode.REASSIGN_EXPLICIT -> "进入可调整角色，明确选择候选。锁定默认及未知旧绑定请在角色资料中处理。"
                } else "先核对候选，仅确认选中的修改；未选择的角色保持原样。")
        } else emptyList()
        state = state.copy(stage = KnowledgeUiStage.PREVIEW, groupDraft=false, castingSummary=castingSummary,
            warnings = warnings, sourceSummary = "共 ${data.size} 条候选")
        renderRows()
    }

    private fun renderRows() {
        val selectedKeys = selected
        val currentDraft = draft
        val localByKey = catalog.associateBy { it.voice.key }
        val ui = rows.map { row ->
            val roleIndex = row.id.removePrefix("role:").toIntOrNull()?.takeIf { row.id.startsWith("role:") }
            val role = roleIndex?.let { currentDraft?.roles?.getOrNull(it) }
            val relationIndex = row.id.removePrefix("relation:").toIntOrNull()?.takeIf { row.id.startsWith("relation:") }
            val relation = relationIndex?.let { currentDraft?.relations?.getOrNull(it) }
            val reviewIndex = row.id.removePrefix("review:").toIntOrNull()?.takeIf { row.id.startsWith("review:") }
            val castId = row.id.removePrefix("cast:").toLongOrNull()?.takeIf { row.id.startsWith("cast:") }
            val chosen = when {
                roleIndex != null -> manualRoleVoices[roleIndex]?.let { "voice:$it" }
                reviewIndex != null -> reviewChoices[reviewIndex]?.let { (if(it.confirmIdentity) "same:" else "similar:") + it.localKey }
                castId != null -> castingLease?.roles?.singleOrNull { it.id == castId }?.let { role ->
                    castChoices[role.entityUuid]?.takeIf { it.role == role }?.key
                }
                else -> null
            }
            val localOptions = (row.options + row.voiceOptions).map { option ->
                val realKey = option.id.removePrefix("same:").removePrefix("similar:").removePrefix("voice:")
                val voice = localByKey[realKey]
                KnowledgeUiAlternative(option.id,option.title,option.subtitle,
                    when { option.id.startsWith("same:") || option.subtitle.endsWith("同款") -> UiVoiceMatch.EXACT
                        option.id.startsWith("similar:") -> UiVoiceMatch.SIMILAR; else -> UiVoiceMatch.MANUAL },
                    playable = voice?.route?.engineType in setOf(SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN),
                    selected = option.id == chosen || roleIndex?.let { manualRoles[it]?.toString() == option.id } == true)
            }
            KnowledgeUiRow(row.id,row.title,row.subtitle,when(row.status) {
                "ADD" -> KnowledgeRowStatus.NEW; "UNCHANGED","PRESERVED" -> KnowledgeRowStatus.PRESERVE
                "CONFLICT" -> KnowledgeRowStatus.CONFLICT; "MISSING","UNRESOLVED" -> KnowledgeRowStatus.MISSING
                else -> KnowledgeRowStatus.REVIEW
            },row.id in selectedKeys, row.changes.isNotEmpty(),row.details.lines().filter(String::isNotBlank),row.evidence,
                editable = role?.let { listOf(KnowledgeUiField("name","名称",it.name), KnowledgeUiField("gender","性别",it.gender),
                    KnowledgeUiField("age","年龄",it.age),KnowledgeUiField("identity","身份",it.identity),
                    KnowledgeUiField("description","简介",it.description)) }.orEmpty() +
                    relation?.takeUnless { currentDraft?.analysisKind == "chapter_ai" }?.let { listOf(KnowledgeUiField("from","关系起点（角色名或资料标识）",it.from),
                        KnowledgeUiField("to","关系终点（角色名或资料标识）",it.to),
                        KnowledgeUiField("relationName","关系名称",it.name),KnowledgeUiField("relationType","类别",it.type),
                        KnowledgeUiField("relationDescription","补充说明",it.description)) }.orEmpty() +
                    row.manualTags?.let { listOf(KnowledgeUiField("manualTags","本机人工标签（用逗号分隔）",it)) }.orEmpty(),
                alternatives=if (castId != null && castingMode()==KnowledgeCastingMode.REASSIGN_AUTO) emptyList() else localOptions)
        }
        state = state.copy(rows=ui,canConfirm=rows.any { it.id in selected && it.changes.isNotEmpty() } &&
            rows.filter { it.id in selected }.all { selected.containsAll(it.dependencies) })
    }

    private fun select(ids: List<String>, enabled: Boolean) {
        val allowed = rows.filter { it.changes.isNotEmpty() }.map { it.id }.toSet()
        val candidates = ids.filter { it in allowed }.toSet()
        selected = if (enabled) selected + candidates + rows.filter { it.id in candidates }.flatMap { it.dependencies }
            else (selected - candidates).filterNot { id -> rows.firstOrNull { it.id == id }?.dependencies?.any { it in candidates } == true }.toSet()
        renderRows()
    }

    private fun recordAlternative(rowId: String, key: String) {
        val row = rows.firstOrNull { it.id == rowId } ?: return
        require((row.options + row.voiceOptions).any { it.id == key }) { "该候选已变化，请重新预览" }
        when {
            rowId.startsWith("role:") -> {
                val index = rowId.removePrefix("role:").toInt()
                if(key.startsWith("voice:")) manualRoleVoices[index] = key.removePrefix("voice:")
                else manualRoles[index] = key.toLong()
            }
            rowId.startsWith("review:") -> reviewChoices[rowId.removePrefix("review:").toInt()] =
                KnowledgeVoiceWorkflow.ReviewChoice(key.removePrefix("same:").removePrefix("similar:"),key.startsWith("same:"))
            rowId.startsWith("cast:") -> {
                require(castingMode() != KnowledgeCastingMode.REASSIGN_AUTO) { "自动重配请使用预览方案，逐项换音色请选择对应模式。" }
                val id = rowId.removePrefix("cast:").toLongOrNull() ?: return
                val role = castingLease?.roles?.singleOrNull { it.id == id } ?: return
                if (rows.firstOrNull { it.id == rowId }?.voiceOptions?.any { it.id == key } == true)
                    castChoices[role.entityUuid] = CastingChoice(role.copy(), key)
            }
        }
    }
    private fun editDraft(id: String, values: Map<String,String>) {
        if(id.startsWith("relation:")) {
            val index=id.removePrefix("relation:").toIntOrNull() ?: return
            val d=draft ?: return
            // Confirmed AI relationships were checked against a specific subject, predicate and object.
            // Changing those fields here invalidates the evidence; manual relationships are added in
            // the existing relation manager instead.
            if (d.analysisKind == "chapter_ai") return
            val old=d.relations.getOrNull(index) ?: return
            val relations=d.relations.toMutableList()
            relations[index]=old.copy(from=values["from"]?.trim()?.take(200) ?: old.from,
                to=values["to"]?.trim()?.take(200) ?: old.to, name=values["relationName"]?.trim()?.take(200) ?: old.name,
                type=values["relationType"]?.trim()?.take(120) ?: old.type,
                description=values["relationDescription"]?.take(2000) ?: old.description)
            draft=d.copy(relations=relations)
            return
        }
        val index = id.removePrefix("role:").toIntOrNull()?.takeIf { id.startsWith("role:") } ?: return
        val d = draft ?: return
        val existing = d.roles.getOrNull(index) ?: return
        val roles = d.roles.toMutableList()
        roles[index] = existing.copy(name = values["name"]?.trim()?.take(200) ?: existing.name,
            gender = values["gender"]?.take(32) ?: existing.gender, age=values["age"]?.take(64) ?: existing.age,
            identity=values["identity"]?.take(500) ?: existing.identity, description=values["description"]?.take(2000) ?: existing.description)
        draft=d.copy(roles=roles)
    }
    private fun applyEdits(id: String, values: Map<String,String>?, alternative: String?) = runWork("核对调整",true) {
        if(id.startsWith("linked:") || id.startsWith("tags:")) {
            val tags=values?.get("manualTags") ?: return@runWork
            val updated=withContext(IO) { KnowledgeVoiceWorkflow.manualTagChange(id,tags,catalog) }
            if(updated==null) return@runWork
            require(rows.none { it.id!=id && it.changes.any { change->change.target==updated.target } }) {
                "这个音色的人工标签已在另一条资料中调整，请修改该条资料。"
            }
            rows=rows.map { if(it.id==id) it.copy(subtitle="更新本机人工标签（保留外部测评）",
                changes=listOf(updated),manualTags=tags,details=it.details+"\n本次仅修改人工标签，不会删除任何测评。") else it }
            select(listOf(id),true)
            return@runWork
        }
        if(id.startsWith("group:")) return@runWork
        if (values != null) editDraft(id, values)
        if (alternative != null) recordAlternative(id, alternative)
        showPreview(false)
        select(listOf(id), true)
    }

    private fun bookMismatch(): Boolean {
        val d = draft ?: return false
        val current = book ?: return false
        return (d.book.title.isNotBlank() && !d.book.title.trim().equals(current.name.trim(),true)) ||
            (d.book.author.isNotBlank() && !d.book.author.trim().equals(current.author.trim(),true))
    }
    private fun loadCastingPool(): CastingPoolSnapshot {
        // Source snapshot is taken by prepareAll BEFORE the strict loader.
        // Exact guarded route identities, not enabled group membership, define availability.
        val (prepared,loaded) = PreparedCastingCatalog.prepareAll { KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity,strictIdentity=true) }
        val observed = KnowledgeVoiceCatalog.canonicalEntries(loaded).sortedBy { it.voice.key }
        val guarded = prepared.validRouteKeysAtCommit()
        val effective = observed.map { entry ->
            entry.copy(voice=entry.voice.copy(available=entry.voice.available && entry.route.isConfigured && entry.voice.key in guarded))
        }
        val validKeys = effective.filter { it.voice.available }.map { it.voice.key }.toSet()
        require(prepared.matchesSource() && guarded == validKeys) { "可用音色已变化，请重新刷新。" }
        return CastingPoolSnapshot(prepared,observed,validKeys,effective)
    }

    private fun installCastingPool(snapshot: CastingPoolSnapshot, initial: Boolean=false) {
        val previous=state.groups.associateBy { it.id }
        castingPoolSelection=snapshot
        catalog=snapshot.effective
        val choices=catalog.filter { it.voice.available }.groupBy { KnowledgeVoiceAssignment.allocationIdentity(it.voice) }
            .map { (id,aliases) ->
                val names=aliases.map { it.option.speakerName.ifBlank { it.option.engineName } }.distinct()
                val label=names.firstOrNull().orEmpty().ifBlank { "本地音色" }
                val subtitle=aliases.map { it.option.engineName }.filter(String::isNotBlank).distinct().joinToString(" · ") +
                    if(aliases.size>1) " · 同一音色 ${aliases.size} 条目录记录" else ""
                KnowledgeUiVoiceExclusion(id,label,subtitle,id in excludedAllocationIds)
            }.sortedWith(compareBy({it.label},{it.subtitle},{it.id}))
            .groupBy { it.label to it.subtitle }.values.flatMap { sameLabel ->
                // Two separate configured instances may display the same name.
                // Disambiguate by stable allocation id order, never expose the id itself.
                val sorted=sameLabel.sortedBy { it.id }
                if(sorted.size==1)sorted else sorted.mapIndexed { index,choice ->
                    choice.copy(label="${choice.label} · 实例 ${index+1}")
                }
            }
        val visibleIds=choices.map { it.id }.toSet()
        castChoices.clear();castingLease=null;castingAutoRoleIds=emptySet()
        poolCatalog=emptyList();poolKeysBySource=emptyMap();poolSourceMatches=null
        state=state.copy(groups=catalog.filter{it.voice.available}.flatMap{it.voice.enabledGroups}.distinctBy{it.id}
                .map{KnowledgeUiGroup(it.id,it.name,previous[it.id]?.selected ?: initial)},
            voiceExclusions=choices,missingExclusionCount=(excludedAllocationIds-visibleIds).size,
            canParse=choices.isNotEmpty(),poolOpen=false,poolSources=emptyList(),castingSummary=emptyList(),error="")
    }

    private fun refreshCastingGroups() = runWork("刷新本地可用音色",true) {
        installCastingPool(withContext(IO) { loadCastingPool() })
    }

    private fun openPool() = runWork("读取本地音色目录",true) {
        require(state.mode == KnowledgeUiMode.CASTING && state.stage == KnowledgeUiStage.SOURCE)
        // Current catalogue only; do not synthesize, probe or authorize a new source.
        val saved = withContext(IO) { KnowledgeVoiceCatalog.prepareSavedRecommendations() }
        poolCatalog = saved.entries.sortedBy { it.voice.key }
        poolSourceMatches = saved::matchesSource
        val sources = poolCatalog.filter { it.voice.available && it.route.isConfigured &&
            it.route.engineType == SpeechRoute.ENGINE_HTTP && it.voice.key.isNotBlank() }
            .groupBy { it.route.engineType to it.route.engineValue }.entries
            .sortedWith(compareBy({it.key.first},{it.key.second}))
        val labels = sources.map { entry ->
            entry.value.first().option.engineName.ifBlank { "已配置音源" }
        }
        poolKeysBySource = sources.mapIndexed { index, entry ->
            "source:$index" to entry.value.map { it.voice.key }.toSet()
        }.toMap()
        groupLease = null
        state = state.copy(poolOpen=true,poolSources=sources.mapIndexed { index, entry ->
            val label = labels[index]
            val shown = if(labels.count { it==label }>1) "$label · 实例 ${labels.take(index+1).count { it==label }}" else label
            KnowledgeUiPoolSource("source:$index",shown,entry.value.map { it.voice.key }.distinct().size)
        },castingSummary=emptyList(),error="")
    }

    private fun groupMetadata() = (store.records(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE) +
        store.records(KnowledgeStore.VOICE_TAGS,KnowledgeStore.GLOBAL_SCOPE)).sortedBy { it.id }

    private fun groupSnapshot(): List<Pair<Long,KnowledgeStore.VoiceGroupSnapshot>> {
        val dao=appDb.readAloudSpeakerGroupDao
        val items=dao.items().groupBy { it.groupId }
        return dao.groups().sortedBy { it.id }.map { group -> group.id to
            KnowledgeStore.VoiceGroupSnapshot(group.copy(),items[group.id].orEmpty().sortedBy { it.id }.map { it.copy() }) }
    }

    private fun previewPoolGroups() = runWork("准备推荐分组预览",true) {
        require(state.mode == KnowledgeUiMode.CASTING && state.stage == KnowledgeUiStage.SOURCE && state.poolOpen)
        val selectedSources = state.poolSources.filter { it.selected }.map { it.id }
        require(selectedSources.isNotEmpty() && selectedSources.all { it in poolKeysBySource }) { "请选择本次音色来源" }
        val keys = selectedSources.flatMap { poolKeysBySource.getValue(it) }.toSet()
        val preview = withContext(IO) {
            val metadata = groupMetadata()
            val groups = groupSnapshot()
            require(poolSourceMatches?.invoke() == true) { "音色目录已变化，请重新选择来源。" }
            val saved = KnowledgeVoiceCatalog.prepareSavedRecommendations()
            val current = saved.entries.sortedBy { it.voice.key }
            require(current == poolCatalog && keys.isNotEmpty() && current.all { it.route.engineType == SpeechRoute.ENGINE_HTTP }) {
                "音色目录已变化，请重新选择来源。"
            }
            val proposed = KnowledgeVoiceWorkflow.recommendedGroupRows(current,keys)
            require(metadata == groupMetadata() && groups == groupSnapshot() && saved.matchesSource() &&
                poolSourceMatches?.invoke() == true) { "音色资料或分组已变化，请重新预览。" }
            GroupLease(current,keys,groups,metadata,saved::matchesSource,exactProposalChanges(proposed)) to proposed
        }
        groupLease = preview.first
        catalog = preview.first.catalog
        rows = preview.second
        selected = emptySet()
        castingLease = null
        castingAutoRoleIds = emptySet()
        operationTitle = "创建推荐音色分组"
        state = state.copy(stage=KnowledgeUiStage.PREVIEW,groupDraft=true,castingSummary=listOf(
            "本次明确选择 ${selectedSources.size} 个来源 · ${keys.size} 种目录音色",
            "待创建 ${rows.count { it.changes.isNotEmpty() }} 组。仅勾选后创建停用快照；原分组和角色均不修改。",
            "创建后返回配音设置，在管理分组中明确启用，再选择使用。"),warnings=emptyList(),
            sourceSummary=operationTitle)
        renderRows()
    }

    // Group draft uses the exact captured catalogue; freshness is checked again
    // before transaction, while Room-owned groups/tags/reviews are rechecked inside.
    private fun validateGroupCommit(lease: GroupLease, changes: List<KnowledgeStore.Change>) {
        require(lease.sourceMatches() && lease.groups == groupSnapshot() && lease.metadata == groupMetadata())
        requireExactSelectedProposal(lease.proposalChanges,changes)
        val drafts = KnowledgeVoiceGroupRules.plan(lease.catalog.map { it.voice },lease.selectedKeys)
            .associateBy { it.name }
        require(changes.isNotEmpty())
        for (change in changes) {
            require(change.target.kind == KnowledgeStore.GROUP && change.target.scope == KnowledgeStore.GLOBAL_SCOPE &&
                change.before == null)
            val after = io.legado.app.utils.GSON.fromJson(checkNotNull(change.after),KnowledgeStore.VoiceGroupSnapshot::class.java)
            val expected = drafts.getValue(after.group.name)
            val memberKeys = after.items.map(SpeechVoiceGroupRepository::itemKey).sorted()
            require(change.target.name == expected.name && !after.group.enabled &&
                after.group.castingGender == expected.castingGender && memberKeys == expected.voiceKeys &&
                after.items.all { it.engineType == SpeechRoute.ENGINE_HTTP } && memberKeys.all { it in lease.selectedKeys })
        }
    }

    private fun returnFromPool() {
        rows=emptyList();selected=emptySet();groupLease=null;poolCatalog=emptyList();poolKeysBySource=emptyMap();poolSourceMatches=null
        state=state.copy(stage=KnowledgeUiStage.SOURCE,groupDraft=false,poolOpen=false,poolSources=emptyList(),
            rows=emptyList(),canConfirm=false,error="",warnings=emptyList(),castingSummary=emptyList())
    }

    private fun browseReviews(grouping: Boolean) = runWork("读取已关联音色资料",true) {
        draft=null
        operationTitle=if(grouping) "创建推荐音色分组" else "管理已关联音色资料"
        rows=withContext(IO) {
            catalog=KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity)
            if(grouping) KnowledgeVoiceWorkflow.groupRows(catalog) else KnowledgeVoiceWorkflow.linkedRows(catalog)
        }
        selected=emptySet()
        state=state.copy(stage=KnowledgeUiStage.PREVIEW,sourceSummary=operationTitle,
            warnings=listOf(if(grouping) "勾选后创建新的停用分组，不覆盖已有分组，原配音不变。"
                else "直接勾选会移除该测评关联或人工标签；进入详情编辑本机标签时只保存标签修改。所有变更均可撤销，不会删除音源或改变角色配音。"))
        renderRows()
    }
    private fun confirm() {
        if(state.stage == KnowledgeUiStage.UNDO_PREVIEW) {
            val batch = undoBatch ?: return
            runWork("正在安全撤销",false) {
                val result=withContext(IO) {
                    // Undoing a newly created group only removes that reference;
                    // no catalogue discovery is needed. Other restore paths retain their existing guard.
                    if (!batch.changes.all { it.target.kind == KnowledgeStore.GROUP && it.before == null })
                        requireRoutesAvailable(batch.changes,undo=true)
                    store.undo(batch.id,batch.scope)
                }
                require(result.applied) { result.reason }
                state=state.copy(stage=KnowledgeUiStage.RESULT,resultSummary=listOf("已撤销 ${result.count} 项。后续修改未被覆盖。"),rows=emptyList(),canConfirm=false,lastBatchId="")
            }
            return
        }
        if(state.stage != KnowledgeUiStage.PREVIEW || !state.canConfirm) return
        if(bookMismatch() && !mismatchAcknowledged) {
            alert("书籍不一致") {
                setMessage("确定将资料「${draft?.book?.title}」应用到「${book?.name}」吗？")
                yesButton { mismatchAcknowledged=true; confirm() }
                noButton()
            }
            return
        }
        runWork("正在保存已确认项目",false) {
            val result=withContext(IO) {
                val plan=KnowledgeWorkflow.preview(operationTitle.ifBlank { state.mode.title },scope,rows,selected)
                val group = if(state.groupDraft) checkNotNull(groupLease) else null
                val cast = if (state.mode == KnowledgeUiMode.CASTING && group == null) checkNotNull(castingLease) else null
                val freshCatalog = if (cast != null) {
                    check(cast.bookKey == scope && cast.options == castingOptions() && cast.prepared.matchesSource())
                    KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity, strictIdentity = true).also { current ->
                        check(cast.observedCatalogue == current.sortedBy { it.voice.key } && cast.prepared.matchesSource())
                    }
                    cast.catalog.values.toList()
                } else if(group != null) KnowledgeVoiceCatalog.prepareSavedRecommendations().entries.sortedBy { it.voice.key }
                    .also { require(it == group.catalog && group.sourceMatches()) { "音色目录已变化，请重新预览。" } }
                else null
                requireRoutesAvailable(plan.changes,undo=false,availableCatalog=freshCatalog)
                val guards = if (group == null) preparedExplicitPluginGuards(plan.changes) else {
                    // Saved HTTP-only disabled groups cannot create new plugin refs.
                    // Never call the existing dynamic plugin guard for this draft.
                    require(plan.changes.all { change -> change.target.kind == KnowledgeStore.GROUP && change.before == null &&
                        io.legado.app.utils.GSON.fromJson(checkNotNull(change.after),KnowledgeStore.VoiceGroupSnapshot::class.java)
                            .items.all { it.engineType == SpeechRoute.ENGINE_HTTP } })
                    emptyList()
                }
                store.commit(plan) {
                    if (cast != null) validateCastingCommit(cast, plan.changes)
                    if (group != null) validateGroupCommit(group,plan.changes)
                    guards.forEach { it() }
                }
            }
            require(result.applied) { result.reason }
            rows=emptyList();selected=emptySet()
            state=state.copy(stage=KnowledgeUiStage.RESULT,rows=emptyList(),canConfirm=false,lastBatchId=result.batchId,
                resultSummary=if(state.groupDraft) listOf("已创建 ${result.count} 个停用分组。",
                    "返回配音设置后刷新可用音色。若需优先使用新组，先管理并启用分组；原角色配音未修改。")
                else listOf("已保存 ${result.count} 项修改。","可在操作记录查看或撤销这批修改。"))
        }
    }

    private fun preparedExplicitPluginGuards(changes: List<KnowledgeStore.Change>): List<() -> Unit> =
        changes.flatMap { change ->
            when (change.target.kind) {
                KnowledgeStore.ROLE -> {
                    val now=change.after?.let { io.legado.app.utils.GSON.fromJson(it,io.legado.app.data.entities.BookCharacter::class.java) }
                    val old=change.before?.let { io.legado.app.utils.GSON.fromJson(it,io.legado.app.data.entities.BookCharacter::class.java) }
                    if (now==null) emptyList() else listOf(SpeechSelection.preparePluginReferenceWrite(
                        SpeechRoute.fromJson(now.speechRouteJson), old?.let { SpeechRoute.fromJson(it.speechRouteJson) }))
                }
                KnowledgeStore.GROUP -> {
                    val now=change.after?.let { io.legado.app.utils.GSON.fromJson(it,KnowledgeStore.VoiceGroupSnapshot::class.java) }
                    val old=change.before?.let { io.legado.app.utils.GSON.fromJson(it,KnowledgeStore.VoiceGroupSnapshot::class.java) }
                    val prior=old?.items.orEmpty().map { SpeechVoiceGroupRepository.itemKey(it) }.toSet()
                    if (now==null || SpeechVoiceGroupRepository.isInvalidGroup(now.group)) emptyList()
                    else now.items.filter { SpeechVoiceGroupRepository.itemKey(it) !in prior }.map { item ->
                        SpeechSelection.preparePluginReferenceWrite(SpeechRoute(engineType=item.engineType,
                            engineValue=item.engineValue,toneID=item.toneID,speakerName=item.speakerName))
                    }
                }
                else -> emptyList()
            }
        }

    private fun requireRoutesAvailable(changes: List<KnowledgeStore.Change>, undo: Boolean,
                                       availableCatalog: List<KnowledgeVoiceCatalog.Entry>? = null) {
        val verified=(availableCatalog ?: KnowledgeVoiceCatalog.load(this)).filter { it.voice.available }.associateBy { it.voice.key }
        for(change in changes) {
            val desired=if(undo) change.before else change.after
            val prior=if(undo) change.after else change.before
            if(desired==null) continue
            when(change.target.kind) {
                KnowledgeStore.ROLE -> {
                    val now=io.legado.app.utils.GSON.fromJson(desired,io.legado.app.data.entities.BookCharacter::class.java)
                    val old=prior?.let { io.legado.app.utils.GSON.fromJson(it,io.legado.app.data.entities.BookCharacter::class.java) }
                    if(now.speechRouteJson==old?.speechRouteJson) continue
                    val route=SpeechRoute.fromJson(now.speechRouteJson)
                    require(!route.isConfigured || SpeechVoiceGroupRepository.routeKey(route) in verified) {
                        "角色「${now.name}」的音色已不可用，请先检查本机音源；本批未修改。"
                    }
                }
                KnowledgeStore.GROUP -> {
                    val group=io.legado.app.utils.GSON.fromJson(desired,KnowledgeStore.VoiceGroupSnapshot::class.java)
                    require(group.items.all { SpeechVoiceGroupRepository.itemKey(it) in verified }) { "分组中的音色已变化，请重新检查候选" }
                }
                KnowledgeStore.RECORD -> if(!undo && change.after!=null) {
                    val record=io.legado.app.utils.GSON.fromJson(desired,io.legado.app.data.entities.KnowledgeRecord::class.java)
                    if(record.kind==KnowledgeStore.VOICE_REVIEW) {
                        val link=io.legado.app.utils.GSON.fromJson(record.payload,KnowledgeVoiceLink::class.java)
                        val actual=verified[link.localKey]
                        require(actual!=null && KnowledgeVoiceCatalog.sameIdentity(link.localIdentity,actual.voice.hint)) {
                            "音色身份已变化，请重新匹配；本批未修改。"
                        }
                    }
                    if(record.kind==KnowledgeStore.VOICE_TAGS) {
                        val tag=io.legado.app.utils.GSON.fromJson(record.payload,KnowledgeManualVoiceTags::class.java)
                        val actual=verified[tag.localKey]
                        require(actual!=null && KnowledgeVoiceCatalog.sameIdentity(tag.localIdentity,actual.voice.hint)) {
                            "音色身份已变化，请重新核对人工标签。"
                        }
                    }
                }
            }
        }
    }
    private fun history() = runWork("读取操作记录",true) {
        val batches=withContext(IO) { store.history(scope) }
        state=state.copy(stage=KnowledgeUiStage.HISTORY,history=batches.sortedByDescending { it.createdAt }.map {
            KnowledgeUiHistory(it.id,it.title,"${DateFormat.getDateTimeInstance().format(Date(it.createdAt))} · ${it.changes.size} 项",
                it.undoneAt==0L,if(it.undoneAt!=0L) "已撤销" else "")
        },canConfirm=false)
    }
    private fun previewUndo(id:String) = runWork("正在检查撤销是否安全",true) {
        val batch=withContext(IO) { store.history(scope).firstOrNull { it.id==id } } ?: error("操作记录不存在")
        require(batch.undoneAt==0L) { "该操作已撤销" }
        val conflicts=withContext(IO) { store.undoConflicts(batch) }.toSet()
        undoBatch=batch
        state=state.copy(stage=KnowledgeUiStage.UNDO_PREVIEW,canConfirm=conflicts.isEmpty(),
            rows=batch.changes.mapIndexed { index, change ->
                val conflict=change.target in conflicts
                val kind=when(change.target.kind) { KnowledgeStore.ROLE->"角色";KnowledgeStore.RELATION->"关系";
                    KnowledgeStore.GROUP->"音色分组";else->"资料或配置" }
                KnowledgeUiRow("undo:$index",kind,if(change.before==null) "移除本次新增项" else "恢复修改前状态",
                    if(conflict) KnowledgeRowStatus.CONFLICT else KnowledgeRowStatus.REVIEW,selected=!conflict,selectable=false,
                    details=listOf(if(conflict) "该项有后续修改，不会覆盖" else "当前状态与操作记录一致"))
            },warnings=if(conflicts.isEmpty()) emptyList() else listOf("发现 ${conflicts.size} 项后续修改。为避免音色混乱，本批暂不能撤销。"))
    }

    private fun condition(save:String) = runWork("保存 AI 附加条件",false) {
        val result=withContext(IO) { KnowledgeConditions.save(state.mode.name,scope,save) }
        require(result.applied) { result.reason }
        if(save!=state.additionalConditions) { suggestions=emptyMap();analyzedCaseIds=emptySet();aiSummary="" }
        state=state.copy(savedConditions=save,additionalConditions=save)
    }
    private fun export() = runWork("正在准备分享文件",true) {
        val json=withContext(IO) {
            if(state.mode == KnowledgeUiMode.VOICE_REVIEWS) {
                val list = store.records(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE).mapNotNull {
                    runCatching { io.legado.app.utils.GSON.fromJson(it.payload,KnowledgeVoiceLink::class.java).review }.getOrNull()
                }
                KnowledgeExporter.json(KnowledgeDraft(voiceReviews=list.map {
                    it.copy(evidence=it.evidence.orEmpty().map { e->e.copy(excerpt="", spanId="", startOffset=null, endOffset=null) })
                }))
            } else KnowledgeExporter.json(KnowledgeExporter.roles(targetBook(),appDb.bookCharacterDao.characters(scope),
                appDb.bookCharacterDao.relations(scope),KnowledgeVoiceCatalog.load(this@KnowledgeImportActivity),
                KnowledgeWorkflow.roleMeta(scope),KnowledgeWorkflow.relationMeta(scope)))
        }
        exportText=json
        saveFile.launch(if(state.mode==KnowledgeUiMode.VOICE_REVIEWS) "音色资料.json" else "角色关系资料.json")
    }
    private fun audition(key:String) {
        val realKey=key.removePrefix("same:").removePrefix("similar:").removePrefix("voice:")
        val entry=catalog.firstOrNull { it.voice.key==realKey && it.voice.available } ?: return
        if(entry.route.engineType !in setOf(SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN)) return
        audition?.cancel()
        audition=lifecycleScope.launch {
            try { VoiceSamplePlayer.play(this@KnowledgeImportActivity,entry.route) }
            catch(_:CancellationException) { }
            catch(e:Exception) { state=state.copy(error=e.message?.take(200) ?: "试听失败") }
        }
    }
    private fun back() {
        if(state.busy) return
        when(state.stage) {
            KnowledgeUiStage.SOURCE -> if(state.poolOpen) returnFromPool() else finish()
            KnowledgeUiStage.UNDO_PREVIEW -> history()
            else -> if(state.groupDraft) returnFromPool() else state=state.copy(stage=KnowledgeUiStage.SOURCE,
                rows=emptyList(),canConfirm=false,error="",warnings=emptyList(),castingSummary=emptyList())
        }
    }
    override fun onDestroy() {
        // Cancel only a preview initiated here, not unrelated playback.
        if(audition?.isActive==true) VoiceSamplePlayer.stopCurrent()
        super.onDestroy()
    }
    private fun action(action:KnowledgeUiAction) {
        if(state.busy && action != KnowledgeUiAction.CancelWork) return
        when(action) {
            KnowledgeUiAction.Back -> back()
            KnowledgeUiAction.Done -> if(state.groupDraft) returnFromPool() else finish()
            KnowledgeUiAction.ChooseFile -> chooseFile.launch(arrayOf("*/*"))
            KnowledgeUiAction.ParseSource -> parse()
            KnowledgeUiAction.AnalyzeAi -> analyze()
            KnowledgeUiAction.SelectAiModel -> selectAiModel()
            KnowledgeUiAction.SaveConditions -> condition(state.additionalConditions)
            KnowledgeUiAction.ClearConditions -> condition("")
            KnowledgeUiAction.OpenHistory -> history()
            KnowledgeUiAction.Confirm -> confirm()
            KnowledgeUiAction.CancelWork -> if(state.cancellable) work?.cancel() else Unit
            KnowledgeUiAction.Export -> export()
            KnowledgeUiAction.BrowseReviews -> browseReviews(false)
            KnowledgeUiAction.SuggestGroups -> browseReviews(true)
            KnowledgeUiAction.OpenPool -> openPool()
            KnowledgeUiAction.ClosePool -> returnFromPool()
            KnowledgeUiAction.PreviewPoolGroups -> previewPoolGroups()
            KnowledgeUiAction.ManageGroups -> manageGroupsResult.launch(Intent(this, SpeakerGroupManageActivity::class.java))
            KnowledgeUiAction.RefreshCastingPool -> refreshCastingGroups()
            KnowledgeUiAction.ToggleExclusions -> state=state.copy(exclusionsOpen=!state.exclusionsOpen)
            KnowledgeUiAction.ClearExclusions -> {
                excludedAllocationIds=emptySet();castChoices.clear();castingLease=null
                state=state.copy(voiceExclusions=state.voiceExclusions.map{it.copy(excluded=false)},missingExclusionCount=0,castingSummary=emptyList())
            }
            is KnowledgeUiAction.PreferGroupsChanged -> { castChoices.clear();castingLease=null
                state=state.copy(preferSelectedGroups=action.enabled,castingSummary=emptyList()) }
            is KnowledgeUiAction.VoiceExclusionChanged -> {
                if(state.voiceExclusions.any{it.id==action.id}) {
                    excludedAllocationIds=if(action.excluded) excludedAllocationIds+action.id else excludedAllocationIds-action.id
                    castChoices.clear();castingLease=null
                    state=state.copy(voiceExclusions=state.voiceExclusions.map{if(it.id==action.id)it.copy(excluded=action.excluded)else it},castingSummary=emptyList())
                }
            }
            is KnowledgeUiAction.PoolSourceChanged -> if(state.poolOpen && action.id in poolKeysBySource) {
                state=state.copy(poolSources=state.poolSources.map { if(it.id==action.id) it.copy(selected=action.selected) else it })
            } else Unit
            is KnowledgeUiAction.PasteSource -> {
                val bytes=action.text.toByteArray(Charsets.UTF_8)
                if(bytes.isEmpty() || bytes.size>KnowledgeInputs.MAX_FILE_BYTES) state=state.copy(error="粘贴内容为空或过大")
                else replaceSource(KnowledgeInputs.SourceFile("粘贴资料.txt",bytes))
            }
            is KnowledgeUiAction.ConditionsChanged -> {
                suggestions=emptyMap();analyzedCaseIds=emptySet();aiSummary=""
                state=state.copy(additionalConditions=action.text.take(1500))
            }
            is KnowledgeUiAction.ScopeChanged -> state=state.copy(relationScope=action.scope)
            is KnowledgeUiAction.ChapterRangeChanged -> state=state.copy(chapterStart=action.start,chapterEnd=action.end)
            is KnowledgeUiAction.AllowWebChanged -> state=state.copy(allowWeb=action.enabled)
            is KnowledgeUiAction.CastingPolicyChanged -> { castChoices.clear(); castingLease=null; castingAutoRoleIds=emptySet()
                state=state.copy(castingPolicy=action.policy,castingSummary=emptyList()) }
            is KnowledgeUiAction.AllowReuseChanged -> { castChoices.clear(); castingLease=null
                state=state.copy(allowReuse=action.enabled,castingSummary=emptyList()) }
            is KnowledgeUiAction.GroupChanged -> { castChoices.clear(); castingLease=null
                state=state.copy(groups=state.groups.map { if(it.id==action.id) it.copy(selected=action.selected) else it },castingSummary=emptyList()) }
            is KnowledgeUiAction.SelectRow -> select(listOf(action.id),action.selected)
            is KnowledgeUiAction.SelectRows -> select(action.ids,action.selected)
            is KnowledgeUiAction.EditRow -> applyEdits(action.id,action.values,null)
            is KnowledgeUiAction.ChooseAlternative -> applyEdits(action.rowId,null,action.key)
            is KnowledgeUiAction.ApplyRowEdits -> applyEdits(action.id,action.values,action.alternative)
            is KnowledgeUiAction.Audition -> audition(action.key)
            is KnowledgeUiAction.OpenUndo -> previewUndo(action.id)
        }
    }
}
