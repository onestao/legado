package io.legado.app.ui.book.character.compose

import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiTopBar
import top.yukonga.miuix.kmp.basic.IconButton as MiIconButton
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.ui.widget.compose.releaseComposeImage
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.character.CharacterVoicePresentation
import io.legado.app.help.character.CharacterListFilter
import io.legado.app.help.character.filteredCharacterRoles
import io.legado.app.help.readaloud.speech.SpeechEmotion
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.help.config.AppConfig
import io.legado.app.help.glide.ImageLoader
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.rememberThemeUiPalette
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.ui.book.read.config.SpeechVoiceRoutePickerDialog
import io.legado.app.ui.book.read.config.CharacterVoicePickerContext
import io.legado.app.ui.book.character.CharacterVoiceWriteTarget
import io.legado.app.ui.book.read.config.speechRouteSummary
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.readableForeground
import io.legado.app.ui.widget.compose.LegadoMiuixSlider
import io.legado.app.utils.ColorUtils
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
data class CharacterColors(
    val accent: Color,
    val page: Color,
    val card: Color,
    val cardAlt: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val danger: Color
)

@Immutable
data class CharacterStyle(
    val colors: CharacterColors,
    val radius: androidx.compose.ui.unit.Dp = 22.dp,
    val smallRadius: androidx.compose.ui.unit.Dp = 14.dp
)

@Stable
@Composable
fun rememberCharacterStyle(): CharacterStyle {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    // Observe preferences in both current and newly selected themes.
    val design = rememberUiDesignSettings()
    val palette = rememberThemeUiPalette()
    val designColors = context.uiDesignColorSchemeOrNull(design, night)
    if (designColors != null) {
        return CharacterStyle(
            colors = CharacterColors(
                accent = designColors.primary,
                page = designColors.background,
                card = designColors.surfaceContainerLow,
                cardAlt = designColors.surfaceVariant,
                text = designColors.onSurface,
                subText = designColors.onSurfaceVariant,
                stroke = Color(palette.dividerColor),
                danger = designColors.error
            ),
            radius = context.composePanelRadius(),
            smallRadius = context.composeActionRadius()
        )
    }
    val accent = context.accentColor
    val page = ContextCompat.getColor(context, if (night) R.color.md_grey_900 else R.color.white)
    val card = if (night) 0xff202329.toInt() else 0xfff7f8fb.toInt()
    val cardAlt = ColorUtils.blendColors(card, accent, if (night) 0.18f else 0.08f)
    val text = readableForeground(Color(card), Color(context.primaryTextColor))
    val subText = readableForeground(Color(card), Color(context.secondaryTextColor))
    val stroke = if (night) 0x26ffffff else 0x17000000
    return CharacterStyle(
        colors = CharacterColors(
            accent = Color(accent),
            page = Color(page),
            card = Color(card),
            cardAlt = Color(cardAlt),
            text = text,
            subText = subText,
            stroke = Color(stroke),
            danger = Color(0xffe34f4f.toInt())
        ),
        radius = context.composePanelRadius(),
        smallRadius = context.composeActionRadius()
    )
}

internal fun CharacterStyle.toCharacterMiuixPalette(): LegadoMiuixPalette {
    return LegadoMiuixPalette(
        accent = colors.accent,
        surface = colors.page,
        surfaceVariant = colors.cardAlt,
        primaryText = colors.text,
        secondaryText = colors.subText,
        danger = colors.danger,
        onAccent = readableForeground(colors.accent, colors.text),
        panelRadius = radius,
        actionRadius = smallRadius
    )
}

data class CharacterEditDraft(
    val name: String = "",
    val avatar: String = "",
    val gender: String = BookCharacter.GENDER_UNKNOWN,
    val age: String = "",
    val roleLevel: Int = BookCharacter.ROLE_NORMAL,
    val identity: String = "",
    val skills: String = "",
    val attributes: String = "",
    val appearance: String = "",
    val personality: String = "",
    val biography: String = "",
    val speechRouteJson: String = "",
    val voiceSelectionChanged: Boolean = false,
    val roleLevelSelected: Boolean = false
)

data class CharacterSpeechEngineUi(
    val group: SpeechVoiceEngineGroup
) {
    val key: String get() = group.key
    val name: String get() = group.title
    val subtitle: String get() = group.subtitle
    val engineType: String get() = group.engineType
    val engineValue: String get() = group.engineValue
    val options: List<SpeechVoiceOption> get() = group.options
    val emotions: List<SpeechEmotion> get() = group.emotions
}

data class RelationEditDraft(
    val id: Long = 0L,
    val fromCharacterId: Long = 0L,
    val toCharacterId: Long = 0L,
    val relationName: String = "",
    val relationType: String = "",
    val description: String = "",
    val strength: Int = 50,
    val sortOrder: Int = 0
)

fun BookCharacter.toDraft(): CharacterEditDraft = CharacterEditDraft(
    name = name,
    avatar = avatar,
    gender = gender,
    age = BookCharacterProfileMeta.ageOf(this),
    roleLevel = roleLevel,
    identity = identity,
    skills = skills,
    attributes = BookCharacterProfileMeta.attributesWithoutAge(attributes),
    appearance = appearance,
    personality = personality,
    biography = biography,
    speechRouteJson = speechRouteJson
)

fun BookCharacter.summaryText(): String = listOf(
    identity,
    skills,
    BookCharacterProfileMeta.attributesWithoutAge(attributes)
)
    .map { it.trim() }
    .filter { it.isNotBlank() }
    .joinToString(" · ")
    .ifBlank { "点击查看角色卡片" }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CharacterScaffold(
    title: String,
    subtitle: String = "",
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable () -> Unit
) {
    val style = rememberCharacterStyle()
    Column(Modifier.fillMaxSize().background(style.colors.page)) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            val backIcon: @Composable () -> Unit = {
                val icon: @Composable () -> Unit = {
                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back), tint = style.colors.text)
                }
                if (knowledgeUsesMiuix()) MiIconButton(onClick = onBack, modifier = Modifier.size(48.dp),
                    minWidth = 48.dp, minHeight = 48.dp, content = icon)
                else IconButton(onClick = onBack, modifier = Modifier.size(48.dp), content = icon)
            }
            if (knowledgeUsesMiuix()) {
                MiTopBar(title = title, color = style.colors.page, titleColor = style.colors.text,
                    navigationIcon = backIcon, actions = actions, defaultWindowInsetsPadding = false)
            } else {
                TopAppBar(title = { Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = backIcon, actions = actions, windowInsets = WindowInsets(0,0,0,0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = style.colors.page, titleContentColor = style.colors.text,
                        navigationIconContentColor = style.colors.text, actionIconContentColor = style.colors.accent))
            }
            if (subtitle.isNotBlank()) Text(
                subtitle, color = style.colors.subText, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CharacterManageScreen(
    bookName: String,
    characters: List<BookCharacter>,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpenCard: (BookCharacter) -> Unit,
    onEdit: (BookCharacter) -> Unit,
    onDelete: (BookCharacter) -> Unit,
    onOpenRelations: () -> Unit,
    onBatchCasting: () -> Unit = {},
    onImportKnowledge: () -> Unit = {},
    voiceInfo: Map<Long, CharacterVoicePresentation> = emptyMap(),
    chapterCounts: Map<Long, Int> = emptyMap(),
    onOpenVoice: ((BookCharacter) -> Unit)? = null
) {
    val style = rememberCharacterStyle()
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(CharacterListFilter.ALL.name) }
    val filters = CharacterListFilter.entries
    val filter = filters.firstOrNull { it.name == filterName } ?: CharacterListFilter.ALL
    val counts = remember(characters, chapterCounts, voiceInfo) {
        filters.map { filteredCharacterRoles(characters, chapterCounts, voiceInfo, it, "").size }
    }
    val visible = remember(characters, chapterCounts, voiceInfo, filter, query) {
        filteredCharacterRoles(characters, chapterCounts, voiceInfo, filter, query)
    }
    val labels = listOf("全部", "本章", "配音待查", "主角", "重要", "普通")
    val listState = rememberLazyListState()
    var initialListFilter by remember { mutableStateOf(false) }
    LaunchedEffect(filterName, query) {
        if (initialListFilter && visible.isNotEmpty()) listState.scrollToItem(0)
        initialListFilter = true
    }
    CharacterScaffold(title = "角色库", subtitle = bookName, onBack = onBack) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("全书 ${characters.size} 人", color = style.colors.text,
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (chapterCounts.isEmpty()) "本章暂无已确认角色"
                            else "本章 ${chapterCounts.size} 人 · ${chapterCounts.values.sum()} 片段",
                            color = style.colors.subText, fontSize = 12.sp)
                    }
                    KnowledgeOutlineAction(onClick = onAdd, modifier = Modifier.testTag("role-library-add")) { Text("+ 添加") }
                }
                KnowledgeField(query, { query = it }, Modifier.fillMaxWidth().testTag("role-library-search"),
                    singleLine = true, placeholder = "搜索角色、身份或音色")
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    KnowledgeTextAction(onClick = onBatchCasting, modifier = Modifier.testTag("role-library-batch")) { Text("批量配音") }
                    KnowledgeTextAction(onClick = onOpenRelations, modifier = Modifier.testTag("role-library-relations")) { Text("关系网") }
                    KnowledgeTextAction(onClick = onImportKnowledge, modifier = Modifier.testTag("role-library-import")) { Text("导入／分享") }
                }
            }
            KnowledgeNativeTabs(
                labels = labels.zip(counts).map { (label, count) -> "$label $count" },
                selected = filters.indexOf(filter), onSelect = { filterName = filters[it].name },
                scrollable = true, modifier = Modifier.testTag("role-library-filters")
            )
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("role-library-list"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (visible.isEmpty()) {
                    item {
                        EmptyCharacterCard(when {
                            query.isNotBlank() -> "没有匹配角色，请修改搜索词。"
                            characters.isEmpty() -> "还没有角色，先添加主角或重要角色。"
                            filter == CharacterListFilter.CHAPTER -> "本章暂无已确认的角色；识别完成后刷新。"
                            filter == CharacterListFilter.VOICE -> "没有需要关注的配音。"
                            else -> "这个分类还没有角色。"
                        })
                    }
                } else items(visible, key = { it.id }) { character ->
                    CharacterListCard(character, { onOpenCard(character) }, { onEdit(character) }, { onDelete(character) },
                        voice = voiceInfo[character.id], chapterCount = chapterCounts[character.id] ?: 0,
                        onOpenVoice = onOpenVoice?.takeIf { BookCharacter.validEntityUuid(character.entityUuid) }
                            ?.let { open -> { open(character) } })
                }
            }
        }
    }
}

@Composable
fun CharacterListCard(
    character: BookCharacter,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    voice: CharacterVoicePresentation? = null,
    chapterCount: Int = 0,
    onOpenVoice: (() -> Unit)? = null
) {
    val style = rememberCharacterStyle()
    val binding = voice ?: CharacterVoicePresentation("配音状态待加载")
    LegadoMiuixCard(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick)
            .testTag("role-library-row:${character.id}"),
        color = style.colors.card, contentColor = style.colors.text, cornerRadius = style.radius,
        insidePadding = PaddingValues(0.dp)
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            CharacterAvatar(character.avatar, character.displayName(), 38)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(character.displayName(), color = style.colors.text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(character.roleLevelDisplay(), "本章 ${chapterCount} 段".takeIf { chapterCount > 0 }.orEmpty(),
                    character.genderLabel().takeUnless { it == "未知" }.orEmpty(),
                    BookCharacterProfileMeta.ageOf(character)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = style.colors.subText, fontSize = 11.sp, maxLines = 2)
                Text(listOf(binding.voice, binding.source).filter { it.isNotBlank() }.joinToString(" · "),
                    color = style.colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val voiceStatus = listOf(binding.status, "本书同音色".takeIf { binding.shared }.orEmpty())
                    .filter { it.isNotBlank() }.joinToString(" · ")
                if (voiceStatus.isNotBlank()) Text(voiceStatus,
                    color = if (binding.needsAttention) style.colors.accent else style.colors.subText,
                    fontSize = 11.sp, maxLines = 2)
                character.identity.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = style.colors.subText, fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            var expanded by remember(character.id) { mutableStateOf(false) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (onOpenVoice != null) {
                    KnowledgeTextAction(onClick = onOpenVoice,
                        modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
                            .testTag("role-library-voice:${character.id}")) {
                        Text("选择音色", color = style.colors.accent, fontSize = 12.sp, maxLines = 2)
                    }
                }
                KnowledgeTextAction(onClick = { expanded = true },
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("更多", color = style.colors.subText) }
            }
            if (expanded) {
                CharacterMoreDialog(character = character, onDismiss = { expanded = false },
                    onEdit = { expanded = false; onEdit() }, onDelete = { expanded = false; onDelete() })
            }
        }
    }
}

@Composable
private fun CharacterMoreDialog(
    character: BookCharacter,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val style = rememberCharacterStyle()
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(style.radius),
        containerColor = style.colors.card,
        title = { Text(character.displayName(), color = style.colors.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MoreActionRow("编辑角色", "修改头像、身份、技能和生平", onEdit)
                MoreActionRow("删除角色", "同时删除与此角色相关的关系", onDelete, danger = true)
            }
        },
        confirmButton = { KnowledgeTextAction(onClick = onDismiss) { Text("关闭", color = style.colors.accent) } }
    )
}

@Composable
private fun MoreActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    danger: Boolean = false
) {
    val style = rememberCharacterStyle()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = if (danger) style.colors.danger.copy(alpha = 0.09f) else style.colors.page,
        shape = RoundedCornerShape(style.smallRadius)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, color = if (danger) style.colors.danger else style.colors.text, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = style.colors.subText, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

@Composable
internal fun CharacterCardScreen(
    character: BookCharacter?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    speechEngines: List<CharacterSpeechEngineUi> = emptyList(),
    allCatalogSpeechEngines: List<CharacterSpeechEngineUi> = speechEngines,
    onSpeechRouteChange: (CharacterVoiceWriteTarget, String) -> Unit = { _, _ -> },
    openVoicePickerRequested: Boolean = false,
    onVoicePickerRequestConsumed: () -> Unit = {},
    onVoicePickerVisibilityChanged: (Any, Boolean) -> Unit = { _, _ -> },
    voiceInfo: CharacterVoicePresentation? = null,
    bookName: String = "",
    voiceWriteInProgress: Boolean = false,
    readOnlyMissingBook: Boolean = false
) {
    val style = rememberCharacterStyle()
    CharacterScaffold(
        title = "角色资料",
        onBack = onBack,
        actions = {
            KnowledgeTextAction(onClick = onEdit, enabled = character != null && !readOnlyMissingBook) {
                Text("编辑", color = if (character == null || readOnlyMissingBook) style.colors.subText else style.colors.accent)
            }
        }
    ) {
        if (character == null) {
            EmptyCharacterCard("角色不存在")
            return@CharacterScaffold
        }
        var expandedProfile by rememberSaveable(character.entityUuid, character.id) { mutableStateOf(false) }
        val details = character.profileDetails()
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 8.dp, 12.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Both visual cards belong to the first lazy item: the existing
            // one-shot picker owner/effect is mounted even on a short viewport
            // before the voice card itself scrolls into view.
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (readOnlyMissingBook) {
                        // The picker owner leaves composition (its existing
                        // dispose releases any visible lease). Never mount a
                        // new picker or default-reset action in this view.
                        Text("书籍记录已不存在，角色资料仅供查看。",
                            color = style.colors.accent, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().testTag("role-profile-read-only"))
                    }
                    CharacterHeroCard(character, bookName)
                    if (readOnlyMissingBook) {
                        Surface(modifier = Modifier.fillMaxWidth().testTag("role-profile-voice"),
                            color = style.colors.card, shape = RoundedCornerShape(style.radius)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("角色配音", color = style.colors.subText, fontSize = 12.sp)
                                Text(if (character.speechRouteJson.isNotBlank())
                                    "已保存的配音记录仍保留，当前无法验证。"
                                    else "未单独绑定音色，当前无法确认默认音色。",
                                    color = style.colors.text, fontSize = 14.sp)
                                Text("书籍恢复前不能编辑、选择音色或恢复默认。",
                                    color = style.colors.subText, fontSize = 12.sp)
                            }
                        }
                    } else {
                        CharacterSpeechRouteQuickSwitch(
                            character = character,
                            bookName = bookName,
                            voiceWriteInProgress = voiceWriteInProgress,
                            speechEngines = speechEngines,
                            allCatalogSpeechEngines = allCatalogSpeechEngines,
                            onChange = onSpeechRouteChange,
                            openPickerRequested = openVoicePickerRequested,
                            onPickerRequestConsumed = onVoicePickerRequestConsumed,
                            onPickerVisibilityChanged = onVoicePickerVisibilityChanged,
                            voiceInfo = voiceInfo
                        )
                    }
                }
            }
            item {
                KnowledgeOutlineAction(onClick = { expandedProfile = !expandedProfile },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("role-profile-expand")) {
                    Text(if (expandedProfile) "收起角色资料" else "展开角色资料 · ${details.size} 项")
                }
            }
            if (expandedProfile) item { CharacterProfileDetails(details, readOnlyMissingBook) }
        }
    }
}

private fun BookCharacter.roleLevelDisplay(): String = roleLabel() + " · " + when(roleLevelSource) {
    BookCharacter.ROLE_LEVEL_SOURCE_MANUAL -> "手动"
    BookCharacter.ROLE_LEVEL_SOURCE_AI -> "AI建议"
    BookCharacter.ROLE_LEVEL_SOURCE_IMPORTED -> "导入"
    else -> "来源未记录"
}

private fun BookCharacter.profileDetails(): List<Pair<String,String>> = listOf(
    "身份" to identity, "技能" to skills, "属性" to attributes, "形象描述" to appearance,
    "性格描述" to personality, "角色生平" to biography
).filter { it.second.isNotBlank() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterHeroCard(character: BookCharacter, bookName: String) {
    val style = rememberCharacterStyle()
    LegadoMiuixCard(modifier = Modifier.fillMaxWidth(), color = style.colors.card, contentColor = style.colors.text,
        cornerRadius = style.radius, insidePadding = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CharacterAvatar(character.avatar, character.displayName(), 52)
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(character.displayName(), color = style.colors.text, fontSize = 20.sp,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(character.roleLevelDisplay(), color = style.colors.subText, fontSize = 13.sp)
                    Text("书籍：${bookName.ifBlank { "书名暂不可用" }}", color = style.colors.subText,
                        fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        character.genderLabel().takeUnless { it == "未知" }?.let { InfoPill(it, 72.dp) }
                        BookCharacterProfileMeta.ageOf(character).takeIf { it.isNotBlank() }?.let { InfoPill(it, 88.dp) }
                    }
                }
            }
            character.identity.takeIf { it.isNotBlank() }?.let {
                Text(it, color = style.colors.text, fontSize = 14.sp, lineHeight = 20.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private class OpenCharacterVoiceDraft(
    val target: CharacterVoiceWriteTarget,
    val route: SpeechRoute,
    val context: CharacterVoicePickerContext,
    val resetOnly: Boolean
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterSpeechRouteQuickSwitch(
    character: BookCharacter,
    bookName: String,
    speechEngines: List<CharacterSpeechEngineUi>,
    allCatalogSpeechEngines: List<CharacterSpeechEngineUi> = speechEngines,
    onChange: (CharacterVoiceWriteTarget, String) -> Unit,
    openPickerRequested: Boolean = false,
    onPickerRequestConsumed: () -> Unit = {},
    onPickerVisibilityChanged: (Any, Boolean) -> Unit = { _, _ -> },
    voiceInfo: CharacterVoicePresentation? = null,
    voiceWriteInProgress: Boolean = false
) {
    val style = rememberCharacterStyle()
    val speechRouteJson = character.speechRouteJson
    val manuallyDefault = character.voiceBindingPolicy == BookCharacter.VOICE_BINDING_MANUAL_DEFAULT
    val route = remember(speechRouteJson) { SpeechRoute.fromJson(speechRouteJson) }
    val groups = remember(speechEngines) { speechEngines.map { it.group } }
    val allGroups = remember(allCatalogSpeechEngines) { allCatalogSpeechEngines.map { it.group } }
    // While the Activity refreshes the real local binding, never turn malformed
    // or no-longer-catalogued stored routes into an apparent inherited default.
    val binding = voiceInfo ?: CharacterVoicePresentation(
        voice = when {
            speechRouteJson.isNotBlank() && !route.isConfigured -> "绑定记录不可用"
            !route.isConfigured -> "跟随默认朗读"
            else -> route.speakerName.ifBlank { route.toneID }.ifBlank { "引擎默认音色" }
        },
        source = allGroups.firstOrNull { it.engineType == route.engineType &&
            (it.engineValue == route.engineValue || (route.engineType == SpeechRoute.ENGINE_PLUGIN &&
                it.engineValue.equals(route.engineValue, ignoreCase = true))) }?.title.orEmpty(),
        status = when {
            speechRouteJson.isNotBlank() && !route.isConfigured -> "需检查配音"
            !route.isConfigured && manuallyDefault -> "手动保留默认"
            !route.isConfigured -> "未单独绑定"
            else -> "绑定状态待确认"
        }, attention = !manuallyDefault || speechRouteJson.isNotBlank()
    )
    var pickerSession by remember { mutableStateOf<OpenCharacterVoiceDraft?>(null) }
    val pickerOwner = remember { Any() }
    val currentPickerVisibilityChanged by rememberUpdatedState(onPickerVisibilityChanged)
    DisposableEffect(pickerOwner) {
        onDispose { if (pickerSession != null) currentPickerVisibilityChanged(pickerOwner, false) }
    }
    fun openPicker(resetOnly: Boolean = false) {
        if (pickerSession == null && !voiceWriteInProgress) {
            // Capture ALL database proof fields at opening, before any user
            // draft or onResume reload can change the displayed row.
            val target = CharacterVoiceWriteTarget(character)
            onPickerVisibilityChanged(pickerOwner, true)
            pickerSession = OpenCharacterVoiceDraft(target, route,
                CharacterVoicePickerContext(bookName, character.displayName(), binding.voice,
                    binding.source, binding.status), resetOnly)
        }
    }
    fun dismiss(session: OpenCharacterVoiceDraft) {
        if (pickerSession !== session) return
        pickerSession = null
        onPickerVisibilityChanged(pickerOwner, false)
    }
    fun confirm(session: OpenCharacterVoiceDraft, routeJson: String) {
        if (pickerSession !== session) return
        pickerSession = null
        // Acquire the real Activity SPEECH_WRITE lease BEFORE dropping the
        // visible picker lease. Only this callback can mutate the role row.
        try { onChange(session.target, routeJson) }
        finally { onPickerVisibilityChanged(pickerOwner, false) }
    }
    LaunchedEffect(openPickerRequested) {
        if (openPickerRequested) {
            openPicker()
            onPickerRequestConsumed()
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("role-profile-voice"),
        color = style.colors.card,
        shape = RoundedCornerShape(style.radius)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("角色配音", color = style.colors.subText, fontSize = 12.sp)
            Text(
                text = listOf(binding.voice, binding.source).filter { it.isNotBlank() }.joinToString(" · "),
                color = style.colors.text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp)
            )
            if (binding.status.isNotBlank()) Text(binding.status,
                color = if (binding.needsAttention) style.colors.accent else style.colors.subText,
                fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KnowledgeTextAction(onClick = { openPicker() }, enabled = !voiceWriteInProgress,
                    modifier = Modifier.heightIn(min=48.dp).widthIn(min=48.dp).testTag("role-profile-voice-picker")) {
                    Text("选择音色", color = style.colors.accent, fontSize = 13.sp)
                }
                KnowledgeTextAction(onClick = { openPicker(resetOnly = true) },
                    enabled = !voiceWriteInProgress && !(manuallyDefault && speechRouteJson.isBlank()),
                    modifier = Modifier.heightIn(min=48.dp).widthIn(min=48.dp).testTag("role-profile-voice-reset")) {
                    Text("恢复默认", color = style.colors.subText, fontSize = 13.sp)
                }
            }
        }
    }
    pickerSession?.let { session ->
        if (session.resetOnly) {
            AlertDialog(onDismissRequest = { dismiss(session) }, containerColor = style.colors.card,
                title = { Text("恢复角色默认音色？", color = style.colors.text) },
                text = { Text("${session.context.characterName}将跟随本书或全局默认朗读引擎，并保留手动默认设置。",
                    color = style.colors.text) },
                confirmButton = { KnowledgeTextAction(onClick = { confirm(session, "") }) {
                    Text("恢复默认", color = style.colors.accent)
                } },
                dismissButton = { KnowledgeTextAction(onClick = { dismiss(session) }) {
                    Text("取消", color = style.colors.subText)
                } })
        } else {
            SpeechVoiceRoutePickerDialog(title = "角色配音", groups = groups,
                currentRoute = session.route, characterContext = session.context,
                onDismiss = { dismiss(session) },
                onRouteSelected = { selectedRoute -> confirm(session, selectedRoute.toJson()) })
        }
    }
}

@Composable
private fun InfoPill(text: String, maxWidth: androidx.compose.ui.unit.Dp) {
    val style = rememberCharacterStyle()
    Surface(
        modifier = Modifier.widthIn(max = maxWidth),
        color = style.colors.page.copy(alpha = 0.60f),
        shape = RoundedCornerShape(style.smallRadius),
        border = androidx.compose.foundation.BorderStroke(1.dp, style.colors.stroke)
    ) {
        Text(
            text = text,
            color = style.colors.subText,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun CharacterProfileDetails(details: List<Pair<String,String>>, readOnly: Boolean = false) {
    val style = rememberCharacterStyle()
    LegadoMiuixCard(modifier = Modifier.fillMaxWidth().testTag("role-profile-details"),
        color = style.colors.card, contentColor = style.colors.text,
        cornerRadius = style.radius, insidePadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (details.isEmpty()) Text(if (readOnly) "暂无角色资料。" else "暂无角色资料，可通过编辑补充。",
                color=style.colors.subText, fontSize=14.sp)
            details.forEach { (label,value) ->
                Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(label, color=style.colors.subText, fontSize=12.sp, fontWeight=FontWeight.Medium)
                    Text(value, color=style.colors.text, fontSize=15.sp, lineHeight=22.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CharacterEditScreen(
    title: String,
    draft: CharacterEditDraft,
    speechEngines: List<CharacterSpeechEngineUi>,
    allCatalogSpeechEngines: List<CharacterSpeechEngineUi> = speechEngines,
    onDraftChange: (CharacterEditDraft) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onPickLocalAvatar: () -> Unit,
    onPickOnlineAvatar: () -> Unit,
    onPickGalleryAvatar: () -> Unit,
    onRegenerateAvatar: () -> Unit,
    onClearAvatar: () -> Unit,
    bookName: String = "",
    editUnavailableText: String? = null,
    discardPromptVisible: Boolean = false,
    onCancelDiscard: () -> Unit = {},
    onConfirmDiscard: () -> Unit = {}
) {
    val style = rememberCharacterStyle()
    CharacterScaffold(
        title = title,
        onBack = onBack,
        actions = {
            if (editUnavailableText == null) {
                KnowledgeTextAction(onClick = onSave) { Text("保存", color = style.colors.accent) }
            }
        }
    ) {
        if (editUnavailableText != null) {
            // Loading/saving/error owns the outer form. Do not expose editable
            // fields or a second save action while its transition is pending.
            EmptyCharacterCard(editUnavailableText)
        } else LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp, 10.dp, 18.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Surface(color = style.colors.card, shape = RoundedCornerShape(style.radius)) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CharacterAvatar(draft.avatar, draft.name, 82)
                        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
                            Text("角色头像", color = style.colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                modifier = Modifier.padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SmallAction("本地", onPickLocalAvatar)
                                SmallAction("在线", onPickOnlineAvatar)
                                SmallAction("图库", onPickGalleryAvatar)
                                SmallAction("生成", onRegenerateAvatar)
                                SmallAction("清除", onClearAvatar, danger = true)
                            }
                        }
                    }
                }
            }
            item { CharacterTextField("角色名称", draft.name, { onDraftChange(draft.copy(name = it)) }, singleLine = true) }
            item { RoleSelector(draft.roleLevel) { onDraftChange(draft.copy(roleLevel = it, roleLevelSelected = true)) } }
            item { GenderSelector(draft.gender) { onDraftChange(draft.copy(gender = it)) } }
            item { CharacterTextField("角色年纪", draft.age, { onDraftChange(draft.copy(age = it)) }, singleLine = true) }
            item { CharacterTextField("角色身份", draft.identity, { onDraftChange(draft.copy(identity = it)) }, singleLine = true) }
            item { CharacterTextField("角色技能", draft.skills, { onDraftChange(draft.copy(skills = it)) }) }
            item { CharacterTextField("角色属性", draft.attributes, { onDraftChange(draft.copy(attributes = it)) }) }
            item { CharacterTextField("角色形象描述", draft.appearance, { onDraftChange(draft.copy(appearance = it)) }) }
            item { CharacterTextField("角色性格描述", draft.personality, { onDraftChange(draft.copy(personality = it)) }) }
            item { CharacterTextField("角色生平", draft.biography, { onDraftChange(draft.copy(biography = it)) }, minLines = 5) }
            item {
                CharacterSpeechRouteEditor(
                    speechRouteJson = draft.speechRouteJson,
                    characterName = draft.name,
                    bookName = bookName,
                    speechEngines = speechEngines,
                    allCatalogSpeechEngines = allCatalogSpeechEngines,
                    onChange = { onDraftChange(draft.copy(speechRouteJson = it, voiceSelectionChanged = true)) }
                )
            }
        }
    }
    if (discardPromptVisible) AlertDialog(
        onDismissRequest = onCancelDiscard,
        title = { Text("放弃未保存的角色修改？") },
        text = { Text("角色资料和草稿配音尚未保存。") },
        confirmButton = {
            KnowledgeTextAction(onClick = onConfirmDiscard) { Text("放弃") }
        },
        dismissButton = {
            KnowledgeTextAction(onClick = onCancelDiscard) { Text("继续编辑") }
        },
        containerColor = style.colors.card
    )
}

@Composable
private fun CharacterSpeechRouteEditor(
    speechRouteJson: String,
    characterName: String,
    bookName: String,
    speechEngines: List<CharacterSpeechEngineUi>,
    allCatalogSpeechEngines: List<CharacterSpeechEngineUi> = speechEngines,
    onChange: (String) -> Unit
) {
    val style = rememberCharacterStyle()
    val route = remember(speechRouteJson) { SpeechRoute.fromJson(speechRouteJson) }
    val groups = remember(speechEngines) { speechEngines.map { it.group } }
    val allGroups = remember(allCatalogSpeechEngines) { allCatalogSpeechEngines.map { it.group } }
    var draftPicker by remember { mutableStateOf<Pair<SpeechRoute, CharacterVoicePickerContext>?>(null) }
    Surface(color = style.colors.card, shape = RoundedCornerShape(style.radius)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("角色配音", color = style.colors.subText, fontSize = 13.sp)
            Text(
                text = speechRouteSummary(route, groups, defaultText = "使用书籍或全局默认朗读引擎", allCatalogGroups = allGroups),
                color = style.colors.text,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
            if (groups.isEmpty()) {
                Text(
                    text = "暂无可用朗读引擎。",
                    color = style.colors.subText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
            Row(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SmallAction("选择发言人", {
                    draftPicker = route to CharacterVoicePickerContext(bookName, characterName,
                        speechRouteSummary(route, groups, defaultText = "使用书籍或全局默认朗读引擎", allCatalogGroups = allGroups),
                        status = "当前角色表单草稿 · 保存角色后生效")
                })
                SmallAction("使用默认", { onChange("") })
            }
        }
    }
    draftPicker?.let { session ->
        val (openedRoute, openedContext) = session
        SpeechVoiceRoutePickerDialog(title = "角色配音", groups = groups,
            currentRoute = openedRoute, characterContext = openedContext,
            onDismiss = { if (draftPicker === session) draftPicker = null },
            onRouteSelected = { selectedRoute ->
                if (draftPicker === session) {
                    draftPicker = null
                    // Outer editor remains the sole owner of its eventual save.
                    onChange(selectedRoute.toJson())
                }
            })
    }
}

@Composable
private fun GenderSelector(gender: String, onGenderChange: (String) -> Unit) {
    val style = rememberCharacterStyle()
    val current = BookCharacter.normalizeGender(gender)
    val choices = listOf(BookCharacter.GENDER_UNKNOWN to "未知", BookCharacter.GENDER_MALE to "男", BookCharacter.GENDER_FEMALE to "女")
    KnowledgeCardSurface(style) {
        Text("角色性别", color = style.colors.text, fontWeight = FontWeight.SemiBold)
        choices.forEach { (value, label) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = current == value, role = Role.RadioButton, onClick = { onGenderChange(value) }),
                verticalAlignment = Alignment.CenterVertically) {
                KnowledgeRadio(selected = current == value, onClick = null)
                Text(label, color = style.colors.text, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun RoleSelector(role: Int, onRoleChange: (Int) -> Unit) {
    val style = rememberCharacterStyle()
    val choices = listOf(BookCharacter.ROLE_NORMAL to "普通角色", BookCharacter.ROLE_IMPORTANT to "重要角色", BookCharacter.ROLE_MAIN to "主角")
    KnowledgeCardSurface(style) {
        Text("角色类型", color = style.colors.text, fontWeight = FontWeight.SemiBold)
        choices.forEach { (value, label) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = role == value, role = Role.RadioButton, onClick = { onRoleChange(value) }),
                verticalAlignment = Alignment.CenterVertically) {
                KnowledgeRadio(selected = role == value, onClick = null)
                Text(label, color = style.colors.text, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun CharacterTextField(
    label: String, value: String, onChange: (String) -> Unit,
    singleLine: Boolean = false, minLines: Int = 2
) {
    KnowledgeField(value, onChange, Modifier.fillMaxWidth(), singleLine = singleLine,
        minLines = if (singleLine) 1 else minLines, label = label)
}

@Composable
fun CharacterRelationScreen(
    characters: List<BookCharacter>,
    relations: List<BookCharacterRelation>,
    selectedCenterId: Long,
    selectedRelation: BookCharacterRelation?,
    editingRelation: RelationEditDraft?,
    onBack: () -> Unit,
    onAddRelation: () -> Unit,
    onEditRelation: (BookCharacterRelation) -> Unit,
    onDeleteRelation: (BookCharacterRelation) -> Unit,
    onSaveRelation: (RelationEditDraft) -> Unit,
    onDismissEdit: () -> Unit,
    onSelectCenter: (Long) -> Unit,
    onOpenCard: (BookCharacter) -> Unit,
    onSelectRelation: (BookCharacterRelation?) -> Unit,
    onAiCompleteRelations: () -> Unit = {}
) {
    val style = rememberCharacterStyle()
    val relationCharacterIds = remember(relations) {
        relations.flatMap { listOf(it.fromCharacterId, it.toCharacterId) }.toSet()
    }
    val graphCharacters = remember(characters, relationCharacterIds) {
        characters.filter { it.id in relationCharacterIds }
    }
    val graphCenterId = remember(graphCharacters, selectedCenterId) {
        selectedCenterId.takeIf { id -> graphCharacters.any { it.id == id } }
            ?: graphCharacters.firstOrNull { it.roleLevel == BookCharacter.ROLE_MAIN }?.id
            ?: graphCharacters.firstOrNull { it.roleLevel == BookCharacter.ROLE_IMPORTANT }?.id
            ?: graphCharacters.firstOrNull()?.id
            ?: 0L
    }
    LaunchedEffect(graphCenterId, selectedCenterId) {
        if (graphCenterId > 0L && graphCenterId != selectedCenterId) {
            onSelectCenter(graphCenterId)
        }
    }
    val centerRelations = remember(relations, graphCenterId) {
        directRelationsForCenter(relations, graphCenterId)
    }
    var relationTab by rememberSaveable { mutableStateOf(0) }
    val relationStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    CharacterScaffold(
        title = "角色关系网",
        subtitle = "${graphCharacters.size} 个角色 · ${relations.size} 条关系",
        onBack = onBack
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KnowledgeOutlineAction(onClick = onAddRelation, modifier = Modifier.weight(1f)) { Text("添加关系") }
                KnowledgeOutlineAction(onClick = onAiCompleteRelations, modifier = Modifier.weight(1f)) { Text("AI 完善") }
            }
            if (graphCharacters.isEmpty()) {
                EmptyCharacterCard("暂无关系，可手动添加或使用 AI 完善。")
                Spacer(modifier = Modifier.weight(1f))
            } else {
                Text("当前视角", color = style.colors.subText, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 18.dp))
                CharacterCenterSelector(graphCharacters, graphCenterId, onSelectCenter)
                KnowledgeNativeTabs(
                    labels = listOf("关系图", "直接关系 ${centerRelations.size}"),
                    selected = relationTab, onSelect = { relationTab = it }
                )
                // Graph owns horizontal pan/zoom; do not put a competing swiping pager over it.
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    relationStateHolder.SaveableStateProvider("relation:$relationTab") {
                        if (relationTab == 0) CharacterGraph(
                            modifier = Modifier.fillMaxSize(), characters = graphCharacters,
                            relations = centerRelations, selectedCenterId = graphCenterId,
                            onCharacterClick = onOpenCard, onRelationClick = onSelectRelation
                        ) else RelationListPanel(
                            modifier = Modifier.fillMaxSize(), relations = centerRelations, characters = characters,
                            onEdit = onEditRelation, onDelete = onDeleteRelation,
                            onOpen = onSelectRelation
                        )
                    }
                }
            }
        }
    }
    selectedRelation?.let {
        RelationDetailDialog(
            relation = it,
            characters = characters,
            onDismiss = { onSelectRelation(null) },
            onEdit = {
                onSelectRelation(null)
                onEditRelation(it)
            }
        )
    }
    editingRelation?.let {
        RelationEditSheet(
            draft = it,
            characters = characters,
            onChange = onSaveRelation,
            onDismiss = onDismissEdit
        )
    }
}

@Composable
private fun CharacterCenterSelector(
    characters: List<BookCharacter>,
    selectedCenterId: Long,
    onSelect: (Long) -> Unit
) {
    val style = rememberCharacterStyle()
    val scrollState = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        characters.forEach { character ->
            val selected = character.id == selectedCenterId
            Surface(
                color = if (selected) style.colors.accent.copy(alpha = 0.14f) else style.colors.card,
                shape = RoundedCornerShape(style.smallRadius),
                modifier = Modifier.clickable { onSelect(character.id) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CharacterAvatar(character.avatar, character.displayName(), 32)
                    Text(
                        text = character.displayName(),
                        color = if (selected) style.colors.accent else style.colors.text,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 8.dp),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun CharacterGraph(
    modifier: Modifier,
    characters: List<BookCharacter>,
    relations: List<BookCharacterRelation>,
    selectedCenterId: Long,
    onCharacterClick: (BookCharacter) -> Unit,
    onRelationClick: (BookCharacterRelation) -> Unit
) {
    val style = rememberCharacterStyle()
    val density = LocalDensity.current
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    var panX by rememberSaveable { mutableFloatStateOf(0f) }
    var panY by rememberSaveable { mutableFloatStateOf(0f) }
    val pan = Offset(panX, panY)
    val visibleCharacters = remember(characters, relations, selectedCenterId) {
        buildVisibleCharacters(characters, relations, selectedCenterId)
    }
    val visibleIds = visibleCharacters.map { it.id }.toSet()
    val visibleRelations = remember(relations, visibleIds, selectedCenterId) {
        relations.filter {
            (it.fromCharacterId == selectedCenterId && it.toCharacterId in visibleIds) ||
                (it.toCharacterId == selectedCenterId && it.fromCharacterId in visibleIds)
        }
    }
    val visibleKey = remember(visibleCharacters) {
        visibleCharacters.joinToString("|") { it.id.toString() }
    }
    LegadoMiuixCard(
        modifier = modifier, color = style.colors.card, contentColor = style.colors.text,
        cornerRadius = style.radius, insidePadding = PaddingValues(0.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
        ) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val layout = remember(visibleCharacters, visibleRelations, selectedCenterId, widthPx, density) {
                buildGraphLayout(visibleCharacters, visibleRelations, selectedCenterId, widthPx, density.density)
            }
            val fitScale = remember(layout.canvasWidth, layout.canvasHeight, widthPx, heightPx) {
                graphFitScale(layout, widthPx, heightPx)
            }
            val minScale = remember(fitScale) {
                graphMinScale(fitScale)
            }
            val layoutKey = "$visibleKey:$selectedCenterId:${layout.canvasWidth}:${layout.canvasHeight}:$widthPx:$heightPx"
            var savedLayoutKey by rememberSaveable { mutableStateOf("") }
            LaunchedEffect(layoutKey) {
                if (savedLayoutKey != layoutKey) {
                    scale = fitScale
                    panX = 0f
                    panY = 0f
                    savedLayoutKey = layoutKey
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(visibleCharacters, selectedCenterId, layout.canvasWidth, layout.canvasHeight, minScale) {
                        detectTransformGestures { centroid, p, zoom, _ ->
                            val oldScale = scale.coerceAtLeast(0.01f)
                            val nextScale = (scale * zoom).coerceIn(minScale, 2.4f)
                            val viewportCenter = Offset(size.width / 2f, size.height / 2f)
                            val currentPan = Offset(panX, panY)
                            val zoomPan = (centroid - viewportCenter - currentPan) * (1f - nextScale / oldScale)
                            scale = nextScale
                            val nextPan = constrainGraphPan(
                                pan = currentPan + p + zoomPan,
                                width = size.width.toFloat(),
                                height = size.height.toFloat(),
                                layout = layout,
                                scale = nextScale
                            )
                            panX = nextPan.x
                            panY = nextPan.y
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val graphCenter = layout.nodes[selectedCenterId]?.center
                        ?.let { transformGraphPoint(it, layout, scale, pan, size.width, size.height) }
                        ?: Offset(size.width * 0.5f, size.height * 0.5f)
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                style.colors.accent.copy(alpha = 0.18f),
                                style.colors.accent.copy(alpha = 0.06f),
                                Color.Transparent
                            ),
                            center = graphCenter,
                            radius = size.minDimension * 0.72f
                        )
                    )
                    layout.edges.sortedBy { it.relation.strength }.forEach { edge ->
                        val start = transformGraphPoint(edge.start, layout, scale, pan, size.width, size.height)
                        val end = transformGraphPoint(edge.end, layout, scale, pan, size.width, size.height)
                        val strength = edge.relation.strength.coerceIn(0, 100)
                        val strokeWidth = (1.4f + strength / 58f).dp.toPx()
                        val edgeColor = style.colors.accent.copy(alpha = 0.18f + strength / 380f)
                        drawLine(
                            color = edgeColor,
                            start = start,
                            end = end,
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawGraphArrowHead(
                            start = start,
                            end = end,
                            color = edgeColor,
                            strokeWidth = strokeWidth
                        )
                    }
                }
                layout.edges
                    .filter { it.showLabel }
                    .forEach { edge ->
                        val p = transformGraphPoint(edge.labelPoint, layout, scale, pan, widthPx, heightPx)
                        GraphRelationLabel(
                            relation = edge.relation,
                            onClick = { onRelationClick(edge.relation) },
                            modifier = Modifier.offset {
                                IntOffset(
                                    (p.x - 48.dp.toPx()).roundToInt(),
                                    (p.y - 14.dp.toPx()).roundToInt()
                                )
                            }
                        )
                    }
                visibleCharacters.forEach { character ->
                    val node = layout.nodes[character.id] ?: return@forEach
                    val p = transformGraphPoint(node.center, layout, scale, pan, widthPx, heightPx)
                    val avatarSize = when (character.id) {
                        selectedCenterId -> 82
                        else -> if (character.roleLevel == BookCharacter.ROLE_IMPORTANT) 64 else 56
                    }
                    val nodeWidth = 112.dp
                    val nodeWidthPx = with(density) { nodeWidth.toPx() }
                    val avatarSizePx = with(density) { avatarSize.dp.toPx() }
                    CharacterGraphNode(
                        character = character,
                        isCenter = character.id == selectedCenterId,
                        avatarSize = avatarSize,
                        onClick = { onCharacterClick(character) },
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (p.x - nodeWidthPx / 2f).roundToInt(),
                                    (p.y - avatarSizePx / 2f).roundToInt()
                                )
                            }
                            .width(nodeWidth)
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawGraphArrowHead(
    start: Offset,
    end: Offset,
    color: Color,
    strokeWidth: Float
) {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = sqrt(dx * dx + dy * dy)
    if (length < 1f) return
    val angle = atan2(dy, dx)
    val arrowLength = max(10.dp.toPx(), strokeWidth * 4.2f)
    val spread = 0.55f
    val left = Offset(
        x = end.x - cos(angle - spread) * arrowLength,
        y = end.y - sin(angle - spread) * arrowLength
    )
    val right = Offset(
        x = end.x - cos(angle + spread) * arrowLength,
        y = end.y - sin(angle + spread) * arrowLength
    )
    drawLine(
        color = color,
        start = end,
        end = left,
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = end,
        end = right,
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
}

@Composable
private fun GraphRelationLabel(
    relation: BookCharacterRelation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val style = rememberCharacterStyle()
    Text(
        text = relation.displayName(),
        color = style.colors.accent.copy(alpha = 0.92f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = TextStyle(
            shadow = Shadow(
                color = style.colors.page.copy(alpha = 0.82f),
                offset = Offset(0f, 1.2f),
                blurRadius = 4f
            )
        ),
        modifier = modifier
            .widthIn(max = 96.dp)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .clickable(onClick = onClick)
    )
}

private fun buildVisibleCharacters(
    characters: List<BookCharacter>,
    relations: List<BookCharacterRelation>,
    centerId: Long
): List<BookCharacter> {
    if (characters.isEmpty()) return emptyList()
    val center = characters.firstOrNull { it.id == centerId } ?: characters.first()
    val byId = characters.associateBy { it.id }
    val directIds = relations
        .filter { it.fromCharacterId == center.id || it.toCharacterId == center.id }
        .sortedWith(compareByDescending<BookCharacterRelation> { it.strength }.thenBy { it.sortOrder }.thenBy { it.id })
        .mapNotNull {
            when (center.id) {
                it.fromCharacterId -> it.toCharacterId
                it.toCharacterId -> it.fromCharacterId
                else -> null
            }
        }
        .distinct()
        .take(8)
    return (listOf(center.id) + directIds)
        .mapNotNull { byId[it] }
        .ifEmpty { listOf(center) }
}

private fun directRelationsForCenter(
    relations: List<BookCharacterRelation>,
    centerId: Long
): List<BookCharacterRelation> {
    return relations
        .filter { it.fromCharacterId == centerId || it.toCharacterId == centerId }
        .sortedWith(compareByDescending<BookCharacterRelation> { it.strength }.thenBy { it.sortOrder }.thenBy { it.id })
}

@Composable
private fun CharacterGraphNode(
    character: BookCharacter,
    isCenter: Boolean,
    avatarSize: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val style = rememberCharacterStyle()
    Column(
        modifier = modifier.pointerInput(character.id) {
            detectTapGestures(onTap = { onClick() })
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            modifier = Modifier.shadow(if (isCenter) 14.dp else 8.dp, CircleShape, clip = false),
            shape = CircleShape,
            color = if (isCenter) style.colors.accent.copy(alpha = 0.18f) else style.colors.page.copy(alpha = 0.96f),
            border = androidx.compose.foundation.BorderStroke(
                if (isCenter) 2.dp else 1.dp,
                if (isCenter) style.colors.accent else style.colors.stroke
            )
        ) {
            Box(modifier = Modifier.padding(if (isCenter) 4.dp else 3.dp)) {
                CharacterAvatar(character.avatar, character.displayName(), avatarSize)
            }
        }
        Text(
            text = character.displayName(),
            color = if (isCenter) style.colors.accent else style.colors.text,
            fontSize = if (isCenter) 12.sp else 11.sp,
            fontWeight = if (isCenter) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                shadow = Shadow(
                    color = style.colors.page.copy(alpha = 0.92f),
                    offset = Offset(0f, 1.2f),
                    blurRadius = 5f
                )
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, start = 4.dp, end = 4.dp)
        )
    }
}

private data class GraphLayout(
    val canvasWidth: Float,
    val canvasHeight: Float,
    val center: Offset,
    val nodes: Map<Long, GraphNodeLayout>,
    val edges: List<GraphEdgeLayout>
)

private data class GraphNodeLayout(
    val character: BookCharacter,
    val center: Offset
)

private data class GraphEdgeLayout(
    val relation: BookCharacterRelation,
    val start: Offset,
    val end: Offset,
    val labelPoint: Offset,
    val showLabel: Boolean
)

private fun buildGraphLayout(
    characters: List<BookCharacter>,
    relations: List<BookCharacterRelation>,
    centerId: Long,
    width: Float,
    density: Float
): GraphLayout {
    val minCanvasWidth = 420f * density
    val baseWidth = max(width, minCanvasWidth)
    val canvasScale = when {
        characters.size <= 5 -> 1.08f
        characters.size <= 9 -> 1.28f
        else -> 1.55f
    }
    val canvasWidth = baseWidth * canvasScale
    val canvasHeight = baseWidth * when {
        characters.size <= 5 -> 1.10f
        characters.size <= 9 -> 1.32f
        else -> 1.58f
    }
    if (characters.isEmpty()) {
        val emptyCenter = Offset(canvasWidth / 2f, canvasHeight / 2f)
        return GraphLayout(canvasWidth, canvasHeight, emptyCenter, emptyMap(), emptyList())
    }
    val center = characters.firstOrNull { it.id == centerId } ?: characters.first()
    val others = characters.filter { it.id != center.id }
    val result = linkedMapOf<Long, GraphNodeLayout>()
    val centerPoint = Offset(
        x = canvasWidth * 0.5f,
        y = canvasHeight * 0.48f
    )
    result[center.id] = GraphNodeLayout(center, centerPoint)
    val relationStrength = relations.flatMap {
        listOf(it.fromCharacterId to it.strength, it.toCharacterId to it.strength)
    }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.maxOrNull() ?: 0 }
    val orderedOthers = others.sortedWith(
        compareByDescending<BookCharacter> { relationStrength[it.id] ?: 0 }
            .thenByDescending { it.roleLevel }
            .thenBy { it.sortOrder }
            .thenBy { it.id }
    )
    val slots = graphSlotRatios(orderedOthers.size)
    orderedOthers.forEachIndexed { index, character ->
        val slot = slots.getOrElse(index) { Offset(0.5f, 0.5f) }
        result[character.id] = GraphNodeLayout(
            character = character,
            center = Offset(
                x = canvasWidth * slot.x,
                y = canvasHeight * slot.y
            )
        )
    }
    val edges = buildGraphEdges(relations, result, center.id, density)
    return GraphLayout(canvasWidth, canvasHeight, centerPoint, result, edges)
}

private fun buildGraphEdges(
    relations: List<BookCharacterRelation>,
    nodes: Map<Long, GraphNodeLayout>,
    centerId: Long,
    density: Float
): List<GraphEdgeLayout> {
    val acceptedLabels = mutableListOf<Offset>()
    val minLabelDistance = 86f * density
    return relations
        .filter {
            it.fromCharacterId in nodes &&
                it.toCharacterId in nodes &&
                (it.fromCharacterId == centerId || it.toCharacterId == centerId)
        }
        .sortedWith(compareByDescending<BookCharacterRelation> { it.strength }.thenBy { it.sortOrder }.thenBy { it.id })
        .map { relation ->
            val startNode = nodes.getValue(relation.fromCharacterId)
            val endNode = nodes.getValue(relation.toCharacterId)
            val (start, end) = trimGraphEdge(
                start = startNode.center,
                end = endNode.center,
                startRadius = graphEdgeRadius(startNode.character, centerId, density),
                endRadius = graphEdgeRadius(endNode.character, centerId, density)
            )
            val labelPoint = Offset(
                x = (start.x + end.x) / 2f,
                y = (start.y + end.y) / 2f
            )
            val labelAllowed = acceptedLabels.none { distance(it, labelPoint) < minLabelDistance }
            if (labelAllowed) acceptedLabels += labelPoint
            GraphEdgeLayout(
                relation = relation,
                start = start,
                end = end,
                labelPoint = labelPoint,
                showLabel = labelAllowed
            )
        }
}

private fun graphEdgeRadius(character: BookCharacter, centerId: Long, density: Float): Float {
    val radiusDp = when {
        character.id == centerId -> 52f
        character.roleLevel == BookCharacter.ROLE_IMPORTANT -> 42f
        else -> 38f
    }
    return radiusDp * density
}

private fun trimGraphEdge(
    start: Offset,
    end: Offset,
    startRadius: Float,
    endRadius: Float
): Pair<Offset, Offset> {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    if (length <= startRadius + endRadius + 1f) return start to end
    val ux = dx / length
    val uy = dy / length
    return Offset(start.x + ux * startRadius, start.y + uy * startRadius) to
        Offset(end.x - ux * endRadius, end.y - uy * endRadius)
}

private fun distance(a: Offset, b: Offset): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

private fun graphFitScale(layout: GraphLayout, width: Float, height: Float): Float {
    if (width <= 0f || height <= 0f || layout.canvasWidth <= 0f || layout.canvasHeight <= 0f) {
        return 1f
    }
    val horizontal = width * 0.88f / layout.canvasWidth
    val vertical = height * 0.84f / layout.canvasHeight
    return minOf(horizontal, vertical).coerceIn(0.42f, 1f)
}

private fun graphMinScale(fitScale: Float): Float {
    return (fitScale * 0.72f).coerceIn(0.32f, fitScale)
}

private fun graphSlotRatios(count: Int): List<Offset> {
    return when (count) {
        0 -> emptyList()
        1 -> listOf(Offset(0.82f, 0.50f))
        2 -> listOf(Offset(0.18f, 0.50f), Offset(0.82f, 0.50f))
        3 -> listOf(Offset(0.50f, 0.10f), Offset(0.16f, 0.68f), Offset(0.84f, 0.68f))
        4 -> listOf(Offset(0.50f, 0.08f), Offset(0.86f, 0.50f), Offset(0.50f, 0.92f), Offset(0.14f, 0.50f))
        5 -> listOf(
            Offset(0.50f, 0.07f),
            Offset(0.86f, 0.32f),
            Offset(0.74f, 0.88f),
            Offset(0.26f, 0.88f),
            Offset(0.14f, 0.32f)
        )
        6 -> listOf(
            Offset(0.30f, 0.10f),
            Offset(0.70f, 0.10f),
            Offset(0.90f, 0.48f),
            Offset(0.70f, 0.90f),
            Offset(0.30f, 0.90f),
            Offset(0.10f, 0.48f)
        )
        7 -> listOf(
            Offset(0.50f, 0.06f),
            Offset(0.82f, 0.18f),
            Offset(0.92f, 0.50f),
            Offset(0.72f, 0.88f),
            Offset(0.28f, 0.88f),
            Offset(0.08f, 0.50f),
            Offset(0.18f, 0.18f)
        )
        else -> listOf(
            Offset(0.50f, 0.06f),
            Offset(0.82f, 0.18f),
            Offset(0.94f, 0.44f),
            Offset(0.80f, 0.74f),
            Offset(0.50f, 0.94f),
            Offset(0.20f, 0.74f),
            Offset(0.06f, 0.44f),
            Offset(0.18f, 0.18f)
        )
    }
}

private fun transformGraphPoint(
    point: Offset,
    layout: GraphLayout,
    scale: Float,
    pan: Offset,
    width: Float,
    height: Float
): Offset {
    val viewportCenter = Offset(width / 2f, height / 2f)
    return viewportCenter + (point - layout.center) * scale + pan
}

private fun constrainGraphPan(
    pan: Offset,
    width: Float,
    height: Float,
    layout: GraphLayout,
    scale: Float
): Offset {
    val margin = (minOf(width, height) * 0.18f).coerceIn(72f, 180f)
    val maxX = ((layout.canvasWidth * scale - width) / 2f + margin).coerceAtLeast(margin)
    val maxY = ((layout.canvasHeight * scale - height) / 2f + margin).coerceAtLeast(margin)
    return Offset(
        pan.x.coerceIn(-maxX, maxX),
        pan.y.coerceIn(-maxY, maxY)
    )
}

@Composable
private fun RelationListPanel(
    modifier: Modifier = Modifier,
    relations: List<BookCharacterRelation>,
    characters: List<BookCharacter>,
    onEdit: (BookCharacterRelation) -> Unit,
    onDelete: (BookCharacterRelation) -> Unit,
    onOpen: (BookCharacterRelation) -> Unit
) {
    val style = rememberCharacterStyle()
    var query by rememberSaveable { mutableStateOf("") }
    val names = remember(characters) { characters.associate { it.id to it.displayName() } }
    val visible = relations.filter { relation ->
        query.isBlank() || listOf(names[relation.fromCharacterId].orEmpty(), names[relation.toCharacterId].orEmpty(),
            relation.displayName(), relation.description, relation.relationType).any { it.contains(query.trim(), ignoreCase = true) }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KnowledgeField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = "搜索当前直接关系")
        Text("显示 ${visible.size} / ${relations.size} 条", color = style.colors.subText, fontSize = 13.sp)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (visible.isEmpty()) item { EmptyCharacterCard("没有符合条件的直接关系。") }
            items(visible, key = { it.id }) { relation ->
                val from = names[relation.fromCharacterId].orEmpty()
                val to = names[relation.toCharacterId].orEmpty()
                KnowledgeCardSurface(style) {
                    Column(Modifier.fillMaxWidth().clickable { onOpen(relation) }) {
                        Text("$from → $to", color = style.colors.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Text(relation.displayName(), color = style.colors.accent, fontSize = 14.sp)
                        if (relation.description.isNotBlank()) Text(relation.description, color = style.colors.subText,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KnowledgeOutlineAction(onClick = { onOpen(relation) }, modifier = Modifier.weight(1f)) { Text("查看详情") }
                        KnowledgeTextAction(onClick = { onEdit(relation) }) { Text("编辑") }
                        KnowledgeTextAction(onClick = { onDelete(relation) }) { Text("删除", color = style.colors.danger) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RelationDetailDialog(
    relation: BookCharacterRelation,
    characters: List<BookCharacter>,
    onDismiss: () -> Unit,
    onEdit: () -> Unit
) {
    val style = rememberCharacterStyle()
    val from = characters.firstOrNull { it.id == relation.fromCharacterId }?.displayName().orEmpty()
    val to = characters.firstOrNull { it.id == relation.toCharacterId }?.displayName().orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(style.radius),
        containerColor = style.colors.card,
        title = { Text(relation.displayName()) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("$from → $to")
                Text("属性：${relation.relationType.ifBlank { "未填写" }}")
                Text("强度：${relation.strength}")
                if (relation.description.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(relation.description)
                }
            }
        },
        confirmButton = { KnowledgeTextAction(onClick = onEdit) { Text("编辑") } },
        dismissButton = { KnowledgeTextAction(onClick = onDismiss) { Text("关闭") } }
    )
}

@Composable
private fun RelationEditSheet(
    draft: RelationEditDraft,
    characters: List<BookCharacter>,
    onChange: (RelationEditDraft) -> Unit,
    onDismiss: () -> Unit
) {
    var editing by remember(draft) { mutableStateOf(draft) }
    var selectingTarget by remember { mutableStateOf<RelationSelectTarget?>(null) }
    var discard by remember(draft) { mutableStateOf(false) }
    val requestDismiss: () -> Unit = { if (editing != draft) discard = true else onDismiss() }
    val style = rememberCharacterStyle()
    val palette = style.toCharacterMiuixPalette()
    CharacterBackHandler {
        if (selectingTarget != null) {
            selectingTarget = null
        } else {
            requestDismiss()
        }
    }
    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (AppConfig.isNightTheme) 0.34f else 0.22f))
                .clickable(onClick = requestDismiss)
        )
        LegadoMiuixCard(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .heightIn(max = 620.dp),
            color = style.colors.page,
            contentColor = style.colors.text,
            cornerRadius = style.radius,
            insidePadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        if (draft.id > 0) "编辑关系" else "添加关系",
                        color = style.colors.text,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                item {
                    CharacterSelectField("角色 A", characters.firstOrNull { it.id == editing.fromCharacterId }) {
                        selectingTarget = RelationSelectTarget.FROM
                    }
                }
                item {
                    CharacterSelectField("角色 B", characters.firstOrNull { it.id == editing.toCharacterId }) {
                        selectingTarget = RelationSelectTarget.TO
                    }
                }
                item { CharacterTextField("关系名称", editing.relationName, { editing = editing.copy(relationName = it) }, singleLine = true) }
                item { CharacterTextField("关系属性", editing.relationType, { editing = editing.copy(relationType = it) }, singleLine = true) }
                item {
                    Column {
                        Text("关系强度 ${editing.strength}", color = style.colors.subText, fontSize = 13.sp)
                        LegadoMiuixSlider(
                            value = editing.strength.toFloat(),
                            onValueChange = { editing = editing.copy(strength = it.roundToInt().coerceIn(0, 100)) },
                            palette = palette,
                            valueRange = 0f..100f
                        )
                    }
                }
                item { CharacterTextField("关系说明", editing.description, { editing = editing.copy(description = it) }, minLines = 3) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LegadoMiuixActionButton(
                            text = "取消",
                            palette = palette,
                            onClick = requestDismiss,
                            modifier = Modifier.weight(1f),
                            cornerRadius = style.smallRadius
                        )
                        LegadoMiuixActionButton(
                            text = "保存",
                            palette = palette,
                            onClick = { onChange(editing) },
                            modifier = Modifier.weight(1f),
                            primary = true,
                            cornerRadius = style.smallRadius
                        )
                    }
                }
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text("放弃未保存的关系修改？") },
        confirmButton = { KnowledgeTextAction(onClick = { discard = false; onDismiss() }) { Text("放弃") } },
        dismissButton = { KnowledgeTextAction(onClick = { discard = false }) { Text("继续编辑") } }
    )
    selectingTarget?.let { target ->
        CharacterSelectDialog(
            title = if (target == RelationSelectTarget.FROM) "选择角色 A" else "选择角色 B",
            characters = characters,
            selectedId = if (target == RelationSelectTarget.FROM) editing.fromCharacterId else editing.toCharacterId,
            onDismiss = { selectingTarget = null },
            onSelect = { id ->
                editing = if (target == RelationSelectTarget.FROM) {
                    editing.copy(fromCharacterId = id)
                } else {
                    editing.copy(toCharacterId = id)
                }
                selectingTarget = null
            }
        )
    }
}

@Composable
internal fun CharacterBackHandler(onBack: () -> Unit) {
    val activity = LocalContext.current as? AppCompatActivity ?: return
    val currentOnBack by rememberUpdatedState(onBack)
    DisposableEffect(activity) {
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                currentOnBack()
            }
        }
        activity.onBackPressedDispatcher.addCallback(callback)
        onDispose {
            callback.remove()
        }
    }
}

@Composable
private fun CharacterSelectField(
    label: String,
    selected: BookCharacter?,
    onClick: () -> Unit
) {
    val style = rememberCharacterStyle()
    Column {
        Text(label, color = style.colors.subText, fontSize = 13.sp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .clickable(onClick = onClick),
            color = style.colors.card,
            shape = RoundedCornerShape(style.smallRadius),
            border = androidx.compose.foundation.BorderStroke(1.dp, style.colors.stroke)
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selected != null) {
                    CharacterAvatar(selected.avatar, selected.displayName(), 38)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = if (selected != null) 10.dp else 0.dp)
                ) {
                    Text(
                        text = selected?.displayName() ?: "请选择角色",
                        color = style.colors.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    selected?.identity?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = style.colors.subText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text("更换", color = style.colors.accent, fontSize = 13.sp)
            }
        }
    }
}

private enum class RelationSelectTarget {
    FROM, TO
}

@Composable
private fun CharacterSelectDialog(
    title: String,
    characters: List<BookCharacter>,
    selectedId: Long,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit
) {
    val style = rememberCharacterStyle()
    var query by rememberSaveable { mutableStateOf("") }
    val keyword = query.trim()
    val visible = characters.filter { character ->
        keyword.isEmpty() || listOf(character.displayName(), character.identity, character.roleLabel(),
            character.genderLabel()).any { it.contains(keyword, ignoreCase = true) }
    }
    val palette = style.toCharacterMiuixPalette()
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        LegadoMiuixCard(
            modifier = Modifier.fillMaxWidth().imePadding().heightIn(max = 580.dp),
            color = style.colors.card, contentColor = style.colors.text,
            cornerRadius = style.radius, insidePadding = PaddingValues(14.dp)
        ) {
            Text(title, color = style.colors.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            KnowledgeField(query, { query = it }, Modifier.fillMaxWidth(),
                singleLine = true, placeholder = "搜索角色姓名、身份")
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("显示 ${visible.size} / ${characters.size} 位角色", color = style.colors.subText,
                    fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (query.isNotEmpty()) KnowledgeTextAction(onClick = { query = "" }) { Text("清空") }
            }
            if (visible.isEmpty()) {
                Text(if (characters.isEmpty()) "暂无角色" else "没有匹配的角色",
                    color = style.colors.subText, modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    textAlign = TextAlign.Center)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 350.dp).weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visible, key = { it.id }) { character ->
                        val selected = character.id == selectedId
                        LegadoMiuixCard(
                            modifier = Modifier.fillMaxWidth().selectable(
                                selected = selected, role = Role.RadioButton,
                                onClick = { onSelect(character.id) }
                            ),
                            color = if (selected) style.colors.accent.copy(alpha = 0.14f) else style.colors.page,
                            contentColor = style.colors.text, cornerRadius = style.smallRadius,
                            insidePadding = PaddingValues(10.dp)
                        ) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                CharacterAvatar(character.avatar, character.displayName(), 44)
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(character.displayName(), color = style.colors.text,
                                        fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    Text(listOfNotNull(character.identity.takeIf { it.isNotBlank() },
                                        character.roleLabel(), character.genderLabel()).joinToString(" · "),
                                        color = style.colors.subText, fontSize = 13.sp, maxLines = 3,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                KnowledgeRadio(selected = selected, onClick = null)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LegadoMiuixActionButton("取消", palette, onDismiss, Modifier.fillMaxWidth(), minHeight = 48.dp)
        }
    }
}

@Composable
private fun RolePill(text: String, compact: Boolean, modifier: Modifier = Modifier) {
    val style = rememberCharacterStyle()
    Surface(
        modifier = modifier,
        color = style.colors.accent.copy(alpha = 0.13f),
        shape = RoundedCornerShape(style.smallRadius)
    ) {
        Text(
            text = text,
            color = style.colors.accent,
            fontSize = if (compact) 11.sp else 13.sp,
            modifier = Modifier.padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 4.dp else 6.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun SmallAction(text: String, onClick: () -> Unit, danger: Boolean = false) {
    val style = rememberCharacterStyle()
    LegadoMiuixActionButton(
        text = text, palette = style.toCharacterMiuixPalette(), onClick = onClick,
        danger = danger, minHeight = 48.dp, minWidth = 0.dp,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    )
}

@Composable
fun EmptyCharacterCard(text: String) {
    val style = rememberCharacterStyle()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp),
        color = style.colors.card,
        shape = RoundedCornerShape(style.radius)
    ) {
        Text(
            text = text,
            color = style.colors.subText,
            fontSize = 14.sp,
            modifier = Modifier.padding(22.dp)
        )
    }
}

@Composable
fun CharacterAvatar(
    path: String,
    contentDescription: String,
    sizeDp: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    AndroidView(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(rememberCharacterStyle().colors.card),
        factory = {
            ImageView(it).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                this.contentDescription = contentDescription
            }
        },
        update = { imageView ->
            val target = path.trim()
            if (imageView.tag != target) {
                imageView.tag = target
                ImageLoader.load(context, target.ifBlank { null })
                    .placeholder(R.drawable.ic_bottom_person)
                    .error(R.drawable.ic_bottom_person)
                    .into(imageView)
            }
        },
        onRelease = { it.releaseComposeImage() }
    )
}
