package io.legado.app.ui.book.cache

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.textfield.TextInputLayout
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppConst.charsets
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.ActivityCacheBookBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.DialogSelectSectionExportBinding
import io.legado.app.help.book.getExportFileName
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.tryParesExportFileName
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.model.CacheBook
import io.legado.app.service.ExportBookService
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.utils.ACache
import io.legado.app.utils.FileDoc
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.checkWrite
import io.legado.app.utils.cnCompare
import io.legado.app.utils.enableCustomExport
import io.legado.app.utils.flowWithLifecycleAndDatabaseChange
import io.legado.app.utils.iconItemOnLongClick
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setIconCompat
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startService
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.verificationField
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import kotlin.math.max

/**
 * cache/download 缓存界面
 */
class CacheActivity : VMBaseActivity<ActivityCacheBookBinding, CacheViewModel>(),
    MenuItem.OnMenuItemClickListener,
    CacheAdapter.CallBack {

    override val binding by viewBinding(ActivityCacheBookBinding::inflate)
    override val viewModel by viewModels<CacheViewModel>()

    private val exportBookPathKey = "exportBookPath"
    private val exportTypes = arrayListOf("txt", "epub")
    private val layoutManager by lazy { LinearLayoutManager(this) }
    private val adapter by lazy { CacheAdapter(this, this) { book ->
        !listLoading && !listFailed && acceptedBooks.any { it === book }
    } }
    private var acceptedBooks: List<Book> = emptyList()
    private var listGeneration = 0L
    private var listLoading by mutableStateOf(true)
    private var listFailed by mutableStateOf(false)
    private var summaryText by mutableStateOf("")
    private var pendingExportGroup: Long? = null
    private var deferredExport: Pair<String, CacheExportTarget>? = null
    private var booksFlowJob: Job? = null
    private var menu: Menu? = null
    private var modernMenuPopup: ModernActionPopup.Handle? = null
    private val groupList: ArrayList<BookGroup> = arrayListOf()
    private var groupId: Long = -1
    private var pendingExport: CacheExportTarget? = null
    private var pendingExportToken: String? = null

    private val exportDir = registerForActivityResult(HandleFileContract()) { result ->
        val pending = pendingExport
        val token = pendingExportToken
        val exportGroup = pendingExportGroup
        pendingExportGroup = null
        pendingExport = null
        pendingExportToken = null
        if (result.uri == null) return@registerForActivityResult
        if (pending == null || exportGroup != groupId || !CacheShelfUiPolicy.matchesFolderResult(token, result.value)) {
            toastOnUi(R.string.p8b_export_unavailable)
            return@registerForActivityResult
        }
        var isReadyPath = false
        var dirPath = ""
        result.uri?.let { uri ->
            if (uri.isContentScheme()) {
                ACache.get().put(exportBookPathKey, uri.toString())
                dirPath = uri.toString()
                isReadyPath = true
            } else {
                uri.path?.let { path ->
                    ACache.get().put(exportBookPathKey, path)
                    dirPath = path
                    isReadyPath = true
                }
            }
        }
        if (!isReadyPath) {
            return@registerForActivityResult
        }
        if (pending.requestCode == -1) return@registerForActivityResult
        // A picker can return before the recreated Activity's Room list arrives.
        // Defer only the already authorized exact target, never resolve by index.
        if (listLoading && !listFailed) deferredExport = dirPath to pending
        else dispatchExport(dirPath, pending)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("cacheGroupId", groupId)
        pendingExportGroup?.let { outState.putLong("cacheExportGroupId", it) }
        pendingExport?.let {
            outState.putString("cacheExportToken", pendingExportToken)
            outState.putInt("cacheExportRequestCode", it.requestCode)
            outState.putStringArrayList("cacheExportBookUrls", ArrayList(it.bookUrls))
        }
        super.onSaveInstanceState(outState)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        pendingExportToken = savedInstanceState?.getString("cacheExportToken")
        pendingExport = savedInstanceState?.let { state ->
            state.getStringArrayList("cacheExportBookUrls")?.let { urls ->
                CacheExportTarget(state.getInt("cacheExportRequestCode"), urls)
            }
        }
        groupId = savedInstanceState?.getLong("cacheGroupId", intent.getLongExtra("groupId", -1))
            ?: intent.getLongExtra("groupId", -1)
        pendingExportGroup = savedInstanceState?.takeIf { it.containsKey("cacheExportGroupId") }
            ?.getLong("cacheExportGroupId")
        summaryText = getString(R.string.loading)
        initChrome()
        val requestedGroup = groupId
        lifecycleScope.launch {
            val title = withContext(IO) {
                appDb.bookGroupDao.getByID(requestedGroup)?.groupName
                    ?: getString(R.string.no_group)
            }
            if (groupId == requestedGroup) binding.titleBar.subtitle = title
        }
        initRecyclerView()
        initGroupData()
        initBookData()
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_cache, menu)
        menu.iconItemOnLongClick(R.id.menu_download) {
            modernMenuPopup = ModernActionPopup.showFromMenu(
                it,
                R.menu.book_cache_download,
                modernMenuPopup,
                onClick = ::onMenuItemClick
            )
        }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        this.menu = menu
        upMenu()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        menu.findItem(R.id.menu_enable_replace)?.isChecked = AppConfig.exportUseReplace
        // 菜单打开时读取状态[enableCustomExport]
        menu.findItem(R.id.menu_enable_custom_export)?.isChecked = AppConfig.enableCustomExport
        menu.findItem(R.id.menu_export_no_chapter_name)?.isChecked = AppConfig.exportNoChapterName
        menu.findItem(R.id.menu_export_web_dav)?.isChecked = AppConfig.exportToWebDav
        menu.findItem(R.id.menu_export_pics_file)?.isChecked = AppConfig.exportPictureFile
        menu.findItem(R.id.menu_parallel_export)?.isChecked = AppConfig.parallelExportBook
        menu.findItem(R.id.menu_export_type)?.title =
            "${getString(R.string.export_type)}(${getTypeName()})"
        menu.findItem(R.id.menu_export_charset)?.title =
            "${getString(R.string.export_charset)}(${AppConfig.exportCharset})"
        return super.onMenuOpened(featureId, menu)
    }

    private fun upMenu() {
        menu?.findItem(R.id.menu_book_group)?.subMenu?.let { subMenu ->
            subMenu.removeGroup(R.id.menu_group)
            groupList.forEach { bookGroup ->
                subMenu.add(R.id.menu_group, bookGroup.order, Menu.NONE, bookGroup.groupName)
            }
        }
    }

    /**
     * 菜单按下回调
     */
    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_download,
            R.id.menu_download_after -> {
                if (!CacheBook.isRun) sureCacheBook { books ->
                    books.forEach { book ->
                        CacheBook.start(
                            this@CacheActivity,
                            book,
                            book.durChapterIndex,
                            book.lastChapterIndex
                        )
                    }
                } else {
                    CacheBook.stop(this@CacheActivity)
                }
            }

            R.id.menu_download_all -> {
                if (!CacheBook.isRun) sureCacheBook { books ->
                    books.forEach { book ->
                        CacheBook.start(
                            this@CacheActivity,
                            book,
                            0,
                            book.lastChapterIndex
                        )
                    }
                } else {
                    CacheBook.stop(this@CacheActivity)
                }
            }

            R.id.menu_export_all -> exportAll()
            R.id.menu_enable_replace -> AppConfig.exportUseReplace = !item.isChecked
            // 更改菜单状态[enableCustomExport]
            R.id.menu_enable_custom_export -> AppConfig.enableCustomExport = !item.isChecked
            R.id.menu_export_no_chapter_name -> AppConfig.exportNoChapterName = !item.isChecked
            R.id.menu_export_web_dav -> AppConfig.exportToWebDav = !item.isChecked
            R.id.menu_export_pics_file -> AppConfig.exportPictureFile = !item.isChecked
            R.id.menu_parallel_export -> AppConfig.parallelExportBook = !item.isChecked
            R.id.menu_export_folder -> {
                selectExportFolder(-1)
            }

            R.id.menu_export_file_name -> alertExportFileName()
            R.id.menu_export_type -> showExportTypeConfig()
            R.id.menu_export_charset -> showCharsetConfig()
            R.id.menu_log -> showDialogFragment<AppLogDialog>()
            else -> if (item.groupId == R.id.menu_group) {
                binding.titleBar.subtitle = item.title
                groupId = appDb.bookGroupDao.getByName(item.title.toString())?.groupId ?: 0
                deferredExport = null
                initBookData()
            }
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        return onCompatOptionsItemSelected(item)
    }

    private fun initRecyclerView() {
        binding.recyclerView.layoutManager = layoutManager
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding()
    }

    private fun initChrome() {
        binding.cacheSummaryCompose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { LegadoComposeTheme { CacheScreenSummary(summaryText) } }
        }
        binding.cacheStatusCompose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    CacheScreenStatus(listLoading,
                        getString(if (listLoading) R.string.loading else if (listFailed) R.string.error else R.string.p8b_no_books),
                        if (listFailed) ::initBookData else null)
                }
            }
        }
    }

    private fun updateCacheStatus() {
        binding.cacheStatusCompose.visibility = if (listLoading || listFailed || acceptedBooks.isEmpty())
            View.VISIBLE else View.GONE
    }

    private fun initBookData() {
        booksFlowJob?.cancel()
        acceptedBooks = emptyList()
        listLoading = true
        listFailed = false
        summaryText = getString(R.string.loading)
        adapter.setItems(emptyList())
        updateCacheStatus()
        val requestedGroup = groupId
        val generation = ++listGeneration
        booksFlowJob = lifecycleScope.launch {
            appDb.bookDao.flowByGroup(requestedGroup).map { books ->
                val booksDownload = books.filter {
                    !it.isAudio
                }
                when (AppConfig.getBookSortByGroupId(requestedGroup)) {
                    1 -> booksDownload.sortedByDescending { it.latestChapterTime }
                    2 -> booksDownload.sortedWith { o1, o2 ->
                        o1.name.cnCompare(o2.name)
                    }

                    3 -> booksDownload.sortedBy { it.order }
                    4 -> booksDownload.sortedByDescending {
                        max(it.latestChapterTime, it.durChapterTime)
                    }

                    else -> booksDownload.sortedByDescending { it.durChapterTime }
                }
            }.flowWithLifecycleAndDatabaseChange(
                lifecycle, table = AppDatabase.BOOK_TABLE_NAME
            ).map { Result.success(it) }.catch {
                AppLog.put("缓存管理界面获取书籍列表失败\n${it.localizedMessage}", it)
                emit(Result.failure(it))
            }.flowOn(IO).conflate().collect { result ->
                if (groupId != requestedGroup || generation != listGeneration) return@collect
                // Serialize success/failure through the same collector. A buffered
                // old success cannot override a newer upstream failure.
                val books = result.getOrNull()
                if (books == null) {
                    listLoading = false
                    listFailed = true
                    summaryText = getString(R.string.error)
                    acceptedBooks = emptyList()
                    deferredExport = null
                    adapter.setItems(emptyList())
                    updateCacheStatus()
                    return@collect
                }
                acceptedBooks = books
                listLoading = false
                listFailed = false
                adapter.setItems(books)
                summaryText = getString(R.string.p8b_cache_list_count, books.size)
                updateCacheStatus()
                viewModel.loadCacheFiles(books)
                deferredExport?.let { (path, target) ->
                    deferredExport = null
                    dispatchExport(path, target)
                }
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun initGroupData() {
        lifecycleScope.launch {
            appDb.bookGroupDao.flowAll().catch {
                AppLog.put("缓存管理界面获取分组数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).conflate().collect {
                groupList.clear()
                groupList.addAll(it)
                adapter.notifyDataSetChanged()
                upMenu()
            }
        }
    }

    private fun notifyItemChanged(bookUrl: String) {
        kotlin.runCatching {
            adapter.getItems().forEachIndexed { index, book ->
                if (bookUrl == book.bookUrl) {
                    adapter.notifyItemChanged(index, true)
                    return
                }
            }
        }
    }

    override fun observeLiveBus() {
        viewModel.upAdapterLiveData.observe(this) {
            notifyItemChanged(it)
        }
        observeEvent<String>(EventBus.EXPORT_BOOK) {
            notifyItemChanged(it)
        }
        observeEvent<String>(EventBus.UP_DOWNLOAD) {
            notifyItemChanged(it)
        }
        observeEvent<String>(EventBus.UP_DOWNLOAD_STATE) {
            if (!CacheBook.isRun) {
                menu?.findItem(R.id.menu_download)?.let { item ->
                    item.setIconCompat(R.drawable.ic_play_24dp)
                    item.setTitle(R.string.download_start)
                }
                menu?.applyTint(this)
            } else {
                menu?.findItem(R.id.menu_download)?.let { item ->
                    item.setIconCompat(R.drawable.ic_stop_black_24dp)
                    item.setTitle(R.string.stop)
                }
                menu?.applyTint(this)
            }
        }
        observeEvent<Pair<Book, BookChapter>>(EventBus.SAVE_CONTENT) { (book, chapter) ->
            viewModel.cacheChapters[book.bookUrl]?.add(chapter.url)
            notifyItemChanged(book.bookUrl)
        }
    }

    override fun export(bookUrl: String) {
        if (listLoading || listFailed || acceptedBooks.none { it.bookUrl == bookUrl }) return
        val target = CacheExportTarget(0, listOf(bookUrl))
        val scope = groupId
        val path = ACache.get().getAsString(exportBookPathKey)
        lifecycleScope.launch {
            val needsFolder = path.isNullOrEmpty() || withContext(IO) { !FileDoc.fromDir(path).checkWrite() }
            if (scope != groupId || resolveExportBooks(target) == null) return@launch
            if (needsFolder || path == null) {
                selectExportFolder(target.requestCode, target.bookUrls)
            } else dispatchExport(path, target)
        }
    }

    private fun exportAll() {
        val target = CacheExportTarget(-10, acceptedBooks.map { it.bookUrl })
        if (target.bookUrls.isEmpty()) {
            toastOnUi(R.string.no_book)
            return
        }
        val path = ACache.get().getAsString(exportBookPathKey)
        if (path.isNullOrEmpty()) selectExportFolder(target.requestCode, target.bookUrls)
        else startExport(path, target)
    }

    private fun resolveExportBooks(target: CacheExportTarget): List<Book>? {
        val books = if (!listLoading && !listFailed) acceptedBooks else emptyList()
        val urls = CacheShelfUiPolicy.resolveExportUrls(target.bookUrls, books.map { it.bookUrl })
        if (urls == null) {
            toastOnUi(R.string.p8b_export_unavailable)
            return null
        }
        val byUrl = books.associateBy { it.bookUrl }
        return urls.mapNotNull(byUrl::get)
    }

    private fun dispatchExport(path: String, target: CacheExportTarget) {
        if (resolveExportBooks(target) == null) return
        if (target.requestCode >= 0 && enableCustomExport()) configExportSection(path, target)
        else startExport(path, target)
    }

    /**
     * 配置自定义导出对话框
     *
     * @param path  导出路径
     * @param target  stable book identity
     * @author Discut
     * @since 1.0.0
     */
    private fun configExportSection(path: String, target: CacheExportTarget) {

        val alertBinding = DialogSelectSectionExportBinding.inflate(layoutInflater)
            .apply {
                fun verifyExportFileNameJsStr(js: String): Boolean {
                    return tryParesExportFileName(js) && etEpubFilename.text.toString()
                        .isNotEmpty()
                }

                fun enableLyEtEpubFilenameIcon() {
                    lyEtEpubFilename.endIconMode = TextInputLayout.END_ICON_CUSTOM
                    lyEtEpubFilename.setEndIconOnClickListener {
                        resolveExportBooks(target)?.singleOrNull()?.run {
                            lyEtEpubFilename.helperText =
                                if (verifyExportFileNameJsStr(etEpubFilename.text.toString()))
                                    "${resources.getString(R.string.result_analyzed)}: ${
                                        getExportFileName(
                                            "epub",
                                            1,
                                            etEpubFilename.text.toString()
                                        )
                                    }"
                                else "Error"
                        } ?: run {
                            lyEtEpubFilename.helperText = "Error"
                            AppLog.put("导出书籍已不可用")
                        }
                    }
                }
                etEpubSize.setText("1")
                // lyEtEpubFilename.endIconMode = TextInputLayout.END_ICON_NONE
                etEpubFilename.text?.append(AppConfig.episodeExportFileName)
                // 存储解析文件名的jsStr
                etEpubFilename.let {
                    it.setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus)
                            return@setOnFocusChangeListener
                        it.text?.run {
                            if (verifyExportFileNameJsStr(toString())) {
                                AppConfig.episodeExportFileName = toString()
                            }
                        }
                    }
                }
                tvAllExport.setOnClickListener {
                    cbAllExport.callOnClick()
                }
                tvSelectExport.setOnClickListener {
                    cbSelectExport.callOnClick()
                }
                cbSelectExport.onCheckedChangeListener = { _, isChecked ->
                    if (isChecked) {
                        etEpubSize.isEnabled = true
                        etInputScope.isEnabled = true
                        etEpubFilename.isEnabled = true
                        enableLyEtEpubFilenameIcon()
                        cbAllExport.isChecked = false
                    }
                }
                cbAllExport.onCheckedChangeListener = { _, isChecked ->
                    if (isChecked) {
                        etEpubSize.isEnabled = false
                        etInputScope.isEnabled = false
                        etEpubFilename.isEnabled = false
                        lyEtEpubFilename.endIconMode = TextInputLayout.END_ICON_NONE
                        cbSelectExport.isChecked = false
                    }
                }

                etInputScope.onFocusChangeListener =
                    View.OnFocusChangeListener { _, hasFocus ->
                        if (hasFocus) {
                            etInputScope.hint = "1-5,8,10-18"
                        } else {
                            etInputScope.hint = ""
                        }
                    }

                // 默认选择自定义导出
                cbSelectExport.callOnClick()
            }
        val alertDialog = alert(titleResource = R.string.select_section_export) {
            customView { alertBinding.root }
            positiveButton(R.string.ok)
            cancelButton()
        }
        alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            alertBinding.apply {
                if (cbAllExport.isChecked) {
                    startExport(path, target)
                    alertDialog.hide()
                    return@apply
                }
                val epubScope = etInputScope.text.toString()
                if (!verificationField(epubScope)) {
                    etInputScope.error = appCtx.getString(R.string.error_scope_input)//"请输入正确的范围"
                    return@apply
                }
                etInputScope.error = null
                val epubSize = etEpubSize.text.toString().toIntOrNull() ?: 1
                resolveExportBooks(target)?.singleOrNull()?.let { book ->
                    startService<ExportBookService> {
                        action = IntentAction.start
                        putExtra("bookUrl", book.bookUrl)
                        putExtra("exportType", "epub")
                        putExtra("exportPath", path)
                        putExtra("epubSize", epubSize)
                        putExtra("epubScope", epubScope)
                    }
                }
                alertDialog.hide()
            }

        }
    }

    private fun selectExportFolder(exportPosition: Int, bookUrls: List<String> = emptyList()) {
        if (pendingExport != null) {
            toastOnUi(R.string.p8b_export_pending)
            return
        }
        val default = arrayListOf<SelectItem<Int>>()
        val path = ACache.get().getAsString(exportBookPathKey)
        if (!path.isNullOrEmpty()) {
            default.add(SelectItem(path, -1))
        }
        pendingExport = CacheExportTarget(exportPosition, bookUrls.toList())
        pendingExportGroup = groupId
        val token = java.util.UUID.randomUUID().toString()
        pendingExportToken = token
        exportDir.launch {
            otherActions = default
            requestCode = exportPosition
            value = token
        }
    }

    private fun startExport(path: String, target: CacheExportTarget) {
        val exportType = if (AppConfig.exportType == 1) "epub" else "txt"
        val books = resolveExportBooks(target) ?: return
        books.forEach { book ->
            startService<ExportBookService> {
                action = IntentAction.start
                putExtra("bookUrl", book.bookUrl)
                putExtra("exportType", exportType)
                putExtra("exportPath", path)
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun alertExportFileName() {
        alert(R.string.export_file_name) {
            val message = "Variable: name, author."
            setMessage(message)
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "file name js"
                editView.setText(AppConfig.bookExportFileName)
            }
            customView { alertBinding.root }
            okButton {
                AppConfig.bookExportFileName = alertBinding.editView.text?.toString()
            }
            cancelButton()
        }
    }

    private fun getTypeName(): String {
        return exportTypes.getOrElse(AppConfig.exportType) {
            exportTypes[0]
        }
    }

    private fun showExportTypeConfig() {
        selector(R.string.export_type, exportTypes) { _, i ->
            AppConfig.exportType = i
        }
    }

    private fun showCharsetConfig() {
        alert(R.string.set_charset) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "charset name"
                editView.setFilterValues(charsets)
                editView.setText(AppConfig.exportCharset)
            }
            customView { alertBinding.root }
            okButton {
                AppConfig.exportCharset = alertBinding.editView.text?.toString() ?: "UTF-8"
            }
            cancelButton()
        }
    }

    private fun sureCacheBook(action: (List<Book>) -> Unit) {
        val scope = groupId
        val targets = acceptedBooks.map { it.bookUrl }
        if (targets.isEmpty() || listLoading || listFailed) return
        alert(R.string.draw) {
            setMessage(R.string.sure_cache_book)
            noButton()
            yesButton {
                if (scope != groupId) return@yesButton
                resolveExportBooks(CacheExportTarget(0, targets))?.let(action)
            }
        }
    }

    override val cacheChapters: HashMap<String, HashSet<String>>
        get() = viewModel.cacheChapters

    override fun exportProgress(bookUrl: String): Int? {
        return ExportBookService.exportProgress[bookUrl]
    }

    override fun exportMsg(bookUrl: String): String? {
        return ExportBookService.exportMsg[bookUrl]
    }

}
