package io.legado.app.ui.book.changesource

/** UI-only identity: AppConfig uses the exact group name, and empty means all.
 * No label, string hash, or position participates in identity. */
internal data class ChangeSourceGroupChoice(
    val id: Int,
    val name: String,
    val label: String,
    val checked: Boolean,
    internal val revision: Long,
)

internal data class ChangeSourceGroupSnapshot(
    val caption: String,
    val choices: List<ChangeSourceGroupChoice>,
)

internal class ChangeSourceGroupMenu {
    private val ids = mutableMapOf("" to -1)
    private var nextId = -2
    private var revision = 0L
    private data class Input(
        val groups: List<String>,
        val selected: String,
        val groupLabel: String,
        val allLabel: String,
        val includeSelectedCaption: Boolean,
    )
    private var last: Input? = null

    fun snapshot(
        groups: Iterable<String>,
        selected: String,
        groupLabel: String,
        allLabel: String,
        includeSelectedCaption: Boolean,
    ): ChangeSourceGroupSnapshot {
        // Empty is reserved by the existing configuration contract.
        val names = groups.filter { it.isNotEmpty() }.distinct()
        val input = Input(names, selected, groupLabel, allLabel, includeSelectedCaption)
        if (input != last) {
            revision++
            last = input
        }
        // Match original group menu rebuild: display all checked for a missing
        // group, without silently rewriting the persisted user selection.
        val displayedSelection = selected.takeIf { it in names }.orEmpty()
        val caption = if (includeSelectedCaption && displayedSelection.isNotEmpty())
            "$groupLabel($displayedSelection)" else groupLabel
        return ChangeSourceGroupSnapshot(caption, listOf("" to allLabel).plus(names.map { it to it })
            .map { (name, label) ->
                ChangeSourceGroupChoice(ids.getOrPut(name) {
                    check(nextId > Int.MIN_VALUE) { "Source group identity exhausted" }
                    nextId--
                }, name, label, name == displayedSelection, revision)
            })
    }

    /** A callback from a prior menu incarnation may not mutate selection.
     * Null is rejection/no-op; empty string is the explicit all-groups choice. */
    fun select(expected: ChangeSourceGroupChoice, current: ChangeSourceGroupSnapshot): String? =
        expected.takeIf {
            it.revision == revision && !it.checked && current.choices.any { choice -> choice == it }
        }?.let {
            // Preserve the legacy menu listener's localized all-label comparison,
            // while distinguishing a real same-label group in the UI.
            if (it.label == current.choices.firstOrNull { choice -> choice.name.isEmpty() }?.label)
                "" else it.name
        }
}
