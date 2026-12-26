package io.legado.app.ui.main

import io.legado.app.ui.widget.compose.PredictiveBackEdge
import io.legado.app.ui.widget.compose.PredictiveBackGestureSession
import org.junit.Assert.*
import org.junit.Test

class MainSidebarBackVisualTest {
    private fun geometry(offset: Int) = MainSidebarBackGeometry(0, 0, 220, 820, offset)

    @Test fun actualPanelOffsetDeterminesDirectionAndScrimRemainsIndependent() {
        for (closed in listOf(-234, 234)) {
            val visual = MainSidebarBackVisual(3, geometry(closed), 0f, 1f)
            assertEquals(MainSidebarBackFrame(0f, 1f), visual.frame(0f))
            assertEquals(MainSidebarBackFrame(closed * 0.5f, 0.5f), visual.frame(0.5f))
            assertEquals(MainSidebarBackFrame(closed.toFloat(), 0f), visual.frame(1f))
            assertEquals(visual.frame(0f), visual.frame(-9f))
            assertEquals(visual.frame(1f), visual.frame(9f))
            assertEquals(visual.frame(0f), visual.frame(Float.NaN))
        }
    }

    @Test fun unsettledOrInvalidPanelGeometryDoesNotTakeAnimationOwnership() {
        val g = geometry(-234)
        assertTrue(MainSidebarBackVisual.canStart(g, 0f, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g, -2f, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g, 0f, 0.8f))
        assertFalse(MainSidebarBackVisual.canStart(g.copy(width = 0), 0f, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g.copy(height = 0), 0f, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g.copy(closedOffset = 10), 0f, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g, Float.NaN, 1f))
        assertFalse(MainSidebarBackVisual.canStart(g, 0f, Float.NaN))
    }

    @Test fun sharedNativeSessionRejectsReopenedSidebarAndSameNamedReplacementRoute() {
        val session = PredictiveBackGestureSession()
        val opened = MainBackTarget(MainRootBackRoute.SIDEBAR, 0, -100L, 1L)
        val replacement = opened.copy(sidebarEpoch = 3L)
        val quiet = opened.copy(route = MainRootBackRoute.PLATFORM, sidebarEpoch = 2L)
        session.started(opened, true, true, 0f, PredictiveBackEdge.LEFT)
        session.progressed(opened, true, true, 0.7f, PredictiveBackEdge.LEFT)
        session.updateTarget(quiet, false, false)
        session.updateTarget(replacement, true, true)
        assertFalse(session.preview.active)
        assertFalse(session.pressed(replacement, true))
        session.started(replacement, true, true, 0f, PredictiveBackEdge.RIGHT)
        assertTrue(session.pressed(replacement, true))
        session.started(replacement, true, true, 0f, PredictiveBackEdge.RIGHT)
        session.updateTarget(replacement.copy(pageId = 2), true, true)
        assertFalse(session.pressed(replacement.copy(pageId = 2), true))
    }
}
