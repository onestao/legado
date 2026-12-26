package io.legado.app.ui.book.read

import android.view.MotionEvent
import io.legado.app.lib.theme.UiGlassBlurStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudFloatingCapsuleTest {

    @Test
    fun `default anchor places capsule at bottom-right inside safe area`() {
        val (x, y) = ReadAloudCapsuleLogic.resolveAnchoredPosition(
            side = ReadAloudCapsuleLogic.DEFAULT_SIDE,
            yPercent = ReadAloudCapsuleLogic.DEFAULT_Y_PERCENT,
            screenWidth = 1080,
            screenHeight = 2400,
            insetLeft = 0,
            insetTop = 96,
            insetRight = 0,
            insetBottom = 120,
            capsuleWidth = 546,
            capsuleHeight = 150,
            sideMargin = 42,
            bottomMargin = 78
        )

        // maxX = 1080 - 546 - 42 = 492; minY = 138, maxY = 2052, 92% of 1914 = 1761 -> 1899
        assertEquals(492, x)
        assertEquals(1899, y)
    }

    @Test
    fun `menu avoid bounds push capsule upward only when overlapping`() {
        val avoidBounds = FloatBounds(left = 0f, top = 1600f, right = 1080f, bottom = 2300f)
        val shiftedY = ReadAloudCapsuleLogic.resolveAvoidedY(
            baseX = 492f,
            baseY = 1900f,
            capsuleWidthPx = 546f,
            capsuleHeightPx = 150f,
            minY = 120f,
            maxY = 2050f,
            avoidGapPx = 36f,
            avoidBounds = avoidBounds
        )
        assertEquals(1414f, shiftedY, 0.01f)

        val unaffectedY = ReadAloudCapsuleLogic.resolveAvoidedY(
            baseX = 492f,
            baseY = 800f,
            capsuleWidthPx = 546f,
            capsuleHeightPx = 150f,
            minY = 120f,
            maxY = 2050f,
            avoidGapPx = 36f,
            avoidBounds = avoidBounds
        )
        assertEquals(800f, unaffectedY, 0.01f)

        val clampedTopY = ReadAloudCapsuleLogic.resolveAvoidedY(
            baseX = 492f,
            baseY = 1900f,
            capsuleWidthPx = 546f,
            capsuleHeightPx = 150f,
            minY = 120f,
            maxY = 2050f,
            avoidGapPx = 36f,
            avoidBounds = FloatBounds(0f, 150f, 1080f, 2300f)
        )
        assertEquals(120f, clampedTopY, 0.01f)
    }

    @Test
    fun `popover opens above by default and flips below when near top`() {
        val normal = ReadAloudCapsuleLogic.resolvePopoverPlacement(
            capsuleLeftX = 492f,
            capsuleTopY = 1800f,
            capsuleWidthPx = 546f,
            capsuleHeightPx = 150f,
            popoverWidthPx = 654f,
            popoverHeightPx = 280f,
            gapPx = 24f,
            minSafeLeftX = 42f,
            maxSafeRightX = 1038f,
            minSafeTopY = 120f,
            maxSafeBottomY = 2200f
        )
        assertFalse(normal.below)
        assertEquals(384f, normal.x, 0.01f)
        assertEquals(1496f, normal.y, 0.01f)

        val nearTop = ReadAloudCapsuleLogic.resolvePopoverPlacement(
            capsuleLeftX = 42f,
            capsuleTopY = 200f,
            capsuleWidthPx = 546f,
            capsuleHeightPx = 150f,
            popoverWidthPx = 654f,
            popoverHeightPx = 280f,
            gapPx = 24f,
            minSafeLeftX = 42f,
            maxSafeRightX = 1038f,
            minSafeTopY = 120f,
            maxSafeBottomY = 2200f
        )
        assertTrue(nearTop.below)
        assertEquals(42f, nearTop.x, 0.01f)
        assertEquals(374f, nearTop.y, 0.01f)
    }

    @Test
    fun `timer cycles 0 to 15 to 30 to 60 to 0`() {
        assertEquals(15, ReadAloudCapsuleLogic.nextTimerMinute(0))
        assertEquals(30, ReadAloudCapsuleLogic.nextTimerMinute(15))
        assertEquals(60, ReadAloudCapsuleLogic.nextTimerMinute(30))
        assertEquals(0, ReadAloudCapsuleLogic.nextTimerMinute(60))
        assertEquals(30, ReadAloudCapsuleLogic.nextTimerMinute(20))
        assertEquals(0, ReadAloudCapsuleLogic.nextTimerMinute(90))
        assertEquals("定时 关", ReadAloudCapsuleLogic.formatTimerLabel(0))
        assertEquals("定时 30m", ReadAloudCapsuleLogic.formatTimerLabel(30))
    }

    @Test
    fun `speech rate stepping uses centered reciprocal main ladder without truncating saved advanced rate`() {
        assertEquals(50, ReadAloudCapsuleLogic.stepSpeechRate(50, -1))
        assertEquals(200, ReadAloudCapsuleLogic.stepSpeechRate(200, 1))
        assertEquals(105, ReadAloudCapsuleLogic.stepSpeechRate(100, 1))
        assertEquals(95, ReadAloudCapsuleLogic.stepSpeechRate(100, -1))
        assertEquals("0.50×", ReadAloudCapsuleLogic.formatSpeechRate(50))
        assertEquals("1.00×", ReadAloudCapsuleLogic.formatSpeechRate(100))
        assertEquals("0.25×", ReadAloudCapsuleLogic.formatSpeechRate(25))
        assertEquals("5.00×", ReadAloudCapsuleLogic.formatSpeechRate(500))
    }

    @Test
    fun `style and tone enums expose expected UI names and fallback defaults`() {
        assertEquals("极简按钮", ReadAloudCapsuleStyle.A_MINIMAL_3.label)
        assertEquals("快捷操作", ReadAloudCapsuleStyle.B1_COMPACT_4.label)
        assertEquals(
            ReadAloudCapsuleStyle.B1_COMPACT_4,
            ReadAloudCapsuleStyle.fromPref("unknown")
        )
        assertEquals(
            ReadAloudCapsuleStyle.A_MINIMAL_3,
            ReadAloudCapsuleStyle.fromPref("a_minimal_3")
        )
        assertEquals(
            ReadAloudCapsulePrimaryTone.SOFT,
            ReadAloudCapsulePrimaryTone.fromPref("invalid")
        )
    }

    @Test
    fun `panel phase transitions separate full panel chrome from system overlay suppression`() {
        val hidden = ReadAloudPlayerPanel.PanelPhase.Hidden
        val collapsed = ReadAloudPlayerPanel.PanelPhase.Collapsed
        val opening = ReadAloudPlayerPanel.PanelPhase.Opening
        val expanded = ReadAloudPlayerPanel.PanelPhase.Expanded

        assertFalse(ReadAloudCapsuleLogic.isFullPanelPhase(hidden))
        assertFalse(ReadAloudCapsuleLogic.isFullPanelPhase(collapsed))
        assertTrue(ReadAloudCapsuleLogic.isFullPanelPhase(opening))
        assertTrue(ReadAloudCapsuleLogic.isFullPanelPhase(expanded))

        assertFalse(ReadAloudCapsuleLogic.isOverlayPhase(hidden))
        assertTrue(ReadAloudCapsuleLogic.isOverlayPhase(collapsed))
        assertTrue(ReadAloudCapsuleLogic.isOverlayPhase(opening))
        assertTrue(ReadAloudCapsuleLogic.isOverlayPhase(expanded))

        assertFalse(ReadAloudCapsuleLogic.shouldSuppressSystemFloatingWindow(hidden, readBookForeground = true))
        assertTrue(ReadAloudCapsuleLogic.shouldSuppressSystemFloatingWindow(collapsed, readBookForeground = true))
        assertTrue(ReadAloudCapsuleLogic.shouldSuppressSystemFloatingWindow(expanded, readBookForeground = true))
        assertFalse(ReadAloudCapsuleLogic.shouldSuppressSystemFloatingWindow(collapsed, readBookForeground = false))

        assertEquals(collapsed, ReadAloudCapsuleLogic.resolveClosePhase(serviceRunning = true))
        assertEquals(hidden, ReadAloudCapsuleLogic.resolveClosePhase(serviceRunning = false))
    }

    @Test
    fun `touch routing passes through when popover closed and consumes outside tap to dismiss when open`() {
        val capsule = FloatBounds(500f, 1800f, 1000f, 1950f)
        val popover = FloatBounds(400f, 1480f, 1000f, 1770f)

        assertEquals(
            CollapsedTouchAction.PASS_THROUGH,
            ReadAloudCapsuleLogic.resolveTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 100f,
                y = 500f,
                capsuleBounds = capsule,
                quickPopoverVisible = false,
                quickPopoverBounds = popover
            )
        )
        assertEquals(
            CollapsedTouchAction.CONSUME,
            ReadAloudCapsuleLogic.resolveTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 700f,
                y = 1850f,
                capsuleBounds = capsule,
                quickPopoverVisible = false,
                quickPopoverBounds = popover
            )
        )
        assertEquals(
            CollapsedTouchAction.CONSUME,
            ReadAloudCapsuleLogic.resolveTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 600f,
                y = 1600f,
                capsuleBounds = capsule,
                quickPopoverVisible = true,
                quickPopoverBounds = popover
            )
        )
        assertEquals(
            CollapsedTouchAction.DISMISS_POPOVER_AND_CONSUME,
            ReadAloudCapsuleLogic.resolveTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 100f,
                y = 500f,
                capsuleBounds = capsule,
                quickPopoverVisible = true,
                quickPopoverBounds = popover
            )
        )
    }

    @Test
    fun `folded edge bubble tucks cleanly on either edge and centers vertically on capsule`() {
        val leftX = ReadAloudCapsuleLogic.resolveFoldedBubbleX(
            side = 0,
            screenWidthPx = 1080f,
            insetLeftPx = 0f,
            insetRightPx = 0f,
            bubbleWidthPx = 132f,
            tuckPx = 18f
        )
        val rightX = ReadAloudCapsuleLogic.resolveFoldedBubbleX(
            side = 1,
            screenWidthPx = 1080f,
            insetLeftPx = 0f,
            insetRightPx = 0f,
            bubbleWidthPx = 132f,
            tuckPx = 18f
        )
        val bubbleY = ReadAloudCapsuleLogic.resolveFoldedBubbleY(
            capsuleY = 1800f,
            capsuleHeightPx = 150f,
            bubbleHeightPx = 132f
        )
        assertEquals(-18f, leftX, 0.01f)
        assertEquals(966f, rightX, 0.01f)
        assertEquals(1809f, bubbleY, 0.01f)
    }

    @Test
    fun `pushing capsule past side margin triggers immediate fold on drag release`() {
        assertTrue(
            ReadAloudCapsuleLogic.shouldFoldOnDragRelease(
                dragX = 10f,
                minX = 42f,
                maxX = 492f,
                pushThresholdPx = 24f
            )
        )
        assertTrue(
            ReadAloudCapsuleLogic.shouldFoldOnDragRelease(
                dragX = 520f,
                minX = 42f,
                maxX = 492f,
                pushThresholdPx = 24f
            )
        )
        assertFalse(
            ReadAloudCapsuleLogic.shouldFoldOnDragRelease(
                dragX = 492f,
                minX = 42f,
                maxX = 492f,
                pushThresholdPx = 24f
            )
        )
    }

    @Test
    fun `reentry overlay policy restores bubble when service is running for the same book`() {
        assertEquals(
            ReentryOverlayAction.SHOW_FOLDED_CAPSULE,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = true,
                anyOverlayActive = false,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = false,
                autoFold = true
            )
        )
        assertEquals(
            ReentryOverlayAction.SHOW_EXPANDED_CAPSULE,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = true,
                anyOverlayActive = false,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = false,
                autoFold = false
            )
        )
        assertEquals(
            ReentryOverlayAction.SHOW_FULL_PANEL,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = true,
                anyOverlayActive = false,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = true,
                autoFold = true
            )
        )
        assertEquals(
            ReentryOverlayAction.REFRESH_EXISTING,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = true,
                anyOverlayActive = true,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = false,
                autoFold = true
            )
        )
        assertEquals(
            ReentryOverlayAction.NONE,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = false,
                anyOverlayActive = false,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = false,
                autoFold = true
            )
        )
        assertEquals(
            ReentryOverlayAction.NONE,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = false,
                matchesBook = true,
                anyOverlayActive = false,
                hasPendingExplicitOpen = false,
                autoExpandPlayer = false,
                autoFold = true
            )
        )
        assertEquals(
            ReentryOverlayAction.NONE,
            ReadAloudCapsuleLogic.resolveReentryOverlayAction(
                serviceRunning = true,
                matchesBook = true,
                anyOverlayActive = false,
                hasPendingExplicitOpen = true,
                autoExpandPlayer = false,
                autoFold = true
            )
        )
    }

    @Test
    fun `app-wide capsule attaches to non-reader screens only when enabled and service running`() {
        assertTrue(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "MainActivity",
                globalInAppEnabled = true,
                serviceRunning = true
            )
        )
        assertTrue(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "BookInfoActivity",
                globalInAppEnabled = true,
                serviceRunning = true
            )
        )
        assertFalse(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "ReadBookActivity",
                globalInAppEnabled = true,
                serviceRunning = true
            )
        )
        assertFalse(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "ReadAloudCapsuleStyleActivity",
                globalInAppEnabled = true,
                serviceRunning = true
            )
        )
        assertFalse(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "MainActivity",
                globalInAppEnabled = false,
                serviceRunning = true
            )
        )
        assertFalse(
            ReadAloudCapsuleLogic.shouldAttachAppWideCapsule(
                activitySimpleName = "MainActivity",
                globalInAppEnabled = true,
                serviceRunning = false
            )
        )
    }

    @Test
    fun `liquid glass overlay stays translucent and clearly separates soft vs accent tone alphas`() {
        // The in-reader palette and the real shell use this same optical
        // permission. Motion state cannot turn a ready static lens opaque,
        // while OFF/disabled/eInk/low-RAM policy still denies live rendering.
        UiGlassBlurStrength.entries.forEach { strength ->
            assertEquals(strength != UiGlassBlurStrength.OFF,
                capsuleLiveGlassAllowed(true, strength, true))
            assertFalse(capsuleLiveGlassAllowed(false, strength, true))
            assertFalse(capsuleLiveGlassAllowed(true, strength, false))
            assertFalse(capsuleLiveGlassAllowed(true, strength, true, requestedOpacity = 100))
            assertEquals(strength != UiGlassBlurStrength.OFF,
                capsuleLiveGlassAllowed(true, strength, true, requestedOpacity = 0))
        }
        val (lightTop, lightCenter, lightBottom) = ReadAloudCapsuleLogic.resolveGlassOverlayAlphas(
            glassActive = true,
            isLight = true
        )
        val (darkTop, darkCenter, darkBottom) = ReadAloudCapsuleLogic.resolveGlassOverlayAlphas(
            glassActive = true,
            isLight = false
        )
        assertTrue(lightTop <= 0.40f && lightCenter <= 0.25f && lightBottom <= 0.20f)
        assertTrue(darkTop <= 0.36f && darkCenter <= 0.25f && darkBottom <= 0.20f)

        val softDarkAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
            primaryTone = ReadAloudCapsulePrimaryTone.SOFT,
            glassActive = true,
            isLight = false
        )
        val accentDarkAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
            primaryTone = ReadAloudCapsulePrimaryTone.ACCENT,
            glassActive = true,
            isLight = false
        )
        val softLightAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
            primaryTone = ReadAloudCapsulePrimaryTone.SOFT,
            glassActive = true,
            isLight = true
        )
        val accentLightAlpha = ReadAloudCapsuleLogic.resolvePrimaryToneFillAlpha(
            primaryTone = ReadAloudCapsulePrimaryTone.ACCENT,
            glassActive = true,
            isLight = true
        )
        assertTrue(softDarkAlpha <= 0.40f)
        assertTrue(accentDarkAlpha >= 0.90f)
        assertTrue(accentDarkAlpha - softDarkAlpha >= 0.50f)
        assertTrue(accentLightAlpha - softLightAlpha >= 0.30f)
    }
}
