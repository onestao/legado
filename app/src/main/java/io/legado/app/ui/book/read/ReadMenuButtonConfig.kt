package io.legado.app.ui.book.read

import android.content.Context
import io.legado.app.constant.PreferKey
import io.legado.app.utils.GSON
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.defaultSharedPreferences

object ReadMenuButtonConfig {

    const val TYPE_BUILTIN = "builtin"
    const val TYPE_CUSTOM = "custom"

    object Builtin {
        const val SEARCH = "search"
        const val AUTO_PAGE = "autoPage"
        const val REPLACE_RULE = "replaceRule"
        const val NIGHT_THEME = "nightTheme"
        const val CATALOG = "catalog"
        const val READ_ALOUD = "readAloud"
        const val READ_STYLE = "readStyle"
        const val SETTING = "setting"
        const val READ_ASSISTANT = "readAssistant"
        const val AI_SUMMARY = "aiSummary"
        const val PARAGRAPH_RULES = "paragraphRules"
        const val CHARACTERS = "characters"
        const val BUBBLE = "bubble"

        val ids = setOf(
            SEARCH,
            AUTO_PAGE,
            REPLACE_RULE,
            NIGHT_THEME,
            CATALOG,
            READ_ALOUD,
            READ_STYLE,
            SETTING,
            READ_ASSISTANT,
            AI_SUMMARY,
            PARAGRAPH_RULES,
            CHARACTERS,
            BUBBLE
        )
    }

    data class ButtonRef(
        val type: String = TYPE_BUILTIN,
        val id: String = "",
        val titleOverride: String = "",
        val iconPath: String = "",
        val nightIconPath: String = ""
    )

    data class ButtonLayout(
        val firstRow: List<ButtonRef> = emptyList(),
        val secondRow: List<ButtonRef> = emptyList()
    )

    fun load(context: Context): ButtonLayout {
        val raw = context.getPrefString(PreferKey.readMenuButtonLayout).orEmpty()
        val parsed = if (raw.isBlank()) null else runCatching {
            GSON.fromJson(raw, ButtonLayout::class.java)
        }.getOrNull()
        return normalized(parsed)
    }

    internal fun normalized(parsed:ButtonLayout?):ButtonLayout {
        val layout = sanitize(parsed ?: defaultLayout())
        return when {
            layout.isMisplacedAiDefault() -> defaultLayout().preserveOverrides(layout)
            parsed != null && layout.isLegacyDefaultBeforeBubble() -> defaultLayout().preserveOverrides(layout)
            parsed != null && layout.isDefaultWithBubbleInSecondRow() -> defaultLayout().preserveOverrides(layout)
            else -> layout
        }
    }

    /** Historical default migrations only change placement/add defaults, not
     * a user's icon/title. The original JSON schema and backup rules stay intact. */
    private fun ButtonLayout.preserveOverrides(prior: ButtonLayout): ButtonLayout {
        val refs = (prior.firstRow + prior.secondRow).associateBy { it.type to it.id }
        fun preserve(row: List<ButtonRef>) = row.map { refs[it.type to it.id] ?: it }
        return ButtonLayout(preserve(firstRow), preserve(secondRow))
    }

    internal enum class IconCommit { COMMITTED, UNCHANGED, CONFLICT, FAILED, FAILED_ROLLBACK_UNCERTAIN }

    /** Local icon edit CAS and durable write under the existing layout/restore
     * writer lock. Invoke on IO. Never overwrite a concurrent other-row edit. */
    internal fun commitIconReplacement(
        context: Context, row: Int, expected: List<ButtonRef>, oldRef: ButtonRef, newRef: ButtonRef,
    ): IconCommit = synchronized(writerLock) {
        // Do not invoke getPrefString's malformed-type repair while holding
        // this lock (restore may own that repair's configuration lock).
        val prefs = context.defaultSharedPreferences
        val raw = prefs.all[PreferKey.readMenuButtonLayout]
        if (raw != null && raw !is String) return@synchronized IconCommit.CONFLICT
        val parsed = (raw as? String)?.takeIf { it.isNotBlank() }?.let { value ->
            runCatching { GSON.fromJson(value, ButtonLayout::class.java) }.getOrNull()
                ?: return@synchronized IconCommit.CONFLICT
        }
        val latest = normalized(parsed)
        val proposed = proposeIconReplacement(latest, row, expected, oldRef, newRef)
            ?: return@synchronized IconCommit.CONFLICT
        if (proposed == latest) return@synchronized IconCommit.UNCHANGED
        val result = persistIconValue(raw as? String, GSON.toJson(proposed)) { value ->
            // null means the key was absent; never roll it back to a
            // normalized default, empty string, or reserialized old JSON.
            val editor = prefs.edit()
            if (value == null) editor.remove(PreferKey.readMenuButtonLayout)
            else editor.putString(PreferKey.readMenuButtonLayout, value)
            editor.commit()
        }
        if (result == IconCommit.FAILED_ROLLBACK_UNCERTAIN) {
            android.util.Log.e("LegadoReaderMenuIcons",
                "Icon layout commit and prior-value rollback could not be confirmed on disk")
        }
        result
    }

    /** SharedPreferences updates its in-memory map BEFORE a failed disk
     * commit returns false. Correct that exact value under the same writer
     * lock before letting a later load or another local writer proceed.
     * A second false/exception leaves durable storage uncertain, not success. */
    internal fun persistIconValue(
        prior: String?, proposed: String, write: (String?) -> Boolean,
    ): IconCommit {
        fun attempt(value: String?): Boolean = try {
            write(value)
        } catch (_: Exception) {
            false
        }
        if (attempt(proposed)) return IconCommit.COMMITTED
        return if (attempt(prior)) IconCommit.FAILED else IconCommit.FAILED_ROLLBACK_UNCERTAIN
    }

    /** Same-row optimistic check, reusable by the deterministic policy tests. */
    internal fun proposeIconReplacement(
        latest: ButtonLayout, row: Int, expected: List<ButtonRef>, oldRef: ButtonRef, newRef: ButtonRef,
    ): ButtonLayout? {
        if (row !in 0..1 || oldRef.type != newRef.type || oldRef.id != newRef.id ||
            oldRef.titleOverride != newRef.titleOverride) return null
        val current = if (row == 0) latest.firstRow else latest.secondRow
        if (current != expected) return null
        val index = current.indexOf(oldRef)
        if (index < 0 || current.lastIndexOf(oldRef) != index) return null
        val next = current.toMutableList().apply { set(index, newRef) }
        return normalized(if (row == 0) latest.copy(firstRow = next) else latest.copy(secondRow = next))
    }

    private val writerLock=Any()
    fun save(context: Context, layout: ButtonLayout) = synchronized(writerLock) {
        context.putPrefString(PreferKey.readMenuButtonLayout, GSON.toJson(sanitize(layout)))
    }

    /** Actual shared writer lock; import may not overwrite a user's explicit layout. */
    internal fun commitRestoredLayout(context:Context,expected:Any?,layout:ButtonLayout):Boolean=synchronized(writerLock){
        val prefs=context.defaultSharedPreferences
        if(expected!=null || prefs.all[PreferKey.readMenuButtonLayout]!=expected || normalized(layout)!=layout)return@synchronized false
        prefs.edit().putString(PreferKey.readMenuButtonLayout,GSON.toJson(layout)).commit()
    }
    internal fun validRestoredLayout(layout:ButtonLayout)=normalized(layout)==layout

    fun defaultLayout(): ButtonLayout {
        return ButtonLayout(defaultFirstRow(), defaultSecondRow())
    }

    private fun defaultFirstRow(): List<ButtonRef> {
        return listOf(
            builtin(Builtin.SEARCH),
            builtin(Builtin.AUTO_PAGE),
            builtin(Builtin.REPLACE_RULE),
            builtin(Builtin.NIGHT_THEME),
            builtin(Builtin.CHARACTERS),
            builtin(Builtin.PARAGRAPH_RULES),
            builtin(Builtin.BUBBLE),
            builtin(Builtin.READ_ASSISTANT),
            builtin(Builtin.AI_SUMMARY)
        )
    }

    private fun defaultSecondRow(): List<ButtonRef> {
        return listOf(
            builtin(Builtin.CATALOG),
            builtin(Builtin.READ_ALOUD),
            builtin(Builtin.READ_STYLE),
            builtin(Builtin.SETTING)
        )
    }

    fun builtin(id: String): ButtonRef {
        return ButtonRef(type = TYPE_BUILTIN, id = id)
    }

    fun supportsReplaceRules(isEpub: Boolean, directReader: Boolean): Boolean =
        !isEpub || !directReader

    fun supportsDirectReader(
        ref: ButtonRef,
        allowReplaceRules: Boolean = false,
        templateOnly: Boolean = false
    ): Boolean =
        ref.type != TYPE_BUILTIN || when (ref.id) {
            Builtin.REPLACE_RULE -> allowReplaceRules
            Builtin.NIGHT_THEME -> !templateOnly
            Builtin.SEARCH, Builtin.PARAGRAPH_RULES, Builtin.BUBBLE -> false
            else -> true
        }

    fun forDirectReader(
        layout: ButtonLayout,
        allowReplaceRules: Boolean = false,
        templateOnly: Boolean = false
    ): ButtonLayout =
        ButtonLayout(
            layout.firstRow.filter { supportsDirectReader(it, allowReplaceRules, templateOnly) },
            layout.secondRow.filter { supportsDirectReader(it, allowReplaceRules, templateOnly) }
        )

    private fun sanitize(layout: ButtonLayout): ButtonLayout {
        val first = sanitizeRow(layout.firstRow)
        val second = sanitizeRow(layout.secondRow)
        return ButtonLayout(first, second)
    }

    private fun sanitizeRow(row: List<ButtonRef>): List<ButtonRef> {
        return row.filter { ref ->
            when (ref.type) {
                TYPE_BUILTIN -> ref.id in Builtin.ids
                TYPE_CUSTOM -> ref.id.toLongOrNull() != null
                else -> false
            }
        }
    }

    private fun ButtonLayout.isMisplacedAiDefault(): Boolean {
        return firstRow.map { it.type to it.id } == defaultLegacyFirstRow().map { it.type to it.id } &&
                secondRow.map { it.type to it.id } == defaultAiShortcutRow().map { it.type to it.id }
    }

    private fun defaultLegacyFirstRow(): List<ButtonRef> {
        return listOf(
            builtin(Builtin.SEARCH),
            builtin(Builtin.AUTO_PAGE),
            builtin(Builtin.REPLACE_RULE),
            builtin(Builtin.NIGHT_THEME)
        )
    }

    private fun defaultAiShortcutRow(): List<ButtonRef> {
        return listOf(
            builtin(Builtin.CHARACTERS),
            builtin(Builtin.PARAGRAPH_RULES),
            builtin(Builtin.READ_ASSISTANT),
            builtin(Builtin.AI_SUMMARY)
        )
    }

    private fun ButtonLayout.isLegacyDefaultBeforeBubble(): Boolean {
        return firstRow.map { it.type to it.id } == listOf(
            builtin(Builtin.SEARCH),
            builtin(Builtin.AUTO_PAGE),
            builtin(Builtin.REPLACE_RULE),
            builtin(Builtin.NIGHT_THEME),
            builtin(Builtin.CHARACTERS),
            builtin(Builtin.PARAGRAPH_RULES),
            builtin(Builtin.READ_ASSISTANT),
            builtin(Builtin.AI_SUMMARY)
        ).map { it.type to it.id } &&
                secondRow.map { it.type to it.id } == listOf(
            builtin(Builtin.CATALOG),
            builtin(Builtin.READ_ALOUD),
            builtin(Builtin.READ_STYLE),
            builtin(Builtin.SETTING)
        ).map { it.type to it.id }
    }

    private fun ButtonLayout.isDefaultWithBubbleInSecondRow(): Boolean {
        return firstRow.map { it.type to it.id } == listOf(
            builtin(Builtin.SEARCH),
            builtin(Builtin.AUTO_PAGE),
            builtin(Builtin.REPLACE_RULE),
            builtin(Builtin.NIGHT_THEME),
            builtin(Builtin.CHARACTERS),
            builtin(Builtin.PARAGRAPH_RULES),
            builtin(Builtin.READ_ASSISTANT),
            builtin(Builtin.AI_SUMMARY)
        ).map { it.type to it.id } &&
                secondRow.map { it.type to it.id } == listOf(
            builtin(Builtin.CATALOG),
            builtin(Builtin.READ_ALOUD),
            builtin(Builtin.READ_STYLE),
            builtin(Builtin.BUBBLE),
            builtin(Builtin.SETTING)
        ).map { it.type to it.id }
    }
}
