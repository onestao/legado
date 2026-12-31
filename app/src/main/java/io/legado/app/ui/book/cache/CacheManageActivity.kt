package io.legado.app.ui.book.cache

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.viewModels
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.ActivityCacheManageBinding
import io.legado.app.help.AppCloudStorage
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.S3ContainerScope
import io.legado.app.lib.dialogs.AndroidAlertBuilder
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.utils.gone
import io.legado.app.utils.cnCompare
import io.legado.app.utils.applyTint
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CacheManageActivity :
    VMBaseActivity<ActivityCacheManageBinding, CacheManageViewModel>(),
    CacheManageAdapter.Callback,
    CacheChapterDialog.Callback {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode


    companion object {
        const val EXTRA_INITIAL_SEARCH_KEY = "initialSearchKey"
    }

    override val binding by viewBinding(ActivityCacheManageBinding::inflate)
    override val viewModel by viewModels<CacheManageViewModel>()

    private val adapter by lazy { CacheManageAdapter(this, this, ::isDisplayedItem) }
    private val selectedCacheMode = mutableStateOf(CacheManageMode.BOOK)
    private var displayedItems: List<CacheBookItem> = emptyList()
    private var cacheLoading by mutableStateOf(true)
    private var summaryText by mutableStateOf("")
    private var canUpload by mutableStateOf(false)
    private var canDelete by mutableStateOf(false)
    private var presentationGeneration = 0L

    /** The VM owns transport generation. UI leases are invalid whenever an
     * accepted list changes or a reload starts; a modal cannot outlive its owner. */
    private fun storageReady(): Boolean =
        !cacheLoading && CacheShelfUiPolicy.isSameStorage(
            viewModel.displayedStorageIdentity, currentCacheStorageIdentity()
        )

    private fun isDisplayedItem(item: CacheBookItem): Boolean = currentItem(item) === item

    private fun currentItem(item: CacheBookItem): CacheBookItem? =
        if (!storageReady() || item.cacheStorageKey != viewModel.displayedStorageIdentity?.storageKey) null
        else displayedItems.firstOrNull { it.uiIdentity() == item.uiIdentity() &&
            it.mode == selectedCacheMode.value && it.cacheStorageKey == item.cacheStorageKey }
    private fun currentLease(generation: Long): Boolean =
        generation == presentationGeneration && storageReady()
    private var audioTaskReloadJob: Job? = null
    private var lastMissingTaskReloadAt = 0L
    private val handledTerminalTaskReloads = hashSetOf<String>()
    private var cloudContainerId: String? = null
    private var containerMenuTitle by mutableStateOf<String?>(null)
    private var sortMenuTitle by mutableStateOf("")
    private var searchExpanded by mutableStateOf(false)
    private var suppressSearchCallbacks = false
    private lateinit var collapseSearchBack: OnBackPressedCallback
    private val searchView by lazy { SearchView(this).also(::setupSearchView) }
    private var rawItems: List<CacheBookItem> = emptyList()
    private var searchKey: String = ""
    private var sortMode: CacheManageSortMode = CacheManageSortMode.RECENT

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("cacheSearchExpanded", searchExpanded)
        outState.putString("cacheMode", selectedCacheMode.value.name)
        outState.putString("cacheSearch", searchKey)
        outState.putString("cacheSort", sortMode.name)
        super.onSaveInstanceState(outState)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        selectedCacheMode.value = savedInstanceState?.getString("cacheMode")
            ?.let { value -> CacheManageMode.entries.firstOrNull { it.name == value } }
            ?: CacheManageMode.BOOK
        sortMode = savedInstanceState?.getString("cacheSort")
            ?.let { value -> CacheManageSortMode.entries.firstOrNull { it.name == value } }
            ?: CacheManageSortMode.RECENT
        searchKey = savedInstanceState?.getString("cacheSearch")
            ?: intent.getStringExtra(EXTRA_INITIAL_SEARCH_KEY).orEmpty().trim()
        searchExpanded = savedInstanceState?.getBoolean("cacheSearchExpanded") == true
        summaryText = getString(R.string.loading)
        initView()
        observeData()
        observeTasks()
        viewModel.load(selectedCacheMode.value)
    }

    override fun onResume() {
        super.onResume()
        updateContainerMenu()
    }

    private fun initView() = binding.run {
        initHeader()
        nativeTabs.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        nativeTabs.setContent {
            LegadoComposeTheme { CacheModeTabs(selectedCacheMode.value, ::switchMode) }
        }
        recyclerView.layoutManager = LinearLayoutManager(this@CacheManageActivity)
        recyclerView.adapter = adapter
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        cacheSummaryCompose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        cacheSummaryCompose.setContent { LegadoComposeTheme { CacheScreenSummary(summaryText) } }
        cacheStatusCompose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        cacheStatusCompose.setContent {
            LegadoComposeTheme {
                CacheScreenStatus(cacheLoading,
                    if (cacheLoading) getString(R.string.loading) else getString(
                        R.string.cache_manage_empty, getString(selectedCacheMode.value.titleRes)))
            }
        }
        cacheActionsCompose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        cacheActionsCompose.setContent {
            LegadoComposeTheme { CacheManageBatchActions(canUpload, canDelete, ::uploadAll, ::deleteAll) }
        }
        showEmptyState()
        updateSortButton()
    }

    private fun initHeader() {
        updateSortButton()
        updateContainerMenu()
        collapseSearchBack = onBackPressedDispatcher.addCallback(this, enabled = searchExpanded) {
            collapseSearch()
        }
        // Preserve the native TitleBar contract: draw within top insets without
        // consuming their dispatch to native siblings/body (including API 24–29).
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setContent {
            LegadoComposeTheme {
                val nativeSearch: (@Composable () -> Unit)? = if (searchExpanded) {
                    {
                        AndroidView(
                            factory = { context -> createSearchInputHost(context) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            onReset = null,
                            onRelease = { host ->
                                if (searchView.parent === host) host.removeView(searchView)
                            },
                        )
                    }
                } else null
                RouteHeader(
                    title = stringResource(R.string.cache_manage_title),
                    onBack = {
                        if (searchExpanded) collapseSearch() else supportFinishAfterTransition()
                    },
                    titleContentOverride = nativeSearch,
                    actions = if (searchExpanded) emptyList() else listOf(
                        RouteHeaderAction(id = MENU_SEARCH,
                            label = stringResource(R.string.cache_manage_search_book),
                            icon = painterResource(R.drawable.ic_search),
                            onClick = {
                                searchExpanded = true
                                collapseSearchBack.isEnabled = true
                            }),
                        RouteHeaderAction(id = MENU_SORT, label = sortMenuTitle,
                            icon = painterResource(R.drawable.ic_baseline_sort_24),
                            onClick = ::showSortSelector),
                        RouteHeaderAction(id = MENU_CONTAINER,
                            label = containerMenuTitle ?: stringResource(R.string.s3_bucket),
                            visible = containerMenuTitle != null,
                            icon = painterResource(R.drawable.ic_outline_cloud_24),
                            onClick = {
                                // Storage mode can change after the menu opened.
                                updateContainerMenu()
                                if (containerMenuTitle != null) showContainerSelector()
                            }),
                    )
                )
            }
        }
    }

    private fun createSearchInputHost(context: android.content.Context): FrameLayout {
        val input = searchView
        (input.parent as? FrameLayout)?.removeView(input)
        return FrameLayout(context).apply {
            // Actual SearchView is the only business input; the holder is
            // released as a unit and never owns a menu glyph.
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
            input.post {
                if (searchExpanded && input.parent === this && input.isAttachedToWindow) {
                    expandNativeSearch(input)
                }
            }
        }
    }

    private fun expandNativeSearch(view: SearchView) {
        val query = searchKey
        suppressSearchCallbacks = true
        try {
            view.onActionViewExpanded()
            view.setQuery(query, false)
            hideSearchActionButtons(view)
        } finally { suppressSearchCallbacks = false }
    }

    private fun collapseSearch() {
        if (!searchExpanded) return
        searchExpanded = false
        collapseSearchBack.isEnabled = false
        suppressSearchCallbacks = true
        try {
            searchView.onActionViewCollapsed()
            searchView.clearFocus()
        } finally { suppressSearchCallbacks = false }
        updateSearchKey("")
    }

    private fun setupSearchView(view: SearchView) {
        view.applyTint(primaryTextColor)
        view.queryHint = getString(R.string.cache_manage_search_book)
        view.isSubmitButtonEnabled = false
        view.maxWidth = Int.MAX_VALUE
        hideSearchActionButtons(view)
        view.setQuery(searchKey, false)
        view.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (!suppressSearchCallbacks) updateSearchKey(query.orEmpty())
                view.clearFocus()
                view.post { hideSearchActionButtons(view) }
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                if (!suppressSearchCallbacks) updateSearchKey(newText.orEmpty())
                view.post { hideSearchActionButtons(view) }
                return true
            }
        })
    }

    private fun hideSearchActionButtons(view: SearchView) {
        view.findViewById<View?>(AppCompatR.id.search_close_btn)?.gone()
        view.findViewById<View?>(AppCompatR.id.search_go_btn)?.gone()
        view.findViewById<View?>(AppCompatR.id.search_voice_btn)?.gone()
    }

    private fun updateContainerMenu() {
        val containers = AppCloudStorage.listContainers().filter { it.enabled }
        if (AppCloudStorage.type != CloudStorageType.S3) {
            cloudContainerId = containers.firstOrNull()?.id
            containerMenuTitle = null
            return
        }
        cloudContainerId = AppCloudStorage.selectedContainer(S3ContainerScope.CACHE)?.id
            ?: containers.firstOrNull()?.id
        containerMenuTitle = containers.firstOrNull { it.id == cloudContainerId }
            ?.let(AppCloudStorage::containerDisplayLabel)
            ?: getString(R.string.s3_bucket)
    }

    private fun showContainerSelector() {
        lifecycleScope.launch {
            val containers = withContext(Dispatchers.IO) {
                AppCloudStorage.listContainers().filter { it.enabled }
            }
            if (containers.isEmpty()) {
                toastOnUi(R.string.cloud_storage_config_required)
                return@launch
            }
            val selected = cloudContainerId ?: AppCloudStorage.selectedContainer(S3ContainerScope.CACHE)?.id
            selector(getString(R.string.s3_bucket), containers.map(AppCloudStorage::containerDisplayLabel)) { _, index ->
                val container = containers.getOrNull(index) ?: return@selector
                if (container.id == selected) return@selector
                AppCloudStorage.selectContainer(S3ContainerScope.CACHE, container.id)
                cloudContainerId = container.id
                updateContainerMenu()
                invalidatePresentation()
                viewModel.clearDisplay()
                viewModel.load()
            }
        }
    }

    private fun observeData() {
        viewModel.itemsLiveData.observe(this) { items ->
            val currentItems = items.filter { it.mode == selectedCacheMode.value }
            // Ignore old nonempty mode results, without blanking a current accepted list.
            if (items.isNotEmpty() && currentItems.isEmpty()) return@observe
            presentationGeneration++
            rawItems = currentItems
            applyFilters()
        }
        viewModel.summaryLiveData.observe(this) { summary ->
            if (summary.mode != selectedCacheMode.value) return@observe
            summaryText = getString(
                R.string.cache_manage_summary_state,
                summary.bookCount,
                summary.cachedChapterCount
            )
        }
        viewModel.loadingLiveData.observe(this) { loading ->
            cacheLoading = loading
            if (loading) presentationGeneration++
            showEmptyState()
        }
    }

    private fun updateSearchKey(key: String) {
        val value = key.trim()
        if (searchKey == value) return
        searchKey = value
        applyFilters()
    }

    private fun showSortSelector() {
        val modes = CacheManageSortMode.entries
        selector(getString(R.string.cache_manage_sort_title), modes.map { getString(it.titleRes) }) { _, index ->
            val mode = modes.getOrNull(index) ?: return@selector
            if (sortMode == mode) return@selector
            sortMode = mode
            updateSortButton()
            applyFilters()
        }
    }

    private fun updateSortButton() {
        sortMenuTitle = getString(R.string.cache_manage_sort_current, getString(sortMode.titleRes))
    }

    private fun applyFilters() {
        val items = rawItems
            .asSequence()
            .filter { it.mode == selectedCacheMode.value && it.matchesSearch(searchKey) }
            .sortedWith(sortMode.comparator())
            .toList()
        displayedItems = items
        adapter.setItems(items)
        showEmptyState()
    }

    private fun showEmptyState() {
        binding.cacheStatusCompose.visibility =
            if (cacheLoading || displayedItems.isEmpty()) View.VISIBLE else View.GONE
        updateBatchAvailability()
    }

    private fun updateBatchAvailability() {
        val ready = storageReady()
        canUpload = ready && displayedItems.any { it.cachedCount > 0 && !it.hasLockedCacheTask() }
        canDelete = ready && displayedItems.any {
            !it.hasLockedCacheTask() && (it.localCachedCount > 0 || it.hasRemoteCache())
        }
    }

    private fun invalidatePresentation() {
        presentationGeneration++
        cacheLoading = true
        summaryText = getString(R.string.loading)
        rawItems = emptyList()
        applyFilters()
    }

    private fun observeTasks() {
        lifecycleScope.launch {
            AudioCacheTaskManager.states.collectLatest { states ->
                adapter.updateTaskStates(states)
                updateBatchAvailability()
                if (viewModel.mode == CacheManageMode.AUDIO) {
                    reloadAudioItemsWhenNeeded(states)
                }
            }
        }
        lifecycleScope.launch {
            WebDavTaskManager.states.collectLatest { states ->
                adapter.updateWebDavTaskStates(states)
                updateBatchAvailability()
                reloadItemsWhenWebDavTaskFinished(states)
            }
        }
    }

    private fun reloadItemsWhenWebDavTaskFinished(states: Map<String, WebDavTaskState>) {
        states.values
            .filter { !it.active && it.status.isTerminalForListRefresh() }
            .forEach { state ->
                val key = "webdav:${state.key}:${state.type}:${state.status}"
                if (handledTerminalTaskReloads.add(key)) {
                    viewModel.load()
                }
            }
    }
    private fun reloadAudioItemsWhenNeeded(states: Map<String, AudioCacheTaskState>) {
        val stateValues = states.values
        val activeTaskBookUrls = stateValues
            .asSequence()
            .filter { it.active }
            .mapTo(hashSetOf<String>()) { it.bookUrl }
        if (activeTaskBookUrls.isNotEmpty()) {
            val visibleBookUrls = hashSetOf<String>()
            adapter.getItems().forEach { item ->
                if (item.sourceVariants.isEmpty()) {
                    visibleBookUrls.add(item.book.bookUrl)
                } else {
                    item.sourceVariants.forEach { visibleBookUrls.add(it.book.bookUrl) }
                }
            }
            val missingActiveTasks = activeTaskBookUrls - visibleBookUrls
            if (missingActiveTasks.isNotEmpty()) {
                val now = System.currentTimeMillis()
                if (now - lastMissingTaskReloadAt > MISSING_TASK_RELOAD_INTERVAL_MS && !viewModel.isLoading()) {
                    lastMissingTaskReloadAt = now
                    scheduleAudioTaskReload(MISSING_TASK_RELOAD_DELAY_MS)
                }
            }
        }
        stateValues
            .filter { !it.active && it.status.isTerminalForListRefresh() }
            .forEach { state ->
                val key = "${state.bookUrl}:${state.status}:${state.completedChapters}:${state.totalChapters}"
                if (handledTerminalTaskReloads.add(key)) {
                    scheduleAudioTaskReload(TERMINAL_TASK_RELOAD_DELAY_MS)
                }
            }
    }

    private fun scheduleAudioTaskReload(delayMs: Long) {
        if (audioTaskReloadJob?.isActive == true) return
        audioTaskReloadJob = lifecycleScope.launch {
            delay(delayMs)
            if (viewModel.mode == CacheManageMode.AUDIO && !viewModel.isLoading()) {
                viewModel.load(CacheManageMode.AUDIO)
            }
        }
    }

    private fun switchMode(mode: CacheManageMode) {
        if (selectedCacheMode.value == mode) return
        updateTabs(mode)
        invalidatePresentation()
        viewModel.load(mode)
    }

    private fun updateTabs(mode: CacheManageMode) {
        selectedCacheMode.value = mode
    }

    override fun openChapters(item: CacheBookItem) {
        if (item.localCachedCount <= 0) {
            toastOnUi(R.string.cache_manage_download_first)
            return
        }
        showDialogFragment(CacheChapterDialog.newInstance(item.book))
    }

    override fun upload(item: CacheBookItem) {
        if (currentItem(item) == null) return
        val generation = presentationGeneration
        selectSyncStrategy(R.string.cache_manage_upload_strategy_title) { strategy ->
            val current = currentItem(item)?.takeIf { currentLease(generation) && !it.hasLockedCacheTask() }
            if (current == null) {
                toastOnUi(R.string.p8b_cache_item_changed)
                return@selectSyncStrategy
            }
            val queued = WebDavTaskManager.enqueueCacheUpload(current) {
                viewModel.uploadCacheItem(current, strategy)
            }
            toastOnUi(if (queued) R.string.cache_manage_upload_queued else R.string.cache_manage_webdav_task_duplicate)
        }
    }

    override fun download(item: CacheBookItem) {
        if (currentItem(item) == null) return
        val generation = presentationGeneration
        selectSyncStrategy(R.string.cache_manage_download_strategy_title) { strategy ->
            val current = currentItem(item)?.takeIf { currentLease(generation) && !it.hasLockedCacheTask() }
            if (current == null) {
                toastOnUi(R.string.p8b_cache_item_changed)
                return@selectSyncStrategy
            }
            val queued = WebDavTaskManager.enqueueCacheDownload(current) {
                viewModel.downloadRemoteCache(current, strategy)
            }
            toastOnUi(if (queued) R.string.cache_manage_download_queued else R.string.cache_manage_webdav_task_duplicate)
        }
    }

    override fun selectSyncAction(item: CacheBookItem) {
        if (currentItem(item) == null) return
        val generation = presentationGeneration
        val actions = listOf(
            R.string.cache_manage_upload to { upload(item) },
            R.string.action_download to { download(item) }
        )
        selector(getString(R.string.cache_manage_sync_action), actions.map { getString(it.first) }) { _, index ->
            if (currentLease(generation) && currentItem(item) != null)
                actions.getOrNull(index)?.second?.invoke()
            else toastOnUi(R.string.p8b_cache_item_changed)
        }
    }

    override fun restoreToBookshelf(item: CacheBookItem) {
        lifecycleScope.launch {
            kotlin.runCatching {
                viewModel.restoreCacheToBookshelf(item)
            }.onSuccess { success ->
                if (success) {
                    toastOnUi(
                        if (item.inBookshelf) R.string.cache_manage_use_cache_success
                        else R.string.cache_manage_add_bookshelf_success
                    )
                    viewModel.load()
                } else {
                    toastOnUi(R.string.cache_manage_no_cache)
                }
            }.onFailure {
                toastOnUi(it.localizedMessage ?: getString(R.string.error))
            }
        }
    }

    override fun deleteBookCache(item: CacheBookItem) {
        if (currentItem(item) == null) return
        val generation = presentationGeneration
        val expectedStorage = viewModel.displayedStorageIdentity
        if (!CacheShelfUiPolicy.isSameStorage(expectedStorage, currentCacheStorageIdentity()) || expectedStorage == null) {
            toastOnUi(R.string.p8b_cache_storage_changed)
            return
        }
        selectDeleteTarget(
            item = item,
            localAvailable = item.localCachedCount > 0,
            remoteAvailable = item.hasRemoteCache()
        ) { target ->
            confirmDeleteTarget(target, 1) {
                if (!currentLease(generation)) {
                    toastOnUi(R.string.p8b_cache_item_changed)
                    return@confirmDeleteTarget
                }
                if (!CacheShelfUiPolicy.isSameStorage(expectedStorage, currentCacheStorageIdentity())) {
                    toastOnUi(R.string.p8b_cache_storage_changed)
                    return@confirmDeleteTarget
                }
                val current = currentItem(item)?.takeIf { !it.hasLockedCacheTask() && target.canDelete(it) }
                if (current == null) {
                    toastOnUi(R.string.p8b_cache_item_changed)
                    return@confirmDeleteTarget
                }
                viewModel.deleteBookCache(current, target, expectedStorage) { result ->
                    toastDeleteResult(result)
                }
            }
        }
    }

    override fun stopAudioCache(item: CacheBookItem) {
        AudioCacheTaskManager.togglePause(item.book.bookUrl)
    }

    override fun selectSource(item: CacheBookItem) {
        if (currentItem(item) == null) return
        val generation = presentationGeneration
        val variants = item.sourceVariants
        if (variants.size <= 1) return
        val labels: List<CharSequence> = variants.map { variant ->
            buildString {
                append(
                    if (variant.sourceAvailable) {
                        variant.sourceName
                    } else {
                        getString(R.string.cache_manage_source_deleted, variant.sourceName)
                    }
                )
                append(" · ")
                append(variant.cacheCountText(this@CacheManageActivity))
            }
        }
        selector(getString(R.string.cache_manage_select_source), labels) { _, index ->
            val variant = variants.getOrNull(index) ?: return@selector
            val current = currentItem(item)
            if (!currentLease(generation) || current == null || current.sourceVariants.none { it.sourceKey == variant.sourceKey }) {
                toastOnUi(R.string.p8b_cache_item_changed)
                return@selector
            }
            viewModel.selectSource(current.groupKey, variant.sourceKey)
        }
    }

    private fun uploadAll() {
        if (!storageReady()) return
        val items = displayedItems.filter { it.cachedCount > 0 && !it.hasLockedCacheTask() }
        if (items.isEmpty()) {
            toastOnUi(R.string.cache_manage_batch_empty)
            return
        }
        val queued = items.count { item ->
            WebDavTaskManager.enqueueCacheUpload(item) {
                viewModel.uploadCacheItem(item)
            }
        }
        toastOnUi(getString(R.string.cache_manage_batch_upload_queued, queued))
    }

    private fun deleteAll() {
        if (!storageReady()) return
        val generation = presentationGeneration
        val expectedStorage = viewModel.displayedStorageIdentity
        if (!CacheShelfUiPolicy.isSameStorage(expectedStorage, currentCacheStorageIdentity()) || expectedStorage == null) {
            toastOnUi(R.string.p8b_cache_storage_changed)
            return
        }
        val items = displayedItems.filter {
            !it.hasLockedCacheTask() && (it.localCachedCount > 0 || it.hasRemoteCache())
        }
        if (items.isEmpty()) {
            toastOnUi(R.string.cache_manage_batch_empty)
            return
        }
        val localAvailable = items.any { it.localCachedCount > 0 }
        val remoteAvailable = items.any { it.hasRemoteCache() }
        selectDeleteTarget(localAvailable = localAvailable, remoteAvailable = remoteAvailable) { target ->
            val targets = items.filter { item -> target.canDelete(item) }
            if (targets.isEmpty()) {
                toastOnUi(R.string.cache_manage_batch_empty)
                return@selectDeleteTarget
            }
            confirmDeleteTarget(target, targets.size) {
                if (!currentLease(generation)) {
                    toastOnUi(R.string.p8b_cache_item_changed)
                    return@confirmDeleteTarget
                }
                if (!CacheShelfUiPolicy.isSameStorage(expectedStorage, currentCacheStorageIdentity())) {
                    toastOnUi(R.string.p8b_cache_storage_changed)
                    return@confirmDeleteTarget
                }
                val current = targets.mapNotNull { currentItem(it) }.filter { !it.hasLockedCacheTask() && target.canDelete(it) }
                if (current.size != targets.size) {
                    toastOnUi(R.string.p8b_cache_item_changed)
                    return@confirmDeleteTarget
                }
                viewModel.deleteBookCaches(current, target, expectedStorage) { result ->
                    toastDeleteResult(result)
                }
            }
        }
    }

    private fun selectDeleteTarget(
        item: CacheBookItem? = null,
        localAvailable: Boolean,
        remoteAvailable: Boolean,
        onSelected: (CacheDeleteTarget) -> Unit
    ) {
        val targets = CacheDeleteTarget.entries.filter { target ->
            when (target) {
                CacheDeleteTarget.LOCAL -> localAvailable
                CacheDeleteTarget.REMOTE -> remoteAvailable
                CacheDeleteTarget.BOTH -> localAvailable && remoteAvailable
            }
        }
        if (targets.isEmpty()) {
            toastOnUi(R.string.cache_manage_no_cache)
            return
        }
        if (targets.size == 1) {
            onSelected(targets.first())
            return
        }
        val title = item?.let { getString(R.string.cache_manage_delete_book_title, it.book.name) }
            ?: getString(R.string.delete)
        selector(title, targets.map { getString(it.labelRes) }) { _, index ->
            targets.getOrNull(index)?.let(onSelected)
        }
    }

    private fun confirmDeleteTarget(
        target: CacheDeleteTarget,
        count: Int,
        onConfirmed: () -> Unit
    ) {
        val message = when (target) {
            CacheDeleteTarget.LOCAL -> getString(R.string.cache_manage_delete_local_confirm, count)
            CacheDeleteTarget.REMOTE -> getString(R.string.cache_manage_delete_remote_confirm, count)
            CacheDeleteTarget.BOTH -> getString(R.string.cache_manage_delete_both_confirm, count)
        }
        AndroidAlertBuilder(this).apply {
            setTitle(R.string.delete)
            setMessage(message)
            yesButton { onConfirmed() }
            noButton()
            show()
        }
    }

    private fun selectSyncStrategy(
        titleRes: Int,
        onSelected: (CacheSyncStrategy) -> Unit
    ) {
        val strategies = CacheSyncStrategy.entries
        selector(getString(titleRes), strategies.map { getString(it.labelRes) }) { _, index ->
            strategies.getOrNull(index)?.let(onSelected)
        }
    }

    private fun toastDeleteResult(result: CacheDeleteResult) {
        result.messageRes?.let {
            toastOnUi(it)
            return
        }
        toastOnUi(result.errorMessage ?: getString(R.string.error))
    }

    override fun onCacheChanged() {
        viewModel.load()
    }

    override fun openCacheChapter(book: Book, chapter: BookChapter) {
        val target = book.apply {
            durChapterIndex = chapter.index
            durChapterTitle = chapter.title
            durChapterPos = 0
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                appDb.bookDao.update(target)
            }
            startActivityForBook(target)
        }
    }
}

private fun CacheTaskStatus.isTerminalForListRefresh(): Boolean {
    return this == CacheTaskStatus.COMPLETED ||
        this == CacheTaskStatus.PAUSED ||
        this == CacheTaskStatus.CANCELLED ||
        this == CacheTaskStatus.FAILED
}

private fun WebDavTaskStatus.isTerminalForListRefresh(): Boolean {
    return this == WebDavTaskStatus.COMPLETED ||
        this == WebDavTaskStatus.CANCELLED ||
        this == WebDavTaskStatus.FAILED
}

private const val MISSING_TASK_RELOAD_INTERVAL_MS = 2500L
private const val MISSING_TASK_RELOAD_DELAY_MS = 250L
private const val TERMINAL_TASK_RELOAD_DELAY_MS = 600L
private const val MENU_SEARCH = 0x53ff
private const val MENU_SORT = 0x5400
private const val MENU_CONTAINER = 0x5401

enum class CacheManageSortMode(val titleRes: Int) {
    RECENT(R.string.cache_manage_sort_time),
    LAST_READ(R.string.cache_manage_sort_last_read),
    NAME(R.string.cache_manage_sort_name);

    fun comparator(): Comparator<CacheBookItem> {
        return when (this) {
            RECENT -> Comparator { o1, o2 ->
                o2.lastCacheUpdatedAt().compareTo(o1.lastCacheUpdatedAt()).takeIf { it != 0 }
                    ?: o1.book.name.cnCompare(o2.book.name).takeIf { it != 0 }
                    ?: o1.sourceName.cnCompare(o2.sourceName)
            }
            LAST_READ -> Comparator { o1, o2 ->
                o2.lastReadAt().compareTo(o1.lastReadAt()).takeIf { it != 0 }
                    ?: o1.book.name.cnCompare(o2.book.name).takeIf { it != 0 }
                    ?: o1.sourceName.cnCompare(o2.sourceName).takeIf { it != 0 }
                    ?: o2.lastCacheUpdatedAt().compareTo(o1.lastCacheUpdatedAt())
            }
            NAME -> Comparator { o1, o2 ->
                o1.book.name.cnCompare(o2.book.name).takeIf { it != 0 }
                    ?: o1.sourceName.cnCompare(o2.sourceName).takeIf { it != 0 }
                    ?: o2.lastCacheUpdatedAt().compareTo(o1.lastCacheUpdatedAt())
            }
        }
    }
}

private fun CacheBookItem.matchesSearch(key: String): Boolean {
    if (key.isBlank()) return true
    return book.name.contains(key, ignoreCase = true) ||
        book.author.contains(key, ignoreCase = true) ||
        sourceName.contains(key, ignoreCase = true) ||
        sourceVariants.any {
            it.book.name.contains(key, ignoreCase = true) ||
                it.book.author.contains(key, ignoreCase = true) ||
                it.sourceName.contains(key, ignoreCase = true)
        }
}

private fun CacheBookItem.lastCacheUpdatedAt(): Long {
    val variantTime = sourceVariants.maxOfOrNull {
        maxOf(it.localUpdatedAt, it.remoteUpdatedAt)
    } ?: 0L
    return maxOf(localUpdatedAt, remoteUpdatedAt, variantTime)
}

private fun CacheBookItem.lastReadAt(): Long {
    val variantTime = sourceVariants.maxOfOrNull { variant ->
        variant.book.durChapterTime.takeIf { variant.inBookshelf } ?: 0L
    } ?: 0L
    val itemTime = book.durChapterTime.takeIf { inBookshelf } ?: 0L
    return maxOf(itemTime, variantTime)
}

private fun CacheBookItem.hasLockedCacheTask(): Boolean {
    if (AudioCacheTaskManager.snapshot(book.bookUrl).locksCacheActions()) return true
    if (WebDavTaskManager.snapshot(cacheKey)?.active == true) return true
    return sourceVariants.any {
        AudioCacheTaskManager.snapshot(it.book.bookUrl).locksCacheActions() ||
            WebDavTaskManager.snapshot(it.cacheKey)?.active == true
    }
}

private fun AudioCacheTaskState?.locksCacheActions(): Boolean {
    return this?.active == true || this?.status == CacheTaskStatus.PAUSED
}

private fun CacheDeleteTarget.canDelete(item: CacheBookItem): Boolean {
    return when (this) {
        CacheDeleteTarget.LOCAL -> item.localCachedCount > 0
        CacheDeleteTarget.REMOTE -> item.hasRemoteCache()
        CacheDeleteTarget.BOTH -> item.localCachedCount > 0 || item.hasRemoteCache()
    }
}
