package io.legado.app.ui.book.changesource

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import io.legado.app.databinding.DialogBookChangeSourceBinding
import io.legado.app.help.book.isWebFile
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.source.edit.BookSourceEditActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.StartActivityContract
import io.legado.app.utils.dpToPx
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setLayout
import io.legado.app.utils.startActivity
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * 换源界面
 */
class ChangeBookSourceDialog() : BaseDialogFragment(R.layout.dialog_book_change_source),
    ChangeBookSourceAdapter.CallBack {

    constructor(name: String, author: String) : this() {
        arguments = Bundle().apply {
            putString("name", name)
            putString("author", author)
        }
    }

    private val binding by viewBinding(DialogBookChangeSourceBinding::bind)
    private val groups = linkedSetOf<String>()
    private var headerAdapter: ChangeSourceDialogHeaderAdapter? = null
    private var groupMenu = ChangeSourceGroupMenu()
    private var groupSnapshot by mutableStateOf<ChangeSourceGroupSnapshot?>(null)
    private var groupCaption by mutableStateOf("")
    private var checkAuthor by mutableStateOf(false)
    private var loadInfo by mutableStateOf(false)
    private var loadToc by mutableStateOf(false)
    private var loadWordCount by mutableStateOf(false)
    private var searching by mutableStateOf<Boolean?>(null)
    private val callBack: CallBack? get() = activity as? CallBack
    private val viewModel: ChangeBookSourceViewModel by viewModels()
    private val waitDialog by lazy { WaitDialog(requireContext()) }
    private val adapter by lazy { ChangeBookSourceAdapter(requireContext(), viewModel, this) }
    private var adapterDataObserver: RecyclerView.AdapterDataObserver? = null
    private val editSourceResult =
        registerForActivityResult(StartActivityContract(BookSourceEditActivity::class.java)) {
            val origin = it.data?.getStringExtra("origin") ?: return@registerForActivityResult
            viewModel.startSearch(origin)
        }
    private val searchFinishCallback: (isEmpty: Boolean) -> Unit = callback@{ isEmpty ->
        if (!isEmpty) return@callback
        val searchGroup = AppConfig.searchGroup
        if (searchGroup.isNotEmpty()) {
            val owner = viewLifecycleOwnerLiveData.value ?: return@callback
            owner.lifecycleScope.launch {
                context?.alert("搜索结果为空") {
                    setMessage("${searchGroup}分组搜索结果为空,是否切换到全部分组")
                    cancelButton()
                    okButton {
                        AppConfig.searchGroup = ""
                        if (isViewAlive()) {
                            upGroupMenuName()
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
        viewModel.initData(arguments, callBack?.oldBook, activity is ReadBookActivity)
        initHeader(view, savedInstanceState?.getBundle("changeSourceNativeSearch"))
        initRecyclerView()
        initBottomBar()
        initLiveData()
        viewModel.searchFinishCallback = searchFinishCallback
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
        viewModel.searchFinishCallback = null
        headerAdapter?.dispose()
        headerAdapter = null
        adapterDataObserver?.let { adapter.unregisterAdapterDataObserver(it) }
        adapterDataObserver = null
        binding.recyclerView.adapter = null
        super.onDestroyView()
    }

    private fun initHeader(routeView: View, savedSearch: Bundle?) {
        val owner = viewLifecycleOwner
        val header = ChangeSourceDialogHeaderAdapter(
            requireContext(),
            ownerCurrent = {
                view === routeView && owner.lifecycle.currentState.isAtLeast(STARTED) &&
                    routeView.isAttachedToWindow && dialog?.isShowing == true
            },
            onQueryChanged = { viewModel.screen(it) },
        )
        headerAdapter = header
        header.restoreState(savedSearch)
        groups.clear()
        groupMenu = ChangeSourceGroupMenu()
        groupSnapshot = null
        groupCaption = getString(R.string.group)
        checkAuthor = AppConfig.changeSourceCheckAuthor
        loadInfo = AppConfig.changeSourceLoadInfo
        loadToc = AppConfig.changeSourceLoadToc
        loadWordCount = AppConfig.changeSourceLoadWordCount
        searching = null

        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setLegadoContent {
            val expanded = header.expanded
            RouteHeader(
                title = viewModel.name,
                subtitle = if (expanded) null else viewModel.author,
                showBack = !expanded,
                includeStatusBarInsets = false,
                backgroundOverride = Color(primaryColor.forceOpaque()),
                foregroundOverride = Color(requireContext().getPrimaryTextColor(ColorUtils.isColorLight(primaryColor))),
                forceOpaque = true,
                onBack = { if (canAct(header) && !header.expanded) dismissAllowingStateLoss() },
                titleContentOverride = if (expanded) ({ header.SearchInput() }) else null,
                onOverflowOpening = {
                    checkAuthor = AppConfig.changeSourceCheckAuthor
                    loadInfo = AppConfig.changeSourceLoadInfo
                    loadToc = AppConfig.changeSourceLoadToc
                    loadWordCount = AppConfig.changeSourceLoadWordCount
                    if (groupSnapshot != null) refreshCurrentGroupSnapshot()
                },
                actions = listOf(
                    RouteHeaderAction(
                        id = R.id.menu_screen,
                        label = stringResource(R.string.screen),
                        icon = painterResource(R.drawable.ic_screen),
                        iconTint = Color(requireContext().titleTextColor),
                        visible = !expanded,
                        onClick = { header.openSearch() },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_start_stop,
                        label = stringResource(if (searching == false) R.string.refresh else R.string.stop),
                        icon = painterResource(when (searching) {
                            true -> R.drawable.ic_stop_black_24dp
                            false -> R.drawable.ic_refresh_black_24dp
                            null -> R.drawable.ic_refresh_white_24dp
                        }),
                        iconTint = Color(requireContext().titleTextColor),
                        onClick = { onHeaderAction(header, R.id.menu_start_stop) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_source_manage,
                        label = stringResource(R.string.book_source_manage),
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_source_manage) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_refresh_list,
                        label = stringResource(R.string.refresh_list),
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_refresh_list) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_check_author,
                        label = stringResource(R.string.checkAuthor),
                        checked = checkAuthor,
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_check_author) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_load_word_count,
                        label = stringResource(R.string.load_word_count),
                        checked = loadWordCount,
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_load_word_count) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_load_info,
                        label = stringResource(R.string.load_info),
                        checked = loadInfo,
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_load_info) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_load_toc,
                        label = stringResource(R.string.load_toc),
                        checked = loadToc,
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_load_toc) },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_group,
                        label = groupCaption,
                        placement = RouteHeaderPlacement.NEVER,
                        children = groupSnapshot?.choices.orEmpty().map { choice ->
                            RouteHeaderAction(
                                id = choice.id,
                                label = choice.label,
                                checked = choice.checked,
                                onClick = { selectHeaderGroup(header, choice) },
                            )
                        },
                    ),
                    RouteHeaderAction(
                        id = R.id.menu_close,
                        label = stringResource(R.string.close),
                        placement = RouteHeaderPlacement.NEVER,
                        onClick = { onHeaderAction(header, R.id.menu_close) },
                    ),
                ),
            )
        }
    }

    private fun initRecyclerView() {
        binding.recyclerView.addItemDecoration(VerticalDivider(requireContext()))
        binding.recyclerView.adapter = adapter
        adapterDataObserver = object : RecyclerView.AdapterDataObserver() {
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
        }.also(adapter::registerAdapterDataObserver)
    }

    private fun isViewAlive(): Boolean {
        val owner = viewLifecycleOwnerLiveData.value ?: return false
        return view != null && owner.lifecycle.currentState.isAtLeast(STARTED)
    }

    private fun initBottomBar() {
        val textColor = requireContext().primaryTextColor
        binding.tvDur.text = callBack?.oldBook?.originName
        binding.tvDur.typeface = requireContext().uiTypeface()
        binding.tvDur.setTextColor(textColor)
        binding.ivTop.setColorFilter(textColor)
        binding.ivBottom.setColorFilter(textColor)
        binding.tvDur.setOnClickListener {
            scrollToDurSource()
        }
        binding.ivTop.setOnClickListener {
            binding.recyclerView.scrollToPosition(0)
        }
        binding.ivBottom.setOnClickListener {
            binding.recyclerView.scrollToPosition(adapter.itemCount - 1)
        }
    }

    private fun initLiveData() {
        viewModel.searchStateData.observe(viewLifecycleOwner) {
            binding.refreshProgressBar.isAutoLoading = it
            searching = it
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(STARTED) {
                viewModel.searchDataFlow.conflate().collect {
                    adapter.setItems(it)
                    delay(1000)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(STARTED) {
                viewModel.changeSourceProgress
                    .drop(1)
                    .collect { (count, name) ->
                        binding.tvDur.text =
                            getString(
                                R.string.change_source_progress,
                                adapter.itemCount,
                                count,
                                viewModel.totalSourceCount,
                                name
                            )
                        delay(500)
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

    private fun canAct(header: ChangeSourceDialogHeaderAdapter): Boolean =
        headerAdapter === header && isViewAlive() && view?.isAttachedToWindow == true &&
            dialog?.isShowing == true

    private fun onHeaderAction(header: ChangeSourceDialogHeaderAdapter, id: Int) {
        if (!canAct(header)) return
        when (id) {
            R.id.menu_check_author -> {
                AppConfig.changeSourceCheckAuthor = !checkAuthor
                checkAuthor = !checkAuthor
                viewModel.refresh()
            }

            R.id.menu_load_info -> {
                AppConfig.changeSourceLoadInfo = !loadInfo
                loadInfo = !loadInfo
            }

            R.id.menu_load_toc -> {
                AppConfig.changeSourceLoadToc = !loadToc
                loadToc = !loadToc
            }

            R.id.menu_load_word_count -> {
                AppConfig.changeSourceLoadWordCount = !loadWordCount
                loadWordCount = !loadWordCount
                viewModel.onLoadWordCountChecked(loadWordCount)
            }

            R.id.menu_start_stop -> viewModel.startOrStopSearch()
            R.id.menu_source_manage -> startActivity<BookSourceActivity>()
            R.id.menu_close -> dismissAllowingStateLoss()
            R.id.menu_refresh_list -> viewModel.startRefreshList()
        }
    }

    private fun selectHeaderGroup(header: ChangeSourceDialogHeaderAdapter, choice: ChangeSourceGroupChoice) {
        if (!canAct(header) || groupSnapshot == null) return
        val current = refreshCurrentGroupSnapshot()
        val selected = groupMenu.select(choice, current) ?: return
        AppConfig.searchGroup = selected
        upGroupMenuName()
        lifecycleScope.launch(IO) {
            viewModel.stopSearch()
            if (viewModel.refresh()) {
                viewModel.startSearch()
            }
        }
    }

    private fun scrollToDurSource() {
        adapter.getItems().forEachIndexed { index, searchBook ->
            if (searchBook.bookUrl == oldBookUrl) {
                (binding.recyclerView.layoutManager as LinearLayoutManager)
                    .scrollToPositionWithOffset(index, 60.dpToPx())
                return
            }
        }
    }

    override fun changeTo(searchBook: SearchBook) {
        val oldBookType = callBack?.oldBook?.type ?: 0
        if (searchBook.sameBookTypeLocal(oldBookType)) {
            changeSource(searchBook) {
                dismissAllowingStateLoss()
            }
        } else {
            alert(
                titleResource = R.string.book_type_different,
                messageResource = R.string.soure_change_source
            ) {
                okButton {
                    changeSource(searchBook) {
                        dismissAllowingStateLoss()
                    }
                }
                cancelButton()
            }
        }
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

    private fun changeSource(searchBook: SearchBook, onSuccess: (() -> Unit)? = null) {
        waitDialog.setText(R.string.load_toc)
        waitDialog.show()
        val book = viewModel.bookMap[searchBook.primaryStr()] ?: searchBook.toBook()
        if (book.isWebFile) { //文件类书源不解析目录
            val source = appDb.bookSourceDao.getBookSource(book.origin)
            if (source == null) {
                AppLog.put("书源不存在", null, true)
                return
            }
            waitDialog.dismiss()
            callBack?.changeTo(source, book, emptyList())
            onSuccess?.invoke()
            return
        }
        val coroutine = viewModel.getToc(book, { toc, source ->
            waitDialog.dismiss()
            callBack?.changeTo(source, book, toc)
            onSuccess?.invoke()
        }, {
            waitDialog.dismiss()
            AppLog.put("换源获取目录出错\n$it", it, true)
        })
        waitDialog.setOnCancelListener {
            coroutine.cancel()
        }
    }

    /**
     * 更新分组菜单
     */
    private fun refreshCurrentGroupSnapshot(): ChangeSourceGroupSnapshot {
        val current = groupMenu.snapshot(
            groups, AppConfig.searchGroup,
            getString(R.string.group), getString(R.string.all_source),
            includeSelectedCaption = true,
        )
        // Preserve Book's explicit upGroupMenuName caption until actual
        // group data or persisted selection changed from the last snapshot.
        if (groupSnapshot != current) {
            groupSnapshot = current
            groupCaption = current.caption
        }
        return current
    }

    private fun upGroupMenu() {
        val snapshot = groupMenu.snapshot(
            groups, AppConfig.searchGroup,
            getString(R.string.group), getString(R.string.all_source),
            includeSelectedCaption = true,
        )
        groupSnapshot = snapshot
        groupCaption = snapshot.caption
    }

    private fun upGroupMenuName() {
        val selected = AppConfig.searchGroup
        groupCaption = if (selected.isEmpty()) getString(R.string.group)
            else getString(R.string.group) + "($selected)"
        // Unlike the old MenuItem title update, the checked projection must
        // also be refreshed for the next Compose submenu opening.
        if (groupSnapshot != null) {
            groupSnapshot = groupMenu.snapshot(
                groups, selected, getString(R.string.group), getString(R.string.all_source),
                includeSelectedCaption = true,
            )
        }
    }

    override fun observeLiveBus() {
        observeEvent<String>(EventBus.SOURCE_CHANGED) {
            adapter.notifyItemRangeChanged(
                0,
                adapter.itemCount,
                bundleOf(Pair("upCurSource", oldBookUrl))
            )
        }
    }

    interface CallBack {
        val oldBook: Book?
        fun changeTo(source: BookSource, book: Book, toc: List<BookChapter>)
    }

}
