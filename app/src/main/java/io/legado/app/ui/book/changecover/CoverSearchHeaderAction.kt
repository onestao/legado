package io.legado.app.ui.book.changecover

/** State from actual legacy toolbar observer; renderer maps each to original resources. */
internal enum class CoverSearchHeaderAction { Initial, Stop, Refresh, Resume }

internal fun coverSearchHeaderAction(
    state: Int?,
    previous: CoverSearchHeaderAction,
): CoverSearchHeaderAction = when (state) {
    1 -> CoverSearchHeaderAction.Stop
    0 -> CoverSearchHeaderAction.Refresh
    2 -> CoverSearchHeaderAction.Resume
    else -> previous
}
