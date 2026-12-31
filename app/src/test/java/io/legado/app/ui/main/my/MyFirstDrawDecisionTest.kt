package io.legado.app.ui.main.my

import org.junit.Assert.*
import org.junit.Test

class MyFirstDrawDecisionTest {
    @Test fun actualReadinessAndBoundedFallbackUseNoInventedFrame() {
        assertEquals(MyFirstDrawDecision.READY, myFirstDrawDecision(true, true, 2))
        assertEquals(MyFirstDrawDecision.DEFER_SPLIT, myFirstDrawDecision(true, false, 2))
        assertEquals(MyFirstDrawDecision.FALLBACK_TO_COMBINED, myFirstDrawDecision(true, false, 1))
        assertEquals(MyFirstDrawDecision.FALLBACK_TO_COMBINED, myFirstDrawDecision(true, false, 0))
        assertEquals(MyFirstDrawDecision.DEFER_COMBINED, myFirstDrawDecision(false, false, 1))
        assertEquals(MyFirstDrawDecision.EXHAUSTED, myFirstDrawDecision(false, false, 0))
        assertEquals(MyFirstDrawDecision.READY, myFirstDrawDecision(false, true, 0))
    }
}
