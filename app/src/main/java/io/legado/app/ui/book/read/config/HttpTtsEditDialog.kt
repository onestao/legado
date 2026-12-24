package io.legado.app.ui.book.read.config

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable

import android.app.Activity.RESULT_OK
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.code.CodeEditActivity
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixPalette
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.utils.GSON
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField

class HttpTtsEditDialog() : BaseDialogFragment(0) {

    constructor(id: Long) : this() {
        arguments = Bundle().apply {
            putLong("id", id)
        }
    }

    private val viewModel by viewModels<HttpTtsEditViewModel>()
    private var draft by mutableStateOf(HttpTtsEditDraft())
    private var focusedField by mutableStateOf(HttpTtsField.Url)
    private var launchedField = HttpTtsField.Url

    private val textEditLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.getStringExtra("text")?.let { text ->
                draft = draft.withField(launchedField, text)
            }
        }
    }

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
                    HttpTtsEditScreen(
                        draft = draft,
                        onDraftChange = { draft = it },
                        onFocus = { focusedField = it },
                        onSave = ::save,
                        onLogin = ::saveAndLogin,
                        onFullEdit = ::openFullEdit,
                        onCopy = { context?.sendToClip(GSON.toJson(draft.toHttpTts(viewModel.id))) },
                        onPaste = { viewModel.importFromClip(draft.toHttpTts(viewModel.id)) { draft = it.toDraft() } },
                        onShowLoginHeader = ::showLoginHeader,
                        onClearLoginHeader = {
                            showComposeConfirmDialog(
                                title = "清除登录头",
                                message = "清除已保存的登录请求头，后续可能需要重新登录。",
                                positiveText = "清除", negativeText = "取消", dangerPositive = true,
                                onPositive = {
                                    val tts = draft.toHttpTts(viewModel.id)
                                    tts.removeLoginHeader()
                                    draft = tts.toDraft()
                                }
                            )
                        },
                        onLog = { showDialogFragment<AppLogDialog>() },
                        onHelp = { showHelp("httpTTSHelp") },
                        onClose = { dismiss() }
                    )
                }
            }
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        launchedField = savedInstanceState?.getString("launchedEditField")
            ?.let { name -> HttpTtsField.entries.firstOrNull { it.name == name } } ?: launchedField
        val initialJson = arguments?.getString(ARG_INITIAL_JSON)
        viewModel.initData(arguments) {
            draft = it.toDraft()
            if (!initialJson.isNullOrBlank()) {
                runCatching { GSON.fromJson(initialJson, HttpTTS::class.java) }
                    .getOrNull()?.let { override -> draft = override.toDraft() }
            }
        }
        if (arguments?.getLong("id", 0L) == 0L && !initialJson.isNullOrBlank()) {
            runCatching { GSON.fromJson(initialJson, HttpTTS::class.java) }
                .getOrNull()?.let { override -> draft = override.toDraft() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("launchedEditField", launchedField.name)
        super.onSaveInstanceState(outState)
    }

    private fun save() {
        val tts = draft.toHttpTts(viewModel.id)
        if (!validate(tts)) return
        viewModel.save(tts) { saved ->
            TtsEngineMetadataStore.removeHttpGatewayProfileJson(saved.id)
            dismissAllowingStateLoss()
            toastOnUi("保存成功")
        }
    }

    private fun saveAndLogin() {
        val tts = draft.toHttpTts(viewModel.id)
        if (!validate(tts)) return
        if (tts.loginUrl.isNullOrBlank()) {
            toastOnUi("登录url不能为空")
            return
        }
        viewModel.save(tts) { saved ->
            startActivity<SourceLoginActivity> {
                putExtra("type", "httpTts")
                putExtra("key", saved.id.toString())
            }
        }
    }

    private fun validate(httpTTS: HttpTTS): Boolean {
        if (httpTTS.name.isBlank()) {
            toastOnUi("名称不能为空")
            return false
        }
        if (httpTTS.url.isBlank()) {
            toastOnUi("朗读 URL 不能为空")
            return false
        }
        fun validJsonCatalog(value: String): Boolean {
            val text = value.trim()
            return text.isBlank() || text.isJsonArray() || text.isJsonObject()
        }
        if (!validJsonCatalog(httpTTS.speakersJson)) {
            toastOnUi("发言人列表 JSON 必须是数组或对象")
            return false
        }
        if (!validJsonCatalog(httpTTS.emotionsJson)) {
            toastOnUi("情绪列表 JSON 必须是数组或对象")
            return false
        }
        return true
    }

    private fun openFullEdit() {
        launchedField = focusedField
        val currentText = draft.field(launchedField)
        val intent = Intent(requireActivity(), CodeEditActivity::class.java).apply {
            putExtra("text", currentText)
            putExtra("title", launchedField.label)
            putExtra("cursorPosition", currentText.length)
        }
        textEditLauncher.launch(intent)
    }

    private fun showLoginHeader() {
        showComposeConfirmDialog(
            title = getString(R.string.login_header),
            message = draft.toHttpTts(viewModel.id).getLoginHeader(),
            showNegative = false,
            messageInContent = true,
            onPositive = {}
        )
    }

    private fun isSame(): Boolean {
        val old = viewModel.httpTTS ?: return draft == HttpTtsEditDraft()
        return draft.toHttpTts(viewModel.id).equal(old)
    }

    override fun dismiss() {
        if (!isSame()) {
            showComposeConfirmDialog(
                title = getString(R.string.exit),
                message = getString(R.string.exit_no_save),
                positiveText = "继续编辑",
                negativeText = "放弃未保存的修改",
                onPositive = {},
                onNegative = { dismissWithoutConfirm() }
            )
        } else {
            super.dismiss()
        }
    }

    private fun dismissWithoutConfirm() {
        super.dismiss()
    }

    companion object {
        private const val ARG_INITIAL_JSON = "initialJson"

        fun newInstance(id: Long = 0L, initialJson: String? = null): HttpTtsEditDialog {
            return HttpTtsEditDialog().apply {
                arguments = Bundle().apply {
                    if (id != 0L) putLong("id", id)
                    if (!initialJson.isNullOrBlank()) putString(ARG_INITIAL_JSON, initialJson)
                }
            }
        }
    }
}

private enum class HttpTtsField(val label: String) {
    Name("名称"),
    Speakers("发言人列表 JSON"),
    Emotions("情绪列表 JSON"),
    Url("url"),
    ContentType("Content-Type"),
    ConcurrentRate("并发率"),
    SynthesisThreadCount("生成线程数"),
    LoginUrl("登录 URL"),
    LoginUi("登录 UI"),
    LoginCheckJs("登录检测 JS"),
    Header("Header"),
    JsLib("jsLib")
}

private data class HttpTtsEditDraft(
    val name: String = "",
    val speakersJson: String = "",
    val emotionsJson: String = "",
    val url: String = "",
    val contentType: String = "",
    val concurrentRate: String = "0",
    val synthesisThreadCount: String = "1",
    val loginUrl: String = "",
    val loginUi: String = "",
    val loginCheckJs: String = "",
    val header: String = "",
    val jsLib: String = "",
    val enabledCookieJar: Boolean? = false
) {
    fun field(field: HttpTtsField): String = when (field) {
        HttpTtsField.Name -> name
        HttpTtsField.Speakers -> speakersJson
        HttpTtsField.Emotions -> emotionsJson
        HttpTtsField.Url -> url
        HttpTtsField.ContentType -> contentType
        HttpTtsField.ConcurrentRate -> concurrentRate
        HttpTtsField.SynthesisThreadCount -> synthesisThreadCount
        HttpTtsField.LoginUrl -> loginUrl
        HttpTtsField.LoginUi -> loginUi
        HttpTtsField.LoginCheckJs -> loginCheckJs
        HttpTtsField.Header -> header
        HttpTtsField.JsLib -> jsLib
    }

    fun withField(field: HttpTtsField, value: String): HttpTtsEditDraft = when (field) {
        HttpTtsField.Name -> copy(name = value)
        HttpTtsField.Speakers -> copy(speakersJson = value)
        HttpTtsField.Emotions -> copy(emotionsJson = value)
        HttpTtsField.Url -> copy(url = value)
        HttpTtsField.ContentType -> copy(contentType = value)
        HttpTtsField.ConcurrentRate -> copy(concurrentRate = value)
        HttpTtsField.SynthesisThreadCount -> copy(synthesisThreadCount = value)
        HttpTtsField.LoginUrl -> copy(loginUrl = value)
        HttpTtsField.LoginUi -> copy(loginUi = value)
        HttpTtsField.LoginCheckJs -> copy(loginCheckJs = value)
        HttpTtsField.Header -> copy(header = value)
        HttpTtsField.JsLib -> copy(jsLib = value)
    }

    fun toHttpTts(id: Long?): HttpTTS {
        return HttpTTS(
            id = id ?: HttpTTS.nextId(),
            name = name,
            url = url,
            contentType = contentType,
            concurrentRate = concurrentRate,
            synthesisThreadCount = synthesisThreadCount.toIntOrNull()?.coerceIn(1, 8) ?: 1,
            loginUrl = loginUrl,
            loginUi = loginUi,
            loginCheckJs = loginCheckJs,
            header = header,
            jsLib = jsLib,
            speakersJson = speakersJson,
            emotionsJson = emotionsJson,
            enabledCookieJar = enabledCookieJar
        )
    }
}

private fun HttpTTS.toDraft(): HttpTtsEditDraft {
    return HttpTtsEditDraft(
        name = name,
        speakersJson = speakersJson,
        emotionsJson = emotionsJson,
        url = url,
        contentType = contentType.orEmpty(),
        concurrentRate = concurrentRate.orEmpty(),
        synthesisThreadCount = synthesisThreadCount.coerceIn(1, 8).toString(),
        loginUrl = loginUrl.orEmpty(),
        loginUi = loginUi.orEmpty(),
        loginCheckJs = loginCheckJs.orEmpty(),
        header = header.orEmpty(),
        jsLib = jsLib.orEmpty(),
        enabledCookieJar = enabledCookieJar
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HttpTtsEditScreen(
    draft: HttpTtsEditDraft,
    onDraftChange: (HttpTtsEditDraft) -> Unit,
    onFocus: (HttpTtsField) -> Unit,
    onSave: () -> Unit,
    onLogin: () -> Unit,
    onFullEdit: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onShowLoginHeader: () -> Unit,
    onClearLoginHeader: () -> Unit,
    onLog: () -> Unit,
    onHelp: () -> Unit,
    onClose: () -> Unit
) {
    val colors = rememberHttpTtsEditColors()
    val context = LocalContext.current
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.page,
            shape = RoundedCornerShape(context.composePanelRadius())
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
                AppChromeTopBar("HTTP 朗读规则", colors.page, colors.text, rememberAppManagementPalette(), onClose) {}
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RuleHeading("规则工具", colors)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HeaderAction("复制规则", colors, onCopy)
                        HeaderAction("粘贴规则", colors, onPaste)
                        HeaderAction("日志", colors, onLog)
                        HeaderAction("帮助", colors, onHelp)
                    }
                    RuleHeading("基础信息与音色", colors)
                    EditField(HttpTtsField.Name, draft.name, { onDraftChange(draft.copy(name = it)) }, onFocus, singleLine = true, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.Speakers, draft.speakersJson, { onDraftChange(draft.copy(speakersJson = it)) }, onFocus, minLines = 4, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.Emotions, draft.emotionsJson, { onDraftChange(draft.copy(emotionsJson = it)) }, onFocus, minLines = 3, onFullEdit = onFullEdit)
                SelectionContainer {
                    Text(
                        text = "发言人可填 [{\"speakerName\":\"晓晓\",\"toneID\":\"xxx\"}]，也可用 [{\"groupName\":\"女声\",\"items\":[...]}] 分组；情绪字段使用 emotionName / emotionTag。",
                        color = colors.subText,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                    RuleHeading("请求与合成", colors)
                    EditField(HttpTtsField.Url, draft.url, { onDraftChange(draft.copy(url = it)) }, onFocus, minLines = 4, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.ContentType, draft.contentType, { onDraftChange(draft.copy(contentType = it)) }, onFocus, singleLine = true, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.ConcurrentRate, draft.concurrentRate, { onDraftChange(draft.copy(concurrentRate = it)) }, onFocus, singleLine = true, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.SynthesisThreadCount, draft.synthesisThreadCount, { onDraftChange(draft.copy(synthesisThreadCount = it)) }, onFocus, singleLine = true, onFullEdit = onFullEdit)
                    RuleHeading("登录与授权", colors)
                    Text("登录会先保存当前规则；登录头可能包含凭据。", color = colors.subText, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HeaderAction("保存并登录", colors, onLogin)
                        HeaderAction("查看登录头", colors, onShowLoginHeader)
                        HeaderAction("清登录头", colors, onClearLoginHeader)
                    }
                    EditField(HttpTtsField.LoginUrl, draft.loginUrl, { onDraftChange(draft.copy(loginUrl = it)) }, onFocus, minLines = 2, onFullEdit = onFullEdit)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text("保留登录 Cookie", color = colors.text)
                    LegadoMiuixSwitch(
                        checked = draft.enabledCookieJar == true,
                        onCheckedChange = { onDraftChange(draft.copy(enabledCookieJar = it)) },
                        palette = colors.toAudioPalette()
                    )
                }
                    EditField(HttpTtsField.LoginUi, draft.loginUi, { onDraftChange(draft.copy(loginUi = it)) }, onFocus, minLines = 3, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.LoginCheckJs, draft.loginCheckJs, { onDraftChange(draft.copy(loginCheckJs = it)) }, onFocus, minLines = 3, onFullEdit = onFullEdit)
                    RuleHeading("请求头与脚本库", colors)
                    Text("请求头和脚本可能包含密钥，请勿公开分享。", color = colors.subText, fontSize = 13.sp)
                    EditField(HttpTtsField.Header, draft.header, { onDraftChange(draft.copy(header = it)) }, onFocus, minLines = 3, onFullEdit = onFullEdit)
                    EditField(HttpTtsField.JsLib, draft.jsLib, { onDraftChange(draft.copy(jsLib = it)) }, onFocus, minLines = 4, onFullEdit = onFullEdit)
                    Spacer(modifier = Modifier.height(12.dp))
                }
                LegadoMiuixActionButton("保存规则", colors.toAudioPalette(), onSave,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp), primary = true, minHeight = 48.dp)
            }
        }
    }
}

@Composable
private fun HeaderAction(text: String, colors: HttpTtsEditColors, onClick: () -> Unit) {
    LegadoMiuixActionButton(
        text = text,
        palette = colors.toAudioPalette(),
        onClick = onClick,
        minWidth = 0.dp,
        minHeight = 48.dp,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    )
}

@Composable
private fun EditField(
    field: HttpTtsField,
    value: String,
    onValueChange: (String) -> Unit,
    onFocus: (HttpTtsField) -> Unit,
    singleLine: Boolean = false,
    minLines: Int = 2,
    onFullEdit: (() -> Unit)? = null
) {
    val colors = rememberHttpTtsEditColors()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    AudioRuleTextField(
        value = value,
        onValueChange = onValueChange,
        label = field.label,
        surface = colors.card,
        textColor = colors.text,
        subTextColor = colors.subText,
        accent = colors.accent,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else minLines,
        modifier = Modifier.fillMaxWidth(),
        onFocused = { onFocus(field) },
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        supportingText = when (field) {
            HttpTtsField.Speakers -> ({ Text("可为空；为空时该 HTTP TTS 会作为普通发言人使用。", color = colors.subText) })
            HttpTtsField.Emotions -> ({ Text("可为空；填写后角色和快捷选择可选默认情绪。", color = colors.subText) })
            else -> null
        }
    )
    onFullEdit?.let { open ->
        TextButton(onClick = { onFocus(field); open() }) { Text("全屏编辑 ${field.label}", color = colors.accent) }
    }
    }
}

@Composable
private fun RuleHeading(title: String, colors: HttpTtsEditColors) {
    Text(title, color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp))
}

/** Preview-independent audio-rule adapter. Miuix 0.8.8 has no supportingText
 * slot, so the original same-field help remains immediately below the native control. */
@Composable
internal fun AudioRuleTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    surface: Color,
    textColor: Color,
    subTextColor: Color,
    accent: Color,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    minLines: Int = 1,
    shape: Shape? = null,
    onFocused: (() -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null
) {
    val focusModifier = Modifier.onFocusChanged { if (it.isFocused) onFocused?.invoke() }
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        Column(modifier = modifier) {
            MiuixTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().then(focusModifier),
                label = label,
                backgroundColor = surface,
                labelColor = subTextColor,
                borderColor = accent,
                cornerRadius = LocalContext.current.composeActionRadius(),
                singleLine = singleLine,
                minLines = if (singleLine) 1 else minLines,
                textStyle = LocalTextStyle.current.copy(color = textColor)
            )
            supportingText?.let { help ->
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp)
                ) {
                    CompositionLocalProvider(
                        LocalTextStyle provides androidx.compose.material3.MaterialTheme.typography.bodySmall
                    ) {
                        help()
                    }
                }
            }
        }
    } else {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = singleLine,
            minLines = if (singleLine) 1 else minLines,
            modifier = modifier.then(focusModifier),
            shape = shape ?: OutlinedTextFieldDefaults.shape,
            supportingText = supportingText
        )
    }
}

private fun HttpTtsEditColors.toAudioPalette() = LegadoMiuixPalette(
    accent = accent,
    surface = page,
    surfaceVariant = card,
    primaryText = text,
    secondaryText = subText,
    danger = Color.Red,
    onAccent = if (ColorUtils.prefersDarkForeground(accent.toArgb())) Color.Black else Color.White
)

private data class HttpTtsEditColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color
)

@Composable
private fun rememberHttpTtsEditColors(): HttpTtsEditColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val scheme = context.uiDesignColorSchemeOrNull(rememberUiDesignSettings())
    return HttpTtsEditColors(
        page = scheme?.background ?: Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = scheme?.surfaceContainerLow ?: Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = scheme?.outlineVariant ?: Color(if (night) 0x26ffffff else 0x18000000),
        accent = scheme?.primary ?: Color(ColorUtils.blendColors(context.accentColor, if (night) 0xffffffff.toInt() else 0xff000000.toInt(), 0.04f))
    )
}
