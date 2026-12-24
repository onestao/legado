package io.legado.app.ui.management

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceManagementUiPolicyTest {
    @Test fun expandedRowNeedsItsActualHeightBeforeMoving() {
        val first = SourceManagementUiPolicy.dragStep(0f, 80f, 120f)
        assertEquals(0, first.offset)
        val second = SourceManagementUiPolicy.dragStep(first.remainingPx, 50f, 120f)
        assertEquals(1, second.offset)
        assertEquals(10f, second.remainingPx, 0.001f)
    }

    @Test fun upwardLargeDragKeepsRemainderAndMultipleOffsets() {
        val step = SourceManagementUiPolicy.dragStep(20f, -275f, 100f)
        assertEquals(-2, step.offset)
        assertEquals(-55f, step.remainingPx, 0.001f)
    }

    @Test fun invalidMeasurementDoesNotMove() {
        assertEquals(0, SourceManagementUiPolicy.dragStep(0f, 20f, 0f).offset)
        assertEquals(0, SourceManagementUiPolicy.dragStep(0f, Float.NaN, 100f).offset)
    }
}
