package io.legado.app.ui.main.bookshelf.style2

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.view.isGone
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.dao.BookShelfDisplay
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.FragmentBookshelf2Binding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.ui.book.group.GroupEditDialog
import io.legado.app.ui.book.info.BookInfoNavigator
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.main.MainPageRenderLease
import io.legado.app.ui.main.MainPageForegroundSlot
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.compose.BookshelfBookItemUi
import io.legado.app.ui.main.bookshelf.compose.BookshelfFolderItemUi
import io.legado.app.ui.main.bookshelf.compose.BookshelfGridItem
import io.legado.app.ui.main.bookshelf.compose.BookshelfItemUi
import io.legado.app.ui.main.bookshelf.compose.BookshelfListItem
import io.legado.app.ui.main.bookshelf.compose.BookshelfSnapshotStore
import io.legado.app.ui.main.bookshelf.compose.buildBookshelfItems
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.main.bookshelf.compose.updateBookshelfItemUpdating
import io.legado.app.ui.widget.compose.ComposeLazyGridFastScroller
import io.legado.app.ui.widget.compose.ComposeLazyListFastScroller
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.main.bookshelf.compose.BookshelfContentState
import io.legado.app.ui.main.bookshelf.compose.DailyPageLayoutPolicy
import io.legado.app.utils.cnCompare
import io.legado.app.utils.dpToPx
import io.legado.app.utils.flowWithLifecycleAndDatabaseChangeFirst
import io.legado.app.utils.observeEvent
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 书架界面
 */
class BookshelfFragment2() : BaseBookshelfFragment(R.layout.fragment_bookshelf2),
    SearchView.OnQueryTextListener {

    constructor(position: Int) : this() {
        val bundle = Bundle()
        bundle.putInt("position", position)
        arguments = bundle
    }

    private val binding by viewBinding(FragmentBookshelf2Binding::bind)
    private var bookshelfLayout by mutableIntStateOf(AppConfig.bookshelfLayout)
    @Volatile private var bookGroups: List<BookGroup> = emptyList()
    private var booksFlowJob: Job? = null
    internal var rootBackViewReady = false
        private set
    override var groupId = BookGroup.IdRoot
        set(value) {
            field = value
            (activity as? MainActivity)?.refreshMainRootBack()
        }
    override var books: List<Book> = emptyList()
    private var shelfDisplays: List<BookShelfDisplay> = emptyList()
    private var enableRefresh = true
    override var onlyUpdateRead = false
    private var bookshelfMargin by mutableIntStateOf(AppConfig.bookshelfMargin)
    private var itemCount = 0
    private val useComposeGrid get() = bookshelfLayout >= 2
    // Data prefetch and model are independent of actual presentation admission.
    private val queryOwner = ShelfPageQueryOwner()
    private val positions = ShelfPositionMemory()
    private var cacheRestoreJob: Job? = null
    private var composeSnapshotReady by mutableStateOf(false)
    private var nativeTitle: String? = null
    private var nativeRefreshAllowed = true
    private var homeHost: MainActivity? = null
    private var pageRoot: View? = null
    private var pageViewGeneration = 0L
    private var pageReceipt: MainPageRenderLease? = null
    private var pageSubscription: AutoCloseable? = null
    private var foregroundRegistration: AutoCloseable? = null
    private var bodyMount: ShelfBodyMount? = null
    private val bodyMounted get() = bodyMount?.mounted == true
    private var bodyPresentationGeneration = 0L
    private var bodyInteractionAllowed by mutableStateOf(false)
    private var cacheRestoreKey: String? = null
    private var cacheRestoreTicket: ShelfPageQueryOwner.Ticket? = null
    private var overflowInstalled = false
    private data class PositionReader(val scope: ShelfPositionScope, val position: () -> ShelfPosition)
    private var activePositionReader: PositionReader? = null

    private companion object {
        // Existing style2 cache writes use the same temporary path per key.
        // Serialize those actual writes process-wide; only latest queued write
        // for a key can begin, including Activity recreation.
        val snapshotWrites = ShelfSnapshotWriteTickets()
        val snapshotWriteMutex = Mutex()
    }
    private var composeItems by mutableStateOf<List<BookshelfItemUi>>(emptyList())
    private var composeQueryLoaded by mutableStateOf(false)
    private var composeQueryFailed by mutableStateOf(false)
    private var composeGroupId by mutableStateOf(BookGroup.IdRoot)
    private var composeCanScrollBackward by mutableStateOf(false)
    private var composeScrollCommand by mutableIntStateOf(0)
    private var composeListItemStyle by mutableIntStateOf(AppConfig.bookshelfListItemStyle)
    private var composeListIntroLines by mutableIntStateOf(AppConfig.bookshelfListIntroLines)

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        pageRoot = view
        pageViewGeneration++
        homeHost = activity as? MainActivity
        pageReceipt = null
        overflowInstalled = false
        val currentLayout = AppConfig.bookshelfLayout.coerceIn(0, 6)
        if (bookshelfLayout != currentLayout) {
            positions.clear()
            composeItems = emptyList()
            shelfDisplays = emptyList()
            books = emptyList()
            composeSnapshotReady = false
        }
        bookshelfLayout = currentLayout
        bookshelfMargin = AppConfig.bookshelfMargin
        composeListItemStyle = AppConfig.bookshelfListItemStyle
        composeListIntroLines = AppConfig.bookshelfListIntroLines
        savedInstanceState?.takeIf { it.containsKey("shelf2_group") }?.let { state ->
            val restoredGroup = state.getLong("shelf2_group")
            if (groupId != restoredGroup) {
                groupId = restoredGroup
                composeGroupId = restoredGroup
                composeItems = emptyList()
                shelfDisplays = emptyList()
                books = emptyList()
                composeSnapshotReady = false
            }
            if (state.getInt("shelf2_layout", -1) == bookshelfLayout &&
                state.containsKey("shelf2_position_index")) {
                positions.restore(positionScope(), ShelfPosition(
                    state.getString("shelf2_position_key"),
                    state.getInt("shelf2_position_index").coerceAtLeast(0),
                    state.getInt("shelf2_position_offset").coerceAtLeast(0)
                ))
            }
        }
        composeGroupId = groupId
        // Keep the exact XML body and layout params; never allocate a hidden
        // composition merely because ViewPager retains the root.
        bodyMount = ShelfBodyMount(binding.composeBookshelf)
        // The original TitleBar is elevated above its native body. Anchor
        // preserves that sibling drawing order, but adds no second shadow.
        binding.bookshelfHeaderAnchor.outlineProvider = null
        binding.bookshelfHeaderAnchor.translationZ = binding.titleBar.z
        setSupportToolbar(binding.titleBar.toolbar)
        initRecyclerView()
        initBookGroupData()
        initBooksData()
        rootBackViewReady = true
        homeHost?.refreshMainRootBack()
        val generation = pageViewGeneration
        val host = homeHost
        if (host == null) {
            bodyInteractionAllowed = true
            mountBody(generation, null)
            publishNativeChrome()
        } else {
            val handle = host.observeMainPageRenderLease(view, viewLifecycleOwner) { next ->
                if (pageRoot !== view || pageViewGeneration != generation) return@observeMainPageRenderLease
                val previous = pageReceipt
                pageReceipt = next
                bodyInteractionAllowed = next?.interactive == true
                val changed = previous?.generation != next?.generation || previous?.authority !== next?.authority
                if (!changed) {
                    if (!bodyInteractionAllowed && canRender() && binding.refreshLayout.isRefreshing) {
                        binding.refreshLayout.isRefreshing = false
                    }
                    return@observeMainPageRenderLease
                }
                if (next == null) {
                    releaseBody()
                    dismissBookshelfTransientUi()
                } else {
                    if (bodyMounted) releaseBody()
                    mountBody(generation, next)
                    publishNativeChrome()
                }
            }
            if (pageRoot !== view || pageViewGeneration != generation) handle.close()
            else {
                pageSubscription = handle
                val titleBar = binding.titleBar
                val incumbent = ShelfTitleMaterialOwnership(titleBar)
                foregroundRegistration = host.registerMainPageForegroundSlots(
                    view, viewLifecycleOwner, listOf(
                        MainPageForegroundSlot(
                            anchor = binding.bookshelfHeaderAnchor,
                            foreground = titleBar,
                            setMaterialOwned = incumbent::setMaterialOwned
                        )
                    )
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        activePositionReader?.let { positions.save(it.scope, it.position()) }
        val scope = positionScope()
        outState.putLong("shelf2_group", scope.groupId)
        outState.putInt("shelf2_layout", scope.layout)
        positions.savedPosition(scope)?.let {
            outState.putString("shelf2_position_key", it.key)
            outState.putInt("shelf2_position_index", it.index)
            outState.putInt("shelf2_position_offset", it.offset)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        foregroundRegistration?.close()
        foregroundRegistration = null
        rootBackViewReady = false
        queryOwner.invalidate()
        booksFlowJob?.cancel()
        booksFlowJob = null
        cacheRestoreJob?.cancel()
        cacheRestoreJob = null
        pageSubscription?.close()
        pageSubscription = null
        releaseBody()
        dismissBookshelfTransientUi()
        pageReceipt = null
        pageRoot = null
        pageViewGeneration++
        bodyMount = null
        bodyInteractionAllowed = false
        homeHost?.refreshMainRootBack()
        homeHost = null
        super.onDestroyView()
    }

    private fun canRender(): Boolean {
        val root = pageRoot ?: return false
        val host = homeHost ?: return true
        val current = pageReceipt ?: return false
        return host.isMainPageRenderLeaseCurrent(root, current)
    }

    private fun renderCurrent(generation: Long, presentation: Long, mountedReceipt: MainPageRenderLease?): Boolean {
        if (!bodyMounted || generation != pageViewGeneration ||
            presentation != bodyPresentationGeneration || pageRoot == null) return false
        val host = homeHost ?: return mountedReceipt == null
        val current = pageReceipt ?: return false
        if (mountedReceipt == null || current.generation != mountedReceipt.generation ||
            current.authority !== mountedReceipt.authority) return false
        return host.isMainPageRenderLeaseCurrent(requireNotNull(pageRoot), mountedReceipt)
    }

    private fun canInteract(): Boolean {
        val root = pageRoot ?: return false
        val host = homeHost ?: return true
        val current = pageReceipt ?: return false
        return host.isMainPageRenderLeaseCurrent(root, current, requireInteraction = true)
    }

    private fun interactCurrent(generation: Long, presentation: Long, mountedReceipt: MainPageRenderLease?): Boolean =
        renderCurrent(generation, presentation, mountedReceipt) && canInteract()

    private fun exactInteraction(
        generation: Long,
        presentation: Long,
        captured: MainPageRenderLease?,
        scope: ShelfPositionScope,
        query: ShelfPageQueryOwner.Ticket?
    ): Boolean {
        if (generation != pageViewGeneration || presentation != bodyPresentationGeneration ||
            !bodyMounted || pageRoot == null || scope != positionScope() || queryOwner.current !== query) return false
        val host = homeHost ?: return captured == null
        return captured != null &&
            host.isMainPageRenderLeaseCurrent(requireNotNull(pageRoot), captured, requireInteraction = true)
    }

    private fun initRecyclerView() {
        binding.refreshLayout.setColorSchemeColors(accentColor)
        binding.refreshLayout.setProgressViewOffset(true, (-28).dpToPx(), 56.dpToPx())
        bindRefreshScrollCallback()
        binding.refreshLayout.setOnRefreshListener {
            if (!canInteract()) {
                // This callback can only be a retiring native gesture; it
                // cannot start an actual update after interaction revocation.
                if (canRender()) binding.refreshLayout.isRefreshing = false
                return@setOnRefreshListener
            }
            binding.refreshLayout.isRefreshing = false
            activityViewModel.upToc(books, onlyUpdateRead)
        }
        binding.rvBookshelf.isGone = true
    }

    private fun bindRefreshScrollCallback() {
        binding.refreshLayout.setOnChildScrollUpCallback { _, _ ->
            !canInteract() || composeCanScrollBackward
        }
    }

    private fun publishNativeChrome() {
        if (!canRender()) return
        nativeTitle?.let { binding.titleBar.title = it }
        if (!binding.tvEmptyMsg.isGone) binding.tvEmptyMsg.isGone = true
        // style2's actual Compose body owns empty/loading state.
        if (binding.refreshLayout.isEnabled != nativeRefreshAllowed) {
            binding.refreshLayout.isEnabled = nativeRefreshAllowed
        }
    }

    private fun updateNativeRefreshModel() {
        itemCount = getItemCount()
        nativeRefreshAllowed = enableRefresh && itemCount > 0
        publishNativeChrome()
    }

    private fun mountBody(generation: Long, receipt: MainPageRenderLease?) {
        if (!canRender() || bodyMounted || generation != pageViewGeneration) return
        val mount = bodyMount ?: return
        val presentation = ++bodyPresentationGeneration
        mount.mount {
            LegadoComposeTheme {
                val scope = ShelfPositionScope(composeGroupId, bookshelfLayout)
                // Do not reset retained scroll to zero while only a partial
                // root folder list or a still-loading query is present.
                val keys = remember(composeItems) { composeItems.map { it.key } }
                val command = composeScrollCommand // also observe a pending command while waiting for data
                key(scope) {
                    val latch = remember { ShelfInitialPositionLatch() }
                    val initial = latch.resolve(positions.resolve(scope, keys,
                        composeSnapshotReady || composeQueryLoaded || composeQueryFailed))
                    if (initial == null) {
                        Box(Modifier.fillMaxSize()) {
                            val bottomBarPadding = with(LocalDensity.current) {
                                resources.getDimensionPixelSize(R.dimen.main_content_bottom_bar_padding).toDp()
                            }
                            BookshelfContentState(
                                state = DailyPageLayoutPolicy.contentState(0, false, false),
                                filtered = groupId != BookGroup.IdRoot,
                                onSearch = {
                                    if (interactCurrent(generation, presentation, receipt)) SearchActivity.start(requireContext(), key = null)
                                },
                                onRetry = { if (interactCurrent(generation, presentation, receipt)) initBooksData() },
                                modifier = Modifier.align(Alignment.Center).padding(bottom = bottomBarPadding)
                            )
                        }
                    } else if (useComposeGrid) {
                        BookshelfGridContent(scope, initial, generation, presentation, receipt, command)
                    } else {
                        BookshelfListContent(scope, initial, generation, presentation, receipt, command)
                    }
                }
            }
        }
        if (!overflowInstalled) {
            overflowInstalled = true
            installModernBookshelfOverflow(binding.titleBar.toolbar)
        }
    }

    private fun saveAndReleasePositionReader() {
        activePositionReader?.let { positions.save(it.scope, it.position()) }
        activePositionReader = null
    }

    private fun releaseBody() {
        if (!bodyMounted) return
        // Capture actual layout state before any model/group mutation or
        // composition disposal. The old effect may not publish over this.
        saveAndReleasePositionReader()
        bodyPresentationGeneration++
        bodyMount?.release()
        if (pageRoot != null && binding.refreshLayout.isRefreshing) binding.refreshLayout.isRefreshing = false
        composeCanScrollBackward = false
    }

    private fun positionScope() = ShelfPositionScope(groupId, bookshelfLayout)

    private fun capturePosition(index: Int, offset: Int, key: String?): ShelfPosition =
        ShelfPosition(key, index, offset)

    override fun onCompatOptionsItemSelected(item: MenuItem) {
        // The current native overflow owns its own focus; only its current
        // visible page can receive the action. Exit dismisses the old popup.
        if (canInteract() || (canRender() &&
                viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                homeHost?.hasWindowFocus() == false)) super.onCompatOptionsItemSelected(item)
    }

    @Composable
    private fun BookshelfGridContent(
        scope: ShelfPositionScope, initial: ShelfPosition,
        generation: Long, presentation: Long, receipt: MainPageRenderLease?, command: Int
    ) {
        // The fragment's exact-key position memory/Bundle is the only save
        // authority; do not restore a second rememberSaveable numeric index.
        val gridState = remember { LazyGridState(initial.index, initial.offset) }
        val canScrollBackward by remember {
            derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 }
        }
        val marginDp = with(LocalDensity.current) { bookshelfMargin.toDp() }
        val bottomBarPadding = with(LocalDensity.current) {
            resources.getDimensionPixelSize(R.dimen.main_content_bottom_bar_padding).toDp()
        }
        DisposableEffect(scope, gridState) {
            val reader = PositionReader(scope) {
                val index = gridState.firstVisibleItemIndex
                val item = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                capturePosition(index, gridState.firstVisibleItemScrollOffset, item?.key as? String)
            }
            activePositionReader = reader
            onDispose {
                if (activePositionReader === reader) saveAndReleasePositionReader()
            }
        }
        LaunchedEffect(canScrollBackward) {
            if (renderCurrent(generation, presentation, receipt)) composeCanScrollBackward = canScrollBackward
        }
        LaunchedEffect(command, scope) {
            if (renderCurrent(generation, presentation, receipt) && positions.consumeTop(scope) &&
                (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0)) {
                if (AppConfig.isEInkMode) gridState.scrollToItem(0) else gridState.animateScrollToItem(0)
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(bookshelfLayout),
                state = gridState,
                userScrollEnabled = bodyInteractionAllowed,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 8.dp,
                    top = marginDp + 8.dp,
                    end = 8.dp,
                    bottom = marginDp + bottomBarPadding + 12.dp
                )
            ) {
                items(
                    items = composeItems,
                    key = { it.key },
                    contentType = { it.contentType }
                ) { item ->
                    BookshelfGridItem(
                        item = item,
                        modifier = (if (AppConfig.isEInkMode) Modifier else Modifier.animateItem()).padding(marginDp.coerceAtLeast(2.dp)),
                        fragment = this@BookshelfFragment2,
                        lifecycle = viewLifecycleOwner.lifecycle,
                        onClick = { if (interactCurrent(generation, presentation, receipt)) onComposeItemClick(it) },
                        onLongClick = { if (interactCurrent(generation, presentation, receipt)) onComposeItemLongClick(it) }
                    )
                }
            }
            ComposeLazyGridFastScroller(
                state = gridState,
                enabled = AppConfig.showBookshelfFastScroller && bodyInteractionAllowed,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
            BookshelfContentState(
                state = DailyPageLayoutPolicy.contentState(composeItems.size, composeQueryLoaded, composeQueryFailed),
                filtered = groupId != BookGroup.IdRoot,
                onSearch = { if (interactCurrent(generation, presentation, receipt)) SearchActivity.start(requireContext(), key = null) },
                onRetry = { if (interactCurrent(generation, presentation, receipt)) initBooksData() },
                modifier = Modifier.align(Alignment.Center).padding(bottom = bottomBarPadding)
            )
        }
    }

    @Composable
    private fun BookshelfListContent(
        scope: ShelfPositionScope, initial: ShelfPosition,
        generation: Long, presentation: Long, receipt: MainPageRenderLease?, command: Int
    ) {
        val listState = remember { LazyListState(initial.index, initial.offset) }
        val canScrollBackward by remember {
            derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
        }
        val marginDp = with(LocalDensity.current) { bookshelfMargin.toDp() }
        val bottomBarPadding = with(LocalDensity.current) {
            resources.getDimensionPixelSize(R.dimen.main_content_bottom_bar_padding).toDp()
        }
        val renderConfig = rememberBookshelfListRenderConfig()
        DisposableEffect(scope, listState) {
            val reader = PositionReader(scope) {
                val index = listState.firstVisibleItemIndex
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                capturePosition(index, listState.firstVisibleItemScrollOffset, item?.key as? String)
            }
            activePositionReader = reader
            onDispose {
                if (activePositionReader === reader) saveAndReleasePositionReader()
            }
        }
        LaunchedEffect(canScrollBackward) {
            if (renderCurrent(generation, presentation, receipt)) composeCanScrollBackward = canScrollBackward
        }
        LaunchedEffect(command, scope) {
            if (renderCurrent(generation, presentation, receipt) && positions.consumeTop(scope) &&
                (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0)) {
                if (AppConfig.isEInkMode) listState.scrollToItem(0) else listState.animateScrollToItem(0)
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                userScrollEnabled = bodyInteractionAllowed,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 8.dp,
                    top = marginDp + 8.dp,
                    end = 8.dp,
                    bottom = marginDp + bottomBarPadding + 12.dp
                )
            ) {
                items(
                    items = composeItems,
                    key = { it.key },
                    contentType = { it.contentType }
                ) { item ->
                    BookshelfListItem(
                        item = item,
                        listLayout = bookshelfLayout,
                        cardStyle = composeListItemStyle,
                        introMaxLines = composeListIntroLines,
                        renderConfig = renderConfig,
                        modifier = (if (AppConfig.isEInkMode) Modifier else Modifier.animateItem()).padding(vertical = marginDp.coerceAtLeast(2.dp)),
                        fragment = this@BookshelfFragment2,
                        lifecycle = viewLifecycleOwner.lifecycle,
                        onClick = { if (interactCurrent(generation, presentation, receipt)) onComposeItemClick(it) },
                        onLongClick = { if (interactCurrent(generation, presentation, receipt)) onComposeItemLongClick(it) }
                    )
                }
            }
            ComposeLazyListFastScroller(
                state = listState,
                enabled = AppConfig.showBookshelfFastScroller && bodyInteractionAllowed,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
            BookshelfContentState(
                state = DailyPageLayoutPolicy.contentState(composeItems.size, composeQueryLoaded, composeQueryFailed),
                filtered = groupId != BookGroup.IdRoot,
                onSearch = { if (interactCurrent(generation, presentation, receipt)) SearchActivity.start(requireContext(), key = null) },
                onRetry = { if (interactCurrent(generation, presentation, receipt)) initBooksData() },
                modifier = Modifier.align(Alignment.Center).padding(bottom = bottomBarPadding)
            )
        }
    }

    override fun upGroup(data: List<BookGroup>) {
        if (pageRoot == null || data == bookGroups) return
        val formerGroup = bookGroups.firstOrNull { it.groupId == groupId }
        bookGroups = data
        val newGroup = data.firstOrNull { it.groupId == groupId }
        val current = queryOwner.current
        // Resolve the real DAO sort once on IO for a new request, including
        // group removal/hiding. A group-flow update must not leave a live
        // query permanently sorted by a superseded selection.
        if (current != null && (formerGroup != null && newGroup == null ||
                newGroup != null && current.sort != null && current.sort != newGroup.getRealBookSort())) {
            initBooksData()
            return
        }
        if (composeQueryLoaded || composeSnapshotReady || groupId == BookGroup.IdRoot) {
            updateComposeItems(if (composeQueryLoaded || composeSnapshotReady) shelfDisplays else emptyList())
            if (composeQueryLoaded && current != null) {
                currentComposeSnapshotKey(current)?.let { saveComposeSnapshot(it, composeItems) }
            }
        }
        if (!composeQueryLoaded && !composeSnapshotReady && current != null) {
            currentComposeSnapshotKey(current)?.let { restoreComposeSnapshot(current, it) }
        }
        updateGroupTitleModel()
        updateNativeRefreshModel()
    }

    override fun upSort() {
        initBooksData()
    }

    private fun updateGroupTitleModel() {
        if (!isAdded) return
        if (groupId == BookGroup.IdRoot) {
            nativeTitle = getString(R.string.bookshelf)
            enableRefresh = true
            onlyUpdateRead = false
        } else {
            bookGroups.firstOrNull { groupId == it.groupId }?.let {
                nativeTitle = "${getString(R.string.bookshelf)}(${it.groupName})"
                enableRefresh = it.enableRefresh
                onlyUpdateRead = it.onlyUpdateRead
            }
        }
    }

    private fun queryCurrent(ticket: ShelfPageQueryOwner.Ticket, sort: Int): Boolean =
        pageRoot != null && queryOwner.isCurrent(ticket, groupId, sort)

    private fun initBooksData() {
        if (pageRoot == null || view == null) return
        updateGroupTitleModel()
        nativeRefreshAllowed = enableRefresh
        publishNativeChrome()
        val ticket = queryOwner.begin(groupId)
        booksFlowJob?.cancel()
        cacheRestoreJob?.cancel()
        composeQueryLoaded = false
        composeQueryFailed = false
        cacheRestoreKey = null
        cacheRestoreTicket = null
        booksFlowJob = viewLifecycleOwner.lifecycleScope.launch {
            // This existing AppConfig helper reads BookGroupDao synchronously;
            // never call it from a native layout or Main result admission.
            val sort = try {
                withContext(IO) { AppConfig.getBookSortByGroupId(ticket.groupId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (pageRoot != null && queryOwner.isRequestCurrent(ticket, groupId)) {
                    AppLog.put("书架排序读取出错", failure)
                    composeQueryFailed = true
                }
                return@launch
            }
            if (pageRoot == null || !queryOwner.resolveSort(ticket, groupId, sort)) return@launch
            currentComposeSnapshotKey(ticket)?.let { restoreComposeSnapshot(ticket, it) }
            appDb.bookDao.flowShelfByGroup(ticket.groupId).map { list ->
                val sortedList = sortShelfDisplays(list, sort)
                val groupsAtCalculation = bookGroups
                val items = buildBookshelfItems(
                    groups = groupsAtCalculation,
                    books = sortedList,
                    isRootGroup = ticket.groupId == BookGroup.IdRoot,
                    groupId = ticket.groupId,
                    isUpdating = ::isUpdate
                )
                Triple(sortedList, groupsAtCalculation, items)
            }.flowWithLifecycleAndDatabaseChangeFirst(
                viewLifecycleOwner.lifecycle,
                Lifecycle.State.RESUMED,
                AppDatabase.BOOK_TABLE_NAME
            ).catch {
                if (it is CancellationException) throw it
                AppLog.put("书架更新出错", it)
                withContext(Dispatchers.Main) {
                    if (pageRoot != null && queryOwner.acceptFailure(ticket, groupId, sort)) {
                        composeQueryFailed = true
                    }
                }
            }.conflate().flowOn(Dispatchers.Default).collect { (list, groupsAtCalculation, items) ->
                if (pageRoot == null || !queryOwner.acceptDatabase(ticket, groupId, sort)) return@collect
                shelfDisplays = list
                books = list.map { it.toMinimalBook() }
                if (groupsAtCalculation != bookGroups) updateComposeItems(list) else composeItems = items
                composeQueryLoaded = true
                composeQueryFailed = false
                composeSnapshotReady = true
                updateNativeRefreshModel()
                currentComposeSnapshotKey(ticket)?.let { saveComposeSnapshot(it, composeItems) }
                delay(100)
            }
        }
    }

    fun back(): Boolean {
        if (groupId != BookGroup.IdRoot) {
            switchGroup(BookGroup.IdRoot)
            return true
        }
        return false
    }

    fun switchToGroupId(targetGroupId: Long) {
        switchGroup(targetGroupId)
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        if (canInteract()) SearchActivity.start(requireContext(), query)
        return false
    }

    override fun onQueryTextChange(newText: String?): Boolean {
        return false
    }

    override fun gotoTop() {
        positions.requestTop(positionScope())
        composeScrollCommand++
    }

    private fun isUpdate(bookUrl: String): Boolean {
        return activityViewModel.isUpdate(bookUrl)
    }

    private fun updateComposeItems() {
        updateComposeItems(shelfDisplays)
    }

    private fun updateComposeItems(list: List<BookShelfDisplay>) {
        composeItems = buildBookshelfItems(
            groups = bookGroups,
            books = list,
            isRootGroup = groupId == BookGroup.IdRoot,
            groupId = groupId,
            isUpdating = ::isUpdate
        )
    }

    private fun currentComposeSnapshotKey(ticket: ShelfPageQueryOwner.Ticket): String? {
        val sort = ticket.sort ?: return null
        if (!queryCurrent(ticket, sort)) return null
        return BookshelfSnapshotStore.buildKey(
            style = "style2",
            groupId = groupId,
            sort = sort,
            tagFilter = "",
            groups = bookGroups
        )
    }

    private fun restoreComposeSnapshot(ticket: ShelfPageQueryOwner.Ticket, snapshotKey: String) {
        val sort = ticket.sort ?: return
        if (!queryCurrent(ticket, sort) || !queryOwner.canRestore(ticket, groupId, sort) ||
            composeSnapshotReady) return
        if (cacheRestoreTicket === ticket && cacheRestoreKey == snapshotKey) return
        cacheRestoreTicket = ticket
        cacheRestoreKey = snapshotKey
        cacheRestoreJob?.cancel()
        BookshelfSnapshotStore.getMemory(snapshotKey)?.let {
            applyComposeSnapshot(ticket, snapshotKey, it)
            return
        }
        cacheRestoreJob = viewLifecycleOwner.lifecycleScope.launch(IO) {
            val items = snapshotWriteMutex.withLock { BookshelfSnapshotStore.read(snapshotKey) }
                ?: return@launch
            withContext(Dispatchers.Main) {
                applyComposeSnapshot(ticket, snapshotKey, items)
            }
        }
    }

    private fun applyComposeSnapshot(
        ticket: ShelfPageQueryOwner.Ticket,
        snapshotKey: String,
        items: List<BookshelfItemUi>
    ) {
        val sort = ticket.sort ?: return
        if (pageRoot == null || !queryOwner.canRestore(ticket, groupId, sort) ||
            currentComposeSnapshotKey(ticket) != snapshotKey || composeSnapshotReady || items.isEmpty()) return
        composeItems = items
        shelfDisplays = items.mapNotNull { (it as? BookshelfBookItemUi)?.display }
        books = shelfDisplays.map { it.toMinimalBook() }
        composeSnapshotReady = true
        updateNativeRefreshModel()
    }

    private fun saveComposeSnapshot(snapshotKey: String, items: List<BookshelfItemUi>) {
        val owned = snapshotWrites.issue(snapshotKey)
        val snapshot = items.toList()
        val job = viewLifecycleOwner.lifecycleScope.launch(IO) {
            snapshotWriteMutex.withLock {
                if (snapshotWrites.isLatest(owned)) BookshelfSnapshotStore.save(snapshotKey, snapshot)
            }
        }
        job.invokeOnCompletion { snapshotWrites.finish(owned) }
    }

    private fun onComposeItemClick(item: BookshelfItemUi) {
        if (!canInteract()) return
        when (val current = composeItems.firstOrNull { it.key == item.key } ?: return) {
            is BookshelfBookItemUi -> startActivityForBook(current.display.toMinimalBook())
            is BookshelfFolderItemUi -> switchGroup(current.group.groupId)
        }
    }

    private fun switchGroup(targetGroupId: Long) {
        if (groupId == targetGroupId) return
        saveAndReleasePositionReader()
        queryOwner.invalidate()
        groupId = targetGroupId
        positions.discardTopUnless(positionScope())
        composeGroupId = targetGroupId
        composeItems = emptyList()
        shelfDisplays = emptyList()
        books = emptyList()
        composeQueryLoaded = false
        composeQueryFailed = false
        composeSnapshotReady = false
        composeCanScrollBackward = false
        initBooksData()
    }

    private fun onComposeItemLongClick(item: BookshelfItemUi) {
        if (!canInteract()) return
        val current = composeItems.firstOrNull { it.key == item.key } ?: return
        val scope = positionScope()
        val generation = pageViewGeneration
        val presentation = bodyPresentationGeneration
        val captured = pageReceipt
        val query = queryOwner.current
        when (current) {
            is BookshelfBookItemUi -> viewLifecycleOwner.lifecycleScope.launch {
                val book = withContext(IO) { appDb.bookDao.getBook(current.display.bookUrl) } ?: return@launch
                if (exactInteraction(generation, presentation, captured, scope, query) &&
                    composeItems.any { it.key == current.key }) {
                    BookInfoNavigator.open(requireContext(), book)
                }
            }
            is BookshelfFolderItemUi -> showDialogFragment(GroupEditDialog(current.group))
        }
    }

    fun getItemCount(): Int {
        return if (groupId == BookGroup.IdRoot) {
            bookGroups.size + books.size
        } else {
            books.size
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun observeLiveBus() {
        super.observeLiveBus()
        observeEvent<String>(EventBus.UP_BOOKSHELF) {
            updateComposeItemUpdating(it)
        }
        observeEvent<String>(EventBus.BOOKSHELF_REFRESH) {
            bookshelfMargin = AppConfig.bookshelfMargin
            composeListItemStyle = AppConfig.bookshelfListItemStyle
            composeListIntroLines = AppConfig.bookshelfListIntroLines
            updateComposeItems()
        }
        observeEvent<String>(EventBus.BOOKSHELF_STRUCTURE_CHANGED) {
            rebuildBookshelfContent()
        }
    }

    private fun rebuildBookshelfContent() {
        if (!isAdded || pageRoot == null) return
        val targetGroupId = groupId
        dismissBookshelfTransientUi()
        saveAndReleasePositionReader()
        queryOwner.invalidate()
        bookshelfLayout = AppConfig.bookshelfLayout.coerceIn(0, 6)
        bookshelfMargin = AppConfig.bookshelfMargin
        composeListItemStyle = AppConfig.bookshelfListItemStyle
        composeListIntroLines = AppConfig.bookshelfListIntroLines
        positions.clear() // existing incompatible structure change resets scroll
        composeItems = emptyList()
        shelfDisplays = emptyList()
        books = emptyList()
        composeCanScrollBackward = false
        composeSnapshotReady = false
        composeQueryLoaded = false
        composeQueryFailed = false
        composeGroupId = targetGroupId
        // Even if the structure event keeps the same layout kind, discard the
        // old actual body state before installing the new snapshot, not on an
        // unrelated hidden page callback.
        if (bodyMounted) {
            val receipt = pageReceipt
            releaseBody()
            mountBody(pageViewGeneration, receipt)
        }
        initBooksData()
    }

    private fun updateComposeItemUpdating(bookUrl: String) {
        composeItems = updateBookshelfItemUpdating(
            items = composeItems,
            bookUrl = bookUrl,
            isUpdating = ::isUpdate
        )
    }

    private fun sortShelfDisplays(
        list: List<BookShelfDisplay>,
        sort: Int
    ): List<BookShelfDisplay> {
        return when (sort) {
            1 -> list.sortedByDescending { it.latestChapterTime }
            2 -> list.sortedWith { o1, o2 -> o1.name.cnCompare(o2.name) }
            3 -> list.sortedBy { it.order }
            4 -> list.sortedByDescending { max(it.latestChapterTime, it.durChapterTime) }
            else -> list.sortedByDescending { it.durChapterTime }
        }
    }
}
