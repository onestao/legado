package io.legado.app.ui.widget.compose

internal enum class RouteHeaderPlacement { ALWAYS, IF_ROOM, NEVER }

internal data class RouteHeaderLayout(
    val inline: List<Int>,
    val overflow: List<Int>,
)

internal data class RouteHeaderMeasure(
    val placement: RouteHeaderPlacement,
    val width: Int,
    val visible: Boolean = true,
)

/** Widths use a single unit (pixels in the real header). Reserve the overflow
 * target whenever at least one visible item is not inline. ALWAYS is never
 * demoted; the caller's narrow two-row layout handles insufficient width. */
internal fun routeHeaderMeasuredLayout(
    items: List<RouteHeaderMeasure>,
    width: Int,
    overflowWidth: Int,
): RouteHeaderLayout {
    require(overflowWidth > 0 && items.all { it.width > 0 })
    val visible = items.indices.filter { items[it].visible }
    val always = visible.filter { items[it].placement == RouteHeaderPlacement.ALWAYS }
    val optional = visible.filter { items[it].placement == RouteHeaderPlacement.IF_ROOM }
    val never = visible.filter { items[it].placement == RouteHeaderPlacement.NEVER }
    val capacity = width.coerceAtLeast(0).toLong()
    val required = always.sumOf { items[it].width.toLong() }
    val offered = optional.sumOf { items[it].width.toLong() }
    if (never.isEmpty() && required + offered <= capacity) {
        return RouteHeaderLayout(visible, emptyList())
    }
    var remaining = (capacity - required - overflowWidth).coerceAtLeast(0L)
    val inline = always.toMutableSet()
    for (i in optional) {
        if (items[i].width <= remaining) {
            inline += i
            remaining -= items[i].width
        }
    }
    return RouteHeaderLayout(visible.filter { it in inline }, visible.filterNot { it in inline })
}

/** Preserve the old icon-only source API and exact index ordering. */
internal fun routeHeaderLayout(
    placements: List<RouteHeaderPlacement>,
    availableActionSlots: Int,
): RouteHeaderLayout = routeHeaderMeasuredLayout(
    placements.map { RouteHeaderMeasure(it, 1) },
    availableActionSlots,
    overflowWidth = 1,
)

/** Explicit Android menu IDs and fixed legacy indices are separate namespaces. */
internal typealias RouteHeaderKey = Pair<Boolean, Int>

internal fun routeHeaderKeys(ids: List<Int?>): List<RouteHeaderKey> =
    ids.mapIndexed { index, id -> if (id != null) true to id else false to index }
        .also { require(it.distinct().size == it.size) { "Duplicate route header action ID" } }

internal data class RouteHeaderActionState(
    val visible: Boolean,
    val enabled: Boolean,
    val children: Map<RouteHeaderKey, RouteHeaderActionState> = emptyMap(),
)

/** Pure guard used at the actual dispatch boundary; an enabled/visible parent
 * never dispatches as a leaf and hidden or disabled ancestors block children. */
internal fun routeHeaderActionAt(
    ownerActive: Boolean,
    rootKeys: Set<RouteHeaderKey>,
    actions: Map<RouteHeaderKey, RouteHeaderActionState>,
    root: RouteHeaderKey,
    child: RouteHeaderKey? = null,
): RouteHeaderActionState? {
    if (!ownerActive || root !in rootKeys) return null
    val parent = actions[root]?.takeIf { it.visible && it.enabled } ?: return null
    if (child == null) return parent
    return parent.children[child]?.takeIf { it.visible && it.enabled }
}

internal fun routeHeaderCanDispatch(
    ownerActive: Boolean,
    rootKeys: Set<RouteHeaderKey>,
    actions: Map<RouteHeaderKey, RouteHeaderActionState>,
    root: RouteHeaderKey,
    child: RouteHeaderKey? = null,
): Boolean =
    routeHeaderActionAt(ownerActive, rootKeys, actions, root, child)?.children?.isEmpty() == true

/** Shared guard for a new or just-prepared overflow request. A displaced,
 * inactive, or already-open owner must not create another popup. */
internal fun routeHeaderCanFinishOverflowOpening(
    ownerActive: Boolean,
    hasOverflow: Boolean,
    popupOpen: Boolean,
    epochCurrent: Boolean,
): Boolean = ownerActive && hasOverflow && !popupOpen && epochCurrent

/** One outstanding actual header-anchor action. The Compose owner still checks
 * current action/placement, layout coordinates and window before dispatch. */
internal class RouteHeaderAnchorLease {
    private var current: Any? = null
    fun issue(): Any = Any().also { current = it }
    fun revoke() { current = null }
    fun isCurrent(token: Any): Boolean = current === token
}
