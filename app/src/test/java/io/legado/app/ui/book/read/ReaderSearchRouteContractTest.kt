package io.legado.app.ui.book.read

import androidx.compose.ui.unit.IntSize
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import org.junit.Assert.*
import org.junit.Test

class ReaderSearchRouteContractTest {
    @Test fun hiddenCommitThenFocusReturnDuringSlideStartsExactlyOneSettledEpisode() {
        val admission=ReaderSearchMaterialAdmission()
        admission.commit(8)
        assertNull(admission.pending(false,true))
        admission.open(42)
        admission.hostChanged(false)
        assertNull(admission.pending(true,true))
        admission.hostChanged(true)
        assertNull(admission.pending(true,false))
        val ticket=checkNotNull(admission.pending(true,true))
        assertEquals(8L,ticket.selection)
        assertEquals(42L,ticket.presentation)
        assertTrue(admission.spend(ticket))
        assertTrue(admission.current(ticket))
        assertNull(admission.pending(true,true))
        assertFalse(admission.spend(ticket))
        // Redundant resumed/focus notification cannot restart.
        assertFalse(admission.hostChanged(true))
        assertNull(admission.pending(true,true))
    }
    @Test fun closeReopenAndNewSelectionRejectEveryOldTicket() {
        val admission=ReaderSearchMaterialAdmission()
        admission.hostChanged(true);admission.open(1);admission.commit(1)
        val old=checkNotNull(admission.pending(true,true))
        admission.spend(old)
        admission.close()
        assertFalse(admission.current(old))
        assertNull(admission.pending(false,true))
        admission.open(1) // reversed close, same outer composition identity
        val reopened=checkNotNull(admission.pending(true,true))
        assertFalse(admission.current(old))
        assertTrue(admission.current(reopened))
        admission.revokeSelection();admission.commit(2)
        assertFalse(admission.current(reopened))
        val next=checkNotNull(admission.pending(true,true))
        assertEquals(2L,next.selection)
        admission.detach()
        assertFalse(admission.current(next))
        assertNull(admission.pending(true,true))
    }
    @Test fun alreadyAdmittedInitialNativeSessionIsNotReacquiredAtSettle() {
        val admission=ReaderSearchMaterialAdmission()
        admission.hostChanged(true);admission.commit(9);admission.open(4)
        val initial=checkNotNull(admission.pending(true,true))
        assertTrue(admission.spend(initial))
        assertNull(admission.pending(true,false))
        assertNull(admission.pending(true,true))
        assertTrue(admission.current(initial))
        assertFalse(admission.commit(9))
        assertNull(admission.pending(true,true))
    }
    @Test fun actualHostLossCancelsOldAttemptAndOnlyOneNewEpisodeCanStart() {
        val admission=ReaderSearchMaterialAdmission()
        admission.hostChanged(true);admission.open(1);admission.commit(7)
        val old=checkNotNull(admission.pending(true,true))
        assertTrue(admission.spend(old))
        assertTrue(admission.hostChanged(false))
        assertFalse(admission.current(old))
        assertNull(admission.pending(true,true))
        admission.hostChanged(true)
        val fresh=checkNotNull(admission.pending(true,true))
        assertTrue(admission.spend(fresh))
        assertFalse(admission.current(old))
        assertNull(admission.pending(true,true))
    }
    @Test fun onlyNewestSearchRequestMayCommitEvenForSameResult() {
        val s=ReaderSearchNavigationState<String,Any>()
        val a=s.begin("first")
        val old=Any()
        val b=s.begin("first")
        assertFalse(s.commit(a,old));assertNull(s.committed)
        val fresh=Any()
        assertTrue(s.commit(b,fresh));assertSame(fresh,s.committed)
        s.revoke()
        assertFalse(s.commit(b,fresh));assertNull(s.committed)
    }
    @Test fun trueBottomOnlyDoesNotFabricateTopGeometry() {
        val strength=UiGlassBlurStrength.entries.first{it!=UiGlassBlurStrength.OFF}
        val bottom=IntSize(320,200)
        val ordinary=ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,bottom,UiGlassBlurStrength.OFF,strength)
        assertEquals(ReaderMenuGlassReason.NOT_MEASURED,ordinary.reason)
        val search=ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,bottom,UiGlassBlurStrength.OFF,strength,
            requireBothGeometry=false)
        assertEquals(0,search.topPixels)
        // The selected strength can have no usable allocation; use a
        // supported capture budget for the positive allocation assertion.
        val supported=UiGlassBlurStrength.entries.maxBy{it.capturePixels}
        val valid=ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,bottom,UiGlassBlurStrength.OFF,supported,
            requireBothGeometry=false)
        assertEquals(0,valid.topPixels);assertTrue(valid.bottomPixels>0)
        val missing=ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,IntSize.Zero,UiGlassBlurStrength.OFF,supported,
            requireBothGeometry=false)
        assertEquals(ReaderMenuGlassReason.NOT_MEASURED,missing.reason)
    }
    @Test fun releaseReaderMotionRequiresSharedRouteAndRejectsDebugFixtures() {
        val allowed=ReaderMenuDirectionalMotion.Companion::rendererBindingAllowed
        assertTrue(allowed(false,true,true,false,false))
        assertFalse(allowed(false,true,false,false,false))
        assertFalse(allowed(false,true,true,true,false))
        assertFalse(allowed(false,true,true,false,true))
        assertTrue(allowed(true,true,false,false,false))
        assertFalse(allowed(true,true,false,true,false))
        assertTrue(allowed(false,false,false,false,false))
    }
}
