package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import kotlinx.coroutines.flow.Flow

@Dao
interface BookCharacterDao {

    @Query("SELECT * FROM book_characters WHERE bookUrl = :bookUrl ORDER BY roleLevel DESC, sortOrder ASC, id ASC")
    fun flowCharacters(bookUrl: String): Flow<List<BookCharacter>>

    @Query("SELECT * FROM book_characters WHERE bookUrl = :bookUrl ORDER BY roleLevel DESC, sortOrder ASC, id ASC")
    fun characters(bookUrl: String): List<BookCharacter>

    @Query("SELECT * FROM book_characters ORDER BY bookUrl ASC, roleLevel DESC, sortOrder ASC, id ASC")
    fun allCharacters(): List<BookCharacter>

    @Query("SELECT * FROM book_characters WHERE id = :id")
    fun getCharacter(id: Long): BookCharacter?

    @Query("SELECT * FROM book_characters WHERE bookUrl = :bookUrl AND name = :name LIMIT 1")
    fun getCharacter(bookUrl: String, name: String): BookCharacter?

    @Query("SELECT * FROM book_characters WHERE entityUuid = :uuid")
    fun getCharacterByUuid(uuid: String): BookCharacter?

    /** Called in the same transaction as an explicit role write. Reject stale drafts in full. */
    fun requireCurrentCharacter(expected: BookCharacter): BookCharacter {
        val fresh = getCharacter(expected.id)
        check(fresh != null && fresh == expected && fresh.entityUuid == expected.entityUuid) {
            "角色资料或配音已变化，请重新编辑。"
        }
        return fresh
    }

    @Query("SELECT MAX(sortOrder) FROM book_characters WHERE bookUrl = :bookUrl")
    fun maxCharacterOrder(bookUrl: String): Int?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertCharacterWithIdentity(character: BookCharacter): Long

    @Transaction
    fun insertCharacter(character: BookCharacter): Long = insertKnowledgeCharacter(character)

    @Transaction
    fun insertKnowledgeCharacter(character: BookCharacter): Long {
        require(BookCharacter.validVoiceBindingPolicy(character.voiceBindingPolicy) && BookCharacter.validRoleLevelSource(character.roleLevelSource))
        require(character.voiceBindingPolicy != BookCharacter.VOICE_BINDING_MANUAL_DEFAULT || character.speechRouteJson.isBlank())
        val uuid = character.entityUuid.orEmpty().ifBlank { BookCharacter.newEntityUuid() }
        require(BookCharacter.validEntityUuid(uuid))
        val inserted = insertCharacterWithIdentity(character.copy(entityUuid = uuid))
        character.entityUuid = uuid
        return inserted
    }

    @Update
    fun updateCharacterWithIdentity(character: BookCharacter)

    @Transaction
    fun updateCharacter(character: BookCharacter) {
        require(BookCharacter.validVoiceBindingPolicy(character.voiceBindingPolicy) && BookCharacter.validRoleLevelSource(character.roleLevelSource))
        require(character.voiceBindingPolicy != BookCharacter.VOICE_BINDING_MANUAL_DEFAULT || character.speechRouteJson.isBlank())
        val current = getCharacter(character.id) ?: return
        val uuid = character.entityUuid.orEmpty().ifBlank { current.entityUuid }
        require(BookCharacter.validEntityUuid(uuid) && uuid == current.entityUuid) { "角色身份已变化" }
        updateCharacterWithIdentity(character.copy(entityUuid = uuid))
    }

    @Delete
    fun deleteCharacter(character: BookCharacter)

    @Query("DELETE FROM book_characters WHERE id = :id")
    fun deleteCharacterById(id: Long)

    @Query("SELECT * FROM book_character_relations WHERE bookUrl = :bookUrl ORDER BY sortOrder ASC, id ASC")
    fun flowRelations(bookUrl: String): Flow<List<BookCharacterRelation>>

    @Query("SELECT * FROM book_character_relations WHERE bookUrl = :bookUrl ORDER BY sortOrder ASC, id ASC")
    fun relations(bookUrl: String): List<BookCharacterRelation>

    @Query("SELECT * FROM book_character_relations ORDER BY bookUrl ASC, sortOrder ASC, id ASC")
    fun allRelations(): List<BookCharacterRelation>

    @Query("SELECT * FROM book_character_relations WHERE id = :id")
    fun getRelation(id: Long): BookCharacterRelation?

    @Query(
        """
        SELECT * FROM book_character_relations
        WHERE bookUrl = :bookUrl
          AND fromCharacterId = :fromCharacterId
          AND toCharacterId = :toCharacterId
          AND relationName = :relationName
        LIMIT 1
        """
    )
    fun getRelation(
        bookUrl: String,
        fromCharacterId: Long,
        toCharacterId: Long,
        relationName: String
    ): BookCharacterRelation?

    @Query("SELECT MAX(sortOrder) FROM book_character_relations WHERE bookUrl = :bookUrl")
    fun maxRelationOrder(bookUrl: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertRelation(relation: BookCharacterRelation): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertKnowledgeRelation(relation: BookCharacterRelation): Long

    @Update
    fun updateRelation(relation: BookCharacterRelation)

    @Delete
    fun deleteRelation(relation: BookCharacterRelation)

    @Query("DELETE FROM book_character_relations WHERE id = :id")
    fun deleteRelationById(id: Long)

    @Transaction
    fun deleteCharacterWithRelations(character: BookCharacter) {
        deleteCharacter(character)
    }
}
