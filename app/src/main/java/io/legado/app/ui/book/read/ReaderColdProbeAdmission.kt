package io.legado.app.ui.book.read

/** Main-thread-only, one diagnostic attempt per fresh process. No Android or view state. */
internal class ReaderColdProbeAdmission {
    class Lease internal constructor(val generation: Long)

    private var active: Lease? = null
    var consumed: Boolean = false
        private set
    var quarantined: Boolean = false
        private set

    /** Reserve before invoking any caller callback, so a nested call cannot enter preflight. */
    fun reserve(generation: Long): Lease? {
        if (quarantined || consumed || active != null) return null
        return Lease(generation).also { active = it }
    }

    fun admit(lease: Lease, currentGeneration: Long, eligible: Boolean): Boolean {
        if (active !== lease || consumed || quarantined || !eligible ||
            lease.generation != currentGeneration) return false
        consumed = true
        return true
    }

    /** A stale/foreign token cannot release a different active reservation. */
    fun finish(lease: Lease, quarantine: Boolean): Boolean {
        if (active !== lease) return false
        if (quarantine) quarantined = true
        active = null
        return true
    }
}
