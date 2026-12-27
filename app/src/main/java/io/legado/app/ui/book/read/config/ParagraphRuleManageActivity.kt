package io.legado.app.ui.book.read.config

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
import com.google.gson.reflect.TypeToken
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.ParagraphRuleVar
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.importHttpClient as okHttpClient
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadBook
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.association.ParagraphRuleImportPolicy
import io.legado.app.ui.association.ParagraphRulePackageParser
import io.legado.app.ui.association.readLimitedImportText
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.utils.GSON
import io.legado.app.utils.readBytes
import io.legado.app.utils.sendToClip
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

/** The paragraph-rule DAO and reader refresh path remain authoritative. */
class ParagraphRuleManageActivity : BaseActivity<ViewBinding>() {
    private val composeRoot by lazy {
        ComposeView(this).apply {
            // Do not restore the old RecyclerView's incompatible view state.
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }
    override val binding by lazy {
        object : ViewBinding { override fun getRoot(): View = composeRoot }
    }
    private var rules by mutableStateOf<List<ParagraphRule>>(emptyList())
    private var enabledIds by mutableStateOf<Set<Long>>(emptySet())
    private var bookUrl: String? = null
    private var refreshOnResume = false
    private var loaded by mutableStateOf(false)
    private var loading by mutableStateOf(true)
    private var busy by mutableStateOf(false)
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

    private val importDoc = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            work {
                val count = withContext(Dispatchers.IO) {
                    val bytes = uri.readBytes(this@ParagraphRuleManageActivity, ParagraphRuleImportPolicy.MAX_PACKAGE_BYTES)
                    val imported = parseImportedRules(bytes.toString(Charsets.UTF_8))
                    if (imported.isNotEmpty()) insertImportedRules(imported)
                    imported.size
                }
                toastOnUi(if (count == 0) R.string.wrong_format else R.string.success)
            }
        }
        ruleBack.externalCompleted()
    }

    private val exportRuleResult = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            val url = uri.toString()
            if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                ruleBack.showConfirmDialog(
                    title = getString(R.string.upload_url),
                    message = url,
                    positiveText = getString(R.string.copy_text),
                    negativeText = getString(R.string.cancel),
                    onPositive = {
                        sendToClip(url)
                        toastOnUi(R.string.copy_complete)
                    }
                )
            } else {
                toastOnUi(R.string.export_success)
            }
        }
        ruleBack.externalCompleted()
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        ruleBack = ReaderRuleBackOwner(this, usePlatformRootBack) { canInteract && !orderChanged }
        bookUrl = intent.getStringExtra("bookUrl") ?: ReadBook.book?.bookUrl
        refreshOnResume = savedInstanceState?.getBoolean("refreshOnResume") == true
        composeRoot.setLegadoContent {
            ParagraphRuleManageScreen(
                rules = rules, enabledIds = enabledIds, hasBook = bookUrl != null,
                loaded = loaded, loading = loading, busy = busy, dragging = dragging,
                onBack = { finish() }, onAdd = ::showAddActions, onRetry = ::load,
                onImport = ::showImportActions, onHelp = { ruleBack.showHelp("paragraphRuleHelp") },
                onToggle = ::toggle, onLogin = ::login, onActions = ::showActions,
                onBeginDrag = ::beginDrag, onMove = ::swap, onEndDrag = ::finishDrag,
                rootFrameEpoch = rootFrameEpoch, onRootFrame = ruleBack::reportFrame, onMenuLease = ruleBack::menuLease
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (refreshOnResume) {
            refreshOnResume = false
            refreshReadBookIfNeeded()
        }
        load()
        ruleBack.externalCompleted()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("refreshOnResume", refreshOnResume)
        super.onSaveInstanceState(outState)
    }

    private fun showAddActions() {
        if (!canInteract) return
        ruleBack.showChoiceListDialog(
            title = getString(R.string.paragraph_rule_manage),
            labels = listOf(getString(R.string.add), getString(R.string.import_str), getString(R.string.import_on_line))
        ) { index ->
            when (index) {
                0 -> openEditRule()
                1 -> launchImportFile()
                2 -> showImportUrlDialog()
            }
        }
    }

    private fun showImportActions() {
        if (!canInteract) return
        ruleBack.showChoiceListDialog(
            title = getString(R.string.import_str),
            labels = listOf(getString(R.string.import_str), getString(R.string.import_on_line))
        ) { index ->
            when (index) {
                0 -> launchImportFile()
                1 -> showImportUrlDialog()
            }
        }
    }

    private fun launchImportFile() {
        if (!canInteract) return
        ruleBack.externalStarted()
        importDoc.launch {
            mode = HandleFileContract.FILE
            title = getString(R.string.import_str)
            allowExtensions = arrayOf("json")
        }
    }

    private fun showImportUrlDialog() {
        if (!canInteract) return
        ruleBack.showTextInputDialog(
            title = getString(R.string.import_on_line),
            hint = "https://...",
            onPositive = { value ->
                val url = value.trim()
                if (url.isNotEmpty()) importRulesFromUrl(url)
            }
        )
    }

    private fun importRulesFromUrl(url: String) {
        if (!canInteract) return
        work {
            val count = withContext(Dispatchers.IO) {
                val raw = okHttpClient.newCallResponseBody { url(url) }.use {
                    it.readLimitedImportText(ParagraphRuleImportPolicy.MAX_PACKAGE_BYTES)
                }
                val imported = parseImportedRules(raw)
                if (imported.isNotEmpty()) insertImportedRules(imported)
                imported.size
            }
            toastOnUi(if (count == 0) R.string.wrong_format else R.string.success)
        }
    }

    /** Read a coherent model on IO; publish only on Main after cancellation/version check. */
    private suspend fun readModel(): Pair<List<ParagraphRule>, Set<Long>> = withContext(Dispatchers.IO) {
        appDb.runInTransaction(Callable {
            val dao = appDb.paragraphRuleDao
            dao.all() to bookUrl?.let { dao.enabledRuleIdsForBook(it).toSet() }.orEmpty()
        })
    }

    private fun acceptModel(model: Pair<List<ParagraphRule>, Set<Long>>) {
        rules = model.first
        enabledIds = model.second
        loaded = true
    }

    private fun cancelLoad() {
        loadVersion++
        loadJob?.cancel()
        loadJob = null
        loading = false
    }

    private fun load() {
        if (busy || dragging) return
        invalidateBackFrame()
        cancelLoad()
        loading = true
        val version = loadVersion
        loadJob = lifecycleScope.launch {
            try {
                val model = readModel()
                if (version == loadVersion) acceptModel(model)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (version == loadVersion) loaded = false
                toastOnUi(error.localizedMessage ?: getString(R.string.wrong_format))
            } finally {
                if (version == loadVersion) { loading = false; ruleBack.refresh() }
            }
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (busy || dragging) return
        busy = true
        invalidateBackFrame()
        cancelLoad()
        lifecycleScope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                toastOnUi(error.localizedMessage ?: getString(R.string.wrong_format))
            } finally {
                try {
                    if (isActive) acceptModel(readModel())
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    loaded = false
                    toastOnUi(error.localizedMessage ?: getString(R.string.wrong_format))
                } finally {
                    busy = false
                    ruleBack.refresh()
                }
            }
        }
    }

    private fun toggle(rule: ParagraphRule, enable: Boolean) {
        if (!canInteract) return
        val url = bookUrl
        if (url == null) {
            toastOnUi(R.string.paragraph_rule_no_book_hint)
            return
        }
        val index = rules.indexOfFirst { it.id == rule.id }
        if (index < 0) return
        work {
            withContext(Dispatchers.IO) {
                if (enable) {
                    appDb.paragraphRuleDao.insertBookRule(BookParagraphRule(url, rule.id, true, index))
                } else {
                    appDb.paragraphRuleDao.deleteBookRule(url, rule.id)
                }
            }
            refreshReadBookIfNeeded()
        }
    }

    private fun login(rule: ParagraphRule) {
        if (!canInteract) return
        refreshOnResume = true
        ruleBack.externalStarted()
        startActivity<SourceLoginActivity> {
            putExtra("bookType", -1)
            putExtra("type", "paragraphRule")
            putExtra("key", rule.id.toString())
            bookUrl?.let { putExtra("bookUrl", it) }
            putExtra("chapterIndex", ReadBook.durChapterIndex)
        }
    }

    private fun openEditRule(ruleId: Long? = null) {
        if (!canInteract) return
        refreshOnResume = true
        ruleBack.externalStarted()
        startActivity<ParagraphRuleEditActivity> {
            ruleId?.let { putExtra("id", it) }
        }
    }

    private fun showActions(rule: ParagraphRule, includeLogin: Boolean) {
        if (!canInteract) return
        val actions = paragraphRuleActions(rule, includeLogin)
        val title = if (ParagraphRuleAction.EDIT in actions) rule.displayName()
            else "${rule.displayName()} · ${getString(R.string.read_only)}"
        ruleBack.showChoiceListDialog(title, actions.map { getString(it.titleRes) }) { index ->
            when (actions.getOrNull(index)) {
                ParagraphRuleAction.EDIT -> openEditRule(rule.id)
                ParagraphRuleAction.EXPORT -> exportRule(rule)
                ParagraphRuleAction.COPY -> sendToClip(serializeRule(rule))
                ParagraphRuleAction.VARS -> editVars(rule)
                ParagraphRuleAction.LOGIN -> login(rule)
                ParagraphRuleAction.DELETE -> deleteRule(rule)
                null -> Unit
            }
        }
    }

    private fun editVars(rule: ParagraphRule) {
        if (!canInteract) return
        val preparation = ruleBack.prepare()
        lifecycleScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    GSON.toJson(appDb.paragraphRuleDao.vars(rule.id).associate { it.name to it.value })
                }
                ruleBack.showTextInputDialog(
                    title = getString(R.string.paragraph_rule_vars),
                    hint = getString(R.string.paragraph_rule_vars_json),
                    initialValue = raw,
                    onPositive = { text -> saveVars(rule.id, text) }
                )
            } finally {
                ruleBack.prepared(preparation)
            }
        }
    }

    private fun saveVars(ruleId: Long, raw: String) {
        if (!canInteract) return
        work {
            val type = object : TypeToken<Map<String, String>>() {}.type
            val values: Map<String, String> = if (raw.isBlank()) emptyMap() else GSON.fromJson(raw, type)
            withContext(Dispatchers.IO) {
                appDb.runInTransaction {
                    appDb.paragraphRuleDao.deleteVars(ruleId)
                    values.forEach { (key, value) ->
                        appDb.paragraphRuleDao.putVar(ParagraphRuleVar(ruleId, key, value))
                    }
                }
            }
            toastOnUi(R.string.success)
            refreshReadBookIfNeeded()
        }
    }

    private fun parseImportedRules(raw: String): List<ParagraphRule> {
        return ParagraphRulePackageParser.parse(raw).entries.map { it.rule }
    }

    private fun insertImportedRules(rules: List<ParagraphRule>) {
        var order = (appDb.paragraphRuleDao.maxOrder() ?: 0) + 1
        rules.forEach { imported ->
            val rule = imported.copy(id = 0L, order = order++, updateTime = System.currentTimeMillis())
            appDb.paragraphRuleDao.insert(rule)
        }
    }

    private fun exportRule(rule: ParagraphRule) {
        if (!canInteract) return
        ruleBack.externalStarted()
        exportRuleResult.launch {
            mode = HandleFileContract.EXPORT
            fileData = HandleFileContract.FileData(
                "paragraphRule-${rule.displayName()}.json",
                serializeRule(rule).toByteArray(),
                "application/json"
            )
        }
    }

    private fun serializeRule(rule: ParagraphRule): String = GSON.toJson(rule)

    private fun deleteRule(rule: ParagraphRule) {
        if (!canInteract) return
        ruleBack.showConfirmDialog(
            title = getString(R.string.draw),
            message = getString(R.string.sure_del) + "\n" + rule.displayName(),
            positiveText = getString(R.string.yes),
            negativeText = getString(R.string.no),
            onPositive = {
                work {
                    withContext(Dispatchers.IO) { appDb.paragraphRuleDao.deleteWithRelations(rule) }
                    refreshReadBookIfNeeded()
                }
            }
        )
    }

    private fun beginDrag() {
        if (!canInteract) return
        dragging = true
        invalidateBackFrame()
        orderChanged = false
        cancelLoad()
    }

    private fun swap(srcPosition: Int, targetPosition: Int) {
        if (!dragging || busy || loading || srcPosition !in rules.indices || targetPosition !in rules.indices ||
            srcPosition == targetPosition) return
        rules = rules.toMutableList().apply { add(targetPosition, removeAt(srcPosition)) }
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
        val orderedIds = rules.map { it.id }
        val currentBook = bookUrl
        work {
            withContext(Dispatchers.IO) {
                appDb.runInTransaction {
                    val dao = appDb.paragraphRuleDao
                    val currentEnabled = currentBook?.let { dao.enabledRuleIdsForBook(it).toSet() }.orEmpty()
                    // Keep the existing global order and the active book's enabled order
                    // in one write; update the latest rule record, not a stale script copy.
                    orderedIds.forEachIndexed { index, id ->
                        val latest = dao.get(id) ?: return@forEachIndexed
                        if (latest.order != index) dao.update(latest.copy(order = index, updateTime = System.currentTimeMillis()))
                        if (currentBook != null && id in currentEnabled) {
                            dao.insertBookRule(BookParagraphRule(currentBook, id, true, index))
                        }
                    }
                }
            }
            refreshReadBookIfNeeded()
        }
    }

    private fun refreshReadBookIfNeeded() {
        if (bookUrl != ReadBook.book?.bookUrl) return
        ReadBook.invalidateParagraphRuleLayout()
        ReadBook.callBack?.upContent(resetPageOffset = false)
        ReadBook.loadContent(resetPageOffset = false)
    }

}

/** Identical edit/copy/vars size gate, with login moved into More only on narrow layouts. */
internal enum class ParagraphRuleAction(val titleRes: Int) {
    EDIT(R.string.edit),
    EXPORT(R.string.export_str),
    COPY(R.string.copy_rule),
    VARS(R.string.paragraph_rule_vars),
    LOGIN(R.string.login),
    DELETE(R.string.delete)
}

internal fun paragraphRuleActions(rule: ParagraphRule, includeLogin: Boolean): List<ParagraphRuleAction> = buildList {
    val editable = ParagraphRuleImportPolicy.isEditable(rule)
    if (editable) add(ParagraphRuleAction.EDIT)
    add(ParagraphRuleAction.EXPORT)
    if (editable) {
        add(ParagraphRuleAction.COPY)
        add(ParagraphRuleAction.VARS)
    }
    if (includeLogin) add(ParagraphRuleAction.LOGIN)
    add(ParagraphRuleAction.DELETE)
}
