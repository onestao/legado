package io.legado.app.ui.book.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.legado.app.R
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import io.legado.app.data.entities.SearchBook
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.compose.BookshelfListItemStyle
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.widget.compose.ComposeLazyListFastScroller
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.SearchBookListItem
import io.legado.app.ui.widget.compose.SearchBookPreviewOverlay
import io.legado.app.ui.widget.compose.SearchBookPreviewState
import io.legado.app.ui.widget.compose.AppPredictiveBackHandler
import io.legado.app.ui.widget.compose.SearchPreviewBackHost
import io.legado.app.utils.stableSearchBookKey

/**
 * 搜索结果列表的 Compose 实现，复用与发现页一致的 [BookListCardSurface] 卡片骨架与
 * [rememberBookshelfListRenderConfig] 主题色板，使搜索结果与发现/书架视觉统一、随主题走。
 */
@Composable
fun SearchResultScreen(
    books: List<SearchBook>,
    isLoading: Boolean,
    hasMore: Boolean,
    scrollToTopSignal: Int,
    bookshelfTick: Int,
    isInBookshelf: (SearchBook) -> Boolean,
    lifecycle: Lifecycle,
    onBookClick: (SearchBook) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    LegadoComposeTheme {
        val renderConfig = rememberBookshelfListRenderConfig()
        val rounded = AppConfig.bookshelfListItemStyle == BookshelfListItemStyle.RoundedCard
        val listState = rememberLazyListState()
        // A fresh search must not revive a preview from the previous result set.
        var previewState by remember(scrollToTopSignal) {
            mutableStateOf<SearchBookPreviewState?>(null, referentialEqualityPolicy())
        }
        val admittedPreview = previewState.takeIf { books.isNotEmpty() }
        SideEffect {
            if (books.isEmpty() && previewState != null) previewState = null
        }
        // Remains on this actual attached result-screen owner, even while the
        // nonempty-result subtree is replaced. Disabled is not removed: the
        // pinned AndroidX dispatcher can still deliver the old terminal here.
        val previewBackHost = remember { SearchPreviewBackHost() }
        val previewDestination = previewBackHost.destination(admittedPreview)
        val previewBack = AppPredictiveBackHandler(enabled = admittedPreview != null,
            destinationKey = previewDestination, motionEnabled = previewBackHost.motionReady(previewDestination),
            onBack = { previewBackHost.commit(previewDestination) })

        val shouldLoadMore by remember(books, hasMore, isLoading) {
            derivedStateOf {
                if (!hasMore || isLoading || books.isEmpty()) return@derivedStateOf false
                val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                last >= books.lastIndex - 2
            }
        }
        LaunchedEffect(shouldLoadMore) {
            if (shouldLoadMore) onLoadMore()
        }
        LaunchedEffect(scrollToTopSignal) {
            if (scrollToTopSignal > 0 && books.isNotEmpty()) listState.scrollToItem(0)
        }

        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (books.isEmpty()) {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (isLoading && !AppConfig.isEInkMode) CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                if (!isLoading) Icon(painterResource(R.drawable.ic_search), contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                Text(stringResource(if (isLoading) R.string.p4_searching_books else R.string.p4_no_books_found),
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
            }
        } else Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.p4_search_results_count, books.size), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (isLoading) {
                    if (!AppConfig.isEInkMode) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.p4_searching_books), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            Box(Modifier.weight(1f)) {
            Box(Modifier.fillMaxSize().testTag("search-book-preview-underlay")
                .then(if (admittedPreview != null) Modifier.semantics { hideFromAccessibility() } else Modifier)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 86.dp),
                verticalArrangement = Arrangement.spacedBy(if (rounded) 4.dp else 2.dp)
            ) {
                itemsIndexed(
                    items = books,
                    key = { _, book -> book.stableSearchBookKey() }
                ) { _, book ->
                    val inBookshelf = remember(book.bookUrl, bookshelfTick) { isInBookshelf(book) }
                    SearchBookListItem(
                        book = book,
                        inBookshelf = inBookshelf,
                        rounded = rounded,
                        renderConfig = renderConfig,
                        lifecycle = lifecycle,
                        showOriginCount = true,
                        onClick = { onBookClick(book) },
                        onPreview = { bounds ->
                            previewState = SearchBookPreviewState(book, bounds)
                        }
                    )
                }
            }
            ComposeLazyListFastScroller(
                state = listState,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
            }
            SearchBookPreviewOverlay(
                state = admittedPreview,
                renderConfig = renderConfig,
                fragment = null,
                lifecycle = lifecycle,
                onDismissed = { previewState = null },
                onOpen = { book ->
                    previewState = null
                    onBookClick(book)
                },
                modifier = Modifier.fillMaxSize(),
                predictiveBack = true,
                backHost = previewBackHost,
                hostedPreview = previewBack
            )
            } // result list and fast-scroller
        } // result status + list
        }
    }
}
