package io.legado.app.ui.widget.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class RouteHeaderPlacementTest {
    private val always = RouteHeaderPlacement.ALWAYS
    private val optional = RouteHeaderPlacement.IF_ROOM

    @Test fun aboutAlwaysInOriginalOrderEvenWhenNarrow() {
        assertEquals(RouteHeaderLayout(listOf(0, 1), emptyList()), routeHeaderLayout(listOf(always, always), 0))
    }

    @Test fun saveInlineWhenRoomElseOneOverflow() {
        assertEquals(RouteHeaderLayout(listOf(0), emptyList()), routeHeaderLayout(listOf(optional), 1))
        assertEquals(RouteHeaderLayout(emptyList(), listOf(0)), routeHeaderLayout(listOf(optional), 0))
    }

    @Test fun reserveOverflowWithoutDemotingAlways() {
        assertEquals(RouteHeaderLayout(listOf(1, 3), listOf(0, 2)), routeHeaderLayout(listOf(optional, always, optional, always), 3))
    }

    @Test fun preserveOrderingAndEachActionExactlyOnce() {
        val input = listOf(optional, always, optional, optional)
        for (slots in 0..6) {
            val actual = routeHeaderLayout(input, slots)
            assertEquals(input.indices.toList(), (actual.inline + actual.overflow).sorted())
            assertEquals(actual.inline.sorted(), actual.inline)
            assertEquals(actual.overflow.sorted(), actual.overflow)
            check(1 in actual.inline)
        }
    }

    @Test fun measuredTextAlwaysReservesExactWidthAndOptionalGoesOverflow() {
        val items = listOf(RouteHeaderMeasure(always, 132), RouteHeaderMeasure(optional, 48))
        assertEquals(RouteHeaderLayout(listOf(0, 1), emptyList()), routeHeaderMeasuredLayout(items, 180, 48))
        assertEquals(RouteHeaderLayout(listOf(0), listOf(1)), routeHeaderMeasuredLayout(items, 179, 48))
    }

    @Test fun hiddenActionsDoNotConsumeSpaceAndNeverRemainsOverflow() {
        val items = listOf(RouteHeaderMeasure(always, 48, false), RouteHeaderMeasure(optional, 48),
            RouteHeaderMeasure(RouteHeaderPlacement.NEVER, 48))
        assertEquals(RouteHeaderLayout(listOf(1), listOf(2)), routeHeaderMeasuredLayout(items, 96, 48))
        assertEquals(RouteHeaderLayout(emptyList(), listOf(1, 2)), routeHeaderMeasuredLayout(items, 95, 48))
    }

    @Test fun measuredAlwaysPreservesLargeFontWidthEvenBelowCapacity() {
        val items = listOf(RouteHeaderMeasure(always, 420), RouteHeaderMeasure(always, 48))
        assertEquals(RouteHeaderLayout(listOf(0, 1), emptyList()), routeHeaderMeasuredLayout(items, 10, 48))
    }

    @Test fun importParentAndRefreshStayInlineNeverItemsOnlyOverflow() {
        val source = listOf(always, always, RouteHeaderPlacement.NEVER, RouteHeaderPlacement.NEVER)
        for (slots in 0..7) {
            assertEquals(RouteHeaderLayout(listOf(0, 1), listOf(2, 3)), routeHeaderLayout(source, slots))
        }
    }

    @Test fun parentOpensButNeverDispatchesAndOnlyExactLeafCanDispatch() {
        val parent = true to 100
        val name = true to 101
        val size = true to 102
        val time = true to 103
        val items = mapOf(parent to RouteHeaderActionState(true, true, mapOf(
            name to RouteHeaderActionState(true, true),
            size to RouteHeaderActionState(false, true),
            time to RouteHeaderActionState(true, false)
        )))
        val roots = setOf(parent)
        assertTrue(routeHeaderActionAt(true, roots, items, parent) != null)
        assertFalse(routeHeaderCanDispatch(true, roots, items, parent))
        assertTrue(routeHeaderCanDispatch(true, roots, items, parent, name))
        assertFalse(routeHeaderCanDispatch(true, roots, items, parent, size))
        assertFalse(routeHeaderCanDispatch(true, roots, items, parent, time))
        assertFalse(routeHeaderCanDispatch(true, roots, items, parent, true to 999))
    }

    @Test fun staleOwnerOrPlacementAndDisabledParentRejectLeaf() {
        val parent = true to 100
        val child = true to 101
        val state = RouteHeaderActionState(true, true, mapOf(child to RouteHeaderActionState(true, true)))
        val items = mapOf(parent to state)
        val roots = setOf(parent)
        assertNull(routeHeaderActionAt(false, roots, items, parent, child))
        assertNull(routeHeaderActionAt(true, emptySet(), items, parent, child))
        assertFalse(routeHeaderCanDispatch(true, roots, mapOf(parent to state.copy(enabled = false)), parent, child))
        assertFalse(routeHeaderCanDispatch(true, roots, mapOf(parent to state.copy(visible = false)), parent, child))
        assertTrue(routeHeaderCanDispatch(true, roots, items, parent, child))
    }

    @Test fun identityNamespacesAndSiblingScopeAreStable() {
        assertEquals(listOf(false to 0, true to 0, true to 42), routeHeaderKeys(listOf(null, 0, 42)))
        assertEquals(listOf(true to 42, true to 0), routeHeaderKeys(listOf(42, 0)))
        val parentA = true to 10
        val parentB = true to 20
        val child = true to 30
        val map = mapOf(parentA to RouteHeaderActionState(true, true, mapOf(child to RouteHeaderActionState(true, false))),
            parentB to RouteHeaderActionState(true, true, mapOf(child to RouteHeaderActionState(true, true))))
        assertFalse(routeHeaderCanDispatch(true, setOf(parentA, parentB), map, parentA, child))
        assertTrue(routeHeaderCanDispatch(true, setOf(parentA, parentB), map, parentB, child))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateExplicitSiblingIdsAreRejected() {
        routeHeaderKeys(listOf(3, 3))
    }

    @Test fun overflowOpeningRequiresCurrentActiveOwnerAndActualOverflow() {
        for (active in listOf(false, true)) {
            for (hasOverflow in listOf(false, true)) {
                for (popupOpen in listOf(false, true)) {
                    for (current in listOf(false, true)) {
                        assertEquals(active && hasOverflow && !popupOpen && current,
                            routeHeaderCanFinishOverflowOpening(active, hasOverflow, popupOpen, current))
                    }
                }
            }
        }
    }

    @Test fun preparedLoginVisibilityRecomputesPlacementBeforeOverflowDispatch() {
        val actions = listOf(
            RouteHeaderMeasure(always, 48),
            RouteHeaderMeasure(always, 48),
            RouteHeaderMeasure(always, 48),
            RouteHeaderMeasure(RouteHeaderPlacement.NEVER, 48, false),
            RouteHeaderMeasure(RouteHeaderPlacement.NEVER, 48),
        )
        val closed = routeHeaderMeasuredLayout(actions, 144, 48)
        val opened = routeHeaderMeasuredLayout(actions.mapIndexed { i, a ->
            if (i == 3) a.copy(visible = true) else a
        }, 144, 48)
        assertEquals(listOf(4), closed.overflow)
        assertEquals(listOf(3, 4), opened.overflow)
        assertEquals(listOf(0, 1, 2), opened.inline)
        assertFalse(routeHeaderCanFinishOverflowOpening(true, true, false, false))
        assertTrue(routeHeaderCanFinishOverflowOpening(true, true, false, true))
    }

}
