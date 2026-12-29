package io.legado.app.ui.rss.article

import org.junit.Assert.*
import org.junit.Test

class RssSortBackStateTest {
    private val root = RssSortRequest("source", "{categories}", null, false)
    private val search = root.search("test")
    private val a = "A" to "a"
    private val b = "B" to "b"

    private fun back(r: RssSortRequest = search, modal: Boolean = false,
                     overflow: Boolean = false, ime: Boolean = false,
                     draft: Boolean = false, operation: Boolean = false,
                     preparation: Boolean = false) =
        rssSortBackAction(r, modal, overflow, ime, draft, operation, preparation)

    @Test fun quietNonPureSearchClearsRatherThanExits() {
        assertEquals(RssSortBackAction.CLEAR_SEARCH, back())
        assertEquals(root, search.clearSearch())
        assertEquals(RssSortBackAction.FINISH, back(root))
    }

    @Test fun pureSearchNeverClearsToCategories() {
        assertEquals(RssSortBackAction.FINISH, back(search.copy(pure = true)))
        assertEquals(RssSortBackAction.FINISH, back(root.copy(pure = true)))
        assertNull(rssSortReturnRoute(search.copy(pure = true), null, RssSortSelection(root, 1, b)))
    }

    @Test fun modalOverflowImeDraftAndOperationPrecedeSearch() {
        assertEquals(RssSortBackAction.CLOSE_MODAL, back(modal = true, overflow = true, ime = true, draft = true, operation = true))
        assertEquals(RssSortBackAction.CLOSE_OVERFLOW, back(overflow = true, ime = true))
        assertEquals(RssSortBackAction.HIDE_IME, back(ime = true, draft = true))
        assertEquals(RssSortBackAction.DISCARD_DRAFT, back(draft = true, operation = true))
        assertEquals(RssSortBackAction.WAIT_OPERATION, back(operation = true, preparation = true))
        assertEquals(RssSortBackAction.CANCEL_PREPARATION, back(preparation = true))
    }

    @Test fun pureSearchAlsoHonorsDraftAndIme() {
        val pure = search.copy(pure = true)
        assertEquals(RssSortBackAction.HIDE_IME, back(pure, ime = true, draft = true))
        assertEquals(RssSortBackAction.DISCARD_DRAFT, back(pure, draft = true))
        assertEquals(RssSortBackAction.FINISH, back(pure))
    }

    @Test fun selectedCategoryRetainedAcrossMultipleLocalSearches() {
        val selected = RssSortSelection(root, 1, b)
        val captured = rssSortReturnRoute(root, selected, null)
        assertEquals(selected, captured)
        assertEquals(selected, rssSortReturnRoute(search, RssSortSelection(search, 0, a), captured))
        assertEquals(1, rssSortRouteIndex(root, listOf(a, b), captured))
        assertEquals(0, rssSortRouteIndex(root, listOf(b, a), captured))
    }

    @Test fun differentSourceOrExplicitSortCannotInheritSelection() {
        val selected = RssSortSelection(root, 1, b)
        assertNull(rssSortReturnRoute(search.copy(source = "other"), null, selected))
        assertNull(rssSortReturnRoute(search.copy(sort = "other"), null, selected))
        assertEquals(0, rssSortRouteIndex(root.copy(source = "other"), listOf(a, b), selected))
        assertEquals(0, rssSortRouteIndex(root.copy(sort = "other"), listOf(a, b), selected))
    }

    @Test fun duplicateRouteRetainsExactIndexAndMissingRouteStartsSafely() {
        assertEquals(2, rssSortRouteIndex(root, listOf(a, b, a), RssSortSelection(root, 2, a)))
        assertEquals(0, rssSortRouteIndex(root, listOf(a), RssSortSelection(root, 1, b)))
        assertEquals(0, rssSortRouteIndex(root, emptyList(), RssSortSelection(root, 1, b)))
        assertEquals(1, rssSortRouteIndex(root, listOf(a, b), RssSortSelection(root, 99, null)))
    }

    @Test fun generationRejectsOutOfOrderResultAndAbaRequest() {
        val epoch = RssSortEpoch()
        val first = epoch.next()
        val second = epoch.next()
        val third = epoch.next()
        assertFalse(epoch.owns(first))
        assertFalse(epoch.owns(second))
        assertTrue(epoch.owns(third))
        epoch.next()
        assertFalse(epoch.owns(third))
    }

    @Test fun externalAndLocalRequestHaveDifferentRetentionRules() {
        val external = RssSortRequest(root.source, null, "new", false)
        val local = root.search("new")
        assertNull(external.sort)
        assertEquals(root.sort, local.sort)
        assertNotEquals(external, local)
    }
}
