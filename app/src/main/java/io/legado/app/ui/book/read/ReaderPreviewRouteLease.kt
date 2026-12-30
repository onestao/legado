package io.legado.app.ui.book.read

/** One opening/motion ticket for an exact displayed source. Static settled
 * draws intentionally do not consume this proof. A later motion checks the
 * old ticket again; a rejected ticket cannot silently rearm in the same epoch. */
internal class ReaderPreviewRouteLease(
    private val source: Any,
    private val routeCurrent: () -> Boolean
) {
    private var rejected = false

    private fun live(): Boolean = try { routeCurrent() } catch (_: RuntimeException) { false }

    // A software snapshot or settled static draw is never a route-loss event.
    fun rejectDraw(hardware: Boolean, motionRequired: Boolean, eligiblePhase: Boolean,
        actualSource: Any?): Boolean =
        hardware && motionRequired && eligiblePhase && !current(actualSource)

    fun current(actualSource: Any?): Boolean {
        if (rejected) return false
        if (actualSource !== source || !live()) {
            rejected = true
            return false
        }
        return true
    }
}
