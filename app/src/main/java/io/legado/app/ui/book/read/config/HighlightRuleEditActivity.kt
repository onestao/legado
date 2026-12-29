package io.legado.app.ui.book.read.config

import android.os.Build
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import android.content.Intent
import android.view.View
import androidx.viewbinding.ViewBinding
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.activity.result.contract.ActivityResultContracts
import com.google.gson.Gson
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.help.book.highlight.HighlightDocument
import io.legado.app.help.book.highlight.HighlightMatcher
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRules
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.reader.ReaderAssetReferences
import io.legado.app.help.reader.ReaderAssets
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.nodes.Document

class HighlightRuleEditActivity : BaseActivity<ViewBinding>() {
    // Target-36 Android 16 defaults to real cross-activity Back. This editor
    // has no explicit manifest opt-in, so keep older/e-ink roots unchanged.
    private val nativeRootBack by lazy {
        HighlightRuleEditorBackPolicy.usePlatformRoot(Build.VERSION.SDK_INT, AppConfig.isEInkMode)
    }
    override val usePlatformRootBack get() = nativeRootBack

    private lateinit var root: ComposeView
    override val binding: ViewBinding by lazy {
        root = ComposeView(this).apply {
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        object : ViewBinding { override fun getRoot(): View = this@HighlightRuleEditActivity.root }
    }
    private var rule by mutableStateOf(HighlightRule())
    private var sample by mutableStateOf("")
    private var html by mutableStateOf<String?>(null)
    private var fontLabel by mutableStateOf("")
    private var imageLabel by mutableStateOf("")
    private var loaded by mutableStateOf(false)
    private var saving by mutableStateOf(false)
    private var selectingAsset by mutableStateOf(false)
    private val ready get() = loaded && !saving && !selectingAsset
    private var previewJob: Job? = null
    private var assetLabelJob: Job? = null
    private var pendingFont: String? = null
    private var pendingImage: String? = null
    private var openingRule: HighlightRule? = null
    private var openingSample = ""
    // A recreated dirty draft may not have its exact original baseline. Never
    // label it clean; no duplicate draft data is placed in the state bundle.
    private var restoredDirty = false
    private var localBackGuard: OnBackPressedCallback? = null

    private fun isDirty(): Boolean = HighlightRuleEditorBackPolicy.isDirty(
        loaded, restoredDirty, rule == openingRule, sample == openingSample
    )

    private fun updateBackGuard() {
        localBackGuard?.isEnabled = HighlightRuleEditorBackPolicy.interceptBack(
            nativeRootBack, isDirty(), saving, selectingAsset
        )
    }

    // Existing toolbar Back refuses while saving. Preserve lower API/e-ink
    // root fallback; close the app-exit bypass for this native admission.
    override fun finish() {
        if (HighlightRuleEditorBackPolicy.canExit(nativeRootBack, saving)) super.finish()
    }

    override fun finishAfterTransition() {
        if (HighlightRuleEditorBackPolicy.canExit(nativeRootBack, saving)) super.finishAfterTransition()
    }
    private val fontPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            pendingFont = result.data?.getStringExtra("assetId")
            applyAssetSelection()
        }
    }
    private val imagePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            pendingImage = result.data?.getStringExtra("assetId")
            applyAssetSelection()
        }
    }
    private val editingId get() = intent.getStringExtra("id")
    private val types = listOf("textColor", "background", "underline", "doubleLine", "wavyLine", "strikethrough")
    private val typeLabels = listOf("文字上色", "背景上色", "下划线", "双下划线", "波浪线", "删除线")
    private val colors = listOf("accent", "red", "orange", "yellow", "green", "teal", "blue", "purple", "pink", "brown", "gray")
    private val colorLabels = listOf("阅读强调色", "红色", "橙色", "黄色", "绿色", "青色", "蓝色", "紫色", "粉色", "棕色", "灰色")

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        if (nativeRootBack) {
            localBackGuard = onBackPressedDispatcher.addCallback(this, false) {
                // Dirty committed Back keeps the existing discard/finish behavior.
                finish()
            }
        }
        updateBackGuard()
        if (pendingFont == null) pendingFont = savedInstanceState?.getString("pendingFont")
        if (pendingImage == null) pendingImage = savedInstanceState?.getString("pendingImage")
        root.setContent {
            HighlightRuleEditScreen(
                rule = rule, sample = sample, ready = ready, html = html,
                typeLabel = typeLabels.getOrNull(types.indexOf(rule.styleType)) ?: rule.styleType,
                colorLabel = colorLabels.getOrNull(colors.indexOf(rule.styleColorType)) ?: rule.styleColorType,
                fontLabel = fontLabel, imageLabel = imageLabel,
                onChange = { edited ->
                    if (ready) {
                        val changedCss = edited.styleCssText != rule.styleCssText
                        rule = edited
                        updateBackGuard()
                        if (changedCss) updateAssetLabels()
                    }
                },
                onSampleChange = { if (ready) { sample = it; updateBackGuard() } },
                onType = {
                    if (ready) showComposeChoiceListDialog(getString(R.string.highlight_rule_type), typeLabels) {
                        if (ready) { rule = rule.copy(styleType = types[it]); updateBackGuard() }
                    }
                },
                onColor = {
                    if (ready) showComposeChoiceListDialog(getString(R.string.highlight_rule_color), colorLabels) {
                        if (ready) { rule = rule.copy(styleColorType = colors[it]); updateBackGuard() }
                    }
                },
                onFont = {
                    if (ready) fontPicker.launch(Intent(this, ReaderAssetManageActivity::class.java)
                        .putExtra("pickKind", "font").putExtra("selectedId", ReaderAssetReferences.selectedFont(rule.styleCssText)))
                },
                onImage = {
                    if (ready) imagePicker.launch(Intent(this, ReaderAssetManageActivity::class.java)
                        .putExtra("pickKind", "image").putExtra("selectedId", rule.asset))
                },
                onPreview = { preview() }, onSave = { save() }, onBack = { if (!saving) finish() }
            )
        }
        lifecycleScope.launch {
            try {
                val saved = savedInstanceState?.getString("draft")
                rule = if (saved != null) Gson().fromJson(saved, HighlightRule::class.java) else {
                    val id = editingId
                    if (id == null) HighlightRule() else withContext(Dispatchers.IO) {
                        HighlightRules.store.all().find { it.id == id }
                            ?: error("此高亮规则已被删除，请返回管理页刷新")
                    }
                }
                rule = rule.copy(
                    name = rule.name.take(512), groupName = rule.groupName.take(512),
                    keyword = rule.keyword.take(16384), styleCssText = rule.styleCssText.take(32768)
                )
                sample = (savedInstanceState?.getString("sample") ?: getString(R.string.highlight_rule_sample_text)).take(4096)
                openingRule = rule
                openingSample = sample
                restoredDirty = saved != null &&
                    savedInstanceState?.getBoolean("predictiveBackDirty", true) == true
                loaded = true
                updateBackGuard()
                updateAssetLabels()
                applyAssetSelection()
                preview(showError = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                toastOnUi(error.localizedMessage)
            }
        }
    }

    private fun updateAssetLabels() {
        assetLabelJob?.cancel()
        val css = rule.styleCssText
        val fontId = ReaderAssetReferences.selectedFont(css)
        val imageId = rule.asset
        assetLabelJob = lifecycleScope.launch {
            val names = withContext(Dispatchers.IO) {
                runCatching { fontId?.let { ReaderAssets.store.find(it)?.name } to imageId?.let { ReaderAssets.store.find(it)?.name } }
                    .getOrDefault(null to null)
            }
            val font = names.first ?: when {
                fontId != null -> getString(R.string.reader_assets_missing)
                Regex("(?i)font-family\\s*:").containsMatchIn(css) && !css.contains("reeden-font:", true) -> "自定义 CSS 字体"
                else -> getString(R.string.reader_assets_follow_font)
            }
            fontLabel = font
            imageLabel = names.second ?: if (imageId == null) getString(R.string.reader_assets_no_image) else "原规则背景"
        }
    }

    private fun applyAssetSelection() {
        if (!loaded || saving || selectingAsset) return
        pendingFont?.let { id ->
            pendingFont = null
            rule = rule.copy(styleCssText = ReaderAssetReferences.withFont(rule.styleCssText, id.ifEmpty { null }).take(32768))
            updateBackGuard()
            updateAssetLabels(); preview(showError = false)
        }
        pendingImage?.let { id ->
            selectingAsset = true
            updateBackGuard()
            lifecycleScope.launch {
                try {
                    val asset = withContext(Dispatchers.IO) { if (id.isEmpty()) null else
                        ReaderAssets.store.find(id)?.takeIf { it.kind == "image" } ?: error(getString(R.string.reader_assets_missing)) }
                    rule = rule.copy(asset = asset?.id, imageWidth = asset?.width ?: 0, imageHeight = asset?.height ?: 0)
                    pendingImage = null
                    updateAssetLabels()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    toastOnUi(error.localizedMessage)
                } finally {
                    selectingAsset = false
                    updateBackGuard()
                    if (!isDestroyed) preview(showError = false)
                }
            }
        }
    }

    private fun draft(): HighlightRule = rule.copy(
        name = rule.name.trim(), groupName = rule.groupName.trim(),
        styleMode = if (rule.styleCssText.isBlank()) "" else "advanced",
        bookUrl = if (rule.global) null else rule.bookUrl ?: intent.getStringExtra("bookUrl")
    )

    private fun save() {
        if (!loaded || saving || selectingAsset) return
        val value = draft()
        val invalid = HighlightMatcher.validationError(value)
        if (value.enabled && invalid != null) { toastOnUi(invalid); return }
        if (!value.global && value.bookUrl == null) { toastOnUi(R.string.highlight_rule_bind_hint); return }
        val warnings = value.importWarning.split("；").filter { it.startsWith("背景图片未导入") } +
            listOfNotNull(invalid?.let { "表达式不可用：" + it },
                if (value.styleCssText.contains("reeden-font:", true)) "未附带 Reeden 字体，使用当前阅读字体" else null)
        saving = true
        updateBackGuard()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val updated = value.copy(importWarning = warnings.joinToString("；"))
                    val id = editingId
                    if (id == null) HighlightRules.store.put(updated)
                    else HighlightRules.store.update(id) { updated }
                }
                setResult(RESULT_OK)
                super.finish() // this exact successful save owns the terminal exit
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                toastOnUi(error.localizedMessage)
            } finally {
                saving = false
                updateBackGuard()
            }
        }
    }

    private fun preview(showError: Boolean = true) {
        if (!loaded || saving || selectingAsset) return
        previewJob?.cancel()
        val value = draft().copy(enabled = true)
        HighlightMatcher.validationError(value)?.let {
            if (showError) toastOnUi(it)
            return
        }
        val palette = HighlightRules.palette()
        val alignment = if (ReadBookConfig.textFullJustify) "justify" else "start"
        val title = getString(R.string.highlight_rule_sample_title)
        val sample = sample
        previewJob = lifecycleScope.launch {
            try {
                val html = withContext(Dispatchers.Default) {
                    val document = Document.createShell("")
                    document.head().appendElement("meta").attr("charset", "UTF-8")
                    document.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width,initial-scale=1")
                    document.head().appendElement("style").appendText(
                        "body{--legado-highlight-room-left:20px;--legado-highlight-room-right:20px;" +
                            "font:18px/1.8 serif;padding:12px;overflow-wrap:break-word;text-align:$alignment;" +
                            "color:${palette.text};background:${palette.background}}h2{font-size:1.15em}p{margin:.8em 0}")
                    document.body().appendElement("h2").text(title)
                    sample.lineSequence().forEach { document.body().appendElement("p").text(it) }
                    HighlightDocument.apply(document.outerHtml(), listOf(value), palette) {
                        "https://highlight-preview.epub.local/highlight-asset/" + it
                    }
                }
                this@HighlightRuleEditActivity.html = html
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (showError) toastOnUi(error.localizedMessage)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingFont?.let { outState.putString("pendingFont", it) }
        pendingImage?.let { outState.putString("pendingImage", it) }
        if (loaded) {
            outState.putString("draft", Gson().toJson(draft()))
            outState.putString("sample", sample)
            outState.putBoolean("predictiveBackDirty", isDirty())
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        previewJob?.cancel()
        assetLabelJob?.cancel()
        super.onDestroy()
    }
}
