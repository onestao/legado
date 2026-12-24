package io.legado.app.lib.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class UiGlassPolicyTest {
    @Test fun staticMaterialNeverRequestsBlur() {
        assertTrue(UiGlassPolicy.materialAllowed(false, true))
        assertFalse(UiGlassPolicy.materialAllowed(false, false))
        assertFalse(UiGlassPolicy.materialAllowed(true, true))
        // Old SDK and low-RAM conditions remain ineligible for real blur.
        assertFalse(UiGlassPolicy.allowed(28, false, false, true))
        assertFalse(UiGlassPolicy.allowed(36, false, true, true))
    }

    @Test fun staticMaterialOpaqueAndReadableAcrossCustomTones() {
        val colors = listOf(0xff000000.toInt(), 0xff777777.toInt(), 0xff101014.toInt(),
            0xfffaf9ff.toInt(), 0xffffffff.toInt(), 0x6699aacc)
        colors.forEach { base -> colors.forEach { accent ->
            val material = UiGlassPolicy.staticMaterial(base, 0xfff0eef2.toInt(), accent)
            assertEquals(255, material.surface ushr 24)
            assertEquals(255, material.highlight ushr 24)
            assertNotEquals(material.surface, material.edge)
            for (text in colors) assertTrue(material.contrast(material.readableForeground(text)) >= 4.5)
        } }
    }

    @Test fun explicitHighTransparencyIsNotFlattenedOnKnownSurface() {
        val opacity = 66 // 26% alpha, intentionally transparent
        val material = UiGlassPolicy.translucentMaterial(
            (opacity shl 24) or 0x00eeeeee,
            0xfff7f7f7.toInt(), 0xff6750a4.toInt(), false
        )
        assertEquals(opacity, material.surface ushr 24)
        assertEquals(opacity, material.highlight ushr 24)
        assertTrue(material.contrast(material.readableForeground(0xff666666.toInt())) >= 4.5)
    }

    @Test fun wallpaperTransparencyRetainsOneReadableForegroundAtBothExtremes() {
        for (base in listOf(0x20ffffff, 0x20000000, 0x20888888)) {
            val material = UiGlassPolicy.translucentMaterial(
                base, 0xff888888.toInt(), 0xff6750a4.toInt(), true
            )
            assertTrue((material.surface ushr 24) >= 0x20)
            assertTrue(material.contrast(material.readableForeground(0xff777777.toInt())) >= 4.5)
        }
    }

    @Test fun supportedAndEnabled() = assertTrue(UiGlassPolicy.allowed(33, false, false, true))
    @Test fun oldApiFallback() = assertFalse(UiGlassPolicy.allowed(32, false, false, true))
    @Test fun einkFallback() = assertFalse(UiGlassPolicy.allowed(36, true, false, true))
    @Test fun lowMemoryFallback() = assertFalse(UiGlassPolicy.allowed(36, false, true, true))
    @Test fun disabledFallback() = assertFalse(UiGlassPolicy.allowed(36, false, false, false))
}
