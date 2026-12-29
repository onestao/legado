package io.legado.app.ui.rss.article

import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.VMBaseFragment
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssArticle
import io.legado.app.databinding.FragmentRssArticlesBinding
import io.legado.app.databinding.ViewLoadMoreBinding
import io.legado.app.help.webView.WebViewPool
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.rss.read.ReadRss
import io.legado.app.ui.widget.recycler.LoadMoreView
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.applyMainBottomBarPadding
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

class RssArticlesFragment() : VMBaseFragment<RssArticlesViewModel>(R.layout.fragment_rss_articles),
    BaseRssArticlesAdapter.CallBack {

    constructor(sortName: String, sortUrl: String, searchKey: String?) : this() {
        arguments = Bundle().apply {
            putString("sortName", sortName)
            putString("sortUrl", sortUrl)
            putString("searchKey", searchKey)
        }
    }
    private var isResumed = false
    private var ownedRoute: RssOwnedRoute? = null
    private var viewLease: RssOwnerLease? = null
    private var ownedViewActive = false
    private var ownedNeedsInitialLoad = true
    private val optedIn get() = arguments?.getBoolean("rss_owned_route") == true
    private val posts = mutableListOf<Pair<View, Runnable>>()

    internal fun bindOwnedRoute(route: RssOwnedRoute) {
        require(arguments?.getBoolean("rss_owned_route") != true)
        arguments?.putBoolean("rss_owned_route", true)
        ownedRoute = route
    }

    private fun valid(owner: RssOwnerLease?) =
        if (optedIn) ownedViewActive && owner != null && owner === viewLease && owner.valid() else true

    private fun currentSource() = if (optedIn) ownedRoute?.source() else activityViewModel.rssSource
    private fun style() = if (optedIn) ownedRoute?.source()?.articleStyle else activityViewModel.articleStyle

    private fun postOwned(target: View, owner: RssOwnerLease?, block: () -> Unit) {
        if (!optedIn) { target.post(block); return }
        val action = object : Runnable {
            override fun run() {
                posts.remove(target to this)
                if (valid(owner)) block()
            }
        }
        posts.add(target to action)
        target.post(action)
    }

    private val binding by viewBinding(FragmentRssArticlesBinding::bind)
    private val activityViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(parentFragment ?: requireActivity())[RssSortViewModel::class.java]
    }
    override val viewModel by viewModels<RssArticlesViewModel>()
    private val legacyPreload by lazy { activityViewModel.rssSource?.preload ?: false }
    private val isPreload get() = if (optedIn) ownedRoute?.source()?.preload ?: false else legacyPreload
    private val orientation by lazy { resources.configuration.orientation }
    private fun createAdapter(owner: RssOwnerLease?): BaseRssArticlesAdapter<*> {
        val callback = if (!optedIn) this else object : BaseRssArticlesAdapter.CallBack {
            override val isGridLayout get() = style() == 2
            override fun readRss(rssArticle: RssArticle) {
                if (valid(owner)) this@RssArticlesFragment.readRss(rssArticle)
            }
        }
        return when (style()) {
            1 -> RssArticlesAdapter1(requireContext(), callback)
            2 -> RssArticlesAdapter2(requireContext(), callback)
            4 -> RssArticlesAdapter4(requireContext(), callback)
            3 -> RssArticlesAdapter3(requireContext(), callback)
            else -> RssArticlesAdapter(requireContext(), callback)
        }
    }
    private val legacyAdapter by lazy { createAdapter(null) }
    private var ownedAdapter: BaseRssArticlesAdapter<*>? = null
    private val adapter get() = if (optedIn) checkNotNull(ownedAdapter) else legacyAdapter
    private val legacyLoadMoreView by lazy { LoadMoreView(requireContext()) }
    private var ownedLoadMoreView: LoadMoreView? = null
    private val loadMoreView get() = if (optedIn) checkNotNull(ownedLoadMoreView) else legacyLoadMoreView
    private var articlesFlowJob: Job? = null
    override val isGridLayout: Boolean
        get() = style() == 2
    private var fullRefresh = true
    private var topOverlaySpace = 0
    private var topOverlayEnabled = false
    private var externalRefreshFinish: (() -> Unit)? = null
    private val embeddedInModernRss: Boolean
        get() = parentFragment is io.legado.app.ui.main.rss.RssFragment

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        if (optedIn) {
            viewModel.markOwnedMode()
            val route = ownedRoute ?: return
            if (!route.lease.valid()) return
            viewLease = route.lease.child()
            ownedViewActive = true
            ownedNeedsInitialLoad = true
            viewModel.cancelLoading()
            ownedAdapter = createAdapter(viewLease)
            ownedLoadMoreView = LoadMoreView(requireContext())
        }
        viewModel.init(arguments)
        initView()
        initData()
    }

    /** No new article query or image synthesis/load for attached rows; keep scroll and selection. */
    internal fun refreshThemeChrome() {
        if (view == null || !isAdded || !valid(viewLease)) return
        binding.refreshLayout.setColorSchemeColors(accentColor)
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        val recycler = binding.recyclerView
        val adapter = recycler.adapter as? BaseRssArticlesAdapter<*>
        if (adapter != null) {
            if (recycler.isComputingLayout) postOwned(recycler, viewLease) {
                if (recycler.adapter === adapter) adapter.refreshThemeChrome()
            } else adapter.refreshThemeChrome()
        }
    }

    private fun initView() = binding.run {
        val owner = viewLease
        refreshLayout.setColorSchemeColors(accentColor)
        if (embeddedInModernRss) {
            refreshLayout.isEnabled = false
        }
        recyclerView.setEdgeEffectColor(primaryColor)
        recyclerView.applyMainBottomBarPadding(withInitialPadding = true)
        loadMoreView.setOnClickListener {
            if (valid(owner) && !loadMoreView.isLoading) {
                scrollToBottom(true)
            }
        }
        val layoutManager = when (style()) {
            3 -> {
                recyclerView.setPadding(0, 0, 0, 0)
                recyclerView.addItemDecoration(object : RecyclerView.ItemDecoration() {
                    override fun getItemOffsets(
                        outRect: Rect,
                        view: View,
                        parent: RecyclerView,
                        state: RecyclerView.State
                    ) {
                        val space = resources.getDimensionPixelSize(R.dimen.waterfall_card_gap)
                        outRect.set(space, space, space, space)
                    }
                })
                recyclerView.itemAnimator = null
                if (orientation == Configuration.ORIENTATION_LANDSCAPE) { //横屏三列
                    GridLayoutManager(requireContext(), 3)
                } else {
                    GridLayoutManager(requireContext(), 2)
                }
            }
            2 -> {
                recyclerView.setPadding(0, 0, 0, 0)
                GridLayoutManager(requireContext(), 2)
            }
            4 -> {
                recyclerView.setPadding(0, 0, 0, 0)
                GridLayoutManager(requireContext(), 3)
            }
            else -> {
                recyclerView.addItemDecoration(VerticalDivider(requireContext()))
                LinearLayoutManager(requireContext())
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter
        applyTopOverlaySpace()
        val footer = loadMoreView
        adapter.addFooterView {
            ViewLoadMoreBinding.bind(footer)
        }
        refreshLayout.setOnRefreshListener {
            if (valid(owner)) loadArticles()
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (!valid(owner)) return
                if (!recyclerView.canScrollVertically(1)) {
                    scrollToBottom()
                    return
                }
                if (layoutManager is GridLayoutManager) {
                    val visibleItemCount = layoutManager.childCount
                    val totalItemCount = layoutManager.itemCount
                    val firstVisibleItemPosition = layoutManager.findFirstVisibleItemPosition()
                    if (isPreload  && (visibleItemCount + firstVisibleItemPosition) >= (totalItemCount - 5)) {
                        scrollToBottom()
                    }
                }
            }
        })
        if (isPreload) {
            postOwned(refreshLayout, owner) {
                if (optedIn && (!ownedNeedsInitialLoad || viewModel.isLoading)) return@postOwned
                refreshLayout.isRefreshing = !embeddedInModernRss
                loadArticles()
            }
            return@run
        }
        // Owned non-preload has a single onResume entry. Legacy retains
        // its original repeatOnLifecycle behavior.
        if (optedIn) return@run
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!valid(owner)) return@repeatOnLifecycle
                refreshLayout.isRefreshing = !embeddedInModernRss
                loadArticles()
                this@launch.cancel()
            }
        } //只刷新可见页面,非预加载时使用
    }

    fun setTopOverlaySpace(space: Int, overlay: Boolean) {
        topOverlaySpace = space
        topOverlayEnabled = overlay
        view?.let { postOwned(it, viewLease) { applyTopOverlaySpace() } }
    }

    private fun applyTopOverlaySpace() {
        if (view == null || !embeddedInModernRss) return
        binding.recyclerView.clipToPadding = true
        binding.recyclerView.setPadding(
            binding.recyclerView.paddingLeft,
            topOverlaySpace,
            binding.recyclerView.paddingRight,
            binding.recyclerView.paddingBottom
        )
        binding.refreshLayout.setProgressViewOffset(
            true,
            (topOverlaySpace - 28.dpToPx()).coerceAtLeast(0),
            topOverlaySpace + 56.dpToPx()
        )
    }

    private fun initData() {
        val owner = viewLease
        if (!valid(owner)) return
        val rssUrl = (if (optedIn) ownedRoute?.request?.source else activityViewModel.url) ?: return
        articlesFlowJob?.cancel()
        articlesFlowJob = viewLifecycleOwner.lifecycleScope.launch {
            if (!valid(owner)) return@launch
            appDb.rssArticleDao.flowByOriginSort(rssUrl, viewModel.sortName)
                .catch {
                    if (valid(owner)) AppLog.put("订阅文章界面获取数据失败\n${it.localizedMessage}", it)
                }.flowOn(IO).collect { newList ->
                    if (!valid(owner)) return@collect
                    // Owned publication is synchronous on Main. The shared adapter's
                    // asynchronous diff handler has no lease check after dispatch.
                    if (optedIn || !isResumed || fullRefresh || newList.isEmpty()) {
                        adapter.setItems(newList)
                    } else {
                        //用DiffUtil只对差异数据进行更新
                        //注意RecyclerView的复用机制,切换标签时采用差异化更新会报ViewHolder的状态管理混乱
                        adapter.setItems(newList, object : DiffUtil.ItemCallback<RssArticle>() {
                            override fun areItemsTheSame(
                                oldItem: RssArticle, newItem: RssArticle
                            ): Boolean {
                                return oldItem.link == newItem.link
                            }

                            override fun areContentsTheSame(
                                oldItem: RssArticle, newItem: RssArticle
                            ): Boolean {
                                return oldItem.title == newItem.title && oldItem.image == newItem.image && oldItem.read == newItem.read
                            }

                            override fun getChangePayload(
                                oldItem: RssArticle, newItem: RssArticle
                            ): Any? {
                                return if (oldItem.read != newItem.read) { "read" }
                                else if (oldItem.title != newItem.title) { "title" }
                                else { null }
                            }
                        }, true)
                    }
                    delay(200) // 200毫秒防抖
                }
        }
    }

    override fun onStart() {
        super.onStart()
        if (optedIn && viewLease?.valid() == true && !ownedViewActive) {
            ownedViewActive = true
            initData()
        }
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        if (valid(viewLease)) {
            adapter.upResumed(isResumed)
            if (optedIn && ownedNeedsInitialLoad && !viewModel.isLoading) {
                loadArticles()
            }
        }
    }

    override fun onPause() {
        isResumed = false
        if (valid(viewLease)) adapter.upResumed(isResumed)
        viewModel.cancelLoading()
        if (optedIn) removeOwnedPosts()
        if (!optedIn) WebViewPool.scheduleDestroyScope(WebViewPool.Scope.RSS)
        super.onPause()
    }

    override fun onStop() {
        if (optedIn) {
            ownedViewActive = false
            removeOwnedPosts()
            articlesFlowJob?.cancel()
            articlesFlowJob = null
            viewModel.cancelLoading()
        }
        super.onStop()
    }

    private fun removeOwnedPosts() {
        posts.forEach { (target, action) -> target.removeCallbacks(action) }
        posts.clear()
    }

    internal fun invalidateOwnedRoute() {
        if (!optedIn) return
        ownedRoute?.lease?.revoke()
        viewLease?.revoke()
        removeOwnedPosts()
        articlesFlowJob?.cancel()
        viewModel.cancelLoading()
    }

    override fun onDestroyView() {
        viewLease?.revoke()
        viewLease = null
        ownedViewActive = false
        removeOwnedPosts()
        articlesFlowJob?.cancel()
        articlesFlowJob = null
        viewModel.cancelLoading()
        if (!optedIn) externalRefreshFinish?.invoke()
        externalRefreshFinish = null
        if (!optedIn) WebViewPool.destroyScope(WebViewPool.Scope.RSS)
        ownedAdapter = null
        ownedLoadMoreView = null
        super.onDestroyView()
    }

    private fun loadArticles(useDiff: Boolean = false) {
        val owner = viewLease
        if (!valid(owner)) return
        fullRefresh = !useDiff
        if (optedIn) {
            val route = ownedRoute ?: return
            ownedNeedsInitialLoad = true
            viewModel.loadOwned(route, owner ?: return, false) { more, error ->
                if (valid(owner)) {
                    ownedNeedsInitialLoad = false
                    presentOwnedResult(more, error)
                }
            }
        } else currentSource()?.let {
            viewModel.loadArticles(it)
        } ?: finishExternalRefresh()
    }

    fun refreshFromParent(onFinished: () -> Unit) {
        if (!valid(viewLease)) return
        externalRefreshFinish = onFinished
        loadArticles(useDiff = true)
    }

    private fun finishExternalRefresh() {
        val onFinished = externalRefreshFinish ?: return
        externalRefreshFinish = null
        postOwned(binding.recyclerView, viewLease, onFinished)
    }

    private fun scrollToBottom(forceLoad: Boolean = false) {
        val owner = viewLease
        if (!valid(owner) || viewModel.isLoading || (optedIn && ownedNeedsInitialLoad)) return
        fullRefresh = false
        if ((loadMoreView.hasMore && adapter.getActualItemCount() > 0) || forceLoad) {
            loadMoreView.hasMore()
            if (optedIn) {
                val route = ownedRoute ?: return
                viewModel.loadOwned(route, owner ?: return, true) { more, error ->
                    if (valid(owner)) presentOwnedResult(more, error)
                }
            } else currentSource()?.let { viewModel.loadMore(it) }
        }
    }

    private fun presentOwnedResult(hasMore: Boolean, error: String?) {
        binding.refreshLayout.isRefreshing = false
        finishExternalRefresh()
        if (error != null) loadMoreView.error(error)
        else if (!hasMore) loadMoreView.noMore()
    }

    override fun observeLiveBus() {
        if (optedIn) return
        viewModel.loadErrorLiveData.observe(viewLifecycleOwner) {
            loadMoreView.error(it)
        }
        viewModel.loadFinallyLiveData.observe(viewLifecycleOwner) { hasMore ->
            binding.refreshLayout.isRefreshing = false
            finishExternalRefresh()
            if (!hasMore) {
                loadMoreView.noMore()
            }
        }
    }

    override fun readRss(rssArticle: RssArticle) {
        if (!valid(viewLease)) return
        if (optedIn && (rssArticle.origin != ownedRoute?.request?.source || rssArticle.sort != ownedRoute?.label)) return
        fullRefresh = false //read会触发数据库更新,此时进行差异化更新
        ReadRss.readRss(this, rssArticle, currentSource())
    }
}
