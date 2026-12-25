package io.legado.app.ui.book.read

object ReadAloudPanelLayout {

    /** Values are constrained by the already-measured body, after bars, header and dock. */
    data class ImmersiveLayout(
        val inlineIdentity: Boolean,
        val textFirst: Boolean,
        val coverWidthDp: Float
    )

    fun immersiveLayout(widthDp: Float, heightDp: Float, fontScale: Float, textScalePercent: Int = 100): ImmersiveLayout {
        val width = widthDp.coerceAtLeast(0f)
        val height = heightDp.coerceAtLeast(0f)
        val scale = fontScale.coerceIn(1f, 2.5f)
        val bodyScale = scale * (ReadAloudPlayerTypography.clamp(textScalePercent) / 100f).coerceAtLeast(.8f)
        val cueBudget = 124f * bodyScale
        val identityBudget = 56f * scale
        val coverHeightBudget = (height - cueBudget - identityBudget - 20f).coerceAtLeast(0f)
        val verticalCoverWidth = minOf(160f, width * 0.48f, coverHeightBudget * 0.75f)
        if (verticalCoverWidth >= 76f) {
            return ImmersiveLayout(inlineIdentity = false, textFirst = false, coverWidthDp = verticalCoverWidth)
        }
        // When vertical cover is too expensive, compact identity shares a row; on extremely short
        // windows the spoken text comes first inside a single scroll viewport.
        val textFirst = height < 150f * maxOf(scale, bodyScale)
        val inlineCoverWidth = minOf(68f, width * 0.22f,
            ((height - 94f * bodyScale - 8f) * 0.75f).coerceAtLeast(34f))
        return ImmersiveLayout(
            inlineIdentity = true,
            textFirst = textFirst,
            coverWidthDp = inlineCoverWidth
        )
    }

    // Four compact native actions must fit a 360dp reader dock (including
    // its insets and padding). Larger text still scales the minimum and uses
    // the existing scroll fallback rather than clipping labels.
    fun featureMinWidth(fontScale: Float): Float = 64f * fontScale.coerceIn(1f, 2.5f)

    /**
     * Prefer a measured dock anchor. If the available height is insufficient, let the sheet overlap
     * the lower controls rather than constraining it to an unusably small clipped strip.
     */
    fun sheetBottomGap(
        viewportHeightDp: Float,
        controlsHeightDp: Float,
        bottomPaddingDp: Float,
        landscape: Boolean
    ): Float {
        val bottom = bottomPaddingDp.coerceIn(0f, viewportHeightDp.coerceAtLeast(0f))
        if (landscape) return bottom
        return minOf(
            controlsHeightDp.coerceAtLeast(0f) + bottom + 8f,
            (viewportHeightDp - 220f).coerceAtLeast(bottom)
        )
    }


    fun playbackTargetChanged(
        currentCueIndex: Int,
        currentChapterIndex: Int,
        currentPlanKey: String,
        nextCueIndex: Int,
        nextChapterIndex: Int,
        nextPlanKey: String
    ): Boolean {
        return currentCueIndex != nextCueIndex ||
                currentChapterIndex != nextChapterIndex ||
                currentPlanKey != nextPlanKey
    }

    fun centeredScrollDelta(
        viewportStartOffset: Int,
        viewportEndOffset: Int,
        itemOffset: Int,
        itemSize: Int
    ): Float {
        val viewportCenter = (viewportStartOffset + viewportEndOffset) / 2f
        val itemCenter = itemOffset + itemSize.coerceAtLeast(0) / 2f
        return itemCenter - viewportCenter
    }
}
