package io.legado.app.ui.main.my

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect

/** Seed before the first measure; only a real measured lazy item may be retained.
 * The exact logical query and mount token fence an old disposal/collector. */
@Composable
internal fun rememberMySettingsListState(
    presentation: MyPagePresentation,
    keys: List<String>
): LazyListState {
    val revision = presentation.revision
    return key(presentation, revision) {
        val seed = remember { presentation.position?.resolve(keys) }
        val state = remember { LazyListState(seed?.index ?: 0, seed?.offset ?: 0) }
        val owner = remember { Any() }
        fun capture() = state.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == state.firstVisibleItemIndex }
            ?.let { item ->
                (item.key as? String)?.let { MyPagePresentation.Position(
                    state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, it
                ) }
            }
        DisposableEffect(presentation, revision, owner) {
            presentation.attach(revision, owner)
            onDispose {
                capture()?.let { presentation.record(revision, owner, it) }
                presentation.detach(revision, owner)
            }
        }
        LaunchedEffect(presentation, revision, owner) {
            snapshotFlow { capture() }.collect { measured ->
                measured?.let { presentation.record(revision, owner, it) }
            }
        }
        state
    }
}
