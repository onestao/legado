@file:Suppress("DEPRECATION")

package io.legado.app.ui.main.bookshelf.style1

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.main.bookshelf.compose.BookshelfGroupRail
import io.legado.app.ui.main.bookshelf.compose.ShelfGroupTab
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.dao.BookShelfDisplay
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.FragmentBookshelf1Binding
import io.legado.app.help.book.BookTagHelper
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.applyUiTitleTypeface
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.main.MainPageHeaderLease
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.main.MainPageForegroundSlot
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.style1.books.BooksFragment
import io.legado.app.ui.widget.MainTopBarView
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.RoundedTagBarView
import io.legado.app.ui.widget.compose.ComposeMultiChoiceDialog
import io.legado.app.utils.applyStatusBarPadding
import io.legado.app.utils.isCreated
import io.legado.app.utils.observeEvent
import io.legado.app.utils.postEvent
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch

/**
 * 书架界面
 */
class BookshelfFragment1() : BaseBookshelfFragment(R.layout.fragment_bookshelf1) {

    constructor(position: Int) : this() {
        val bundle = Bundle()
        bundle.putInt("position", position)
        arguments = bundle
    }

    private val binding by viewBinding(FragmentBookshelf1Binding::bind)
    private val adapter by lazy { TabFragmentPageAdapter(childFragmentManager) }
    private val bookGroups = mutableListOf<BookGroup>()
    private val fragmentMap = hashMapOf<Long, BooksFragment>()
    private var groupMenuPopup: ModernActionPopup.Handle? = null
    private var bookTags = emptyList<String>()
    private var selectedBookTag = ""
    private val groupShelfCache = hashMapOf<Long, List<BookShelfDisplay>>()
    private var currentGroupIndex = 0
    private val nativeGroups = mutableStateOf<List<ShelfGroupTab>>(emptyList())
    private val nativeSelectedGroup = mutableStateOf<Long?>(null)
    private var headerLease: MainPageHeaderLease? = null
    private var foregroundRegistration: AutoCloseable? = null

    private fun headerCanRender() = headerLease?.canRender() == true
    private fun headerCanInteract() = headerLease?.canInteract() == true

    private fun releaseNativeGroupRail() {
        val slot = binding.bookshelfGroupRail
        if (slot.childCount != 0) {
            // Preserve real measured rail geometry while the passive visual
            // subtree leaves the sampled viewport. No guessed first height.
            slot.minimumHeight = slot.height
            (slot.getChildAt(0) as? ComposeView)?.disposeComposition()
            slot.removeAllViews()
        }
    }

    private fun syncNativeGroupRail(): Boolean {
        val slot = binding.bookshelfGroupRail
        val show = binding.topBar.isRegularStyle() && nativeGroups.value.size > 1 && !AppConfig.isEInkMode
        if (!headerCanRender()) return show
        val wasMounted = slot.childCount != 0
        if (show) {
            if (!wasMounted) {
                slot.minimumHeight = 0
                slot.isVisible = true
                slot.addView(ComposeView(requireContext()).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                    setContent {
                        LegadoComposeTheme {
                            BookshelfGroupRail(nativeGroups.value, nativeSelectedGroup.value, onSelect = { id ->
                                if (!headerCanInteract()) return@BookshelfGroupRail
                                val index = bookGroups.indexOfFirst { it.groupId == id }
                                if (index >= 0) switchToGroup(index, animate = true)
                            })
                        }
                    }
                }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else {
            (slot.getChildAt(0) as? ComposeView)?.disposeComposition()
            slot.removeAllViews()
            slot.minimumHeight = 0
            slot.isVisible = false
        }
        if (show != wasMounted) {
            binding.topBar.setPrimaryItems(
                if (show || bookGroups.size <= 1) emptyList() else bookGroups.map { RoundedTagBarView.Item(it.groupName) },
                if (show) -1 else currentGroupIndex.coerceIn(-1, bookGroups.lastIndex)
            )
        }
        return show
    }

    override fun onDestroyView() {
        foregroundRegistration?.close()
        foregroundRegistration = null
        headerLease?.close()
        headerLease = null
        val slot = binding.bookshelfGroupRail
        (slot.getChildAt(0) as? ComposeView)?.disposeComposition()
        slot.removeAllViews()
        super.onDestroyView()
    }
    private var topOverlaySpace = 0
    private var topOverlayEnabled = false
    private var structureVersion = 0
    override val groupId: Long get() = selectedGroup?.groupId ?: 0

    override val books: List<Book>
        get() {
            val fragment = fragmentMap[groupId]
            return fragment?.getBooks() ?: emptyList()
        }

    override var onlyUpdateRead = false

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        headerLease = MainPageHeaderLease(this, view, binding.topBar,
            onEnter = {
                updateHeaderTitle()
                commitBookTagHeader()
                updateTopBarOverlay()
            },
            onLeave = {
                releaseNativeGroupRail()
                dismissBookshelfTransientUi()
                groupMenuPopup?.dismiss()
                groupMenuPopup = null
            })
        initView()
        initBookGroupData()
        headerLease?.connect()
        val bar = binding.topBar
        foregroundRegistration = (activity as? MainActivity)?.registerMainPageForegroundSlots(
            view, viewLifecycleOwner, listOf(
                MainPageForegroundSlot(
                    anchor = binding.bookshelfHeaderAnchor,
                    foreground = binding.bookshelfHeaderForeground,
                    setMaterialOwned = bar::setRouteMaterialOwned
                )
            )
        )
    }

    private val selectedGroup: BookGroup?
        get() = bookGroups.getOrNull(binding.viewPagerBookshelf.currentItem)

    private var draggingGroupByUser = false

    private fun initView() {
        binding.topBar.applyStatusBarPadding(withInitialPadding = true)
        binding.viewPagerBookshelf.setEdgeEffectColor(primaryColor)
        binding.topBar.setMode(MainTopBarView.Mode.BOOKSHELF)
        binding.topBar.moreButton.setOnClickListener {
            if (!headerCanInteract()) return@setOnClickListener
            showModernBookshelfMenu(it)
        }
        binding.topBar.searchButton.setOnClickListener {
            if (!headerCanInteract()) return@setOnClickListener
            startActivity(android.content.Intent(requireContext(), SearchActivity::class.java))
        }
        binding.topBar.setSearchHint(getString(R.string.search_book_key))
        binding.topBar.searchEntry.setOnClickListener {
            if (!headerCanInteract()) return@setOnClickListener
            startActivity(android.content.Intent(requireContext(), SearchActivity::class.java))
        }
        binding.topBar.setOnHeightChangedListener {
            updateTopBarOverlay()
        }
        binding.topBar.titleSelect.setOnClickListener {
            if (!headerCanInteract()) return@setOnClickListener
            showGroupSwitchMenu(it)
        }
        binding.topBar.primaryBar.setOnTagClickListener { index ->
            if (!headerCanInteract()) return@setOnTagClickListener
            selectedBookTag = ""
            switchToGroup(index, animate = true)
        }
        binding.topBar.showTags(true)
        binding.topBar.tagsBar.setOnTagClickListener { index ->
            if (!headerCanInteract()) return@setOnTagClickListener
            val tag = bookTags.getOrNull(index).orEmpty()
            if (tag == selectedBookTag) {
                selectedGroup?.let { group ->
                    fragmentMap[group.groupId]?.let { fragment ->
                        val label = tag.ifBlank { getString(R.string.bookshelf_tag_all) }
                        toastOnUi("${group.groupName} · $label(${fragment.getBooksCount()})")
                    }
                }
            } else {
                selectedBookTag = tag
                binding.topBar.tagsBar.setSelectedIndex(index, smooth = true)
                fragmentMap[groupId]?.setBookTagFilter(tag)
            }
        }
        binding.topBar.tagsBar.setOnTagLongClickListener { index ->
            if (!headerCanInteract()) return@setOnTagLongClickListener false
            selectedBookTag = bookTags.getOrNull(index).orEmpty()
            fragmentMap[groupId]?.setBookTagFilter(selectedBookTag)
            true
        }
        binding.viewPagerBookshelf.offscreenPageLimit = 1
        binding.viewPagerBookshelf.swipeEnabled = AppConfig.bottomBarLayoutMode != "sidebar"
        binding.viewPagerBookshelf.adapter = adapter
        binding.viewPagerBookshelf.addOnPageChangeListener(
            object : androidx.viewpager.widget.ViewPager.SimpleOnPageChangeListener() {
                override fun onPageScrollStateChanged(state: Int) {
                    if (state == androidx.viewpager.widget.ViewPager.SCROLL_STATE_DRAGGING) draggingGroupByUser = true
                    if (state == androidx.viewpager.widget.ViewPager.SCROLL_STATE_IDLE && draggingGroupByUser) {
                        draggingGroupByUser = false
                        binding.viewPagerBookshelf.currentItem.takeIf { it in bookGroups.indices }
                            ?.let { AppConfig.saveTabPosition = it }
                    }
                }

                override fun onPageSelected(position: Int) {
                    if (position !in bookGroups.indices) return
                    currentGroupIndex = position
                    selectedBookTag = ""
                    updateHeaderTitle()
                    val group = bookGroups[position]
                    fragmentMap[group.groupId]?.setBookTagFilter("")
                    renderBookTags(groupShelfCache[group.groupId].orEmpty())
                }
            }
        )
        binding.topBar.doOnLayout {
            updateTopBarOverlay()
        }
        binding.root.post {
            updateTopBarOverlay()
        }
        updateHeaderTitle()
    }

    override fun onResume() {
        super.onResume()
        binding.viewPagerBookshelf.swipeEnabled = AppConfig.bottomBarLayoutMode != "sidebar"
        renderGroupSelector()
        binding.root.post {
            updateTopBarOverlay()
        }
    }

    private fun updateTopBarOverlay() {
        if (!isAdded || view == null || !headerCanRender()) return
        // 仅 API>=33 走覆盖式(顶栏背景毛玻璃);低版本降级为非覆盖布局,避免透明顶栏透出滚动列表。
        // Native rail is in ordinary layout flow. Compact/e-ink retain original controls.
        val nativeRailVisible = syncNativeGroupRail()
        val overlay = !nativeRailVisible && binding.topBar.isOverlayMode() && binding.topBar.supportsBackdropBlur()
        val contentMargin = resources.getDimensionPixelSize(R.dimen.bookshelf_content_margin_top)
        val newSpace = if (overlay) binding.topBar.height else 0
        if (topOverlayEnabled != overlay) {
            ConstraintSet().apply {
                clone(binding.root)
                clear(R.id.view_pager_bookshelf, ConstraintSet.TOP)
                if (overlay) {
                    connect(
                        R.id.view_pager_bookshelf,
                        ConstraintSet.TOP,
                        ConstraintSet.PARENT_ID,
                        ConstraintSet.TOP
                    )
                    setMargin(R.id.view_pager_bookshelf, ConstraintSet.TOP, 0)
                } else {
                    connect(
                        R.id.view_pager_bookshelf,
                        ConstraintSet.TOP,
                        R.id.bookshelf_header_anchor,
                        ConstraintSet.BOTTOM
                    )
                    setMargin(R.id.view_pager_bookshelf, ConstraintSet.TOP, contentMargin)
                }
                applyTo(binding.root)
            }
        }
        topOverlayEnabled = overlay
        topOverlaySpace = newSpace
        fragmentMap.values.forEach { fragment ->
            fragment.setTopOverlaySpace(topOverlaySpace, topOverlayEnabled)
        }
        binding.topBar.setBackdropBlur(null)
        // In the incumbent overlay the permanent anchor is the original
        // top-level drawing sibling; don't reorder a transferred foreground.
        binding.bookshelfHeaderAnchor.bringToFront()
    }

    private fun scheduleTopBarOverlayUpdate() {
        if (!isAdded || !headerCanRender()) return
        val session = headerLease ?: return
        val captured = session.receipt
        binding.topBar.post {
            if (headerLease === session && session.isRenderCurrent(captured)) updateTopBarOverlay()
        }
    }

    @Synchronized
    override fun upGroup(data: List<BookGroup>) {
        if (data.isEmpty()) {
            appDb.bookGroupDao.enableGroup(BookGroup.IdAll)
        } else if (data != bookGroups) {
            bookGroups.clear()
            bookGroups.addAll(data)
            adapter.notifyDataSetChanged()
            renderGroupSelector()
            selectSavedGroup()
        } else {
            renderGroupSelector()
            renderGroupTags()
        }
        updateHeaderTitle()
    }

    override fun upSort() {
        adapter.notifyDataSetChanged()
    }

    private fun selectSavedGroup() {
        binding.viewPagerBookshelf.post {
            if (bookGroups.isEmpty()) {
                binding.topBar.setPrimaryItems(emptyList(), -1)
                binding.topBar.tagsBar.submitItems(emptyList(), -1)
                updateHeaderTitle()
                return@post
            }
            val target = AppConfig.saveTabPosition.coerceIn(0, bookGroups.lastIndex)
            switchToGroup(target)
        }
    }

    override fun gotoTop() {
        fragmentMap[groupId]?.gotoTop()
    }

    private fun renderGroupTags() {
        renderBookTags(emptyList())
    }

    private fun updateHeaderTitle() {
        binding.topBar.setTitle(if (binding.topBar.isRegularStyle() || selectedGroup?.groupId == BookGroup.IdAll) getString(R.string.bookshelf)
            else selectedGroup?.groupName ?: getString(R.string.bookshelf))
        renderGroupSelector()
    }

    private fun renderGroupSelector() {
        nativeGroups.value = bookGroups.map { ShelfGroupTab(it.groupId, it.groupName) }
        nativeSelectedGroup.value = bookGroups.getOrNull(currentGroupIndex)?.groupId
        if (!headerCanRender()) return
        val showNative = syncNativeGroupRail()
        binding.topBar.setPrimaryItems(
            if (showNative || bookGroups.size <= 1) emptyList() else bookGroups.map { RoundedTagBarView.Item(it.groupName) },
            if (showNative) -1 else currentGroupIndex.coerceIn(-1, bookGroups.lastIndex)
        )
        scheduleTopBarOverlayUpdate()
    }

    fun onBooksChanged(groupId: Long, books: List<Book>) {
        onShelfDisplaysChanged(groupId, books.map { it.toShelfDisplay() })
    }

    fun onShelfDisplaysChanged(groupId: Long, books: List<BookShelfDisplay>) {
        groupShelfCache[groupId] = books
        if (groupId != this.groupId) return
        renderBookTags(books)
    }

    private fun renderBookTags(books: List<BookShelfDisplay>) {
        if (!isAdded) return
        val storedTags = AppConfig.bookshelfGroupTags[groupId].orEmpty()
        val tags = storedTags.ifEmpty {
            val migratedTags = books.asSequence()
                .flatMap { BookTagHelper.parse(it.customTag).asSequence() }
                .distinct()
                .sorted()
                .toList()
            if (migratedTags.isNotEmpty()) {
                val map = AppConfig.bookshelfGroupTags.toMutableMap()
                map[groupId] = migratedTags
                AppConfig.bookshelfGroupTags = map
            }
            migratedTags
        }
            .filterNot { it in AppConfig.bookshelfHiddenTags[groupId].orEmpty() }
        bookTags = listOf("") + tags
        if (selectedBookTag.isNotBlank() && selectedBookTag !in tags) {
            selectedBookTag = ""
            fragmentMap[groupId]?.setBookTagFilter("")
        }
        commitBookTagHeader()
    }

    private fun commitBookTagHeader() {
        if (!headerCanRender()) return
        val allText = getString(R.string.bookshelf_tag_all)
        // No filter exists when All is the only possible tag. Keep its state, not an empty visual rail.
        binding.topBar.showTags(bookTags.size > 1)
        binding.topBar.tagsBar.submitItems(
            bookTags.map { RoundedTagBarView.Item(it.ifBlank { allText }) },
            bookTags.indexOf(selectedBookTag).takeIf { it >= 0 } ?: 0
        )
        scheduleTopBarOverlayUpdate()
    }

    private fun showGroupSwitchMenu(anchor: View) {
        if (bookGroups.isEmpty() || !headerCanInteract()) return
        val session = headerLease ?: return
        val captured = session.receipt
        groupMenuPopup?.dismiss()
        val selectedId = selectedGroup?.groupId
        val actions = bookGroups.mapIndexed { index, group ->
            val prefix = if (group.groupId == selectedId) "✓ " else ""
            ModernActionPopup.Action(prefix + group.groupName) {
                // The popup owns its focus; the original real render receipt
                // must still be current, but don't require Activity focus.
                if (headerLease !== session || !session.isRenderCurrent(captured)) return@Action
                selectedBookTag = ""
                switchToGroup(index, animate = true)
            }
        }
        groupMenuPopup = ModernActionPopup.show(anchor, actions, groupMenuPopup)
    }

    private fun switchToGroup(index: Int, animate: Boolean = false) {
        if (index !in bookGroups.indices) return
        currentGroupIndex = index
        binding.viewPagerBookshelf.setCurrentItem(index, animate && !AppConfig.isEInkMode &&
            (if (android.os.Build.VERSION.SDK_INT >= 26) android.animation.ValueAnimator.areAnimatorsEnabled() else
                runCatching { android.provider.Settings.Global.getFloat(requireContext().contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }.getOrDefault(true)))
        AppConfig.saveTabPosition = index
        selectedBookTag = ""
        fragmentMap[groupId]?.setBookTagFilter("")
        renderBookTags(groupShelfCache[groupId].orEmpty())
        updateHeaderTitle()
    }

    fun switchToGroupId(groupId: Long) {
        val index = bookGroups.indexOfFirst { it.groupId == groupId }
        if (index >= 0) {
            switchToGroup(index)
        }
    }

    override fun showBookTagManageAlert() {
        val group = selectedGroup ?: return
        val targetBooks = groupShelfCache[group.groupId].orEmpty()
        val tags = targetBooks
            .flatMap { BookTagHelper.parse(it.customTag) }
            .distinct()
            .sorted()
        if (tags.isEmpty()) {
            toastOnUi(R.string.bookshelf_tag_none)
            return
        }
        val checked = BooleanArray(tags.size) { true }
        val labels = tags.map { tag ->
            "$tag (${targetBooks.count { BookTagHelper.has(it.customTag, tag) }})"
        }
        showDialogFragment(
            ComposeMultiChoiceDialog.create(
                title = "${group.groupName} · ${getString(R.string.bookshelf_tag_manage)}",
                labels = labels,
                checked = checked,
                message = getString(R.string.bookshelf_tag_manage_hint),
                positiveText = getString(android.R.string.ok),
                negativeText = getString(android.R.string.cancel),
                onPositive = { result ->
                    val keepTags = tags.filterIndexed { index, _ -> result[index] }.toSet()
                lifecycleScope.launch(IO) {
                    val fullBooks = appDb.bookDao.getBooksSafe(targetBooks.map { it.bookUrl })
                    fullBooks.forEach { book ->
                        val normalized = BookTagHelper.join(
                            BookTagHelper.parse(book.customTag).filter { it in keepTags }
                        )
                        if (normalized != book.customTag) {
                            book.customTag = normalized
                            appDb.bookDao.update(book)
                        }
                    }
                    postEvent(EventBus.BOOKSHELF_REFRESH, "")
                }
                }
            )
        )
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        observeEvent<String>(EventBus.BOOKSHELF_REFRESH) {
            renderBookTags(groupShelfCache[groupId].orEmpty())
        }
        observeEvent<String>(EventBus.BOOKSHELF_STRUCTURE_CHANGED) {
            rebuildBookshelfContent()
        }
    }

    private fun rebuildBookshelfContent() {
        if (!isAdded) return
        val targetGroupId = groupId
        dismissBookshelfTransientUi()
        groupMenuPopup?.dismiss()
        groupMenuPopup = null
        structureVersion++
        fragmentMap.clear()
        selectedBookTag = ""
        binding.viewPagerBookshelf.post {
            if (!isAdded) return@post
            adapter.notifyDataSetChanged()
            if (bookGroups.any { it.groupId == targetGroupId }) {
                switchToGroupId(targetGroupId)
            } else {
                selectSavedGroup()
            }
            renderBookTags(groupShelfCache[groupId].orEmpty())
            updateTopBarOverlay()
        }
    }

    private inner class TabFragmentPageAdapter(fm: FragmentManager) :
        FragmentStatePagerAdapter(fm, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getPageTitle(position: Int): CharSequence {
            return bookGroups[position].groupName
        }

        /**
         * 确定视图位置是否更改时调用
         * @return POSITION_NONE 已更改,刷新视图. POSITION_UNCHANGED 未更改,不刷新视图
         */
        override fun getItemPosition(any: Any): Int {
            val fragment = any as BooksFragment
            if (fragment.structureVersion != structureVersion) {
                return POSITION_NONE
            }
            val position = fragment.position
            val group = bookGroups.getOrNull(position)
            if (fragment.groupId != group?.groupId) {
                return POSITION_NONE
            }
            val bookSort = group.getRealBookSort()
            fragment.setEnableRefresh(group.enableRefresh)
            if (fragment.bookSort != bookSort) {
                fragment.upBookSort(bookSort)
            }
            return POSITION_UNCHANGED
        }

        override fun getItem(position: Int): Fragment {
            val group = bookGroups[position]
            onlyUpdateRead = group.onlyUpdateRead
            return BooksFragment(position, group)
        }

        override fun getCount(): Int {
            return bookGroups.size
        }

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            var fragment = super.instantiateItem(container, position) as BooksFragment
            val group = bookGroups[position]
            /**
             * Activity recreate 会复用之前的 Fragment，不正确的需要重新创建
             */
            if (fragment.isCreated && getItemPosition(fragment) == POSITION_NONE) {
                destroyItem(container, position, fragment)
                fragment = super.instantiateItem(container, position) as BooksFragment
            }
            fragmentMap[group.groupId] = fragment
            fragment.structureVersion = structureVersion
            fragment.setTopOverlaySpace(topOverlaySpace, topOverlayEnabled)
            return fragment
        }

    }

    private fun Book.toShelfDisplay(): BookShelfDisplay {
        return BookShelfDisplay(
            bookUrl = bookUrl,
            origin = origin,
            originName = originName,
            name = name,
            author = author,
            intro = intro,
            customIntro = customIntro,
            customTag = customTag,
            coverUrl = coverUrl,
            customCoverUrl = customCoverUrl,
            type = type,
            group = group,
            latestChapterTitle = latestChapterTitle,
            latestChapterTime = latestChapterTime,
            lastCheckCount = lastCheckCount,
            totalChapterNum = totalChapterNum,
            durChapterTitle = durChapterTitle,
            durChapterIndex = durChapterIndex,
            durChapterTime = durChapterTime,
            canUpdate = canUpdate,
            order = order,
            readConfig = readConfig
        )
    }
}
