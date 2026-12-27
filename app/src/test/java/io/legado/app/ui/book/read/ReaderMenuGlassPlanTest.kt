package io.legado.app.ui.book.read

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.safeReaderGlassTint
import io.legado.app.lib.theme.ReaderGlassControl
import io.legado.app.ui.widget.compose.AppDialogStyle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The marginal-foreground branch uses AndroidX ColorUtils and real android.graphics.Color.
// Use the same resource-free Android runtime as the neighboring reader glass controller tests.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ReaderMenuGlassPlanTest {
    private fun plan(t: IntSize, b: IntSize, strength: UiGlassBlurStrength) =
        ReaderMenuGlassPlan.allocate(true, t, b, strength)

    @Test fun measuredHighDensitySharedBudget() {
        val t = IntSize(931, 398)
        val b = IntSize(850, 948)
        val medium = plan(t, b, UiGlassBlurStrength.MEDIUM)
        assertEquals(ReaderMenuGlassReason.BOTH, medium.reason)
        assertEquals(370538, medium.topPixels)
        assertEquals(805800, medium.bottomPixels)
        assertEquals(1176338, medium.totalPixels)
        val low = plan(t, b, UiGlassBlurStrength.LOW)
        assertEquals(ReaderMenuGlassReason.TOP_ONLY_BUDGET, low.reason)
        assertEquals(370538, low.totalPixels)
        val exact = plan(IntSize(1000, 400), IntSize(1000, 800), UiGlassBlurStrength.MEDIUM)
        assertEquals(1_200_000, exact.totalPixels)
        assertEquals(ReaderMenuGlassReason.BOTH, exact.reason)
        val high = plan(IntSize(1080, 480), IntSize(1000, 1050), UiGlassBlurStrength.HIGH)
        assertEquals(ReaderMenuGlassReason.BOTH, high.reason)
        assertEquals(1_568_400, high.totalPixels)
        for (width in listOf(1080,1440)) {
            val top = IntSize(width,width*398/931)
            val bottom = IntSize(width,width*948/850)
            val both = ReaderMenuGlassPlan.allocateAdaptive(top,bottom,UiGlassBlurStrength.LOW,UiGlassBlurStrength.HIGH)
            assertEquals(ReaderMenuGlassReason.ADAPTIVE_BOTH,both.reason)
            assertTrue(both.topPixels>0 && both.bottomPixels>0)
            assertTrue(both.totalPixels+600_000<=UiGlassBlurStrength.HIGH.capturePixels)
            val lower = ReaderMenuGlassPlan.allocateAdaptive(top,bottom,UiGlassBlurStrength.OFF,UiGlassBlurStrength.MEDIUM)
            assertEquals(0,lower.topPixels)
            assertTrue(lower.bottomPixels>0)
            assertTrue(lower.totalPixels+600_000<=UiGlassBlurStrength.MEDIUM.capturePixels)
        }
    }

    @Test fun deterministicPriorityAndFailClosedGeometry() {
        val t = IntSize(1000, 400)
        val b = IntSize(1000, 750)
        val low = plan(t, b, UiGlassBlurStrength.LOW)
        assertEquals(ReaderMenuGlassReason.BOTTOM_ONLY_BUDGET, low.reason)
        assertEquals(0, low.topPixels)
        assertEquals(750_000, low.bottomPixels)
        assertEquals(ReaderMenuGlassReason.OVER_BUDGET,
            plan(IntSize(Int.MAX_VALUE, Int.MAX_VALUE), IntSize(Int.MAX_VALUE, Int.MAX_VALUE), UiGlassBlurStrength.HIGH).reason)
        assertEquals(ReaderMenuGlassReason.NOT_MEASURED,
            plan(IntSize.Zero, b, UiGlassBlurStrength.HIGH).reason)
        assertEquals(0, plan(t, b, UiGlassBlurStrength.OFF).totalPixels)
        for (reason in listOf(ReaderMenuGlassReason.UNSUPPORTED, ReaderMenuGlassReason.TRANSITION,
            ReaderMenuGlassReason.CONTRAST, ReaderMenuGlassReason.NO_SOURCE)) {
            val fallback = ReaderMenuGlassPlan.allocate(false, t, b, UiGlassBlurStrength.HIGH, reason)
            assertEquals(reason, fallback.reason)
            assertEquals(0, fallback.totalPixels)
        }
        // Fresh menu visibility is gated on both actual assigned slots; an
        // unmeasured first composition neither paints nor falls back early.
        val pending = ReaderMenuOpeningPhase.WAITING
        fun decision(phase: ReaderMenuOpeningPhase, p: ReaderMenuGlassPlan,
            topReady: Boolean = false, bottomReady: Boolean = false,
            unavailable: ReaderMenuGlassReason? = null) =
            readerMenuOpeningDecision(phase,unavailable,p,topReady,bottomReady)
        val unmeasured = ReaderMenuGlassPlan.allocateAdaptive(IntSize.Zero,b,
            UiGlassBlurStrength.HIGH,UiGlassBlurStrength.HIGH)
        val both = ReaderMenuGlassPlan.allocateAdaptive(t,b,
            UiGlassBlurStrength.HIGH,UiGlassBlurStrength.HIGH)
        val bottom = ReaderMenuGlassPlan.allocateAdaptive(t,b,
            UiGlassBlurStrength.OFF,UiGlassBlurStrength.HIGH)
        val top = ReaderMenuGlassPlan.allocateAdaptive(t,b,
            UiGlassBlurStrength.HIGH,UiGlassBlurStrength.OFF)
        // The first withheld layout may include requested passive hosts, but
        // measurement never grants any pixels or bypasses real readiness.
        assertEquals(0,unmeasured.totalPixels)
        for (slot in ReaderMenuGlassSlot.entries) {
            assertTrue(readerMenuMountSlot(pending,unmeasured,slot,true))
            assertFalse(readerMenuMountSlot(pending,unmeasured,slot,false))
            for (phase in listOf(ReaderMenuOpeningPhase.LEGACY_SOLID,ReaderMenuOpeningPhase.GLASS,
                ReaderMenuOpeningPhase.COMMIT_SOLID,ReaderMenuOpeningPhase.SOLID))
                assertFalse(readerMenuMountSlot(phase,unmeasured,slot,true))
            assertTrue(readerMenuMountSlot(pending,both,slot,true))
        }
        for (slot in ReaderMenuGlassSlot.entries) {
            assertTrue(readerMenuPrepareSlot(pending,true,unmeasured,slot,true))
            assertFalse(readerMenuPrepareSlot(pending,false,unmeasured,slot,true))
            assertFalse(readerMenuPrepareSlot(pending,true,unmeasured,slot,false))
            assertFalse(readerMenuPrepareSlot(ReaderMenuOpeningPhase.COMMIT_SOLID,true,unmeasured,slot,true))
        }
        assertTrue(readerMenuPreparedSlotsMatch(both,true,true))
        assertTrue(readerMenuPreparedSlotsMatch(top,true,false))
        assertTrue(readerMenuPreparedSlotsMatch(bottom,false,true))
        assertFalse(readerMenuPreparedSlotsMatch(unmeasured,true,true))
        assertFalse(readerMenuPreparedSlotsMatch(both,true,false))
        assertFalse(readerMenuPreparedSlotsMatch(top,true,true))
        assertFalse(readerMenuPreparedSlotsMatch(bottom,true,true))
        assertTrue(readerMenuPreparedRevisionsMatch(both,7L,7L))
        assertTrue(readerMenuPreparedRevisionsMatch(top,7L,null))
        assertTrue(readerMenuPreparedRevisionsMatch(bottom,null,7L))
        assertFalse(readerMenuPreparedRevisionsMatch(both,7L,8L))
        assertFalse(readerMenuPreparedRevisionsMatch(both,null,7L))
        assertFalse(readerMenuPreparedRevisionsMatch(top,7L,7L))
        assertFalse(readerMenuPreparedRevisionsMatch(unmeasured,null,null))
        assertFalse(readerMenuMountSlot(pending,bottom,ReaderMenuGlassSlot.TOP,false))
        assertTrue(readerMenuMountSlot(pending,bottom,ReaderMenuGlassSlot.BOTTOM,true))
        assertFalse(readerMenuMountSlot(pending,top,ReaderMenuGlassSlot.BOTTOM,false))
        assertTrue(readerMenuMountSlot(pending,top,ReaderMenuGlassSlot.TOP,true))
        assertEquals(pending,decision(pending,unmeasured,true,true))
        assertEquals(pending,decision(pending,both,false,false))
        assertEquals(pending,decision(pending,both,true,false))
        assertEquals(pending,decision(pending,both,false,true))
        assertEquals(ReaderMenuOpeningPhase.GLASS,decision(pending,both,true,true))
        assertEquals(ReaderMenuOpeningPhase.GLASS,decision(pending,bottom,false,true))
        assertEquals(ReaderMenuOpeningPhase.GLASS,decision(pending,top,true,false))
        assertEquals(pending,decision(pending,bottom,true,false))
        assertEquals(pending,decision(pending,top,false,true))
        for (reason in listOf(ReaderMenuGlassReason.CONTRAST,ReaderMenuGlassReason.DISABLED,
            ReaderMenuGlassReason.UNSUPPORTED,ReaderMenuGlassReason.NO_SOURCE)) {
            val absent = ReaderMenuGlassPlan.allocateAdaptive(t,b,
                UiGlassBlurStrength.HIGH,UiGlassBlurStrength.HIGH,reason)
            assertEquals(ReaderMenuOpeningPhase.COMMIT_SOLID,
                decision(pending,absent,true,true,reason))
            assertEquals(ReaderMenuOpeningPhase.SOLID,
                decision(ReaderMenuOpeningPhase.COMMIT_SOLID,absent))
        }
        val commitSolid = ReaderMenuOpeningPhase.COMMIT_SOLID
        assertEquals(commitSolid,decision(commitSolid,both,true,true))
        val timeout = ReaderMenuGlassPlan.allocateAdaptive(t,b,
            UiGlassBlurStrength.OFF,UiGlassBlurStrength.OFF,ReaderMenuGlassReason.INITIAL_TIMEOUT)
        assertEquals(ReaderMenuOpeningPhase.SOLID,decision(commitSolid,timeout))
        // A late optical capture cannot turn the intentional visible fallback
        // into a second presentation. A fresh open starts with WAITING again.
        assertEquals(ReaderMenuOpeningPhase.SOLID,
            decision(ReaderMenuOpeningPhase.SOLID,both,true,true))
        assertEquals(ReaderMenuOpeningPhase.LEGACY_SOLID,
            decision(ReaderMenuOpeningPhase.LEGACY_SOLID,both,true,true))
        assertEquals(ReaderMenuOpeningPhase.GLASS,
            decision(ReaderMenuOpeningPhase.GLASS,both,false,false))
        assertTrue(READER_MENU_MAX_INITIAL_WAIT_MS in 1L..1_000L)
        // Reversing a close after readiness commitment does not start a new
        // admission clock and cannot leave a still-hidden GLASS indefinitely.
        val start = 5_000L
        fun remaining(phase: ReaderMenuOpeningPhase, hidden: Boolean, closing: Boolean, now: Long) =
            readerMenuInitialWaitRemaining(phase,hidden,closing,start,now)
        val glass = ReaderMenuOpeningPhase.GLASS
        assertEquals(1_000L,remaining(pending,true,false,start))
        assertEquals(600L,remaining(glass,true,false,start+400))
        assertNull(remaining(glass,true,true,start+550))
        assertEquals(200L,remaining(glass,true,false,start+800))
        assertEquals(0L,remaining(glass,true,false,start+1000))
        assertEquals(0L,remaining(glass,true,false,start+3000))
        assertNull(remaining(glass,false,false,start+150))
        assertNull(remaining(pending,true,true,start+150))
        assertNull(remaining(ReaderMenuOpeningPhase.COMMIT_SOLID,true,false,start+200))
        assertNull(remaining(ReaderMenuOpeningPhase.LEGACY_SOLID,false,false,start))

        fun early(phase: ReaderMenuOpeningPhase = pending, hidden: Boolean = true,
            closing: Boolean = false, current: Boolean = true, now: Long = start+927,
            topSize: IntSize = t, bottomSize: IntSize = b,
            topStrength: UiGlassBlurStrength = UiGlassBlurStrength.HIGH,
            bottomStrength: UiGlassBlurStrength = UiGlassBlurStrength.HIGH,
            unavailable: ReaderMenuGlassReason? = null) =
            readerMenuEarlyMeasuredPlan(phase,hidden,closing,current,start,now,topSize,bottomSize,
                topStrength,bottomStrength,unavailable)
        assertEquals(both,early())
        assertEquals(bottom,early(topStrength = UiGlassBlurStrength.OFF))
        assertEquals(top,early(bottomStrength = UiGlassBlurStrength.OFF))
        assertNull(early(now=start+1000))
        assertNull(early(now=start+1001))
        assertNull(early(topSize=IntSize.Zero))
        assertNull(early(bottomSize=IntSize.Zero))
        assertNull(early(current=false))
        assertNull(early(hidden=false))
        assertNull(early(closing=true))
        assertNull(early(unavailable=ReaderMenuGlassReason.CONTRAST))
        assertNull(early(phase=ReaderMenuOpeningPhase.SOLID))
        assertNull(early(phase=ReaderMenuOpeningPhase.GLASS))

    }

    @Test fun explicitOpacityKeepsLegacyAndNeverReducesRequestedMinimum() {
        for ((surface, ink) in listOf(Color.White to Color.Black, Color.Black to Color.White)) {
            val style = AppDialogStyle(ink, surface, surface, surface, ink, ink, ink, ink,
                24.dp, 12.dp, FontFamily.Default, FontFamily.Default)
            assertEquals(readerMenuGlassTint(style, .45f), readerMenuGlassTint(style, .45f, null))
            for (requested in listOf(0, 40, 91, 99)) {
                val tint = checkNotNull(readerMenuGlassTint(style, .25f, requested))
                assertTrue(tint.alpha >= requested / 100f && tint.alpha < 1f)
                for (source in listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue)) {
                    val bg = tint.compositeOver(source).luminance()
                    val fg = ink.luminance()
                    assertTrue((maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f) >= 4.5f)
                }
            }
            assertNull(readerMenuGlassTint(style, .25f, 100))
            assertNull(readerMenuGlassTint(style.copy(secondaryText = surface), .25f, 0))
        }
        // Neutral body text can win the clearer tint while the owner's
        // dark blue accent remains independently readable over that tint.
        val base = AppDialogStyle(Color.Black,Color.White,Color.White,Color.White,
            Color.Black,Color.Black,Color.Black,Color.White,
            24.dp,12.dp,FontFamily.Default,FontFamily.Default)
        val blue = Color(0xff101040)
        val colored = base.copy(secondaryText=Color(0xff555555),accent=blue,onAccent=Color.White)
        val neutral = colored.copy(primaryText=Color.Black,secondaryText=Color.Black,
            accent=Color.Black,onAccent=Color.White)
        val oldClear = checkNotNull(readerMenuGlassAppearance(neutral,0f,0)).tint
        val original = checkNotNull(readerMenuGlassAppearance(colored,0f,0))
        assertTrue(original.tint.alpha > oldClear.alpha)
        val restored = checkNotNull(readerAdaptiveAppearance(colored,0))
        assertEquals(oldClear,restored.tint)
        assertEquals(blue,restored.style.accent)
        assertEquals(Color.White,restored.style.onAccent)
        assertEquals(oldClear,readerMenuGlassTint(restored.style,0f,0))
        // The identical blue is safe over the actual glass and the white
        // surface, but not over a distinct imported solid blue field.
        val unusualField = checkNotNull(readerAdaptiveAppearance(colored.copy(fieldSurface=blue),0))
        assertEquals(oldClear,unusualField.tint)
        assertNotEquals(blue,unusualField.style.accent)
        assertEquals(oldClear,readerMenuGlassTint(unusualField.style,0f,0))
        val unreadable = checkNotNull(readerAdaptiveAppearance(colored.copy(accent=Color.White),0))
        assertEquals(oldClear,unreadable.tint)
        assertNotEquals(Color.White,unreadable.style.accent)
        assertEquals(oldClear,readerMenuGlassTint(unreadable.style,0f,0))
        val accentLum = unreadable.style.accent.luminance()
        val pairedLum = unreadable.style.onAccent.luminance()
        assertTrue((maxOf(accentLum,pairedLum)+.05f)/(minOf(accentLum,pairedLum)+.05f) >= 4.5f)
        val plan = ReaderMenuGlassPlan.allocate(false, IntSize(900, 400), IntSize(900, 700),
            UiGlassBlurStrength.HIGH, ReaderMenuGlassReason.SOLID_OPACITY)
        assertEquals(0, plan.totalPixels)
        assertEquals(ReaderMenuGlassReason.SOLID_OPACITY, plan.reason)
        // Known bright source permits a zero tint; unknown source needs contrast.
        assertEquals(0f, checkNotNull(safeReaderGlassTint(Color.White, 0, listOf(Color.Black),
            sourceBackgrounds = listOf(Color.White))).alpha, .001f)
        assertTrue(checkNotNull(safeReaderGlassTint(Color.White, 0, listOf(Color.Black))).alpha > 0f)
        // A white glyph on its own black fill must not be tested against bare white.
        assertNotNull(safeReaderGlassTint(Color.White, 99, listOf(Color.Black),
            layeredControls = listOf(ReaderGlassControl(Color.White, Color.Black))))
    }

    @Test fun tintProtectsActualLightAndDarkInkWithoutOpaqueFake() {
        for ((surface, ink) in listOf(Color.White to Color.Black, Color.Black to Color.White)) {
            val style = AppDialogStyle(ink, surface, surface, surface, ink, ink, ink, ink,
                24.dp, 12.dp, FontFamily.Default, FontFamily.Default)
            val tint = checkNotNull(readerMenuGlassTint(style, .25f))
            assertTrue(tint.alpha < 1f)
            for (source in listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue)) {
                val bg = tint.compositeOver(source).luminance()
                val fg = ink.luminance()
                val ratio = (maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f)
                assertTrue("contrast=$ratio", ratio >= 4.5f)
            }
            assertNull(readerMenuGlassTint(style.copy(secondaryText = surface), .25f))
            assertFalse(checkNotNull(readerMenuGlassAppearance(style, .25f)).adjustedForeground)
            val marginal = style.copy(secondaryText = surface, accent = surface)
            for (requested in listOf<Int?>(null, 0, 40, 91, 99)) {
                val actual = checkNotNull(readerMenuGlassAppearance(marginal, .25f, requested))
                assertTrue(actual.adjustedForeground)
                assertEquals(style.surface, actual.style.surface)
                assertEquals(style.fieldSurface, actual.style.fieldSurface)
                assertEquals(ink, actual.style.primaryText)
                assertTrue(actual.tint.alpha < 1f)
                if (requested != null) assertTrue(actual.tint.alpha >= requested / 100f)
                for (source in listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue)) {
                    val bg = actual.tint.compositeOver(source).luminance()
                    for (foreground in listOf(actual.style.primaryText, actual.style.secondaryText, actual.style.accent)) {
                        val fg = foreground.compositeOver(actual.tint.compositeOver(source)).luminance()
                        assertTrue((maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f) >= 4.5f)
                    }
                }
            }
            assertNull(readerMenuGlassAppearance(marginal, .25f, 100))
        }
    }
}
