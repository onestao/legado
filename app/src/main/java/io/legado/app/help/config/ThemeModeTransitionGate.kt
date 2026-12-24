package io.legado.app.help.config

/**
 * One owner for manual and system theme mode requests. A request is identified
 * by both the stored preference and the effective light/dark mode: switching
 * from Light to Follow system (currently light), or entering E-Ink, still
 * requires a refresh of our app resources.
 */
internal class ThemeModeTransitionGate {
    data class Request internal constructor(val generation: Long, val mode: String?, val night: Boolean)

    private var latest: Request? = null
    private var committed = 0L
    private var abandoned = 0L

    @Synchronized
    fun request(mode: String?, night: Boolean): Request? {
        val previous = latest
        if (previous != null && previous.generation != abandoned && previous.mode == mode && previous.night == night) return null
        return Request((previous?.generation ?: 0L) + 1L, mode, night).also { latest = it }
    }

    @Synchronized
    fun isCurrent(request: Request): Boolean = latest == request && request.generation > committed && request.generation != abandoned

    @Synchronized
    fun hasPending(mode: String?): Boolean =
        latest?.let { it.mode == mode && isCurrent(it) } == true

    /** Mark before setDefaultNightMode: any Activity created by AppCompat must see this generation. */
    @Synchronized
    fun complete(request: Request, currentMode: String?): String? {
        if (request.mode != currentMode || !isCurrent(request)) return null
        committed = request.generation
        return "$EVENT_PREFIX$committed"
    }

    /** Release deferred explicit refreshes if a projection fails before publishing. */
    @Synchronized
    fun abandonIfPending(request: Request) {
        if (isCurrent(request)) abandoned = request.generation
    }

    @Synchronized
    fun committedGeneration(): Long = committed

    companion object {
        private const val EVENT_PREFIX = "legado-theme-mode:"
        /** Full appearance assets/legacy e-ink shell changes still need their existing rebuild. */
        fun canHotApply(event: String, renderedEInk: Boolean, currentEInk: Boolean): Boolean =
            generationOf(event) != null && renderedEInk == currentEInk

        fun generationOf(event: String): Long? =
            if (event.startsWith(EVENT_PREFIX)) event.substring(EVENT_PREFIX.length).toLongOrNull()
            else null
    }
}

/** Per Activity instance: avoid handling a mode event again after AppCompat already recreated it. */
internal class ThemeActivityRecreationGate {
    private var handledGeneration = 0L
    private var recreating = false

    fun initialized(generation: Long) {
        handledGeneration = maxOf(generation, handledGeneration)
    }

    fun shouldHandle(event: String): Boolean {
        val generation = ThemeModeTransitionGate.generationOf(event) ?: return true
        if (generation <= handledGeneration) return false
        handledGeneration = generation
        return true
    }

    fun beginRecreate(): Boolean {
        if (recreating) return false
        recreating = true
        return true
    }

    fun recreateFailed() {
        recreating = false
    }
}
