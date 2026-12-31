package io.legado.app.ui.main

import android.os.IBinder
import android.view.View
import android.view.ViewGroup

internal enum class MainPageForegroundRole { CHROME, MODAL }

/**
 * One authored real foreground, initially inside its permanent in-page anchor.
 * The anchor is not the foreground and retains its original constraints.
 * D2 may transfer the foreground only after the actual host has measured it,
 * preserving the anchor height/width and its original lifecycle/params.
 * Merely declaring a slot does not transfer it or suppress its native surface.
 */
internal data class MainPageForegroundSlot(
    val anchor: ViewGroup,
    val foreground: View,
    val setMaterialOwned: (Boolean) -> Unit,
    val role: MainPageForegroundRole = MainPageForegroundRole.CHROME
)

internal data class MainPageForegroundGeometry(
    val slot: MainPageForegroundSlot,
    val rawBounds: MainPageViewportRect?,
    val clippedBounds: MainPageViewportRect?,
    val verified: Boolean,
    val transferred: Boolean = false
)

internal data class MainPageViewportEntry(
    val page: View,
    val receipt: MainPageRenderLease,
    val rawPage: MainPageViewportRect,
    val clippedPage: MainPageViewportRect,
    val axisAligned: Boolean,
    /** null = no actual authored adapter (never an empty declared header). */
    val foreground: List<MainPageForegroundGeometry>?
)

/** One real source-coordinate transaction, NOT a second recorder/route. */
internal data class MainPageViewportTransaction(
    val source: View,
    val windowToken: IBinder,
    val viewport: MainPageViewportRect,
    val coversActualVisiblePagerChildren: Boolean,
    val pages: List<MainPageViewportEntry>
) {
    /** Necessary only, NOT proof of transfer, material or renderer visibility. */
    val hasCompleteForegroundGeometry: Boolean
        get() = coversActualVisiblePagerChildren && pages.isNotEmpty() && pages.all { page ->
            page.axisAligned && page.foreground?.let { slots ->
                slots.any { it.slot.role == MainPageForegroundRole.CHROME } &&
                    slots.all { it.verified }
            } == true
        }
}
