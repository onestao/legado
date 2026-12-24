package io.legado.app.ui.management

/** Presentation-only drag accumulator; row order and database writes remain with the Activity. */
internal object SourceManagementUiPolicy {
    data class DragStep(val offset: Int, val remainingPx: Float)

    fun dragStep(previousPx: Float, deltaPx: Float, rowHeightPx: Float): DragStep {
        val total = previousPx + deltaPx
        if (!total.isFinite() || !rowHeightPx.isFinite() || rowHeightPx <= 0f) return DragStep(0, 0f)
        val offset = (total / rowHeightPx).toInt()
        return DragStep(offset, total - offset * rowHeightPx)
    }
}
