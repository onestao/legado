package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudPanelLayoutTest {

    @Test
    fun portraitCoverLeavesMeasuredSpaceForCueAndIdentity() {
        val result = ReadAloudPanelLayout.immersiveLayout(360f, 390f, 1f)
        assertEquals(false, result.inlineIdentity)
        assertEquals(false, result.textFirst)
        assertTrue(result.coverWidthDp <= 160f)
        assertTrue(390f - result.coverWidthDp / 0.75f >= 124f + 56f + 20f)
    }

    @Test
    fun smallerBodyUsesInlineCoverInsteadOfClippingCue() {
        val result = ReadAloudPanelLayout.immersiveLayout(350f, 240f, 1f)
        assertEquals(true, result.inlineIdentity)
        assertEquals(false, result.textFirst)
        assertTrue(result.coverWidthDp <= 68f)
        assertTrue(240f - result.coverWidthDp / 0.75f - 8f >= 94f)
    }

    @Test
    fun emergencyHeightAndFontScaleUseTextFirstScrollableLayout() {
        val result = ReadAloudPanelLayout.immersiveLayout(320f, 180f, 1.8f)
        assertEquals(true, result.inlineIdentity)
        assertEquals(true, result.textFirst)
        assertTrue(result.coverWidthDp > 0f)
    }

    @Test
    fun featureWidthsGrowWithFontScaleInsteadOfTruncatingTimerText() {
        assertEquals(76f, ReadAloudPanelLayout.featureMinWidth(1f))
        assertEquals(114f, ReadAloudPanelLayout.featureMinWidth(1.5f))
    }

    @Test
    fun sheetAnchorUsesDockUnlessInsufficientHeight() {
        assertEquals(200f, ReadAloudPanelLayout.sheetBottomGap(700f, 180f, 12f, false))
        assertEquals(100f, ReadAloudPanelLayout.sheetBottomGap(320f, 180f, 12f, false))
        assertEquals(12f, ReadAloudPanelLayout.sheetBottomGap(320f, 180f, 12f, true))
    }

    @Test
    fun everyCueChangeRequestsUiRebuild() {
        assertEquals(
            true,
            ReadAloudPanelLayout.playbackTargetChanged(
                currentCueIndex = 4,
                currentChapterIndex = 2,
                currentPlanKey = "plan",
                nextCueIndex = 5,
                nextChapterIndex = 2,
                nextPlanKey = "plan"
            )
        )
    }

    @Test
    fun phaseOnlyChangeKeepsExistingCueLayout() {
        assertEquals(
            false,
            ReadAloudPanelLayout.playbackTargetChanged(
                currentCueIndex = 5,
                currentChapterIndex = 2,
                currentPlanKey = "plan",
                nextCueIndex = 5,
                nextChapterIndex = 2,
                nextPlanKey = "plan"
            )
        )
    }

    @Test
    fun centeredItemNeedsNoScroll() {
        assertEquals(
            0f,
            ReadAloudPanelLayout.centeredScrollDelta(
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                itemOffset = 450,
                itemSize = 100
            )
        )
    }

    @Test
    fun itemBelowCenterScrollsForward() {
        assertEquals(
            350f,
            ReadAloudPanelLayout.centeredScrollDelta(
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                itemOffset = 800,
                itemSize = 100
            )
        )
    }

    @Test
    fun itemAboveCenterScrollsBackward() {
        assertEquals(
            -350f,
            ReadAloudPanelLayout.centeredScrollDelta(
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                itemOffset = 100,
                itemSize = 100
            )
        )
    }

    @Test
    fun contentPaddingUsesShiftedViewportCoordinates() {
        assertEquals(
            0f,
            ReadAloudPanelLayout.centeredScrollDelta(
                viewportStartOffset = -146,
                viewportEndOffset = 254,
                itemOffset = 4,
                itemSize = 100
            )
        )
    }
}
