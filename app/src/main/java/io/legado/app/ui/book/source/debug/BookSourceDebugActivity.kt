package io.legado.app.ui.book.source.debug

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.ruleedit.EditorRouteHeader
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import io.legado.app.ui.ruleedit.sourceDebugActions
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.ui.ruleedit.RuleEditChrome
import io.legado.app.base.VMBaseActivity
import io.legado.app.databinding.ActivitySourceDebugBinding
import io.legado.app.help.source.clearExploreKindsCache
import io.legado.app.help.source.exploreKinds
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.qrcode.QrCodeResult
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.launch
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.launch
import splitties.views.onClick
import splitties.views.onLongClick

class BookSourceDebugActivity : VMBaseActivity<ActivitySourceDebugBinding, BookSourceDebugModel>() {

    override val binding by viewBinding(ActivitySourceDebugBinding::inflate)
    override val viewModel by viewModels<BookSourceDebugModel>()

    private val adapter by lazy { BookSourceDebugAdapter(this) }
    private var restoreSearchFocus = false
    private var currentSearchHost: FrameLayout? = null
    private var searchExpanded = false
    private val searchView: SearchView by lazy {
        // Inflate the same actual native input; non-null layout parameters are
        // required by RuleEditChrome before the Compose host is attached.
        layoutInflater.inflate(R.layout.view_search, FrameLayout(this), false) as SearchView
    }
    private val qrCodeResult = registerForActivityResult(QrCodeResult()) {
        it?.let {
            startSearch(it)
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initRecyclerView()
        initSearchView()
        RuleEditChrome.debug(binding.help,searchView,binding.recyclerView,binding.textMy,binding.textXt,binding.textFx,binding.textInfo,binding.textToc,binding.textContent)
        initHeader()
        viewModel.init(intent.getStringExtra("key")) {
            initHelpView()
        }
        viewModel.observe { state, msg ->
            lifecycleScope.launch {
                adapter.addItem(msg)
                if (state == -1 || state == 1000) {
                    binding.rotateLoading.gone()
                }
            }
        }
    }

    private fun initHeader() {
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setContent {
            LegadoComposeTheme {
                EditorRouteHeader(
                    title = getString(R.string.debug_source),
                    actions = sourceDebugActions(),
                    onBack = { supportFinishAfterTransition() },
                    onAction = ::onHeaderAction,
                    titleContent = {
                        AndroidView(
                            factory = { createSearchInputHost() },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(48.dp),
                            onReset = null,
                            onRelease = ::releaseSearchInputHost,
                        )
                    },
                )
            }
        }
    }

    private fun releaseSearchInputHost(host: FrameLayout) {
        if (currentSearchHost === host && searchView.parent === host) {
            restoreSearchFocus = searchView.hasFocus() || restoreSearchFocus
            currentSearchHost = null
            host.removeView(searchView)
        }
    }

    private fun createSearchInputHost(): FrameLayout {
        val input = searchView
        currentSearchHost?.let(::releaseSearchInputHost)
        return FrameLayout(this).apply {
            currentSearchHost = this
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
            input.doOnAttach {
                if (currentSearchHost !== this || input.parent !== this) return@doOnAttach
                if (!searchExpanded) {
                    searchExpanded = true
                    input.onActionViewExpanded()
                }
                if (restoreSearchFocus) input.post {
                    // Old holder callbacks cannot restore focus onto a new owner.
                    if (currentSearchHost === this && input.parent === this && input.isAttachedToWindow) {
                        restoreSearchFocus = false
                        val field = input.findViewById<View>(androidx.appcompat.R.id.search_src_text)
                        field?.requestFocus()
                        openOrCloseHelp(input.hasFocus())
                    }
                }
            }
        }
    }

    private fun initRecyclerView() {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding()
        binding.rotateLoading.loadingColor = accentColor
    }

    private fun initSearchView() {
        searchView.isSubmitButtonEnabled = true
        searchView.queryHint = getString(R.string.search_book_key)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                searchView.clearFocus()
                openOrCloseHelp(false)
                startSearch(query ?: "我的")
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                return false
            }
        })
        searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            // Reparenting on an actual narrow/wide route layout transition
            // must not toggle the help overlay as if the user left the field.
            if (currentSearchHost != null && !restoreSearchFocus) openOrCloseHelp(hasFocus)
        }
        openOrCloseHelp(true)
    }

    @SuppressLint("SetTextI18n")
    private fun initHelpView() {
        viewModel.bookSource?.ruleSearch?.checkKeyWord?.let {
            if (it.isNotBlank()) {
                binding.textMy.text = it
            }
        }
        binding.textMy.onClick {
            searchView.setQuery(binding.textMy.text, true)
        }
        binding.textXt.onClick {
            searchView.setQuery(binding.textXt.text, true)
        }
        binding.textFx.onClick {
            if (!binding.textFx.text.startsWith("ERROR:")) {
                searchView.setQuery(binding.textFx.text, true)
            }
        }
        binding.textInfo.onClick {
            if (!searchView.query.isNullOrBlank()) {
                searchView.setQuery(searchView.query, true)
            }
        }
        binding.textToc.onClick {
            prefixAutoComplete("++")
        }
        binding.textContent.onClick {
            prefixAutoComplete("--")
        }
        initExploreKinds()
    }

    @SuppressLint("SetTextI18n")
    private fun initExploreKinds() {
        lifecycleScope.launch {
            val exploreKinds = viewModel.bookSource?.exploreKinds()?.filter {
                !it.url.isNullOrBlank()
            }
            exploreKinds?.firstOrNull()?.let {
                binding.textFx.text = "${it.title}::${it.url}"
                if (it.title.startsWith("ERROR:")) {
                    adapter.addItem("获取发现出错\n${it.url}")
                    openOrCloseHelp(false)
                    searchView.clearFocus()
                    return@launch
                }
            }
            @Suppress("USELESS_ELVIS")
            exploreKinds?.map { it.title ?: "" }?.let { exploreKindTitles ->
                binding.textFx.onLongClick {
                    selector("选择发现", exploreKindTitles) { _, index ->
                        val explore = exploreKinds[index]
                        binding.textFx.text = "${explore.title}::${explore.url}"
                        searchView.setQuery(binding.textFx.text, true)
                    }
                }
            }
        }
    }

    private fun prefixAutoComplete(prefix: String) {
        val (query,submit)=io.legado.app.ui.ruleedit.debugPrefixCompletion(prefix,searchView.query?.toString())
        searchView.setQuery(query,submit)
    }

    /**
     * 打开关闭历史界面
     */
    private fun openOrCloseHelp(open: Boolean) {
        if (open) {
            binding.help.visibility = View.VISIBLE
        } else {
            binding.help.visibility = View.GONE
        }
    }

    private fun startSearch(key: String) {
        adapter.clearItems()
        viewModel.startDebug(key, {
            binding.rotateLoading.visible()
        }, {
            toastOnUi("未获取到书源")
        })
    }

    private fun onHeaderAction(id: Int) {
        when (id) {
            R.id.menu_scan -> qrCodeResult.launch()
            R.id.menu_search_src -> showDialogFragment(TextDialog("html", viewModel.searchSrc))
            R.id.menu_book_src -> showDialogFragment(TextDialog("html", viewModel.bookSrc))
            R.id.menu_toc_src -> showDialogFragment(TextDialog("html", viewModel.tocSrc))
            R.id.menu_content_src -> showDialogFragment(TextDialog("html", viewModel.contentSrc))
            R.id.menu_refresh_explore -> lifecycleScope.launch {
                viewModel.bookSource?.clearExploreKindsCache()
                adapter.clearItems()
                openOrCloseHelp(true)
                initExploreKinds()
            }

            R.id.menu_help -> showHelp("debugHelp")
        }
    }

}
