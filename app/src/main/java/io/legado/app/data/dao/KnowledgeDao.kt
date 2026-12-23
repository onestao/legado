package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.KnowledgeRecord

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_records WHERE id = :id LIMIT 1")
    fun get(id: String): KnowledgeRecord?

    @Query("SELECT * FROM knowledge_records WHERE kind = :kind AND scope = :scope ORDER BY updatedAt DESC, id")
    fun scoped(kind: String, scope: String): List<KnowledgeRecord>

    @Query("SELECT * FROM knowledge_records WHERE kind = :kind ORDER BY updatedAt DESC, id")
    fun byKind(kind: String): List<KnowledgeRecord>

    @Query("SELECT * FROM knowledge_records ORDER BY id")
    fun all(): List<KnowledgeRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(record: KnowledgeRecord)

    @Query("DELETE FROM knowledge_records WHERE id = :id")
    fun delete(id: String)
}
