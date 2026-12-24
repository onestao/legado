package io.legado.app.ui.book.character

import io.legado.app.ui.widget.compose.LegadoComposeTheme
import android.app.Activity
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.CharacterCastingBatch
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.character.compose.CharacterManageScreen
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookCharacterManageActivity : BaseActivity<ViewBinding>(
    fullScreen = false,
    imageBg = false
) {

    private lateinit var composeView: ComposeView
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this)
        SimpleViewBinding(composeView)
    }

    private var bookUrl: String = ""
    private var characterBookKey: String = ""
    private var book: Book? = null
    private var characters by mutableStateOf<List<BookCharacter>>(emptyList())

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        bookUrl = intent.getStringExtra(EXTRA_BOOK_URL)
            ?: ReadBook.book?.bookUrl
            ?: ""
        book = appDb.bookDao.getBook(bookUrl)
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            LegadoComposeTheme {
                CharacterManageScreen(
                    bookName = book?.name.orEmpty(),
                    characters = characters,
                    onBack = ::finish,
                    onAdd = { openEdit() },
                    onOpenCard = { openCard(it.id) },
                    onEdit = { openEdit(it.id) },
                    onDelete = ::delete,
                    onOpenRelations = ::openRelations,
                    onBatchCasting = { openKnowledge("CASTING") },
                    onImportKnowledge = { openKnowledge("ROLES") }
                )
            }
        }
        load()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        if (bookUrl.isBlank()) {
            characters = emptyList()
            return
        }
        lifecycleScope.launch {
            val data = withContext(IO) {
                val key = BookCharacterIdentityMigrator.migrate(book)
                key to appDb.bookCharacterDao.characters(key)
            }
            characterBookKey = data.first
            characters = data.second
        }
    }

    private fun openCard(id: Long) {
        if (bookUrl.isBlank() || id <= 0L) {
            toastOnUi("当前角色不存在")
            return
        }
        startActivity<BookCharacterCardActivity> {
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
            putExtra(EXTRA_CHARACTER_ID, id)
        }
    }

    private fun openEdit(id: Long = 0L) {
        if (bookUrl.isBlank()) {
            toastOnUi("当前书籍不存在")
            return
        }
        startActivity<BookCharacterEditActivity> {
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
            if (id > 0) putExtra(EXTRA_CHARACTER_ID, id)
        }
    }

    private fun openRelations() {
        if (bookUrl.isBlank()) return
        startActivity<BookCharacterRelationActivity> {
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
        }
    }

    private fun openKnowledge(mode: String) {
        if (bookUrl.isBlank()) return
        startActivity<KnowledgeImportActivity> {
            putExtra(KnowledgeImportActivity.EXTRA_MODE, mode)
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
        }
    }

    private var castingBusy = false

    private fun previewBatchCasting() {
        val key = characterBookKey
        if (castingBusy || key.isBlank()) return
        castingBusy = true
        lifecycleScope.launch {
            try {
                val plan = withContext(IO) { CharacterCastingBatch.execute(key).plan }
                if (isFinishing || isDestroyed || key != characterBookKey) return@launch
                val summary = buildString {
                    append("可分配 ${plan.entries.size} 人，保留已有配音 ${plan.preserved} 人，")
                    append("没有合适音色 ${plan.unmatched} 人。")
                    if (plan.remaining > 0) append("\n另有 ${plan.remaining} 人留在下一批。")
                    plan.entries.take(12).forEach { entry ->
                        val label = entry.route.speakerName.ifBlank { entry.route.toneID }
                        append("\n${entry.character.displayName()} → $label")
                    }
                    if (plan.entries.size > 12) append("\n…（仅展示前 12 条）")
                }
                if (plan.entries.isEmpty()) {
                    toastOnUi(summary)
                } else {
                    alert("预览批量配音") {
                        setMessage(summary)
                        yesButton { applyBatchCasting(key, plan.token) }
                        noButton()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toastOnUi("无法生成配音预览，没有修改角色")
            } finally {
                castingBusy = false
            }
        }
    }

    private fun applyBatchCasting(key: String, token: String) {
        if (castingBusy || key != characterBookKey) return
        castingBusy = true
        lifecycleScope.launch {
            try {
                val result = withContext(IO) { CharacterCastingBatch.execute(key, previewToken = token) }
                if (!result.applied) {
                    toastOnUi("配音候选已变化，请重新预览；没有修改角色")
                    return@launch
                }
                toastOnUi("已给 ${result.plan.entries.size} 个未配音角色分配音色")
                setResult(Activity.RESULT_OK)
                load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toastOnUi("批量配音失败，请刷新角色列表确认结果")
            } finally {
                castingBusy = false
            }
        }
    }

    private fun delete(character: BookCharacter) {
        alert("删除角色") {
            setMessage("确定删除「${character.displayName()}」？相关关系也会删除。")
            yesButton {
                lifecycleScope.launch {
                    withContext(IO) {
                        appDb.bookCharacterDao.deleteCharacterWithRelations(character)
                    }
                    ReadAloudConfigChangeNotifier.notifySpeech()
                    load()
                    setResult(Activity.RESULT_OK)
                }
            }
            noButton()
        }
    }

    companion object {
        const val EXTRA_BOOK_URL = "bookUrl"
        const val EXTRA_CHARACTER_BOOK_KEY = "characterBookKey"
        const val EXTRA_CHARACTER_ID = "characterId"
    }
}
