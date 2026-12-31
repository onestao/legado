package io.legado.app.ui.main.explore

/** A Fragment-owned, main-thread-only store of primitive presentation positions.
 * No Composition, Lazy/Pager state, View, lifecycle, content, or request is retained. */
internal class ExplorePresentationMemory(private val limit: Int = 256) {
    init { require(limit > 0) }

    internal data class Scope(val section: String, val identity: List<String>)
    internal data class Position(
        val index: Int,
        val offset: Int = 0,
        val itemKey: String? = null,
        val fraction: Float = 0f
    ) {
        fun resolve(keys: List<String>): Position {
            if (keys.isEmpty()) return Position(0)
            val identified = itemKey?.let(keys::indexOf)?.takeIf { it >= 0 }
            val resolved = identified ?: index.coerceIn(0, keys.lastIndex)
            return copy(
                index = resolved,
                offset = if (identified != null || (itemKey == null && resolved == index)) offset.coerceAtLeast(0) else 0,
                itemKey = keys[resolved]
            )
        }

        fun page(count: Int): Position {
            val resolved = index.coerceIn(0, (count - 1).coerceAtLeast(0))
            return copy(index = resolved, fraction = if (resolved == index && fraction.isFinite()) {
                fraction.coerceIn(-0.5f, 0.5f)
            } else 0f)
        }
    }

    private val positions = LinkedHashMap<Scope, Position>(16, 0.75f, true)
    private val owners = mutableMapOf<Scope, Any>()
    private val targets = LinkedHashMap<Scope, String>(16, 0.75f, true)
    private val consumedTopSignals = mutableMapOf<String, Int>()

    fun position(scope: Scope): Position? = positions[scope]

    fun acquire(scope: Scope, owner: Any) { owners[scope] = owner }

    fun save(scope: Scope, owner: Any, position: Position) {
        if (owners[scope] !== owner) return
        positions[scope] = position
        trim(positions)
    }

    fun release(scope: Scope, owner: Any) {
        if (owners[scope] === owner) owners.remove(scope)
    }

    /** A deliberately switched ranking tab starts at its first page, as before.
     * Revocation prevents a retired pager from restoring its previous position. */
    fun reset(scope: Scope) {
        owners.remove(scope)
        positions.remove(scope)
    }

    fun selectedTarget(scope: Scope, targets: List<String>): String? =
        this.targets[scope]?.takeIf { it in targets }

    fun selectTarget(scope: Scope, target: String) {
        targets[scope] = target
        trim(targets)
    }

    fun shouldScrollToTop(section: String, signal: Int): Boolean =
        signal > 0 && consumedTopSignals[section] != signal

    fun didScrollToTop(section: String, signal: Int) {
        consumedTopSignals[section] = signal
    }

    private fun <T> trim(entries: LinkedHashMap<Scope, T>) {
        while (entries.size > limit) entries.remove(entries.entries.first().key)
    }
}
