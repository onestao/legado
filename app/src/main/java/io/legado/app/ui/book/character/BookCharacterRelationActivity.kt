package io.legado.app.ui.book.character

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
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.lib.dialogs.alert
import io.legado.app.ui.book.character.compose.CharacterRelationScreen
import io.legado.app.ui.book.character.compose.RelationEditDraft
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookCharacterRelationActivity : BaseActivity<ViewBinding>(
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
    private var characters by mutableStateOf<List<BookCharacter>>(emptyList())
    private var relations by mutableStateOf<List<BookCharacterRelation>>(emptyList())
    private var selectedCenterId by mutableStateOf(0L)
    private var selectedRelation by mutableStateOf<BookCharacterRelation?>(null)
    private var editingRelation by mutableStateOf<RelationEditDraft?>(null)
    private var editorLease by mutableStateOf<CharacterRoleBackState.Lease?>(null)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        roleBack = CharacterRoleBackOwner(this, usePlatformRootBack)
        bookUrl = intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL).orEmpty()
        characterBookKey = intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY).orEmpty()
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            LegadoComposeTheme {
                val activeEditorOwner = editorLease
                CharacterRelationScreen(
                    characters = characters,
                    relations = relations,
                    selectedCenterId = selectedCenterId,
                    selectedRelation = selectedRelation,
                    editingRelation = editingRelation,
                    onBack = ::finish,
                    onAddRelation = ::addRelation,
                    onEditRelation = ::editRelation,
                    onDeleteRelation = ::confirmDeleteRelation,
                    onSaveRelation = { saveRelation(it, activeEditorOwner) },
                    onDismissEdit = { closeRelationEditor(activeEditorOwner) },
                    onSelectCenter = { selectedCenterId = it },
                    onOpenCard = ::openCharacterCard,
                    onSelectRelation = { selectedRelation = it },
                    onAiCompleteRelations = {
                        startActivity<KnowledgeImportActivity> {
                            putExtra(KnowledgeImportActivity.EXTRA_MODE, "RELATIONS")
                            putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, bookUrl)
                            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
                        }
                    }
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
        if (bookUrl.isBlank() && characterBookKey.isBlank()) {
            characters = emptyList()
            relations = emptyList()
            return
        }
        // Identity migration can write. Keep the prior terminal owner until
        // publication, unlike the simple already-keyed read-only load.
        val migrationLease = if (characterBookKey.isBlank()) roleBack.begin(CharacterRoleBackReason.IDENTITY_MIGRATION) else null
        lifecycleScope.launch {
            try {
                val data = withContext(IO) {
                    val key = characterBookKey.ifBlank {
                        BookCharacterIdentityMigrator.migrate(appDb.bookDao.getBook(bookUrl))
                    }
                    characterBookKey = key
                    appDb.bookCharacterDao.characters(key) to appDb.bookCharacterDao.relations(key)
                }
                val validCharacters = data.first
                val validIds = validCharacters.map { it.id }.toSet()
                val validRelations = data.second.filter {
                    it.fromCharacterId in validIds && it.toCharacterId in validIds
                }
                val relatedIds = validRelations
                    .flatMap { listOf(it.fromCharacterId, it.toCharacterId) }
                    .toSet()
                characters = validCharacters
                relations = validRelations
                val centerCandidates = if (relatedIds.isNotEmpty()) {
                    validCharacters.filter { it.id in relatedIds }
                } else {
                    emptyList()
                }
                if (selectedCenterId !in relatedIds) {
                    selectedCenterId = centerCandidates.firstOrNull { it.roleLevel == BookCharacter.ROLE_MAIN }?.id
                        ?: centerCandidates.firstOrNull { it.roleLevel == BookCharacter.ROLE_IMPORTANT }?.id
                        ?: centerCandidates.firstOrNull()?.id
                        ?: 0L
                }
            } finally { roleBack.end(migrationLease) }
        }
    }

    private fun addRelation() {
        if (characters.size < 2) {
            toastOnUi("至少需要两个角色")
            return
        }
        openRelationEditor(RelationEditDraft(
            fromCharacterId = selectedCenterId.takeIf { it > 0L } ?: characters.first().id,
            toCharacterId = characters.firstOrNull { it.id != selectedCenterId }?.id ?: characters.last().id
        ))
    }

    private fun editRelation(relation: BookCharacterRelation) {
        openRelationEditor(relation.toDraft())
    }

    private fun openRelationEditor(draft: RelationEditDraft) {
        // Bridge the interval before the existing CharacterBackHandler enters
        // composition. Once visible, its dirty-draft logic remains topmost.
        val previous = editorLease
        editorLease = roleBack.begin(CharacterRoleBackReason.RELATION_EDITOR)
        editingRelation = draft
        roleBack.end(previous)
    }

    private fun closeRelationEditor(owner: CharacterRoleBackState.Lease?) {
        if (owner == null || editorLease !== owner) return
        editingRelation = null
        editorLease = null
        roleBack.end(owner)
    }

    private fun saveRelation(draft: RelationEditDraft, owner: CharacterRoleBackState.Lease?) {
        if (owner == null || editorLease !== owner) return
        val from = draft.fromCharacterId
        val to = draft.toCharacterId
        if (from <= 0L || to <= 0L || from == to) {
            toastOnUi("请选择两个不同角色")
            return
        }
        roleBack.launch(lifecycleScope, CharacterRoleBackReason.RELATION_WRITE) {
            withContext(IO) {
                val old = draft.id.takeIf { it > 0L }?.let { appDb.bookCharacterDao.getRelation(it) }
                val now = System.currentTimeMillis()
                val saving = (old ?: BookCharacterRelation(bookUrl = characterBookKey)).copy(
                    bookUrl = characterBookKey,
                    fromCharacterId = from,
                    toCharacterId = to,
                    relationName = draft.relationName.trim().ifBlank { "关系" },
                    relationType = draft.relationType.trim(),
                    description = draft.description.trim(),
                    strength = draft.strength.coerceIn(0, 100),
                    sortOrder = draft.sortOrder.takeIf { it > 0 }
                        ?: old?.sortOrder?.takeIf { it > 0 }
                        ?: ((appDb.bookCharacterDao.maxRelationOrder(characterBookKey) ?: -1) + 1),
                    updatedAt = now
                )
                if (saving.id > 0) {
                    appDb.bookCharacterDao.updateRelation(saving)
                } else {
                    appDb.bookCharacterDao.insertRelation(saving)
                }
            }
            // A late write may not close a replacement editor.
            closeRelationEditor(owner)
            load()
        }
    }

    private fun confirmDeleteRelation(relation: BookCharacterRelation) {
        alert("删除关系") {
            setMessage("确定删除「${relation.displayName()}」？")
            yesButton {
                roleBack.launch(lifecycleScope, CharacterRoleBackReason.DELETE) {
                    withContext(IO) {
                        appDb.bookCharacterDao.deleteRelation(relation)
                    }
                    selectedRelation = null
                    load()
                }
            }
            noButton()
        }
    }

    private fun openCharacterCard(character: BookCharacter) {
        startActivity<BookCharacterCardActivity> {
            putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, bookUrl)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, characterBookKey)
            putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, character.id)
        }
    }

    private fun BookCharacterRelation.toDraft(): RelationEditDraft = RelationEditDraft(
        id = id,
        fromCharacterId = fromCharacterId,
        toCharacterId = toCharacterId,
        relationName = relationName,
        relationType = relationType,
        description = description,
        strength = strength,
        sortOrder = sortOrder
    )
}
