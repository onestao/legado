package io.legado.app.ui.book.read.config

/** Identity-based lease; revoked work remains reserved until cleanup completes. */
internal class RoleAuditionLease {
    class Ticket internal constructor(val owner: Any) {
        @Volatile var revoked = false
            private set
        private var requestAdmitted = false
        @Synchronized internal fun revoke() { revoked = true }
        @Synchronized internal fun tryAdmitRequest(): Boolean {
            if (revoked || requestAdmitted) return false
            requestAdmitted = true
            return true
        }
    }
    private var current: Ticket? = null
    fun begin(owner: Any, reading: Boolean): Ticket? {
        if (reading || current != null) return null
        return Ticket(owner).also { current = it }
    }
    fun owns(ticket: Ticket): Boolean = current === ticket && !ticket.revoked
    fun revoke(owner: Any? = null): Ticket? {
        val ticket = current ?: return null
        if (ticket.revoked || (owner != null && ticket.owner !== owner)) return null
        ticket.revoke()
        return ticket
    }
    fun finish(ticket: Ticket): Boolean {
        if (current !== ticket) return false
        current = null
        return true
    }
}
