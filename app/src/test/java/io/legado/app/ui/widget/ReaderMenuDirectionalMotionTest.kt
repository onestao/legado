package io.legado.app.ui.widget
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuDirectionalMotionTest {
    @Test fun actualOffsetPolicyHasOppositeMonotoneDirectionsAndSettlesExactly() {
        val m=ReaderMenuDirectionalMotion()
        for(height in 1..512) {
            var previous=height
            for(step in 0..100) {
                m.update(step/100f)
                val top=m.offset(Slot.TOP,height)
                val bottom=m.offset(Slot.BOTTOM,height)
                assertEquals(-bottom,top);assertTrue(bottom in 0..previous)
                assertEquals(height-bottom,height+top)
                previous=bottom
            }
            assertEquals(0,previous)
            for(step in 100 downTo 0) {
                m.update(step/100f)
                val d=m.offset(Slot.BOTTOM,height)
                assertTrue(d in previous..height)
                assertEquals(-d,m.offset(Slot.TOP,height));previous=d
            }
            assertEquals(height,previous)
        }
    }

    @Test fun actualClipAndInverseSampleFunctionsNeverExposeOutsideFinalRail() {
        val targetTop=97;val cropTop=41
        for(height in 1..512)for(distance in 0..height)for(offset in listOf(-distance,distance)) {
            val localTop=ReaderMenuDirectionalMotion.visibleLocalTop(height,offset)
            val localBottom=ReaderMenuDirectionalMotion.visibleLocalBottom(height,offset)
            assertTrue(localTop in 0..height);assertTrue(localBottom in localTop..height)
            assertEquals(height-distance,localBottom-localTop)
            if(localBottom>localTop) {
                assertTrue(localTop+offset>=0 && localBottom+offset<=height)
                val sampledY=ReaderMenuDirectionalMotion.sampleOffsetY(cropTop,targetTop,offset)
                // Compose draw translation + the real native canvas correction
                // leaves the original crop origin fixed on screen.
                assertEquals(cropTop-targetTop,sampledY+offset)
            }
        }
    }

    @Test fun revisionsAndActualCoverageMustAgreeForEveryRequiredRail() {
        val m=ReaderMenuDirectionalMotion()
        val top=Any();val bottom=Any()
        var tc=true;var bc=true;var tr:Long?=5;var br:Long?=5
        assertFalse(m.allCurrent())
        m.configure(true,true)
        assertTrue(m.register(Slot.TOP,top,{}, {tc},{tr}))
        assertFalse(m.allCurrent())
        assertTrue(m.register(Slot.BOTTOM,bottom,{}, {bc},{br}))
        assertTrue(m.allCurrent())
        bc=false;assertFalse(m.allCurrent());bc=true
        br=6;assertFalse(m.allCurrent());br=5;assertTrue(m.allCurrent())
        tr=null;assertFalse(m.allCurrent());tr=5
        m.unregister(Slot.TOP,Any());assertTrue(m.allCurrent())
        m.unregister(Slot.TOP,top);assertFalse(m.allCurrent())
        m.configure(false,true);assertTrue(m.allCurrent())
        m.configure(false,false);assertFalse(m.allCurrent())
    }

    @Test fun registeredNativeRailsInvalidatedOnceForActualSharedProgressChange() {
        val m=ReaderMenuDirectionalMotion()
        val top=Any();val bottom=Any();var topCalls=0;var bottomCalls=0
        assertTrue(m.register(Slot.TOP,top,{topCalls++},{true},{1L}))
        assertFalse(m.register(Slot.TOP,Any(),{error("duplicate")},{true},{1L}))
        assertTrue(m.register(Slot.BOTTOM,bottom,{bottomCalls++},{true},{1L}))
        m.update(.5f);m.update(.5f);assertEquals(1,topCalls);assertEquals(1,bottomCalls)
        m.update(.25f);assertEquals(2,topCalls);assertEquals(2,bottomCalls)
        m.unregister(Slot.BOTTOM,bottom);m.update(1f)
        assertEquals(3,topCalls);assertEquals(2,bottomCalls)
    }
}
