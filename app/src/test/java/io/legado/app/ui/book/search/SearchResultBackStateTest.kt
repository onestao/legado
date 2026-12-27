package io.legado.app.ui.book.search

import org.junit.Assert.*
import org.junit.Test

class SearchResultBackStateTest {
    private fun SearchResultBackState.isQuiet(
        model: Boolean = true, layout: Boolean = true, focus: Boolean = true,
        ime: Boolean = false, eInk: Boolean = false
    ) = quiet(model,layout,focus,ime,eInk)

    @Test fun onlyRealQuietResultsRootReleasesNativeBack() {
        val s=SearchResultBackState()
        assertFalse(s.isQuiet())
        s.rootReady(true)
        assertTrue(s.isQuiet())
        assertFalse(s.isQuiet(model=false))
        assertFalse(s.isQuiet(layout=false))
        assertFalse(s.isQuiet(focus=false))
        assertFalse(s.isQuiet(ime=true))
        assertFalse(s.isQuiet(eInk=true))
        s.rootReady(false)
        assertFalse(s.isQuiet())
    }

    @Test fun pendingDialogAndRoutePreparationsUseExactTokenIdentity() {
        val s=SearchResultBackState()
        s.rootReady(true)
        val old=Any();val newer=Any()
        s.admitDialog(old);s.admitDialog(newer)
        s.attachDialog(old);s.detachDialog(old)
        assertFalse(s.isQuiet())
        val failed=Any()
        s.admitDialog(failed);s.cancelDialog(Any());s.cancelDialog(failed)
        s.attachDialog(newer)
        s.prepare(old);s.prepare(newer)
        s.detachDialog(newer);s.prepared(old);s.prepared(Any())
        assertFalse(s.isQuiet())
        s.prepared(newer)
        assertTrue(s.isQuiet())
    }

    @Test fun externalHandoffNeedsActualWindowLossAndReturn() {
        val s=SearchResultBackState()
        s.rootReady(true)
        s.navigationStarted()
        s.focusChanged(true)
        assertFalse(s.isQuiet())
        s.focusChanged(false)
        assertFalse(s.isQuiet(focus=false))
        s.focusChanged(true)
        assertTrue(s.isQuiet())
        // Launch while an old dialog already owns focus: a mere
        // focus gain must not release a newly pending external route.
        s.navigationStarted()
        assertFalse(s.isQuiet(focus=false))
        s.focusChanged(true)
        assertFalse(s.isQuiet())
        s.focusChanged(false)
        s.focusChanged(true)
        assertTrue(s.isQuiet())
        s.navigationStarted()
        s.clear()
        assertFalse(s.isQuiet())
    }

    @Test fun conflatedResultsAndEmptyResetNeedLatestActualDelivery() {
        val results=SearchResultBackDelivery<List<String>>()
        val finish=SearchResultBackDelivery<Boolean>()
        val delivered=mutableListOf<SearchResultBackPublication<List<String>>>()
        val finishes=mutableListOf<SearchResultBackPublication<Boolean>>()
        results.publish(listOf("old")) { delivered.add(it) }
        results.publish(emptyList()) { delivered.add(it) }
        results.publish(listOf("new")) { delivered.add(it) }
        finish.publish(true) { finishes.add(it) }
        assertTrue(results.busy)
        assertTrue(finish.busy)
        results.delivered(delivered[0])
        results.delivered(delivered[1])
        assertTrue(results.busy)
        finish.delivered(finishes.single())
        assertFalse(finish.busy)
        assertTrue(results.busy)
        results.delivered(delivered[2])
        assertFalse(results.busy)
        results.publish(emptyList()) { delivered.add(it) }
        results.delivered(delivered[2])
        assertTrue(results.busy)
        results.delivered(delivered[3])
        assertFalse(results.busy)
    }

    @Test fun overlappingSearchAndPaginationJobsCannotReleaseEachOther() {
        val work=SearchResultBackWork()
        assertFalse(work.busy)
        val first=work.admit()
        val second=work.admit()
        assertEquals(2,work.changes.value)
        first();first()
        assertTrue(work.busy)
        assertEquals(1,work.changes.value)
        val third=work.admit()
        second()
        assertTrue(work.busy)
        third();third()
        assertFalse(work.busy)
        assertEquals(0,work.changes.value)
    }
}
