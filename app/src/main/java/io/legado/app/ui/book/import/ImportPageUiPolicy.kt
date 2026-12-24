package io.legado.app.ui.book.import

/** Display state only; the original adapters retain all selection and navigation ownership. */
internal enum class ImportFileRowState { DIRECTORY, IMPORTED, SELECTED, AVAILABLE }

internal object ImportPageUiPolicy {
    fun rowState(directory: Boolean, onBookshelf: Boolean, selected: Boolean): ImportFileRowState = when {
        directory -> ImportFileRowState.DIRECTORY
        onBookshelf -> ImportFileRowState.IMPORTED
        selected -> ImportFileRowState.SELECTED
        else -> ImportFileRowState.AVAILABLE
    }
}
