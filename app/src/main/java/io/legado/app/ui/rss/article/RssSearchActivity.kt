package io.legado.app.ui.rss.article

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.commit
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.databinding.ActivityRssSearchBinding
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

class RssSearchActivity : VMBaseActivity<ActivityRssSearchBinding,RssSortViewModel>() {
    override val binding by viewBinding(ActivityRssSearchBinding::inflate)
    override val viewModel by viewModels<RssSortViewModel>()
    private var query by mutableStateOf("")
    private var submittedKey:String?=null
    private var focusToken by mutableIntStateOf(0)
    private var ready by mutableStateOf(false)
    private var requestSerial=0

    override fun onActivityCreated(savedInstanceState:Bundle?) {
        binding.titleBar.title=getString(R.string.rss_search_hint)
        query=savedInstanceState?.getString("RSS_SEARCH_DRAFT") ?: intent.getStringExtra("key").orEmpty()
        submittedKey=savedInstanceState?.getString("RSS_SEARCH_SUBMITTED")
        binding.searchView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.searchView.setContent {
            LegadoComposeTheme {
                RssNativeSearch(query,{query=it},focusToken,ready) { key ->
                    if (ready) submitSearch(key)
                }
            }
        }
        initData(savedInstanceState!=null)
        onBackPressedDispatcher.addCallback(this){finish()}
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        supportFragmentManager.findFragmentByTag("rss_search_result")?.let { old -> supportFragmentManager.commit { remove(old) } }
        binding.titleBar.title=getString(R.string.rss_search_hint)
        ready=false;query="";submittedKey=null;focusToken=0
        initData(false)
    }
    override fun onSaveInstanceState(outState:Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("RSS_SEARCH_DRAFT",query)
        outState.putString("RSS_SEARCH_SUBMITTED",submittedKey)
    }
    private fun initData(restoring:Boolean) {
        val token=++requestSerial
        viewModel.initData(intent) {
            if(token!=requestSerial || isFinishing || isDestroyed)return@initData
            val source=viewModel.rssSource
            if(source==null || source.searchUrl.isNullOrBlank()) {
                toastOnUi(R.string.rss_source_empty);finish();return@initData
            }
            ready=true
            val restored=submittedKey
            if(restoring && !restored.isNullOrBlank()) {
                val existing=supportFragmentManager.findFragmentByTag("rss_search_result")
                viewModel.searchKey=restored
                binding.titleBar.title=restored
                if(existing==null)submitSearch(restored)
                return@initData
            }
            val key=intent.getStringExtra("key").orEmpty()
            if(key.isBlank())focusToken++ else {query=key;submitSearch(key)}
        }
    }
    private fun submitSearch(key: String) {
        val source = viewModel.rssSource ?: return
        val searchUrl = source.searchUrl ?: return
        submittedKey = key
        viewModel.searchKey = key
        binding.titleBar.title = key
        supportFragmentManager.commit {
            replace(
                R.id.fragment_container,
                RssArticlesFragment(getString(R.string.search), searchUrl, key),
                "rss_search_result"
            )
        }
    }

    companion object {
        fun start(context: Context, sourceUrl: String, key: String? = null) {
            context.startActivity<RssSearchActivity> {
                putExtra("sourceUrl", sourceUrl)
                putExtra("key", key)
            }
        }
    }
}
