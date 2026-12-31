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
