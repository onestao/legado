package io.legado.app.ui.book.read

import androidx.compose.ui.unit.IntSize
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import org.junit.Assert.*
import org.junit.Test

class ReaderSearchRouteContractTest {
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
