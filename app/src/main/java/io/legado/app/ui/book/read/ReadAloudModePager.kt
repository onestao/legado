package io.legado.app.ui.book.read

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.collect

/** Pager presentation adapted from HapeLee/legado-with-MD3 b63553c9 ReadAloudPlayerScreen.
 * Selection always belongs to the existing player owner. Never requests playback or changes seek position. */
internal fun availableReadAloudModes(multiRole:Boolean):List<ReadAloudPlayerPanel.DisplayMode> = buildList {
    add(ReadAloudPlayerPanel.DisplayMode.Immersive)
    if(multiRole)add(ReadAloudPlayerPanel.DisplayMode.Scene)
    add(ReadAloudPlayerPanel.DisplayMode.Text)
}

@Composable
internal fun ReadAloudModePager(
    selected:ReadAloudPlayerPanel.DisplayMode,
    multiRole:Boolean,
    swipeEnabled:Boolean,
    animate:Boolean,
    onSelect:(ReadAloudPlayerPanel.DisplayMode)->Unit,
    modifier:Modifier=Modifier,
    content:@Composable (ReadAloudPlayerPanel.DisplayMode)->Unit
) {
    val modes=remember(multiRole){availableReadAloudModes(multiRole)}
    val normalized=selected.takeIf{it in modes}?:modes.first()
    key(modes) {
        val pager=rememberPagerState(initialPage=modes.indexOf(normalized),pageCount={modes.size})
        val currentSelection by rememberUpdatedState(normalized)
        val currentSelect by rememberUpdatedState(onSelect)
        val currentSwipeEnabled by rememberUpdatedState(swipeEnabled)
        var synchronizing by remember {mutableStateOf(false)}
        // Existing title chip clicks (including the owner's repeat-Scene full screen behavior)
        // are independent from a gesture that settles on a different page.
        LaunchedEffect(normalized,animate,swipeEnabled) {
            val destination=modes.indexOf(normalized)
            if(pager.currentPage!=destination || pager.settledPage!=destination || (!swipeEnabled && pager.isScrollInProgress)) {
                synchronizing=true
                try{
                    if(animate && swipeEnabled)pager.animateScrollToPage(destination) else pager.scrollToPage(destination)
                }finally{synchronizing=false}
            }
        }
        LaunchedEffect(pager) {
            snapshotFlow{pager.settledPage to pager.isScrollInProgress}.collect{(index,scrolling)->
                if(!scrolling && !synchronizing && currentSwipeEnabled) modes.getOrNull(index)?.takeIf{it!=currentSelection}?.let(currentSelect)
            }
        }
        HorizontalPager(state=pager,modifier=modifier.fillMaxSize().testTag("player-mode-pager"),
            userScrollEnabled=swipeEnabled,beyondViewportPageCount=0,key={modes[it].name}) { page->
            modes.getOrNull(page)?.let{content(it)}
        }
    }
}
