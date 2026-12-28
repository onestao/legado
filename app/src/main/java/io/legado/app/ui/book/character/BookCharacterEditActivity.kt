package io.legado.app.ui.book.character

import io.legado.app.help.readaloud.speech.SpeechSelection
import kotlinx.coroutines.CancellationException

import io.legado.app.ui.widget.compose.LegadoComposeTheme
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Looper
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiGeneratedImage
import io.legado.app.data.entities.AiImageGroup
import io.legado.app.data.entities.BookCharacter
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.ItemAiGeneratedImageBinding
import io.legado.app.help.ai.AiImageGalleryManager
import io.legado.app.help.ai.AiImageGalleryManager.GalleryFilter
import io.legado.app.help.ai.AiImageService
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.config.AppConfig
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.applyUiLabelStyle
import io.legado.app.lib.theme.applyUiSectionTitleStyle
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.themeMutedColorOrDefault
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.book.character.compose.CharacterEditDraft
import io.legado.app.ui.book.character.compose.CharacterEditScreen
import io.legado.app.ui.book.character.compose.CharacterSpeechEngineUi
import io.legado.app.ui.book.character.compose.toDraft
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.externalFiles
import io.legado.app.utils.inputStream
import io.legado.app.utils.readUri
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream

class BookCharacterEditActivity : BaseActivity<ViewBinding>(
    fullScreen = false,
    imageBg = false
) {

    // Native predictive exit is only released for a genuinely quiet outer form.
    // The separate picker/dialog owns its own Back window.
    override val usePlatformRootBack get() = !AppConfig.isEInkMode
    private lateinit var composeView: ComposeView
    private var editPhase by mutableStateOf(CharacterEditPhase.LOADING)
    private var openingDraft: CharacterEditDraft? = null
    private var discardPrompt by mutableStateOf<CharacterEditDraft?>(null)
    private var editBackResumed = false
    private var editBackCallback: OnBackPressedCallback? = null
    private val editBackLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { updateEditBackOwnership() }
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this)
        SimpleViewBinding(composeView)
    }

    private var bookUrl: String = ""
    private var characterBookKey: String = ""
    private var characterId: Long = 0L
    private lateinit var entryIdentity: CharacterEditEntryIdentity
    private var character = BookCharacter()
    private var draft by mutableStateOf(CharacterEditDraft())
    private var bookName by mutableStateOf("")
    private var speechEngines by mutableStateOf<List<CharacterSpeechEngineUi>>(emptyList())
    private var allCatalogSpeechEngines by mutableStateOf<List<CharacterSpeechEngineUi>>(emptyList())
    private val waitDialog by lazy { WaitDialog(this) }

    private val selectAvatar = registerForActivityResult(HandleFileContract()) { result ->
        if (canEditDraft()) result.uri?.let(::copyAvatar)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        bookUrl = intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL).orEmpty()
        characterBookKey = intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY).orEmpty()
        characterId = if (intent.hasExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID))
            intent.getLongExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, Long.MIN_VALUE) else 0L
        entryIdentity = CharacterEditEntryIdentity(characterId,
            intent.hasExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID),
            intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID))
        installEditBackOwnership()
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            LegadoComposeTheme {
                CharacterEditScreen(
                    title = if (characterId > 0L) "编辑角色" else "添加角色",
                    draft = draft,
                    speechEngines = speechEngines,
                    allCatalogSpeechEngines = allCatalogSpeechEngines,
                    bookName = bookName,
                    onDraftChange = ::updateDraft,
                    onBack = ::requestEditBack,
                    onSave = ::save,
                    onPickLocalAvatar = {
                        if (canEditDraft()) selectAvatar.launch {
                            mode = HandleFileContract.IMAGE
                        }
                    },
                    onPickOnlineAvatar = { if (canEditDraft()) showOnlineAvatarDialog() },
                    onPickGalleryAvatar = { if (canEditDraft()) showGalleryAvatarSelector() },
                    onRegenerateAvatar = { if (canEditDraft()) showRegenerateAvatarDialog() },
                    onClearAvatar = { updateDraft(draft.copy(avatar = "")) },
                    editUnavailableText = when (editPhase) {
                        CharacterEditPhase.LOADING -> "正在加载角色资料…"
                        CharacterEditPhase.SAVING -> "正在保存角色修改…"
                        CharacterEditPhase.LOAD_FAILED -> "角色或书籍资料不可用，请返回后重试"
                        CharacterEditPhase.READY -> null
                    },
                    discardPromptVisible = discardPrompt != null,
                    onCancelDiscard = ::cancelDiscard,
                    onConfirmDiscard = ::confirmDiscard
                )
            }
        }
        load()
    }

    override fun onResume() {
        super.onResume()
        if (editPhase == CharacterEditPhase.READY) refreshSpeechEngines()
    }

    override fun onPostResume() {
        super.onPostResume()
        editBackResumed = true
        updateEditBackOwnership()
    }

    override fun onPause() {
        editBackResumed = false
        updateEditBackOwnership()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateEditBackOwnership()
    }

    override fun onDestroy() {
        editBackCallback?.remove()
        editBackCallback = null
        if (::composeView.isInitialized && composeView.viewTreeObserver.isAlive) {
            composeView.viewTreeObserver.removeOnGlobalLayoutListener(editBackLayoutListener)
        }
        super.onDestroy()
    }

    private fun editBackState() = CharacterEditBackState(
        phase = editPhase,
        dirty = characterEditDraftChanged(openingDraft, draft),
        modal = discardPrompt != null,
        imeVisible = if (::composeView.isInitialized)
            ViewCompat.getRootWindowInsets(composeView)?.isVisible(WindowInsetsCompat.Type.ime()) else null,
        windowReady = editBackResumed && hasWindowFocus() && !isFinishing && !isDestroyed,
        inTaskParent = !isTaskRoot,
        nativePlatform = usePlatformRootBack && Build.VERSION.SDK_INT >= 34
    )

    private fun installEditBackOwnership() {
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = requestEditBack()
        }
        editBackCallback = callback
        // Register before Compose, once, retaining the older/eInk terminal
        // policy but adding the same draft guard. No mutation on progress.
        onBackPressedDispatcher.addCallback(callback)
        composeView.viewTreeObserver.addOnGlobalLayoutListener(editBackLayoutListener)
        updateEditBackOwnership()
    }

    private fun updateEditBackOwnership() {
        editBackCallback?.isEnabled = !editBackState().allowsPlatformExit()
    }

    private fun canEditDraft(): Boolean = characterEditAllowsMutation(
        editPhase, discardPrompt != null, !isFinishing && !isDestroyed
    )

    private fun updateDraft(value: CharacterEditDraft) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { updateDraft(value) }
            return
        }
        if (!canEditDraft()) return
        draft = value
        updateEditBackOwnership()
    }

    // Avatar results may arrive asynchronously after a form field changed.
    // Merge only the returned avatar into the still-live draft on Main.
    private fun updateAvatar(value: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { updateAvatar(value) }
            return
        }
        if (editPhase != CharacterEditPhase.READY || isFinishing || isDestroyed) return
        draft = draft.copy(avatar = value)
        updateEditBackOwnership()
    }

    private fun requestEditBack() {
        when (editBackState().terminalAction()) {
            CharacterEditBackAction.IGNORE, CharacterEditBackAction.WAIT -> Unit
            CharacterEditBackAction.HIDE_IME ->
                ViewCompat.getWindowInsetsController(composeView)?.hide(WindowInsetsCompat.Type.ime())
            CharacterEditBackAction.CONFIRM_DISCARD -> {
                discardPrompt = draft
                updateEditBackOwnership()
            }
            CharacterEditBackAction.EXIT -> finish()
        }
    }

    private fun cancelDiscard() {
        discardPrompt = null
        updateEditBackOwnership()
    }

    private fun confirmDiscard() {
        val confirmed = characterEditMayDiscard(openingDraft, draft, discardPrompt, editPhase)
        cancelDiscard()
        if (confirmed && !isFinishing && !isDestroyed) finish()
    }

    private fun refreshSpeechEngines() {
        lifecycleScope.launch {
            val (selectable, catalogAll) = withContext(IO) {
                val httpAll = appDb.httpTTSDao.all
                val sel = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = false, includeDisabledPlugins = false)
                    .map { CharacterSpeechEngineUi(it) }
                val all = SpeechVoiceCatalogRepository
                    .allGroups(applicationContext, httpAll, includeArchived = true, includeDisabledPlugins = true)
                    .map { CharacterSpeechEngineUi(it) }
                sel to all
            }
            speechEngines = selectable
            allCatalogSpeechEngines = catalogAll
        }
    }

    private fun load() {
        lifecycleScope.launch {
            try {
                val requestedBookUrl = bookUrl
                val requestedKey = characterBookKey
                val identity = entryIdentity
                val loaded = withContext(IO) {
                    check(identity.validRequest())
                    val book = checkNotNull(appDb.bookDao.getBook(requestedBookUrl))
                    val existing = if (identity.requestedId > 0L)
                        checkNotNull(appDb.bookCharacterDao.getCharacter(identity.requestedId)) else null
                    check(identity.matches(existing?.id, existing?.entityUuid))
                    // The role library has already migrated its own data.
                    // A legacy new-role entry can derive the exact saved
                    // book key read-only; loading never writes role records.
                    val key = requestedKey.ifBlank { book.characterBookKey() }
                    check(key.isNotBlank() && book.characterBookKey() == key)
                    val row = existing?.also {
                        check(it.bookUrl == key)
                    } ?: BookCharacter(bookUrl = key)
                    val httpAll = appDb.httpTTSDao.all
                    val sel = SpeechVoiceCatalogRepository
                        .allGroups(applicationContext, httpAll, includeArchived = false, includeDisabledPlugins = false)
                        .map { CharacterSpeechEngineUi(it) }
                    val all = SpeechVoiceCatalogRepository
                        .allGroups(applicationContext, httpAll, includeArchived = true, includeDisabledPlugins = true)
                        .map { CharacterSpeechEngineUi(it) }
                    LoadedCharacterEdit(book.name, key, row, sel, all)
                }
                if (isFinishing || isDestroyed || editPhase != CharacterEditPhase.LOADING) return@launch
                bookName = loaded.bookName
                characterBookKey = loaded.bookKey
                character = loaded.row
                speechEngines = loaded.selectable
                allCatalogSpeechEngines = loaded.allCatalog
                val freshDraft = character.toDraft()
                draft = freshDraft
                openingDraft = freshDraft
                editPhase = CharacterEditPhase.READY
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) editPhase = CharacterEditPhase.LOAD_FAILED
            } finally {
                updateEditBackOwnership()
            }
        }
    }

    private data class LoadedCharacterEdit(
        val bookName: String,
        val bookKey: String,
        val row: BookCharacter,
        val selectable: List<CharacterSpeechEngineUi>,
        val allCatalog: List<CharacterSpeechEngineUi>
    )

    private fun save() {
        if (!canEditDraft()) return
        val original = character.copy()
        val draftAtSave = draft
        val bookUrlAtSave = bookUrl
        val bookKeyAtSave = characterBookKey
        val identityAtSave = entryIdentity
        val name = draftAtSave.name.trim()
        if (bookKeyAtSave.isBlank()) {
            toastOnUi("当前书籍不存在")
            return
        }
        if (name.isBlank()) {
            toastOnUi("角色名称不能为空")
            return
        }
        editPhase = CharacterEditPhase.SAVING
        updateEditBackOwnership()
        lifecycleScope.launch {
            var committed = false
            try {
                committed = saveDraft(original, draftAtSave, bookUrlAtSave, bookKeyAtSave, identityAtSave, name)
                if (committed && !isFinishing && !isDestroyed) {
                    // A successful DB write must never reopen the save gate
                    // if post-commit playback notification fails.
                    runCatching { ReadAloudConfigChangeNotifier.notifySpeech() }
                        .onFailure { toastOnUi("角色已保存，朗读设置将在下次刷新") }
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!committed && !isFinishing && !isDestroyed) toastOnUi("未能保存角色资料，请重试")
            } finally {
                if (!committed && !isFinishing && !isDestroyed) editPhase = CharacterEditPhase.READY
                updateEditBackOwnership()
            }
        }
    }

    private suspend fun saveDraft(
        original: BookCharacter,
        draftAtSave: CharacterEditDraft,
        bookUrlAtSave: String,
        bookKeyAtSave: String,
        identityAtSave: CharacterEditEntryIdentity,
        name: String
    ): Boolean {
        val now = System.currentTimeMillis()
        var failure = "已存在同名角色"
        val result = withContext(IO) {
            requireCurrentExplicitRoleBookScope(bookUrlAtSave, bookKeyAtSave, original.bookUrl)
            // Recheck the caller-held identity against both the immutable
            // opening row and the fresh persisted row before the existing CAS.
            // For a new role there must never be an expected UUID extra.
            check(original.id == identityAtSave.requestedId)
            if (original.id == 0L) check(original.entityUuid.isBlank())
            val opening = original.takeIf { it.id > 0L }
            check(identityAtSave.matches(opening?.id, opening?.entityUuid))
            val fresh = if (identityAtSave.requestedId > 0L)
                appDb.bookCharacterDao.getCharacter(identityAtSave.requestedId) else null
            check(identityAtSave.matches(fresh?.id, fresh?.entityUuid))
            if (fresh != null) check(fresh.bookUrl == bookKeyAtSave)
            val duplicated = appDb.bookCharacterDao.getCharacter(bookKeyAtSave, name)
                ?.takeIf { it.id != original.id }
            if (duplicated != null) {
                return@withContext false
            }
            val saving = (if (draftAtSave.voiceSelectionChanged) original.withManualVoiceRoute(draftAtSave.speechRouteJson) else original).copy(
                bookUrl = bookKeyAtSave,
                name = name,
                avatar = draftAtSave.avatar.trim(),
                gender = BookCharacter.normalizeGender(draftAtSave.gender),
                roleLevel = draftAtSave.roleLevel.coerceIn(
                    BookCharacter.ROLE_NORMAL,
                    BookCharacter.ROLE_MAIN
                ),
                roleLevelSource = if (draftAtSave.roleLevelSelected) BookCharacter.ROLE_LEVEL_SOURCE_MANUAL else original.roleLevelSource,
                identity = draftAtSave.identity.trim(),
                skills = draftAtSave.skills.trim(),
                attributes = BookCharacterProfileMeta.mergeAgeIntoAttributes(
                    draftAtSave.age,
                    draftAtSave.attributes
                ),
                appearance = draftAtSave.appearance.trim(),
                personality = draftAtSave.personality.trim(),
                biography = draftAtSave.biography.trim(),
                sortOrder = original.sortOrder.takeIf { it > 0 }
                    ?: ((appDb.bookCharacterDao.maxCharacterOrder(bookKeyAtSave) ?: -1) + 1),
                createdAt = original.createdAt.takeIf { it > 0 } ?: now,
                updatedAt = now
            )
            try {
                // The outer edit form owns its own draft. A changed
                // explicit voice needs the same local catalog/availability
                // proof as the direct role card; unchanged historical
                // references and explicit default resets keep old behavior.
                val explicitVoiceGuard = if (draftAtSave.voiceSelectionChanged &&
                    saving.speechRouteJson.isNotBlank()) {
                    check(original.id <= 0L || original.bookUrl == bookKeyAtSave) {
                        "角色资料已变化，请重新打开角色"
                    }
                    requireCurrentExplicitRoleBookScope(bookUrlAtSave, bookKeyAtSave, saving.bookUrl)
                    prepareExplicitCharacterRoute(applicationContext, saving.speechRouteJson)
                } else null
                SpeechSelection.commitCharacterReference(original.takeIf { it.id > 0 }, saving) {
                    // All outer writes must retain the same actual saved
                    // book scope. Keep full-row CAS and explicit-route guard.
                    requireCurrentExplicitRoleBookScope(bookUrlAtSave, bookKeyAtSave, saving.bookUrl)
                    explicitVoiceGuard?.invoke()
                    if (saving.id > 0) appDb.bookCharacterDao.updateCharacter(saving)
                    else appDb.bookCharacterDao.insertCharacter(saving)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                false
            } catch (e: Exception) {
                failure = e.localizedMessage ?: "未能保存角色配音，请重新选择"
                false
            }
        }
        if (!result && !isFinishing && !isDestroyed) toastOnUi(failure)
        return result
    }

    private fun showOnlineAvatarDialog() {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
            editView.hint = "输入在线图片链接"
            editView.setText(draft.avatar.takeIf { it.startsWith("http", ignoreCase = true) }.orEmpty())
        }
        alert("在线头像") {
            customView { dialogBinding.root }
            okButton {
                val value = dialogBinding.editView.text?.toString()?.trim().orEmpty()
                if (value.isNotBlank()) {
                    updateAvatar(value)
                }
            }
            cancelButton()
        }
    }

    private fun showGalleryAvatarSelector() {
        lifecycleScope.launch {
            val data = withContext(IO) {
                AiImageGalleryManager.listGroups() to AiImageGalleryManager.listImages(GalleryFilter.ALL)
            }
            val groups = data.first
            val images = data.second
            showGalleryAvatarPicker(groups, images)
        }
    }

    private fun showGalleryAvatarPicker(groups: List<AiImageGroup>, images: List<AiGeneratedImage>) {
        if (images.isEmpty()) {
            toastOnUi("AI 图库暂无图片")
            return
        }
        var currentGroupId: String? = null
        var query = ""
        var dialog: AlertDialog? = null
        val adapter = GalleryAvatarAdapter { image ->
            setGalleryAvatar(image)
            dialog?.dismiss()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 8.dpToPx())
        }
        val search = EditText(this).apply {
            hint = getString(R.string.search)
            setSingleLine(true)
            textSize = 14f
            setPadding(14.dpToPx(), 0, 14.dpToPx(), 0)
            background = UiCorner.panelRounded(
                this@BookCharacterEditActivity,
                this@BookCharacterEditActivity.themeCardColorOrDefault(),
                UiCorner.actionRadius(this@BookCharacterEditActivity)
            )
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 42.dpToPx()))
        val chipContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipContainer)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48.dpToPx()))
        val recyclerView = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@BookCharacterEditActivity, 3)
            this.adapter = adapter
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 420.dpToPx()))

        fun applyFilter() {
            adapter.setItems(images.filter { image ->
                val matchGroup = currentGroupId == null || image.groupId == currentGroupId
                val text = "${image.name}\n${image.prompt}\n${image.bookName}\n${image.chapterTitle}\n${image.characterName}"
                val matchQuery = query.isBlank() || text.contains(query, ignoreCase = true)
                matchGroup && matchQuery
            })
        }

        fun renderChips() {
            chipContainer.removeAllViews()
            fun addChip(text: String, groupId: String?) {
                val selected = currentGroupId == groupId
                val chip = TextView(this).apply {
                    this.text = text
                    gravity = Gravity.CENTER
                    minWidth = 62.dpToPx()
                    setPadding(14.dpToPx(), 0, 14.dpToPx(), 0)
                    typeface = uiTypeface()
                    setTextColor(if (selected) accentColor else secondaryTextColor)
                    background = UiCorner.actionSelector(
                        if (selected) {
                            this@BookCharacterEditActivity.themeCardColorOrDefault()
                        } else {
                            this@BookCharacterEditActivity.themeMutedColorOrDefault()
                        },
                        this@BookCharacterEditActivity.themeCardColorOrDefault(),
                        UiCorner.actionRadius(this@BookCharacterEditActivity)
                    )
                    setOnClickListener {
                        currentGroupId = groupId
                        renderChips()
                        applyFilter()
                    }
                }
                chipContainer.addView(chip, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    34.dpToPx()
                ).apply {
                    marginEnd = 8.dpToPx()
                })
            }
            addChip("全部", null)
            groups.forEach { addChip(it.name, it.id) }
        }

        renderChips()
        search.doAfterTextChanged {
            query = it?.toString().orEmpty().trim()
            applyFilter()
        }
        applyFilter()
        dialog = alert("选择 AI 图库头像") {
            customView { root }
            cancelButton()
        }
    }

    private fun setGalleryAvatar(image: AiGeneratedImage) {
        lifecycleScope.launch {
            withContext(IO) {
                AiImageGalleryManager.setFavorite(image.id, true, null)
            }
            updateAvatar(AiImageGalleryManager.imageUri(image.id))
            toastOnUi("已设置角色头像")
        }
    }

    private fun showRegenerateAvatarDialog() {
        if (AppConfig.aiEnabledImageProviders.isEmpty()) {
            toastOnUi("未配置生图供应商")
            return
        }
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
            editView.hint = "输入角色头像提示词"
            editView.minLines = 5
            editView.setText(buildAvatarPrompt())
        }
        alert("生成角色头像") {
            customView { dialogBinding.root }
            okButton {
                val prompt = dialogBinding.editView.text?.toString()?.trim().orEmpty()
                if (prompt.isNotBlank()) generateAvatar(prompt)
            }
            cancelButton()
        }
    }

    private fun buildAvatarPrompt(): String {
        return buildList {
            add("为小说角色生成一张角色头像，头像构图，清晰，适合角色资料卡。")
            add("角色名：${draft.name.ifBlank { "未命名角色" }}")
            draft.identity.takeIf { it.isNotBlank() }?.let { add("身份：$it") }
            draft.skills.takeIf { it.isNotBlank() }?.let { add("技能：$it") }
            draft.attributes.takeIf { it.isNotBlank() }?.let { add("属性：$it") }
            draft.appearance.takeIf { it.isNotBlank() }?.let { add("形象：$it") }
            draft.personality.takeIf { it.isNotBlank() }?.let { add("性格：$it") }
            draft.biography.takeIf { it.isNotBlank() }?.let { add("生平：$it") }
        }.joinToString("\n")
    }

    private fun generateAvatar(prompt: String) {
        waitDialog.setText("正在生成角色头像...")
        waitDialog.show()
        lifecycleScope.launch {
            val result = withContext(IO) {
                runCatching {
                    val book = appDb.bookDao.getBook(bookUrl)
                    AiImageService.generateAndStore(
                        prompt,
                        metadata = AiImageGalleryManager.ImageMetadata(
                            bookName = book?.name.orEmpty(),
                            bookAuthor = book?.author.orEmpty(),
                            characterId = character.id,
                            characterName = draft.name,
                            sourceType = AiImageGalleryManager.SOURCE_TYPE_CHARACTER_AVATAR,
                            sourceText = prompt
                        )
                    ).also { image ->
                        AiImageGalleryManager.setFavorite(image.id, true, null)
                    }
                }
            }
            waitDialog.dismiss()
            result.onSuccess { image ->
                updateAvatar(AiImageGalleryManager.imageUri(image.id))
                toastOnUi("已生成并收藏角色头像")
            }.onFailure {
                toastOnUi("生成角色头像失败：${it.localizedMessage ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun copyAvatar(uri: Uri) {
        if (uri.scheme?.lowercase() in listOf("http", "https")) {
            updateAvatar(uri.toString())
            return
        }
        readUri(uri) { fileDoc, inputStream ->
            runCatching {
                inputStream.use {
                    val suffix = "." + fileDoc.name.substringAfterLast(".", "png")
                    val fileName = uri.inputStream(this).getOrThrow().use { stream ->
                        MD5Utils.md5Encode(stream) + suffix
                    }
                    val file = FileUtils.createFileIfNotExist(
                        externalFiles,
                        "bookCharacters",
                        "avatars",
                        fileName
                    )
                    FileOutputStream(file).use { outputStream ->
                        inputStream.copyTo(outputStream)
                    }
                    updateAvatar(file.absolutePath)
                }
            }.onFailure {
                toastOnUi(it.localizedMessage ?: "头像导入失败")
            }
        }
    }

    private inner class GalleryAvatarAdapter(
        private val onPick: (AiGeneratedImage) -> Unit
    ) : RecyclerAdapter<AiGeneratedImage, ItemAiGeneratedImageBinding>(this@BookCharacterEditActivity) {

        override fun getViewBinding(parent: ViewGroup): ItemAiGeneratedImageBinding {
            return ItemAiGeneratedImageBinding.inflate(inflater, parent, false).apply {
                root.radius = UiCorner.scaledDp(12f)
                root.cardElevation = 0f
                root.setCardBackgroundColor(root.context.themeCardColorOrDefault())
            }
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemAiGeneratedImageBinding,
            item: AiGeneratedImage,
            payloads: MutableList<Any>
        ) = binding.run {
            ImageLoader.load(this@BookCharacterEditActivity, item.localPath)
                .error(R.drawable.image_loading_error)
                .into(ivImage)
            tvName.text = item.name
            tvPrompt.text = buildList {
                item.bookName.takeIf { it.isNotBlank() }?.let(::add)
                item.chapterTitle.takeIf { it.isNotBlank() }?.let(::add)
                item.characterName.takeIf { it.isNotBlank() }?.let(::add)
                add(item.prompt.replace(Regex("\\s+"), " ").take(48))
            }.joinToString(" · ")
            tvState.text = if (item.favorite) getString(R.string.in_favorites) else getString(R.string.ai_image_gallery_temporary)
            tvSelected.visibility = android.view.View.GONE
            tvName.applyUiSectionTitleStyle(this@BookCharacterEditActivity)
            tvPrompt.applyUiLabelStyle(this@BookCharacterEditActivity)
            tvPrompt.setTextColor(secondaryTextColor)
            tvState.applyUiLabelStyle(this@BookCharacterEditActivity)
            tvState.setTextColor(if (item.favorite) accentColor else primaryTextColor)
            tvState.background = UiCorner.actionSelector(
                this@BookCharacterEditActivity.themeCardColorOrDefault(),
                this@BookCharacterEditActivity.themeMutedColorOrDefault(),
                UiCorner.actionRadius(this@BookCharacterEditActivity)
            )
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemAiGeneratedImageBinding) {
            holder.itemView.setOnClickListener {
                getItem(holder.bindingAdapterPosition - getHeaderCount())?.let(onPick)
            }
        }
    }
}
