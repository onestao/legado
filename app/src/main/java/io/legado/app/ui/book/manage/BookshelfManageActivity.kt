package io.legado.app.ui.book.manage

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.ActivityArrangeBookBinding
import io.legado.app.databinding.DialogBookAutoTaskBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.book.contains
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.AutoTaskBookSettings
import io.legado.app.ui.book.group.GroupManageDialog
import io.legado.app.ui.book.group.GroupSelectDialog
import io.legado.app.ui.book.info.BookInfoNavigator
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.ui.widget.recycler.DragSelectTouchHelper
import io.legado.app.ui.widget.recycler.ItemTouchCallback
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.applyTint
import io.legado.app.utils.cnCompare
import io.legado.app.utils.dpToPx
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.startActivity
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 书架管理
 */
class BookshelfManageActivity :
    VMBaseActivity<ActivityArrangeBookBinding, BookshelfManageViewModel>(),
    BookAdapter.CallBack,
    SourcePickerDialog.Callback,
    GroupSelectDialog.CallBack {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !AppConfig.isEInkMode


    override val binding by viewBinding(ActivityArrangeBookBinding::inflate)
    override val viewModel by viewModels<BookshelfManageViewModel>()
    override val groupList: ArrayList<BookGroup> = arrayListOf()
    private val groupRequestCode = 22
    private val addToGroupRequestCode = 34
    private val removeToGroupRequestCode = 42
    private val adapter by lazy { BookAdapter(this, this, viewModel.selectedBooks) }
    private var selectedUrls by mutableStateOf<List<String>>(emptyList())
    private var totalCount by mutableStateOf(0)
    private var listLoaded = false
    private val itemTouchCallback by lazy { ItemTouchCallback(adapter) }
    private var booksFlowJob: Job? = null
    private data class HeaderGroup(val groupId: Long, val title: String, val actionId: Int)
    private val groupActionIds = mutableMapOf<Long, Int>()
    private var headerGroups by mutableStateOf<List<HeaderGroup>>(emptyList())
    private var headerOpenInfo by mutableStateOf(AppConfig.openBookInfoByClickTitle)
    private var restoreSearchFocus = false
    private val searchView: SearchView by lazy {
        // The exact legacy input remains native; its Compose slot is business
        // input, never a menu glyph wrapper or a second Toolbar.
        layoutInflater.inflate(R.layout.view_search, null, false) as SearchView
    }
    private var books: List<Book>? = null
    private val waitDialog by lazy { WaitDialog(this) }
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            alert(R.string.export_success) {
                if (uri.toString().isAbsUrl()) {
                    setMessage(DirectLinkUpload.getSummary())
                }
                val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                    editView.hint = getString(R.string.path)
                    editView.setText(uri.toString())
                }
                customView { alertBinding.root }
                okButton {
                    sendToClip(uri.toString())
                }
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        if (!viewModel.scopeInitialized) {
            viewModel.groupId = intent.getLongExtra("groupId", -1)
            viewModel.scopeInitialized = true
        }
        lifecycleScope.launch {
            viewModel.groupName = withContext(IO) {
                appDb.bookGroupDao.getByID(viewModel.groupId)?.groupName
                    ?: getString(R.string.no_group)
            }
            upTitle()
        }
        initOtherView()
        initRecyclerView()
        initSearchView()
        initHeader()
        initGroupData()
        upBookDataByGroupId()
    }

    override fun observeLiveBus() {
        viewModel.batchChangeSourceState.observe(this) {
            if (it) {
                waitDialog.setText(R.string.change_source_batch)
                waitDialog.show()
            } else {
                waitDialog.dismiss()
            }
        }
        viewModel.batchChangeSourceProcessLiveData.observe(this) {
            waitDialog.setText(it)
        }
    }

    private fun initHeader() {
        // Preserve the native TitleBar contract: draw within top insets without
        // consuming their dispatch to native siblings/body (including API 24–29).
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setContent {
            LegadoComposeTheme {
                RouteHeader(
                    title = stringResource(R.string.bookshelf_management),
                    onBack = { supportFinishAfterTransition() },
                    titleContentOverride = {
                        AndroidView(
                            factory = { context -> createSearchInputHost(context) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(40.dp),
                            onReset = null,
                            onRelease = { host ->
                                if (searchView.parent === host) {
                                    restoreSearchFocus = searchView.hasFocus()
                                    host.removeView(searchView)
                                }
                            },
                        )
                    },
                    onOverflowOpening = { headerOpenInfo = AppConfig.openBookInfoByClickTitle },
                    actions = listOf(
                        RouteHeaderAction(
                            id = R.id.menu_book_group, label = stringResource(R.string.group),
                            icon = painterResource(R.drawable.ic_groups),
                            children = listOf(
                                RouteHeaderAction(
                                    id = R.id.menu_group_manage,
                                    label = stringResource(R.string.group_manage),
                                    onClick = { showDialogFragment<GroupManageDialog>() },
                                ),
                            ) + headerGroups.map { group ->
                                RouteHeaderAction(id = group.actionId, label = group.title,
                                    onClick = { selectHeaderGroup(group) })
                            },
                        ),
                        RouteHeaderAction(
                            id = R.id.menu_export_all_use_book_source,
                            label = stringResource(R.string.export_all_use_book_source),
                            placement = RouteHeaderPlacement.NEVER,
                            onClick = { exportAllBookSources() },
                        ),
                        RouteHeaderAction(
                            id = R.id.menu_open_book_info_by_click_title,
                            label = stringResource(R.string.open_book_info_by_click_title),
                            checked = headerOpenInfo, placement = RouteHeaderPlacement.NEVER,
                            onClick = {
                                AppConfig.openBookInfoByClickTitle = !AppConfig.openBookInfoByClickTitle
                                headerOpenInfo = AppConfig.openBookInfoByClickTitle
                                adapter.notifyItemRangeChanged(0, adapter.itemCount)
                            },
                        ),
                    ),
                )
            }
        }
    }

    private fun createSearchInputHost(context: android.content.Context): FrameLayout {
        val input = searchView
        val focused = input.hasFocus() || restoreSearchFocus
        restoreSearchFocus = false
        // AndroidView's onRelease does not itself detach the native child
        // from its holder. Only this Activity's owned search input is moved.
        (input.parent as? FrameLayout)?.removeView(input)
        return FrameLayout(context).apply {
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
            if (focused) input.post {
                if (input.parent === this && input.isAttachedToWindow) {
                    input.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.requestFocus()
                }
            }
        }
    }

    private fun selectHeaderGroup(expected: HeaderGroup) {
        // Group IDs are actual DB keys. A dynamic submenu obtained before a
        // refresh may not select a different group with the same name/order.
        if (headerGroups.none { it == expected }) return
        val group = groupList.firstOrNull { it.groupId == expected.groupId &&
            it.groupName == expected.title } ?: return
        viewModel.groupName = group.groupName
        viewModel.groupId = group.groupId
        upTitle()
        upBookDataByGroupId()
    }

    private fun exportAllBookSources() {
        viewModel.saveAllUseBookSourceToFile { file ->
            exportDir.launch {
                mode = HandleFileContract.EXPORT
                fileData = HandleFileContract.FileData("bookSource.json", file, "application/json")
            }
        }
    }

    private fun selectAll(selectAll: Boolean) {
        adapter.selectAll(selectAll)
    }

    private fun revertSelection() {
        adapter.revertSelection()
    }

    private fun onClickSelectBarMainAction() {
        selectGroup(groupRequestCode, 0)
    }

    private fun upTitle() {
        searchView.queryHint = getString(R.string.screen) + " • " + viewModel.groupName
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.isSubmitButtonEnabled = true
        searchView.setQuery(viewModel.searchQuery, false)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                return false
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                viewModel.searchQuery = newText.orEmpty()
                upBookData()
                return false
            }

        })
    }

    private fun initRecyclerView() {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        itemTouchCallback.isCanDrag = AppConfig.bookshelfSort == 3
        val dragSelectTouchHelper: DragSelectTouchHelper =
            DragSelectTouchHelper(adapter.dragSelectCallback).setSlideArea(16, 50)
        dragSelectTouchHelper.attachToRecyclerView(binding.recyclerView)
        // When this page is opened, it is in selection mode
        dragSelectTouchHelper.activeSlideSelect()
        // Note: need judge selection first, so add ItemTouchHelper after it.
        ItemTouchHelper(itemTouchCallback).attachToRecyclerView(binding.recyclerView)
    }

    private fun initOtherView() {
        binding.summaryCompose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { BookshelfManageSummary(totalCount, selectedUrls.size) } }
        }
        binding.emptyCompose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { BookshelfManageEmpty() } }
        }
        binding.actionsCompose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    BookshelfManageActions(
                        totalCount, selectedUrls, ::selectAll, ::revertSelection,
                        ::onClickSelectBarMainAction, ::onSelectionAction
                    )
                }
            }
        }
        waitDialog.setOnCancelListener {
            viewModel.batchChangeSourceCoroutine?.cancel()
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun initGroupData() {
        lifecycleScope.launch {
            appDb.bookGroupDao.flowAll().catch {
                AppLog.put("书架管理界面获取分组数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).conflate().collect {
                groupList.clear()
                groupList.addAll(it)
                adapter.notifyDataSetChanged()
                upMenu()
            }
        }
    }

    private fun upBookDataByGroupId() {
        booksFlowJob?.cancel()
        listLoaded = false
        books = null
        adapter.setItems(emptyList())
        booksFlowJob = lifecycleScope.launch {
            val bookSort = AppConfig.getBookSortByGroupId(viewModel.groupId)
            appDb.bookDao.flowByGroup(viewModel.groupId).map { list ->
                when (bookSort) {
                    1 -> list.sortedByDescending {
                        it.latestChapterTime
                    }

                    2 -> list.sortedWith { o1, o2 ->
                        o1.name.cnCompare(o2.name)
                    }

                    3 -> list.sortedBy {
                        it.order
                    }

                    4 -> list.sortedByDescending {
                        max(it.latestChapterTime, it.durChapterTime)
                    }

                    else -> list.sortedByDescending {
                        it.durChapterTime
                    }
                }
            }.catch {
                AppLog.put("书架管理界面获取书籍列表失败\n${it.localizedMessage}", it)
            }.flowOn(IO)
                .conflate().collect {
                    books = it
                    listLoaded = true
                    upBookData()
                    itemTouchCallback.isCanDrag = bookSort == 3
                }
        }
    }

    private fun upBookData() {
        books?.let { books ->
            val searchKey = viewModel.searchQuery
            if (searchKey.isNullOrEmpty()) {
                adapter.setItems(books)
            } else {
                books.filter {
                    it.contains(searchKey.toString())
                }.let {
                    adapter.setItems(it)
                }
            }
        }
    }

    private fun onSelectionAction(action: Int) {
        if (adapter.selection.isEmpty()) return
        when (action) {
            R.id.menu_del_selection -> alertDelSelection()
            R.id.menu_update_enable ->
                viewModel.upCanUpdate(adapter.selection, true)

            R.id.menu_update_disable ->
                viewModel.upCanUpdate(adapter.selection, false)

            R.id.menu_add_to_group -> selectGroup(addToGroupRequestCode, 0)
            R.id.menu_remove_to_group -> selectGroup(removeToGroupRequestCode, 0)
            R.id.menu_change_source -> showDialogFragment<SourcePickerDialog>()
            R.id.menu_clear_cache -> viewModel.clearCache(adapter.selection)
            R.id.menu_check_selected_interval -> adapter.checkSelectedInterval()
            R.id.menu_batch_auto_task_update -> showBatchAutoTaskDialog()
        }
    }

    private fun showBatchAutoTaskDialog() {
        val selected = adapter.selection
        if (selected.isEmpty()) {
            toastOnUi(R.string.no_book_can_auto_update)
            return
        }
        viewModel.findAutoTaskBooks(selected) { books ->
            if (books.isEmpty()) {
                toastOnUi(R.string.no_book_can_auto_update)
                return@findAutoTaskBooks
            }
            val dialogBinding = DialogBookAutoTaskBinding.inflate(layoutInflater)
            val defaultHours = LocalConfig.bookAutoTaskIntervalHours.coerceIn(
                AutoTaskBookSettings.MIN_INTERVAL_HOURS,
                AutoTaskBookSettings.MAX_INTERVAL_HOURS
            )
            dialogBinding.switchEnable.isChecked = true
            dialogBinding.switchNotify.isChecked = true
            dialogBinding.switchCache.isChecked = false
            dialogBinding.editInterval.setText(defaultHours.toString())
            alert(
                getString(
                    R.string.batch_auto_task_update_dialog_title,
                    books.size
                )
            ) {
                customView { dialogBinding.root }
                okButton {
                    val hours = dialogBinding.editInterval.text
                        ?.toString()
                        ?.trim()
                        ?.toIntOrNull()
                        ?.coerceIn(
                            AutoTaskBookSettings.MIN_INTERVAL_HOURS,
                            AutoTaskBookSettings.MAX_INTERVAL_HOURS
                        )
                        ?: defaultHours
                    val settings = AutoTaskBookSettings(
                        enabled = dialogBinding.switchEnable.isChecked,
                        notifyEnabled = dialogBinding.switchNotify.isChecked,
                        cacheEnabled = dialogBinding.switchCache.isChecked,
                        intervalHours = hours
                    )
                    viewModel.saveAutoTaskBooks(books, settings) { savedCount ->
                        if (savedCount == 0) {
                            toastOnUi(R.string.no_book_can_auto_update)
                        } else {
                            LocalConfig.bookAutoTaskIntervalHours = hours
                            toastOnUi(
                                if (settings.enabled) {
                                    R.string.auto_task_book_update_saved
                                } else {
                                    R.string.auto_task_book_update_deleted
                                }
                            )
                        }
                    }
                }
                cancelButton()
            }
        }
    }

    private fun upMenu() {
        headerGroups = groupList.map { bookGroup ->
            HeaderGroup(bookGroup.groupId, bookGroup.groupName,
                groupActionIds.getOrPut(bookGroup.groupId) { View.generateViewId() })
        }
    }

    private fun alertDelSelection() {
        val confirmedBooks = adapter.selection.toList()
        if (confirmedBooks.isEmpty()) return
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            val checkBox = CheckBox(this@BookshelfManageActivity).apply {
                setText(R.string.delete_book_file)
                isChecked = LocalConfig.deleteBookOriginal
            }
            val view = LinearLayout(this@BookshelfManageActivity).apply {
                setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                addView(checkBox)
            }
            customView { view }
            okButton {
                LocalConfig.deleteBookOriginal = checkBox.isChecked
                viewModel.deleteBook(confirmedBooks, checkBox.isChecked)
            }
            noButton()
        }
    }

    override fun selectGroup(requestCode: Int, groupId: Long) {
        showDialogFragment(
            GroupSelectDialog(groupId, requestCode)
        )
    }

    override fun upGroup(requestCode: Int, groupId: Long) {
        when (requestCode) {
            groupRequestCode -> adapter.selection.let { books ->
                val array = Array(books.size) {
                    books[it].copy(group = groupId)
                }
                viewModel.updateBook(*array)
            }

            adapter.groupRequestCode -> {
                adapter.actionItem?.let {
                    viewModel.updateBook(it.copy(group = groupId))
                }
            }

            addToGroupRequestCode -> adapter.selection.let { books ->
                val array = Array(books.size) { index ->
                    val book = books[index]
                    book.copy(group = book.group or groupId)
                }
                viewModel.updateBook(*array)
            }

            removeToGroupRequestCode -> adapter.selection.let { books ->
                val array = Array(books.size) { index ->
                    val book = books[index]
                    book.copy(group = book.group and groupId.inv())
                }
                viewModel.updateBook(*array)
            }
        }
    }

    override fun upSelectCount() {
        totalCount = adapter.getItems().size
        selectedUrls = adapter.selection.map(Book::bookUrl)
        binding.emptyCompose.visibility =
            if (listLoaded && totalCount == 0) View.VISIBLE else View.GONE
    }

    override fun updateBook(vararg book: Book) {
        viewModel.updateBook(*book)
    }

    override fun deleteBook(book: Book) {
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            var checkBox: CheckBox? = null
            if (book.isLocal) {
                checkBox = CheckBox(this@BookshelfManageActivity).apply {
                    setText(R.string.delete_book_file)
                    isChecked = LocalConfig.deleteBookOriginal
                }
                val view = LinearLayout(this@BookshelfManageActivity).apply {
                    setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                    addView(checkBox)
                }
                customView { view }
            }
            okButton {
                if (checkBox != null) {
                    LocalConfig.deleteBookOriginal = checkBox.isChecked
                }
                viewModel.deleteBook(listOf(book), LocalConfig.deleteBookOriginal)
            }
        }
    }

    override fun openBook(book: Book) {
        BookInfoNavigator.open(this, book)
    }

    override fun sourceOnClick(source: BookSource) {
        viewModel.changeSource(adapter.selection, source)
        viewModel.batchChangeSourceState.value = true
    }

}
