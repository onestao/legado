package io.legado.app.ui.book.toc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabRowDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.legado.app.R
import io.legado.app.ui.book.BookSecondaryUiPolicy
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.Bookmark
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isEpub
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.book.simulatedTotalChapterNum
import io.legado.app.help.config.AppConfig
import io.legado.app.help.exoplayer.ExoPlayerHelper
import io.legado.app.lib.theme.UiCorner
import io.legado.app.model.localBook.epubcore.facade.EpubChapterMetadata
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.AppManagementIconAction
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementMoreActionButton
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.ComposeLazyListFastScroller
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.appSettingPanelBackground
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.book.read.epub.EpubTocNavigationPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import java.util.concurrent.Callable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class TocPage {
    Chapters,
    Bookmarks
}

@Composable
fun TocComposeScreen(
    bookUrl: String,
    contentRefreshTick: Int,
    cacheRefreshTick: Int,
    viewModel: TocViewModel,
    onBack: () -> Unit,
    onBookLoaded: (Book) -> Unit,
    onOpenChapter: (Book, List<BookChapter>, BookChapter) -> Unit,
    onEditBookmark: (Bookmark, Int) -> Unit,
    onShowTocRule: (Book?) -> Unit,
    onUpdateToc: (Book) -> Unit,
    onExportBookmark: () -> Unit,
    onExportBookmarkMd: () -> Unit,
    onShowLog: () -> Unit
) {
    LegadoComposeTheme {
        val context = LocalContext.current
        val palette = rememberAppManagementPalette()
        var selectedPage by remember { mutableStateOf(TocPage.Chapters) }
        var searchQuery by remember { mutableStateOf("") }
        var refreshTick by remember { mutableIntStateOf(0) }
        var intentTick by remember { mutableIntStateOf(0) }
        var queryRevision by remember { mutableIntStateOf(0) }
        var chapterQueryRevision by remember { mutableIntStateOf(-1) }
        val gate = remember { TocSearchPublicationGate() }
        var committedBookTicket by remember { mutableStateOf<TocSearchBookTicket?>(null) }
        var committedProjection by remember { mutableStateOf<TocSearchRequest?>(null) }
        val manualScroll = remember { TocManualScrollOwner() }
        fun pageNow() = if (selectedPage == TocPage.Chapters) TocSearchPage.Chapters else TocSearchPage.Bookmarks
        fun inputNow() = TocSearchBookInput(bookUrl, refreshTick, contentRefreshTick)
        fun changeQuery(next: String) {
            if (searchQuery == next) return
            manualScroll.cancel()
            gate.queryOrPageChanged()
            searchQuery = next
            queryRevision++
            intentTick++
        }
        fun changePage(next: TocPage) {
            if (selectedPage == next) return
            manualScroll.cancel()
            gate.queryOrPageChanged()
            selectedPage = next
            intentTick++
        }
        fun refreshBook() {
            manualScroll.cancel()
            gate.refresh()
            refreshTick++
        }
        val observedInput = inputNow()
        // Read only the last committed lease during composition. A speculative
        // composition must never mutate the gate that owns currently shown rows.
        val bookTicket = committedBookTicket?.takeIf { it.input == observedInput }
        fun bookMatches() = bookTicket != null && gate.bookMatches(bookTicket, inputNow())
        var chapterPublication by remember { mutableStateOf<TocSearchPublication?>(null) }
        var bookmarkPublication by remember { mutableStateOf<TocSearchPublication?>(null) }
        val renderedChapters = chapterPublication
        val renderedBookmarks = bookmarkPublication
        // 字数仅是显示开关(值已在解析时入库到 chapter.wordCount)，用 Compose 状态即时切换，
        // 避免像替换/翻转那样触发整页 DB 重查 + 全量标题重建。
        var countWords by remember { mutableStateOf(AppConfig.tocCountWords) }
        var chapterList by remember { mutableStateOf<List<BookChapter>>(emptyList(), neverEqualPolicy()) }
        var visibleChapters by remember { mutableStateOf<List<BookChapter>>(emptyList(), neverEqualPolicy()) }
        var bookmarks by remember { mutableStateOf<List<Bookmark>>(emptyList(), neverEqualPolicy()) }
        var titleContext by remember { mutableStateOf<TocTitleContext?>(null) }
        var chapterTitleMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        var cacheFileNames by remember { mutableStateOf<Set<String>?>(null) }
        var chapterCacheMap by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
        var bookLoadFailed by remember { mutableStateOf(false) }
        var chapterLoadFailed by remember { mutableStateOf(false) }
        var bookmarkLoadFailed by remember { mutableStateOf(false) }
        var collapsedVolumeIndexes by remember { mutableStateOf<Set<Int>>(emptySet()) }
        val chapterListState = rememberLazyListState()
        val bookmarkListState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        fun launchManualScroll(block: suspend () -> Unit) {
            manualScroll.cancel()
            manualScroll.job = scope.launch { block() }
        }
        // 卷标题吸顶后会盖住其下章节，定位当前章时上移一个标题高度，让当前章露在标题下方。
        val volumeHeaderOffsetPx = with(LocalDensity.current) { -42.dp.roundToPx() }
        val hasVolumes by remember { derivedStateOf { chapterList.any { it.isVolume } } }
        val exportText = stringResource(R.string.export)
        val exportMdText = stringResource(R.string.export_md)
        val logText = stringResource(R.string.log)
        val chapterActionLabels = TocChapterActionLabels(
            txtTocRule = stringResource(R.string.txt_toc_rule),
            splitLongChapter = stringResource(R.string.split_long_chapter),
            reverseToc = stringResource(R.string.reverse_toc),
            useReplace = stringResource(R.string.use_replace),
            loadWordCount = stringResource(R.string.load_word_count),
            log = logText
        )

        val bookSnapshot by produceState<TocSearchBookSnapshot?>(initialValue = null, bookTicket) {
            val ticket = bookTicket ?: return@produceState
            if (!bookMatches()) return@produceState
            bookLoadFailed = false
            try {
                val loaded = withContext(Dispatchers.IO) {
                    ticket.input.bookUrl.takeIf { it.isNotBlank() }?.let { appDb.bookDao.getBook(it) }
                }
                if (!bookMatches()) return@produceState
                value = TocSearchBookSnapshot(ticket, loaded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!bookMatches()) return@produceState
                value = TocSearchBookSnapshot(ticket, null)
                bookLoadFailed = true
            }
        }
        val snapshot = bookSnapshot?.takeIf { bookTicket != null && it.ticket === bookTicket }
        val book = snapshot?.book
        val observedQuery = searchQuery
        val observedPage = pageNow()
        val observedIntent = intentTick // even q→blank→q before recomposition has a new lease
        val observedQueryRevision = queryRevision
        val projection = committedProjection?.takeIf {
            snapshot != null && gate.requestMatches(it, observedInput, snapshot, observedQuery, observedPage)
        }
        SideEffect {
            // Commit-bound admission. State publication schedules the next
            // composition/effect; handler revocation is still synchronous.
            if (observedIntent == intentTick && observedInput == inputNow() &&
                observedQuery == searchQuery && observedPage == pageNow()
            ) {
                val nextBook = gate.observeBook(observedInput)
                if (committedBookTicket !== nextBook) {
                    manualScroll.cancel()
                    committedBookTicket = nextBook
                }
                val nextRequest = snapshot?.takeIf { it.ticket === nextBook && bookSnapshot === it }?.let {
                    gate.observeRequest(nextBook, it, observedQuery, observedPage)
                }
                if (committedProjection !== nextRequest) {
                    manualScroll.cancel()
                    committedProjection = nextRequest
                }
            }
        }
        fun requestMatches(request: TocSearchRequest) = bookMatches() &&
            gate.requestMatches(request, inputNow(), bookSnapshot, searchQuery, pageNow())
        fun publicationMatches(publication: TocSearchPublication?) = bookMatches() &&
            gate.publicationMatches(publication, inputNow(), bookSnapshot, searchQuery, pageNow())
        fun chaptersCurrent() = pageNow() == TocSearchPage.Chapters && publicationMatches(renderedChapters)
        fun chaptersSucceeded() = chaptersCurrent() && !chapterLoadFailed
        fun bookmarksCurrent() = pageNow() == TocSearchPage.Bookmarks && publicationMatches(renderedBookmarks)

        LaunchedEffect(snapshot) {
            if (bookMatches() && bookSnapshot === snapshot) book?.let(onBookLoaded)
        }

        LaunchedEffect(snapshot) {
            if (!bookMatches() || bookSnapshot !== snapshot) return@LaunchedEffect
            titleContext = null
            val currentBook = book ?: return@LaunchedEffect
            val computed = try {
                withContext(Dispatchers.IO) {
                    TocTitleContext(
                        replaceRules = ContentProcessor.get(
                            currentBook.name,
                            currentBook.origin
                        ).getTitleReplaceRules(),
                        useReplace = AppConfig.tocUiUseReplace && currentBook.getUseReplaceRule(),
                        replaceBook = currentBook.toReplaceBook()
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (bookMatches() && bookSnapshot === snapshot) titleContext = computed
        }

        LaunchedEffect(projection, observedIntent) {
            val request = projection ?: return@LaunchedEffect
            if (request.page != TocSearchPage.Chapters || !requestMatches(request)) return@LaunchedEffect
            val currentBook = book ?: return@LaunchedEffect
            val query = request.query
            val collapseSnapshot = collapsedVolumeIndexes
            // Original chapter state lived across ordinary tab switches. Re-admit its stable
            // full/filter snapshot with a new row token, preserving fold and scroll position.
            // A pending blank-query toggle may have changed desired collapse, so recompute from
            // the retained full snapshot rather than reviving the old projection.
            if (!chapterLoadFailed && tocSearchCanReuseChapters(
                    chapterPublication, request, chapterQueryRevision, observedQueryRevision
                )
            ) {
                val fullSnapshot = chapterList
                val projected = try {
                    if (query.isBlank()) withContext(Dispatchers.Default) {
                        visibleChapters(fullSnapshot, query, collapseSnapshot)
                    } else visibleChapters
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (requestMatches(request)) {
                        val failed = gate.publish(request) ?: return@LaunchedEffect
                        manualScroll.cancel()
                        chapterList = emptyList()
                        visibleChapters = emptyList()
                        chapterLoadFailed = true
                        chapterQueryRevision = -1
                        chapterPublication = failed
                    }
                    return@LaunchedEffect
                }
                if (!requestMatches(request)) return@LaunchedEffect
                val published = gate.publish(request) ?: return@LaunchedEffect
                manualScroll.cancel()
                visibleChapters = projected
                chapterPublication = published
                return@LaunchedEffect
            }
            if (query.isNotBlank()) delay(180)
            if (!requestMatches(request)) return@LaunchedEffect
            chapterLoadFailed = false
            chapterQueryRevision = -1 // no success cache while a replacement load is pending
            // Video navigation needs the full list from the same observed load as search rows.
            val loaded = try {
                val end = currentBook.simulatedTotalChapterNum() - 1
                val (full, filtered) = withContext(Dispatchers.IO) {
                    appDb.runInTransaction(Callable {
                        val full = appDb.bookChapterDao.getChapterList(currentBook.bookUrl, 0, end)
                        full to if (query.isBlank()) full else
                            appDb.bookChapterDao.search(currentBook.bookUrl, query, 0, end)
                    })
                }
                if (!requestMatches(request)) return@LaunchedEffect
                withContext(Dispatchers.Default) {
                    val nextCollapsedIndexes = if (query.isBlank()) {
                        collapsedVolumeIndexesFor(filtered, currentBook.durChapterIndex)
                    } else collapseSnapshot
                    TocSearchLoadedChapters(
                        full, visibleChapters(filtered, query, nextCollapsedIndexes),
                        nextCollapsedIndexes, filtered.any { it.isVolume }
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestMatches(request)) {
                    val failed = gate.publish(request) ?: return@LaunchedEffect
                        manualScroll.cancel()
                    chapterList = emptyList()
                    visibleChapters = emptyList()
                    chapterLoadFailed = true
                    chapterQueryRevision = -1
                    chapterPublication = failed
                }
                return@LaunchedEffect
            }
            val (fullChapters, nextVisibleChapters, collapsedIndexes, nextHasVolumes) = loaded
            if (!requestMatches(request)) return@LaunchedEffect
            val published = gate.publish(request) ?: return@LaunchedEffect
            manualScroll.cancel()
            if (chapterPublication?.request?.snapshot !== request.snapshot) {
                chapterTitleMap = emptyMap()
                chapterCacheMap = emptyMap()
            }
            chapterList = fullChapters
            if (query.isBlank()) collapsedVolumeIndexes = collapsedIndexes
            visibleChapters = nextVisibleChapters
            chapterQueryRevision = observedQueryRevision
            chapterPublication = published
            if (
                selectedPage == TocPage.Chapters &&
                nextVisibleChapters.isNotEmpty() &&
                !chapterListState.isScrollInProgress
            ) {
                if (query.isBlank()) {
                    val pos = visiblePositionOf(nextVisibleChapters, currentBook.durChapterIndex)
                    if (!publicationMatches(published)) return@LaunchedEffect
                    chapterListState.scrollToItem(
                        pos.coerceIn(0, nextVisibleChapters.lastIndex),
                        if (nextHasVolumes) volumeHeaderOffsetPx else 0
                    )
                } else {
                    if (publicationMatches(published)) chapterListState.scrollToItem(0)
                }
            }
        }

        LaunchedEffect(snapshot, cacheRefreshTick) {
            if (!bookMatches() || bookSnapshot !== snapshot) return@LaunchedEffect
            val currentBook = book ?: return@LaunchedEffect
            cacheFileNames = null
            val computed = try {
                withContext(Dispatchers.IO) { BookHelp.getChapterFiles(currentBook) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (bookMatches() && bookSnapshot === snapshot) cacheFileNames = computed
        }

        LaunchedEffect(snapshot, renderedChapters, cacheFileNames, cacheRefreshTick) {
            if (!publicationMatches(renderedChapters)) return@LaunchedEffect
            val currentBook = book ?: return@LaunchedEffect
            val visibleSnapshot = visibleChapters
            val cacheSnapshot = cacheFileNames ?: return@LaunchedEffect
            if (visibleSnapshot.isEmpty()) {
                chapterCacheMap = emptyMap()
                return@LaunchedEffect
            }
            val computed = try {
                withContext(Dispatchers.IO) {
                    visibleSnapshot.associate { chapter ->
                        chapter.primaryStr() to isChapterCached(currentBook, chapter, cacheSnapshot)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyMap() }
            if (publicationMatches(renderedChapters)) chapterCacheMap = computed
        }

        LaunchedEffect(renderedChapters, titleContext) {
            if (!publicationMatches(renderedChapters)) return@LaunchedEffect
            val visibleSnapshot = visibleChapters
            val titleSnapshot = titleContext
            if (visibleSnapshot.isEmpty() || titleSnapshot == null) {
                chapterTitleMap = emptyMap()
                return@LaunchedEffect
            }
            val computed = try {
                withContext(Dispatchers.Default) {
                    visibleSnapshot.associate { chapter ->
                        chapter.primaryStr() to chapter.getDisplayTitle(
                            replaceRules = titleSnapshot.replaceRules,
                            useReplace = titleSnapshot.useReplace,
                            replaceBook = titleSnapshot.replaceBook
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyMap() }
            if (publicationMatches(renderedChapters)) chapterTitleMap = computed
        }

        LaunchedEffect(projection, observedIntent) {
            val request = projection ?: return@LaunchedEffect
            if (request.page != TocSearchPage.Bookmarks || !requestMatches(request)) return@LaunchedEffect
            val currentBook = book ?: return@LaunchedEffect
            val query = request.query
            if (query.isNotBlank()) delay(180)
            if (!requestMatches(request)) return@LaunchedEffect
            bookmarkLoadFailed = false
            val result = try {
                withContext(Dispatchers.IO) {
                    if (query.isBlank()) {
                        appDb.bookmarkDao.getByBook(currentBook.name, currentBook.author)
                    } else {
                        appDb.bookmarkDao.search(currentBook.name, currentBook.author, query)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestMatches(request)) {
                    val failed = gate.publish(request) ?: return@LaunchedEffect
                        manualScroll.cancel()
                    bookmarks = emptyList()
                    bookmarkLoadFailed = true
                    bookmarkPublication = failed
                }
                return@LaunchedEffect
            }
            if (!requestMatches(request)) return@LaunchedEffect
            val published = gate.publish(request) ?: return@LaunchedEffect
            manualScroll.cancel()
            bookmarks = result
            bookmarkPublication = published
            if (bookmarks.isNotEmpty()) {
                val pos = if (query.isBlank()) {
                    bookmarks.indexOfLast { it.chapterIndex < currentBook.durChapterIndex }.coerceAtLeast(0)
                } else 0
                if (publicationMatches(published)) bookmarkListState.scrollToItem(pos.coerceIn(0, bookmarks.lastIndex))
            }
        }

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 840.dp).fillMaxSize().background(Color.Transparent)
        ) {
            TocTopBar(
                selectedPage = selectedPage,
                searchQuery = searchQuery,
                onSearchQueryChange = ::changeQuery,
                onBack = onBack,
                onSelectPage = ::changePage,
                chapterActions = {
                    buildChapterActions(
                        book = book,
                        labels = chapterActionLabels,
                        onShowTocRule = { if (chaptersSucceeded()) onShowTocRule(book) },
                        onReverseToc = {
                            if (chaptersSucceeded()) viewModel.reverseToc {
                                refreshBook()
                                (context as? android.app.Activity)?.setResult(
                                    android.app.Activity.RESULT_OK,
                                    android.content.Intent()
                                        .putExtra("index", it.durChapterIndex)
                                        .putExtra("chapterPos", 0)
                                )
                            }
                        },
                        onToggleUseReplace = {
                            if (chaptersCurrent()) {
                                AppConfig.tocUiUseReplace = !AppConfig.tocUiUseReplace
                                refreshBook()
                            }
                        },
                        onToggleWordCount = {
                            if (chaptersCurrent()) {
                                AppConfig.tocCountWords = !AppConfig.tocCountWords
                                countWords = AppConfig.tocCountWords
                            }
                        },
                        onToggleSplitLongChapter = { targetBook ->
                            if (chaptersSucceeded()) {
                                targetBook.setSplitLongChapter(!targetBook.getSplitLongChapter())
                                onUpdateToc(targetBook)
                                refreshBook()
                            }
                        },
                        onShowLog = onShowLog
                    )
                },
                bookmarkActions = {
                    listOf(
                        AppManagementMenuAction(text = exportText, onClick = onExportBookmark),
                        AppManagementMenuAction(text = exportMdText, onClick = onExportBookmarkMd),
                        AppManagementMenuAction(text = logText, onClick = onShowLog)
                    )
                }
            )

            Box(modifier = Modifier.weight(1f)) {
                when (selectedPage) {
                    TocPage.Chapters -> {
                        when {
                            snapshot == null -> TocLoadingState()
                            bookLoadFailed -> TocEmptyState(stringResource(R.string.load_error_retry)) { if (bookMatches()) refreshBook() }
                            book == null -> TocEmptyState(text = stringResource(R.string.empty))
                            !chaptersCurrent() -> TocLoadingState()
                            chapterLoadFailed -> TocEmptyState(stringResource(R.string.load_error_retry)) { if (chaptersCurrent()) refreshBook() }
                            visibleChapters.isNotEmpty() -> {
                                TocChapterList(
                                    book = book,
                                    chapters = visibleChapters,
                                    chapterTitleMap = chapterTitleMap,
                                    collapsedVolumeIndexes = collapsedVolumeIndexes,
                                    chapterCacheMap = chapterCacheMap,
                                    countWords = countWords,
                                    hasVolumes = hasVolumes,
                                    listState = chapterListState,
                                    onToggleVolume = { chapter ->
                                        if (!chaptersCurrent() || !chapter.isVolume || searchQuery.isNotBlank()) return@TocChapterList
                                        val publication = renderedChapters ?: return@TocChapterList
                                        val update = gate.beginUpdate(publication) ?: return@TocChapterList
                                        val nextCollapsedVolumeIndexes = if (chapter.index in collapsedVolumeIndexes) {
                                            collapsedVolumeIndexes - chapter.index
                                        } else {
                                            collapsedVolumeIndexes + chapter.index
                                        }
                                        collapsedVolumeIndexes = nextCollapsedVolumeIndexes
                                        val fullSnapshot = chapterList
                                        val query = publication.request.query
                                        scope.launch {
                                            val projected = withContext(Dispatchers.Default) {
                                                visibleChapters(fullSnapshot, query, nextCollapsedVolumeIndexes)
                                            }
                                            if (publicationMatches(publication)) {
                                                val next = gate.publishUpdate(update) ?: return@launch
                                                manualScroll.cancel()
                                                visibleChapters = projected
                                                chapterPublication = next
                                            }
                                        }
                                    },
                                    onOpenChapter = { chapter ->
                                        if (chaptersCurrent()) book?.let { onOpenChapter(it, chapterList, chapter) }
                                    }
                                )
                            }
                            else -> TocEmptyState(text = stringResource(if (searchQuery.isNotBlank()) R.string.p4_toc_no_matches else R.string.empty))
                        }
                    }

                    TocPage.Bookmarks -> {
                        when {
                            snapshot == null -> TocLoadingState()
                            bookLoadFailed -> TocEmptyState(stringResource(R.string.load_error_retry)) { if (bookMatches()) refreshBook() }
                            book == null -> TocEmptyState(text = stringResource(R.string.empty))
                            !bookmarksCurrent() -> TocLoadingState()
                            bookmarkLoadFailed -> TocEmptyState(stringResource(R.string.load_error_retry)) { if (bookmarksCurrent()) refreshBook() }
                            bookmarks.isNotEmpty() -> {
                                TocBookmarkList(
                                    bookmarks = bookmarks,
                                    listState = bookmarkListState,
                                    onClick = { bookmark ->
                                        if (!bookmarksCurrent()) return@TocBookmarkList
                                        (context as? android.app.Activity)?.run {
                                            setResult(
                                                android.app.Activity.RESULT_OK,
                                                android.content.Intent()
                                                    .putExtra("index", bookmark.chapterIndex)
                                                    .putExtra("chapterPos", bookmark.chapterPos)
                                            )
                                            finish()
                                        }
                                    },
                                    onLongClick = { bookmark, index -> if (bookmarksCurrent()) onEditBookmark(bookmark, index) }
                                )
                            }
                            else -> TocEmptyState(text = stringResource(if (searchQuery.isNotBlank()) R.string.p4_toc_no_matches else R.string.p4_bookmarks_empty))
                        }
                    }
                }
            }

            if (selectedPage == TocPage.Chapters) {
                TocBottomBar(
                    book = book,
                    onCurrentClick = {
                        if (!chaptersCurrent()) return@TocBottomBar
                        book?.let { currentBook ->
                            // Explicit current-chapter navigation clears a filter that hides the target.
                            if (searchQuery.isNotBlank() && visibleChapters.none { it.index == currentBook.durChapterIndex }) {
                                changeQuery("") // invalidates old filter immediately; latest load positions at current chapter
                            } else launchManualScroll scroll@{
                                var publication = renderedChapters ?: return@scroll
                                if (!publicationMatches(publication)) return@scroll
                                if (visibleChapters.none { it.index == currentBook.durChapterIndex } && searchQuery.isBlank()) {
                                    val enclosingVolume = BookSecondaryUiPolicy.enclosingVolume(chapterList.filter { it.isVolume }.map { it.index }, currentBook.durChapterIndex)
                                    if (enclosingVolume != null && enclosingVolume in collapsedVolumeIndexes) {
                                        val update = gate.beginUpdate(publication) ?: return@scroll
                                        val desired = collapsedVolumeIndexes - enclosingVolume
                                        val projected = visibleChapters(chapterList, "", desired)
                                        val next = gate.publishUpdate(update) ?: return@scroll
                                        collapsedVolumeIndexes = desired
                                        visibleChapters = projected
                                        chapterPublication = next
                                        publication = next
                                    }
                                }
                                if (publicationMatches(publication) && visibleChapters.isNotEmpty()) chapterListState.scrollToItem(
                                    visiblePositionOf(visibleChapters, currentBook.durChapterIndex),
                                    if (hasVolumes) volumeHeaderOffsetPx else 0
                                )
                            }
                        }
                    },
                    onTopClick = {
                        if (chaptersCurrent()) launchManualScroll { if (chaptersCurrent() && visibleChapters.isNotEmpty()) chapterListState.scrollToItem(0) }
                    },
                    onBottomClick = {
                        if (chaptersCurrent()) launchManualScroll {
                            if (chaptersCurrent() && visibleChapters.isNotEmpty()) {
                                chapterListState.scrollToItem(visibleChapters.lastIndex)
                            }
                        }
                    }
                )
            }
        }
        } // centered, bounded content on wide screens
    }
}

@Composable
private fun TocLoadingState() {
    val palette = rememberAppManagementPalette()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!AppConfig.isEInkMode) CircularProgressIndicator(color = palette.settings.accent, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            Text(stringResource(R.string.p4_toc_loading), color = palette.settings.secondaryText)
        }
    }
}

@Composable
private fun TocEmptyState(text: String, onRetry: (() -> Unit)? = null) {
    val palette = rememberAppManagementPalette()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (onRetry != null) Modifier.clickable(onClick = onRetry) else Modifier)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        AppManagementCard(
            palette = palette,
            insidePadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
            drawPanelImage = true
        ) {
            Text(
                text = text,
                color = palette.settings.secondaryText,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = palette.settings.bodyFontFamily,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun TocTopBar(
    selectedPage: TocPage,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onSelectPage: (TocPage) -> Unit,
    chapterActions: @Composable () -> List<AppManagementMenuAction>,
    bookmarkActions: @Composable () -> List<AppManagementMenuAction>
) {
    val palette = rememberAppManagementPalette()
    val moreActions = if (selectedPage == TocPage.Bookmarks) {
        bookmarkActions()
    } else {
        chapterActions()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppManagementIconAction(
                iconRes = R.drawable.ic_arrow_back,
                contentDescription = stringResource(R.string.back),
                tint = palette.settings.primaryText,
                onClick = onBack
            )
            Text(
                text = stringResource(
                    if (selectedPage == TocPage.Bookmarks) R.string.bookmark else R.string.chapter_list
                ),
                color = palette.settings.primaryText,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.settings.titleFontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
            )
            AppManagementMoreActionButton(
                actionsProvider = { moreActions },
                palette = palette,
                contentDescription = stringResource(R.string.more_menu)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        TocSearchField(
            query = searchQuery,
            onQueryChange = onSearchQueryChange
        )
        Spacer(modifier = Modifier.height(8.dp))
        TocTabs(
            selectedPage = selectedPage,
            onSelectPage = onSelectPage,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TocSearchField(query: String, onQueryChange: (String) -> Unit) {
    val palette = rememberAppManagementPalette()
    OutlinedTextField(
        value = query, onValueChange = onQueryChange, singleLine = true,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        placeholder = { Text(stringResource(R.string.search), color = palette.settings.secondaryText) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = palette.settings.secondaryText) },
        trailingIcon = if (query.isNotBlank()) ({
            IconButton(onClick = { onQueryChange("") }) {
                Icon(painterResource(R.drawable.ic_clear), contentDescription = stringResource(R.string.clear), tint = palette.settings.primaryText)
            }
        }) else null,
        textStyle = TextStyle(color = palette.settings.primaryText, fontSize = 15.sp, fontFamily = palette.settings.bodyFontFamily),
        shape = RoundedCornerShape(palette.miuix.actionRadius ?: 12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = palette.settings.primaryText, unfocusedTextColor = palette.settings.primaryText,
            focusedContainerColor = Color(palette.settings.row), unfocusedContainerColor = Color(palette.settings.row),
            focusedBorderColor = palette.settings.accent, unfocusedBorderColor = palette.settings.border?.let { Color(it) } ?: palette.settings.secondaryText.copy(alpha = 0.35f),
            cursorColor = palette.settings.accent,
        ),
    )
}

@Composable
private fun TocTabs(selectedPage: TocPage, onSelectPage: (TocPage) -> Unit, modifier: Modifier = Modifier) {
    val palette = rememberAppManagementPalette()
    val labels = listOf(stringResource(R.string.chapter_list), stringResource(R.string.bookmark))
    val selected = if (selectedPage == TocPage.Chapters) 0 else 1
    val select: (Int) -> Unit = { onSelectPage(if (it == 0) TocPage.Chapters else TocPage.Bookmarks) }
    val useMiuix = AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
    if (useMiuix) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val width = ((maxWidth - 12.dp) / 2).coerceAtLeast(48.dp)
            MiuixTabRowWithContour(
                tabs = labels, selectedTabIndex = selected, onTabSelected = select,
                modifier = Modifier.fillMaxWidth(), height = (52 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp,
                minWidth = width, maxWidth = width, itemSpacing = 4.dp,
                colors = MiuixTabRowDefaults.tabRowColors(
                    backgroundColor = palette.miuix.surfaceVariant, contentColor = palette.miuix.primaryText,
                    selectedBackgroundColor = palette.miuix.accent, selectedContentColor = palette.miuix.onAccent,
                ),
            )
        }
    } else {
        PrimaryTabRow(
            selectedTabIndex = selected, modifier = modifier.fillMaxWidth(),
            containerColor = palette.miuix.surface, contentColor = palette.miuix.accent,
            indicator = { TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selected, matchContentSize = true),
                color = palette.miuix.accent,
            ) },
        ) {
            labels.forEachIndexed { index, label ->
                Tab(selected = selected == index, onClick = { select(index) },
                    modifier = Modifier.heightIn(min = 52.dp),
                    selectedContentColor = palette.miuix.accent, unselectedContentColor = palette.miuix.secondaryText,
                    text = { Text(label, maxLines = 2, fontSize = 15.sp) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TocChapterList(
    book: Book?,
    chapters: List<BookChapter>,
    chapterTitleMap: Map<String, String>,
    collapsedVolumeIndexes: Set<Int>,
    chapterCacheMap: Map<String, Boolean>,
    countWords: Boolean,
    hasVolumes: Boolean,
    listState: LazyListState,
    onToggleVolume: (BookChapter) -> Unit,
    onOpenChapter: (BookChapter) -> Unit
) {
    val palette = rememberAppManagementPalette()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            // 卷仍作为 lazy item 发射，保持索引与 visibleChapters 一一对应，滚动定位逻辑无需改动。
            chapters.forEach { chapter ->
                val key = "${chapter.bookUrl}|${chapter.index}|${chapter.url}"
                if (chapter.isVolume) {
                    stickyHeader(key = key, contentType = "volume") {
                        val canOpenChapter = EpubTocNavigationPolicy.canOpenParent(
                            isEpub = book?.isEpub == true,
                            isVolume = chapter.isVolume,
                            chapterUrl = chapter.url
                        )
                        TocVolumeHeaderRow(
                            palette = palette,
                            title = chapterTitleMap[chapter.primaryStr()] ?: chapter.title,
                            collapsed = collapsedVolumeIndexes.contains(chapter.index),
                            onClick = if (canOpenChapter) {
                                { onOpenChapter(chapter) }
                            } else {
                                { onToggleVolume(chapter) }
                            },
                            onToggle = if (canOpenChapter) {
                                { onToggleVolume(chapter) }
                            } else {
                                null
                            }
                        )
                    }
                } else {
                    item(key = key, contentType = "chapter") {
                        TocChapterRow(
                            palette = palette,
                            book = book,
                            chapter = chapter,
                            title = chapterTitleMap[chapter.primaryStr()] ?: chapter.title,
                            cached = chapterCacheMap[chapter.primaryStr()] ?: true,
                            countWords = countWords,
                            indented = hasVolumes,
                            onClick = { onOpenChapter(chapter) }
                        )
                    }
                }
            }
        }
        ComposeLazyListFastScroller(
            state = listState,
            modifier = Modifier.align(Alignment.CenterEnd)
        )
    }
}

@Composable
private fun TocVolumeHeaderRow(
    palette: AppManagementPalette,
    title: String,
    collapsed: Boolean,
    onClick: () -> Unit,
    onToggle: (() -> Unit)?
) {
    val occludingBackground = remember(palette.settings.page, palette.settings.row) {
        if (palette.settings.page.alpha < 0.98f) {
            Color(palette.settings.row)
        } else {
            palette.settings.page.copy(alpha = 1f)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 吸顶标题必须不透明，否则下方章节会从标题后透出；先铺不透明 page 底再叠强调色薄染。
            .zIndex(1f)
            .background(occludingBackground)
            .background(palette.settings.accent.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .padding(end = 10.dp)
                .size(width = 3.dp, height = 16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(palette.settings.accent)
        )
        Text(
            text = title,
            color = palette.settings.primaryText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = palette.settings.titleFontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (onToggle == null) {
            Icon(
                painter = painterResource(
                    id = if (collapsed) R.drawable.ic_expand_more else R.drawable.ic_expand_less
                ),
                contentDescription = null,
                tint = palette.settings.secondaryText,
                modifier = Modifier.size(20.dp)
            )
        } else {
            IconButton(
                onClick = onToggle,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    painter = painterResource(
                        id = if (collapsed) R.drawable.ic_expand_more else R.drawable.ic_expand_less
                    ),
                    contentDescription = null,
                    tint = palette.settings.secondaryText,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun TocChapterRow(
    palette: AppManagementPalette,
    book: Book?,
    chapter: BookChapter,
    title: String,
    cached: Boolean,
    countWords: Boolean,
    indented: Boolean,
    onClick: () -> Unit
) {
    val isCurrent = book?.durChapterIndex == chapter.index
    val currentLabel = stringResource(R.string.p4_current_chapter)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val rowBackground = when {
        isCurrent -> palette.settings.accent.copy(alpha = 0.14f)
        pressed -> Color(palette.settings.rowPressed)
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics { if (isCurrent) stateDescription = currentLabel }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            // 当前章/按压态整行通栏高亮（去掉内缩圆角药丸，看着更清爽）。
            .background(rowBackground)
            .padding(
                start = if (indented) 22.dp else 14.dp,
                end = 12.dp,
                top = 11.dp,
                bottom = 11.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (chapter.isVip && !chapter.isPay) {
            Icon(
                painter = painterResource(id = R.drawable.ic_lock_outline),
                contentDescription = null,
                tint = palette.settings.secondaryText,
                modifier = Modifier
                    .size(18.dp)
                    .padding(end = 4.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (isCurrent) palette.settings.accent else palette.settings.primaryText,
                fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                fontFamily = palette.settings.bodyFontFamily,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val meta = listOfNotNull(
                chapter.tag?.takeIf { it.isNotBlank() },
                chapter.wordCount?.takeIf { countWords && it.isNotBlank() }
            ).joinToString("  ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    color = palette.settings.secondaryText,
                    fontSize = 12.sp,
                    fontFamily = palette.settings.bodyFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp)
                )
            }
        }
        val iconRes = when {
            isCurrent -> R.drawable.ic_check
            !cached -> R.drawable.ic_outline_cloud_24
            else -> null
        }
        iconRes?.let {
            Icon(
                painter = painterResource(id = it),
                contentDescription = null,
                tint = if (isCurrent) palette.settings.accent else palette.settings.secondaryText,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun TocBookmarkList(
    bookmarks: List<Bookmark>,
    listState: LazyListState,
    onClick: (Bookmark) -> Unit,
    onLongClick: (Bookmark, Int) -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            itemsIndexed(
                items = bookmarks,
                key = { _, bookmark -> bookmark.time }
            ) { index, bookmark ->
                TocBookmarkRow(
                    bookmark = bookmark,
                    onClick = { onClick(bookmark) },
                    onLongClick = { onLongClick(bookmark, index) }
                )
            }
        }
        ComposeLazyListFastScroller(
            state = listState,
            modifier = Modifier.align(Alignment.CenterEnd)
        )
    }
}

@Composable
private fun TocBookmarkRow(
    bookmark: Bookmark,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = rememberAppManagementPalette()
    AppManagementCard(
        palette = palette,
        insidePadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        drawPanelImage = true,
        onClick = onClick,
        onLongClick = onLongClick
    ) {
        Text(
            text = bookmark.chapterName,
            color = palette.settings.primaryText,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.settings.bodyFontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (bookmark.bookText.isNotBlank()) {
            Text(
                text = bookmark.bookText,
                color = palette.settings.primaryText,
                fontSize = 13.sp,
                fontFamily = palette.settings.bodyFontFamily,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        if (bookmark.content.isNotBlank()) {
            Text(
                text = bookmark.content,
                color = palette.settings.secondaryText,
                fontSize = 12.sp,
                fontFamily = palette.settings.bodyFontFamily,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun TocBottomBar(
    book: Book?,
    onCurrentClick: () -> Unit,
    onTopClick: () -> Unit,
    onBottomClick: () -> Unit
) {
    val palette = rememberAppManagementPalette()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppManagementCard(
            palette = palette,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            insidePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            drawPanelImage = true,
            onClick = onCurrentClick
        ) {
            Text(
                text = book?.let { "${it.durChapterTitle}(${it.durChapterIndex + 1}/${it.simulatedTotalChapterNum()})" }
                    ?: stringResource(R.string.chapter_list),
                color = palette.settings.primaryText,
                fontSize = 12.sp,
                fontFamily = palette.settings.bodyFontFamily,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis
            )
        }
        TocBottomIconButton(
            iconRes = R.drawable.ic_arrow_drop_up,
            contentDescription = stringResource(R.string.go_to_top),
            onClick = onTopClick
        )
        TocBottomIconButton(
            iconRes = R.drawable.ic_arrow_drop_down,
            contentDescription = stringResource(R.string.go_to_bottom),
            onClick = onBottomClick
        )
    }
}

@Composable
private fun TocBottomIconButton(
    iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val palette = rememberAppManagementPalette()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val panelRadiusPx = palette.settings.panelRadiusPx
    val panelImage = remember(context, panelRadiusPx, palette.settings.themeSignature) {
        UiCorner.panelImageDrawable(context, panelRadiusPx)
    }
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(palette.miuix.actionRadius ?: 12.dp))
            .appSettingPanelBackground(
                normalColor = if (pressed) palette.settings.rowPressed else palette.settings.row,
                panelImage = panelImage,
                borderColor = palette.settings.border,
                radiusPx = panelRadiusPx
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(9.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            tint = palette.settings.primaryText,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun buildChapterActions(
    book: Book?,
    labels: TocChapterActionLabels,
    onShowTocRule: () -> Unit,
    onReverseToc: () -> Unit,
    onToggleUseReplace: () -> Unit,
    onToggleWordCount: () -> Unit,
    onToggleSplitLongChapter: (Book) -> Unit,
    onShowLog: () -> Unit
): List<AppManagementMenuAction> {
    val actions = arrayListOf<AppManagementMenuAction>()
    if (book?.isLocalTxt == true) {
        actions.add(AppManagementMenuAction(text = labels.txtTocRule, onClick = onShowTocRule))
        actions.add(
            AppManagementMenuAction(
                text = labels.splitLongChapter,
                checked = book.getSplitLongChapter(),
                onClick = { onToggleSplitLongChapter(book) }
            )
        )
    }
    actions.add(AppManagementMenuAction(text = labels.reverseToc, onClick = onReverseToc))
    actions.add(
        AppManagementMenuAction(
            text = labels.useReplace,
            checked = AppConfig.tocUiUseReplace,
            onClick = onToggleUseReplace
        )
    )
    actions.add(
        AppManagementMenuAction(
            text = labels.loadWordCount,
            checked = AppConfig.tocCountWords,
            onClick = onToggleWordCount
        )
    )
    actions.add(AppManagementMenuAction(text = labels.log, onClick = onShowLog))
    return actions
}

private data class TocChapterActionLabels(
    val txtTocRule: String,
    val splitLongChapter: String,
    val reverseToc: String,
    val useReplace: String,
    val loadWordCount: String,
    val log: String
)

private data class TocSearchLoadedChapters(
    val full: List<BookChapter>, val visible: List<BookChapter>,
    val collapsed: Set<Int>, val hasVolumes: Boolean
)

private class TocSearchBookSnapshot(val ticket: TocSearchBookTicket, val book: Book?)

/** UI-thread confined; only explicit manual scrolling, never the load effect. */
private class TocManualScrollOwner {
    var job: Job? = null
    fun cancel() {
        job?.cancel()
        job = null
    }
}

private data class TocTitleContext(
    val replaceRules: List<io.legado.app.data.entities.ReplaceRule>,
    val useReplace: Boolean,
    val replaceBook: io.legado.app.data.entities.ReplaceBook?
)

private fun collapsedVolumeIndexesFor(
    chapters: List<BookChapter>,
    durChapterIndex: Int
): Set<Int> {
    var currentVolumeIndex: Int? = null
    val volumeIndexes = linkedSetOf<Int>()
    chapters.forEach { chapter ->
        if (!chapter.isVolume) return@forEach
        volumeIndexes.add(chapter.index)
        if (chapter.index <= durChapterIndex && chapter.index > (currentVolumeIndex ?: Int.MIN_VALUE)) {
            currentVolumeIndex = chapter.index
        }
    }
    currentVolumeIndex?.let(volumeIndexes::remove)
    return volumeIndexes
}

private fun visibleChapters(
    chapters: List<BookChapter>,
    searchKey: String,
    collapsedVolumeIndexes: Set<Int>
): List<BookChapter> {
    val tocChapters = chapters.filterNot(EpubChapterMetadata::isHiddenFromToc)
    if (searchKey.isNotBlank() || collapsedVolumeIndexes.isEmpty()) return tocChapters
    val visible = arrayListOf<BookChapter>()
    var hideUntilNextVolume = false
    tocChapters.forEach { chapter ->
        if (chapter.isVolume) {
            visible.add(chapter)
            hideUntilNextVolume = collapsedVolumeIndexes.contains(chapter.index)
        } else if (!hideUntilNextVolume) {
            visible.add(chapter)
        }
    }
    return visible
}

private fun visiblePositionOf(chapters: List<BookChapter>, chapterIndex: Int): Int {
    val exact = chapters.indexOfFirst { it.index == chapterIndex }
    if (exact >= 0) return exact
    return chapters.indexOfLast { it.index < chapterIndex }.coerceAtLeast(0)
}

private fun isChapterCached(
    book: Book?,
    chapter: BookChapter,
    cacheFileNames: Set<String>
): Boolean {
    if (book == null) return false
    return book.isLocal ||
            chapter.isVolume ||
            if (book.isAudio) {
                ExoPlayerHelper.isMediaCached(chapter.resourceUrl)
            } else {
                BookHelp.getChapterCacheFileNames(book, chapter).any(cacheFileNames::contains)
            }
}
