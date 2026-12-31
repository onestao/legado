package io.legado.app.ui.widget

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuGradientGeometryTest {
    @Test fun exactHistoricFourPlaneAllocationAcrossViewportsAndBudgets() {
        val sizes=listOf(1080 to 1920,320 to 640,2160 to 3840,1 to 1)
        for((sw,sh) in sizes)for(blur in listOf(.01f,12f,48f,96f))for(budget in listOf(4,44336,153920,200000,1000000)) {
            val target=ReaderGradientRect(sw/4,sh/4,sw,sh)
            val halo=ceil(3f*blur).toInt()
            val left=(target.left-halo).coerceAtLeast(0)
            val top=(target.top-halo).coerceAtLeast(0)
            val right=(target.right+halo).coerceAtMost(sw)
            val bottom=(target.bottom+halo).coerceAtMost(sh)
            val cw=right-left;val ch=bottom-top
            val scale=min(1.0,sqrt(budget.toDouble()/(4.0*cw*ch)))
            val w=floor(cw*scale).toInt().coerceAtLeast(1)
            val h=floor(ch*scale).toInt().coerceAtLeast(1)
            val oldCharge=4L*w*h
            val actual=ReaderGradientCapturePlan.create(target,sw,sh,blur,budget)
            if(oldCharge>budget)assertNull(actual)
            else {
                val plan=checkNotNull(actual)
                assertEquals(ReaderGradientRect(left,top,right,bottom),plan.crop)
                assertEquals(w,plan.width);assertEquals(h,plan.height)
                assertEquals(oldCharge.toInt(),plan.charge)
                assertEquals(w.toFloat()/cw,plan.scaleX,0f)
                assertEquals(h.toFloat()/ch,plan.scaleY,0f)
            }
        }
        assertNull(ReaderGradientCapturePlan.create(ReaderGradientRect(0,0,10,10),9,10,12f,100))
        assertNull(ReaderGradientCapturePlan.create(ReaderGradientRect(0,0,10,10),10,10,Float.NaN,100))
        assertNull(ReaderGradientCapturePlan.create(ReaderGradientRect(0,0,10,10),10,10,12f,3))
    }
    private fun placed(
        origin:ReaderGradientPoint=ReaderGradientPoint(37f,108f),
        right:ReaderGradientPoint=ReaderGradientPoint(237f,108f),
        bottom:ReaderGradientPoint=ReaderGradientPoint(37f,408f),
        opposite:ReaderGradientPoint=ReaderGradientPoint(237f,408f),
        source:ReaderGradientPoint=ReaderGradientPoint(5f,8f)
    )=readerGradientPlacedRect(200,300,origin,right,bottom,opposite,source,280,500)

    @Test fun actualUnitCornersAcceptedAndTransformedOrFractionalRejected() {
        assertEquals(ReaderGradientRect(32,100,232,400),placed())
        assertNull(placed(right=ReaderGradientPoint(238f,108f))) // scale
        assertNull(placed(bottom=ReaderGradientPoint(38f,408f))) // shear
        assertNull(placed(opposite=ReaderGradientPoint(237f,409f))) // non-affine/stale corner
        assertNull(placed(source=ReaderGradientPoint(5.5f,8f))) // fractional relative pixel
        assertNull(placed(source=ReaderGradientPoint(38f,8f))) // left outside source
        assertNull(placed(source=ReaderGradientPoint(-100f,8f))) // right outside source
        assertNull(placed(origin=ReaderGradientPoint(Float.NaN,108f)))
    }

    @Test fun staleEpochGenerationSourceOrGeometryCannotReviveMatchingRevision() {
        // Structural equals is intentionally not enough for source ownership.
        val a=String(charArrayOf('x'));val b=String(charArrayOf('x'))
        assertEquals(a,b);assertNotSame(a,b)
        val lease=ReaderGradientLease(7,11,a,ReaderGradientRect(8,9,108,209),12f,10000)
        fun accepts(other:ReaderGradientLease=lease,p:Long?=67,r:Long?=67,
            charge:Int=9996,recordedOffset:Int?=20,offset:Int=20)=
            lease.accepts(other,p,r,charge,recordedOffset,offset)
        assertTrue(accepts())
        assertFalse(accepts(lease.copy(epoch=8)))
        assertFalse(accepts(lease.copy(slotGeneration=12)))
        assertFalse(accepts(lease.copy(sourceIdentity=b)))
        assertFalse(accepts(lease.copy(target=ReaderGradientRect(9,9,109,209))))
        assertFalse(accepts(lease.copy(blur=13f)))
        assertFalse(accepts(lease.copy(budget=10001)))
        assertFalse(accepts(p=68));assertFalse(accepts(p=null))
        assertFalse(accepts(charge=10001));assertFalse(accepts(charge=0));assertFalse(accepts(charge=9999))
        assertFalse(accepts(recordedOffset=19))
        assertTrue(accepts(recordedOffset=null,offset=-200)) // fully hidden, no optical draw
        assertFalse(accepts(recordedOffset=null,offset=-199))
    }
}
