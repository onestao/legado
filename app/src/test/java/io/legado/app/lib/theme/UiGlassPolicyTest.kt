package io.legado.app.lib.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiGlassPolicyTest {
    @Test fun supportedAndEnabled() = assertTrue(UiGlassPolicy.allowed(33, false, false, true))
    @Test fun oldApiFallback() = assertFalse(UiGlassPolicy.allowed(32, false, false, true))
    @Test fun einkFallback() = assertFalse(UiGlassPolicy.allowed(36, true, false, true))
    @Test fun lowMemoryFallback() = assertFalse(UiGlassPolicy.allowed(36, false, true, true))
    @Test fun disabledFallback() = assertFalse(UiGlassPolicy.allowed(36, false, false, false))
}
