package io.legado.app.ui.file

import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.FileProvider
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.databinding.ActivityFileManageBinding
import io.legado.app.utils.openFileUri
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import java.io.File

class FileManageActivity : io.legado.app.base.VMBaseActivity<ActivityFileManageBinding, FileManageViewModel>() {

    companion object {
        const val EXTRA_ROOT_PATH = "rootPath"
        const val EXTRA_TITLE = "title"
    }

    override val binding by viewBinding(ActivityFileManageBinding::inflate)
    override val viewModel by viewModels<FileManageViewModel>()
    private val pageTitle by lazy {
        intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { getString(R.string.file_manage) }
    }

    private val browseState = mutableStateOf<FileBrowseState>(FileBrowseState.Loading)
    private val subDocsState = mutableStateOf<List<File>>(emptyList())
    private val searchQueryState = mutableStateOf("")
    private val deleteBusy = mutableStateOf(false)
    private val operationNotice = mutableStateOf<String?>(null)
    private var pendingTicket: FileDeleteTicket? = null

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        viewModel.initializeRoot(intent.getStringExtra(EXTRA_ROOT_PATH))
        searchQueryState.value = viewModel.searchQuery
        subDocsState.value = viewModel.subDocs
        initComposeContent()
        onBackPressedDispatcher.addCallback(this) {
            handleBack()
        }
        viewModel.reloadRetained()
    }

    private fun initComposeContent() {
        val container = binding.container
        container.removeAllViews()
        val cv = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setContent {
                FileManageScreen(
                    title = pageTitle,
                    currentFiles = (browseState.value as? FileBrowseState.Ready)?.listing?.entries.orEmpty(),
                    loading = browseState.value is FileBrowseState.Loading || deleteBusy.value,
                    loadError = (browseState.value as? FileBrowseState.Failed)?.message,
                    operationNotice = operationNotice.value,
                    onRetry = viewModel::reload,
                    subDocs = subDocsState.value,
                    searchQuery = searchQueryState.value,
                    onSearchQueryChange = {
                        viewModel.setSearch(it)
                        searchQueryState.value = viewModel.searchQuery
                    },
                    onFileClick = ::onFileClick,
                    onFileLongClick = ::onFileLongClick,
                    onBreadcrumbClick = viewModel::goBreadcrumb,
                    onRootBreadcrumbClick = viewModel::goRoot,
                    onBackClick = { if (viewModel.deleteBusy.value != true) finish() }
                )
            }
        }
        container.addView(cv)
    }

    private fun handleBack() {
        if (viewModel.deleteBusy.value == true) return
        if (!viewModel.atRoot) viewModel.goParent() else finish()
    }

    private fun onFileClick(entry: FileManageEntry) {
        val file = viewModel.select(entry) ?: return
        // Preserve the original FileProvider / ACTION_VIEW path for a genuine
        // local row; never pass an unverified or symlink target.
        try {
            openFileUri(FileProvider.getUriForFile(this, AppConst.authority, file))
        } catch (_: Exception) {
            viewModel.openFailed()
        }
    }

    private fun onFileLongClick(entry: FileManageEntry) {
        val ticket = viewModel.captureDelete(entry) ?: return
        pendingTicket = ticket
        val cancel = {
            if (pendingTicket === ticket) pendingTicket = null
            viewModel.cancelDelete(ticket)
        }
        try {
            showDialogFragment(
                ComposeConfirmDialog.create(
                    title = entry.file.name,
                    message = entry.file.absolutePath,
                    positiveText = getString(R.string.delete),
                    negativeText = getString(R.string.cancel),
                    dangerPositive = true,
                    onPositive = {
                        if (pendingTicket === ticket) pendingTicket = null
                        viewModel.confirmDelete(ticket)
                    },
                    onNegative = cancel,
                    onDismissAction = cancel
                )
            )
        } catch (_: Exception) {
            cancel()
        }
    }

    override fun observeLiveBus() {
        viewModel.browseState.observe(this) {
            browseState.value = it
            subDocsState.value = viewModel.subDocs
        }
        viewModel.operationNotice.observe(this) { operationNotice.value = it }
        viewModel.deleteBusy.observe(this) { deleteBusy.value = it }
    }

    override fun onDestroy() {
        // ComposeConfirmDialog callbacks are deliberately transient. A new
        // Activity cannot inherit destructive authority from an old dialog.
        pendingTicket?.let(viewModel::cancelDelete)
        pendingTicket = null
        super.onDestroy()
    }
}
