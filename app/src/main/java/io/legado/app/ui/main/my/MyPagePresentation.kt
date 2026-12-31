package io.legado.app.ui.main.my

/** One view-lifecycle-owned position. A query edit invalidates every prior
 * writer immediately; reentry of that same query does not reset the list. */
internal class MyPagePresentation(
    initialQuery: String,
    initialPosition: Position? = null
) {
    data class Position(val index: Int, val offset: Int, val key: String?) {
        fun resolve(keys: List<String>): Position {
            if (keys.isEmpty()) return Position(0, 0, null)
            val stableIndex = key?.let(keys::indexOf) ?: -1
            if (stableIndex >= 0) return Position(stableIndex, offset.coerceAtLeast(0), key)
            val fallback = index.coerceIn(keys.indices)
            return Position(fallback, 0, keys[fallback])
        }
    }
    var query: String = initialQuery
        private set
    var revision: Long = 0L
        private set
    var position: Position? = initialPosition
        private set
    private var writer: Any? = null

    fun changeQuery(next: String): Boolean {
        if (next == query) return false
        query = next
        revision++
        position = null
        writer = null
        return true
    }

    fun attach(revision: Long, owner: Any) {
        if (revision == this.revision) writer = owner
    }

    fun record(revision: Long, owner: Any, value: Position) {
        if (revision == this.revision && writer === owner) position = value
    }

    fun detach(revision: Long, owner: Any) {
        if (revision == this.revision && writer === owner) writer = null
    }
}

/** Re-map an existing actual collapse fraction only when the measured limit
 * changes (e.g. font/window size). The library's initial unmeasured sentinel
 * must not overwrite a genuine retained position. */
internal fun myMeasuredTopOffset(oldLimit: Float, oldOffset: Float, newLimit: Float): Float? {
    if (!oldLimit.isFinite() || oldLimit >= 0f || oldLimit == -Float.MAX_VALUE ||
        !oldOffset.isFinite() || !newLimit.isFinite() || newLimit > 0f ||
        newLimit == -Float.MAX_VALUE || oldLimit == newLimit) return null
    return (oldOffset / oldLimit).coerceIn(0f, 1f) * newLimit
}

/** SharedPreferences listener callbacks run synchronously for writes committed
 * by the main-thread My action. Own that one dispatch without muting genuine
 * external preference changes. Binding synchronization is not a service action. */
internal class MyWebPreferenceActionOwner {
    private var ownWrite = false

    fun synchronize(write: () -> Unit) {
        check(!ownWrite)
        ownWrite = true
        try {
            write()
        } finally {
            ownWrite = false
        }
    }

    fun explicit(write: () -> Unit, dispatch: () -> Unit) {
        synchronize(write)
        dispatch()
    }

    fun preferenceChanged(dispatch: () -> Unit) {
        if (!ownWrite) dispatch()
    }
}
