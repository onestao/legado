package io.legado.app.ui.book.read.config

import android.net.Uri
import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.help.book.highlight.HighlightImport
import io.legado.app.help.book.highlight.HighlightMatcher
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRuleSearch
import io.legado.app.help.book.highlight.HighlightRules
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadBook
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.utils.sendToClip
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Compose management host; all rule persistence remains with HighlightRules.store. */
class HighlightRuleManageActivity : BaseActivity<ViewBinding>() {
    private val composeRoot by lazy {
        ComposeView(this).apply {
            // Separate id from the legacy RecyclerView: never restore its incompatible saved state.
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }
    override val binding by lazy {
        object : ViewBinding { override fun getRoot(): View = composeRoot }
    }
    private var allRules by mutableStateOf<List<HighlightRule>>(emptyList())
    private var visibleRules by mutableStateOf<List<HighlightRule>>(emptyList())
    private var query by mutableStateOf("")
    private var bookUrl: String? = null
    private var busy by mutableStateOf(false)
    private var loaded by mutableStateOf(false)
    // Keep the old visible rows after a failed reload, but never declare the
    // latest model quiet/ready until a fresh successful read was accepted.
    private var freshModel = false
    private var loading by mutableStateOf(true)
    private var dragging by mutableStateOf(false)
    private var orderChanged = false
    private var loadVersion = 0
    private var loadJob: Job? = null
    private val canInteract get() = loaded && !loading && !busy && !dragging
    private val nativeBackEligible by lazy(LazyThreadSafetyMode.NONE) {
        Build.VERSION.SDK_INT >= 34 && !AppConfig.isEInkMode && ValueAnimator.areAnimatorsEnabled()
    }
    override val usePlatformRootBack: Boolean get() = nativeBackEligible
    private lateinit var ruleBack: ReaderRuleBackOwner
    private var rootFrameEpoch by mutableStateOf(0)
    private fun invalidateBackFrame() {
        rootFrameEpoch++
        if (::ruleBack.isInitialized) ruleBack.invalidateFrame(rootFrameEpoch)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::ruleBack.isInitialized) ruleBack.refresh()
    }

    private val importFile = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let(::importUri)
        ruleBack.externalCompleted()
    }
    private val exportFile = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            if (uri.scheme == "http" || uri.scheme == "https") {
                ruleBack.showConfirmDialog(getString(R.string.upload_url), uri.toString(),
                    positiveText = getString(R.string.copy_text), onPositive = { sendToClip(uri.toString()) })
            } else toastOnUi(R.string.export_success)
        }
        ruleBack.externalCompleted()
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        ruleBack = ReaderRuleBackOwner(this, usePlatformRootBack) { canInteract && freshModel && !orderChanged }
        bookUrl = intent.getStringExtra("bookUrl") ?: ReadBook.book?.bookUrl
        query = savedInstanceState?.getString("query").orEmpty()
        composeRoot.setLegadoContent {
            HighlightRuleManageScreen(
                allRules = allRules, visibleRules = visibleRules, query = query, bookUrl = bookUrl,
                loaded = loaded, loading = loading, busy = busy, dragging = dragging,
                onBack = { finish() }, onQuery = ::updateQuery,
                onAdd = ::addActions, onImport = ::pickFile, onExport = ::exportCurrentRules,
                onHelp = ::showRuleHelp, onAssets = { ruleBack.externalStarted(); startActivity<ReaderAssetManageActivity>() },
                onEdit = ::edit, onToggle = ::toggle, onActions = ::actions,
                onBeginDrag = ::beginDrag, onMove = ::swap, onEndDrag = ::finishDrag,
                rootFrameEpoch = rootFrameEpoch, onRootFrame = ruleBack::reportFrame, onMenuLease = ruleBack::menuLease, onSearchFocus = ruleBack::searchFocus
            )
        }
        if (savedInstanceState == null) intent.data?.let(::importUri)
    }

    override fun onResume() {
        super.onResume()
        load()
        ruleBack.externalCompleted()
    }

    private fun showRuleHelp() = ruleBack.showConfirmDialog(getString(R.string.highlight_rule_manage),
        getString(R.string.highlight_rule_help) + "\n\n" + getString(R.string.highlight_rule_render_hint),
        positiveText = getString(R.string.ok), showNegative = false, onPositive = {})

    private fun updateQuery(value: String) {
        if (!dragging && !busy) {
            invalidateBackFrame()
            query = value.take(512)
            renderRules()
        }
    }

    private fun addActions() {
        if (!canInteract) return
        ruleBack.showChoiceListDialog(getString(R.string.highlight_rule_manage),
            listOf(getString(R.string.add), getString(R.string.import_str))) {
            when (it) { 0 -> edit(null); 1 -> pickFile() }
        }
    }

    private fun pickFile() {
        if (!canInteract) return
        ruleBack.externalStarted()
        importFile.launch {
            mode = HandleFileContract.FILE
            title = getString(R.string.highlight_rule_manage)
            allowExtensions = arrayOf("red")
        }
    }

    private fun importUri(uri: Uri) {
        work {
            val report = withContext(Dispatchers.IO) { HighlightImport.importUri(uri, bookUrl) }
            ruleBack.showConfirmDialog(getString(R.string.import_str), report.summary(),
                positiveText = getString(R.string.ok), showNegative = false, onPositive = {})
        }
    }

    private fun edit(rule: HighlightRule?) {
        if (!canInteract) return
        ruleBack.externalStarted()
        startActivity<HighlightRuleEditActivity> {
            rule?.let { putExtra("id", it.id) }
            bookUrl?.let { putExtra("bookUrl", it) }
        }
    }

    private fun toggle(rule: HighlightRule) {
        if (!canInteract) return
        val bindHint = getString(R.string.highlight_rule_bind_hint)
        work { withContext(Dispatchers.IO) {
            HighlightRules.store.update(rule.id) { current ->
                if (!current.enabled) {
                    HighlightMatcher.validationError(current)?.let { error(it) }
                    require(current.global || current.bookUrl != null) { bindHint }
                }
                current.copy(enabled = !current.enabled)
            }
        } }
    }

    private fun actions(rule: HighlightRule) {
        if (!canInteract) return
        val labels = listOf(getString(R.string.edit), getString(R.string.highlight_rule_scope),
            getString(R.string.export_str), getString(R.string.highlight_rule_notice), getString(R.string.delete))
        ruleBack.showChoiceListDialog(rule.displayName(), labels) { index ->
            when (index) {
                0 -> edit(rule)
                1 -> ruleBack.showChoiceListDialog(getString(R.string.highlight_rule_scope),
                    listOf(getString(R.string.highlight_rule_global), getString(R.string.highlight_rule_this_book))) {
                    if (it == 1 && bookUrl == null) toastOnUi(R.string.highlight_rule_bind_hint)
                    else work { withContext(Dispatchers.IO) {
                        val global = it == 0
                        HighlightRules.store.update(rule.id) { current ->
                            current.copy(global = global, bookUrl = if (global) null else bookUrl)
                        }
                    } }
                }
                2 -> exportRules(listOf(rule))
                3 -> ruleBack.showConfirmDialog(rule.displayName(),
                    listOfNotNull(rule.importWarning.takeIf { it.isNotBlank() }, HighlightMatcher.validationError(rule),
                        getString(R.string.highlight_rule_render_hint)).joinToString("\n\n"),
                    positiveText = getString(R.string.ok), showNegative = false, onPositive = {})
                4 -> ruleBack.showConfirmDialog(getString(R.string.delete), getString(R.string.sure_del) + "\n" + rule.displayName(),
                    onPositive = { work { withContext(Dispatchers.IO) { HighlightRules.store.delete(rule.id) } } })
            }
        }
    }

    private fun exportRules(rules: List<HighlightRule>) {
        if (!canInteract || rules.isEmpty()) return
        work(changesRules = false) {
            val bytes = withContext(Dispatchers.IO) { HighlightRules.store.export(rules) }
            ruleBack.externalStarted()
            exportFile.launch {
                mode = HandleFileContract.EXPORT
                fileData = HandleFileContract.FileData("高亮规则.red", bytes, "application/octet-stream")
            }
        }
    }

    private fun exportCurrentRules() {
        if (!canInteract || allRules.isEmpty()) return
        if (query.isBlank()) {
            exportRules(allRules)
            return
        }
        val all = allRules
        val results = visibleRules
        ruleBack.showChoiceListDialog(getString(R.string.export_str), listOf(
            getString(R.string.highlight_rule_export_all, all.size),
            getString(R.string.highlight_rule_export_results, results.size)
        )) { index ->
            if (index == 0) exportRules(all)
            else if (results.isEmpty()) toastOnUi(R.string.highlight_rule_search_empty)
            else exportRules(results)
        }
    }

    private fun work(changesRules: Boolean = true, block: suspend () -> Unit) {
        if (busy || dragging) return
        busy = true
        freshModel = false
        invalidateBackFrame()
        cancelLoad()
        lifecycleScope.launch {
            try {
                block()
                if (changesRules) setResult(RESULT_OK)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                toastOnUi(error.localizedMessage ?: getString(R.string.wrong_format))
            } finally {
                try {
                    // Keep actions blocked until the list reflects the completed write.
                    if (isActive) acceptRules(withContext(Dispatchers.IO) { HighlightRules.store.all() })
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    toastOnUi(error.localizedMessage)
                } finally {
                    busy = false
                    ruleBack.refresh()
                }
            }
        }
    }

    private fun load() {
        if (busy || dragging) return
        freshModel = false
        invalidateBackFrame()
        cancelLoad()
        loading = true
        val version = loadVersion
        loadJob = lifecycleScope.launch {
            try {
                val rules = withContext(Dispatchers.IO) { HighlightRules.store.all() }
                if (version == loadVersion) acceptRules(rules)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                toastOnUi(error.localizedMessage)
            } finally {
                if (version == loadVersion) {
                    loading = false
                    renderRules()
                    ruleBack.refresh()
                }
            }
        }
    }

    private fun cancelLoad() {
        loadVersion++
        loadJob?.cancel()
        loadJob = null
        loading = false
    }

    private fun acceptRules(rules: List<HighlightRule>) {
        allRules = rules
        loaded = true
        freshModel = true
        renderRules()
    }

    private fun renderRules() {
        if (isDestroyed || dragging) return
        visibleRules = HighlightRuleSearch.filter(allRules, query)
    }

    private fun beginDrag() {
        if (!canInteract) return
        dragging = true
        invalidateBackFrame()
        orderChanged = false
        cancelLoad()
    }

    private fun swap(srcPosition: Int, targetPosition: Int) {
        if (!dragging || busy || loading || srcPosition !in visibleRules.indices || targetPosition !in visibleRules.indices ||
            srcPosition == targetPosition) return
        visibleRules = visibleRules.toMutableList().apply { add(targetPosition, removeAt(srcPosition)) }
        orderChanged = true
    }

    private fun finishDrag() {
        if (!dragging) return
        dragging = false
        if (!orderChanged) {
            load()
            return
        }
        orderChanged = false
        val ids = visibleRules.map { it.id }
        work { withContext(Dispatchers.IO) { HighlightRules.store.reorder(ids) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        super.onSaveInstanceState(outState)
    }

}
