package io.legado.app.ui.widget

import io.legado.app.ui.book.read.ReaderManualOpticsGate
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuSharedLiveSourcePolicyTest {
    @Test fun bothActualPreparationCallbacksShareOneRevisionAndCurrentProof() {
        val prepared=ArrayList<Pair<Slot,Long>>()
        val current=ArrayList<Pair<Slot,Long>>()
        val slots=listOf(Slot.TOP,Slot.BOTTOM)
        val receipt=readerMenuPrepareSharedRevision(slots,{42L},
            {slot,rev->prepared+=slot to rev;true},{slot,rev->current+=slot to rev;true})
        assertEquals(42L,receipt)
        assertEquals(slots.map{it to 42L},prepared)
        assertEquals(prepared,current)
    }
    @Test fun sourceDamageDuringFirstPreparationNeverStartsSecondStaleCapture() {
        var rev=5L
        val prepared=ArrayList<Slot>()
        val receipt=readerMenuPrepareSharedRevision(listOf(Slot.TOP,Slot.BOTTOM),{rev},
            {slot,_ ->prepared+=slot;rev++;true},{_,_->throw AssertionError("no current proof")})
        assertNull(receipt)
        assertEquals(listOf(Slot.TOP),prepared)
    }
    @Test fun peerFailureOrLateRevisionCannotPublishCoherentReceipt() {
        val slots=listOf(Slot.TOP,Slot.BOTTOM)
        assertNull(readerMenuPrepareSharedRevision(slots,{7L},{_,_->true},{slot,_->slot==Slot.TOP}))
        var rev=7L
        assertNull(readerMenuPrepareSharedRevision(slots,{rev},{_,_->true},{_,_->rev++;true}))
        assertNull(readerMenuPrepareSharedRevision(slots,{null},{_,_->throw AssertionError("no source")},{_,_->false}))
        assertNull(readerMenuPrepareSharedRevision(listOf(Slot.TOP,Slot.TOP),{7L},{_,_->throw AssertionError("duplicate")},{_,_->false}))
    }
    @Test fun runtimeFailureRejectsWholeReceiptAndDoesNotSwallowErrors() {
        val slots=listOf(Slot.TOP,Slot.BOTTOM)
        var rejected=0
        assertNull(readerMenuPrepareSharedRevision(slots,{1L},
            {_,_->throw IllegalStateException("synthetic callback")},{_,_->throw AssertionError("no proof")},{rejected++}))
        assertEquals(1,rejected)
        assertNull(readerMenuPrepareSharedRevision(slots,{1L},{_,_->true},
            {_,_->throw IllegalArgumentException("synthetic current")},{rejected++}))
        assertEquals(2,rejected)
        try {
            readerMenuPrepareSharedRevision(slots,{1L},{_,_->throw AssertionError("must propagate")},
                {_,_->true},{rejected++})
            fail("Error swallowed")
        } catch(e:AssertionError){assertEquals("must propagate",e.message)}
        assertEquals(2,rejected)
    }
    @Test fun perRailDueTimesCoalesceWithoutExtendingExistingInterval() {
        val q=ReaderMenuSharedWakeQueue()
        q.request(Slot.TOP,100,67);q.request(Slot.BOTTOM,100,34)
        q.request(Slot.BOTTOM,110,67) // existing request is preserved
        assertEquals(134L,q.nextDue())
        assertFalse(q.consume(133));assertTrue(q.consume(134));assertEquals(167L,q.nextDue())
        assertFalse(q.consume(166));assertTrue(q.consume(167));assertNull(q.nextDue())
        assertFalse(q.consume(200))
    }
    @Test fun clearAndRebindNeverWakeAnOldSlot() {
        val q=ReaderMenuSharedWakeQueue()
        q.request(Slot.TOP,0,100);q.request(Slot.BOTTOM,0,100)
        q.cancel(Slot.TOP);assertEquals(100L,q.nextDue())
        q.clear();assertNull(q.nextDue());assertFalse(q.consume(100))
        q.request(Slot.TOP,Long.MAX_VALUE-1,10)
        assertEquals(Long.MAX_VALUE,q.nextDue());assertFalse(q.consume(Long.MAX_VALUE-1))
        assertTrue(q.consume(Long.MAX_VALUE));assertNull(q.nextDue())
    }
    @Test fun sharedModeUsesSamePrivateSyntheticOfflineGateAndOldModesRemainDistinct() {
        val g=ReaderManualOpticsGate
        fun marker(mode:String)=("LEGADO-R13-MANUAL-V1\n"+mode+"\n"+"a".repeat(48)+"\n").toByteArray()
        val e=ReaderManualOpticsGate.Evidence(true,"io.legado.app.tts.test",35,280,true,true,true,true,true,true)
        assertEquals(80,marker("shared-v1").size)
        assertEquals(81,marker("regular-v1").size)
        assertEquals(ReaderManualOpticsGate.Mode.REGULAR,g.decide(e,marker("regular-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.SHARED,g.decide(e,marker("shared-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.MOVING,g.decide(e,marker("moving-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.CONTROL,g.decide(e,marker("control-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.FAULT,g.decide(e,marker("faults-v1")))
        for(no in listOf(e.copy(debug=false),e.copy(offline=false),e.copy(exactBook=false),e.copy(hashMatches=false),
            e.copy(markerSafe=false),e.copy(servicesIdle=false),e.copy(sameUid=false),e.copy(sdk=36))) {
            assertNull(g.decide(no,marker("shared-v1")))
            assertNull(g.decide(no,marker("regular-v1")))
        }
        assertNull(g.decide(e,marker("regular-v1")+byteArrayOf(10)))
    }
}
