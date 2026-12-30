package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class ReaderRetainedMenuReusePolicyTest {
    @Test fun onlyAppliedInactiveHiddenUnchangedSingleChildMayActivate() {
        fun allowed(disposed:Boolean=false,inactive:Boolean=true,applied:Boolean=true,body:Boolean=false,
            attached:Boolean=true,shown:Boolean=false,a11y:Boolean=true,bodyDelta:Int=0,outerDelta:Int=0,children:Int=1)=
            readerRetainedMenuReuseAllowed(disposed,inactive,applied,body,attached,shown,a11y,bodyDelta,outerDelta,children)
        assertTrue(allowed())
        assertFalse(allowed(disposed=true));assertFalse(allowed(inactive=false));assertFalse(allowed(applied=false))
        assertFalse(allowed(body=true));assertFalse(allowed(attached=false));assertFalse(allowed(shown=true))
        assertFalse(allowed(a11y=false));assertFalse(allowed(bodyDelta=1));assertFalse(allowed(outerDelta=1))
        assertFalse(allowed(children=0));assertFalse(allowed(children=2))
    }
    @Test fun primeRequiresActualPositiveRailMeasurementsAndExactRootConstraint() {
        fun accepted(bits:Int=3,mw:Int=1080,mh:Int=1920,lw:Int=1080,lh:Int=1920,
            tw:Int=1000,th:Int=180,bw:Int=1000,bh:Int=650)=
            readerRetainedPrimeMeasured(bits,1080,1920,mw,mh,lw,lh,tw,th,bw,bh)
        assertTrue(accepted())
        assertFalse(accepted(bits=1));assertFalse(accepted(bits=2))
        assertFalse(accepted(mw=1079));assertFalse(accepted(mh=1919))
        assertFalse(accepted(lw=0));assertFalse(accepted(lh=1919))
        assertFalse(accepted(tw=0));assertFalse(accepted(th=0))
        assertFalse(accepted(bw=0));assertFalse(accepted(bh=0))
        assertFalse(accepted(tw=1081));assertFalse(accepted(bh=1921))
    }
    @Test fun retainMarkerAndMatchedRegularBaselineUseUnchangedStrictGate() {
        val g=ReaderManualOpticsGate
        fun marker(mode:String)=("LEGADO-R13-MANUAL-V1\n"+mode+"\n"+"a".repeat(48)+"\n").toByteArray()
        val e=ReaderManualOpticsGate.Evidence(true,"io.legado.app.tts.test",35,280,true,true,true,true,true,true)
        assertEquals(80,marker("retain-v1").size)
        assertEquals(ReaderManualOpticsGate.Mode.RETAIN,g.decide(e,marker("retain-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.REGULAR,g.decide(e,marker("regular-v1")))
        assertEquals(ReaderManualOpticsGate.Mode.PREWARM,g.decide(e,marker("prewarm-v1")))
        assertNull(g.decide(e,marker("retain-v1")+byteArrayOf(10)))
        for(no in listOf(e.copy(debug=false),e.copy(offline=false),e.copy(exactBook=false),e.copy(hashMatches=false),
            e.copy(markerSafe=false),e.copy(servicesIdle=false),e.copy(sameUid=false),e.copy(sdk=36)))
            assertNull(g.decide(no,marker("retain-v1")))
    }
}
