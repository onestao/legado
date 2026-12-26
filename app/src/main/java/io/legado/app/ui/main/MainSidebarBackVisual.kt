package io.legado.app.ui.main

import kotlin.math.abs

/** Stable actual route identity, not an animation progress or a visible label. */
internal data class MainBackTarget(
    val route: MainRootBackRoute,
    val pageId: Int?,
    val folderId: Long?,
    val sidebarEpoch: Long
)

internal data class MainSidebarBackGeometry(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val closedOffset: Int
)

internal data class MainSidebarBackFrame(val translationX: Float, val scrimAlpha: Float)

/** Visual-only state for the existing real panel and existing clickable scrim. */
internal data class MainSidebarBackVisual(
    val epoch: Long,
    val geometry: MainSidebarBackGeometry,
    val openTranslationX: Float,
    val openScrimAlpha: Float
) {
    fun frame(progress: Float): MainSidebarBackFrame {
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        return MainSidebarBackFrame(
            openTranslationX + (geometry.closedOffset - openTranslationX) * p,
            openScrimAlpha * (1f - p)
        )
    }

    companion object {
        /** Do not steal the existing open animation or use a zero-size panel. */
        fun canStart(geometry: MainSidebarBackGeometry, translationX: Float, scrimAlpha: Float): Boolean =
            geometry.width > 0 && geometry.height > 0 && abs(geometry.closedOffset.toFloat()) >= geometry.width &&
                translationX.isFinite() && abs(translationX) <= 0.5f &&
                scrimAlpha.isFinite() && scrimAlpha in 0.999f..1f
    }
}
