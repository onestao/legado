package io.legado.app.ui.book.changesource

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle.State.STARTED
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.SearchBook
import io.legado.app.databinding.DialogChapterChangeSourceBinding
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.elevation
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.source.edit.BookSourceEditActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.StartActivityContract
import io.legado.app.utils.dpToPx
import io.legado.app.utils.gone
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setLayout
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch


class ChangeChapterSourceDialog() : BaseDialogFragment(R.layout.dialog_chapter_change_source),
    ChangeChapterSourceAdapter.CallBack,
    ChangeChapterTocAdapter.Callback {

    constructor(name: String, author: String, chapterIndex: Int, chapterTitle: String) : this() {
        arguments = Bundle().apply {
            putString("name", name)
            putString("author", author)
            putInt("chapterIndex", chapterIndex)
            putString("chapterTitle", chapterTitle)
        }
    }

    private val binding by viewBinding(DialogChapterChangeSourceBinding::bind)
    private val groups = linkedSetOf<String>()
    private var groupMenu = ChangeSourceGroupMenu()
    private var headerGroups by mutableStateOf<ChangeSourceGroupSnapshot?>(null)
    private var headerAdapter: ChangeSourceDialogHeaderAdapter? = null
    private var headerSearching by mutableStateOf<Boolean?>(null)
    private var headerCheckAuthor by mutableStateOf(false)
    private var headerLoadInfo by mutableStateOf(false)
    private var headerLoadToc by mutableStateOf(false)
    private var headerLoadWordCount by mutableStateOf(false)
    private val callBack: CallBack? get() = activity as? CallBack
    private val viewModel: ChangeChapterSourceViewModel by viewModels()
    private val editSourceResult =
        registerForActivityResult(StartActivityContract(BookSourceEditActivity::class.java)) {
            viewModel.startSearch()
        }
    private val searchBookAdapter by lazy {
        ChangeChapterSourceAdapter(requireContext(), viewModel, this)
    }
    private var searchBookAdapterDataObserver: RecyclerView.AdapterDataObserver? = null
    private val tocAdapter by lazy {
        ChangeChapterTocAdapter(requireContext(), this)
    }
    private val contentSuccess: (content: String) -> Unit = contentSuccess@{
        if (!isViewAlive()) return@contentSuccess
        binding.loadingToc.gone()
        callBack?.replaceContent(it)
        dismissAllowingStateLoss()
    }
    private var searchBook: SearchBook? = null
    private val searchFinishCallback: (isEmpty: Boolean) -> Unit = callback@{ isEmpty ->
        if (!isEmpty) return@callback
        val searchGroup = AppConfig.searchGroup
        if (searchGroup.isNotEmpty()) {
            val owner = viewLifecycleOwnerLiveData.value ?: return@callback
            owner.lifecycleScope.launch {
                context?.alert("搜索结果为空") {
                    setMessage("${searchGroup}分组搜索结果为空,是否切换到全部分组")
                    noButton()
                    yesButton {
                        AppConfig.searchGroup = ""
                        if (isViewAlive()) {
                            upGroupMenu()
                        }
                        viewModel.startSearch()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        setLayout(1f, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()
        val surfaceColor = context.changeSourceSurfaceColor()
        val mutedColor = context.changeSourceMutedColor()
        view.background = context.changeSourceDialogBackground()
        view.clipToOutline = true
        binding.recyclerView.setBackgroundColor(surfaceColor)
        binding.llBottomBar.setBackgroundColor(mutedColor)
        binding.clToc.setBackgroundColor(surfaceColor)
        binding.recyclerViewToc.setBackgroundColor(surfaceColor)
        binding.flHideToc.setBackgroundColor(mutedColor)
        viewModel.initData(arguments, callBack?.oldBook, activity is ReadBookActivity)
        headerSearching = null
        groups.clear()
        groupMenu = ChangeSourceGroupMenu()
        headerGroups = null
        refreshHeaderChecks()
        initHeader(view, savedInstanceState?.getBundle("changeSourceNativeSearch"))
        initView()
        initRecyclerView()
        initBottomBar()
        initLiveData()
        viewModel.searchFinishCallback = searchFinishCallback
        activity?.onBackPressedDispatcher?.addCallback(viewLifecycleOwner) {
            if (binding.clToc.isVisible) {
                binding.clToc.gone()
                return@addCallback
            }
            dismissAllowingStateLoss()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        headerAdapter?.saveState()?.let { outState.putBundle("changeSourceNativeSearch", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        headerAdapter?.ownerResumed()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.searchFinishCallback = null
    }

    override fun onDestroyView() {
        headerAdapter?.dispose()
        headerAdapter = null
        viewModel.searchFinishCallback = null
        searchBookAdapterDataObserver?.let {
            searchBookAdapter.unregisterAdapterDataObserver(it)
        }
        searchBookAdapterDataObserver = null
        binding.recyclerView.adapter = null
        binding.recyclerViewToc.adapter = null
        super.onDestroyView()
    }

    private fun refreshHeaderChecks() {
        headerCheckAuthor = AppConfig.changeSourceCheckAuthor
        headerLoadInfo = AppConfig.changeSourceLoadInfo
        headerLoadToc = AppConfig.changeSourceLoadToc
        headerLoadWordCount = AppConfig.changeSourceLoadWordCount
    }

    private fun initHeader(ownerView: View, savedSearch: Bundle?) {
        val owner = viewLifecycleOwner
        fun ownerCurrent(): Boolean = view === ownerView &&
            owner.lifecycle.currentState.isAtLeast(STARTED) &&
            ownerView.isAttachedToWindow && dialog?.isShowing == true
        val adapter = ChangeSourceDialogHeaderAdapter(
            context = requireContext(),
            ownerCurrent = ::ownerCurrent,
            onQueryChanged = viewModel::screen,
        )
        headerAdapter = adapter
        adapter.restoreState(savedSearch)
        binding.composeHeader.apply {
            consumeWindowInsets = false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val searchExpanded = adapter.expanded
                    val searchIcon = when (headerSearching) {
                        true -> R.drawable.ic_stop_black_24dp
                        false -> R.drawable.ic_refresh_black_24dp
                        null -> R.drawable.ic_refresh_white_24dp
                    }
                    val searchLabel = if (headerSearching == false) R.string.refresh else R.string.stop
                    RouteHeader(
                        title = viewModel.chapterTitle,
                        onBack = {},
                        showBack = false,
                        includeStatusBarInsets = false,
                        backgroundOverride = Color(primaryColor.forceOpaque()),
                        forceOpaque = true,
                        titleContentOverride = if (searchExpanded) {
                            { adapter.SearchInput() }
                        } else null,
                        onOverflowOpening = {
                            refreshHeaderChecks()
                            if (headerGroups != null) upGroupMenu()
                        },
                        actions = listOf(
                            RouteHeaderAction(
                                id = R.id.menu_screen,
                                label = stringResource(R.string.screen),
                                icon = painterResource(R.drawable.ic_screen),
                                visible = !searchExpanded,
                                onClick = { if (ownerCurrent()) adapter.openSearch() },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_start_stop,
                                label = stringResource(searchLabel),
                                icon = painterResource(searchIcon),
                                onClick = { if (ownerCurrent()) viewModel.startOrStopSearch() },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_source_manage,
                                label = stringResource(R.string.book_source_manage),
                                placement = RouteHeaderPlacement.NEVER,
                                onClick = { if (ownerCurrent()) startActivity<BookSourceActivity>() },
                            ),
                            // The old shared menu exposed these two rows but this
                            // chapter dialog never dispatched either action.
                            RouteHeaderAction(
                                id = R.id.menu_refresh_list,
                                label = stringResource(R.string.refresh_list),
                                placement = RouteHeaderPlacement.NEVER,
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_check_author,
                                label = stringResource(R.string.checkAuthor),
                                placement = RouteHeaderPlacement.NEVER,
                                checked = headerCheckAuthor,
                                onClick = {
                                    if (ownerCurrent()) {
                                        AppConfig.changeSourceCheckAuthor = !headerCheckAuthor
                                        headerCheckAuthor = AppConfig.changeSourceCheckAuthor
                                        viewModel.refresh()
                                    }
                                },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_load_word_count,
                                label = stringResource(R.string.load_word_count),
                                placement = RouteHeaderPlacement.NEVER,
                                checked = headerLoadWordCount,
                                onClick = {
                                    if (ownerCurrent()) {
                                        AppConfig.changeSourceLoadWordCount = !headerLoadWordCount
                                        headerLoadWordCount = AppConfig.changeSourceLoadWordCount
                                        viewModel.onLoadWordCountChecked(headerLoadWordCount)
                                    }
                                },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_load_info,
                                label = stringResource(R.string.load_info),
                                placement = RouteHeaderPlacement.NEVER,
                                checked = headerLoadInfo,
                                onClick = {
                                    if (ownerCurrent()) {
                                        AppConfig.changeSourceLoadInfo = !headerLoadInfo
                                        headerLoadInfo = AppConfig.changeSourceLoadInfo
                                    }
                                },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_load_toc,
                                label = stringResource(R.string.load_toc),
                                placement = RouteHeaderPlacement.NEVER,
                                checked = headerLoadToc,
                                onClick = {
                                    if (ownerCurrent()) {
                                        AppConfig.changeSourceLoadToc = !headerLoadToc
                                        headerLoadToc = AppConfig.changeSourceLoadToc
                                    }
                                },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_group,
                                label = headerGroups?.caption ?: stringResource(R.string.group),
                                placement = RouteHeaderPlacement.NEVER,
                                children = headerGroups?.choices.orEmpty().map { choice ->
                                    RouteHeaderAction(
                                        id = choice.id,
                                        label = choice.label,
                                        checked = choice.checked,
                                        onClick = { if (ownerCurrent()) selectHeaderGroup(choice) },
                                    )
                                },
                            ),
                            RouteHeaderAction(
                                id = R.id.menu_close,
                                label = stringResource(R.string.close),
                                placement = RouteHeaderPlacement.NEVER,
                            ),
                        ),
                    )
                }
            }
        }
    }

    private fun initView() {
        binding.ivHideToc.setOnClickListener {
            binding.clToc.gone()
        }
        binding.flHideToc.elevation = requireContext().elevation
    }

    private fun initRecyclerView() {
        binding.recyclerView.addItemDecoration(VerticalDivider(requireContext()))
        binding.recyclerView.adapter = searchBookAdapter
        searchBookAdapterDataObserver = object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                if (positionStart == 0 && isViewAlive()) {
                    binding.recyclerView.scrollToPosition(0)
                }
            }

            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                if (toPosition == 0 && isViewAlive()) {
                    binding.recyclerView.scrollToPosition(0)
                }
            }
        }.also(searchBookAdapter::registerAdapterDataObserver)
        binding.recyclerViewToc.adapter = tocAdapter
    }

    private fun initBottomBar() {
        binding.tvDur.text = callBack?.oldBook?.originName
        binding.tvDur.setOnClickListener {
            scrollToDurSource()
        }
        binding.ivTop.setOnClickListener {
            binding.recyclerView.scrollToPosition(0)
        }
        binding.ivBottom.setOnClickListener {
            binding.recyclerView.scrollToPosition(searchBookAdapter.itemCount - 1)
        }
    }

    private fun initLiveData() {
        viewModel.searchStateData.observe(viewLifecycleOwner) {
            binding.refreshProgressBar.isAutoLoading = it
            headerSearching = it
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(STARTED) {
                viewModel.searchDataFlow.conflate().collect {
                    searchBookAdapter.setItems(it)
                    delay(1000)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(STARTED) {
                appDb.bookSourceDao.flowEnabledGroups().conflate().collect {
                    groups.clear()
                    groups.addAll(it)
                    upGroupMenu()
                }
            }
        }
    }

    private fun selectHeaderGroup(expected: ChangeSourceGroupChoice) {
        upGroupMenu()
        val current = headerGroups ?: return
        val selected = groupMenu.select(expected, current) ?: return
        AppConfig.searchGroup = selected
        upGroupMenu()
        lifecycleScope.launch(IO) {
            viewModel.stopSearch()
            if (viewModel.refresh()) {
                viewModel.startSearch()
            }
        }
    }

    private fun scrollToDurSource() {
        searchBookAdapter.getItems().forEachIndexed { index, searchBook ->
            if (searchBook.bookUrl == oldBookUrl) {
                (binding.recyclerView.layoutManager as LinearLayoutManager)
                    .scrollToPositionWithOffset(index, 60.dpToPx())
                return
            }
        }
    }

    override fun openToc(searchBook: SearchBook) {
        if (!isViewAlive()) return
        this.searchBook = searchBook
        tocAdapter.setItems(null)
        binding.clToc.visible()
        binding.loadingToc.visible()
        val book = searchBook.toBook()
        viewModel.getToc(book, tocSuccess@{ toc: List<BookChapter>, _: BookSource ->
            if (!isViewAlive()) return@tocSuccess
            tocAdapter.durChapterIndex =
                BookHelp.getDurChapter(viewModel.chapterIndex, viewModel.chapterTitle, toc)
            binding.loadingToc.gone()
            tocAdapter.setItems(toc)
            binding.recyclerViewToc.scrollToPosition(tocAdapter.durChapterIndex - 5)
        }, tocError@{
            if (!isViewAlive()) return@tocError
            binding.clToc.gone()
            AppLog.put("单章换源获取目录出错\n$it", it, true)
        })
    }

    override val oldBookUrl: String?
        get() = callBack?.oldBook?.bookUrl

    override fun topSource(searchBook: SearchBook) {
        viewModel.topSource(searchBook)
    }

    override fun bottomSource(searchBook: SearchBook) {
        viewModel.bottomSource(searchBook)
    }

    override fun editSource(searchBook: SearchBook) {
        editSourceResult.launch {
            putExtra("sourceUrl", searchBook.origin)
        }
    }

    override fun disableSource(searchBook: SearchBook) {
        viewModel.disableSource(searchBook)
    }

    override fun deleteSource(searchBook: SearchBook) {
        viewModel.del(searchBook)
        if (oldBookUrl == searchBook.bookUrl) {
            viewModel.autoChangeSource(callBack?.oldBook?.type) { book, toc, source ->
                callBack?.changeTo(source, book, toc)
            }
        }
    }

    override fun setBookScore(searchBook: SearchBook, score: Int) {
        viewModel.setBookScore(searchBook, score)
    }

    override fun getBookScore(searchBook: SearchBook): Int {
        return viewModel.getBookScore(searchBook)
    }

    override fun clickChapter(bookChapter: BookChapter, nextChapterUrl: String?) {
        if (!isViewAlive()) return
        searchBook?.let {
            binding.loadingToc.visible()
            viewModel.getContent(it.toBook(), bookChapter, nextChapterUrl, contentSuccess, contentError@{ msg ->
                if (!isViewAlive()) return@contentError
                binding.loadingToc.gone()
                binding.clToc.gone()
                toastOnUi(msg)
            })
        }
    }

    private fun isViewAlive(): Boolean {
        val owner = viewLifecycleOwnerLiveData.value ?: return false
        return view != null && owner.lifecycle.currentState.isAtLeast(STARTED)
    }

    /**
     * 更新分组菜单
     */
    private fun upGroupMenu() {
        headerGroups = groupMenu.snapshot(
            groups = groups,
            selected = AppConfig.searchGroup,
            groupLabel = getString(R.string.group),
            allLabel = getString(R.string.all_source),
            includeSelectedCaption = false,
        )
    }

    override fun observeLiveBus() {
        observeEvent<String>(EventBus.SOURCE_CHANGED) {
            searchBookAdapter.notifyItemRangeChanged(
                0,
                searchBookAdapter.itemCount,
                bundleOf(Pair("upCurSource", oldBookUrl))
            )
        }
    }

    interface CallBack {
        val oldBook: Book?
        fun changeTo(source: BookSource, book: Book, toc: List<BookChapter>)
        fun replaceContent(content: String)
    }

}
