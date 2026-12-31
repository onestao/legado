package io.legado.app.ui.widget.compose

import org.junit.Assert.assertEquals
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
}
