package io.legado.app.ui.rss.article

/** Host-local navigation identity. Search is a route, not an entirely new source visit. */
internal data class RssSortRequest(
    val source: String?,
    val sort: String?,
    val query: String?,
    val pure: Boolean
) {
    fun search(key: String) = copy(query = key)
    fun clearSearch() = copy(query = null)
}

internal data class RssSortSelection(
    val request: RssSortRequest,
    val index: Int,
    val route: Pair<String, String>?
)

internal fun rssSortReturnRoute(
    request: RssSortRequest,
    current: RssSortSelection?,
    previous: RssSortSelection?
): RssSortSelection? {
    if (request.pure) return null
    val category = request.clearSearch()
    return (if (request.query == null) current else previous)
        ?.takeIf { it.request == category }
}

internal fun rssSortRouteIndex(
    request: RssSortRequest,
    routes: List<Pair<String, String>>,
    saved: RssSortSelection?
): Int {
    if (routes.isEmpty() || saved?.request != request) return 0
    val route = saved.route ?: return saved.index.coerceIn(0, routes.lastIndex)
    if (routes.getOrNull(saved.index) == route) return saved.index
    return routes.indexOf(route).coerceAtLeast(0)
}

/** Main-thread epoch. Old results cannot publish even when the request returns to the same value. */
internal class RssSortEpoch {
    private var generation = 0L
    fun next(): Long = ++generation
    fun owns(token: Long): Boolean = token == generation
}

internal enum class RssSortBackAction {
    CLOSE_MODAL, CLOSE_OVERFLOW, HIDE_IME, DISCARD_DRAFT, WAIT_OPERATION,
    CANCEL_PREPARATION, CLEAR_SEARCH, FINISH
}

internal fun rssSortBackAction(
    request: RssSortRequest,
    modal: Boolean,
    overflow: Boolean,
    ime: Boolean,
    draft: Boolean,
    operation: Boolean,
    preparation: Boolean
): RssSortBackAction = when {
    modal -> RssSortBackAction.CLOSE_MODAL
    overflow -> RssSortBackAction.CLOSE_OVERFLOW
    ime -> RssSortBackAction.HIDE_IME
    draft -> RssSortBackAction.DISCARD_DRAFT
    operation -> RssSortBackAction.WAIT_OPERATION
    preparation -> RssSortBackAction.CANCEL_PREPARATION
    !request.pure && request.query != null -> RssSortBackAction.CLEAR_SEARCH
    else -> RssSortBackAction.FINISH
}
