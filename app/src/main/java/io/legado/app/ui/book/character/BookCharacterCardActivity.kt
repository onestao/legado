package io.legado.app.ui.book.character

import io.legado.app.help.readaloud.speech.SpeechSelection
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
                    onVoicePickerVisibilityChanged = ::onVoicePickerVisibilityChanged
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
        if (characterId <= 0L) {
            toastOnUi("角色不存在")
            finish()
            return
        }
        lifecycleScope.launch {
            val data = withContext(IO) {
                val httpAll = appDb.httpTTSDao.all
                val selectable = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = false, includeDisabledPlugins = false)
                    .map { CharacterSpeechEngineUi(it) }
                val catalogAll = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = true, includeDisabledPlugins = true)
                    .map { CharacterSpeechEngineUi(it) }
                Triple(appDb.bookCharacterDao.getCharacter(characterId), selectable, catalogAll)
            }
            val item = data.first
            if (item == null || (characterUuid.isNotBlank() &&
                (item.entityUuid != characterUuid || item.bookUrl != characterBookKey))) {
                toastOnUi("角色不存在")
                finish()
                return@launch
            }
            character = item
            speechEngines = data.second
            allCatalogSpeechEngines = data.third
            if (pendingVoicePicker) {
                pendingVoicePicker = false
                voicePickerRequested = true
            }
        }
    }

    private fun onVoicePickerVisibilityChanged(owner: Any, visible: Boolean) {
        if (visible) {
            if (owner !in visiblePickerLeases) {
                visiblePickerLeases[owner] = roleBack.begin(CharacterRoleBackReason.PICKER_VISIBLE)
            }
        } else {
            // A disposed older composition cannot release a newer picker.
            roleBack.end(visiblePickerLeases.remove(owner))
        }
    }

    private fun updateSpeechRoute(routeJson: String) {
        val item = character ?: return
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.SPEECH_WRITE) {
            val updated = item.withManualVoiceRoute(routeJson).copy(
                updatedAt = System.currentTimeMillis()
            )
            try {
                withContext(IO) {
                    SpeechSelection.commitCharacterReference(item, updated) {
                        appDb.bookCharacterDao.updateCharacter(updated)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastOnUi(e.localizedMessage ?: "未能保存角色配音，请重新选择")
                return@launch
            }
            ReadAloudConfigChangeNotifier.notifySpeech()
            character = updated
            toastOnUi("已更新角色配音")
        }
    }

    companion object {
        const val EXTRA_OPEN_VOICE_PICKER = "openCharacterVoicePicker"
    }

    private fun openEdit() {
        val item = character ?: return
        startActivity<BookCharacterEditActivity> {
            putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, bookUrl.ifBlank { item.bookUrl })
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, characterBookKey.ifBlank { item.bookUrl })
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, item.id)
        }
    }
}
