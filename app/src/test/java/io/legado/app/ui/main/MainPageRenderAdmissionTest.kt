package io.legado.app.ui.main

import org.junit.Assert.*
import org.junit.Test

class MainPageRenderAdmissionTest {
    @Test fun geometryOverlapIsPositiveAreaNotJustTouching() {
        val viewport = MainPageViewportRect(0, 0, 1080, 1920)
        val adjacent = MainPageViewportRect(1080, 0, 2160, 1920)
        assertFalse(viewport.intersect(adjacent).hasArea)
        val incoming = MainPageViewportRect(1079, 0, 2159, 1920)
        assertEquals(MainPageViewportRect(1079, 0, 1080, 1920), viewport.intersect(incoming))
        assertTrue(viewport.intersect(incoming).hasArea)
        assertFalse(viewport.intersect(MainPageViewportRect(0, -100, 1080, 0)).hasArea)
    }

    @Test fun bothPagesPaintDuringOverlapButOnlySettledSelectedOwnsInteraction() {
        val owner = MainPageRenderAdmission()
        val first = requireNotNull(owner.next(null, true, true))
        val outgoing = requireNotNull(owner.next(first, true, false))
        val incoming = requireNotNull(owner.next(null, true, false))
        assertEquals(first.generation, outgoing.generation)
        assertNotEquals(first.interactionGeneration, outgoing.interactionGeneration)
        assertNotEquals(first.generation, incoming.generation)
        assertFalse(outgoing.interactive)
        assertFalse(incoming.interactive)
        val selected = requireNotNull(owner.next(incoming, true, true))
        assertTrue(selected.interactive)
        assertEquals(incoming.generation, selected.generation)
        assertNotEquals(incoming.interactionGeneration, selected.interactionGeneration)
        assertNull(owner.next(outgoing, false, false))
    }

    @Test fun leaveReenterGetsFreshRenderReceiptAndCancellationGetsFreshInteraction() {
        val owner = MainPageRenderAdmission()
        val first = requireNotNull(owner.next(null, true, true))
        val disabled = requireNotNull(owner.next(first, true, false))
        val cancelled = requireNotNull(owner.next(disabled, true, true))
        assertEquals(first.generation, cancelled.generation)
        assertNotEquals(first.interactionGeneration, cancelled.interactionGeneration)
        assertSame(cancelled, owner.next(cancelled, true, true))
        assertNull(owner.next(cancelled, false, true))
        val reentered = requireNotNull(owner.next(null, true, true))
        assertNotEquals(cancelled.generation, reentered.generation)
        assertNotEquals(cancelled.interactionGeneration, reentered.interactionGeneration)
    }

    @Test fun differentOwnerCannotBorrowCoincidentGeneration() {
        val previous = MainPageRenderAdmission()
        val current = MainPageRenderAdmission()
        val stale = requireNotNull(previous.next(null, true, true))
        val fresh = requireNotNull(current.next(null, true, true))
        assertEquals(stale.generation, fresh.generation)
        assertFalse(current.isSameRender(stale, fresh))
        assertTrue(current.isSameRender(fresh, fresh))
    }

    @Test fun hiddenCannotAcquireInteractiveReceipt() {
        val owner = MainPageRenderAdmission()
        assertNull(owner.next(null, false, true))
        assertNull(owner.next(null, false, false))
    }
}
