package io.legado.app.ui.main.bookshelf.style2

/** A data ticket is not a visual lease. A→B→A must not revive old cache/DB results. */
internal class ShelfPageQueryOwner {
    class Ticket internal constructor(val ordinal: Long, val groupId: Long, sort: Int?) {
        var sort: Int? = sort
            private set
        internal fun resolveSort(value: Int) {
            check(sort == null || sort == value)
            sort = value
        }
    }

    private var ordinal = 0L
    var current: Ticket? = null
        private set
    private var databaseAccepted = false
    private var failed = false

    fun begin(groupId: Long, sort: Int? = null): Ticket = Ticket(++ordinal, groupId, sort).also {
        current = it
        databaseAccepted = false
        failed = false
    }

    fun isRequestCurrent(ticket: Ticket, groupId: Long): Boolean =
        current === ticket && ticket.groupId == groupId

    fun resolveSort(ticket: Ticket, groupId: Long, sort: Int): Boolean {
        if (!isRequestCurrent(ticket, groupId) || ticket.sort != null) return false
        ticket.resolveSort(sort)
        return true
    }

    fun isCurrent(ticket: Ticket, groupId: Long, sort: Int): Boolean =
        isRequestCurrent(ticket, groupId) && ticket.sort == sort

    fun acceptDatabase(ticket: Ticket, groupId: Long, sort: Int): Boolean {
        if (!isCurrent(ticket, groupId, sort)) return false
        databaseAccepted = true // Empty is authoritative as well.
        failed = false
        return true
    }

    fun acceptFailure(ticket: Ticket, groupId: Long, sort: Int): Boolean {
        if (!isCurrent(ticket, groupId, sort)) return false
        failed = true
        return true
    }

    fun canRestore(ticket: Ticket, groupId: Long, sort: Int): Boolean =
        isCurrent(ticket, groupId, sort) && !databaseAccepted && !failed

    fun invalidate() {
        current = null
        databaseAccepted = false
        failed = false
    }
}

internal data class ShelfPositionScope(val groupId: Long, val layout: Int)
internal data class ShelfPosition(val key: String?, val index: Int, val offset: Int) {
    companion object { val Top = ShelfPosition(null, 0, 0) }
}

/** Retains actual item identity and consumes explicit scroll commands once. */
internal class ShelfPositionMemory {
    private val saved = linkedMapOf<ShelfPositionScope, ShelfPosition>()
    private var topCommand: ShelfPositionScope? = null

    fun save(scope: ShelfPositionScope, position: ShelfPosition) {
        // A command issued while inactive may not be overwritten by a stale
        // disposal snapshot from the previous visual subtree.
        if (topCommand != scope && position.key != null) saved[scope] = position
    }

    fun requestTop(scope: ShelfPositionScope) {
        saved[scope] = ShelfPosition.Top
        topCommand = scope
    }

    fun consumeTop(scope: ShelfPositionScope): Boolean {
        if (topCommand != scope) return false
        topCommand = null
        return true
    }

    fun discardTopUnless(scope: ShelfPositionScope) {
        if (topCommand != scope) topCommand = null
    }

    /**
     * null = a retained item is not yet represented by the partial model.
     * Once a complete cache/DB snapshot arrives, resolve actual stable key
     * before the lazy body mounts; if removed, clamp index and drop offset.
     */
    fun resolve(scope: ShelfPositionScope, keys: List<String>, complete: Boolean): ShelfPosition? {
        if (topCommand == scope) return ShelfPosition.Top
        val position = saved[scope] ?: return ShelfPosition.Top
        if (position.key == null) return ShelfPosition.Top
        val exact = keys.indexOf(position.key)
        if (exact >= 0) return ShelfPosition(position.key, exact, position.offset.coerceAtLeast(0))
        if (!complete) return null
        if (keys.isEmpty()) return ShelfPosition.Top
        val index = position.index.coerceIn(0, keys.lastIndex)
        return ShelfPosition(keys[index], index, 0)
    }

    fun savedPosition(scope: ShelfPositionScope): ShelfPosition? = saved[scope]

    fun restore(scope: ShelfPositionScope, position: ShelfPosition) {
        saved[scope] = position
    }

    fun clear() {
        saved.clear()
        topCommand = null
    }
}

/** Once a real lazy body has acquired initial placement, model refreshes
 * must not recreate it just because a previously saved key disappears. */
internal class ShelfInitialPositionLatch {
    private var admitted: ShelfPosition? = null
    fun resolve(candidate: ShelfPosition?): ShelfPosition? {
        if (admitted == null && candidate != null) admitted = candidate
        return admitted
    }
}

/** Latest pending writes to the same existing cache key win; no new cache. */
internal class ShelfSnapshotWriteTickets {
    class Ticket internal constructor(val key: String)
    private val pending = hashMapOf<String, Ticket>()

    @Synchronized fun issue(key: String): Ticket = Ticket(key).also { pending[key] = it }
    @Synchronized fun isLatest(ticket: Ticket): Boolean = pending[ticket.key] === ticket
    @Synchronized fun finish(ticket: Ticket) {
        if (pending[ticket.key] === ticket) pending.remove(ticket.key)
    }
}
