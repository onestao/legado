package io.legado.app.ui.widget.compose

import org.junit.Assert.*
import org.junit.Test

class PredictiveBackGestureSessionTest {
    @Test fun nativeProgressMayReverseAndNeverCommitsBeforeTerminalPress() {
        val session = PredictiveBackGestureSession()
        session.started("detail", true, true, 0f, PredictiveBackEdge.LEFT)
        session.progressed("detail", true, true, .8f, PredictiveBackEdge.LEFT)
        assertEquals(PredictiveBackPreview(true, .8f, PredictiveBackEdge.LEFT), session.preview)
        session.progressed("detail", true, true, .2f, PredictiveBackEdge.LEFT)
        assertEquals(.2f, session.preview.progress, 0f)
        assertTrue(session.pressed("detail", true))
        assertEquals(PredictiveBackPreview.Idle, session.preview)
    }

    @Test fun cancellationAndLifecycleInvalidationNeverNavigate() {
        val session = PredictiveBackGestureSession()
        session.started("detail", true, true, .7f, PredictiveBackEdge.RIGHT)
        session.cancelled()
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        session.started("detail", true, true, .5f, PredictiveBackEdge.RIGHT)
        session.invalidate()
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        assertFalse(session.pressed("detail", true))
        assertTrue(session.pressed("detail", true)) // a separate button event
    }

    @Test fun routeReplacementOrTemporaryDisableCannotCommitNewOwner() {
        val session = PredictiveBackGestureSession()
        session.started("old", true, true, .3f, PredictiveBackEdge.LEFT)
        session.updateTarget("new", true, true)
        session.progressed("new", true, true, .8f, PredictiveBackEdge.LEFT)
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        assertFalse(session.pressed("new", true))
        session.started("new", true, true, .1f, PredictiveBackEdge.RIGHT)
        session.updateTarget("new", false, true)
        session.updateTarget("new", true, true)
        assertFalse(session.pressed("new", true))
        session.started("new", true, true, .4f, PredictiveBackEdge.RIGHT)
        assertTrue(session.pressed("new", true))
    }

    @Test fun reducedMotionKeepsTerminalSemanticsWithoutVisualProgress() {
        val session = PredictiveBackGestureSession()
        session.started("detail", true, false, .3f, PredictiveBackEdge.LEFT)
        session.progressed("detail", true, false, .9f, PredictiveBackEdge.LEFT)
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        assertTrue(session.pressed("detail", true))
        session.started("detail", true, true, .1f, PredictiveBackEdge.RIGHT)
        session.updateTarget("detail", true, false)
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        assertTrue(session.pressed("detail", true))
    }

    @Test fun malformedProgressAndUnknownEdgeCannotCreateUnsafeVisualState() {
        val session = PredictiveBackGestureSession()
        session.started("detail", true, true, Float.NaN, PredictiveBackEdge.LEFT)
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        session.progressed("detail", true, true, 2f, PredictiveBackEdge.LEFT)
        assertEquals(1f, session.preview.progress, 0f)
        session.progressed("detail", true, true, -2f, PredictiveBackEdge.LEFT)
        assertEquals(0f, session.preview.progress, 0f)
        session.progressed("detail", true, true, .6f, PredictiveBackEdge.RIGHT)
        assertEquals(PredictiveBackEdge.LEFT, session.preview.edge)
        session.cancelled()
        session.started("detail", true, true, .8f, PredictiveBackEdge.NONE)
        assertEquals(PredictiveBackPreview.Idle, session.preview)
        assertTrue(session.pressed("detail", true))
    }

    @Test fun legacyButtonPressAndDisabledFallthroughRemainIndependent() {
        val session = PredictiveBackGestureSession()
        assertFalse(session.pressed("detail", false))
        assertTrue(session.pressed("detail", true))
        assertTrue(session.pressed("detail", true))
        assertEquals(PredictiveBackPreview.Idle, session.preview)
    }
}
