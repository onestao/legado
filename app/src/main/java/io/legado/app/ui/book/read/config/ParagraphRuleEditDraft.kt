package io.legado.app.ui.book.read.config

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.CacheManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

internal enum class ParagraphEditField(val viewId: Int, val labelRes: Int?, val lines: Int, val code: Boolean) {
    NAME(R.id.et_name, R.string.name, 1, false),
    LOGIN_URL(R.id.et_login_url, R.string.login_url, 6, true),
    LOGIN_UI(R.id.et_login_ui, R.string.login_ui, 8, true),
    TIMEOUT(R.id.et_timeout, R.string.timeout_millisecond, 1, false),
    SCRIPT(R.id.et_script, R.string.paragraph_rule_script, 14, true),
    LIBRARY(R.id.et_js_lib, null, 12, true)
}

/** Activity recreation keeps one owner and one draft. No multi-MiB draft in a Bundle,
 * no disk persistence of uncommitted scripts, and no View retained by this model. */
internal class ParagraphRuleEditDraft : ViewModel() {
    internal data class Cursor(val start: Int, val end: Int)
    internal data class EditorRequest(val field: ParagraphEditField, val cacheKey: String)

    var original: ParagraphRule? = null
        private set
    private val fields = mutableMapOf<ParagraphEditField, String>()
    private val selections = mutableMapOf<ParagraphEditField, Cursor>()
    var cookie by mutableStateOf(false)
    var focused: ParagraphEditField? = null
    var pending by mutableStateOf<EditorRequest?>(null)
    var saving by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var saveError by mutableStateOf<String?>(null)
        private set

    fun initialize(rule: ParagraphRule) {
        check(original == null)
        original = rule.copy()
        replaceFields(rule)
    }

    fun replaceFields(value: ParagraphRule) {
        check(original != null)
        fields[ParagraphEditField.NAME] = value.name
        fields[ParagraphEditField.LOGIN_URL] = value.loginUrl
        fields[ParagraphEditField.LOGIN_UI] = value.loginUi
        fields[ParagraphEditField.TIMEOUT] = value.validTimeout().toString()
        fields[ParagraphEditField.SCRIPT] = value.script
        fields[ParagraphEditField.LIBRARY] = value.jsLib
        cookie = value.enabledCookieJar
        selections.clear()
    }

    fun text(field: ParagraphEditField): String = fields[field].orEmpty()
    fun setText(field: ParagraphEditField, value: String) { fields[field] = value }
    fun cursor(field: ParagraphEditField): Cursor = selections[field] ?: Cursor(0, 0)
    fun setCursor(field: ParagraphEditField, start: Int, end: Int) {
        val limit = text(field).length
        if (start in 0..limit && end in 0..limit) selections[field] = Cursor(start, end)
    }

    fun snapshot(): ParagraphRule = checkNotNull(original).copy(
        name = text(ParagraphEditField.NAME).trim(),
        loginUrl = text(ParagraphEditField.LOGIN_URL),
        loginUi = text(ParagraphEditField.LOGIN_UI),
        timeoutMillisecond = text(ParagraphEditField.TIMEOUT).toLongOrNull() ?: 3000L,
        script = text(ParagraphEditField.SCRIPT),
        jsLib = text(ParagraphEditField.LIBRARY),
        enabledCookieJar = cookie,
        updateTime = System.currentTimeMillis()
    )

    fun commit(value: ParagraphRule) {
        if (saving || saved || original == null || pending != null) return
        val before = checkNotNull(original).copy()
        saving = true
        saveError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    appDb.runInTransaction(Callable {
                        val dao = appDb.paragraphRuleDao
                        if (before.id == 0L) {
                            val last = dao.maxOrder() ?: 0
                            check(last < Int.MAX_VALUE)
                            dao.insert(value.copy(id = 0L, order = last + 1))
                        } else {
                            // Protect a deleted/replaced/reordered row across the whole draft
                            // lifetime rather than silently overwriting a concurrent update.
                            if (dao.get(before.id) != before) throw ParagraphRuleEditConflict()
                            dao.update(value.copy(id = before.id, order = before.order))
                        }
                    })
                }
                saved = true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                saveError = if (error is ParagraphRuleEditConflict) CONFLICT else FAILURE
            } finally {
                saving = false
            }
        }
    }

    fun clearSaveError() { saveError = null }

    override fun onCleared() {
        pending?.cacheKey?.let(CacheManager::deleteMemory)
        pending = null
        super.onCleared()
    }

    private class ParagraphRuleEditConflict : IllegalStateException()

    companion object {
        const val CONFLICT = "conflict"
        const val FAILURE = "failure"
    }
}
