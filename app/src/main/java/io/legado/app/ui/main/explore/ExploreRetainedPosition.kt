package io.legado.app.ui.main.explore

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect

internal data class ExplorePositioned<T>(val state: T, val ready: Boolean)

/** Recreate each actual lazy state under its exact content identity. When the
 * model is temporarily empty, defer restoring until real items are available.
 * Loading/footer positions never overwrite the last measured content position. */
@Composable
internal fun rememberExploreListPosition(
    memory: ExplorePresentationMemory,
    scope: ExplorePresentationMemory.Scope,
    keys: List<String>
): ExplorePositioned<LazyListState> = key(memory, scope) {
    val seed = remember { memory.position(scope) }
    val initial = remember { seed?.resolve(keys) ?: ExplorePresentationMemory.Position(0) }
    val state = rememberLazyListState(initial.index, initial.offset)
    var ready by remember { mutableStateOf(seed == null || keys.isNotEmpty()) }
    LaunchedEffect(ready, keys.isNotEmpty()) {
        if (!ready && keys.isNotEmpty()) {
            val target = seed!!.resolve(keys)
            state.scrollToItem(target.index, target.offset)
            ready = true
        }
    }
    RetainExplorePosition(memory, scope, ready) {
        val index = state.firstVisibleItemIndex
        val itemKey = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
        if (itemKey != null && itemKey in keys) {
            ExplorePresentationMemory.Position(index, state.firstVisibleItemScrollOffset, itemKey)
        } else null
    }
    ExplorePositioned(state, ready)
}

@Composable
internal fun rememberExploreGridPosition(
    memory: ExplorePresentationMemory,
    scope: ExplorePresentationMemory.Scope,
    keys: List<String>
): ExplorePositioned<LazyGridState> = key(memory, scope) {
    val seed = remember { memory.position(scope) }
    val initial = remember { seed?.resolve(keys) ?: ExplorePresentationMemory.Position(0) }
    val state = rememberLazyGridState(initial.index, initial.offset)
    var ready by remember { mutableStateOf(seed == null || keys.isNotEmpty()) }
    LaunchedEffect(ready, keys.isNotEmpty()) {
        if (!ready && keys.isNotEmpty()) {
            val target = seed!!.resolve(keys)
            state.scrollToItem(target.index, target.offset)
            ready = true
        }
    }
    RetainExplorePosition(memory, scope, ready) {
        val index = state.firstVisibleItemIndex
        val itemKey = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
        if (itemKey != null && itemKey in keys) {
            ExplorePresentationMemory.Position(index, state.firstVisibleItemScrollOffset, itemKey)
        } else null
    }
    ExplorePositioned(state, ready)
}

@Composable
internal fun rememberExplorePagerPosition(
    memory: ExplorePresentationMemory,
    scope: ExplorePresentationMemory.Scope,
    pageCount: Int,
    hasRealBooks: Boolean
): ExplorePositioned<PagerState> = key(memory, scope) {
    val seed = remember { memory.position(scope) }
    val initial = remember {
        if (hasRealBooks) seed?.page(pageCount) ?: ExplorePresentationMemory.Position(0)
        else ExplorePresentationMemory.Position(0)
    }
    val state = rememberPagerState(initial.index, initial.fraction, pageCount = { pageCount })
    var ready by remember { mutableStateOf(seed == null || hasRealBooks) }
    LaunchedEffect(ready, hasRealBooks) {
        if (!ready && hasRealBooks) {
            val target = seed!!.page(pageCount)
            state.scrollToPage(target.index, target.fraction)
            ready = true
        }
    }
    RetainExplorePosition(memory, scope, ready && hasRealBooks) {
        if (state.currentPage < pageCount && state.layoutInfo.visiblePagesInfo.isNotEmpty()) {
            ExplorePresentationMemory.Position(index = state.currentPage, fraction = state.currentPageOffsetFraction)
        } else null
    }
    ExplorePositioned(state, ready)
}

/** A newer mount owns a scope before any prior deferred write can run.
 * Capture the last real measured snapshot before disposal, without storing
 * the Compose state/coordinates or running any asynchronous callback later. */
@Composable
private fun RetainExplorePosition(
    memory: ExplorePresentationMemory,
    scope: ExplorePresentationMemory.Scope,
    ready: Boolean,
    readPosition: () -> ExplorePresentationMemory.Position?
) {
    val owner = remember(memory, scope) { Any() }
    val latestReady by rememberUpdatedState(ready)
    val latestRead by rememberUpdatedState(readPosition)
    DisposableEffect(memory, scope, owner) {
        memory.acquire(scope, owner)
        onDispose {
            if (latestReady) latestRead()?.let { memory.save(scope, owner, it) }
            memory.release(scope, owner)
        }
    }
    LaunchedEffect(memory, scope, owner, ready) {
        if (ready) snapshotFlow { latestRead() }.collect { position ->
            position?.let { memory.save(scope, owner, it) }
        }
    }
}
