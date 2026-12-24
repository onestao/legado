package io.legado.app.ui.management

/** The presenter accepts only the most recent request. Call on the owning main thread. */
internal class LatestDirectoryRequest {
    private var generation = 0L
    fun next(): Long = ++generation
    fun accepts(request: Long): Boolean = request == generation
}

internal object RemainingToolsUiPolicy {
    fun isVisibleFile(path: String, acceptedPaths: List<String>, loading: Boolean): Boolean =
        !loading && path in acceptedPaths

    fun favoriteGroupPosition(groups: List<String>, preferredGroup: String?, fallback: Int = 0): Int? {
        if (groups.isEmpty()) return null
        return preferredGroup?.let(groups::indexOf)?.takeIf { it >= 0 } ?: fallback.coerceIn(groups.indices)
    }

    fun shouldFollowLogs(enabled: Boolean, lineCount: Int): Boolean = enabled && lineCount > 0
}
