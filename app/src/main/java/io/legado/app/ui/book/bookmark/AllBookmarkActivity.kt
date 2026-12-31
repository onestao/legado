package io.legado.app.ui.book.bookmark

import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeader
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.consumeWindowInsets
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Bookmark
import io.legado.app.databinding.ActivityAllBookmarkBinding
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 所有书签
 */
class AllBookmarkActivity : VMBaseActivity<ActivityAllBookmarkBinding, AllBookmarkViewModel>() {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode


    override val viewModel by viewModels<AllBookmarkViewModel>()
    override val binding by viewBinding(ActivityAllBookmarkBinding::inflate)
    private val bookmarksState = mutableStateOf<List<Bookmark>>(emptyList())
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            when (it.requestCode) {
                1 -> viewModel.exportBookmark(uri)
                2 -> viewModel.exportBookmarkMd(uri)
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initRouteHeader()
        initComposeContent()
        lifecycleScope.launch {
            appDb.bookmarkDao.flowAll().catch {
                AppLog.put("所有书签界面获取数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).collect { bookmarks ->
                bookmarksState.value = bookmarks
            }
        }
    }

    private fun initComposeContent() {
        val container = binding.recyclerView.parent as? ViewGroup ?: return
        val index = container.indexOfChild(binding.recyclerView)
        val params = binding.recyclerView.layoutParams
        container.removeView(binding.recyclerView)
        val cv = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            layoutParams = params
            setContent {
                AllBookmarkScreen(
                    bookmarks = bookmarksState.value,
                    onItemClick = ::onItemClick,
                    onItemLongClick = ::onItemLongClick
                )
            }
        }
        container.addView(cv, index)
    }

    private fun onItemClick(bookmark: Bookmark, position: Int) {
        lifecycleScope.launch {
            val book = withContext(IO) {
                appDb.bookDao.getBook(bookmark.bookName, bookmark.bookAuthor)
            }
            if (book == null) {
                showDialogFragment(BookmarkDialog(bookmark, position))
            } else {
                startActivityForBook(book) {
                    putExtra("index", bookmark.chapterIndex)
                    putExtra("chapterPos", bookmark.chapterPos)
                }
            }
        }
    }

    private fun onItemLongClick(bookmark: Bookmark, position: Int) {
        showDialogFragment(BookmarkDialog(bookmark, position))
    }

    private fun initRouteHeader() {
        binding.routeHeader.consumeWindowInsets = false
        binding.routeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.routeHeader.setLegadoContent {
            RouteHeader(
                title = stringResource(R.string.all_bookmark),
                onBack = { supportFinishAfterTransition() },
                actions = listOf(
                    RouteHeaderAction(id = R.id.menu_export, label = stringResource(R.string.export), placement = RouteHeaderPlacement.NEVER, onClick = { dispatchHeaderAction(R.id.menu_export) }),
                    RouteHeaderAction(id = R.id.menu_export_md, label = stringResource(R.string.export_md), placement = RouteHeaderPlacement.NEVER, onClick = { dispatchHeaderAction(R.id.menu_export_md) }),
                ),
            )
        }
    }

    private fun dispatchHeaderAction(id: Int) {
        when (id) {
            R.id.menu_export -> exportDir.launch {
                requestCode = 1
            }
            R.id.menu_export_md -> exportDir.launch {
                requestCode = 2
            }
        }
    }

}
