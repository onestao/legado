package io.legado.app.ui.book.read.config

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.window.DialogProperties
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.LegadoBackdropRegion
import io.legado.app.ui.widget.compose.rememberLegadoBackdrop
import io.legado.app.ui.widget.compose.legadoBackdropSource
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.material3.FilterChip
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import androidx.compose.foundation.layout.heightIn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechEmotion
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
fun SpeechVoiceRoutePickerDialog(
    title: String,
    groups: List<SpeechVoiceEngineGroup>,
    currentRoute: SpeechRoute,
    initialGroupKey: String? = null,
    selectActionLabel: String = "选择",
    allowSelection: Boolean = true,
    onDismiss: () -> Unit,
    onRouteSelected: (SpeechRoute) -> Unit,
    onLogin: ((SpeechVoiceEngineGroup) -> Unit)? = null,
    characterContext: CharacterVoicePickerContext? = null
) {
    if (characterContext != null) {
        CharacterVoiceDraftDialog(title, groups, currentRoute, characterContext,
            initialGroupKey, allowSelection, onDismiss, onRouteSelected)
        return
    }
    val colors = rememberSpeechVoicePickerColors()
    val initialKey = initialGroupKey?.takeIf { key -> groups.any { it.key == key } }
    var selectedGroupKey by remember(initialKey) { mutableStateOf(initialKey) }
    // Keep the local engine query and position at the dialog owner, so Back
    // from a speaker list returns to the same filtered engine list.
    var engineQuery by remember { mutableStateOf("") }
    val engineListState = rememberLazyListState()
    var appliedEngineQuery by remember { mutableStateOf("") }
    val selectedGroup = selectedGroupKey?.let { key -> groups.firstOrNull { it.key == key } }
        ?: initialKey?.let { key -> groups.firstOrNull { it.key == key } }
    var selectedEmotion by remember(selectedGroupKey, currentRoute.emotionTag) {
        mutableStateOf(selectedGroup?.emotions?.firstOrNull { it.emotionTag == currentRoute.emotionTag })
    }
    var speedTarget by remember(selectedGroupKey) { mutableStateOf<VoiceSpeedTarget?>(null) }
    val back = { if (speedTarget != null) speedTarget = null
        else if (selectedGroup != null && initialKey == null) selectedGroupKey = null else onDismiss() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LegadoComposeTheme {
        val context = LocalContext.current
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            val speedBackdrop = if (speedTarget != null) rememberLegadoBackdrop(
                allowBoundedStripCapture = true, captureRegion = LegadoBackdropRegion.CENTER) else null
            Surface(
                modifier = Modifier
                    .fillMaxSize(),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.fillMaxSize().legadoBackdropSource(speedBackdrop).background(colors.page)
                    .then(if (speedTarget != null) Modifier.semantics { hideFromAccessibility() } else Modifier)
                    .systemBarsPadding().imePadding().padding(horizontal = 16.dp)) {
                    AppChromeTopBar(selectedGroup?.title ?: title, colors.page, colors.text,
                        rememberAppManagementPalette(), back) {}
                if (selectedGroup == null) {
                    EnginePickerList(
                        groups = groups,
                        currentRoute = currentRoute,
                        colors = colors,
                        query = engineQuery,
                        onQueryChange = { engineQuery = it },
                        appliedQuery = appliedEngineQuery,
                        onQueryApplied = { appliedEngineQuery = it },
                        listState = engineListState,
                        onGroupClick = { selectedGroupKey = it.key }
                    )
                } else {
                    SpeakerPickerList(
                        group = selectedGroup,
                        currentRoute = currentRoute,
                        selectedEmotion = selectedEmotion,
                        onEmotionChange = { selectedEmotion = it },
                        colors = colors,
                        selectActionLabel = selectActionLabel,
                        allowSelection = allowSelection,
                        onBack = if (initialKey == null) ({ selectedGroupKey = null }) else onDismiss,
                        onRouteSelected = onRouteSelected,
                        onLogin = onLogin,
                        onSpeedTarget = { speedTarget = it }
                    )
                }
                }
                speedTarget?.let { target ->
                    VoiceSpeedCorrectionDialog(target, onDismiss = { speedTarget = null },
                        inlineHost = true, inlineBackdrop = speedBackdrop)
                }
            }
        }
    }
}
}

/** Only explicitly opted-in role callers enter this local draft surface.
 *  The original picker (including its management/preview lifecycle) is untouched. */
data class CharacterVoicePickerContext(
    val bookName: String,
    val characterName: String,
    val currentVoice: String,
    val source: String = "",
    val status: String = ""
)

private class RoleAuditionUiOwner {
    var attached = false
    var interactive = false
}

@Composable
private fun CharacterVoiceDraftDialog(
    title: String,
    groups: List<SpeechVoiceEngineGroup>,
    currentRoute: SpeechRoute,
    character: CharacterVoicePickerContext,
    initialGroupKey: String?,
    allowSelection: Boolean,
    onDismiss: () -> Unit,
    onRouteSelected: (SpeechRoute) -> Unit
) {
    val colors = rememberSpeechVoicePickerColors()
    val auditionContext = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val auditionOwner = remember { Any() }
    val ownerUi = remember { RoleAuditionUiOwner() }
    var auditionRoute by remember { mutableStateOf<SpeechRoute?>(null) }
    var auditionMessage by remember { mutableStateOf("") }
    fun stopAudition() { RoleVoiceAudition.stop(auditionOwner) }
    DisposableEffect(lifecycle, auditionOwner) {
        ownerUi.attached = true
        ownerUi.interactive = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> ownerUi.interactive = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    ownerUi.interactive = false
                    if (ownerUi.attached && auditionRoute != null) {
                        auditionRoute = null
                        auditionMessage = "试听已停止"
                    }
                    stopAudition()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            ownerUi.attached = false
            ownerUi.interactive = false
            lifecycle.removeObserver(observer)
            stopAudition()
        }
    }
    val initialKey = initialGroupKey?.takeIf { key -> groups.any { it.key == key } }
    var groupKey by remember { mutableStateOf(initialKey) }
    var engineQuery by remember { mutableStateOf("") }
    var speakerQuery by remember(groupKey) { mutableStateOf("") }
    var category by remember(groupKey) { mutableStateOf("") }
    var quickFilter by remember(groupKey) { mutableStateOf("") }
    var draft by remember { mutableStateOf(CharacterVoiceDraft<SpeechRoute>()) }
    var discardRequested by remember { mutableStateOf(false) }
    val group = groups.firstOrNull { it.key == groupKey }
    val previewRoute = draft.candidate ?: currentRoute
    val candidates = remember(groups, previewRoute, engineQuery) {
        visibleSpeechEngineGroups(groups, previewRoute, engineQuery)
    }
    val categories = remember(group) {
        group?.options.orEmpty().map { it.groupName }.filter { it.isNotBlank() }.distinct()
    }
    val quickFilters = remember(group) {
        buildList {
            val options = group?.options.orEmpty()
            if (options.any { it.gender == TtsSpeakerDescriptor.GENDER_FEMALE }) add("female" to "女声")
            if (options.any { it.gender == TtsSpeakerDescriptor.GENDER_MALE }) add("male" to "男声")
            if (options.any { it.gender == TtsSpeakerDescriptor.GENDER_NEUTRAL }) add("neutral" to "中性")
            if (options.any { it.styles.isNotEmpty() } || group?.emotions.orEmpty().isNotEmpty()) add("styled" to "有风格")
        }
    }
    val speakers = remember(group, speakerQuery, category, quickFilter) {
        val keyword = speakerQuery.trim()
        group?.options.orEmpty().filter { option ->
            (category.isBlank() || option.groupName == category) &&
                (keyword.isBlank() || option.matchesKeyword(keyword)) &&
                when (quickFilter) {
                    "female" -> option.gender == TtsSpeakerDescriptor.GENDER_FEMALE
                    "male" -> option.gender == TtsSpeakerDescriptor.GENDER_MALE
                    "neutral" -> option.gender == TtsSpeakerDescriptor.GENDER_NEUTRAL
                    "styled" -> option.styles.isNotEmpty() || group?.emotions.orEmpty().isNotEmpty()
                    else -> true
                }
        }
    }
    // The selected engine/speaker may disappear during a local catalog refresh.
    // Never confirm an option which is no longer present or a removed style.
    LaunchedEffect(groups, groupKey, draft.closed, allowSelection, auditionRoute) {
        if (draft.closed || !allowSelection || auditionRoute?.let { !isExactCharacterCatalogRoute(it, groups) } == true) stopAudition()
    }
    val canConfirm = allowSelection && !draft.closed && draft.candidate?.let { route ->
        isExactCharacterCatalogRoute(route, groups)
    } == true

    fun cancel() {
        stopAudition()
        if (draft.closed) return
        if (draft.needsDiscardConfirmation) discardRequested = true
        else {
            draft = draft.discard()
            onDismiss()
        }
    }
    fun back() {
        stopAudition()
        // Back from a speaker list keeps the draft and the engine query.
        if (groupKey != null && initialKey == null) groupKey = null else cancel()
    }
    fun confirm() {
        stopAudition()
        if (!canConfirm) return
        val accepted = draft.confirm() ?: return
        // Close the local transaction before invoking the caller; repeated taps
        // or re-entrant callbacks cannot deliver a second confirmation.
        draft = accepted.first
        onRouteSelected(accepted.second)
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false
    )) {
        LegadoComposeTheme {
            val context = LocalContext.current
            CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(
                fontFamily = FontFamily(context.uiTypeface())
            )) {
                Surface(color = colors.page, modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()
                        .padding(horizontal = 12.dp).testTag("character-voice-draft")) {
                        AppChromeTopBar(group?.title ?: title, colors.page, colors.text,
                            rememberAppManagementPalette(), ::back) {}
                        // Fixed search and commit controls surround the only scrolling
                        // area; the role context scrolls too when the keyboard is open.
                        Box(Modifier.fillMaxWidth().testTag("character-voice-search")) {
                            AppChromeSearch(if (group == null) engineQuery else speakerQuery,
                                if (group == null) "搜索引擎或音色" else "搜索发言人 / 分组 / 标签 / ID",
                                rememberAppManagementPalette(), {
                                if (group == null) engineQuery = it else speakerQuery = it
                            })
                        }
                        val listState = rememberLazyListState()
                        LaunchedEffect(groupKey, engineQuery, speakerQuery, category, quickFilter) { listState.scrollToItem(0) }
                        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f)
                            .testTag("character-voice-list"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)) {
                            item(key = "character_context") {
                                LegadoMiuixCard(modifier = Modifier.fillMaxWidth(), color = colors.card,
                                    contentColor = colors.text, cornerRadius = context.composeActionRadius()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(character.characterName.ifBlank { "未命名角色" }, color = colors.text,
                                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("书籍：${character.bookName.ifBlank { "书名暂不可用" }}", color = colors.subText,
                                            fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("当前：${listOf(character.currentVoice, character.source).filter { it.isNotBlank() }.joinToString(" · ")}",
                                            color = colors.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        if (character.status.isNotBlank()) Text(character.status, color = colors.subText, fontSize = 12.sp)
                                        draft.candidate?.let {
                                            Text("待确认：${speechRouteSummary(it, groups)}", color = colors.accent,
                                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                                            if (!canConfirm) Text("该音色或风格已变化，请重新选择", color = colors.danger, fontSize = 12.sp)
                                        }
                                        Text("试听不会改变配音；目前支持明确指定的 HTTP 和插件音色，在线音源可能按其配置执行接口请求。", color = colors.subText, fontSize = 12.sp)
                                    }
                                }
                            }
                            if (group == null) {
                                if (candidates.isEmpty()) item(key = "empty_engines") {
                                    Text("没有匹配的可用引擎或音色", color = colors.subText, modifier = Modifier.padding(12.dp))
                                }
                                items(candidates, key = { "engine:${it.key}" }) { item ->
                                    PickerRow(item.title, item.subtitle, routeMatchesGroup(previewRoute, item),
                                        colors, "发言人", selectedLabel = if (draft.candidate == null) "当前" else "待确认",
                                        onClick = { stopAudition(); groupKey = item.key })
                                }
                            } else {
                                if (quickFilters.isNotEmpty() || categories.size > 1) item(key = "role_filters") {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        if (quickFilters.isNotEmpty()) Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            EmotionChip("全部", quickFilter.isBlank(), colors) { quickFilter = "" }
                                            quickFilters.forEach { (key, label) ->
                                                EmotionChip(label, quickFilter == key, colors) { quickFilter = key }
                                            }
                                        }
                                        if (categories.size > 1) Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            EmotionChip("全部分组", category.isBlank(), colors) { category = "" }
                                            categories.forEach { label ->
                                                EmotionChip(label, category == label, colors) { category = label }
                                            }
                                        }
                                    }
                                }
                                if (group.warning.isNotBlank()) item(key = "group_warning") {
                                    Text(group.warning, color = colors.danger, fontSize = 12.sp)
                                }
                                if (speakers.isEmpty()) item(key = "empty_speakers") {
                                    Text("没有匹配的发言人", color = colors.subText, modifier = Modifier.padding(12.dp))
                                }
                                items(speakers, key = { "speaker:${it.key}" }) { option ->
                                    val selected = routeMatchesCharacterOption(previewRoute, group, option)
                                    val styles = characterVoiceStyles(group, option)
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        PickerRow(title = option.speakerName, subtitle = listOf(option.groupName,
                                            option.toneID, option.description).filter { it.isNotBlank() }
                                            .joinToString(" · ").ifBlank { group.title }, selected = selected,
                                            colors = colors, trailing = if (option.explicitSpeaker) "选择" else "默认",
                                            selectedLabel = if (draft.candidate == null) "当前" else "待确认",
                                            avatarPath = option.avatarPath, tags = option.tags,
                                            onClick = if (!allowSelection || draft.closed) null else ({
                                                val emotion = if (selected) styles.firstOrNull {
                                                    it.emotionTag == previewRoute.emotionTag
                                                } else if (group.hasPerSpeakerStyles) styles.firstOrNull() else null
                                                stopAudition()
                                                draft = draft.choose(option.toRoute(emotion))
                                            }))
                                        val sampleStyle = if (selected) styles.firstOrNull { it.emotionTag == previewRoute.emotionTag }
                                            else if (group.hasPerSpeakerStyles) styles.firstOrNull() else null
                                        val sampleRoute = option.toRoute(sampleStyle)
                                        if (RoleVoiceAudition.supports(sampleRoute)) {
                                            TextButton(enabled = allowSelection && !draft.closed, onClick = {
                                                if (ownerUi.attached && ownerUi.interactive && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                                    RoleVoiceAudition.toggle(auditionContext, auditionOwner, sampleRoute) { message, busy ->
                                                        if (ownerUi.attached && ownerUi.interactive) {
                                                            auditionMessage = message
                                                            if (busy) auditionRoute = sampleRoute
                                                            else if (auditionRoute == sampleRoute) auditionRoute = null
                                                        }
                                                    }
                                                }
                                            }, modifier = Modifier.heightIn(min = 48.dp).testTag("character-voice-audition:${option.key}")) {
                                                Text(if (auditionRoute == sampleRoute) "停止试听" else "试听", color = colors.accent)
                                            }
                                        }
                                        if (selected && draft.candidate != null && styles.isNotEmpty()) {
                                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 6.dp),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                EmotionChip("默认风格", previewRoute.emotionTag.isBlank(), colors) {
                                                    stopAudition()
                                                    draft = draft.choose(option.toRoute())
                                                }
                                                styles.forEach { emotion ->
                                                    EmotionChip(emotion.emotionName, previewRoute.emotionTag == emotion.emotionTag, colors) {
                                                        stopAudition()
                                                        draft = draft.choose(option.toRoute(emotion))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (auditionMessage.isNotBlank()) Text(auditionMessage, color = colors.accent, fontSize = 12.sp,
                            maxLines = 2, modifier = Modifier.fillMaxWidth().testTag("character-voice-audition-status"))
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = ::cancel, enabled = !draft.closed,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("character-voice-cancel")) {
                                Text("取消", color = colors.text)
                            }
                            TextButton(onClick = ::confirm, enabled = canConfirm,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("character-voice-confirm")) {
                                Text("确认", color = if (canConfirm) colors.accent else colors.subText)
                            }
                        }
                    }
                }
                if (discardRequested) {
                    AlertDialog(onDismissRequest = { discardRequested = false },
                        containerColor = colors.card, title = { Text("放弃音色更改？", color = colors.text) },
                        text = { Text("尚未确认的选择不会写入角色资料。", color = colors.text) },
                        confirmButton = { TextButton(onClick = {
                            discardRequested = false
                            if (!draft.closed) {
                                draft = draft.discard()
                                onDismiss()
                            }
                        }) { Text("放弃", color = colors.danger) } },
                        dismissButton = { TextButton(onClick = { discardRequested = false }) {
                            Text("继续选择", color = colors.accent)
                        } })
                }
            }
        }
    }
}

private fun characterVoiceStyles(group: SpeechVoiceEngineGroup, option: SpeechVoiceOption): List<SpeechEmotion> =
    if (group.hasPerSpeakerStyles) option.styles else group.emotions

private fun routeMatchesCharacterOption(route: SpeechRoute, group: SpeechVoiceEngineGroup,
    option: SpeechVoiceOption): Boolean {
    val style = if (route.emotionTag.isBlank()) null
        else characterVoiceStyles(group, option).firstOrNull { it.emotionTag == route.emotionTag }
            ?: return false
    return option.toRoute(style).copy(source = route.source) == route
}

/** Match every route field, including group identity and actual style, not only tone ID.
 * The caller supplies a fresh local catalog before a direct write. */
internal fun isExactCharacterCatalogRoute(route: SpeechRoute, groups: List<SpeechVoiceEngineGroup>): Boolean =
    route.isConfigured && route.source == SpeechRoute.SOURCE_MANUAL &&
        route.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN) &&
        groups.any { group -> group.options.any { routeMatchesCharacterOption(route, group, it) } }


fun speechRouteSummary(
    route: SpeechRoute,
    groups: List<SpeechVoiceEngineGroup>,
    defaultText: String = "使用默认朗读引擎",
    allCatalogGroups: List<SpeechVoiceEngineGroup> = groups
): String {
    if (!route.isConfigured) return defaultText
    val statusSuffix = if (route.engineType == SpeechRoute.ENGINE_HTTP || route.engineType == SpeechRoute.ENGINE_PLUGIN) {
        SpeechRouteAvailability.statusSuffixForDisplay(route)
    } else {
        null
    }
    val group = groups.firstOrNull {
        it.engineType == route.engineType &&
            (it.engineValue == route.engineValue ||
                (route.engineType == SpeechRoute.ENGINE_PLUGIN && it.engineValue.equals(route.engineValue, ignoreCase = true)))
    } ?: allCatalogGroups.firstOrNull {
        it.engineType == route.engineType &&
            (it.engineValue == route.engineValue ||
                (route.engineType == SpeechRoute.ENGINE_PLUGIN && it.engineValue.equals(route.engineValue, ignoreCase = true)))
    }
    if ((route.engineType == SpeechRoute.ENGINE_HTTP || route.engineType == SpeechRoute.ENGINE_PLUGIN) &&
        group == null && statusSuffix == null
    ) {
        return defaultText
    }
    if (route.toneID.isNotBlank() &&
        group != null &&
        group.options.none { it.toneID == route.toneID } &&
        statusSuffix == null
    ) {
        return defaultText
    }
    val engineName = group?.title
    val parts = buildList {
        add(engineName ?: when (route.engineType) {
            SpeechRoute.ENGINE_HTTP -> "HTTP TTS"
            SpeechRoute.ENGINE_PLUGIN -> route.engineValue.ifBlank { "插件引擎" }
            SpeechRoute.ENGINE_SYSTEM -> "系统 TTS"
            else -> "默认朗读"
        })
        route.speakerName.takeIf { it.isNotBlank() }?.let(::add)
        route.emotionName.takeIf { it.isNotBlank() }?.let(::add)
    }
    val base = parts.distinct().joinToString(" · ")
    return if (statusSuffix != null) "$base（$statusSuffix）" else base
}

fun routeMatchesGroup(route: SpeechRoute, group: SpeechVoiceEngineGroup): Boolean {
    return route.engineType == group.engineType && route.engineValue == group.engineValue
}

private fun routeMatchesOption(route: SpeechRoute, option: SpeechVoiceOption): Boolean {
    return route.engineType == option.engineType &&
            route.engineValue == option.engineValue &&
            route.toneID == option.toneID &&
            (route.toneID.isNotBlank() || route.speakerName == option.speakerName)
}

/** Search only the already supplied local groups/options. No provider call,
 * login, audition or selection side effect. Current exact group stays first
 * among matching rows; original order is stable for all other rows. */
internal fun visibleSpeechEngineGroups(groups: List<SpeechVoiceEngineGroup>, currentRoute: SpeechRoute,
    query: String): List<SpeechVoiceEngineGroup> {
    val keyword = query.trim()
    return groups.filter { group ->
        keyword.isBlank() || group.title.contains(keyword, ignoreCase = true) ||
            group.subtitle.contains(keyword, ignoreCase = true) ||
            group.options.any { it.matchesKeyword(keyword) }
    }.sortedByDescending { routeMatchesGroup(currentRoute,it) }
}

@Composable
private fun EnginePickerList(
    groups: List<SpeechVoiceEngineGroup>,
    currentRoute: SpeechRoute,
    colors: SpeechVoicePickerColors,
    query: String,
    onQueryChange: (String) -> Unit,
    appliedQuery: String,
    onQueryApplied: (String) -> Unit,
    listState: LazyListState,
    onGroupClick: (SpeechVoiceEngineGroup) -> Unit
) {
    if (groups.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("暂无朗读引擎", color = colors.subText, fontSize = 14.sp)
        }
        return
    }
    val visible = remember(groups, currentRoute, query) {
        visibleSpeechEngineGroups(groups,currentRoute,query)
    }
    LaunchedEffect(query) {
        if (query != appliedQuery) {
            listState.scrollToItem(0)
            onQueryApplied(query)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().testTag("voice-engine-search")) {
            AppChromeSearch(query, "搜索引擎或音色", rememberAppManagementPalette(), onQueryChange)
        }
        Text("可用引擎 ${visible.size} / ${groups.size}", color = colors.subText, fontSize=12.sp,
            modifier=Modifier.padding(vertical=6.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("voice-engine-list"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (visible.isEmpty()) item {
                Box(Modifier.fillMaxWidth().heightIn(min=120.dp), contentAlignment=Alignment.Center) {
                    Text("没有匹配的引擎或音色", color=colors.subText, fontSize=14.sp)
                }
            } else items(visible, key = { it.key }) { group ->
                val selected = routeMatchesGroup(currentRoute, group)
                PickerRow(
                    title = group.title,
                    subtitle = group.subtitle,
                    selected = selected,
                    colors = colors,
                    trailing = "发言人",
                    onClick = { onGroupClick(group) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerPickerList(
    group: SpeechVoiceEngineGroup,
    currentRoute: SpeechRoute,
    selectedEmotion: SpeechEmotion?,
    onEmotionChange: (SpeechEmotion?) -> Unit,
    colors: SpeechVoicePickerColors,
    selectActionLabel: String = "选择",
    allowSelection: Boolean = true,
    onBack: () -> Unit,
    onRouteSelected: (SpeechRoute) -> Unit,
    onLogin: ((SpeechVoiceEngineGroup) -> Unit)?,
    onSpeedTarget: (VoiceSpeedTarget) -> Unit
) {
    var query by remember(group.key) { mutableStateOf("") }
    var category by remember(group.key) { mutableStateOf("") }
    var quickFilter by remember(group.key) { mutableStateOf("") }
    var selectedTags by remember(group.key) { mutableStateOf(setOf<String>()) }
    var showAllTags by remember(group.key) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val metaVersion by TtsEngineMetadataStore.version.collectAsState()
    var sampleJob by remember(group.key) { mutableStateOf<Job?>(null) }
    var sampleKey by remember(group.key) { mutableStateOf<String?>(null) }
    var samplePhase by remember(group.key) { mutableStateOf<VoiceSamplePlayer.PreviewPhase?>(null) }
    var sampleGeneration by remember(group.key) { mutableStateOf(0) }
    var message by remember(group.key) { mutableStateOf("") }
    var multi by remember(group.key) { mutableStateOf(false) }
    var selected by remember(group.key) { mutableStateOf(setOf<String>()) }
    var showGroups by remember(group.key) { mutableStateOf(false) }
    var tuningOption by remember(group.key) { mutableStateOf<SpeechVoiceOption?>(null) }
    val speakerStyleSelection = remember(group.key) { mutableStateMapOf<String, SpeechEmotion?>() }
    val expandedStyleKeys = remember(group.key) { mutableStateMapOf<String, Boolean>() }

    DisposableEffect(group.key) {
        onDispose {
            sampleGeneration++
            sampleJob?.cancel()
            VoiceSamplePlayer.stopCurrent()
        }
    }

    val isPlugin = group.engineType == SpeechRoute.ENGINE_PLUGIN
    val canPreview = group.engineType == SpeechRoute.ENGINE_HTTP || isPlugin
    val usePerSpeakerStyles = group.hasPerSpeakerStyles
    val canManage = canPreview && group.options.any { it.explicitSpeaker }
    val categories = remember(group) {
        group.options.map { it.groupName }.filter { it.isNotBlank() }.distinct()
    }
    val hasFemale = remember(group) { group.options.any { it.gender == TtsSpeakerDescriptor.GENDER_FEMALE } }
    val hasMale = remember(group) { group.options.any { it.gender == TtsSpeakerDescriptor.GENDER_MALE } }
    val hasNeutral = remember(group) { group.options.any { it.gender == TtsSpeakerDescriptor.GENDER_NEUTRAL } }
    val hasStyled = remember(group) { group.options.any { it.styles.isNotEmpty() } }
    val showQuickFilters = isPlugin && group.options.count { it.explicitSpeaker } >= 2 &&
        (hasFemale || hasMale || hasNeutral || hasStyled)
    val availableTags = remember(group, showQuickFilters) {
        val excluded = if (showQuickFilters) setOf("女声", "男声", "中性") else emptySet()
        val counts = LinkedHashMap<String, Int>()
        group.options.forEach { opt ->
            opt.tags.distinct().forEach { tag ->
                val clean = tag.trim()
                if (clean.isNotEmpty() && clean !in excluded) {
                    counts[clean] = (counts[clean] ?: 0) + 1
                }
            }
        }
        counts.entries
            .sortedWith(
                compareBy<Map.Entry<String, Int>>(
                    {
                        val idx = PRIORITY_TAG_ORDER.indexOf(it.key)
                        if (idx >= 0) idx else PRIORITY_TAG_ORDER.size
                    },
                    { -it.value },
                    { it.key }
                )
            )
            .map { it.key }
    }

    val filteredOptions = remember(group, query, category, quickFilter, selectedTags) {
        val keyword = query.trim()
        val options = group.options.filter { opt ->
            val catOk = category.isBlank() || opt.groupName == category
            val filterOk = when (quickFilter) {
                "female" -> opt.gender == TtsSpeakerDescriptor.GENDER_FEMALE
                "male" -> opt.gender == TtsSpeakerDescriptor.GENDER_MALE
                "neutral" -> opt.gender == TtsSpeakerDescriptor.GENDER_NEUTRAL
                "styled" -> opt.styles.isNotEmpty()
                else -> true
            }
            val tagsOk = selectedTags.isEmpty() || selectedTags.all { needed ->
                opt.tags.any { it.equals(needed, ignoreCase = true) }
            }
            catOk && filterOk && tagsOk
        }
        if (keyword.isBlank()) {
            options
        } else {
            options.filter { it.matchesKeyword(keyword) }
        }
    }

    fun activeStyleFor(option: SpeechVoiceOption): SpeechEmotion? {
        if (!usePerSpeakerStyles) return selectedEmotion
        if (option.styles.isEmpty()) return null
        if (speakerStyleSelection.containsKey(option.key)) return speakerStyleSelection[option.key]
        if (routeMatchesOption(currentRoute, option) && currentRoute.emotionTag.isNotBlank()) {
            option.styles.firstOrNull { it.emotionTag == currentRoute.emotionTag }?.let { return it }
        }
        return option.styles.firstOrNull()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item(key = "speaker_filters") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (canManage) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    sampleGeneration++
                    sampleJob?.cancel()
                    sampleKey = null
                    multi = !multi
                    selected = emptySet()
                }) { Text(if (multi) "取消多选" else "多选", color = colors.accent) }
                if (multi) {
                    TextButton(onClick = {
                        val visible = filteredOptions.filter { it.explicitSpeaker }.map { it.key }.toSet()
                        selected = if (visible.all { it in selected }) selected - visible else selected + visible
                    }) { Text("全选筛选项", color = colors.accent) }
                    TextButton(enabled = selected.isNotEmpty(), onClick = { showGroups = true }) {
                        Text("加入分组 (${selected.size})")
                    }
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = colors.subText, fontSize = 12.sp)
        AppChromeSearch(query, "搜索发言人 / 分组 / 标签 / ID", rememberAppManagementPalette(), { query = it })
        if (multi) Text("已选 ${selected.size} 项（含其他筛选结果）", color = colors.subText, fontSize = 13.sp)
        if (group.warning.isNotBlank()) {
            Text(
                text = group.warning,
                color = colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        if (showQuickFilters) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EmotionChip("全部", quickFilter.isBlank(), colors) { quickFilter = "" }
                if (hasFemale) EmotionChip("女声", quickFilter == "female", colors) { quickFilter = "female" }
                if (hasMale) EmotionChip("男声", quickFilter == "male", colors) { quickFilter = "male" }
                if (hasNeutral) EmotionChip("中性", quickFilter == "neutral", colors) { quickFilter = "neutral" }
                if (hasStyled) EmotionChip("有风格", quickFilter == "styled", colors) { quickFilter = "styled" }
            }
        }
        if (isPlugin && availableTags.isNotEmpty()) {
            val visibleTags = if (showAllTags) availableTags else availableTags.take(12)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selectedTags.isNotEmpty()) {
                    EmotionChip("清除标签", false, colors) { selectedTags = emptySet() }
                }
                visibleTags.forEach { tag ->
                    val isSelected = tag in selectedTags
                    EmotionChip(tag, isSelected, colors) {
                        selectedTags = if (isSelected) selectedTags - tag else selectedTags + tag
                    }
                }
                if (availableTags.size > 12) {
                    EmotionChip(
                        if (showAllTags) "收起" else "更多 (${availableTags.size})",
                        showAllTags,
                        colors
                    ) { showAllTags = !showAllTags }
                }
            }
        }
        if (categories.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EmotionChip("全部分组", category.isBlank(), colors) { category = "" }
                categories.forEach { label ->
                    EmotionChip(label, category == label, colors) { category = label }
                }
            }
        }
        if (!usePerSpeakerStyles && group.emotions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EmotionChip(
                    text = "无情绪",
                    selected = selectedEmotion == null,
                    colors = colors,
                    onClick = { onEmotionChange(null) }
                )
                group.emotions.forEach { emotion ->
                    EmotionChip(
                        text = emotion.emotionName,
                        selected = selectedEmotion?.emotionTag == emotion.emotionTag,
                        colors = colors,
                        onClick = { onEmotionChange(emotion) }
                    )
                }
            }
        }
        }
        }
        if (filteredOptions.isEmpty()) item(key = "empty_speaker_results") {
            Text("没有匹配的发言人", color = colors.subText, modifier = Modifier.padding(16.dp))
        }
            items(filteredOptions, key = { it.key }) { option ->
                val activeStyle = activeStyleFor(option)
                val stylesExpanded = expandedStyleKeys[option.key] == true
                val metaSubtitle = buildList {
                    if (option.groupName.isNotBlank()) add(option.groupName)
                    if (option.toneID.isNotBlank()) add(option.toneID)
                    if (option.description.isNotBlank()) add(option.description)
                }.joinToString(" · ").ifBlank { group.title }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column {
                        Box(Modifier.fillMaxWidth()) {
                            PickerRow(
                                title = option.speakerName,
                                subtitle = metaSubtitle,
                                tags = option.tags,
                                avatarPath = option.avatarPath,
                                selected = if (multi) option.key in selected else routeMatchesOption(currentRoute, option),
                                colors = colors,
                                trailing = if (!allowSelection && !multi) "" else if (option.explicitSpeaker) selectActionLabel else "默认",
                                selectedLabel = if (multi) "已选" else "当前",
                                onClick = if (allowSelection || multi) ({
                                    if (multi) {
                                        if (option.explicitSpeaker) {
                                            selected = if (option.key in selected) selected - option.key else selected + option.key
                                        }
                                    } else if (allowSelection) onRouteSelected(option.toRoute(activeStyle))
                                }) else null
                            )
                        }
                        if (!multi && canPreview) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val speedResolution = remember(option.key, metaVersion) {
                                SpeechSpeedManager.resolve(option.toRoute(activeStyle))
                            }
                            TextButton(onClick = { onSpeedTarget(VoiceSpeedTarget(
                                route = option.toRoute(activeStyleFor(option)), engineName = group.title,
                                speakerName = option.speakerName, isDirectSystemTts = false,
                                pluginBaseSpeed = option.speed)) }) {
                                Text(
                                    if (kotlin.math.abs(speedResolution.effectiveMultiplier - 1.0f) >= 0.005f) {
                                        SpeechSpeedManager.formatMultiplier(speedResolution.effectiveMultiplier)
                                    } else {
                                        "语速"
                                    },
                                    color = if (kotlin.math.abs(speedResolution.effectiveMultiplier - 1.0f) >= 0.005f) colors.accent else colors.subText,
                                    fontSize = 11.sp
                                )
                            }
                            if (isPlugin && option.explicitSpeaker) {
                                TextButton(onClick = { tuningOption = option }) {
                                    Text("调音", color = colors.subText, fontSize = 12.sp)
                                }
                            }
                            TextButton(onClick = {
                                val generation = ++sampleGeneration
                                val stop = sampleKey == option.key
                                sampleJob?.cancel()
                                VoiceSamplePlayer.stopCurrent()
                                sampleKey = null
                                samplePhase = null
                                message = ""
                                if (!stop) {
                                    sampleKey = option.key
                                    samplePhase = VoiceSamplePlayer.PreviewPhase.SYNTHESIZING
                                    message = "正在合成：${option.speakerName}…"
                                    sampleJob = scope.launch {
                                        try {
                                            VoiceSamplePlayer.play(
                                                context = context,
                                                route = option.toRoute(activeStyle),
                                                onPhase = { phase ->
                                                    if (sampleGeneration == generation) {
                                                        samplePhase = phase
                                                        message = when (phase) {
                                                            VoiceSamplePlayer.PreviewPhase.SYNTHESIZING ->
                                                                "正在合成：${option.speakerName}…"
                                                            VoiceSamplePlayer.PreviewPhase.PLAYING ->
                                                                "播放中：${option.speakerName}"
                                                        }
                                                    }
                                                }
                                            )
                                            if (sampleGeneration == generation) {
                                                message = "试听可用：${option.speakerName}"
                                            }
                                        } catch (_: TimeoutCancellationException) {
                                            if (sampleGeneration == generation) message = "试听超时，未切换其他音色"
                                        } catch (cancelled: CancellationException) {
                                            if (sampleGeneration == generation) message = ""
                                            throw cancelled
                                        } catch (e: Throwable) {
                                            if (sampleGeneration == generation) {
                                                message = e.message?.takeIf { it.isNotBlank() }?.take(80)
                                                    ?: "此音色试听失败，请检查引擎或所选风格"
                                            }
                                        } finally {
                                            if (sampleGeneration == generation) {
                                                sampleKey = null
                                                samplePhase = null
                                            }
                                        }
                                    }
                                }
                            }) {
                                val previewLabel = when {
                                    sampleKey == option.key && samplePhase == VoiceSamplePlayer.PreviewPhase.SYNTHESIZING -> "停止"
                                    sampleKey == option.key -> "停止"
                                    else -> "试听"
                                }
                                Text(previewLabel, color = colors.accent)
                            }
                        }
                    }
                    }
                    if (!multi && usePerSpeakerStyles && option.styles.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(start = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { expandedStyleKeys[option.key] = !stylesExpanded }) {
                                Text(
                                    "风格：${activeStyle?.emotionName ?: "默认"}${if (stylesExpanded) " ▲" else " ▼"}",
                                    color = colors.accent,
                                    fontSize = 11.sp
                                )
                            }
                            if (stylesExpanded) {
                                option.styles.forEach { style ->
                                    EmotionChip(
                                        text = style.emotionName,
                                        selected = activeStyle?.emotionTag == style.emotionTag,
                                        colors = colors,
                                        onClick = { speakerStyleSelection[option.key] = style }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        if (!group.loginUrl.isNullOrBlank() && onLogin != null) {
            item(key = "speaker_login") {
            Surface(
                onClick = { onLogin(group) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                color = colors.accent.copy(alpha = 0.11f),
                shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.28f))
            ) {
                Text(
                    text = "登录 / 刷新授权",
                    color = colors.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
                )
            }
        }
            }
    }
        if (showGroups) {
            VoiceCatalogGroupDialog(group, selected, onDismiss = { showGroups = false }) { count ->
                message = if (count > 0) "已加入 $count 个发言人" else "选中的发言人已在分组中"
                showGroups = false
                selected = emptySet()
                multi = false
            }
        }
        tuningOption?.let { opt ->
            TtsSpeakerTuningDialog(
                engineCode = opt.engineValue,
                speakerCode = opt.toneID,
                speakerName = opt.speakerName,
                sampleRate = opt.sampleRate,
                description = opt.description,
                initialSpeed = opt.speed,
                initialPitch = opt.pitch,
                initialVolume = opt.volume,
                onDismiss = { tuningOption = null },
                onSaved = { tuningOption = null }
            )
        }

}

private val PRIORITY_TAG_ORDER = listOf(
    "Fish官方", "官方", "专业", "可放心使用", "克隆", "生成", "手动",
    "儿童", "年轻", "中年", "年长"
)

private fun SpeechVoiceOption.matchesKeyword(keyword: String): Boolean {
    return speakerName.contains(keyword, ignoreCase = true) ||
        groupName.contains(keyword, ignoreCase = true) ||
        toneID.contains(keyword, ignoreCase = true) ||
        engineName.contains(keyword, ignoreCase = true) ||
        description.contains(keyword, ignoreCase = true) ||
        tags.any { it.contains(keyword, ignoreCase = true) }
}

@Composable
private fun PickerRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    colors: SpeechVoicePickerColors,
    trailing: String,
    selectedLabel: String = "当前",
    avatarPath: String = "",
    tags: List<String> = emptyList(),
    onClick: (() -> Unit)?
) {
    LegadoMiuixCard(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        color = if (selected) colors.accent.copy(alpha = 0.14f) else colors.card,
        contentColor = colors.text,
        cornerRadius = LocalContext.current.composeActionRadius()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (avatarPath.isNotBlank()) {
                PluginAvatarThumbnail(avatarPath = avatarPath, size = 32.dp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = colors.text,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = colors.subText,
                        fontSize = 11.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
                if (tags.isNotEmpty()) {
                    Text(
                        text = tags.take(6).joinToString(" · "),
                        color = colors.accent.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Text(
                text = if (selected) selectedLabel else trailing,
                color = if (selected) colors.accent else colors.subText,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

@Composable
private fun EmotionChip(
    text: String,
    selected: Boolean,
    colors: SpeechVoicePickerColors,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) colors.accent.copy(alpha = 0.14f) else colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.stroke)
    ) {
        Text(
            text = text,
            color = if (selected) colors.accent else colors.text,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

private data class SpeechVoicePickerColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberSpeechVoicePickerColors(): SpeechVoicePickerColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    return SpeechVoicePickerColors(
        page = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = Color(if (night) 0x26ffffff else 0x18000000),
        accent = Color(context.accentColor),
        danger = Color(0xffff5555.toInt())
    )
}
