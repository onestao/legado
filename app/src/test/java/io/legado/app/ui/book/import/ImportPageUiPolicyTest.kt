package io.legado.app.ui.book.import

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportPageUiPolicyTest {
    @Test fun foldersAndImportedBooksCannotBePresentedAsBatchSelection() {
        assertEquals(ImportFileRowState.DIRECTORY, ImportPageUiPolicy.rowState(true, false, true))
        assertEquals(ImportFileRowState.IMPORTED, ImportPageUiPolicy.rowState(false, true, true))
        assertEquals(ImportFileRowState.SELECTED, ImportPageUiPolicy.rowState(false, false, true))
        assertEquals(ImportFileRowState.AVAILABLE, ImportPageUiPolicy.rowState(false, false, false))
    }
}
