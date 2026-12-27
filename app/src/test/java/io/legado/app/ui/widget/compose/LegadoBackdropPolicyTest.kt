package io.legado.app.ui.widget.compose

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import io.legado.app.lib.theme.UiGlassBlurStrength
import org.junit.Test

class LegadoBackdropPolicyTest {
    @Test fun eligibilityUsesActualHardwareNotAnimationOrCrossWindowBlur() {
        assertTrue(LegadoBackdropPolicy.enabled(31, true, false, true))
        assertTrue(LegadoBackdropPolicy.enabled(36, true, false, true))
        assertFalse(LegadoBackdropPolicy.enabled(30, true, false, true))
        assertFalse(LegadoBackdropPolicy.enabled(36, false, false, true))
        assertFalse(LegadoBackdropPolicy.enabled(36, true, true, true))
        assertFalse(LegadoBackdropPolicy.enabled(36, true, false, false))
    }

    @Test fun blurStrengthAndLowMemoryBudgetsAreIndependentOfOpacity() {
        val strengths=UiGlassBlurStrength.entries
        assertEquals(0,LegadoBackdropPolicy.captureBudget(UiGlassBlurStrength.OFF,false))
        assertNull(LegadoBackdropPolicy.plan(IntSize(1440,3168),Offset(12f,1200f),
            IntSize(1400,900),84,0))
        val enabled=strengths.filter { it!=UiGlassBlurStrength.OFF }
        assertTrue(enabled.zipWithNext().all { (a,b)->a.blurDp<b.blurDp && a.intervalMs>b.intervalMs })
        for (strength in enabled) {
            val budget=LegadoBackdropPolicy.captureBudget(strength,true)
            assertTrue(budget<=600_000)
            assertTrue(LegadoBackdropPolicy.captureInterval(strength,true)>=100L)
            val plan=checkNotNull(LegadoBackdropPolicy.plan(IntSize(1440,3168),
                Offset(42f,2300f),IntSize(1356,820),84,budget))
            assertTrue(plan.recorded.width.toLong()*plan.recorded.height<=budget)
            assertTrue(plan.rect.height<3168)
            assertTrue(LegadoBackdropPolicy.covers(42f-plan.rect.left,2300f,1356,820,
                plan.rect.width,plan.rect.top,plan.rect.height))
        }
    }

    @Test fun onlyBoundedSourcesAreDefaultAndStripNeverExceedsBudget() {
        assertTrue(LegadoBackdropPolicy.direct(1080, 560, 840))
        assertFalse(LegadoBackdropPolicy.direct(1080, 2400, 840))
        assertTrue(LegadoBackdropPolicy.direct(1440, 700, 840))
        assertEquals(980, LegadoBackdropPolicy.stripHeight(1440, 3168, 980))
        assertTrue(LegadoBackdropPolicy.covers(40f, 2400f, 1360, 768, 1440, 2188, 980))
        assertFalse(LegadoBackdropPolicy.direct(2560, 840, 840))
        assertFalse(LegadoBackdropPolicy.direct(0, 40, 840))
        assertFalse(LegadoBackdropPolicy.direct(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        for (width in listOf(1, 320, 1080, 1440, 2560, 3840, Int.MAX_VALUE)) {
            val band = LegadoBackdropPolicy.stripHeight(width, 2400, 840)
            assertTrue(band <= 840)
            assertTrue(width.toLong() * band <= LegadoBackdropPolicy.MAX_CAPTURE_PIXELS)
        }
        assertEquals(0, LegadoBackdropPolicy.stripHeight(0, 1400, 840))
        assertEquals(0, LegadoBackdropPolicy.stripHeight(1080, 0, 840))
    }

    @Test fun consumerCropCoversHighDpiDockAndCenteredModal() {
        val source = IntSize(1440, 3168)
        val dock = checkNotNull(LegadoBackdropPolicy.plan(source, Offset(42f, 2300f), IntSize(1356, 820), 84))
        assertTrue(dock.rect.height < source.height)
        assertTrue(dock.recorded.width.toLong() * dock.recorded.height <= LegadoBackdropPolicy.MAX_CAPTURE_PIXELS)
        val modal = checkNotNull(LegadoBackdropPolicy.plan(source, Offset(56f, 1040f), IntSize(1328, 1088), 84))
        assertTrue(modal.rect.top > 0)
        assertTrue(modal.rect.bottom < source.height)
        assertTrue(modal.recorded.width.toLong() * modal.recorded.height <= LegadoBackdropPolicy.MAX_CAPTURE_PIXELS)
        val tall = checkNotNull(LegadoBackdropPolicy.plan(source, Offset(56f, 684f), IntSize(1328, 1800), 84))
        assertTrue(tall.recorded.height < tall.rect.height)
        assertTrue(tall.recorded.width.toLong() * tall.recorded.height <= LegadoBackdropPolicy.MAX_CAPTURE_PIXELS)
        assertNull(LegadoBackdropPolicy.plan(source, Offset(-100f, 0f), IntSize(1328, 1000), 84))
        // Actual dock detail band must not jump from a full 18dp to no
        // transition solely because other independently live regions split
        // the budget. Keep the old exact rectangle where it fits.
        val cases = listOf(
            Triple(IntSize(1008, 760), 47, 47),   // 1080, density 2.625
            Triple(IntSize(1356, 820), 63, 49),   // 1440, density 3.5; triple LOW
            Triple(IntSize(1332, 900), 81, 50),   // 1440, density 4.5; triple LOW
        )
        for ((consumer, requestedBand, tripleLowBand) in cases) {
            val low = UiGlassBlurStrength.LOW.capturePixels
            assertEquals(consumer.width * tripleLowBand,
                LegadoBackdropPolicy.leadingFeatherPixels(consumer.width, consumer.height, requestedBand, low / 3))
            for (strength in listOf(UiGlassBlurStrength.LOW, UiGlassBlurStrength.MEDIUM, UiGlassBlurStrength.HIGH)) {
                val admitted = (1..3).map { owners ->
                    val budget = strength.capturePixels / owners
                    val charge = LegadoBackdropPolicy.leadingFeatherPixels(consumer.width, consumer.height, requestedBand, budget)
                    val cap = minOf(100_000, budget / 4)
                    assertTrue(charge > 0 && charge <= cap && charge % consumer.width == 0)
                    assertTrue(charge / consumer.width <= minOf(consumer.height, requestedBand))
                    // It is the maximal whole-row rectangle within the old cap.
                    assertTrue(charge == consumer.width * minOf(consumer.height, requestedBand) ||
                        charge.toLong() + consumer.width > cap)
                    val plan = checkNotNull(LegadoBackdropPolicy.plan(source, Offset(42f, 2200f), consumer, 84, budget - charge))
                    assertTrue(plan.recorded.width.toLong() * plan.recorded.height + charge <= budget)
                    charge
                }
                assertTrue(admitted.zipWithNext().all { (larger, smaller) -> larger >= smaller })
            }
        }
        assertEquals(1008 * 47, LegadoBackdropPolicy.leadingFeatherPixels(1008, 760, 47, 800_000))
        assertEquals(1332 * 75, LegadoBackdropPolicy.leadingFeatherPixels(1332, 900, 81, 800_000))
        assertEquals(1356 * 4, LegadoBackdropPolicy.leadingFeatherPixels(1356, 4, 63, 800_000))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(0, 100, 20, 800_000))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(100, 0, 20, 800_000))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(100, 100, 0, 800_000))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(100, 100, 20, 0))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(100, 100, 20, 399))
        assertEquals(0, LegadoBackdropPolicy.leadingFeatherPixels(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(100_000, LegadoBackdropPolicy.leadingFeatherPixels(1, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        // Shared live transitions retain full single-owner quality, but only
        // current exact coverage under the new quota is admissible.
        val bounds = IntSize(1356,820)
        val place = Offset(42f,2200f)
        val budget = 900_000
        val plans = (1..3).map { divisor ->
            val cap = budget / divisor
            val reserve = LegadoBackdropPolicy.leadingFeatherPixels(bounds.width,bounds.height,63,cap)
            checkNotNull(LegadoBackdropPolicy.plan(source,place,bounds,84,cap-reserve)) to reserve
        }
        val (full,fr)=plans[0]
        val (dual,dr)=plans[1]
        val (triple,tr)=plans[2]
        assertTrue(full.recorded.width>triple.recorded.width)
        // Even if capture metadata is invalidated, the actual old allocation
        // must fit; a failed shrink may retire to a tiny non-optical record.
        assertTrue(LegadoBackdropPolicy.stripChargeExceeds(full.recorded,dr,budget/2))
        assertTrue(LegadoBackdropPolicy.stripChargeExceeds(dual.recorded,tr,budget/3))
        assertFalse(LegadoBackdropPolicy.stripChargeExceeds(dual.recorded,dr,budget/2))
        assertFalse(LegadoBackdropPolicy.stripChargeExceeds(IntSize(1,1),dr,budget/2))
        // A late real geometry change can grow the feather charge without
        // changing the old native layer size. Classify only after refreshing
        // its plan; a failed shrink's unchanged charge blocks later siblings.
        val oldLayer=IntSize(500,500)
        assertFalse(LegadoBackdropPolicy.stripChargeExceeds(oldLayer,49_000,300_000))
        assertTrue(LegadoBackdropPolicy.stripChargeExceeds(oldLayer,74_000,300_000))
        var measuredLayer=oldLayer // failed resize, actual backing size unchanged
        fun laterSiblingAllowed() = !LegadoBackdropPolicy.stripChargeExceeds(measuredLayer,74_000,300_000)
        assertFalse(laterSiblingAllowed())
        measuredLayer=IntSize(1,1) // observed retirement, not merely an attempt
        assertTrue(laterSiblingAllowed())

        assertFalse(LegadoBackdropPolicy.usableSharedPlan(full,dual,dr,budget/2,true,false,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(dual,triple,tr,budget/3,true,false,true))
        assertTrue(LegadoBackdropPolicy.usableSharedPlan(triple,dual,dr,budget/2,true,true,true))
        assertTrue(LegadoBackdropPolicy.usableSharedPlan(dual,full,fr,budget,true,true,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(triple,dual,dr,budget/2,true,true,false))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(triple,dual,dr,budget/2,false,true,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(triple,dual,dr,budget/2,true,false,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(triple,dual.copy(rect=androidx.compose.ui.unit.IntRect(dual.rect.left+1,dual.rect.top,dual.rect.right,dual.rect.bottom)),dr,budget/2,true,true,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(dual,dual,dr,budget/2,true,false,false))
        assertTrue(LegadoBackdropPolicy.usableSharedPlan(dual,dual,dr,budget/2,true,false,true))
        assertTrue(LegadoBackdropPolicy.usableSharedPlan(dual,dual,dr,budget/2,false,false,false))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(dual,null,dr,budget/2,true,true,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(dual,dual,Int.MAX_VALUE,budget/2,true,true,true))
        assertFalse(LegadoBackdropPolicy.usableSharedPlan(dual,dual,-1,budget/2,true,true,true))
    }

    @Test fun effectMustBeInsideRecordedRealSource() {
        val band = LegadoBackdropPolicy.stripHeight(1080, 2400, 840)
        val top = 2400 - band
        assertTrue(LegadoBackdropPolicy.covers(24f, (top + 24).toFloat(), 1024, band - 48, 1080, top, band))
        assertFalse(LegadoBackdropPolicy.covers(0f, 0f, 1024, 500, 1080, top, band))
        assertFalse(LegadoBackdropPolicy.covers(24f, (top + 12).toFloat(), 1080, 300, 1080, top, band))
        assertFalse(LegadoBackdropPolicy.covers(0f, (top + 1).toFloat(), 1080, band, 1080, top, band))
        assertFalse(LegadoBackdropPolicy.covers(Float.NaN, top.toFloat(), 100, 100, 1080, top, band))
    }

    @Test fun lightAngleUsesShortestContinuousDirection() {
        assertEquals(181f, LegadoBackdropPolicy.nearestAngle(179f,-179f),0.01f)
        assertEquals(-181f, LegadoBackdropPolicy.nearestAngle(-179f,179f),0.01f)
        assertEquals(45f, LegadoBackdropPolicy.nearestAngle(45f,45.4f),0.01f)
        assertEquals(90f, LegadoBackdropPolicy.nearestAngle(45f,90f),0.01f)
    }

    @Test fun textAndControlGeometryUseIndependentAccessibleThresholds() {
        val surface = Color.White
        val text = Color.Black
        val brightControl = Color(0xff777777)
        assertNull(safeBackdropTint(surface, listOf(text, brightControl), .44f))
        val tint = checkNotNull(safeBackdropTint(surface, listOf(text), .44f, listOf(brightControl)))
        for (behind in listOf(Color.Black, Color.White)) {
            val visible = tint.compositeOver(behind)
            fun contrast(foreground: Color): Float {
                val fg = foreground.compositeOver(visible).luminance()
                val bg = visible.luminance()
                return (maxOf(fg,bg)+.05f)/(minOf(fg,bg)+.05f)
            }
            assertTrue(contrast(text) >= 4.5f)
            assertTrue(contrast(brightControl) >= 3f)
        }
    }

    @Test fun knownOpaqueSourceEnvelopeAllowsOnlyProvenAdditionalTransparency() {
        val surface = Color(0xfff7dfdc)
        val text = Color(0xff301c1c)
        val accent = Color(0xff884641)
        val generic = checkNotNull(safeBackdropTint(surface, listOf(text), .44f, listOf(accent)))
        val known = listOf(Color(0xffccb5b3), Color(0xfffff8f6))
        val tint = checkNotNull(safeBackdropTint(surface, listOf(text), .44f, listOf(accent), known))
        assertTrue(tint.alpha < generic.alpha)
        assertEquals(generic, safeBackdropTint(surface,listOf(text),.44f,listOf(accent),emptyList()))
        assertEquals(generic, safeBackdropTint(surface,listOf(text),.44f,listOf(accent),listOf(Color.Transparent)))
        for (bg in known) {
            val visible = tint.compositeOver(bg).luminance()
            val fgText = text.compositeOver(tint.compositeOver(bg)).luminance()
            val fgAccent = accent.compositeOver(tint.compositeOver(bg)).luminance()
            assertTrue((visible + .05f)/(fgText + .05f) >= 4.5f)
            assertTrue((visible + .05f)/(fgAccent + .05f) >= 3f)
        }
    }

    @Test fun actualForegroundsNotHypotheticalNeutralMustPass() {
        val cases = listOf(
            Color(0xfffaf7f2) to listOf(Color(0xff202020), Color(0xff454545)),
            Color(0xff17171a) to listOf(Color(0xffeeeeee), Color(0xffc0c0c0))
        )
        for ((surface, foregrounds) in cases) {
            val tint = checkNotNull(safeBackdropTint(surface, foregrounds, .44f))
            assertTrue(tint.alpha in .43f.. .90f)
            for (behind in listOf(Color.Black, Color.White)) {
                val back = tint.compositeOver(behind).luminance()
                for (foreground in foregrounds) {
                    val fg = foreground.compositeOver(tint.compositeOver(behind)).luminance()
                    assertTrue((maxOf(back, fg) + .05f) / (minOf(back, fg) + .05f) >= 4.5f)
                }
            }
        }
        assertTrue(checkNotNull(safeBackdropTint(Color.White, listOf(Color.Black), .44f)).alpha < .60f)
        assertNull(safeBackdropTint(Color.White, emptyList(), .80f))
        assertNull(safeBackdropTint(Color.White, listOf(Color.White), .80f))
        assertNull(safeBackdropTint(Color.Black, listOf(Color.Black), .80f))
        assertNull(safeBackdropTint(Color.White, listOf(Color.Black), Float.NaN))
    }

    @Test fun explicitReaderOpacityIsMinimumAndLegacySolverUnchangedAcrossTheRange() {
        val surface=Color.White
        val text=listOf(Color.Black)
        val unknown=listOf(Color.Black,Color.White)
        val known=listOf(Color.White)
        val legacy=safeBackdropTint(surface,text,.44f,emptyList(),unknown)
        assertEquals(legacy,safeBackdropTint(surface,text,.44f,emptyList(),unknown,readerOpacityPercent=null))
        assertEquals(0f,checkNotNull(safeBackdropTint(surface,text,.44f,emptyList(),known,0)).alpha,0f)
        val floor=checkNotNull(safeBackdropTint(surface,text,.44f,emptyList(),unknown,0))
        assertTrue("Unknown black/white source requires a real contrast floor",floor.alpha>0f)
        for(percent in 0..99){
            val tint=checkNotNull(safeBackdropTint(surface,text,.44f,emptyList(),unknown,percent))
            val minimum=kotlin.math.ceil(percent*255.0/100.0).toFloat()/255f
            assertTrue("Explicit $percent% never reduced by legacy ceiling",tint.alpha>=minimum-0.000001f)
            assertTrue(tint.alpha<1f)
            for(bg in unknown){
                val visible=tint.compositeOver(bg)
                val contrast=(visible.luminance()+.05f)/(Color.Black.luminance()+.05f)
                assertTrue("Actual ink on valid source must meet AA",contrast>=4.5f)
            }
        }
        assertNull(safeBackdropTint(surface,text,.44f,emptyList(),unknown,100))
        assertNull(safeBackdropTint(surface,listOf(surface),.44f,emptyList(),listOf(surface),99))
        assertNull(safeBackdropTint(surface,emptyList(),.44f,emptyList(),unknown,91))
    }

    @Test fun explicitReaderOpacityChecksActualTextAndControlColorsAgainstEverySourceCorner() {
        val surface=Color(0xff17222a)
        val text=listOf(Color.White,Color(0xffdddddd))
        val controls=listOf(Color(0xff9ed1dd))
        val unknown=listOf(Color.Black,Color.White)
        for(percent in listOf(0,91,99)){
            val tint=checkNotNull(safeBackdropTint(surface,text,.44f,controls,unknown,percent))
            assertEquals(tint,safeBackdropTint(surface,text,.44f,controls,listOf(Color.Transparent),percent))
            for(bg in unknown){
                val visible=tint.compositeOver(bg)
                fun contrast(ink:Color):Float {
                    val foreground=ink.compositeOver(visible).luminance()
                    val background=visible.luminance()
                    return (maxOf(foreground,background)+.05f)/(minOf(foreground,background)+.05f)
                }
                assertTrue(text.all{contrast(it)>=4.5f})
                assertTrue(controls.all{contrast(it)>=3f})
            }
        }
        assertNull(safeBackdropTint(surface,listOf(surface),.44f,controls,listOf(surface),91))
    }
}
