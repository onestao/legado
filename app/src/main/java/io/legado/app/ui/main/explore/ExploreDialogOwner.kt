package io.legado.app.ui.main.explore

/** Main-thread slot; never close a dialog not created for this owner/ticket. */
internal class ExploreDialogOwner {
    private var serial = 0L
    private var active: Long? = null
    private var dismiss: (() -> Unit)? = null

    fun begin(): Long {
        revoke()
        return (++serial).also { active = it }
    }

    fun attach(ticket: Long, close: () -> Unit) {
        if (!isCurrent(ticket)) close() else dismiss = close
    }

    fun isCurrent(ticket: Long): Boolean = active == ticket

    fun complete(ticket: Long): Boolean {
        if (!isCurrent(ticket)) return false
        active = null
        dismiss = null
        return true
    }

    fun revoke() {
        active = null
        val close = dismiss
        dismiss = null
        close?.invoke()
    }
}
