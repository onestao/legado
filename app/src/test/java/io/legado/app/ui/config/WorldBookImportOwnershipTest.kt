package io.legado.app.ui.config

import org.junit.Assert.*
import org.junit.Test

class WorldBookImportOwnershipTest {
    @Test fun chooserCannotOverlapAndOnlyExactResultBecomesReading() {
        val owner=WorldBookImportOwnership()
        val id=checkNotNull(owner.beginChooser())
        assertEquals(id,owner.pendingId)
        assertEquals(id,owner.outstandingChooser)
        assertNull(owner.beginChooser());assertNull(owner.beginRead())
        assertFalse(owner.ready(id))
        assertEquals(id,owner.chooserReturned(id,true,true))
        assertNull(owner.outstandingChooser)
        assertTrue(owner.isReading(id))
        assertNull(owner.chooserReturned(id,true,true))
        assertTrue(owner.ready(id));assertTrue(owner.isReady(id))
        assertFalse(owner.ready(id));assertTrue(owner.consume(id))
        assertFalse(owner.consume(id));assertNull(owner.pendingId)
    }

    @Test fun cancelledChooserRetainsTombstoneUntilStaleCallbackDrained() {
        val owner=WorldBookImportOwnership()
        val old=checkNotNull(owner.beginChooser())
        assertTrue(owner.cancel(old));assertNull(owner.pendingId)
        assertEquals(old,owner.outstandingChooser)
        assertNull(owner.beginChooser());assertNull(owner.beginRead())
        assertNull(owner.chooserReturned(old,true,true))
        assertNull(owner.outstandingChooser)
        val current=checkNotNull(owner.beginChooser())
        assertTrue(current>old)
        assertFalse(owner.cancel(old));assertFalse(owner.ready(old))
        assertEquals(current,owner.pendingId)
    }

    @Test fun recreatedChooserRestoresOnlyTombstoneAndNeverReplaysResult() {
        for(returnedCode in listOf(0,9)) {
            val owner=WorldBookImportOwnership()
            owner.restoreOutstandingChooser(9)
            assertNull(owner.pendingId);assertNull(owner.beginChooser())
            assertNull(owner.chooserReturned(returnedCode,true,true))
            assertNull(owner.outstandingChooser);assertNull(owner.pendingId)
            assertFalse(owner.ready(9))
            assertTrue(checkNotNull(owner.beginRead())>9)
        }
    }

    @Test fun foreignPositiveEchoCannotDrainOrAdvanceCurrentChooser() {
        val owner=WorldBookImportOwnership()
        val id=checkNotNull(owner.beginChooser())
        assertNull(owner.chooserReturned(id,true,false))
        assertNull(owner.chooserReturned(id,false,false,echoPresent=true))
        assertEquals(id,owner.outstandingChooser);assertEquals(id,owner.pendingId)
        assertFalse(owner.isReading(id));assertFalse(owner.ready(id))
        assertNull(owner.beginChooser())
        assertEquals(id,owner.chooserReturned(id,true,true));assertTrue(owner.isReading(id))
    }

    @Test fun wrongChooserCodeCancellationAndLaunchFailureRetireExactOwner() {
        val owner=WorldBookImportOwnership()
        val first=checkNotNull(owner.beginChooser())
        assertNull(owner.chooserReturned(first+1,true,true))
        assertNull(owner.pendingId);assertNull(owner.outstandingChooser)
        val second=checkNotNull(owner.beginChooser())
        assertFalse(owner.chooserLaunchFailed(first))
        assertNull(owner.chooserReturned(second,false,false))
        assertNull(owner.pendingId);assertNull(owner.outstandingChooser)
        val third=checkNotNull(owner.beginChooser())
        assertTrue(owner.chooserLaunchFailed(third))
        assertNull(owner.pendingId);assertNull(owner.outstandingChooser)
    }

    @Test fun staleReadAndReadyCancellationNeverAffectNewOwnerOrReplay() {
        val owner=WorldBookImportOwnership()
        val old=checkNotNull(owner.beginRead())
        assertTrue(owner.cancel(old))
        val current=checkNotNull(owner.beginRead())
        assertFalse(owner.ready(old));assertFalse(owner.consume(old));assertFalse(owner.cancel(old))
        assertEquals(current,owner.pendingId)
        assertTrue(owner.ready(current));assertTrue(owner.cancel(current))
        assertFalse(owner.isReady(current));assertFalse(owner.consume(current))
        assertTrue(checkNotNull(owner.beginRead())>current)
    }

    @Test fun destroyedOwnerRejectsAllLateResultsAndNewAdmissions() {
        val owner=WorldBookImportOwnership()
        val old=checkNotNull(owner.beginChooser())
        owner.destroy()
        assertNull(owner.pendingId);assertNull(owner.outstandingChooser)
        assertNull(owner.chooserReturned(old,true,true));assertFalse(owner.ready(old));assertFalse(owner.consume(old))
        assertNull(owner.beginChooser());assertNull(owner.beginRead())
        val readOwner=WorldBookImportOwnership()
        val id=checkNotNull(readOwner.beginRead())
        assertTrue(readOwner.ready(id));readOwner.destroy()
        assertFalse(readOwner.consume(id));assertFalse(readOwner.isReady(id))
    }

    @Test fun imePendingAndRawSearchHavePriorityBeforeQuietExit() {
        assertEquals(WorldBookBackAction.HIDE_IME,worldBookBackAction(true,true,true,"x",true,true))
        assertEquals(WorldBookBackAction.PENDING_IMPORT,worldBookBackAction(false,true,true,"x",true,true))
        assertEquals(WorldBookBackAction.CLEAR_SEARCH,worldBookBackAction(false,false,false," ",false,false))
        assertEquals(WorldBookBackAction.CLEAR_SEARCH,worldBookBackAction(false,false,true,"",false,false))
        assertEquals(WorldBookBackAction.LEAVE,worldBookBackAction(false,false,false,"",false,false))
    }

    @Test fun nestedCleanReturnsLocallyAndRawDirtyNeverExitsWithoutDiscard() {
        assertEquals(WorldBookBackAction.RETURN_ROOT,worldBookBackAction(false,false,false,"query",true,false))
        assertEquals(WorldBookBackAction.DISCARD_CONFIRM,worldBookBackAction(false,false,false,"",true,true))
        assertEquals(WorldBookBackAction.HIDE_IME,worldBookBackAction(true,false,false,"",true,true))
    }
}
