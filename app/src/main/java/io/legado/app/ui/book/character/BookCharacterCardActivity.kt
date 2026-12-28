package io.legado.app.ui.book.character

import io.legado.app.help.readaloud.speech.SpeechSelection
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.character.CharacterVoicePresentation
import io.legado.app.help.character.localCharacterVoicePresentations
import io.legado.app.help.config.AppConfig
import io.legado.app.help.book.characterBookKey
import kotlinx.coroutines.CancellationException

import io.legado.app.ui.widget.compose.LegadoComposeTheme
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
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.ui.book.character.compose.CharacterCardScreen
import io.legado.app.ui.book.character.compose.CharacterSpeechEngineUi
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookCharacterCardActivity : BaseActivity<ViewBinding>(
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
    private var characterId: Long = 0L
    private var characterUuid: String = ""
    private var pendingVoicePicker = false
    private var pendingPickerLease: CharacterRoleBackState.Lease? = null
    private val visiblePickerLeases = mutableMapOf<Any, CharacterRoleBackState.Lease>()
    private var voicePickerRequested by mutableStateOf(false)
    private var character by mutableStateOf<BookCharacter?>(null)
    private var bookName by mutableStateOf("")
    private var readOnlyMissingBook by mutableStateOf(false)
    private var voiceWriteInProgress by mutableStateOf(false)
    private var voiceInfo by mutableStateOf<CharacterVoicePresentation?>(null)
    private var loadGeneration = 0L
    private var speechEngines by mutableStateOf<List<CharacterSpeechEngineUi>>(emptyList())
    private var allCatalogSpeechEngines by mutableStateOf<List<CharacterSpeechEngineUi>>(emptyList())

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        roleBack = CharacterRoleBackOwner(this, usePlatformRootBack)
        bookUrl = intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL).orEmpty()
        characterBookKey = intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY).orEmpty()
        characterId = intent.getLongExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, 0L)
        characterUuid = intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID).orEmpty()
        // Explicit quick action only; never re-open or audition automatically on recreation.
        pendingVoicePicker = savedInstanceState == null && BookCharacter.validEntityUuid(characterUuid) &&
            characterBookKey.isNotBlank() && bookUrl.isNotBlank() &&
            intent.getBooleanExtra(EXTRA_OPEN_VOICE_PICKER, false)
        if (pendingVoicePicker) pendingPickerLease = roleBack.begin(CharacterRoleBackReason.QUICK_PICKER_PENDING)
        intent.removeExtra(EXTRA_OPEN_VOICE_PICKER)
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            LegadoComposeTheme {
                CharacterCardScreen(
                    character = character,
                    onBack = ::finish,
                    onEdit = ::openEdit,
                    speechEngines = speechEngines,
                    allCatalogSpeechEngines = allCatalogSpeechEngines,
                    onSpeechRouteChange = ::updateSpeechRoute,
                    openVoicePickerRequested = voicePickerRequested,
                    onVoicePickerRequestConsumed = {
                        voicePickerRequested = false
                        // Compose acquires the real picker visibility lease first.
                        roleBack.end(pendingPickerLease)
                        pendingPickerLease = null
                    },
                    onVoicePickerVisibilityChanged = ::onVoicePickerVisibilityChanged,
                    voiceInfo = voiceInfo,
                    bookName = bookName,
                    voiceWriteInProgress = voiceWriteInProgress,
                    readOnlyMissingBook = readOnlyMissingBook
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
        val generation = ++loadGeneration
        if (characterId <= 0L) {
            abandonPendingVoicePicker()
            toastOnUi("角色不存在")
            finish()
            return
        }
        lifecycleScope.launch {
            val data = withContext(IO) {
                val book = appDb.bookDao.getBook(bookUrl)
                val item = appDb.bookCharacterDao.getCharacter(characterId)
                val access = resolveCharacterCardAccess(item, bookUrl, characterBookKey,
                    characterId, characterUuid, book?.characterBookKey())
                if (access != CharacterCardAccess.WRITABLE) {
                    // Never resolve a catalog, default voice or mutation route for
                    // the read-only missing-book presentation.
                    return@withContext CardPresentation(
                        item.takeIf { access == CharacterCardAccess.READ_ONLY_MISSING_BOOK },
                        emptyList(), emptyList(), null, "", access)
                }
                val savedBook = checkNotNull(book)
                val httpAll = appDb.httpTTSDao.all
                val selectable = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = false, includeDisabledPlugins = false)
                    .map { CharacterSpeechEngineUi(it) }
                val catalogAll = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = true, includeDisabledPlugins = true)
                    .map { CharacterSpeechEngineUi(it) }
                val defaultRoute = SpeechRoute.fromTtsEngineValue(
                    savedBook.getTtsEngine() ?: AppConfig.ttsEngine)
                val voice = item?.takeIf { it.bookUrl == characterBookKey }?.let {
                    localCharacterVoicePresentations(listOf(it), defaultRoute)[it.id]
                }
                CardPresentation(item, selectable, catalogAll, voice, savedBook.name, access)
            }
            if (generation != loadGeneration || isFinishing || isDestroyed) return@launch
            val item = data.character
            if (item == null || data.access == CharacterCardAccess.DENIED || item.id != characterId ||
                (characterBookKey.isNotBlank() && item.bookUrl != characterBookKey) ||
                (characterUuid.isNotBlank() && item.entityUuid != characterUuid)) {
                abandonPendingVoicePicker()
                toastOnUi("角色不存在")
                finish()
                return@launch
            }
            readOnlyMissingBook = data.access == CharacterCardAccess.READ_ONLY_MISSING_BOOK
            character = item
            bookName = data.bookName
            speechEngines = data.selectable
            allCatalogSpeechEngines = data.catalog
            voiceInfo = data.voice
            if (readOnlyMissingBook) {
                abandonPendingVoicePicker()
            } else if (pendingVoicePicker) {
                pendingVoicePicker = false
                voicePickerRequested = true
            }
        }
    }

    private data class CardPresentation(
        val character: BookCharacter?,
        val selectable: List<CharacterSpeechEngineUi>,
        val catalog: List<CharacterSpeechEngineUi>,
        val voice: CharacterVoicePresentation?,
        val bookName: String,
        val access: CharacterCardAccess
    )

    private fun abandonPendingVoicePicker() {
        pendingVoicePicker = false
        voicePickerRequested = false
        roleBack.end(pendingPickerLease)
        pendingPickerLease = null
    }

    private fun onVoicePickerVisibilityChanged(owner: Any, visible: Boolean) {
        if (visible) {
            if (readOnlyMissingBook) return
            if (owner !in visiblePickerLeases) {
                visiblePickerLeases[owner] = roleBack.begin(CharacterRoleBackReason.PICKER_VISIBLE)
            }
        } else {
            // A disposed older composition cannot release a newer picker.
            roleBack.end(visiblePickerLeases.remove(owner))
        }
    }

    private fun updateSpeechRoute(target: CharacterVoiceWriteTarget, routeJson: String) {
        if (readOnlyMissingBook || voiceWriteInProgress || isFinishing || isDestroyed) return
        if (bookUrl.isBlank() || !target.matchesScope(characterBookKey, characterId, characterUuid)) {
            toastOnUi("角色资料已变化，请刷新后重试")
            load()
            return
        }
        voiceWriteInProgress = true
        val expected = target.expectedRow()
        val updated = target.proposedRow(routeJson, System.currentTimeMillis())
        ++loadGeneration // an older load must not restore a preselection voice label
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.SPEECH_WRITE) {
            try {
                // Never re-read the current displayed character at confirmation.
                // The existing transaction checks every field of the opening row.
                withContext(IO) {
                    // Check the actual saved book, not just matching intent and role keys.
                    requireCurrentBookScope(expected)
                    val guard = if (routeJson.isBlank()) ({}) else prepareExplicitCharacterRoute(applicationContext, routeJson)
                    SpeechSelection.commitCharacterReference(expected, updated) {
                        // The CAS transaction is already active. Recheck book identity
                        // and captured catalog proof before the one role update.
                        requireCurrentBookScope(expected)
                        guard()
                        appDb.bookCharacterDao.updateCharacter(updated)
                    }
                }
                ReadAloudConfigChangeNotifier.notifySpeech()
                character = updated
                voiceInfo = null
                load()
                toastOnUi("已更新角色配音")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastOnUi(e.localizedMessage ?: "未能保存角色配音，请重新选择")
                load()
            } finally {
                voiceWriteInProgress = false
            }
        }
    }

    private fun requireCurrentBookScope(expected: BookCharacter) {
        requireCurrentExplicitRoleBookScope(bookUrl, characterBookKey, expected.bookUrl)
    }

    companion object {
        const val EXTRA_OPEN_VOICE_PICKER = "openCharacterVoicePicker"
    }

    private fun openEdit() {
        if (readOnlyMissingBook) return
        val item = character ?: return
        if (item.id <= 0L || !BookCharacter.validEntityUuid(item.entityUuid)) {
            toastOnUi("角色资料已变化，请刷新后重试")
            return
        }
        startActivity<BookCharacterEditActivity> {
            putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, bookUrl.ifBlank { item.bookUrl })
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, characterBookKey.ifBlank { item.bookUrl })
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, item.id)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID, item.entityUuid)
        }
    }
}
