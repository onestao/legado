package io.legado.app.ui.book.character.compose

internal object KnowledgePresentationPolicy {
    /** Undo is an atomic batch in the existing store; no selective undo is implied. */
    fun canConfirm(busy: Boolean, serverCanConfirm: Boolean, selectedCount: Int): Boolean =
        !busy && serverCanConfirm && selectedCount > 0

    fun selectedCount(rows: List<Pair<Boolean, Boolean>>, undo: Boolean): Int =
        rows.count { (selected, selectable) -> selected && (selectable || undo) }

    fun hiddenSelectedCount(global: Int, visible: Int): Int =
        (global - visible).coerceAtLeast(0)

    fun hasDraftChanges(
        before: Map<String, String>, after: Map<String, String>,
        beforeAlternative: String?, afterAlternative: String?
    ): Boolean = before != after || beforeAlternative != afterAlternative

    fun nameMatches(title: String, subtitle: String, query: String): Boolean =
        (title + " " + subtitle).contains(query.trim(), ignoreCase = true)
}
