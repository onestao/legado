package io.legado.app.ui.main.explore

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.legado.app.ui.main.bookshelf.compose.DailyPageProgress
import io.legado.app.ui.main.bookshelf.compose.nativeActions
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyColumnItems
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import io.legado.app.R
import io.legado.app.data.entities.SearchBook
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.compose.BookListCardSurface
import io.legado.app.ui.main.bookshelf.compose.BookshelfListItemStyle
import io.legado.app.ui.main.bookshelf.compose.BookshelfListRenderConfig
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.widget.compose.BookCoverImage
import io.legado.app.ui.widget.compose.ComposeLazyListFastScroller
import io.legado.app.ui.widget.compose.SearchBookListItem
import io.legado.app.ui.widget.compose.SearchBookPreviewOverlay
import io.legado.app.ui.widget.compose.SearchBookPreviewState
import io.legado.app.ui.widget.image.CoverImageView

@Composable
internal fun ExploreModernListScreen(
    books: List<SearchBook>,
    layoutMode: Int,
    listItemStyle: Int,
    topPaddingPx: Int,
    scrollToTopSignal: Int,
    isLoading: Boolean,
    hasMore: Boolean,
    isInBookshelf: (SearchBook) -> Boolean,
    onBookClick: (SearchBook) -> Unit,
    onLoadMore: () -> Unit,
    onCanScrollBackwardChanged: (Boolean) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    presentationKey: String,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean,
    modifier: Modifier = Modifier,
    emptyMessage: String? = null,
    onRetry: (() -> Unit)? = null
) {
    if (layoutMode == 3) {
        ExploreModernGridScreen(
            books = books,
            topPaddingPx = topPaddingPx,
            scrollToTopSignal = scrollToTopSignal,
            isLoading = isLoading,
            hasMore = hasMore,
            onBookClick = onBookClick,
            onLoadMore = onLoadMore,
            onCanScrollBackwardChanged = onCanScrollBackwardChanged,
            fragment = fragment,
            lifecycle = lifecycle,
            presentation = presentation,
            presentationKey = presentationKey,
            interactive = interactive,
            interactionGeneration = interactionGeneration,
            canInteract = canInteract,
            modifier = modifier,
            emptyMessage = emptyMessage,
            onRetry = onRetry
        )
        return
    }
    val scope = ExplorePresentationMemory.Scope("modern-list", listOf(presentationKey))
    val positions = rememberExploreListPosition(presentation, scope,
        remember(books) { books.map { "${it.origin}|${it.bookUrl}" } })
    val listState = positions.state
    fun allowed() = interactive && canInteract()
    val topPadding = with(LocalDensity.current) { topPaddingPx.toDp() }
    val shouldLoadMore by remember(books, hasMore, isLoading, listState) {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= 0 && books.isNotEmpty() && hasMore && !isLoading && lastVisible >= books.lastIndex - 3
        }
    }
    val canScrollBackward by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
        }
    }
    val renderConfig = rememberBookshelfListRenderConfig()
    var previewState by remember(scope, interactionGeneration) { mutableStateOf<SearchBookPreviewState?>(null) }

    LaunchedEffect(shouldLoadMore, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && shouldLoadMore && allowed()) onLoadMore()
    }
    LaunchedEffect(canScrollBackward, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && allowed()) onCanScrollBackwardChanged(canScrollBackward)
    }
    LaunchedEffect(scrollToTopSignal, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && allowed() && presentation.shouldScrollToTop("modern", scrollToTopSignal)) {
            if (AppConfig.isEInkMode) {
                listState.scrollToItem(0)
            } else {
                listState.animateScrollToItem(0)
            }
            if (allowed()) presentation.didScrollToTop("modern", scrollToTopSignal)
        }
    }
    LaunchedEffect(interactive, interactionGeneration, scope) {
        if (!interactive) previewState = null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topPadding)
            .clipToBounds()
    ) {
        LazyColumn(
            state = listState,
            userScrollEnabled = interactive,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 8.dp,
                top = 8.dp,
                end = 8.dp,
                bottom = 86.dp
            ),
            verticalArrangement = Arrangement.spacedBy(if (listItemStyle == BookshelfListItemStyle.RoundedCard) 4.dp else 2.dp)
        ) {
            lazyColumnItems(
                items = books,
                key = { book -> "${book.origin}|${book.bookUrl}" },
                contentType = { "discover_book_$listItemStyle" }
            ) { book ->
                ExploreBookListItem(
                    book = book,
                    inBookshelf = isInBookshelf(book),
                    listItemStyle = listItemStyle,
                    renderConfig = renderConfig,
                    fragment = fragment,
                    lifecycle = lifecycle,
                    onClick = { if (allowed()) onBookClick(it) },
                    onPreview = { bounds ->
                        if (allowed()) previewState = SearchBookPreviewState(book, bounds)
                    }
                )
            }
            if (isLoading && books.isNotEmpty()) {
                item(key = "discover_loading_footer", contentType = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        DailyPageProgress(renderConfig.palette.accent)
                    }
                }
            }
        }
        if (books.isEmpty() && (isLoading || emptyMessage != null)) {
            DiscoverResultStatus(isLoading, emptyMessage, onRetry?.let { retry -> { if (allowed()) retry() } }, renderConfig, Modifier.align(Alignment.Center))
        }
        ComposeLazyListFastScroller(
            state = listState,
            enabled = interactive,
            modifier = Modifier.align(Alignment.CenterEnd)
        )
        SearchBookPreviewOverlay(
            state = previewState.takeIf { interactive },
            renderConfig = renderConfig,
            fragment = fragment,
            lifecycle = lifecycle,
            onDismissed = { if (allowed()) previewState = null },
            onOpen = { book ->
                if (allowed()) {
                    previewState = null
                    onBookClick(book)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun ExploreModernGridScreen(
    books: List<SearchBook>,
    topPaddingPx: Int,
    scrollToTopSignal: Int,
    isLoading: Boolean,
    hasMore: Boolean,
    onBookClick: (SearchBook) -> Unit,
    onLoadMore: () -> Unit,
    onCanScrollBackwardChanged: (Boolean) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    presentationKey: String,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean,
    modifier: Modifier = Modifier,
    emptyMessage: String? = null,
    onRetry: (() -> Unit)? = null
) {
    val scope = ExplorePresentationMemory.Scope("modern-grid", listOf(presentationKey))
    val positions = rememberExploreGridPosition(presentation, scope,
        remember(books) { books.map { "${it.origin}|${it.bookUrl}" } })
    val gridState = positions.state
    fun allowed() = interactive && canInteract()
    val topPadding = with(LocalDensity.current) { topPaddingPx.toDp() }
    val shouldLoadMore by remember(books, hasMore, isLoading, gridState) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= 0 && books.isNotEmpty() && hasMore && !isLoading && lastVisible >= books.lastIndex - 6
        }
    }
    val canScrollBackward by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 ||
                    gridState.firstVisibleItemScrollOffset > 0
        }
    }
    val renderConfig = rememberBookshelfListRenderConfig()
    var previewState by remember(scope, interactionGeneration) { mutableStateOf<SearchBookPreviewState?>(null) }

    LaunchedEffect(shouldLoadMore, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && shouldLoadMore && allowed()) onLoadMore()
    }
    LaunchedEffect(canScrollBackward, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && allowed()) onCanScrollBackwardChanged(canScrollBackward)
    }
    LaunchedEffect(scrollToTopSignal, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && allowed() && presentation.shouldScrollToTop("modern", scrollToTopSignal)) {
            if (AppConfig.isEInkMode) {
                gridState.scrollToItem(0)
            } else {
                gridState.animateScrollToItem(0)
            }
            if (allowed()) presentation.didScrollToTop("modern", scrollToTopSignal)
        }
    }
    LaunchedEffect(interactive, interactionGeneration, scope) {
        if (!interactive) previewState = null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topPadding)
            .clipToBounds()
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = gridState,
            userScrollEnabled = interactive,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 8.dp,
                top = 8.dp,
                end = 8.dp,
                bottom = 86.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                items = books,
                key = { book -> "${book.origin}|${book.bookUrl}" },
                contentType = { "discover_grid_book" }
            ) { book ->
                ExploreGridBookItem(
                    book = book,
                    renderConfig = renderConfig,
                    fragment = fragment,
                    lifecycle = lifecycle,
                    onClick = { if (allowed()) onBookClick(it) },
                    onPreview = { bounds ->
                        if (allowed()) previewState = SearchBookPreviewState(book, bounds)
                    }
                )
            }
            if (isLoading && books.isNotEmpty()) {
                item(key = "discover_grid_loading_footer", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        DailyPageProgress(renderConfig.palette.accent)
                    }
                }
            }
        }
        if (books.isEmpty() && (isLoading || emptyMessage != null)) {
            DiscoverResultStatus(isLoading, emptyMessage, onRetry?.let { retry -> { if (allowed()) retry() } }, renderConfig, Modifier.align(Alignment.Center))
        }
        SearchBookPreviewOverlay(
            state = previewState.takeIf { interactive },
            renderConfig = renderConfig,
            fragment = fragment,
            lifecycle = lifecycle,
            onDismissed = { if (allowed()) previewState = null },
            onOpen = { book ->
                if (allowed()) {
                    previewState = null
                    onBookClick(book)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun DiscoverResultStatus(
    loading: Boolean,
    emptyMessage: String?,
    onRetry: (() -> Unit)?,
    renderConfig: BookshelfListRenderConfig,
    modifier: Modifier = Modifier
) {
    val palette = renderConfig.palette
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (loading) DailyPageProgress(palette.accent, size = 30.dp)
        Text(
            if (loading) stringResource(R.string.loading) else emptyMessage.orEmpty(),
            color = palette.primaryText, fontFamily = palette.bodyFontFamily, fontSize = 16.sp, textAlign = TextAlign.Center
        )
        if (!loading && onRetry != null) {
            LegadoMiuixActionButton(stringResource(R.string.retry), palette.nativeActions(), onRetry,
                primary = true, minHeight = 48.dp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExploreGridBookItem(
    book: SearchBook,
    renderConfig: BookshelfListRenderConfig,
    fragment: Fragment,
    lifecycle: Lifecycle,
    onClick: (SearchBook) -> Unit,
    onPreview: (Rect?) -> Unit
) {
    val palette = renderConfig.palette
    var coverBounds by remember(book.bookUrl, book.origin, book.coverUrl) { mutableStateOf<Rect?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(book) },
                onLongClick = { onPreview(coverBounds) }
        )
    ) {
        Box {
            BookCoverImage(
                book = book,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f),
                style = CoverImageView.CoverStyle.GRID,
                loadOnlyWifi = AppConfig.loadCoverOnlyWifi,
                fragment = fragment,
                lifecycle = lifecycle,
                preferThumb = true,
                fillBounds = true,
                onBoundsChanged = { coverBounds = it }
            )
        }
        Text(
            text = book.name,
            color = palette.primaryText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = palette.titleFontFamily,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun ExploreBookListItem(
    book: SearchBook,
    inBookshelf: Boolean,
    listItemStyle: Int,
    renderConfig: BookshelfListRenderConfig,
    fragment: Fragment,
    lifecycle: Lifecycle,
    onClick: (SearchBook) -> Unit,
    onPreview: (Rect?) -> Unit
) {
    val rounded = listItemStyle == BookshelfListItemStyle.RoundedCard
    SearchBookListItem(
        book = book,
        inBookshelf = inBookshelf,
        rounded = rounded,
        renderConfig = renderConfig,
        fragment = fragment,
        lifecycle = lifecycle,
        onClick = { onClick(book) },
        onPreview = onPreview
    )
}
