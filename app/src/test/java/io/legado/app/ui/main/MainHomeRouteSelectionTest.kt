package io.legado.app.ui.main

import org.junit.Assert.*
import org.junit.Test

class MainHomeRouteSelectionTest {
    @Test fun logicalSelectionSurvivesCatalogueReorder() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(0, 1, 2, 3, 4))
        assertEquals(2, owner.select(2))
        assertEquals(0, owner.replaceRoutes(listOf(2, 4, 0, 3, 1)))
        assertEquals(2, owner.selectedRouteId)
        assertEquals(0, owner.position)
    }

    @Test fun hiddenSelectionFallsBackToRealBookshelfNotOldCursor() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(3, 0, 2, 4))
        assertEquals(0, owner.select(3))
        assertEquals(1, owner.replaceRoutes(listOf(4, 0, 2)))
        assertEquals(0, owner.selectedRouteId)
        assertNull(owner.select(3))
        assertEquals(1, owner.position)
    }

    @Test fun physicalPagerDispatchCannotOverrideDuringRestoreOrRebuild() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(0, 4, 1, 2))
        owner.select(4)
        owner.replaceRoutes(listOf(2, 0, 4, 1))
        owner.project {
            assertTrue(owner.isProjecting)
            assertFalse(owner.acceptPagerSelection(0, 0))
            owner.project { assertFalse(owner.acceptPagerSelection(1, 1)) }
            assertTrue(owner.isProjecting)
            assertFalse(owner.acceptPagerSelection(2, 2))
        }
        assertFalse(owner.isProjecting)
        assertEquals(4, owner.selectedRouteId)
        assertEquals(2, owner.position)
    }

    @Test fun actualPagerGestureCommitsOnlyCurrentPhysicalPosition() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(0, 1, 2, 4))
        assertFalse(owner.acceptPagerSelection(1, 0))
        assertFalse(owner.acceptPagerSelection(99, 99))
        assertEquals(0, owner.selectedRouteId)
        assertTrue(owner.acceptPagerSelection(2, 2))
        assertEquals(2, owner.selectedRouteId)
    }

    @Test fun projectionFinallyRestoresAdmissionAfterException() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(0, 4))
        try {
            owner.project { error("actual adapter failure") }
            fail("Projection failure was swallowed")
        } catch (_: IllegalStateException) { }
        assertFalse(owner.isProjecting)
        assertTrue(owner.acceptPagerSelection(1, 1))
        assertEquals(4, owner.selectedRouteId)
    }

    @Test fun invalidCatalogueCannotMutateCommittedRoutes() {
        val owner = MainHomeRouteSelection(0)
        owner.replaceRoutes(listOf(0, 4))
        owner.select(4)
        for (invalid in listOf(emptyList(), listOf(0, 0))) {
            try {
                owner.replaceRoutes(invalid)
                fail("Invalid catalogue accepted")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(listOf(0, 4), owner.routes)
        assertEquals(4, owner.selectedRouteId)
    }
}
