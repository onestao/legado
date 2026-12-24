package io.legado.app.ui.book.read.config

import org.junit.Assert.*
import org.junit.Test
class SpeechRatePopupPolicyTest {
    @Test fun blurRequiresAllGatesAndOpaqueFallbackAt256MiB() {
        assertTrue(speedPopupGlassAllowed(33,false,false,384,true,true,true))
        assertFalse(speedPopupGlassAllowed(32,false,false,384,true,true,true))
        assertFalse(speedPopupGlassAllowed(34,true,false,512,true,true,true))
        assertFalse(speedPopupGlassAllowed(34,false,true,512,true,true,true))
        assertFalse(speedPopupGlassAllowed(34,false,false,256,true,true,true))
        assertFalse(speedPopupGlassAllowed(34,false,false,512,false,true,true))
        assertFalse(speedPopupGlassAllowed(34,false,false,512,true,false,true))
        assertFalse(speedPopupGlassAllowed(34,false,false,512,true,true,false))
    }
    @Test fun popupLeavesMarginsInSmallAndWideWindows() {
        assertEquals(288,speedPopupWidthDp(320))
        assertEquals(420,speedPopupWidthDp(800))
        assertEquals(312,speedPopupHeightDp(360))
        assertEquals(560,speedPopupHeightDp(900))
    }
}
