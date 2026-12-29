package io.legado.app.ui.book.read.config

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.Book
import io.legado.app.help.CacheManager
import io.legado.app.help.config.AppConfig
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ParagraphRuleProcessor
import io.legado.app.lib.theme.view.ThemeEditText
import io.legado.app.model.ReadBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.stackTraceStr
import io.legado.app.ui.code.CodeEditActivity
import io.legado.app.ui.association.ParagraphRuleImportPolicy
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.code.CodeView
import io.legado.app.ui.widget.code.addJsPattern
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getClipText
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showHelp
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Compose shell around the existing professional native editors. */
class ParagraphRuleEditActivity : BaseActivity<ViewBinding>() {
    // No explicit manifest opt-in for this editor. Target-36 Android 16
    // supplies real cross-activity Back; retain the legacy/e-ink root.
    private val nativeRootBack by lazy {
        ParagraphRuleEditorBackPolicy.usePlatformRoot(Build.VERSION.SDK_INT, AppConfig.isEInkMode)
    }
    override val usePlatformRootBack get() = nativeRootBack

    private val composeRoot by lazy {
        ComposeView(this).apply {
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }
    override val binding by lazy { object : ViewBinding { override fun getRoot(): View = composeRoot } }
    private val draft by viewModels<ParagraphRuleEditDraft>()
    private val editors = mutableMapOf<ParagraphEditField, EditText>()
    private val listeners = mutableMapOf<EditText, TextWatcher>()
    private var ready by mutableStateOf(false)
    private var loading by mutableStateOf(true)
    private var loadFailed by mutableStateOf(false)
    private var parsingPaste by mutableStateOf(false)
    private var bindToken = 0
    private var loadJob: Job? = null
    private var nativeBackGuard: OnBackPressedCallback? = null
    // Debug can invoke scripts/source work and asynchronously show dialogs.
    // Conservatively keep its legacy Back owner for this editor session.
    private var debugStarted = false

    private fun hasDraftChanges(): Boolean {
        val original = draft.original ?: return false
        // Compare the actual editor fields (including raw timeout and whitespace),
        // not snapshot() whose updateTime changes and whose name is trimmed.
        return ParagraphRuleEditorBackPolicy.fieldsChanged(
            listOf(
                original.name, original.loginUrl, original.loginUi,
                original.validTimeout().toString(), original.script, original.jsLib
            ),
            ParagraphEditField.entries.map(draft::text),
            original.enabledCookieJar,
            draft.cookie
        )
    }

    private fun refreshNativeBack() {
        val guard = nativeBackGuard ?: return
        guard.isEnabled = ParagraphRuleEditorBackPolicy.interceptBack(
            hasDraftChanges(), draft.pending != null, parsingPaste, draft.saving, draft.saved, debugStarted
        )
    }

    // The native route must not let an ordinary finish overtake an actual save
    // or the existing RESULT_OK delivery. Legacy routes retain their behavior.
    private fun canExitHere(): Boolean = nativeBackGuard == null ||
        ParagraphRuleEditorBackPolicy.canExit(draft.saving, draft.saved)

    override fun finish() {
        if (canExitHere()) super.finish()
    }

    override fun finishAfterTransition() {
        if (canExitHere()) super.finishAfterTransition()
    }

    private fun finishSavedResult() {
        if (draft.saved && !isFinishing) {
            setResult(Activity.RESULT_OK)
            super.finish() // only the existing successful result owns this exit
        }
    }

    private val textEditLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = draft.pending ?: return@registerForActivityResult
        val data = result.data
        // CodeEditActivity uses a memory-cache reference for large edited payloads.
        // An absent/evicted result is not a request to replace the field with empty text.
        val cacheKey = data?.getStringExtra("cacheKey")
        val returnedKey = cacheKey?.takeIf { it.startsWith("code_edit_result_") && it != request.cacheKey }
        try {
            if (result.resultCode == Activity.RESULT_OK && draft.original != null) {
                val value = if (cacheKey != null) {
                    returnedKey?.let(CacheManager::getFromMemory) as? String
                } else data?.getStringExtra("text")
                if (cacheKey != null && value == null) {
                    toastOnUi(R.string.paragraph_editor_transfer_lost)
                    return@registerForActivityResult
                }
                val field = request.field
                val old = draft.text(field)
                if (value != null) {
                    draft.setText(field, value)
                    if (!ParagraphRuleImportPolicy.isEditable(draft.snapshot())) {
                        draft.setText(field, old)
                        toastOnUi(R.string.paragraph_editor_size_limit)
                        return@registerForActivityResult
                    }
                }
                data?.getIntExtra("cursorPosition", -1)?.takeIf { it in 0..draft.text(field).length }
                    ?.let { draft.setCursor(field, it, it) }
                draft.focused = field
                // The result may arrive whilst the recreated view tree is still binding.
                // Rebind from the retained draft, invalidating any earlier posted work.
                scheduleBind()
            }
        } finally {
            draft.pending = null
            CacheManager.deleteMemory(request.cacheKey)
            returnedKey?.let(CacheManager::deleteMemory)
            updateEditorEnabled()
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        debugStarted = savedInstanceState?.getBoolean("paragraphEditorDebugStarted", false) == true
        if (nativeRootBack) {
            nativeBackGuard = onBackPressedDispatcher.addCallback(this, false) {
                // Dirty committed Back keeps the existing discard/finish behavior.
                finish()
            }
            refreshNativeBack()
        } else {
            onBackPressedDispatcher.addCallback(this) { if (!draft.saving) finish() }
        }
        if (savedInstanceState?.getBoolean("hadParagraphDraft") == true && draft.original == null) {
            toastOnUi(R.string.paragraph_editor_draft_lost)
            finish()
            return
        }
        composeRoot.setLegadoContent {
            LaunchedEffect(draft.saved) {
                finishSavedResult()
            }
            // Save admission is synchronous in save()/onActivityCreated; this
            // effect only settles the retained model's asynchronous terminal state.
            LaunchedEffect(draft.saving, draft.saved) {
                refreshNativeBack()
            }
            LaunchedEffect(draft.saveError) {
                draft.saveError?.let { error ->
                    toastOnUi(if (error == ParagraphRuleEditDraft.CONFLICT) R.string.paragraph_editor_conflict
                        else R.string.paragraph_editor_save_failed)
                    draft.clearSaveError()
                }
            }
            ParagraphRuleEditScreen(
                ready = canInteract(), loading = loading || parsingPaste, saving = draft.saving,
                cookie = draft.cookie, loadFailed = loadFailed,
                onMount = ::createEditor, onRelease = ::releaseEditor,
                onCookie = {
                    if (canInteract()) {
                        draft.cookie = it
                        refreshNativeBack()
                    }
                },
                onExpand = ::onFullEditClicked, onSave = ::save,
                onDebug = ::debugRule, onCopy = ::copyRule, onPaste = ::pasteRule,
                onHelp = { showHelp("paragraphRuleHelp") },
                onBack = { if (!draft.saving) finish() }, onRetry = ::loadRule
            )
        }
        loadRule()
    }

    private fun canInteract(): Boolean = ready && draft.original != null && !draft.saving &&
        !draft.saved && !parsingPaste && draft.pending == null && !isFinishing && !isDestroyed

    private fun loadRule() {
        if (draft.original != null) {
            scheduleBind()
            return
        }
        if (loadJob?.isActive == true || isFinishing) return
        loading = true
        loadFailed = false
        val id = intent.getLongExtra("id", 0L)
        loadJob = lifecycleScope.launch {
            try {
                val rule = withContext(Dispatchers.IO) {
                    if (id > 0L) appDb.paragraphRuleDao.get(id) else ParagraphRule()
                }
                if (rule == null) {
                    toastOnUi(R.string.paragraph_editor_conflict)
                    finish()
                    return@launch
                }
                if (id > 0L && !ParagraphRuleImportPolicy.isEditable(rule)) {
                    toastOnUi(R.string.paragraph_editor_size_limit)
                    finish()
                    return@launch
                }
                draft.initialize(rule)
                scheduleBind()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                loadFailed = true
                loading = false
            }
        }
    }

    private fun createEditor(context: Context, field: ParagraphEditField): EditText {
        val view = if (field.code) CodeView(context).apply { addJsPattern() } else ThemeEditText(context)
        view.id = field.viewId
        // Retained draft handles recreation; Android must not put long code into
        // hierarchy saved-state parcels in addition to its own text buffer.
        view.isSaveEnabled = false
        view.inputType = when {
            field == ParagraphEditField.TIMEOUT -> InputType.TYPE_CLASS_NUMBER
            field.code -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else -> InputType.TYPE_CLASS_TEXT
        }
        view.setSingleLine(field.lines == 1)
        view.maxLines = field.lines
        view.minLines = 1
        view.contentDescription = field.labelRes?.let { getString(it) } ?: "jsLib"
        view.isEnabled = false
        editors[field] = view
        listeners[view] = view.addTextChangedListener(afterTextChanged = { text ->
            if (canInteract() && editors[field] === view) {
                draft.setText(field, text?.toString().orEmpty())
                refreshNativeBack()
            }
        })
        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus && canInteract() && editors[field] === v) draft.focused = field
        }
        if (allMounted() && draft.original != null) scheduleBind()
        return view
    }

    private fun releaseEditor(field: ParagraphEditField, view: EditText) {
        listeners.remove(view)?.let(view::removeTextChangedListener)
        view.onFocusChangeListener = null
        (view as? CodeView)?.cancelHighlighterRender()
        if (editors[field] === view) {
            editors.remove(field)
            ++bindToken
            ready = false
        }
    }

    private fun allMounted() = editors.size == ParagraphEditField.entries.size

    private fun updateEditorEnabled() {
        // All pending child, paste/rebind, and explicit save admissions reach
        // this method on the UI thread before returning to the event loop.
        refreshNativeBack()
        val enabled = canInteract()
        editors.values.forEach { it.isEnabled = enabled }
    }

    private fun scheduleBind() {
        val token = ++bindToken
        ready = false
        loadFailed = false
        loading = true
        updateEditorEnabled()
        if (!allMounted() || draft.original == null) return
        fun active() = token == bindToken && allMounted() && !isFinishing && !isDestroyed
        fun assign(field: ParagraphEditField) {
            val view = checkNotNull(editors[field])
            val value = draft.text(field)
            if (view.text.toString() != value) {
                if (view is CodeView && value.isNotEmpty()) view.setTextHighlighted(value)
                else view.setText(value)
            }
            val selection = draft.cursor(field)
            view.setSelection(selection.start.coerceIn(0, view.text.length), selection.end.coerceIn(0, view.text.length))
        }
        composeRoot.post bindSmall@ {
            if (!active()) return@bindSmall
            ParagraphEditField.entries.filter { it != ParagraphEditField.SCRIPT && it != ParagraphEditField.LIBRARY }
                .forEach(::assign)
            // Keep large script/library text installation in separate looper
            // turns and reject actions until the exact current generation ends.
            composeRoot.post bindScript@ {
                if (!active()) return@bindScript
                assign(ParagraphEditField.SCRIPT)
                composeRoot.post bindLibrary@ {
                    if (!active()) return@bindLibrary
                    assign(ParagraphEditField.LIBRARY)
                    loading = false
                    ready = true
                    updateEditorEnabled()
                    if (canInteract()) draft.focused?.let { editors[it]?.requestFocus() }
                }
            }
        }
    }

    private fun captureCursors() {
        if (!ready) return
        editors.forEach { (field, view) ->
            draft.setCursor(field, view.selectionStart, view.selectionEnd)
        }
    }

    private fun onFullEditClicked() {
        if (!canInteract()) return
        val focused = window.decorView.findFocus()
        val field = editors.entries.firstOrNull { it.value === focused }?.key ?: draft.focused
        if (field == null) {
            toastOnUi(R.string.please_focus_cursor_on_textbox)
            return
        }
        captureCursors()
        draft.focused = field
        val key = "paragraph_edit_" + UUID.randomUUID().toString()
        CacheManager.putMemory(key, draft.text(field))
        draft.pending = ParagraphRuleEditDraft.EditorRequest(field, key)
        updateEditorEnabled()
        try {
            textEditLauncher.launch(Intent(this, CodeEditActivity::class.java).apply {
                putExtra("cacheKey", key)
                putExtra("writable", true)
                putExtra("title", field.labelRes?.let { getString(it) } ?: "jsLib")
                putExtra("cursorPosition", draft.cursor(field).start)
            })
        } catch (error: RuntimeException) {
            draft.pending = null
            CacheManager.deleteMemory(key)
            updateEditorEnabled()
            toastOnUi(R.string.paragraph_editor_transfer_lost)
        }
    }

    private fun debugRule() {
        if (!canInteract()) return
        debugStarted = true
        refreshNativeBack()
        val debugRule = draft.snapshot()
        lifecycleScope.launch {
            val pair = withContext(Dispatchers.IO) {
                val book = ReadBook.book ?: return@withContext null
                val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
                book to chapters
            }
            val book = pair?.first
            val chapters = pair?.second.orEmpty()
            if (book == null) {
                toastOnUi(R.string.paragraph_rule_no_book_hint)
                return@launch
            }
            if (chapters.isEmpty()) {
                toastOnUi("No chapters")
                return@launch
            }
            val current = ReadBook.durChapterIndex
            val start = (current - 20).coerceAtLeast(0)
            val candidates = chapters.drop(start).take(80)
            val labels = candidates.map { chapter ->
                "${chapter.index + 1}. ${chapter.title}"
            }
            showComposeChoiceListDialog(getString(R.string.debug), labels) { index ->
                candidates.getOrNull(index)?.let { chapter ->
                    runDebugRule(debugRule, book, chapter)
                }
            }
        }
    }

    private fun runDebugRule(debugRule: ParagraphRule, book: Book, chapter: BookChapter) {
        lifecycleScope.launch {
            val message = kotlin.runCatching {
                withContext(Dispatchers.IO) {
                    val content = BookHelp.getContent(book, chapter) ?: run {
                        val source = ReadBook.bookSource ?: throw IllegalStateException("No book source and no local cache")
                        WebBook.getContentAwait(source, book, chapter, needSave = false)
                    }
                    val debug = ParagraphRuleProcessor.debug(debugRule, book, chapter, content)
                    val result = debug.content
                    buildString {
                        appendLine("book: ${book.name}")
                        appendLine("chapter: ${chapter.title}")
                        appendLine("rawUrl: ${chapter.url}")
                        appendLine("absoluteUrl: ${kotlin.runCatching { chapter.getAbsoluteURL() }.getOrNull().orEmpty()}")
                        appendLine("paragraphs: ${result.split('\n').count { it.isNotBlank() }}")
                        appendLine("length: ${result.length}")
                        appendLine("imageTags: ${Regex("<img\\b", RegexOption.IGNORE_CASE).findAll(result).count()}")
                        appendLine()
                        appendLine("logs:")
                        if (debug.logs.isEmpty()) {
                            appendLine("(empty)")
                        } else {
                            debug.logs.forEach { appendLine(it) }
                        }
                        appendLine()
                        appendLine("result:")
                        append(result.take(4000))
                    }
                }
            }.getOrElse {
                "Paragraph rule debug failed:\n${it.localizedMessage ?: it}\n\n${it.stackTraceStr}"
            }
            showComposeConfirmDialog(
                title = getString(R.string.debug),
                message = message,
                showNegative = false,
                messageInContent = true,
                onPositive = {}
            )
        }
    }

    private fun copyRule() {
        if (!canInteract()) return
        runCatching { sendToClip(GSON.toJson(draft.snapshot())) }
            .onFailure { toastOnUi(R.string.paragraph_editor_transfer_lost) }
    }

    private fun pasteRule() {
        if (!canInteract()) return
        val raw = runCatching { getClipText() }.getOrNull()
        if (raw == null) {
            toastOnUi(R.string.wrong_format)
            return
        }
        parsingPaste = true
        updateEditorEnabled()
        lifecycleScope.launch {
            try {
                val parsed = withContext(Dispatchers.Default) {
                    ParagraphRuleImportPolicy.requirePackageText(raw)
                    val imported = checkNotNull(GSON.fromJsonObject<ParagraphRule>(raw).getOrNull())
                    imported to ParagraphRuleImportPolicy.isEditable(imported)
                }
                if (!parsed.second) {
                    toastOnUi(R.string.paragraph_editor_size_limit)
                    return@launch
                }
                // The retained original row owns id and order; imported data never does.
                draft.replaceFields(parsed.first)
                scheduleBind()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                toastOnUi(R.string.wrong_format)
            } finally {
                parsingPaste = false
                updateEditorEnabled()
            }
        }
    }

    private fun save() {
        if (!canInteract()) return
        val value = draft.snapshot()
        if (value.name.isBlank() || value.script.isBlank()) {
            toastOnUi(R.string.paragraph_rule_save_invalid)
            return
        }
        if (!ParagraphRuleImportPolicy.isEditable(value)) {
            toastOnUi(R.string.paragraph_editor_size_limit)
            return
        }
        draft.commit(value)
        updateEditorEnabled()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        captureCursors()
        outState.putBoolean("hadParagraphDraft", draft.original != null)
        outState.putBoolean("paragraphEditorDebugStarted", debugStarted)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        ++bindToken
        listeners.forEach { (view, watcher) ->
            view.removeTextChangedListener(watcher)
            view.onFocusChangeListener = null
            (view as? CodeView)?.cancelHighlighterRender()
        }
        listeners.clear()
        editors.clear()
        super.onDestroy()
    }
}
