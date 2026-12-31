package io.legado.app.ui.book.searchContent

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.appcompat.widget.SearchView
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeader
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.foundation.layout.consumeWindowInsets
import io.legado.app.ui.book.BookSecondaryUiPolicy
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.ActivitySearchContentBinding
import io.legado.app.help.IntentData
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.ui.widget.recycler.UpLinearLayoutManager
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.applyNavigationBarMargin
import io.legado.app.utils.applyTint
import io.legado.app.utils.invisible
import io.legado.app.utils.observeEvent
import io.legado.app.utils.postEvent
import io.legado.app.utils.showSoftInput
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


class SearchContentActivity :
    VMBaseActivity<ActivitySearchContentBinding, SearchContentViewModel>(),
    SearchContentAdapter.Callback {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode


    override val binding by viewBinding(ActivitySearchContentBinding::inflate)
    override val viewModel by viewModels<SearchContentViewModel>()
    private val adapter by lazy { SearchContentAdapter(this, this) }
    private val mLayoutManager by lazy { UpLinearLayoutManager(this) }
    private val searchInput by lazy { OverflowRouteSearchInput(this) }
    private val searchView: SearchView get() = searchInput.input
    private var headerReplace by mutableStateOf(SearchContentViewModel.replaceEnabled)
    private var headerRegex by mutableStateOf(SearchContentViewModel.regexReplace)
    private var durChapterIndex = 0
    private var searchJob: Job? = null
    private var initJob: Job? = null
    @Volatile private var searchGeneration = 0L

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.llSearchBaseInfo.setBackgroundResource(R.drawable.bg_search_glass_panel)
        binding.llSearchBaseInfo.applyNavigationBarMargin()
        binding.tvCurrentSearchInfo.setTextColor(primaryTextColor)
        binding.tvSearchEmptyPrompt.setTextColor(primaryTextColor)
        binding.ivSearchContentTop.setColorFilter(primaryTextColor)
        binding.ivSearchContentBottom.setColorFilter(primaryTextColor)
        val searchResultList = IntentData.get<List<SearchResult>>("searchResultList")
        val position = intent.getIntExtra("searchResultIndex", 0)
        val noSearchResult = searchResultList == null
        initSearchView(noSearchResult)
        initRouteHeader()
        initRecyclerView()
        initView()
        val bookUrl = intent.getStringExtra("bookUrl") ?: return
        viewModel.initBook(bookUrl) {
            initSearchResultList(searchResultList, position)
            initBook(noSearchResult)
        }
    }

    private fun initRouteHeader() {
        binding.routeHeader.consumeWindowInsets = false
        binding.routeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.routeHeader.setLegadoContent {
            RouteHeader(
                title = stringResource(R.string.search),
                onBack = { supportFinishAfterTransition() },
                titleContentOverride = { searchInput.Content(40.dp) },
                onOverflowOpening = { refreshHeaderChecks() },
                actions = listOf(
                    RouteHeaderAction(id = R.id.menu_enable_replace, label = stringResource(R.string.replace), placement = RouteHeaderPlacement.NEVER, checked = headerReplace, onClick = { dispatchHeaderAction(R.id.menu_enable_replace) }),
                    RouteHeaderAction(id = R.id.menu_enable_regex, label = stringResource(R.string.regex), placement = RouteHeaderPlacement.NEVER, checked = headerRegex, onClick = { dispatchHeaderAction(R.id.menu_enable_regex) }),
                ),
            )
        }
    }

    private fun refreshHeaderChecks() {
        headerReplace = SearchContentViewModel.replaceEnabled
        headerRegex = SearchContentViewModel.regexReplace
    }

    private fun dispatchHeaderAction(id: Int) {
        when (id) {
            R.id.menu_enable_replace -> SearchContentViewModel.replaceEnabled = !SearchContentViewModel.replaceEnabled
            R.id.menu_enable_regex -> SearchContentViewModel.regexReplace = !SearchContentViewModel.regexReplace
        }
        refreshHeaderChecks()
    }

    private fun initSearchResultList(list: List<SearchResult>?, position: Int) {
        list ?: return
        if (list.isNotEmpty()) binding.tvSearchEmptyPrompt.invisible()
        viewModel.searchResultList.addAll(list)
        viewModel.searchResultCounts = list.size
        adapter.setItems(list)
        binding.recyclerView.scrollToPosition(position)
    }

    private fun initSearchView(requestFocus: Boolean) {
        searchView.applyTint(primaryTextColor)
        searchView.isSubmitButtonEnabled = true
        searchView.queryHint = getString(R.string.search)
        if (requestFocus) {
            searchView.isIconified = false
            searchInput.requestFocusOnAttach()
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                startContentSearch(query.trim())
                searchInput.cancelPendingFocus()
                searchView.clearFocus()
                return false
            }

            override fun onQueryTextChange(newText: String): Boolean {
                return false
            }
        })
    }

    private fun initRecyclerView() {
        binding.recyclerView.layoutManager = mLayoutManager
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = adapter
    }

    private fun initView() {
        binding.ivSearchContentTop.setOnClickListener {
            mLayoutManager.scrollToPositionWithOffset(0, 0)
        }
        binding.ivSearchContentBottom.setOnClickListener {
            if (adapter.itemCount > 0) {
                mLayoutManager.scrollToPositionWithOffset(adapter.itemCount - 1, 0)
            }
        }
        binding.tvCurrentSearchInfo.setOnClickListener {
            searchView.allViews.forEach { view ->
                if (view is EditText) {
                    view.showSoftInput()
                    return@setOnClickListener
                }
            }
        }
        binding.fbStop.setOnClickListener {
            searchGeneration++ // invalidate already queued UI callbacks from the stopped search
            searchJob?.cancel()
            binding.fbStop.invisible()
            binding.refreshProgressBar.isAutoLoading = false
            binding.tvCurrentSearchInfo.text = getString(R.string.p4_search_stopped_count, viewModel.searchResultCounts)
            if (adapter.itemCount == 0) {
                binding.tvSearchEmptyPrompt.setText(R.string.p4_search_stopped)
                binding.tvSearchEmptyPrompt.visible()
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun initBook(submit: Boolean = true) {
        binding.tvCurrentSearchInfo.text =
            this.getString(R.string.search_content_size) + ": ${viewModel.searchResultCounts}"
        viewModel.book?.let {
            initCacheFileNames(it)
            durChapterIndex = it.durChapterIndex
            intent.getStringExtra("searchWord")?.let { searchWord ->
                searchView.setQuery(searchWord, submit)
            }
        }
    }

    private fun initCacheFileNames(book: Book) {
        initJob = lifecycleScope.launch {
            withContext(IO) {
                viewModel.cacheChapterNames.addAll(BookHelp.getChapterFiles(book))
            }
            adapter.notifyItemRangeChanged(0, adapter.itemCount, true)
        }
    }

    override fun observeLiveBus() {
        observeEvent<Pair<Book, BookChapter>>(EventBus.SAVE_CONTENT) { (book, chapter) ->
            viewModel.book?.bookUrl?.let { bookUrl ->
                if (book.bookUrl == bookUrl) {
                    viewModel.cacheChapterNames.addAll(BookHelp.getChapterCacheFileNames(book, chapter))
                    adapter.notifyItemChanged(chapter.index, true)
                }
            }
        }
    }

    @SuppressLint("SetTextI18n")
    fun startContentSearch(query: String) {
        // 按章节搜索内容
        if (query.isBlank()) return
        val generation = ++searchGeneration
        searchJob?.cancel()
        adapter.clearItems()
        binding.tvSearchEmptyPrompt.setText(R.string.p4_searching_books)
        binding.tvSearchEmptyPrompt.visible()
        viewModel.searchResultList.clear()
        viewModel.searchResultCounts = 0
        binding.tvCurrentSearchInfo.text = getString(R.string.search_content_size) + ": 0"
        viewModel.lastQuery = query
        binding.refreshProgressBar.isAutoLoading = true
        binding.fbStop.visible()
        searchJob = lifecycleScope.launch(IO) {
            initJob?.join()
            val completed = kotlin.runCatching {
                appDb.bookChapterDao.getChapterList(viewModel.bookUrl).forEach { bookChapter ->
                    ensureActive()
                    val searchResults = if (isLocalBook
                        || BookHelp.getChapterCacheFileNames(
                            viewModel.book ?: return@forEach,
                            bookChapter
                        ).any(viewModel.cacheChapterNames::contains)
                    ) {
                        viewModel.searchChapter(query, bookChapter)
                    } else {
                        return@forEach
                    }
                    ensureActive()
                    if (searchResults.isNotEmpty()) {
                        binding.tvCurrentSearchInfo.post {
                            // A single main-thread commit updates model, count and adapter together.
                            if (!BookSecondaryUiPolicy.appendAcceptedResults(generation, searchGeneration,
                                    viewModel.searchResultList, searchResults)) return@post
                            viewModel.searchResultCounts = viewModel.searchResultList.size
                            binding.tvSearchEmptyPrompt.invisible()
                            binding.tvCurrentSearchInfo.text =
                                this@SearchContentActivity.getString(R.string.search_content_size) + ": ${viewModel.searchResultCounts}"
                            adapter.addItems(searchResults)
                        }
                    }
                }
            }.onFailure {
                if (it !is kotlinx.coroutines.CancellationException) AppLog.put("全文搜索出错\n${it.localizedMessage}", it)
            }.isSuccess
            // Posted on the same View after all result-batch callbacks; decide emptiness here.
            binding.tvCurrentSearchInfo.post {
                if (!BookSecondaryUiPolicy.isCurrentGeneration(generation, searchGeneration)) return@post
                binding.fbStop.invisible()
                if (completed && viewModel.searchResultList.isEmpty()) {
                    binding.tvSearchEmptyPrompt.invisible()
                    adapter.addItem(SearchResult(resultText = getString(R.string.search_content_empty)))
                } else if (!completed) {
                    binding.tvCurrentSearchInfo.text = getString(R.string.p4_search_failed_count, viewModel.searchResultCounts)
                    if (adapter.itemCount == 0) {
                        binding.tvSearchEmptyPrompt.setText(R.string.p4_search_failed)
                        binding.tvSearchEmptyPrompt.visible()
                    }
                }
                binding.refreshProgressBar.isAutoLoading = false
            }
        }
    }

    private val isLocalBook: Boolean
        get() = viewModel.book?.isLocal == true

    override fun openSearchResult(searchResult: SearchResult, index: Int) {
        searchGeneration++
        searchJob?.cancel()
        val acceptedResults = viewModel.searchResultList.toList()
        postEvent(EventBus.SEARCH_RESULT, acceptedResults)
        val searchData = Intent()
        val key = System.currentTimeMillis()
        IntentData.put("searchResult$key", searchResult)
        IntentData.put("searchResultList$key", acceptedResults)
        searchData.putExtra("key", key)
        searchData.putExtra("index", index)
        setResult(RESULT_OK, searchData)
        finish()
    }

    override fun durChapterIndex(): Int {
        return durChapterIndex
    }

}
