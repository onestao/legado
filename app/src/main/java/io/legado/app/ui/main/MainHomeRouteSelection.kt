package io.legado.app.ui.main

/**
 * The single logical HOME selection. Native pager positions and menu IDs are
 * projections of this catalogue, never a separately saved selection. A pager
 * callback from an old catalogue/while restoring its own saved physical state
 * must not overwrite the committed logical route.
 */
internal class MainHomeRouteSelection(private val fallbackRouteId: Int) {
    var routes: List<Int> = listOf(fallbackRouteId)
        private set
    var selectedRouteId: Int = fallbackRouteId
        private set
    val position: Int get() = routes.indexOf(selectedRouteId).coerceAtLeast(0)
    private var projectionDepth = 0
    val isProjecting: Boolean get() = projectionDepth != 0

    fun replaceRoutes(next: List<Int>): Int {
        require(next.isNotEmpty() && next.distinct().size == next.size)
        routes = next.toList()
        if (selectedRouteId !in routes) {
            selectedRouteId = fallbackRouteId.takeIf { it in routes } ?: routes.first()
        }
        return position
    }

    fun select(routeId: Int): Int? {
        val index = routes.indexOf(routeId)
        if (index < 0) return null
        selectedRouteId = routeId
        return index
    }

    fun acceptPagerSelection(position: Int, actualPosition: Int): Boolean {
        if (isProjecting || position != actualPosition) return false
        val route = routes.getOrNull(position) ?: return false
        selectedRouteId = route
        return true
    }

    fun project(block: () -> Unit) {
        projectionDepth++
        try {
            block()
        } finally {
            projectionDepth--
        }
    }
}
