@file:Suppress("DEPRECATION")

package io.legado.app.ui.rss.article

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentStatePagerAdapter
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.databinding.ActivityRssArtivlesBinding
import io.legado.app.help.source.sortUrls
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.rss.source.edit.RssSourceEditActivity
import io.legado.app.ui.widget.dialog.VariableDialog
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.viewpager.widget.ViewPager
import io.legado.app.utils.startActivity

class RssSortActivity : VMBaseActivity<ActivityRssArtivlesBinding, RssSortViewModel>(),
    VariableDialog.Callback {

    override val binding by viewBinding(ActivityRssArtivlesBinding::inflate)
    override val viewModel by viewModels<RssSortViewModel>()
    private val adapter by lazy { TabFragmentPageAdapter() }
    private var sortUrls: List<Pair<String, String>>? = null
    private val sortList = mutableListOf<Pair<String, String>>()
    private val fragmentMap = hashMapOf<String, Fragment>()
    private var shouldFocusSearch = false
    private var pureSearch = false
    private val editSourceResult = registerForActivityResult(
        StartActivityContract(RssSourceEditActivity::class.java)
    ) {
        if (it.resultCode == RESULT_OK) {
            viewModel.initData(intent) {
                sortUrls = null
                upFragments()
            }
        }
    }

    private var visibleSorts by mutableStateOf<List<Pair<String,String>>>(emptyList())
    private var selectedTab by mutableIntStateOf(0)
    private var lastRequest: RssUiRequest? = null
    private var restoredSelection: RssUiSelection? = null

    private fun updateTabSelection(position: Int) {
        if (!isDestroyed && !isFinishing && visibleSorts.isNotEmpty()) {
            selectedTab = position.coerceIn(0,visibleSorts.lastIndex)
        }
    }

    private fun currentRequest() = RssUiRequest(viewModel.url,viewModel.sortUrl,viewModel.searchKey,pureSearch)

    private fun installTabs() {
        binding.tabsContainer.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.tabsContainer.setContent {
            LegadoComposeTheme {
                RssNativeSortTabs(visibleSorts.map { it.first },selectedTab) { index ->
                    if (index in sortList.indices && index != binding.viewPager.currentItem) {
                        binding.viewPager.currentItem = index
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val oldSource = this.intent.getStringExtra("sourceUrl")
        setIntent(intent)
        if (oldSource != intent.getStringExtra("sourceUrl")) sortUrls = null
        restoredSelection = null
        shouldFocusSearch = intent.getBooleanExtra("focusSearch", false)
        pureSearch = intent.getBooleanExtra("pureSearch", false)
        // 重新初始化数据，复用时重建
        viewModel.initData(intent) {
            upFragments()
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        shouldFocusSearch = intent.getBooleanExtra("focusSearch", false)
        pureSearch = intent.getBooleanExtra("pureSearch", false)
        restoredSelection = savedInstanceState?.let(::restoreRssUiSelection)
        installTabs()
        binding.viewPager.adapter = adapter
        binding.viewPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                updateTabSelection(position)
            }
        })
        viewModel.initData(intent) {
            upFragments()
        }
        onBackPressedDispatcher.addCallback(this) { //监听返回
            if (pureSearch) {
                finish()
                return@addCallback
            }
            if (viewModel.searchKey != null) {
                // 退出搜索
                viewModel.searchKey = null
                upFragments()
                return@addCallback
            }
            finish()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            currentFocus?.let {
                if (it.shouldHideSoftInput(ev)) {
                    it.hideSoftInput()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val index = binding.viewPager.currentItem
        val request = lastRequest ?: currentRequest()
        val route = visibleSorts.getOrNull(index)
        outState.putInt("CURRENT_POSITION",index)
        outState.putString("CURRENT_SORT_SOURCE",request.source)
        outState.putString("CURRENT_SORT_URL",request.sort)
        outState.putString("CURRENT_SORT_QUERY",request.query)
        outState.putBoolean("CURRENT_SORT_PURE",request.pure)
        outState.putString("CURRENT_SORT_LABEL",route?.first)
        outState.putString("CURRENT_SORT_LINK",route?.second)
    }

    private fun restoreRssUiSelection(state:Bundle):RssUiSelection? {
        if (!state.containsKey("CURRENT_POSITION")) return null
        val label=state.getString("CURRENT_SORT_LABEL")
        val link=state.getString("CURRENT_SORT_LINK")
        return RssUiSelection(
            if(state.containsKey("CURRENT_SORT_SOURCE")) RssUiRequest(state.getString("CURRENT_SORT_SOURCE"),state.getString("CURRENT_SORT_URL"),
                state.getString("CURRENT_SORT_QUERY"),state.getBoolean("CURRENT_SORT_PURE")) else RssUiRequest(intent.getStringExtra("sourceUrl"),intent.getStringExtra("sortUrl"),intent.getStringExtra("key"),pureSearch),
            state.getInt("CURRENT_POSITION",0),if(label!=null&&link!=null)label to link else null)
    }

    override fun onDestroy() {
        super.onDestroy()
        fragmentMap.clear()
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.rss_articles, menu)
        if (pureSearch) {
            listOf(
                R.id.menu_login,
                R.id.menu_refresh_sort,
                R.id.menu_set_source_variable,
                R.id.menu_edit_source,
                R.id.menu_clear,
                R.id.menu_switch_layout,
                R.id.menu_read_record
            ).forEach { id ->
                menu.findItem(id)?.isVisible = false
            }
        }
        menu.findItem(R.id.menu_search)?.apply {
            val source = viewModel.rssSource
            val searchUrl = source?.searchUrl ?: return@apply
            val hasSearchUrl = searchUrl.isNotBlank()
            isVisible = hasSearchUrl
            if (hasSearchUrl) {
                (actionView as? SearchView)?.apply {
                    isSubmitButtonEnabled = true
                    queryHint = getString(R.string.rss_search_hint)
                    setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                        override fun onQueryTextSubmit(query: String): Boolean {
                            clearFocus()
                            start(this@RssSortActivity, null, source.sourceUrl, query, pureSearch = pureSearch)
                            return true
                        }

                        override fun onQueryTextChange(newText: String): Boolean {
                            return false
                        }
                    })
                    setOnQueryTextFocusChangeListener { _, hasFocus ->
                        if (!hasFocus) {
                            isIconified = true
                        }
                    }
                    if (shouldFocusSearch) {
                        shouldFocusSearch = false
                        post {
                            isIconified = false
                            requestFocus()
                            findFocus()?.let { focusView ->
                                (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                                    ?.showSoftInput(focusView, InputMethodManager.SHOW_IMPLICIT)
                            }
                        }
                    }
                }
            }
        }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        if (pureSearch) {
            return super.onMenuOpened(featureId, menu)
        }
        menu.findItem(R.id.menu_login)?.isVisible =
            !viewModel.rssSource?.loginUrl.isNullOrBlank()
        return super.onMenuOpened(featureId, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_login -> startActivity<SourceLoginActivity> {
                putExtra("type", "rssSource")
                putExtra("key", viewModel.rssSource?.sourceUrl)
            }

            R.id.menu_refresh_sort -> {
                sortUrls = null
                viewModel.clearSortCache { upFragments() }
            }
            R.id.menu_set_source_variable -> setSourceVariable()
            R.id.menu_edit_source -> viewModel.rssSource?.let {
                editSourceResult.launch {
                    putExtra("sourceUrl", it.sourceUrl)
                }
            }

            R.id.menu_clear -> {
                viewModel.url?.let {
                    viewModel.clearArticles()
                }
            }

            R.id.menu_switch_layout -> {
                viewModel.switchLayout()
                upFragments()
            }

            R.id.menu_read_record -> showDialogFragment(ReadRecordDialog(viewModel.rssSource?.sourceUrl))
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun upFragments() {
        lifecycleScope.launch {
            val source = viewModel.rssSource ?: return@launch
            if (viewModel.searchKey != null) {
                sortList.apply {
                    val name = getString(R.string.search)
                    val url = source.searchUrl ?: return@apply
                    clear()
                    add(Pair(name, url))
                }
                upFragmentsView()
                return@launch
            }
            if (pureSearch) {
                sortList.clear()
                upFragmentsView()
                return@launch
            }
            viewModel.sortUrl?.takeIf { it.isNotBlank() }?.let { url ->
                val urls: List<Pair<String, String>> = try {
                    if (url.isJsonObject()) {
                        GSONStrict.fromJsonObject<Map<String, String>>(url)
                            .getOrThrow()
                            .map { Pair(it.key, it.value) }
                    } else {
                        listOf(Pair("", url))
                    }
                } catch (_: Exception) {
                    listOf(Pair("", url))
                }
                sortList.apply {
                    clear()
                    addAll(urls)
                }
                upFragmentsView()
                return@launch
            }
            if (sortUrls == null) {
                sortUrls = source.sortUrls()
            }
            sortUrls?.let { urls ->
                sortList.apply {
                    clear()
                    addAll(urls)
                }
                upFragmentsView()
                return@launch
            }
        }
    }
    private fun upFragmentsView() {
        val request=currentRequest()
        val oldIndex=binding.viewPager.currentItem
        val previous=lastRequest?.let { RssUiSelection(it,oldIndex,visibleSorts.getOrNull(oldIndex)) }
        val next=sortList.toList()
        val restored=restoredSelection
        restoredSelection=null
        val index=rssTabSelection(request,next,restored ?: previous)
        visibleSorts=next
        lastRequest=request
        if(pureSearch) {
            binding.titleBar.title=viewModel.searchKey ?: getString(R.string.rss_search_hint)
            binding.tabsContainer.gone()
        } else if(next.size==1) {
            next.first().first.takeIf { it.isNotEmpty() }?.let { binding.titleBar.title=viewModel.searchKey ?: it }
            binding.tabsContainer.gone()
        } else {
            binding.titleBar.title=viewModel.sourceName
            if(next.isEmpty()) binding.tabsContainer.gone() else binding.tabsContainer.visible()
        }
        adapter.notifyDataSetChanged()
        if(next.isNotEmpty()) {
            binding.viewPager.setCurrentItem(index,false)
            updateTabSelection(index)
        }
    }

    private fun setSourceVariable() {
        lifecycleScope.launch {
            val source = viewModel.rssSource
            if (source == null) {
                toastOnUi("源不存在")
                return@launch
            }
            val comment =
                source.getDisplayVariableComment("源变量可在js中通过source.getVariable()获取")
            val variable = withContext(Dispatchers.IO) { source.getVariable() }
            showDialogFragment(
                VariableDialog(
                    getString(R.string.set_source_variable),
                    source.getKey(),
                    variable,
                    comment
                )
            )
        }
    }

    override fun setVariable(key: String, variable: String?) {
        viewModel.rssSource?.setVariable(variable)
    }

    private inner class TabFragmentPageAdapter :
        FragmentStatePagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getItemPosition(`object`: Any): Int {
            return POSITION_NONE
        }

        override fun getPageTitle(position: Int): CharSequence {
            return sortList[position].first
        }

        override fun getItem(position: Int): Fragment {
            val sort = sortList[position]
            return RssArticlesFragment(sort.first, sort.second, viewModel.searchKey) //获取内容界面
        }

        override fun getCount(): Int {
            return sortList.size
        }

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val fragment = super.instantiateItem(container, position) as Fragment
            fragmentMap[sortList[position].first] = fragment
            return fragment
        }
    }

    companion object {
        fun start(
            context: Context,
            sortUrl: String?,
            sourceUrl: String,
            key: String? = null,
            focusSearch: Boolean = false,
            pureSearch: Boolean = false
        ) {
            context.startActivity<RssSortActivity> {
                putExtra("sortUrl", sortUrl)
                putExtra("sourceUrl", sourceUrl)
                putExtra("key", key)
                putExtra("focusSearch", focusSearch)
                putExtra("pureSearch", pureSearch)
            }
        }
    }

}
