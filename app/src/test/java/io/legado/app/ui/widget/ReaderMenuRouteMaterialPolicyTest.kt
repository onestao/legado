package io.legado.app.ui.widget

import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuRouteMaterialPolicyTest {
    @Test fun realRouteAllowsEitherRailAndRejectsNoMaterialOrNoProof() {
        val scope=ReaderMenuDirectionalMotion.Companion::routeMaterialScope
        assertTrue(scope(true,true,false,true,true,false))
        assertTrue(scope(true,true,false,true,false,true))
        assertTrue(scope(true,true,false,true,true,true))
        assertFalse(scope(true,true,false,true,false,false))
        assertFalse(scope(false,true,false,true,true,false))
        assertFalse(scope(true,false,false,true,false,true))
        assertFalse(scope(true,true,true,true,true,true))
        assertFalse(scope(true,true,false,false,false,true))
    }
    @Test fun allocationMustMatchExactRequestedSet() {
        val check=ReaderMenuDirectionalMotion.Companion::requiredMeasuredPlan
        assertTrue(check(false,false,0,0,true,false))
        assertTrue(check(false,true,100,0,true,false))
        assertTrue(check(false,true,0,100,false,true))
        assertTrue(check(false,true,100,100,true,true))
        assertFalse(check(false,true,0,100,true,false))
        assertFalse(check(false,true,100,100,true,false))
        assertFalse(check(false,true,100,0,true,true))
        assertFalse(check(false,false,0,0,false,false))
        assertFalse(check(true,true,100,0,true,false))
    }
    @Test fun eitherRailCanRecoverWithoutInactivePeer() {
        for (slot in Slot.entries) {
            val m=ReaderMenuDirectionalMotion(regularRecovery=true)
            val active=Any()
            val inactive=if(slot==Slot.TOP)Slot.BOTTOM else Slot.TOP
            m.configure(slot==Slot.TOP,slot==Slot.BOTTOM)
            assertTrue(m.register(slot,active,{},{true},{4L},{true}))
            var inactiveRecovered=false
            assertTrue(m.register(inactive,Any(),{},{false},{3L},{inactiveRecovered=true;false}))
            assertTrue(m.allCurrent())
            m.update(.5f)
            assertTrue(m.recoverSettled())
            assertFalse(inactiveRecovered)
            assertTrue(m.allCurrent())
            m.configure(true,true)
            assertFalse(m.allCurrent())
        }
    }
    @Test fun changeOfRequiredSetDuringRecoveryRevokesConfirmation() {
        val m=ReaderMenuDirectionalMotion(regularRecovery=true)
        m.configure(true,false)
        assertTrue(m.register(Slot.TOP,Any(),{},{true},{7L},{m.configure(false,true);true}))
        assertTrue(m.register(Slot.BOTTOM,Any(),{},{true},{7L}))
        assertFalse(m.recoverSettled())
        assertFalse(m.allCurrent())
        assertTrue(m.pairLatched)
    }
    @Test fun singleRailSourceProofRejectsRevisionChange() {
        for(slot in Slot.entries) {
            var revision=10L
            assertEquals(10L,readerMenuPrepareSharedRevision(listOf(slot),{revision},{_,_->true},{_,_->true}))
            assertNull(readerMenuPrepareSharedRevision(listOf(slot),{revision},{_,_->revision++;true},{_,_->true}))
        }
    }
}
