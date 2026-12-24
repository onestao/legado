package io.legado.app.ui.book.character.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class KnowledgeUiMode(val title: String) {
    ROLES("导入角色资料"), RELATIONS("分析角色关系"), VOICE_REVIEWS("导入音色资料"), CASTING("适配角色配音")
}
enum class KnowledgeUiStage { SOURCE, PREVIEW, RESULT, HISTORY, UNDO_PREVIEW }
enum class KnowledgeRowStatus(val label: String) {
    NEW("新增"), PRESERVE("保留"), REVIEW("待确认"), CONFLICT("冲突"), MISSING("未匹配")
}
enum class KnowledgeRelationScope(val label: String) { READ("已读章节"), CUSTOM("指定章节"), FULL("全书") }
enum class KnowledgeCastingPolicy(val label: String) { PRESERVE("保留现有配音"), EXACT("优先同款音色"), REASSIGN("重新分配") }
enum class KnowledgeVoiceMatch(val label: String) { EXACT("同款"), SIMILAR("相似替代"), MANUAL("本地音色") }

data class KnowledgeUiField(val key: String, val label: String, val value: String)
data class KnowledgeUiAlternative(
    val key: String,
    val title: String,
    val subtitle: String = "",
    val match: KnowledgeVoiceMatch = KnowledgeVoiceMatch.MANUAL,
    val playable: Boolean = true,
    val selected: Boolean = false
)
data class KnowledgeUiRow(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val status: KnowledgeRowStatus = KnowledgeRowStatus.REVIEW,
    val selected: Boolean = false,
    val selectable: Boolean = true,
    val details: List<String> = emptyList(),
    val evidence: List<String> = emptyList(),
    val editable: List<KnowledgeUiField> = emptyList(),
    val alternatives: List<KnowledgeUiAlternative> = emptyList()
)
data class KnowledgeUiHistory(
    val id: String, val title: String, val subtitle: String = "", val undoable: Boolean = true,
    val reason: String = ""
)
data class KnowledgeUiGroup(val id: String, val label: String, val selected: Boolean = true)
data class KnowledgeImportUiState(
    val mode: KnowledgeUiMode = KnowledgeUiMode.ROLES,
    val stage: KnowledgeUiStage = KnowledgeUiStage.SOURCE,
    val bookTitle: String = "",
    val sourceName: String = "",
    val sourceSummary: String = "",
    val modelLabel: String = "",
    val modelConfigured: Boolean = false,
    val additionalConditions: String = "",
    val savedConditions: String = "",
    val relationScope: KnowledgeRelationScope = KnowledgeRelationScope.READ,
    val chapterStart: String = "",
    val chapterEnd: String = "",
    val allowWeb: Boolean = false,
    val castingPolicy: KnowledgeCastingPolicy = KnowledgeCastingPolicy.PRESERVE,
    val allowReuse: Boolean = false,
    val groups: List<KnowledgeUiGroup> = emptyList(),
    val rows: List<KnowledgeUiRow> = emptyList(),
    val history: List<KnowledgeUiHistory> = emptyList(),
    val resultSummary: List<String> = emptyList(),
    val lastBatchId: String = "",
    val warnings: List<String> = emptyList(),
    val busy: Boolean = false,
    val cancellable: Boolean = false,
    val progressText: String = "",
    val error: String = "",
    val canParse: Boolean = false,
    val canAnalyze: Boolean = false,
    val canConfirm: Boolean = false
)
sealed interface KnowledgeUiAction {
    object Back : KnowledgeUiAction
    object ChooseFile : KnowledgeUiAction
    object ParseSource : KnowledgeUiAction
    object AnalyzeAi : KnowledgeUiAction
    object SelectAiModel : KnowledgeUiAction
    object SaveConditions : KnowledgeUiAction
    object ClearConditions : KnowledgeUiAction
    object OpenHistory : KnowledgeUiAction
    object Confirm : KnowledgeUiAction
    object CancelWork : KnowledgeUiAction
    object Done : KnowledgeUiAction
    object Export : KnowledgeUiAction
    object BrowseReviews : KnowledgeUiAction
    object SuggestGroups : KnowledgeUiAction
    data class PasteSource(val text: String) : KnowledgeUiAction
    data class ConditionsChanged(val text: String) : KnowledgeUiAction
    data class ScopeChanged(val scope: KnowledgeRelationScope) : KnowledgeUiAction
    data class ChapterRangeChanged(val start: String, val end: String) : KnowledgeUiAction
    data class AllowWebChanged(val enabled: Boolean) : KnowledgeUiAction
    data class CastingPolicyChanged(val policy: KnowledgeCastingPolicy) : KnowledgeUiAction
    data class AllowReuseChanged(val enabled: Boolean) : KnowledgeUiAction
    data class GroupChanged(val id: String, val selected: Boolean) : KnowledgeUiAction
    data class SelectRow(val id: String, val selected: Boolean) : KnowledgeUiAction
    data class SelectRows(val ids: List<String>, val selected: Boolean) : KnowledgeUiAction
    data class EditRow(val id: String, val values: Map<String, String>) : KnowledgeUiAction
    data class ApplyRowEdits(val id: String, val values: Map<String, String>?, val alternative: String?) : KnowledgeUiAction
    data class ChooseAlternative(val rowId: String, val key: String) : KnowledgeUiAction
    data class Audition(val key: String) : KnowledgeUiAction
    data class OpenUndo(val id: String) : KnowledgeUiAction
}

/** Filtering is presentation-only. Stable IDs are not displayed. Bulk selection never includes blocked rows. */
internal fun filterKnowledgeRows(rows: List<KnowledgeUiRow>, query: String, status: KnowledgeRowStatus?): List<KnowledgeUiRow> {
    val term = query.trim()
    return rows.filter { row ->
        (status == null || row.status == status) &&
            (term.isEmpty() || (listOf(row.title, row.subtitle) + row.details + row.evidence + row.editable.map { it.value } +
                row.alternatives.flatMap { listOf(it.title, it.subtitle) })
                .any { it.contains(term, ignoreCase = true) })
    }
}
internal fun selectableKnowledgeIds(rows: List<KnowledgeUiRow>): List<String> =
    rows.filter { it.selectable }.map { it.id }.distinct()

@Composable
fun KnowledgeImportScreen(state: KnowledgeImportUiState, onAction: (KnowledgeUiAction) -> Unit) {
    val style = rememberCharacterStyle()
    var paste by remember { mutableStateOf(false) }
    var editId by rememberSaveable(state.stage.name) { mutableStateOf<String?>(null) }
    var confirm by remember(state.stage) { mutableStateOf(false) }
    val stateHolder = key(state.stage.name, state.mode.name) { rememberSaveableStateHolder() }
    val editRow = state.rows.firstOrNull { it.id == editId }
    if (editRow != null && !state.busy) {
        KnowledgeRowPage(editRow, style, state.error, onAction) { editId = null }
        return
    }
    val title = when (state.stage) {
        KnowledgeUiStage.SOURCE -> state.mode.title
        KnowledgeUiStage.PREVIEW -> "核对与确认"
        KnowledgeUiStage.RESULT -> "操作结果"
        KnowledgeUiStage.HISTORY -> "操作记录"
        KnowledgeUiStage.UNDO_PREVIEW -> "撤销预览"
    }
    CharacterScaffold(
        title = title,
        subtitle = state.bookTitle,
        onBack = { if (!state.busy) onAction(KnowledgeUiAction.Back) },
        actions = {
            if (state.stage == KnowledgeUiStage.SOURCE || state.stage == KnowledgeUiStage.RESULT) {
                KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.OpenHistory) }, enabled = !state.busy) {
                    Text("操作记录", color = style.colors.accent)
                }
            }
        }
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            if (state.busy) {
                KnowledgeProgress(style)
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.progressText.ifBlank { "处理中…" }, color = style.colors.subText, modifier = Modifier.weight(1f))
                    if (state.cancellable) KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.CancelWork) }) { Text("取消操作") }
                }
            }
            if (state.error.isNotBlank()) {
                KnowledgeCard(style) {
                    Text("操作未完成", color = style.colors.danger, fontWeight = FontWeight.SemiBold)
                    Text(state.error, color = style.colors.text,
                        modifier = Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState()))
                }
            }
            // Progress is descriptive only, never advances the workflow or changes selected data.
            if (state.stage in setOf(KnowledgeUiStage.SOURCE, KnowledgeUiStage.PREVIEW, KnowledgeUiStage.RESULT)) {
                Text(when (state.stage) {
                    KnowledgeUiStage.SOURCE -> "1 / 3 · 准备资料"
                    KnowledgeUiStage.PREVIEW -> "2 / 3 · 核对预览"
                    else -> "3 / 3 · 操作结果"
                }, color = style.colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
            when (state.stage) {
                KnowledgeUiStage.SOURCE -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        KnowledgeSource(state, style, onAction) { paste = true }
                        KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.Export) }, enabled = !state.busy) {
                            Text("导出现有资料", color = style.colors.accent)
                        }
                    }
                    if (state.mode == KnowledgeUiMode.RELATIONS) {
                        KnowledgePrimary("AI 分析并预览", state.canAnalyze && !state.busy, style) {
                            onAction(KnowledgeUiAction.AnalyzeAi)
                        }
                    } else if (state.mode == KnowledgeUiMode.CASTING) {
                        KnowledgePrimary("预览配音方案", state.canParse && !state.busy, style) {
                            onAction(KnowledgeUiAction.ParseSource)
                        }
                    } else {
                        KnowledgePrimary("识别并预览", state.canParse && !state.busy, style) { onAction(KnowledgeUiAction.ParseSource) }
                        KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.AnalyzeAi) }, enabled = state.canAnalyze && !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("使用 AI 识别", color = style.colors.accent) }
                    }
                }
                KnowledgeUiStage.PREVIEW, KnowledgeUiStage.UNDO_PREVIEW -> {
                    stateHolder.SaveableStateProvider("review:${state.stage.name}") {
                        KnowledgePreview(state, style, onAction, { editId = it }, Modifier.weight(1f))
                    }
                    val undo = state.stage == KnowledgeUiStage.UNDO_PREVIEW
                    val count = KnowledgePresentationPolicy.selectedCount(state.rows.map { it.selected to it.selectable }, undo)
                    Text(if (undo) "本批可撤销 $count / ${state.rows.size} 项" else "共选择 $count 项",
                        color = style.colors.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 6.dp))
                    KnowledgePrimary(if (undo) "确认撤销整批" else "确认应用",
                        KnowledgePresentationPolicy.canConfirm(state.busy, state.canConfirm, count), style) { confirm = true }
                    KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.Back) }, enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth()) { Text("取消，返回上一步", color = style.colors.subText) }
                }
                KnowledgeUiStage.RESULT -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        KnowledgeCard(style) {
                            Text("本次操作", fontWeight = FontWeight.Bold, color = style.colors.text)
                            state.resultSummary.forEach { Text(it, color = style.colors.text) }
                            state.warnings.forEach { Text(it, color = style.colors.danger) }
                            Text("可在操作记录中查看撤销选项。", color = style.colors.subText)
                        }
                        KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.Export) }, enabled = !state.busy) {
                            Text("导出本次结果", color = style.colors.accent)
                        }
                        if (state.lastBatchId.isNotBlank()) KnowledgeTextAction(onClick = {
                            onAction(KnowledgeUiAction.OpenUndo(state.lastBatchId))
                        }, enabled = !state.busy) { Text("撤销本次操作", color = style.colors.accent) }
                    }
                    KnowledgePrimary("完成", !state.busy, style) { onAction(KnowledgeUiAction.Done) }
                }
                KnowledgeUiStage.HISTORY -> {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)) {
                        if (state.history.isEmpty()) item { Text("暂无操作记录", color = style.colors.subText) }
                        items(state.history, key = { it.id }) { entry ->
                            KnowledgeCard(style) {
                                Text(entry.title, color = style.colors.text, fontWeight = FontWeight.Bold)
                                Text(entry.subtitle, color = style.colors.subText)
                                if (entry.reason.isNotBlank()) Text(entry.reason, color = style.colors.danger)
                                KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.OpenUndo(entry.id)) },
                                    enabled = entry.undoable && !state.busy) { Text("查看撤销预览") }
                            }
                        }
                    }
                }
            }
        }
    }
    if (paste && !state.busy) {
        var input by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { paste = false }, title = { Text("粘贴资料") },
            text = {
                KnowledgeField(input, { input = it }, Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    label = "JSON、YAML 或任意文本", minLines = 4)
            },
            confirmButton = { KnowledgeTextAction(onClick = { onAction(KnowledgeUiAction.PasteSource(input)); paste = false },
                enabled = input.isNotBlank()) { Text("使用此资料") } },
            dismissButton = { KnowledgeTextAction(onClick = { paste = false }) { Text("取消") } })
    }
    if (confirm && !state.busy) {
        val undo = state.stage == KnowledgeUiStage.UNDO_PREVIEW
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text(if (undo) "撤销整批变更？" else "应用所选变更？") },
            text = { Text(if (undo) "撤销整个操作批次，不支持部分撤销。若有后续修改或音色已不可用，本批不会覆盖。"
                else "仅应用本次明确选择的 ${state.rows.count { it.selected && it.selectable }} 项。未选择的角色与音色不应受到影响。") },
            confirmButton = { KnowledgeTextAction(onClick = { confirm = false; onAction(KnowledgeUiAction.Confirm) },
                enabled = KnowledgePresentationPolicy.canConfirm(state.busy, state.canConfirm,
                    KnowledgePresentationPolicy.selectedCount(state.rows.map { it.selected to it.selectable }, undo))) {
                Text(if (undo) "确认撤销" else "确认应用")
            } },
            dismissButton = { KnowledgeTextAction(onClick = { confirm = false }) { Text("再检查一下") } })
    }
}

@Composable
private fun KnowledgeSource(state: KnowledgeImportUiState, style: CharacterStyle,
                            action: (KnowledgeUiAction) -> Unit, onPaste: () -> Unit) {
    val enabled = !state.busy
    if (state.mode == KnowledgeUiMode.ROLES || state.mode == KnowledgeUiMode.VOICE_REVIEWS) {
        KnowledgeCard(style) {
            Text("资料来源", color = style.colors.text, fontWeight = FontWeight.Bold)
            Text(state.sourceName.ifBlank { "选择文件或粘贴别人分享的资料" }, color = style.colors.subText)
            if (state.sourceSummary.isNotBlank()) Text(state.sourceSummary, color = style.colors.text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.ChooseFile) }, enabled = enabled,
                    modifier = Modifier.weight(1f)) { Text("选择文件") }
                KnowledgeOutlineAction(onClick = onPaste, enabled = enabled, modifier = Modifier.weight(1f)) { Text("粘贴文本") }
            }
            Text("直接识别支持的格式；非标准资料可使用 AI 辅助识别。", color = style.colors.subText)
        }
    }
    if (state.mode == KnowledgeUiMode.VOICE_REVIEWS) KnowledgeCard(style) {
        Text("已关联音色", fontWeight = FontWeight.Bold, color = style.colors.text)
        Text("查看外部测评来源、指标和已关联音色；也可生成停用的推荐分组。", color = style.colors.subText)
        KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.BrowseReviews) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth()) { Text("查看和管理已关联音色") }
        KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.SuggestGroups) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth()) { Text("按音色资料推荐分组") }
    }
    if (state.mode == KnowledgeUiMode.RELATIONS) KnowledgeCard(style) {
        Text("分析范围", color = style.colors.text, fontWeight = FontWeight.Bold)
        KnowledgeRelationScope.entries.forEach { scope ->
            KnowledgeChoice(scope.label, state.relationScope == scope, enabled, style) { action(KnowledgeUiAction.ScopeChanged(scope)) }
        }
        if (state.relationScope == KnowledgeRelationScope.CUSTOM) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KnowledgeField(state.chapterStart, { action(KnowledgeUiAction.ChapterRangeChanged(it, state.chapterEnd)) },
                    Modifier.weight(1f), enabled = enabled, singleLine = true, label = "起始章")
                KnowledgeField(state.chapterEnd, { action(KnowledgeUiAction.ChapterRangeChanged(state.chapterStart, it)) },
                    Modifier.weight(1f), enabled = enabled, singleLine = true, label = "结束章")
            }
        }
        if (state.relationScope == KnowledgeRelationScope.FULL) Text("可能包含未读章节的剧透。", color = style.colors.danger)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("允许联网补充资料", color = style.colors.text)
                Text("可能获得书外信息或剧透", color = style.colors.subText)
            }
            KnowledgeSwitch(state.allowWeb, { action(KnowledgeUiAction.AllowWebChanged(it)) }, enabled = enabled)
        }
    }
    if (state.mode == KnowledgeUiMode.CASTING) KnowledgeCard(style) {
        Text("处理现有配音", color = style.colors.text, fontWeight = FontWeight.Bold)
        KnowledgeCastingPolicy.entries.forEach { policy ->
            KnowledgeChoice(policy.label, state.castingPolicy == policy, enabled, style) {
                action(KnowledgeUiAction.CastingPolicyChanged(policy))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("允许不同角色共用音色", color = style.colors.text, modifier = Modifier.weight(1f))
            KnowledgeSwitch(state.allowReuse, { action(KnowledgeUiAction.AllowReuseChanged(it)) }, enabled = enabled)
        }
        if (state.groups.isNotEmpty()) {
            Text("使用的音色分组", fontWeight = FontWeight.Bold, color = style.colors.text)
            state.groups.forEach { group ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KnowledgeCheck(group.selected, { action(KnowledgeUiAction.GroupChanged(group.id, it)) }, enabled = enabled)
                    Text(group.label, color = style.colors.text)
                }
            }
        }
    }
    if (state.mode != KnowledgeUiMode.CASTING) KnowledgeCard(style) {

            Text("本功能的 AI 模型", color = style.colors.text, fontWeight = FontWeight.Medium)
            Text(state.modelLabel.ifBlank { "未选择可用模型" }, color = style.colors.subText)
            KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.SelectAiModel) }, enabled = enabled,
                modifier = Modifier.fillMaxWidth()) {
                Text(if (state.modelConfigured) "更换 AI 模型" else "选择或配置 AI 模型")
            }
            Text("只影响本功能，不改变聊天或朗读模型。", color = style.colors.subText)
    }
    KnowledgeCard(style) {
        Text("附加要求（可选）", color = style.colors.text, fontWeight = FontWeight.Bold)
        KnowledgeField(state.additionalConditions, { action(KnowledgeUiAction.ConditionsChanged(it)) },
            Modifier.fillMaxWidth(), enabled = enabled, minLines = 2,
            placeholder = "例如：保留已有配音，避免未读剧情剧透。")
        Text("默认只用于本次分析。", color = style.colors.subText)
        if (state.savedConditions.isNotBlank()) Text("已保存默认要求", color = style.colors.subText)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            KnowledgeTextAction(onClick = { action(KnowledgeUiAction.SaveConditions) }, enabled = enabled) { Text("保存为默认") }
            KnowledgeTextAction(onClick = { action(KnowledgeUiAction.ClearConditions) }, enabled = enabled) { Text("清除") }
        }
    }
    state.warnings.forEach { Text(it, color = style.colors.danger) }
}

@Composable
private fun KnowledgePreview(state: KnowledgeImportUiState, style: CharacterStyle, action: (KnowledgeUiAction) -> Unit,
                             open: (String) -> Unit, modifier: Modifier) {
    var query by rememberSaveable(state.stage.name) { mutableStateOf("") }
    var statusName by rememberSaveable(state.stage.name) { mutableStateOf<String?>(null) }
    val status = KnowledgeRowStatus.entries.firstOrNull { it.name == statusName }
    val visible = filterKnowledgeRows(state.rows, query, status)
    val selectable = selectableKnowledgeIds(visible)
    val enabled = !state.busy
    val undo = state.stage == KnowledgeUiStage.UNDO_PREVIEW
    val globalSelected = KnowledgePresentationPolicy.selectedCount(state.rows.map { it.selected to it.selectable }, undo)
    val shownSelected = KnowledgePresentationPolicy.selectedCount(visible.map { it.selected to it.selectable }, undo)
    val hiddenSelected = KnowledgePresentationPolicy.hiddenSelectedCount(globalSelected, shownSelected)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KnowledgeField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = "搜索角色、关系、音色或依据")
        val filters = listOf<KnowledgeRowStatus?>(null) + KnowledgeRowStatus.entries
        KnowledgeNativeTabs(
            labels = filters.map { type -> if (type == null) "全部 ${state.rows.size}" else
                "${type.label} ${state.rows.count { it.status == type }}" },
            selected = filters.indexOf(status).coerceAtLeast(0),
            onSelect = { statusName = filters[it]?.name },
            scrollable = true
        )
        if (undo) {
            Text("撤销为整批操作，筛选仅用于查看。", color = style.colors.subText, fontSize = 13.sp)
        } else {
            Text("当前显示 ${visible.size} 项 · 已选 $shownSelected" +
                (if (hiddenSelected > 0) " · 另有 $hiddenSelected 项在筛选之外" else ""),
                color = style.colors.subText, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.SelectRows(selectable, true)) },
                    enabled = enabled && selectable.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("全选当前") }
                KnowledgeOutlineAction(onClick = { action(KnowledgeUiAction.SelectRows(selectable, false)) },
                    enabled = enabled && selectable.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("取消当前选择") }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 8.dp)) {
            items(state.warnings) { Text(it, color = style.colors.danger) }
            if (state.stage == KnowledgeUiStage.UNDO_PREVIEW) item {
                Text("核对本批可撤销项；发现任一后续改动或冲突，本批不能撤销。", color = style.colors.subText)
            }
            if (visible.isEmpty()) item { Text("没有符合条件的项目", color = style.colors.subText) }
            items(visible, key = { it.id }) { row ->
                KnowledgeCard(style) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KnowledgeCheck(row.selected, { action(KnowledgeUiAction.SelectRow(row.id, it)) },
                            enabled = enabled && row.selectable)
                        Column(Modifier.weight(1f)) {
                            Text(row.title, fontWeight = FontWeight.Bold, color = style.colors.text)
                            Text(row.status.label, color = if (row.status == KnowledgeRowStatus.CONFLICT ||
                                row.status == KnowledgeRowStatus.MISSING) style.colors.danger else style.colors.accent,
                                fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (row.subtitle.isNotBlank()) Text(row.subtitle, color = style.colors.subText)
                            if (!row.selectable && !undo) Text("暂不可应用", color = style.colors.subText, fontSize = 12.sp)
                        }
                    }
                    row.details.take(2).forEach { Text(it, color = style.colors.subText, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    if (row.evidence.isNotEmpty()) Text("依据 ${row.evidence.size} 条", color = style.colors.subText, fontSize = 13.sp)
                    row.alternatives.firstOrNull { it.selected }?.let { chosen ->
                        Text("${chosen.match.label}：${chosen.title}", color = style.colors.accent)
                    }
                    if (row.details.isNotEmpty() || row.evidence.isNotEmpty() || row.editable.isNotEmpty() || row.alternatives.isNotEmpty()) {
                        KnowledgeTextAction(onClick = { open(row.id) }, enabled = enabled) {
                            Text(if (row.editable.isNotEmpty() || row.alternatives.isNotEmpty()) "查看与调整" else "查看详情")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KnowledgeRowPage(
    row: KnowledgeUiRow, style: CharacterStyle, error: String,
    action: (KnowledgeUiAction) -> Unit, close: () -> Unit
) {
    val originalFields = remember(row.id, row.editable) { row.editable.associate { it.key to it.value } }
    val originalCandidate = remember(row.id) { row.alternatives.firstOrNull { it.selected }?.key }
    var fields by remember(row.id, row.editable) { mutableStateOf(originalFields) }
    var candidateQuery by rememberSaveable(row.id) { mutableStateOf("") }
    var candidate by rememberSaveable(row.id) { mutableStateOf(originalCandidate) }
    var discard by remember(row.id) { mutableStateOf(false) }
    val dirty = KnowledgePresentationPolicy.hasDraftChanges(originalFields, fields, originalCandidate, candidate)
    val requestClose: () -> Unit = { if (dirty) discard = true else close() }
    CharacterBackHandler { if (!discard) requestClose() }
    val matches = remember(row.alternatives, candidateQuery) {
        row.alternatives.filter { KnowledgePresentationPolicy.nameMatches(it.title, it.subtitle, candidateQuery) }
    }
    CharacterScaffold(title = if (row.editable.isEmpty() && row.alternatives.isEmpty()) "项目详情" else "查看与调整",
        subtitle = row.title, onBack = requestClose) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    KnowledgeCard(style) {
                        Text(row.title, color = style.colors.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text(row.status.label, color = if (row.status in setOf(KnowledgeRowStatus.CONFLICT, KnowledgeRowStatus.MISSING))
                            style.colors.danger else style.colors.accent, fontWeight = FontWeight.SemiBold)
                        if (row.subtitle.isNotBlank()) Text(row.subtitle, color = style.colors.subText)
                        row.details.forEach { Text(it, color = style.colors.text) }
                    }
                }
                if (error.isNotBlank()) item {
                    KnowledgeCard(style) { Text(error, color = style.colors.danger) }
                }
                if (row.evidence.isNotEmpty()) {
                    item { Text("依据（${row.evidence.size}）", color = style.colors.text, fontWeight = FontWeight.SemiBold) }
                    items(row.evidence.size, key = { "evidence:$it" }) { index ->
                        KnowledgeCard(style) { Text(row.evidence[index], color = style.colors.text) }
                    }
                }
                if (row.editable.isNotEmpty()) {
                    item { Text("修改预览资料", fontWeight = FontWeight.SemiBold, color = style.colors.text) }
                    items(row.editable, key = { "field:${it.key}" }) { field ->
                        KnowledgeField(fields[field.key].orEmpty(), { fields = fields + (field.key to it) },
                            Modifier.fillMaxWidth(), label = field.label)
                    }
                }
                if (row.alternatives.isNotEmpty()) {
                    item {
                        Text("选择本地音色", fontWeight = FontWeight.SemiBold, color = style.colors.text)
                        row.alternatives.firstOrNull { it.key == candidate }?.let {
                            Text("当前选择：${it.title} · ${it.match.label}", color = style.colors.accent,
                                modifier = Modifier.padding(vertical = 6.dp))
                        }
                        KnowledgeField(candidateQuery, { candidateQuery = it }, Modifier.fillMaxWidth(),
                            label = "查找音色", singleLine = true)
                        Text("显示 ${matches.size} / ${row.alternatives.size} 个候选", color = style.colors.subText,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    if (matches.isEmpty()) item { Text("没有匹配的本地音色", color = style.colors.subText) }
                    // Preserve exact candidate order provided by the existing workflow; no AI score re-ranking.
                    items(matches, key = { "voice:${it.key}" }) { option ->
                        KnowledgeCard(style) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                KnowledgeRadio(selected = candidate == option.key, onClick = { candidate = option.key })
                                Column(Modifier.weight(1f).clickable { candidate = option.key }.padding(vertical = 8.dp)) {
                                    Text(option.title, fontWeight = FontWeight.Medium, color = style.colors.text)
                                    Text(option.match.label, color = style.colors.accent)
                                    if (option.subtitle.isNotBlank()) Text(option.subtitle, color = style.colors.subText)
                                }
                                KnowledgeTextAction(onClick = { action(KnowledgeUiAction.Audition(option.key)) },
                                    enabled = option.playable) { Text("试听") }
                            }
                        }
                    }
                }
            }
            val editable = row.editable.isNotEmpty() || row.alternatives.isNotEmpty()
            KnowledgePrimary(if (editable) "保存本次调整" else "关闭", true, style) {
                val edited = fields.takeIf { it != originalFields }
                val more = candidate?.takeIf { key -> row.alternatives.none { entry -> entry.selected && entry.key == key } }
                if (edited != null || more != null) action(KnowledgeUiAction.ApplyRowEdits(row.id, edited, more))
                close()
            }
            if (editable) KnowledgeTextAction(onClick = requestClose, modifier = Modifier.fillMaxWidth()) { Text("取消") }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false }, title = { Text("放弃本次调整？") },
        text = { Text("尚未保存到预览的调整将丢弃，之前确认的数据不会改变。") },
        confirmButton = { KnowledgeTextAction(onClick = { discard = false; close() }) { Text("放弃调整") } },
        dismissButton = { KnowledgeTextAction(onClick = { discard = false }) { Text("继续编辑") } }
    )
}

@Composable
private fun KnowledgeCard(style: CharacterStyle, content: @Composable ColumnScope.() -> Unit) {
    KnowledgeCardSurface(style, content)
}
@Composable
private fun KnowledgeChoice(label: String, selected: Boolean, enabled: Boolean, style: CharacterStyle, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = choose).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        KnowledgeRadio(selected, null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(label, color = style.colors.text)
    }
}
@Composable
private fun KnowledgePrimary(text: String, enabled: Boolean, style: CharacterStyle, onClick: () -> Unit) {
    KnowledgeMainAction(text, enabled, style, onClick)
}
