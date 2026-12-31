package io.legado.app.ui.main

/**
 * An admission receipt for the exact direct pager page root and view lifecycle.
 * No receipt is valid after the root leaves the sampled viewport. Interaction
 * is narrower than painting: only the settled selected foreground page.
 */
internal data class MainPageRenderLease(
    val generation: Long,
    val interactive: Boolean,
    val interactionGeneration: Long,
    internal val authority: Any
)

internal data class MainPageViewportRect(
    val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    val hasArea get() = right > left && bottom > top
    fun intersect(other: MainPageViewportRect) = MainPageViewportRect(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom)
    )
}

/** Pure viewport receipt policy. Geometry movement alone is not a new lease. */
internal class MainPageRenderAdmission {
    private val authority = Any()
    private var generation = 0L
    private var interactionGeneration = 0L

    fun isSameRender(first: MainPageRenderLease, second: MainPageRenderLease): Boolean =
        first.authority === authority && second.authority === authority && first.generation == second.generation

    fun next(previous: MainPageRenderLease?, visible: Boolean, interactive: Boolean): MainPageRenderLease? {
        if (!visible) return null
        val active = previous?.takeIf { it.authority === authority } ?: MainPageRenderLease(++generation, false, ++interactionGeneration, authority)
        return if (active.interactive == interactive) active else active.copy(interactive = interactive, interactionGeneration = ++interactionGeneration)
    }
}
