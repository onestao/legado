package io.legado.app.ui.main.explore

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabRowWithContour
import top.yukonga.miuix.kmp.anim.folmeSpring
import io.legado.app.ui.main.bookshelf.compose.DailyPageLayoutPolicy
import io.legado.app.ui.main.bookshelf.compose.DailyPageProgress
import io.legado.app.ui.main.bookshelf.compose.nativeActions
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import android.content.Context
import io.legado.app.R
import io.legado.app.data.entities.SearchBook
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiCorner
import io.legado.app.ui.main.bookshelf.compose.BookshelfListRenderConfig
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementMoreActionButton
import io.legado.app.ui.widget.compose.BookCoverImage
import io.legado.app.ui.widget.compose.SearchBookPreviewOverlay
import io.legado.app.ui.widget.compose.SearchBookPreviewState
import io.legado.app.ui.widget.compose.appSettingPanelBackground
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.image.CoverImageView
import kotlin.math.roundToInt

private const val BOOK_COVER_ASPECT_RATIO = 0.75f
private val DiscoverySuiteEmphasizedEasing = CubicBezierEasing(0.20f, 0.00f, 0.00f, 1.00f)

@Composable
internal fun DiscoverySuiteHomeScreen(
    selectedSuite: DiscoverySuite?,
    widgetBooks: Map<String, List<SearchBook>>,
    rankedWidgetBooks: Map<String, Map<String, List<SearchBook>>>,
    loadingWidgetIds: Set<String>,
    scrollToTopSignal: Int,
    onSuiteClick: () -> Unit,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    onTagClick: (DiscoverySuiteWidgetTarget) -> Unit,
    onRefreshWidget: (DiscoverySuiteWidget) -> Unit,
    onHorizontalLoadMore: (DiscoverySuiteWidget) -> Unit,
    onRankedLoadMore: (DiscoverySuiteWidget, DiscoverySuiteWidgetTarget) -> Unit,
    onCanScrollBackwardChanged: (Boolean) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val suiteIdentity = remember(selectedSuite) {
        listOf(selectedSuite?.id.orEmpty()) + selectedSuite?.widgets.orEmpty().flatMap { widget ->
            listOf(widget.id, widget.order.toString(), widget.type, widget.displayLimit.toString(),
                widget.targets.size.toString()) + widget.targets.flatMap { listOf(it.sourceUrl, it.tagUrl) }
        }
    }
    val outerScope = ExplorePresentationMemory.Scope("suite-outer", suiteIdentity)
    val positions = rememberExploreListPosition(presentation, outerScope,
        remember(selectedSuite) { selectedSuite?.widgets.orEmpty().map { it.id } })
    val listState = positions.state
    fun allowed() = interactive && canInteract()
    val guardedManage: () -> Unit = { if (allowed()) onSuiteClick() }
    val guardedBook: (SearchBook) -> Unit = { if (allowed()) onBookClick(it) }
    val guardedTag: (DiscoverySuiteWidgetTarget) -> Unit = { if (allowed()) onTagClick(it) }
    val guardedRefresh: (DiscoverySuiteWidget) -> Unit = { if (allowed()) onRefreshWidget(it) }
    val guardedHorizontal: (DiscoverySuiteWidget) -> Unit = { if (allowed()) onHorizontalLoadMore(it) }
    val guardedRanked: (DiscoverySuiteWidget, DiscoverySuiteWidgetTarget) -> Unit = { widget, target ->
        if (allowed()) onRankedLoadMore(widget, target)
    }
    val baseRenderConfig = rememberBookshelfListRenderConfig()
    val opacityMultiplier = selectedSuite?.opacityMultiplier ?: 1f
    val renderConfig = remember(context, baseRenderConfig, opacityMultiplier) {
        baseRenderConfig.withSuiteOpacityMultiplier(context, opacityMultiplier)
    }
    val bottomBarPadding = with(LocalDensity.current) {
        context.resources.getDimensionPixelSize(R.dimen.main_content_bottom_bar_padding).toDp()
    }
    val canScrollBackward by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    LaunchedEffect(canScrollBackward, interactive, interactionGeneration, positions.ready, outerScope) {
        if (positions.ready && allowed()) onCanScrollBackwardChanged(canScrollBackward)
    }
    LaunchedEffect(scrollToTopSignal, interactive, interactionGeneration, positions.ready, outerScope) {
        if (positions.ready && allowed() && presentation.shouldScrollToTop("suite", scrollToTopSignal)) {
            if (AppConfig.isEInkMode) {
                listState.scrollToItem(0)
            } else {
                listState.animateScrollToItem(0)
            }
            if (allowed()) presentation.didScrollToTop("suite", scrollToTopSignal)
        }
    }
    val guardedPreview: (SearchBook, Rect?) -> Unit = { book, bounds ->
        if (allowed()) onBookPreview(book, bounds)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = interactive,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = bottomBarPadding + 12.dp),
                content = {
                    if (selectedSuite == null) {
                        item(key = "suite_empty") {
                            DiscoverySuiteEmptyState(
                                title = context.getString(R.string.discovery_suite_empty_title),
                                summary = context.getString(R.string.discovery_suite_empty_summary),
                                action = context.getString(R.string.discovery_suite_manage),
                                renderConfig = renderConfig,
                                onActionClick = guardedManage
                            )
                        }
                    } else if (selectedSuite.widgets.isEmpty()) {
                        item(key = "suite_no_widgets") {
                            DiscoverySuiteEmptyState(
                                title = context.getString(R.string.discovery_suite_no_widgets_title),
                                summary = context.getString(R.string.discovery_suite_no_widgets_summary),
                                action = context.getString(R.string.discovery_suite_manage),
                                renderConfig = renderConfig,
                                onActionClick = guardedManage
                            )
                        }
                    } else {
                        selectedSuite.widgets.forEach { widget ->
                            item(key = widget.id) {
                                DiscoverySuiteAnimatedWidgetContainer(widgetKey = widget.id, interactive = interactive) {
                                    DiscoverySuiteWidgetSection(
                                        widget = widget,
                                        books = widgetBooks[widget.id].orEmpty(),
                                        rankedBooks = rankedWidgetBooks[widget.id].orEmpty(),
                                        isLoading = widget.id in loadingWidgetIds,
                                        renderConfig = renderConfig,
                                        onBookClick = guardedBook,
                                        onBookPreview = guardedPreview,
                                        onTagClick = guardedTag,
                                        onRefreshWidget = guardedRefresh,
                                        onHorizontalLoadMore = guardedHorizontal,
                                        onRankedLoadMore = guardedRanked,
                                        fragment = fragment,
                                        lifecycle = lifecycle,
                                        presentation = presentation,
                                        suiteId = selectedSuite.id,
                                        interactive = interactive,
                                        interactionGeneration = interactionGeneration,
                                        canInteract = canInteract
                                    )
                                }
                            }
                        }
                    }
                }
            )
        }

    }
}

/** The existing suite header, once, at its authored measured foreground anchor. */
@Composable
internal fun DiscoverySuiteHeader(
    selectedSuite: DiscoverySuite?,
    suites: List<DiscoverySuite>,
    selectedSuiteId: String,
    onSearchClick: () -> Unit,
    onSuiteClick: () -> Unit,
    onSuiteSelect: (DiscoverySuite) -> Unit,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean,
) {
    val context = LocalContext.current
    val baseRenderConfig = rememberBookshelfListRenderConfig()
    val opacityMultiplier = selectedSuite?.opacityMultiplier ?: 1f
    val renderConfig = remember(context, baseRenderConfig, opacityMultiplier) {
        baseRenderConfig.withSuiteOpacityMultiplier(context, opacityMultiplier)
    }
    Box(Modifier.fillMaxWidth().statusBarsPadding()) {
        DiscoverySuiteSearchBar(
            selectedSuiteId = selectedSuiteId,
            suites = suites,
            renderConfig = renderConfig,
            onSearchClick = { if (interactive && canInteract()) onSearchClick() },
            onSuiteClick = { if (interactive && canInteract()) onSuiteClick() },
            onSuiteSelect = { if (interactive && canInteract()) onSuiteSelect(it) },
            interactive = interactive,
            interactionGeneration = interactionGeneration,
            canInteract = canInteract,
        )
    }
}

/** A single actual full-page preview, preserving the original modal animation,
 * Back handler, dimensions and content; no second body/cover is rendered. */
@Composable
internal fun DiscoverySuitePreview(
    state: SearchBookPreviewState,
    fragment: Fragment,
    lifecycle: Lifecycle,
    onDismissed: () -> Unit,
    onOpen: (SearchBook) -> Unit,
) {
    SearchBookPreviewOverlay(
        state = state,
        renderConfig = rememberBookshelfListRenderConfig(),
        fragment = fragment,
        lifecycle = lifecycle,
        onDismissed = onDismissed,
        onOpen = onOpen,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DiscoverySuiteAnimatedWidgetContainer(
    widgetKey: String,
    interactive: Boolean,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val progress = remember(widgetKey) { Animatable(if (AppConfig.isEInkMode || !interactive) 1f else 0f) }
    val motion = if (rememberUiDesignSettings().engine == UiDesignEngine.MATERIAL_EXPRESSIVE)
        MaterialTheme.motionScheme.fastSpatialSpec<Float>() else folmeSpring(damping = 1f, response = 0.28f)
    LaunchedEffect(widgetKey, interactive) {
        if (AppConfig.isEInkMode || !interactive) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = motion
            )
        }
    }
    Box(
        modifier = Modifier.graphicsLayer {
            alpha = 0.88f + 0.12f * progress.value
            translationY = with(density) { 10.dp.toPx() } * (1f - progress.value)
        }
    ) {
        content()
    }
}

@Composable
private fun DiscoverySuiteSearchBar(
    selectedSuiteId: String,
    suites: List<DiscoverySuite>,
    renderConfig: BookshelfListRenderConfig,
    onSearchClick: () -> Unit,
    onSuiteClick: () -> Unit,
    onSuiteSelect: (DiscoverySuite) -> Unit,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean
) {
    val context = LocalContext.current
    val palette = renderConfig.palette
    val managementPalette = rememberAppManagementPalette()
    val currentSuite = suites.firstOrNull { it.id == selectedSuiteId }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = currentSuite?.displayName ?: stringResource(R.string.discovery),
                color = palette.primaryText,
                fontFamily = palette.titleFontFamily,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            key(interactive, interactionGeneration) { AppManagementMoreActionButton(
                actionsProvider = {
                    if (!interactive || !canInteract()) emptyList() else buildList {
                        add(AppManagementMenuAction(
                            text = context.getString(R.string.discovery_suite_manage), onClick = onSuiteClick))
                        suites.forEach { suite ->
                            add(AppManagementMenuAction(
                                text = suite.displayName, checked = suite.id == selectedSuiteId,
                                onClick = { onSuiteSelect(suite) }))
                        }
                    }
                },
                palette = managementPalette,
                contentDescription = context.getString(R.string.more_menu),
                tint = palette.primaryText,
                modifier = Modifier.size(48.dp)
            ) }
        }
        LegadoMiuixActionButton(
            text = context.getString(R.string.search_book_key), palette = palette.nativeActions(),
            onClick = onSearchClick, modifier = Modifier.fillMaxWidth(),
            minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

@Composable
private fun DiscoverySuiteEmptyState(
    title: String,
    summary: String,
    action: String,
    renderConfig: BookshelfListRenderConfig,
    onActionClick: () -> Unit
) {
    val palette = renderConfig.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = title,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.titleFontFamily,
            color = palette.primaryText
        )
        Text(
            text = summary,
            fontSize = 14.sp,
            fontFamily = palette.bodyFontFamily,
            color = palette.secondaryText
        )
        LegadoMiuixActionButton(
            text = action, palette = palette.nativeActions(), onClick = onActionClick,
            primary = true, minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
        )
    }
}

@Composable
private fun DiscoverySuiteWidgetSection(
    widget: DiscoverySuiteWidget,
    books: List<SearchBook>,
    rankedBooks: Map<String, List<SearchBook>>,
    isLoading: Boolean,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    onTagClick: (DiscoverySuiteWidgetTarget) -> Unit,
    onRefreshWidget: (DiscoverySuiteWidget) -> Unit,
    onHorizontalLoadMore: (DiscoverySuiteWidget) -> Unit,
    onRankedLoadMore: (DiscoverySuiteWidget, DiscoverySuiteWidgetTarget) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    suiteId: String,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean
) {
    val context = LocalContext.current
    val palette = renderConfig.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Text(
                text = widget.displayTitle(context),
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.titleFontFamily,
                color = palette.primaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        when {
            widget.type == DiscoverySuiteWidgetType.TagBar.value -> {
                if (widget.targets.isEmpty()) {
                    Text(
                        text = LocalContext.current.getString(R.string.discovery_suite_widget_pending),
                        fontSize = 14.sp,
                        fontFamily = palette.bodyFontFamily,
                        color = palette.secondaryText
                    )
                } else {
                    DiscoverySuiteTagBarWidget(
                        widget = widget,
                        renderConfig = renderConfig,
                        onTagClick = onTagClick
                    )
                }
            }
            widget.type == DiscoverySuiteWidgetType.RankButtons.value -> {
                if (widget.targets.isEmpty()) {
                    Text(
                        text = LocalContext.current.getString(R.string.discovery_suite_widget_pending),
                        fontSize = 14.sp,
                        fontFamily = palette.bodyFontFamily,
                        color = palette.secondaryText
                    )
                } else {
                    DiscoverySuiteRankButtonsWidget(
                        widget = widget,
                        renderConfig = renderConfig,
                        onTagClick = onTagClick
                    )
                }
            }
            widget.type == DiscoverySuiteWidgetType.RankedList.value -> {
                if (widget.targets.isEmpty()) {
                    Text(
                        text = LocalContext.current.getString(R.string.discovery_suite_widget_pending),
                        fontSize = 14.sp,
                        fontFamily = palette.bodyFontFamily,
                        color = palette.secondaryText
                    )
                } else if (isLoading && rankedBooks.isEmpty()) {
                    DiscoveryWidgetStatus(loading = true, palette = palette)
                } else {
                    DiscoverySuiteRankedListWidget(
                        widget = widget,
                        rankedBooks = rankedBooks,
                        renderConfig = renderConfig,
                        onBookClick = onBookClick,
                        onBookPreview = onBookPreview,
                        onLoadMore = { target -> onRankedLoadMore(widget, target) },
                        fragment = fragment,
                        lifecycle = lifecycle,
                        presentation = presentation,
                        suiteId = suiteId,
                        interactive = interactive,
                        interactionGeneration = interactionGeneration,
                        canInteract = canInteract
                    )
                }
            }
            isLoading && books.isEmpty() -> DiscoveryWidgetStatus(loading = true, palette = palette)
            books.isEmpty() -> {
                if (widget.targets.isEmpty()) {
                    Text(stringResource(R.string.discovery_suite_widget_pending), color = palette.secondaryText,
                        fontSize = 14.sp, fontFamily = palette.bodyFontFamily)
                } else {
                    DiscoveryWidgetStatus(loading = false, palette = palette)
                    if (widget.type == DiscoverySuiteWidgetType.RandomBooks.value) {
                        DiscoverySuiteRefreshButton(renderConfig) { onRefreshWidget(widget) }
                    }
                }
            }
            widget.type == DiscoverySuiteWidgetType.HorizontalBooks.value -> DiscoverySuiteHorizontalBooksWidget(
                widget = widget,
                books = books,
                renderConfig = renderConfig,
                onBookClick = onBookClick,
                onBookPreview = onBookPreview,
                onLoadMore = { onHorizontalLoadMore(widget) },
                fragment = fragment,
                lifecycle = lifecycle,
                presentation = presentation,
                suiteId = suiteId,
                interactive = interactive,
                interactionGeneration = interactionGeneration,
                canInteract = canInteract
            )
            widget.type == DiscoverySuiteWidgetType.WaterfallBooks.value -> DiscoverySuiteWaterfallBooksWidget(
                widget = widget,
                books = books,
                renderConfig = renderConfig,
                onBookClick = onBookClick,
                onBookPreview = onBookPreview,
                fragment = fragment,
                lifecycle = lifecycle
            )
            else -> DiscoverySuiteRandomBooksWidget(
                widget = widget,
                books = books,
                renderConfig = renderConfig,
                onBookClick = onBookClick,
                onBookPreview = onBookPreview,
                onRefreshClick = { onRefreshWidget(widget) },
                fragment = fragment,
                lifecycle = lifecycle
            )
        }
    }
}

@Composable
private fun DiscoveryWidgetStatus(loading: Boolean, palette: io.legado.app.ui.main.bookshelf.compose.BookshelfListPalette) {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) DailyPageProgress(palette.accent)
        Text(stringResource(if (loading) R.string.discovery_suite_widget_loading else R.string.content_empty),
            fontSize = 14.sp, fontFamily = palette.bodyFontFamily, color = palette.secondaryText)
    }
}

@Composable
private fun DiscoverySuiteWaterfallBooksWidget(
    widget: DiscoverySuiteWidget,
    books: List<SearchBook>,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val displayBooks = remember(widget.id, books) {
        books.take(WATERFALL_WIDGET_DISPLAY_COUNT)
    }
    val columns = remember(displayBooks) {
        displayBooks.withIndex().partition { it.index % 2 == 0 }.let { (left, right) ->
            listOf(left.map { it.value }, right.map { it.value })
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        columns.forEach { columnBooks ->
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                columnBooks.forEach { book ->
                    DiscoverySuiteWaterfallBookCard(
                        book = book,
                        renderConfig = renderConfig,
                        onBookClick = onBookClick,
                        onBookPreview = onBookPreview,
                        fragment = fragment,
                        lifecycle = lifecycle
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiscoverySuiteWaterfallBookCard(
    book: SearchBook,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val palette = renderConfig.palette
    var coverBounds by remember(book.displayKey()) { mutableStateOf<Rect?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.actionRadius))
            .combinedClickable(
                onClick = { onBookClick(book) },
                onLongClick = { onBookPreview(book, coverBounds) }
            )
            .padding(bottom = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(BOOK_COVER_ASPECT_RATIO)
        ) {
            BookCoverImage(
                book = book,
                modifier = Modifier.fillMaxSize(),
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
            modifier = Modifier.padding(top = 8.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.titleFontFamily,
            color = palette.primaryText
        )
        val meta = listOf(book.author, book.originName)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                modifier = Modifier.padding(top = 3.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
    }
}

@Composable
private fun DiscoverySuiteHorizontalBooksWidget(
    widget: DiscoverySuiteWidget,
    books: List<SearchBook>,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    onLoadMore: () -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    suiteId: String,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean
) {
    val displayBooks = remember(widget.id, books) {
        books.take(HORIZONTAL_WIDGET_MAX_RENDER_COUNT)
    }
    val scope = ExplorePresentationMemory.Scope("suite-horizontal", listOf(suiteId, widget.id,
        widget.type, widget.displayLimit.toString()) + widget.targets.flatMap { listOf(it.sourceUrl, it.tagUrl) })
    val positions = rememberExploreListPosition(presentation, scope,
        remember(widget.id, displayBooks) { displayBooks.map { "${widget.id}|${it.suiteStableKey()}" } })
    val rowState = positions.state
    val shouldLoadMore by remember(displayBooks, rowState) {
        derivedStateOf {
            val lastVisibleIndex = rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisibleIndex >= 0 && displayBooks.isNotEmpty() && lastVisibleIndex >= displayBooks.lastIndex - 4
        }
    }
    LaunchedEffect(shouldLoadMore, displayBooks.size, interactive, interactionGeneration, positions.ready, scope) {
        if (positions.ready && shouldLoadMore && interactive && canInteract()) onLoadMore()
    }
    LazyRow(
        state = rowState,
        userScrollEnabled = interactive,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(start = 0.dp, end = 8.dp)
    ) {
        itemsIndexed(
            items = displayBooks,
            key = { _, book -> "${widget.id}|${book.suiteStableKey()}" }
        ) { _, book ->
            DiscoverySuiteCoverBookItem(
                book = book,
                rank = null,
                modifier = Modifier.width(74.dp),
                renderConfig = renderConfig,
                onBookClick = onBookClick,
                onBookPreview = onBookPreview,
                fragment = fragment,
                lifecycle = lifecycle
            )
        }
    }
}

@Composable
private fun DiscoverySuiteRandomBooksWidget(
    widget: DiscoverySuiteWidget,
    books: List<SearchBook>,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    onRefreshClick: () -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val displayBooks = remember(widget.id, books) {
        books.take(RANDOM_WIDGET_DISPLAY_COUNT)
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        DiscoverySuiteCoverGrid(
            books = displayBooks,
            maxCount = RANDOM_WIDGET_DISPLAY_COUNT,
            rankStart = null,
            renderConfig = renderConfig,
            onBookClick = onBookClick,
            onBookPreview = onBookPreview,
            fragment = fragment,
            lifecycle = lifecycle
        )
        DiscoverySuiteRefreshButton(
            renderConfig = renderConfig,
            onClick = onRefreshClick
        )
    }
}

@Composable
private fun DiscoverySuiteTagBarWidget(
    widget: DiscoverySuiteWidget,
    renderConfig: BookshelfListRenderConfig,
    onTagClick: (DiscoverySuiteWidgetTarget) -> Unit
) {
    val palette = renderConfig.palette
    val radiusPx = with(LocalDensity.current) { palette.actionRadius.toPx() }
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(end = 8.dp)
    ) {
        items(
            items = widget.targets,
            key = { "${it.sourceUrl}|${it.tagUrl}" }
        ) { target ->
            if (renderConfig.panelImage == null) LegadoMiuixActionButton(
                text = target.title.compactTagTitle(),
                palette = palette.nativeActions(), onClick = { onTagClick(target) },
                minWidth = 0.dp, minHeight = 48.dp, insidePadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            )
            else Box(
                Modifier.heightIn(min = 48.dp).appSettingPanelBackground(
                    normalColor = palette.rowColor, panelImage = renderConfig.panelImage,
                    borderColor = palette.borderColor, radiusPx = radiusPx
                ).clickable { onTagClick(target) }.padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(target.title.compactTagTitle(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontFamily = palette.bodyFontFamily, color = palette.primaryText, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun DiscoverySuiteRankButtonsWidget(
    widget: DiscoverySuiteWidget,
    renderConfig: BookshelfListRenderConfig,
    onTagClick: (DiscoverySuiteWidgetTarget) -> Unit
) {
    val palette = renderConfig.palette
    val radiusPx = with(LocalDensity.current) { palette.actionRadius.toPx() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        widget.targets.take(RANK_BUTTON_MAX_COUNT).chunked(3).forEach { rowTargets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowTargets.forEach { target ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 54.dp)
                            .appSettingPanelBackground(
                                normalColor = palette.rowColor,
                                panelImage = renderConfig.panelImage,
                                borderColor = palette.borderColor,
                                radiusPx = radiusPx
                            )
                            .clickable { onTagClick(target) }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = target.title.compactTagTitle(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 15.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = palette.bodyFontFamily,
                            color = palette.primaryText
                        )
                    }
                }
                repeat(3 - rowTargets.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverySuiteRankedListWidget(
    widget: DiscoverySuiteWidget,
    rankedBooks: Map<String, List<SearchBook>>,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    onLoadMore: (DiscoverySuiteWidgetTarget) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle,
    presentation: ExplorePresentationMemory,
    suiteId: String,
    interactive: Boolean,
    interactionGeneration: Long,
    canInteract: () -> Boolean
) {
    val palette = renderConfig.palette
    val targets = remember(widget.targets) {
        widget.targets
            .filter { it.sourceUrl.isNotBlank() && it.tagUrl.isNotBlank() }
            .take(RANKED_LIST_MAX_TARGET_COUNT)
    }
    if (targets.isEmpty()) return
    val targetKeys = targets.map { it.deckKey() }
    val rankScope = ExplorePresentationMemory.Scope("suite-rank", listOf(suiteId, widget.id,
        widget.type, widget.displayLimit.toString()) + targetKeys)
    fun pagerScope(targetKey: String) =
        ExplorePresentationMemory.Scope("suite-rank-page", rankScope.identity + targetKey)
    var selectedTargetIndex by rememberSaveable(suiteId, widget.id, targetKeys) {
        mutableStateOf(presentation.selectedTarget(rankScope, targetKeys)?.let(targetKeys::indexOf)
            ?.takeIf { it >= 0 } ?: 0)
    }
    val selectedTarget = targets[selectedTargetIndex.coerceIn(0, targets.lastIndex)]
    LaunchedEffect(rankScope, selectedTarget.deckKey(), interactive, interactionGeneration) {
        if (interactive && canInteract()) presentation.selectTarget(rankScope, selectedTarget.deckKey())
    }
    val selectedBooks = rankedBooks[selectedTarget.deckKey()].orEmpty()
    val pages = remember(selectedTarget.deckKey(), selectedBooks) {
        selectedBooks
            .chunked(RANKED_LIST_PAGE_BOOK_COUNT)
            .ifEmpty { listOf(emptyList()) }
    }
    val positions = rememberExplorePagerPosition(presentation, pagerScope(selectedTarget.deckKey()),
        pages.size, selectedBooks.isNotEmpty())
    val pagerState = positions.state
    fun chooseTarget(index: Int) {
        if (!interactive || !canInteract() || index !in targets.indices || index == selectedTargetIndex) return
        val key = targets[index].deckKey()
        presentation.reset(pagerScope(key))
        presentation.selectTarget(rankScope, key)
        selectedTargetIndex = index
    }
    val shouldLoadMore by remember(selectedTarget.deckKey(), pages.size, selectedBooks.size, pagerState) {
        derivedStateOf {
            selectedBooks.isNotEmpty() && pagerState.layoutInfo.visiblePagesInfo.isNotEmpty() &&
                pagerState.currentPage >= pages.lastIndex - 2
        }
    }
    LaunchedEffect(selectedTarget.deckKey(), shouldLoadMore, pages.size, selectedBooks.size, interactive, interactionGeneration, positions.ready) {
        if (positions.ready && shouldLoadMore && interactive && canInteract()) onLoadMore(selectedTarget)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val selectedIndex = selectedTargetIndex.coerceIn(0, targets.lastIndex)
        val labels = targets.map { it.title.compactTagTitle() }
        val fontScale = LocalDensity.current.fontScale
        val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
        if (useMiuix) {
            MiuixTabRowWithContour(
                tabs = labels, selectedTabIndex = selectedIndex, onTabSelected = ::chooseTarget,
                modifier = Modifier.fillMaxWidth(),
                height = (52f * fontScale.coerceAtLeast(1f)).dp,
                minWidth = (76f * fontScale.coerceAtLeast(1f)).dp,
                maxWidth = (160f * fontScale.coerceAtLeast(1f)).dp,
                itemSpacing = 4.dp,
                colors = MiuixTabRowDefaults.tabRowColors(
                    backgroundColor = Color(palette.rowColor), contentColor = palette.primaryText,
                    selectedBackgroundColor = palette.accent,
                    selectedContentColor = palette.nativeActions().onAccent
                )
            )
        } else {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIndex,
                containerColor = Color(palette.rowColor),
                contentColor = palette.accent,
                edgePadding = 0.dp,
                indicator = { TabRowDefaults.PrimaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(selectedIndex, matchContentSize = true),
                    color = palette.accent) }
            ) {
                labels.forEachIndexed { index, label ->
                    Tab(
                        selected = index == selectedIndex, onClick = { chooseTarget(index) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        selectedContentColor = palette.accent, unselectedContentColor = palette.secondaryText,
                        text = { Text(label, fontFamily = palette.bodyFontFamily, maxLines = 2) }
                    )
                }
            }
        }
        val rowHeight = DailyPageLayoutPolicy.rankingRowHeight(RANKED_LIST_ROW_HEIGHT.value, fontScale).dp
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = interactive,
            modifier = Modifier
                .fillMaxWidth()
                .height(rowHeight * RANKED_LIST_PAGE_BOOK_COUNT + (2 * (RANKED_LIST_PAGE_BOOK_COUNT - 1)).dp)
        ) { page ->
            val books = pages.getOrNull(page).orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (books.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowHeight),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = LocalContext.current.getString(R.string.discovery_suite_widget_pending),
                            fontSize = 14.sp,
                            fontFamily = palette.bodyFontFamily,
                            color = palette.secondaryText
                        )
                    }
                } else {
                    books.forEachIndexed { index, book ->
                        DiscoverySuiteRankedListBookRow(
                            rank = page * RANKED_LIST_PAGE_BOOK_COUNT + index + 1,
                            rowHeight = rowHeight,
                            book = book,
                            renderConfig = renderConfig,
                            onBookClick = onBookClick,
                            onBookPreview = onBookPreview,
                            fragment = fragment,
                            lifecycle = lifecycle
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiscoverySuiteRankedListBookRow(
    rank: Int,
    rowHeight: androidx.compose.ui.unit.Dp,
    book: SearchBook,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val palette = renderConfig.palette
    var coverBounds by remember(book.displayKey()) { mutableStateOf<Rect?>(null) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight)
            .clip(RoundedCornerShape(palette.actionRadius))
            .combinedClickable(
                onClick = { onBookClick(book) },
                onLongClick = { onBookPreview(book, coverBounds) }
            )
            .padding(horizontal = 2.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            modifier = Modifier.width(32.dp),
            fontSize = if (rank <= 3) 25.sp else 23.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.titleFontFamily,
            color = if (rank <= 3) palette.accent else palette.primaryText.copy(alpha = 0.88f)
        )
        Box(
                modifier = Modifier
                    .width(40.dp)
                    .aspectRatio(BOOK_COVER_ASPECT_RATIO)
                    .onGloballyPositioned { coordinates ->
                        coverBounds = coordinates.boundsInRoot()
                    }
        ) {
            BookCoverImage(
                book = book,
                modifier = Modifier.fillMaxSize(),
                style = CoverImageView.CoverStyle.COMPACT,
                loadOnlyWifi = AppConfig.loadCoverOnlyWifi,
                fragment = fragment,
                lifecycle = lifecycle,
                preferThumb = true,
                fillBounds = true
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = book.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.titleFontFamily,
                color = palette.primaryText
            )
            val meta = listOf(book.author, book.originName, book.latestChapterTitle.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    modifier = Modifier.padding(top = 3.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontFamily = palette.bodyFontFamily,
                    color = palette.secondaryText
                )
            }
        }
    }
}

@Composable
private fun DiscoverySuiteCoverGrid(
    books: List<SearchBook>,
    maxCount: Int,
    rankStart: Int?,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val displayBooks = books.take(maxCount)
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        displayBooks.chunked(3).forEachIndexed { rowIndex, rowBooks ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                rowBooks.forEachIndexed { columnIndex, book ->
                    val rank = rankStart?.plus(rowIndex * 3 + columnIndex)
                    DiscoverySuiteFlippingCoverBookItem(
                        book = book,
                        rank = rank,
                        modifier = Modifier.weight(1f),
                        renderConfig = renderConfig,
                        onBookClick = onBookClick,
                        onBookPreview = onBookPreview,
                        fragment = fragment,
                        lifecycle = lifecycle
                    )
                }
                repeat(3 - rowBooks.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DiscoverySuiteFlippingCoverBookItem(
    book: SearchBook,
    rank: Int?,
    modifier: Modifier = Modifier,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    var frontBook by remember { mutableStateOf(book) }
    var backBook by remember { mutableStateOf<SearchBook?>(null) }
    val rotation = remember { Animatable(0f) }
    val cameraDistance = LocalDensity.current.density * 18f
    LaunchedEffect(book.displayKey()) {
        if (frontBook.displayKey() == book.displayKey()) {
            return@LaunchedEffect
        }
        if (AppConfig.isEInkMode) {
            frontBook = book
            backBook = null
            rotation.snapTo(0f)
            return@LaunchedEffect
        }
        backBook = book
        rotation.snapTo(0f)
        rotation.animateTo(
            targetValue = 180f,
            animationSpec = tween(durationMillis = 560, easing = DiscoverySuiteEmphasizedEasing)
        )
        frontBook = book
        backBook = null
        rotation.snapTo(0f)
    }
    val currentRotation = rotation.value
    val shownBook = if (currentRotation > 90f && backBook != null) backBook ?: frontBook else frontBook
    val visualRotation = if (currentRotation > 90f) currentRotation - 180f else currentRotation
    DiscoverySuiteCoverBookItem(
        book = shownBook,
        rank = rank,
        modifier = modifier.graphicsLayer {
            rotationY = visualRotation
            this.cameraDistance = cameraDistance
        },
        renderConfig = renderConfig,
        onBookClick = onBookClick,
        onBookPreview = onBookPreview,
        fragment = fragment,
        lifecycle = lifecycle
    )
}

@Composable
private fun DiscoverySuiteRefreshButton(
    renderConfig: BookshelfListRenderConfig,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    LegadoMiuixActionButton(
        text = stringResource(R.string.discovery_suite_refresh_batch), palette = palette.nativeActions(),
        onClick = onClick, modifier = Modifier.fillMaxWidth(), minHeight = 48.dp,
        insidePadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiscoverySuiteCoverBookItem(
    book: SearchBook,
    rank: Int?,
    modifier: Modifier = Modifier,
    renderConfig: BookshelfListRenderConfig,
    onBookClick: (SearchBook) -> Unit,
    onBookPreview: (SearchBook, Rect?) -> Unit,
    fragment: Fragment,
    lifecycle: Lifecycle
) {
    val palette = renderConfig.palette
    var coverBounds by remember(book.displayKey()) { mutableStateOf<Rect?>(null) }
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .aspectRatio(BOOK_COVER_ASPECT_RATIO)
                .onGloballyPositioned { coordinates ->
                    coverBounds = coordinates.boundsInRoot()
                }
                .combinedClickable(
                    onClick = { onBookClick(book) },
                    onLongClick = { onBookPreview(book, coverBounds) }
                )
        ) {
            BookCoverImage(
                book = book,
                modifier = Modifier.fillMaxSize(),
                style = CoverImageView.CoverStyle.GRID,
                loadOnlyWifi = AppConfig.loadCoverOnlyWifi,
                fragment = fragment,
                lifecycle = lifecycle,
                preferThumb = true,
                fillBounds = true
            )
            rank?.let {
                Box(
                    modifier = Modifier
                        .padding(7.dp)
                        .size(22.dp)
                        .align(Alignment.TopStart)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(palette.rowColor).copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = it.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.bodyFontFamily,
                        color = palette.accent
                    )
                }
            }
        }
    }
}

private fun String.compactTagTitle(): String {
    val value = trim()
    val index = value.lastIndexOf(" - ")
    return if (index >= 0 && index + 3 < value.length) {
        value.substring(index + 3)
    } else {
        value
    }.take(12)
}

private fun SearchBook.displayKey(): String {
    return "$origin|$bookUrl|${coverUrl.orEmpty()}"
}

/**
 * 稳定的列表 item key，口径与加载侧 distinctBy { suiteDeckKey() } 完全一致：
 * bookUrl 非空用 origin|bookUrl，否则退回 origin|name|author，避免空 bookUrl 撞 key。
 * 不含 index / 可变展示字段，合并回填或去重移位时不会被 Compose 误判为新 item。
 */
private fun SearchBook.suiteStableKey(): String {
    return when {
        bookUrl.isNotBlank() -> "$origin|$bookUrl"
        author.isNotBlank() -> "$origin|$name|$author"
        else -> "$origin|$name"
    }
}

private fun BookshelfListRenderConfig.withSuiteOpacityMultiplier(
    context: Context,
    multiplier: Float
): BookshelfListRenderConfig {
    val safeMultiplier = multiplier.coerceIn(1f, 4f)
    if (safeMultiplier <= 1.001f) return this
    return copy(
        palette = palette.copy(
            rowColor = palette.rowColor.withAlphaMultiplier(safeMultiplier),
            rowPressedColor = palette.rowPressedColor.withAlphaMultiplier(safeMultiplier),
            borderColor = palette.borderColor?.withAlphaMultiplier(safeMultiplier)
        ),
        panelImage = UiCorner.panelImageDrawable(
            context = context,
            radius = palette.panelRadiusPx,
            alphaMultiplier = safeMultiplier
        )
    )
}

private fun Int.withAlphaMultiplier(multiplier: Float): Int {
    val alpha = android.graphics.Color.alpha(this)
    if (alpha >= 255) return this
    val nextAlpha = (alpha * multiplier).roundToInt().coerceIn(alpha, 255)
    return (this and 0x00ffffff) or (nextAlpha shl 24)
}

private const val RANDOM_WIDGET_DISPLAY_COUNT = 6
private const val WATERFALL_WIDGET_DISPLAY_COUNT = 24
private const val HORIZONTAL_WIDGET_MAX_RENDER_COUNT = 72
private const val RANK_BUTTON_MAX_COUNT = 9
private const val RANKED_LIST_MAX_TARGET_COUNT = 9
private const val RANKED_LIST_PAGE_BOOK_COUNT = 4
private val RANKED_LIST_ROW_HEIGHT = 88.dp

private fun DiscoverySuiteWidget.displayTitle(context: Context): String {
    val title = title.trim()
    val addWidgetTitle = context.getString(R.string.discovery_suite_add_widget)
    if (title.isBlank() || title == addWidgetTitle) {
        return when (type) {
            DiscoverySuiteWidgetType.TagBar.value -> context.getString(R.string.discovery_suite_default_tag_bar_title)
            DiscoverySuiteWidgetType.HorizontalBooks.value -> context.getString(R.string.discovery_suite_widget_type_horizontal_books)
            DiscoverySuiteWidgetType.RankedList.value -> context.getString(R.string.discovery_suite_widget_type_ranked_list)
            DiscoverySuiteWidgetType.WaterfallBooks.value -> context.getString(R.string.discovery_suite_widget_type_waterfall_books)
            else -> context.getString(R.string.discovery_suite_default_random_title)
        }
    }
    if (type == DiscoverySuiteWidgetType.RankedList.value &&
        title == context.getString(R.string.discovery_suite_default_random_title)
    ) {
        return context.getString(R.string.discovery_suite_widget_type_ranked_list)
    }
    if (type == DiscoverySuiteWidgetType.WaterfallBooks.value &&
        title == context.getString(R.string.discovery_suite_default_random_title)
    ) {
        return context.getString(R.string.discovery_suite_widget_type_waterfall_books)
    }
    return title
}

private fun DiscoverySuiteWidgetTarget.deckKey(): String {
    return "$sourceUrl\n$tagUrl"
}
