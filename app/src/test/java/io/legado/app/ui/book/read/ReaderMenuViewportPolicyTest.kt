package io.legado.app.ui.book.read

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ReaderMenuViewportPolicyTest {
    @Test fun actualLowSpecPortraitDefaultRetainsOldCapacityAndMargins() {
        val density=Density(3f,1f)
        val p=checkNotNull(ReaderMenuViewportPolicy.create(1080,0,0,density,false))
        assertEquals(1080,p.safeWidthPx)
        assertEquals(1008,p.topCardWidthPx)
        assertEquals(984,p.bottomCardWidthPx)
        assertEquals(912,p.buttonGridWidthPx)
        val width=with(density){p.buttonGridWidthPx.toDp().value}
        assertEquals(304f,width,0f)
        assertEquals(4,readerMenuButtonsPerPage(width,1f))
        assertEquals(3,readerMenuButtonsPerPage(width,1.31f))
    }

    @Test fun actualSafeWidthTopMarginsAndEInkThresholdsAreUnchanged() {
        val d=Density(1f)
        assertEquals(319,ReaderMenuViewportPolicy.create(319,0,0,d,false)?.topCardWidthPx)
        assertEquals(312,ReaderMenuViewportPolicy.create(320,0,0,d,false)?.topCardWidthPx)
        assertEquals(341,ReaderMenuViewportPolicy.create(349,0,0,d,false)?.topCardWidthPx)
        assertEquals(326,ReaderMenuViewportPolicy.create(350,0,0,d,false)?.topCardWidthPx)
        assertEquals(350,ReaderMenuViewportPolicy.create(350,0,0,d,true)?.topCardWidthPx)
        // Insets applied before width classification, independent of direction.
        assertEquals(312,ReaderMenuViewportPolicy.create(350,9,21,d,false)?.topCardWidthPx)
        assertEquals(ReaderMenuViewportPolicy.create(350,9,21,d,false),
            ReaderMenuViewportPolicy.create(350,21,9,d,false))
    }

    @Test fun exactIndividualModifierRoundingLandscapeCapAndAsymmetricInsets() {
        for(density in listOf(1.25f,2.625f,3f,3.5f))for(root in listOf(607,1080,1920,3000)) {
            val d=Density(density,1.4f)
            val safe=root-13-47
            val expectedTop=with(d){
                val width=safe.toDp()
                val margin=when {
                    width<320.dp -> 0.dp
                    width<350.dp -> 4.dp
                    else ->12.dp
                }
                safe-margin.roundToPx()-margin.roundToPx()
            }
            val expectedBottom=with(d){(safe-16.dp.roundToPx()-16.dp.roundToPx()).coerceAtMost(720.dp.roundToPx())}
            val expectedGrid=with(d){expectedBottom-12.dp.roundToPx()-12.dp.roundToPx()}
            val p=checkNotNull(ReaderMenuViewportPolicy.create(root,13,47,d,false))
            assertEquals(safe,p.safeWidthPx)
            assertEquals(expectedTop,p.topCardWidthPx)
            assertEquals(expectedBottom,p.bottomCardWidthPx)
            assertEquals(expectedGrid,p.buttonGridWidthPx)
        }
    }

    @Test fun absentOrImpossibleViewportDoesNotInventWidth() {
        val d=Density(3f)
        assertNull(ReaderMenuViewportPolicy.create(0,0,0,d,false))
        assertNull(ReaderMenuViewportPolicy.create(1080,1080,20,d,false))
        assertNull(ReaderMenuViewportPolicy.create(20,0,0,d,false))
        assertNull(ReaderMenuViewportPolicy.create(1080,-1,0,d,false))
    }
}
