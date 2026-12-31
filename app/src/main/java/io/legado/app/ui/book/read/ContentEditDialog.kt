package io.legado.app.ui.book.read

import android.app.Application
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.DialogContentEditBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.constant.EventBus
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementMoreActionButton
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import io.legado.app.model.ReadBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.postEvent
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 内容编辑
 */
class ContentEditDialog : BaseDialogFragment(R.layout.dialog_content_edit) {

    val binding by viewBinding(DialogContentEditBinding::bind)
    val viewModel by viewModels<ContentEditViewModel>()
    // Keep the nullable original toolbar title for the exact Copy All payload.
    private var chapterTitle by mutableStateOf<String?>(null)

    override fun onStart() {
        super.onStart()
        setLayout(1f, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        chapterTitle = ReadBook.curTextChapter?.title
        initComposeHeader(view)
        viewModel.loadStateLiveData.observe(viewLifecycleOwner) {
            if (it) {
                binding.rlLoading.visible()
            } else {
                binding.rlLoading.gone()
            }
        }
        viewModel.initContent {
            binding.contentView.setText(it)
            binding.contentView.post {
                binding.contentView.apply {
                    val lineIndex = layout.getLineForOffset(ReadBook.durChapterPos)
                    val lineHeight = layout.getLineTop(lineIndex)
                    scrollTo(0, lineHeight)
                }
            }
        }
    }

    private fun initComposeHeader(ownerView: View) {
        val viewOwner = viewLifecycleOwner
        val ownerBinding = binding
        val headerGate = ContentEditHeaderGate()
        fun ownsCurrentView() = headerGate.isOpen && view === ownerView &&
            viewOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)
        fun isCurrent() = ownsCurrentView() &&
            viewOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            ownerView.isAttachedToWindow && dialog?.isShowing == true
        binding.contentEditHeader.apply {
            consumeWindowInsets = false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val titleColor = Color(requireContext().titleTextColor)
                    val palette = rememberAppManagementPalette()
                    val saveLabel = stringResource(R.string.action_save)
                    Row(
                        Modifier.fillMaxWidth().background(Color(primaryColor)).heightIn(min = 56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Plain dialog toolbar originally had no navigation icon,
                        // status-bar inset or shadow; its free title area was clickable.
                        Box(
                            Modifier.weight(1f).heightIn(min = 56.dp)
                                .clickable(role = Role.Button) {
                                    if (isCurrent()) {
                                        lifecycleScope.launch {
                                            val book = ReadBook.book ?: return@launch
                                            val chapter = withContext(IO) {
                                                appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
                                            } ?: return@launch
                                            if (isCurrent()) editTitle(chapter) { title ->
                                                if (ownsCurrentView()) chapterTitle = title
                                            }
                                        }
                                    }
                                }.padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(chapterTitle.orEmpty(), color = titleColor,
                                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(
                            onClick = {
                                if (headerGate.claimSave(isCurrent())) {
                                    save()
                                    dismiss()
                                }
                            },
                            modifier = Modifier.size(48.dp).semantics { contentDescription = saveLabel },
                        ) {
                            MenuIconView(MenuIcon.Painted(painterResource(R.drawable.ic_save)),
                                colors = MenuIconColors(titleColor, titleColor))
                        }
                        AppManagementMoreActionButton(
                            actionsProvider = {
                                if (!isCurrent()) emptyList() else listOf(
                                    AppManagementMenuAction(getString(R.string.reset)) {
                                        if (isCurrent()) viewModel.initContent(true) { content ->
                                            // The actual reset may complete during a view recreation.
                                            // Preserve its domain refresh, but never write old UI into a replacement owner.
                                            if (ownsCurrentView()) ownerBinding.contentView.setText(content)
                                            refreshCurrentChapter()
                                        }
                                    },
                                    AppManagementMenuAction(getString(R.string.copy_all)) {
                                        if (isCurrent()) requireContext().sendToClip(
                                            contentEditCopyAll(chapterTitle, ownerBinding.contentView.text)
                                        )
                                    },
                                )
                            },
                            palette = palette,
                            tint = titleColor,
                        )
                    }
                }
            }
        }
    }

    private fun editTitle(chapter: BookChapter, onTitleChanged: (String) -> Unit) {
        alert {
            setTitle(R.string.edit)
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater)
            alertBinding.editView.setText(chapter.title)
            setCustomView(alertBinding.root)
            okButton {
                chapter.title = alertBinding.editView.text.toString()
                lifecycleScope.launch {
                    withContext(IO) {
                        chapter.update()
                    }
                    onTitleChanged(chapter.getDisplayTitle())
                    refreshCurrentChapter()
                }
            }
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        save()
    }

    private fun save() {
        val content = binding.contentView.text?.toString() ?: return
        Coroutine.async {
            val book = ReadBook.book ?: return@async
            val chapter = appDb.bookChapterDao
                .getChapter(book.bookUrl, ReadBook.durChapterIndex)
                ?: return@async
            BookHelp.saveText(book, chapter, content)
            refreshCurrentChapter()
        }
    }

    private fun refreshCurrentChapter() {
        ReadBook.clearTextChapter()
        postEvent(EventBus.UP_CONFIG, arrayListOf(5))
    }

    class ContentEditViewModel(application: Application) : BaseViewModel(application) {
        val loadStateLiveData = MutableLiveData<Boolean>()
        var content: String? = null

        fun initContent(reset: Boolean = false, success: (String) -> Unit) {
            execute {
                val book = ReadBook.book ?: return@execute null
                val chapter = appDb.bookChapterDao
                    .getChapter(book.bookUrl, ReadBook.durChapterIndex)
                    ?: return@execute null
                if (reset) {
                    content = null
                    BookHelp.delContent(book, chapter)
                    if (!book.isLocal) ReadBook.bookSource?.let { bookSource ->
                        WebBook.getContentAwait(bookSource, book, chapter)
                    }
                }
                return@execute content ?: let {
                    val contentProcessor = ContentProcessor.get(book.name, book.origin)
                    val content = BookHelp.getContent(book, chapter) ?: return@let null
                    contentProcessor.getContent(book, chapter, content, includeTitle = false)
                        .toString()
                }
            }.onStart {
                loadStateLiveData.postValue(true)
            }.onSuccess {
                content = it
                success.invoke(it ?: "")
            }.onFinally {
                loadStateLiveData.postValue(false)
            }
        }

    }

}
