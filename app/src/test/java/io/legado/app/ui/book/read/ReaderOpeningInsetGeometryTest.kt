package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderOpeningInsetGeometryTest {
    private val root = Any()
    private val full = ReaderOpeningInsetGeometry(root, 3L, 0, 0, 1000, 0, 1000, 84, 84)

    @Test fun coincidentHostReservesFullStableInsets() {
        assertEquals(ReaderOpeningInsetReserve(84,84), full.remaining())
    }

    @Test fun fittedAndPartiallyOffsetHostsReserveOnlyRemainingClearance() {
        assertEquals(ReaderOpeningInsetReserve(0,0), full.copy(hostTop=84,hostBottom=916).remaining())
        assertEquals(ReaderOpeningInsetReserve(44,24), full.copy(hostTop=40,hostBottom=940).remaining())
        assertEquals(ReaderOpeningInsetReserve(0,84), full.copy(hostTop=100).remaining())
        assertEquals(ReaderOpeningInsetReserve(84,0), full.copy(hostBottom=900).remaining())
        assertEquals(ReaderOpeningInsetReserve(44,24),
            full.copy(rootTop=100,rootBottom=1100,hostTop=140,hostBottom=1040).remaining())
    }

    @Test fun rejectsUnsafeOrInvalidBounds() {
        assertNull(full.copy(hostTop=-1).remaining())
        assertNull(full.copy(hostBottom=1001).remaining())
        assertNull(full.copy(hostTop=10,hostBottom=50).remaining())
        assertNull(full.copy(insetTop=-1).remaining())
        assertNull(full.copy(insetTop=600,insetBottom=400).remaining())
        assertNull(full.copy(hostTop=100,hostBottom=100).remaining())
    }

    @Test fun rejectsStaleEpochRotationAndRootIdentity() {
        assertTrue(full.matchesOwner(root,3L,0))
        assertFalse(full.matchesOwner(Any(),3L,0))
        assertFalse(full.matchesOwner(root,4L,0))
        assertFalse(full.matchesOwner(root,3L,1))
    }
}
