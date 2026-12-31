package io.legado.app.ui.main.explore

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class SuitePreviewCoordinatesTest {
    @Test fun mapsExactBodyOriginToOriginalFullPagePreview() {
        val body = Rect(10f, 20f, 110f, 170f)
        assertEquals(Rect(10f, 164f, 110f, 314f),
            mapSuitePreviewBounds(body, 30, 272, 30, 128))
    }

    @Test fun commonPagerTranslationDoesNotShiftRelativeCoverOrigin() {
        val body = Rect(10f, 20f, 110f, 170f)
        assertEquals(mapSuitePreviewBounds(body, 30, 272, 30, 128),
            mapSuitePreviewBounds(body, -147, 272, -147, 128))
    }

    @Test fun absentCoverGeometryRetainsOriginalFallback() {
        assertNull(mapSuitePreviewBounds(null, 30, 272, 30, 128))
    }
}
