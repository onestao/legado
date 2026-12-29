package io.legado.app.ui.rss.article

/** Identity, not route equality. A child shares its ancestors' admission lock. */
internal class RssOwnerLease private constructor(
    private val parent: RssOwnerLease?, private val lock: Any
) {
    constructor() : this(null, Any())
    private var open = true
    private fun validLocked(): Boolean = open && (parent?.validLocked() ?: true)
    fun valid(): Boolean = synchronized(lock) { validLocked() }
    fun child() = RssOwnerLease(this, lock)
    fun isChildOf(owner: RssOwnerLease): Boolean = parent === owner
    fun revoke() = synchronized(lock) { open = false }
    /** Linearization point for one admitted side effect; never hold the lock over IO. */
    fun admit(): Boolean = valid()
    fun consume(): Boolean = synchronized(lock) {
        if (!validLocked()) false else { open = false; true }
    }
}

internal sealed interface RssRecordScope {
    data object Global : RssRecordScope
    data class Origin(val key: String) : RssRecordScope
    companion object {
        fun decode(mode: String?, key: String?): RssRecordScope? = when {
            mode == "global" && key == null -> Global
            mode == "origin" && !key.isNullOrBlank() -> Origin(key)
            else -> null
        }
    }
    fun permits(origin: String): Boolean = this is Global || (this is Origin && key == origin)
    fun origin(): String? = (this as? Origin)?.key
}
