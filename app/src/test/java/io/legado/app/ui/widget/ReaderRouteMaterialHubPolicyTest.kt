package io.legado.app.ui.widget

import org.junit.Assert.*
import org.junit.Test
import io.legado.app.ui.widget.ReaderRouteMaterialRegion.*

class ReaderRouteMaterialHubPolicyTest {
    @Test fun oneRouteLedgerRejectsIndependentOvercommitAndKeepsPeer() {
        val budget=ReaderRouteCaptureBudget<Any>()
        val menu=Any();val pill=Any();val popover=Any()
        assertTrue(budget.replace(menu,mapOf(TOP to ReaderRouteCaptureCharge(400_000,1_600_000),BOTTOM to ReaderRouteCaptureCharge(600_000,1_600_000))))
        assertTrue(budget.replace(pill,mapOf(CAPSULE to ReaderRouteCaptureCharge(400_000,1_600_000))))
        assertFalse(budget.replace(popover,mapOf(POPOVER to ReaderRouteCaptureCharge(300_000,1_600_000))))
        assertEquals(1_400_000L,budget.totalPixels)
        assertTrue(budget.plan(popover).isEmpty())
        assertTrue(budget.replace(menu,emptyMap()))
        assertEquals(400_000L,budget.totalPixels)
        assertTrue(budget.replace(popover,mapOf(POPOVER to ReaderRouteCaptureCharge(300_000,1_600_000))))
        assertEquals(700_000L,budget.totalPixels)
        assertTrue(budget.replace(pill,emptyMap()))
        assertEquals(300_000L,budget.totalPixels)
        assertTrue(budget.replace(popover,emptyMap()))
        assertEquals(0L,budget.totalPixels)
    }
    @Test fun lowStrengthTwoConsumersAndConservativeMixedCeiling() {
        val budget=ReaderRouteCaptureBudget<Int>()
        assertTrue(budget.replace(1,mapOf(CAPSULE to ReaderRouteCaptureCharge(300_000,800_000))))
        assertTrue(budget.replace(2,mapOf(POPOVER to ReaderRouteCaptureCharge(300_000,800_000))))
        assertFalse(budget.replace(3,mapOf(TOP to ReaderRouteCaptureCharge(300_000,1_600_000))))
        assertEquals(800_000,budget.cap)
        assertEquals(600_000L,budget.totalPixels)
        assertTrue(budget.replace(1,emptyMap()))
        assertTrue(budget.replace(3,mapOf(TOP to ReaderRouteCaptureCharge(300_000,1_600_000))))
        assertTrue(budget.replace(2,emptyMap()))
        assertEquals(1_600_000,budget.cap)
        assertEquals(300_000L,budget.totalPixels)
    }
    @Test fun allocationGenerationAdvancesOnlyWhenActualReservationChanges() {
        val budget=ReaderRouteCaptureBudget<String>()
        val full=mapOf(CAPSULE to ReaderRouteCaptureCharge(800_000,800_000))
        val small=mapOf(POPOVER to ReaderRouteCaptureCharge(100_000,800_000))
        assertTrue(budget.replace("capsule",full))
        val occupied=budget.generation
        assertTrue(budget.replace("capsule",full))
        assertFalse(budget.replace("denied",small))
        assertFalse(budget.replace("denied",small))
        assertEquals(occupied,budget.generation)
        assertTrue(budget.replace("capsule",emptyMap()))
        assertEquals(occupied+1,budget.generation)
        assertTrue(budget.replace("denied",small))
        assertEquals(occupied+2,budget.generation)
    }
    @Test fun fixtureModeIsExclusiveAndCannotChangeMidRoute() {
        var calls=0
        val release=ReaderRouteFixtureDecision()
        assertFalse(release.choose(false){calls++;true})
        assertEquals(0,calls)
        assertFalse(release.choose(true){calls++;true})
        val ordinary=ReaderRouteFixtureDecision()
        assertFalse(ordinary.choose(true){false})
        assertFalse(ordinary.choose(true){true})
        val fixture=ReaderRouteFixtureDecision()
        assertTrue(fixture.choose(true){true})
        assertTrue(fixture.choose(true){false})
    }
    @Test fun invalidOrOversizeAllocationDoesNotRetainOldReservation() {
        val budget=ReaderRouteCaptureBudget<String>()
        assertTrue(budget.replace("pill",mapOf(CAPSULE to ReaderRouteCaptureCharge(80_000,800_000))))
        assertFalse(budget.replace("pill",mapOf(CAPSULE to ReaderRouteCaptureCharge(800_001,800_000))))
        assertEquals(0L,budget.totalPixels)
        assertFalse(budget.replace("pill",mapOf(CAPSULE to ReaderRouteCaptureCharge(-1,800_000))))
        assertFalse(budget.replace("pill",mapOf(CAPSULE to ReaderRouteCaptureCharge(80_000,Int.MAX_VALUE))))
    }
    @Test fun strictActualHostTopologyRejectsWrongSiblingAndRecursiveSource() {
        class Node(val parent:Node?=null)
        val root=Node();val content=Node(root);val menu=Node(root);val capsule=Node(root)
        val menuSurface=Node(Node(menu));val pillSurface=Node(Node(capsule));val sourceChild=Node(content)
        assertTrue(readerRouteOwnsSurface(menu,menuSurface){it.parent})
        assertTrue(readerRouteOwnsSurface(capsule,pillSurface){it.parent})
        assertFalse(readerRouteOwnsSurface(menu,pillSurface){it.parent})
        assertFalse(readerRouteOwnsSurface(menu,sourceChild){it.parent})
        assertFalse(readerRouteOwnsSurface(menu,menu){it.parent})
    }
    @Test fun sharedRevisionGateRejectsMembershipGenerationAba() {
        var generation=0L;val expectedGeneration=generation
        val slots=listOf(CAPSULE,POPOVER)
        val receipt=readerMenuPrepareSharedRevision(slots,{42L.takeIf{generation==expectedGeneration}},
            {slot,_->if(slot==CAPSULE)generation+=2;true},{_,_->true})
        assertNull(receipt)
        assertEquals(42L,readerMenuPrepareSharedRevision(slots,{42L},{_,_->true},{_,_->true}))
    }
}
