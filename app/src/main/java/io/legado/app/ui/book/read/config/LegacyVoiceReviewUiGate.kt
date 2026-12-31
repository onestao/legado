package io.legado.app.ui.book.read.config

/** Main-thread, screen-owned UI callback fence; the manager still owns the durable transaction.
 * Every callback carries its exact receipt. No dialog callback can cancel or confirm a replacement. */
internal class LegacyVoiceReviewUiGate<R : Any> {
    private var closed = false
    private var starting: Any? = null
    private var receipt: R? = null

    fun begin(): Any? {
        if (closed || starting != null || receipt != null) return null
        return Any().also { starting = it }
    }
    fun publish(attempt: Any, value: R): Boolean {
        if (closed || starting !== attempt || receipt != null) return false
        starting = null
        receipt = value
        return true
    }
    fun failed(attempt: Any) { if (starting === attempt) starting = null }
    fun isCurrent(value: R): Boolean = !closed && receipt === value
    fun consume(value: R): Boolean {
        if (!isCurrent(value)) return false
        receipt = null
        return true
    }
    fun close() { closed = true; starting = null; receipt = null }
}
