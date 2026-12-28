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
import androidx.lifecycle.Lifecycle
import androidx.viewbinding.ViewBinding
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.constant.PreferKey
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.config.AppConfig
import io.legado.app.help.character.CharacterVoicePresentation
import io.legado.app.help.character.localCharacterVoicePresentations
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.utils.getPrefBoolean
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.CharacterCastingBatch
import io.legado.app.help.readaloud.speech.SpeechRoute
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
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode
    private lateinit var roleBack: CharacterRoleBackOwner

    private lateinit var composeView: ComposeView
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this)
        SimpleViewBinding(composeView)
    }

    private var bookUrl: String = ""
    private var characterBookKey: String = ""
    // Only the legacy AI companion fallback supplies this exact saved-book
    // proof; other role-library callers retain their existing entry contract.
    private var requiredEntryBookKey: String? = null
    private var book: Book? = null
    private var characters by mutableStateOf<List<BookCharacter>>(emptyList())
    private var voiceInfo by mutableStateOf<Map<Long, CharacterVoicePresentation>>(emptyMap())
    private var chapterCounts by mutableStateOf<Map<Long, Int>>(emptyMap())
    private var loadGeneration = 0L

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        roleBack = CharacterRoleBackOwner(this, usePlatformRootBack)
        bookUrl = intent.getStringExtra(EXTRA_BOOK_URL)
            ?: ReadBook.book?.bookUrl
            ?: ""
        book = appDb.bookDao.getBook(bookUrl)
        requiredEntryBookKey = if (intent.hasExtra(EXTRA_REQUIRE_CANONICAL_BOOK_KEY))
            intent.getStringExtra(EXTRA_REQUIRE_CANONICAL_BOOK_KEY).orEmpty() else null
        if (requiredEntryBookKey?.let { it.isBlank() || book?.characterBookKey() != it } == true) {
            toastOnUi("对应书籍资料已变化，请从书架重新打开角色库")
            finish()
            return
        }
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            LegadoComposeTheme {
                CharacterManageScreen(
                    bookName = book?.name.orEmpty(),
                    characters = characters,
                    onBack = ::finish,
                    onAdd = { openEdit() },
                    onOpenCard = { openCard(it.id) },
                    onEdit = { openEdit(it) },
                    onDelete = ::delete,
                    onOpenRelations = ::openRelations,
                    onBatchCasting = { openKnowledge("CASTING") },
                    onImportKnowledge = { openKnowledge("ROLES") },
                    voiceInfo = voiceInfo,
                    chapterCounts = chapterCounts,
                    onOpenVoice = ::openVoicePicker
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
        if (isFinishing || isDestroyed) return
        val generation = ++loadGeneration
        if (bookUrl.isBlank()) {
            characters = emptyList()
            voiceInfo = emptyMap()
            chapterCounts = emptyMap()
            return
        }
        // Current chapter evidence is optional, never inferred from global role
        // grade. Snapshot the actual reader owner before the read-only IO work.
        val activeBook = ReadBook.book?.takeIf { it.bookUrl == bookUrl }
        val activeChapter = ReadBook.curTextChapter?.takeIf {
            activeBook != null && it.chapter.index == ReadBook.durChapterIndex
        }
        val pageMode = getPrefBoolean(PreferKey.readAloudByPage)
        val rolesEnabled = AppConfig.aiReadAloudRoleEnabled
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.IDENTITY_MIGRATION) {
            val data = withContext(IO) {
                val required = requiredEntryBookKey
                val scopedBook = if (required != null) {
                    appDb.bookDao.getBook(bookUrl)?.takeIf { it.characterBookKey() == required }
                        ?: return@withContext null
                } else book
                // A legacy companion can only navigate to a positively verified
                // current library; that navigation must not migrate role identities.
                val key = required ?: BookCharacterIdentityMigrator.migrate(scopedBook)
                val library = appDb.bookCharacterDao.characters(key)
                val counts = if (activeBook != null && activeChapter != null && rolesEnabled) {
                    runCatching {
                        val cues = activeChapter.buildReadAloudCues(pageMode).map { it.text }
                        AiReadAloudRoleService.buildCachedRoleState(activeBook, activeChapter, cues)
                            ?.previewSegments.orEmpty().filter {
                                it.matchedCharacter && it.characterId > 0L && it.roleType in setOf("character", "thought")
                            }.groupingBy { it.characterId }.eachCount()
                    }.getOrDefault(emptyMap())
                } else emptyMap()
                val defaultRoute = SpeechRoute.fromTtsEngineValue(scopedBook?.getTtsEngine() ?: AppConfig.ttsEngine)
                CharacterLibraryPresentation(key, library, localCharacterVoicePresentations(library, defaultRoute), counts)
            }
            if (generation != loadGeneration || isFinishing || isDestroyed) return@launch
            if (data == null) {
                toastOnUi("对应书籍资料已变化，请从书架重新打开角色库")
                finish()
                return@launch
            }
            characterBookKey = data.key
            characters = data.library
            voiceInfo = data.voices
            chapterCounts = if (ReadBook.book === activeBook && ReadBook.curTextChapter === activeChapter &&
                AppConfig.aiReadAloudRoleEnabled == rolesEnabled) data.counts else emptyMap()
        }
    }

    private data class CharacterLibraryPresentation(
        val key: String,
        val library: List<BookCharacter>,
        val voices: Map<Long, CharacterVoicePresentation>,
        val counts: Map<Long, Int>
    )

    private fun openCard(id: Long) {
        if (bookUrl.isBlank() || id <= 0L) {
            toastOnUi("当前角色不存在")
            return
        }
        startActivity<BookCharacterCardActivity> {
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
            putExtra(EXTRA_CHARACTER_ID, id)
            characters.firstOrNull { it.id == id }?.entityUuid?.takeIf { BookCharacter.validEntityUuid(it) }
                ?.let { putExtra(EXTRA_CHARACTER_UUID, it) }
        }
    }

    private var quickPickerOpening = false

    /** The visible row is not an identity authority. Resolve its exact
     * canonical owner again before opening the existing one-shot picker. */
    private fun openVoicePicker(row: BookCharacter) {
        val expectedBook = bookUrl
        val expectedKey = characterBookKey
        val generation = loadGeneration
        val expectedId = row.id
        val expectedUuid = row.entityUuid
        if (quickPickerOpening) return
        if (expectedBook.isBlank() || expectedKey.isBlank() || expectedId <= 0L ||
            row.bookUrl != expectedKey || !BookCharacter.validEntityUuid(expectedUuid)) {
            toastOnUi("角色资料已变化，请刷新后重试")
            return
        }
        quickPickerOpening = true
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.QUICK_PICKER_PENDING) {
            try {
                val fresh = withContext(IO) { appDb.bookCharacterDao.getCharacter(expectedId) }
                if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                if (generation != loadGeneration || bookUrl != expectedBook || characterBookKey != expectedKey ||
                    fresh == null || fresh.bookUrl != expectedKey || fresh.entityUuid != expectedUuid) {
                    toastOnUi("角色资料已变化，请刷新后重试")
                    return@launch
                }
                startActivity<BookCharacterCardActivity> {
                    putExtra(EXTRA_BOOK_URL, expectedBook)
                    putExtra(EXTRA_CHARACTER_BOOK_KEY, expectedKey)
                    putExtra(EXTRA_CHARACTER_ID, expectedId)
                    putExtra(EXTRA_CHARACTER_UUID, expectedUuid)
                    putExtra(BookCharacterCardActivity.EXTRA_OPEN_VOICE_PICKER, true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toastOnUi("无法打开角色配音，请重试")
            } finally {
                quickPickerOpening = false
            }
        }
    }

    private fun openEdit(item: BookCharacter? = null) {
        if (bookUrl.isBlank()) {
            toastOnUi("当前书籍不存在")
            return
        }
        // Use the exact displayed row's UUID, not a fresh lookup by a
        // potentially reused numeric id. The edit page revalidates it.
        if (item != null && (item.id <= 0L || item.bookUrl != characterBookKey ||
                !BookCharacter.validEntityUuid(item.entityUuid))) {
            toastOnUi("角色资料已变化，请刷新后重试")
            return
        }
        startActivity<BookCharacterEditActivity> {
            putExtra(EXTRA_BOOK_URL, bookUrl)
            putExtra(EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
            if (item != null) {
                putExtra(EXTRA_CHARACTER_ID, item.id)
                putExtra(EXTRA_CHARACTER_UUID, item.entityUuid)
            }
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
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.CASTING) {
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
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.CASTING) {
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
                roleBack.launch(lifecycleScope, CharacterRoleBackReason.DELETE) {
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
        const val EXTRA_CHARACTER_UUID = "characterUuid"
        const val EXTRA_REQUIRE_CANONICAL_BOOK_KEY = "requireCanonicalRoleBookKey"
    }
}
