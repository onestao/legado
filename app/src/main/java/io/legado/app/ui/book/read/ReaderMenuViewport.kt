package io.legado.app.ui.book.read

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig

private const val MENU_BUTTONS_PER_PAGE = 4
internal fun readerMenuButtonsPerPage(widthDp: Float, fontScale: Float): Int {
    val minimumDp = if (fontScale > 1.3f) 88f else 64f
    return (widthDp / minimumDp).toInt().coerceIn(1, MENU_BUTTONS_PER_PAGE)
}

internal fun readerMenuTopSideInset(width:Dp,eInk:Boolean):Dp=when {
    eInk||width<320.dp -> 0.dp
    width<350.dp -> 4.dp
    else -> 12.dp
}

/** Exact width projection from the route's real Compose maxWidth and the
 * same unconsumed horizontal insets. Do not infer from Android display size,
 * an earlier menu, or the sibling reader page. All padding edges round
 * separately exactly as the actual Modifier.padding/widthIn nodes do. */
internal data class ReaderMenuViewportPolicy(
    val rootWidthPx:Int,val safeWidthPx:Int,val topCardWidthPx:Int,
    val bottomCardWidthPx:Int,val buttonGridWidthPx:Int
) {
    companion object {
        fun create(rootWidthPx:Int,leftInsetPx:Int,rightInsetPx:Int,density:Density,eInk:Boolean):ReaderMenuViewportPolicy? {
            if(rootWidthPx<=0||leftInsetPx<0||rightInsetPx<0||
                !density.density.isFinite()||density.density<=0f)return null
            val safe=(rootWidthPx.toLong()-leftInsetPx-rightInsetPx).coerceAtLeast(0).toInt()
            if(safe<=0)return null
            fun afterHorizontal(width:Int,padding:Dp)=with(density){
                (width.toLong()-2L*padding.roundToPx()).coerceAtLeast(0L).toInt()
            }
            val top=afterHorizontal(safe,readerMenuTopSideInset(with(density){safe.toDp()},eInk))
            val bottom=afterHorizontal(safe,16.dp).coerceAtMost(with(density){720.dp.roundToPx()})
            val grid=afterHorizontal(bottom,12.dp)
            if(top<=0||bottom<=0||grid<=0)return null
            return ReaderMenuViewportPolicy(rootWidthPx,safe,top,bottom,grid)
        }
    }
}

/** One actual responsive constraint owner for the real route. The existing
 * route ComposeView lives across close; its empty root scope can retain real
 * constraints, but hidden content has no controls, icon loads or material. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderMenuViewportHost(active:Boolean,content:@Composable (ReaderMenuViewportPolicy?)->Unit) {
    val density=LocalDensity.current
    val direction=LocalLayoutDirection.current
    var consumed by remember { mutableStateOf<WindowInsets>(WindowInsets(0,0,0,0)) }
    BoxWithConstraints(Modifier.fillMaxSize().onConsumedWindowInsetsChanged{consumed=it}) {
        if(active) {
            val remaining=WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).exclude(consumed)
            val policy=if(constraints.hasBoundedWidth)ReaderMenuViewportPolicy.create(
                constraints.maxWidth,remaining.getLeft(density,direction),
                remaining.getRight(density,direction),density,AppConfig.isEInkMode) else null
            content(policy)
        }
    }
}

/** The production route already has the exact responsive width. Verify the
 * actual inner constraints in the ordinary Layout phase. Only an unexpected
 * topology/constraint change requests the old actual-constraint fallback.
 * No second subcomposition or layout-to-state write on the matching path. */
@Composable
internal fun ReaderMenuWidthBox(
    modifier:Modifier,
    knownWidthPx:Int?,
    onWidthMismatch:(()->Unit)?=null,
    onActualViewport:(()->Unit)?=null,
    content:@Composable BoxScope.(Dp)->Unit
) {
    if(knownWidthPx==null) {
        BoxWithConstraints(modifier) {
            onActualViewport?.invoke()
            content(maxWidth)
        }
    } else {
        val width=with(LocalDensity.current){knownWidthPx.toDp()}
        Box(modifier.layout { measurable,constraints ->
            if(!constraints.hasBoundedWidth||constraints.maxWidth!=knownWidthPx)onWidthMismatch?.invoke()
            else onActualViewport?.invoke()
            val placeable=measurable.measure(constraints)
            layout(placeable.width,placeable.height){placeable.placeRelative(0,0)}
        }) { content(width) }
    }
}
