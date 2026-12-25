package io.legado.app.ui.main.explore

import io.legado.app.data.entities.rule.ExploreKind

data class DiscoverTagItem(
    val kind: ExploreKind,
    val text: String,
    val role: Role,
    val group: String? = null,
) {
    enum class Role {
        UrlTag,
        GlobalSelect,
        Toggle,
        ActionButton,
        ScriptUrl
    }

    val isButton: Boolean
        get() = role == Role.ActionButton || role == Role.ScriptUrl || role == Role.Toggle
}

/** Global selectors/script controls intentionally have no ordinary group. A
 * source can contain only these controls, without a visible URL/action group. */
internal fun normalizeDiscoverGroupItems(
    items: List<DiscoverTagItem>,
    otherGroup: String
): List<DiscoverTagItem> {
    if (items.any { !it.group.isNullOrBlank() }) return items
    return items.map { item ->
        when (item.role) {
            DiscoverTagItem.Role.GlobalSelect, DiscoverTagItem.Role.ScriptUrl -> item.copy(group = null)
            else -> item.copy(group = otherGroup)
        }
    }
}

internal fun isVisibleDiscoverGroupItem(item: DiscoverTagItem): Boolean =
    item.role != DiscoverTagItem.Role.GlobalSelect && (item.isButton || !item.kind.url.isNullOrBlank())

/** Preserve original group order and exclude groups with no visible ordinary
 * item. GlobalSelect never qualifies as a group, even in a malformed input. */
internal fun listVisibleDiscoverGroups(items: List<DiscoverTagItem>): List<String> =
    items.mapNotNull { it.group?.takeIf(String::isNotBlank) }
        .filter { group -> items.any { it.group == group && isVisibleDiscoverGroupItem(it) } }
        .distinct()
