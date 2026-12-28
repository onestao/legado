package io.legado.app.ui.book.read.config

/** Only the read-menu management host uses these local guards. */
internal enum class ReadMenuExit {
    HIDE_IME, DISMISS_DIALOG, DISMISS_OVERFLOW, SETTLE_DRAG, CANCEL_WORK, WAIT, FINISH
}

internal class ReadMenuBackState {
    private var workOwner: Any? = null
    val working get() = workOwner != null

    fun beginWork(): Any? {
        if (working) return null
        return Any().also { workOwner = it }
    }

    fun ownsWork(token: Any): Boolean = workOwner === token

    fun endWork(token: Any): Boolean {
        if (!ownsWork(token)) return false
        workOwner = null
        return true
    }

    fun exit(
        imeVisible: Boolean, overflow: Boolean, external: Boolean,
        committing: Boolean, dialog: Boolean, drag: Boolean
    ): ReadMenuExit = when {
        imeVisible -> ReadMenuExit.HIDE_IME
        dialog -> ReadMenuExit.DISMISS_DIALOG
        overflow -> ReadMenuExit.DISMISS_OVERFLOW
        committing || external -> ReadMenuExit.WAIT
        working -> ReadMenuExit.CANCEL_WORK
        drag -> ReadMenuExit.SETTLE_DRAG
        else -> ReadMenuExit.FINISH
    }

    fun quiet(
        ready: Boolean, imeVisible: Boolean, overflow: Boolean, external: Boolean,
        committing: Boolean, dialog: Boolean, drag: Boolean
    ): Boolean = ready && exit(imeVisible, overflow, external, committing, dialog, drag) == ReadMenuExit.FINISH
}

/** Freeze the whole original row; reapply to the latest other row only when
 * the target still matches in full (including custom icon and title fields).
 * This is an optimistic local check, not an atomic cross-process CAS.
 */
internal class ReadMenuRowTarget<T>(val row: Int, expected: List<T>) {
    init { require(row in 0..1) }
    val expected: List<T> = expected.toList()

    fun matches(first: List<T>, second: List<T>): Boolean =
        expected == if (row == 0) first else second

    fun merge(first: List<T>, second: List<T>, replacement: List<T>): Pair<List<T>, List<T>>? {
        if (!matches(first, second)) return null
        return if (row == 0) replacement.toList() to second.toList()
        else first.toList() to replacement.toList()
    }

    fun isReordering(proposed: List<T>): Boolean =
        proposed.groupingBy { it }.eachCount() == expected.groupingBy { it }.eachCount()
}

/** Main-thread only, process-local gate for *already admitted* confirmed
 * manager DAO mutations across Activity recreation. No network work is admitted.
 */
internal class ReadMenuCommitGate {
    private var owner: Any? = null
    private val listeners = linkedSetOf<() -> Unit>()
    val busy get() = owner != null

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun acquire(token: Any): Boolean {
        if (busy) return false
        owner = token
        notifyListeners()
        return true
    }

    fun release(token: Any): Boolean {
        if (owner !== token) return false
        owner = null
        notifyListeners()
        return true
    }

    private fun notifyListeners() {
        // Snapshot before invocation so a destroyed view cannot remain registered
        // if a listener removes itself. A UI failure cannot leak the lease.
        listeners.toList().forEach { listener ->
            if (listener in listeners) runCatching { listener() }
        }
    }
}

// Each installed ItemTouchHelper owns exactly one generation. A natural or
// explicit completion retires it before adapter changes or a new drag.
internal class ReadMenuDragEpoch {
    private var generation = 0
    var rebindPending = false
        private set

    fun beginHelper(): Int {
        rebindPending = false
        return ++generation
    }

    fun owns(token: Int): Boolean = !rebindPending && generation == token

    fun invalidate() {
        generation++
        rebindPending = true
    }
}

/** HandleFileContract preserves value independently of URI/resultCode, even
 * when it rejects a path or the result isn't OK. Only genuinely absent/empty
 * echo plus no URI proves a dedicated FILE launcher's untagged cancellation.
 * Any supplied nonempty echo, including whitespace, must match exactly.
 */
internal fun matchesReadMenuFileResult(hasUri: Boolean, expectedNonce: String, returnedNonce: String?): Boolean =
    expectedNonce.isNotBlank() && matchesReadMenuExternalResult(true, hasUri, expectedNonce, returnedNonce)

internal fun matchesReadMenuExternalResult(
    echoedFile: Boolean, hasUri: Boolean, expectedNonce: String?, returnedNonce: String?
): Boolean = if (!returnedNonce.isNullOrEmpty()) {
    !expectedNonce.isNullOrBlank() && expectedNonce == returnedNonce
} else {
    // EDIT/EXPORT don't promise a FILE value echo; preserve their dedicated
    // registry contract. A FILE success must always have a correlated echo.
    !echoedFile || !hasUri
}

/** Saved nonces are UUIDs minted by this host. Do not invent a missing owner or
 * upgrade a malformed saved string to a trustworthy nonce.
 */
internal fun savedReadMenuNonce(value: String?): String? = value?.takeIf {
    runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false)
}

/** Dedicated launchers abandoned explicitly (or restored without sufficient
 * target data). Keep each exact nonce until its own correlated terminal result.
 * Null nonce is a conservative legacy/malformed restore, never a wildcard.
 * Main-thread only, scoped to the manager and its saved state.
 */
internal class ReadMenuExternalQuarantine<K> {
    private val requests = linkedMapOf<K, String?>()
    private val lockedKinds = linkedSetOf<K>()

    fun contains(kind: K) = requests.containsKey(kind)

    fun abandon(kind: K, nonce: String): Boolean {
        if (contains(kind) || nonce.isBlank()) return false
        requests[kind] = nonce
        return true
    }

    fun restore(kind: K, nonce: String?) {
        if (!contains(kind)) requests[kind] = savedReadMenuNonce(nonce)
    }

    /** A corrupt owner overlap/unknown kind cannot prove one callback drained
     * every outstanding request. Keep this kind non-drainable until reopening.
     */
    fun lockUntilReopen(kind: K) {
        if (!contains(kind)) requests[kind] = null
        lockedKinds.add(kind)
    }

    fun snapshot(): Map<K, String?> = requests.toMap()
    fun lockedSnapshot(): Set<K> = lockedKinds.toSet()

    fun releaseIfMatches(
        kind: K, echoedFile: Boolean, hasUri: Boolean, returnedNonce: String?
    ): Boolean {
        if (!contains(kind) || kind in lockedKinds ||
            !matchesReadMenuExternalResult(echoedFile, hasUri, requests[kind], returnedNonce)
        ) return false
        requests.remove(kind)
        return true
    }
}


/** A missing/mistyped saved edit id is not an instruction to create a new
 * definition at id zero. Bundle.putLong restores precisely a boxed Long.
 */
internal fun savedReadMenuEditId(value: Any?): Long? = (value as? Long)?.takeIf { it >= 0L }
