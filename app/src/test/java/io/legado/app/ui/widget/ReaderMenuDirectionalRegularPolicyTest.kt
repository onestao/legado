package io.legado.app.ui.widget

import org.junit.Assert.*
import org.junit.Test
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot
import io.legado.app.ui.book.read.ReaderMenuGlassPlan
import io.legado.app.ui.book.read.ReaderMenuGlassReason
import io.legado.app.ui.book.read.ReaderMenuOpeningPhase
import io.legado.app.ui.book.read.readerMenuOpeningDecision

class ReaderMenuDirectionalRegularPolicyTest {
    @Test fun diagnosticOnlyWithExistingEligibilityMotionAndSupportedSdk() {
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,33,false,null,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,true,null,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(false,true,35,true,true,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,false,35,true,true,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,32,true,true,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,true,true,true))
    }
    @Test fun explicitDebugControlAndMovingDoNotAlterReleaseDefault() {
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,true,false,false))
        assertTrue(ReaderMenuDirectionalMotion.enabled(true,true,35,true,true,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,false,false,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,false,true,false))
        assertFalse(ReaderMenuDirectionalMotion.enabled(true,true,35,false,null,true))
    }
    @Test fun holdIsBoundedByBothAttemptsAndMonotonicElapsedTime() {
        val b=ReaderMenuDirectionalMotion.RecoveryBudget()
        assertTrue(b.mayHold(100));assertTrue(b.mayHold(130));assertTrue(b.mayHold(160));assertFalse(b.mayHold(170))
        b.reset();assertTrue(b.mayHold(200));assertFalse(b.mayHold(321));b.reset()
        assertTrue(b.mayHold(500));assertFalse(b.mayHold(499));assertFalse(b.mayHold(-1))
    }
    @Test fun failedRecoveryDisablesWholePairAndRejectsAutomaticRestoration() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        val top=Any();val bottom=Any();val restored=mutableListOf<Slot>();val disabled=mutableListOf<Slot>();var invalidated=0
        m.configure(true,true)
        assertTrue(m.register(Slot.TOP,top,{invalidated++},{true},{1L},{restored+=Slot.TOP;false},{disabled+=Slot.TOP}))
        assertTrue(m.register(Slot.BOTTOM,bottom,{invalidated++},{true},{1L},{restored+=Slot.BOTTOM;true},{disabled+=Slot.BOTTOM}))
        m.update(.4f);assertTrue(m.allCurrent());assertTrue(m.motionProofRequired)
        assertFalse(m.recoverSettled());assertEquals(1f,m.fraction,0f);assertFalse(m.motionProofRequired)
        assertEquals(setOf(Slot.TOP,Slot.BOTTOM),restored.toSet());assertEquals(2,restored.size)
        assertEquals(4,invalidated);assertTrue(m.pairLatched);assertFalse(m.allCurrent())
        assertEquals(setOf(Slot.TOP,Slot.BOTTOM),disabled.toSet());assertEquals(2,disabled.size)
        m.configure(true,true);assertFalse(m.allCurrent())
        assertFalse(m.resetAfterExplicitChange(false));assertFalse(m.resetAfterExplicitChange(true))
        assertEquals(0,m.offset(Slot.TOP,300));assertEquals(0,m.offset(Slot.BOTTOM,400))
        m.unregister(Slot.TOP,top);m.unregister(Slot.BOTTOM,bottom)
        val stale=Any()
        assertTrue(m.register(Slot.TOP,stale,{},{true},{1L},{true},{disabled+=Slot.TOP}))
        assertEquals(3,disabled.size);assertFalse(m.allCurrent());assertFalse(m.resetAfterExplicitChange(true))
        m.unregister(Slot.TOP,stale);assertFalse(m.resetAfterExplicitChange(false))
        assertTrue(m.resetAfterExplicitChange(true));assertFalse(m.pairLatched)
        m.configure(true,true);assertFalse(m.allCurrent()) // new actual recordings still required
    }
    @Test fun successfulPairRecoveryRetainsBothCurrentAndNeverDisablesEither() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        m.configure(true,true)
        assertTrue(m.register(Slot.TOP,Any(),{},{true},{2L},{true},{error("must retain")}))
        assertTrue(m.register(Slot.BOTTOM,Any(),{},{true},{2L},{true},{error("must retain")}))
        m.update(.3f)
        assertTrue(m.recoverSettled());assertFalse(m.pairLatched);assertTrue(m.allCurrent())
        assertEquals(1f,m.fraction,0f);assertFalse(m.motionProofRequired)
    }
    @Test fun normalScopeRejectsUnverifiedTextPathMissingPageSingleRailAndMeasuredSinglePlan() {
        assertTrue(ReaderMenuDirectionalMotion.regularTextScope(true,true,true,true,true))
        assertFalse(ReaderMenuDirectionalMotion.regularTextScope(false,true,true,true,true))
        assertFalse(ReaderMenuDirectionalMotion.regularTextScope(true,false,true,true,true))
        assertFalse(ReaderMenuDirectionalMotion.regularTextScope(true,true,false,true,true))
        assertFalse(ReaderMenuDirectionalMotion.regularTextScope(true,true,true,false,true))
        assertFalse(ReaderMenuDirectionalMotion.regularTextScope(true,true,true,true,false))
        assertTrue(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(false,false,0,0))
        assertTrue(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(false,true,100,200))
        assertFalse(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(false,true,0,200))
        assertFalse(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(false,true,100,0))
        assertFalse(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(false,true,0,0))
        assertFalse(ReaderMenuDirectionalMotion.regularBothMeasuredPlan(true,true,100,200))
    }
    @Test fun failedDisableStillStopsOtherRailAndNeverReportsCurrent() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        var bottomDisabled=false
        m.configure(true,true)
        assertTrue(m.register(Slot.TOP,Any(),{},{true},{1L},{false},{error("synthetic disable failure")}))
        assertTrue(m.register(Slot.BOTTOM,Any(),{},{true},{1L},{true},{bottomDisabled=true}))
        assertFalse(m.recoverSettled());assertTrue(bottomDisabled);assertTrue(m.pairLatched);assertFalse(m.allCurrent())
    }
    @Test fun actualOpaqueCommitDecisionNeverLateRestoresFromReadyCallbacks() {
        val zero=ReaderMenuGlassPlan(reason=ReaderMenuGlassReason.MOTION_RECOVERY)
        assertEquals(ReaderMenuOpeningPhase.SOLID,readerMenuOpeningDecision(ReaderMenuOpeningPhase.COMMIT_SOLID,
            ReaderMenuGlassReason.MOTION_RECOVERY,zero,false,false))
        val late=ReaderMenuGlassPlan(topPixels=100,bottomPixels=200,reason=ReaderMenuGlassReason.ADAPTIVE_BOTH)
        assertEquals(ReaderMenuOpeningPhase.SOLID,readerMenuOpeningDecision(ReaderMenuOpeningPhase.SOLID,
            null,late,true,true))
    }
    @Test fun parkedOwnerRetainsParticipantsWithoutActiveMotion() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        m.configure(true,true)
        var disabled=0
        val top=Any();val bottom=Any()
        assertTrue(m.register(Slot.TOP,top,{},{true},{1L},{true},{disabled++}))
        assertTrue(m.register(Slot.BOTTOM,bottom,{},{true},{1L},{true},{disabled++}))
        assertTrue(m.parkForLegacy());assertTrue(m.allCurrent());assertFalse(m.motionProofRequired)
        assertSame(m,ReaderMenuDirectionalMotion.activeOwner(m,false))
        assertNull(ReaderMenuDirectionalMotion.activeOwner(m,true))
        assertEquals(0,m.offset(Slot.TOP,300));assertEquals(0,disabled)
        assertFalse(m.register(Slot.TOP,Any(),{},{true},{1L}))
    }
    @Test fun faultOnlyAbandonsTopThenAtomicRecoveryAbandonsBoth() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        var top=true;var bottom=true;var bottomDisabled=0
        m.configure(true,true)
        m.register(Slot.TOP,Any(),{},{top},{1L},{top},{top=false})
        m.register(Slot.BOTTOM,Any(),{},{bottom},{1L},{bottom},{bottom=false;bottomDisabled++})
        m.update(.4f)
        assertEquals(ReaderMenuDirectionalMotion.FaultReceipt(false,true),m.injectTopFaultOnce())
        assertNull(m.injectTopFaultOnce())
        assertFalse(m.recoverSettled());assertTrue(m.pairLatched);assertFalse(top);assertFalse(bottom)
        assertEquals(1,bottomDisabled);assertFalse(m.allCurrent())
    }
    @Test fun faultMarkerIsExactAndRetainsAllExistingEvidenceGates() {
        val g=io.legado.app.ui.book.read.ReaderManualOpticsGate
        val b=("LEGADO-R13-MANUAL-V1\nfaults-v1\n"+"a".repeat(48)+"\n").toByteArray()
        val e=io.legado.app.ui.book.read.ReaderManualOpticsGate.Evidence(true,"io.legado.app.tts.test",35,280,true,true,true,true,true,true)
        assertEquals(80,b.size);assertEquals(io.legado.app.ui.book.read.ReaderManualOpticsGate.Mode.FAULT,g.decide(e,b))
        for(no in listOf(e.copy(debug=false),e.copy(offline=false),e.copy(markerSafe=false),e.copy(hashMatches=false),
            e.copy(servicesIdle=false),e.copy(exactBook=false),e.copy(sameUid=false),e.copy(sdk=36)))assertNull(g.decide(no,b))
        assertNull(g.parseMarker(b+byteArrayOf(10)))
    }
    @Test fun prewarmModeRetainsEveryExactPrivateFixtureGate() {
        val g=io.legado.app.ui.book.read.ReaderManualOpticsGate
        val b=("LEGADO-R13-MANUAL-V1\nprewarm-v1\n"+"a".repeat(48)+"\n").toByteArray(Charsets.US_ASCII)
        val e=io.legado.app.ui.book.read.ReaderManualOpticsGate.Evidence(true,"io.legado.app.tts.test",35,280,true,true,true,true,true,true)
        assertEquals(81,b.size)
        assertEquals(io.legado.app.ui.book.read.ReaderManualOpticsGate.Mode.PREWARM,g.decide(e,b))
        val context=("LEGADO-R13-MANUAL-V1\ncontext-v1\n"+"a".repeat(48)+"\n").toByteArray(Charsets.US_ASCII)
        assertEquals(81,context.size)
        assertEquals(io.legado.app.ui.book.read.ReaderManualOpticsGate.Mode.CONTEXT_ONLY,g.decide(e,context))
        for(no in listOf(e.copy(debug=false),e.copy(packageName="io.legado.app"),e.copy(sdk=36),e.copy(density=320),
            e.copy(offline=false),e.copy(markerSafe=false),e.copy(hashMatches=false),
            e.copy(servicesIdle=false),e.copy(exactBook=false),e.copy(sameUid=false))) { assertNull(g.decide(no,b));assertNull(g.decide(no,context)) }
        assertNull(g.parseMarker(b+byteArrayOf(10)))
    }
    @Test fun emptyPlanRecoveryNeverReportsCurrent() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        assertFalse(m.recoverSettled());assertTrue(m.pairLatched);assertEquals(1f,m.fraction,0f);assertFalse(m.motionProofRequired)
    }
    @Test(expected=IllegalStateException::class) fun priorDiagnosticCannotEnterRegularRecovery() {
        ReaderMenuDirectionalMotion().recoverSettled()
    }
}
