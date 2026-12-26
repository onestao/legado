package io.legado.app.ui.widget.compose

internal enum class PredictiveBackEdge { LEFT, RIGHT, NONE }

/** Visual-only snapshot. A preview is never authorization to navigate, save or dismiss. */
internal data class PredictiveBackPreview(
    val active: Boolean,
    val progress: Float,
    val edge: PredictiveBackEdge
) {
    companion object {
        val Idle = PredictiveBackPreview(false, 0f, PredictiveBackEdge.NONE)
    }
}

/**
 * Pure state machine for one registered AndroidX callback. The system owns the
 * gesture and emits a single terminal event (pressed or cancelled). There is no
 * threshold-based commit, delayed navigation, or gesture recognition here.
 * A button/legacy press is a legitimate terminal without a preceding start.
 */
internal class PredictiveBackGestureSession {
    private enum class Phase { IDLE, TRACKING, INVALIDATED }
    private var phase = Phase.IDLE
    private var destination: Any? = null
    private var startEdge = PredictiveBackEdge.NONE

    var preview = PredictiveBackPreview.Idle
        private set

    fun updateTarget(destinationKey: Any, eligible: Boolean, motionAllowed: Boolean) {
        if (phase == Phase.TRACKING && (!eligible || destination != destinationKey)) {
            // Keep the invalidation until the original terminal event. Do not
            // reinterpret that release as Back on a newly shown destination.
            phase = Phase.INVALIDATED
            preview = PredictiveBackPreview.Idle
        } else if (!motionAllowed) {
            preview = PredictiveBackPreview.Idle
        }
    }

    fun started(destinationKey: Any, eligible: Boolean, motionAllowed: Boolean,
                progress: Float, edge: PredictiveBackEdge) {
        phase = if (eligible) Phase.TRACKING else Phase.INVALIDATED
        destination = destinationKey
        startEdge = edge
        preview = if (eligible && motionAllowed) frame(progress, edge) else PredictiveBackPreview.Idle
    }

    fun progressed(destinationKey: Any, eligible: Boolean, motionAllowed: Boolean,
                   progress: Float, edge: PredictiveBackEdge) {
        updateTarget(destinationKey, eligible, motionAllowed)
        if (phase != Phase.TRACKING || !motionAllowed) return
        // The platform's start edge is immutable for this visual gesture.
        if (edge != startEdge) return
        preview = frame(progress, startEdge)
    }

    fun cancelled() = reset()

    /** Explicit lifecycle/ownership interruption, not a successful Back. */
    fun invalidate() {
        if (phase == Phase.TRACKING) phase = Phase.INVALIDATED
        preview = PredictiveBackPreview.Idle
    }

    /**
     * True only for the current eligible destination and a real terminal press.
     * AndroidX supplies one terminal per gesture; a subsequent ordinary press
     * without a start is a separate action, not globally debounced.
     */
    fun pressed(destinationKey: Any, eligible: Boolean): Boolean {
        val commit = eligible && when (phase) {
            Phase.IDLE -> true
            Phase.TRACKING -> destination == destinationKey
            Phase.INVALIDATED -> false
        }
        reset()
        return commit
    }

    private fun reset() {
        phase = Phase.IDLE
        destination = null
        startEdge = PredictiveBackEdge.NONE
        preview = PredictiveBackPreview.Idle
    }

    private fun frame(progress: Float, edge: PredictiveBackEdge): PredictiveBackPreview {
        if (edge == PredictiveBackEdge.NONE || !progress.isFinite()) return PredictiveBackPreview.Idle
        return PredictiveBackPreview(true, progress.coerceIn(0f, 1f), edge)
    }
}
