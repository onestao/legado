package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem

@Dao
interface AiMemoryDao {

    @Query("SELECT * FROM ai_memory_items ORDER BY updatedAt DESC, memoryId ASC")
    fun allItems(): List<AiMemoryItem>

    @Query("SELECT * FROM ai_memory_fragments ORDER BY updatedAt DESC, fragmentId ASC")
    fun allFragments(): List<AiMemoryFragment>

    @Query("SELECT * FROM ai_memory_items WHERE memoryId = :memoryId LIMIT 1")
    fun item(memoryId: String): AiMemoryItem?

    @Query("SELECT * FROM ai_memory_fragments WHERE fragmentId = :fragmentId LIMIT 1")
    fun fragment(fragmentId: String): AiMemoryFragment?

    @Query(
        """
        SELECT * FROM ai_memory_items
        WHERE (:scope = '' OR scope = :scope OR scope = 'global')
          AND (:bookKey = '' OR bookKey = '' OR bookKey = :bookKey)
          AND (:sessionId = '' OR sessionId = '' OR sessionId = :sessionId)
        ORDER BY importance DESC, lastUsedAt DESC, updatedAt DESC
        LIMIT :limit
        """
    )
    fun candidateItems(
        scope: String,
        bookKey: String,
        sessionId: String,
        limit: Int = 80
    ): List<AiMemoryItem>

    @Query(
        """
        SELECT * FROM ai_memory_fragments
        WHERE (:scope = '' OR scope = :scope OR scope = 'global')
          AND (:bookKey = '' OR bookKey = '' OR bookKey = :bookKey)
          AND (:sessionId = '' OR sessionId = '' OR sessionId = :sessionId)
        ORDER BY importance DESC, lastUsedAt DESC, updatedAt DESC
        LIMIT :limit
        """
    )
    fun candidateFragments(
        scope: String,
        bookKey: String,
        sessionId: String,
        limit: Int = 80
    ): List<AiMemoryFragment>

    @Query(
        """
        SELECT m.* FROM ai_memory_items m
        WHERE m.memoryId IN (
            SELECT memoryId FROM ai_memory_items_fts WHERE ai_memory_items_fts MATCH :query
        )
          AND (:scope = '' OR m.scope = :scope OR m.scope = 'global')
          AND (:bookKey = '' OR m.bookKey = '' OR m.bookKey = :bookKey)
          AND (:sessionId = '' OR m.sessionId = '' OR m.sessionId = :sessionId)
        ORDER BY m.importance DESC, m.updatedAt DESC, m.memoryId ASC
        LIMIT :limit
        """
    )
    fun searchItems(
        query: String,
        scope: String,
        bookKey: String,
        sessionId: String,
        limit: Int = 8
    ): List<AiMemoryItem>

    @Query(
        """
        SELECT m.* FROM ai_memory_fragments m
        WHERE m.fragmentId IN (
            SELECT fragmentId FROM ai_memory_fragments_fts WHERE ai_memory_fragments_fts MATCH :query
        )
          AND (:scope = '' OR m.scope = :scope OR m.scope = 'global')
          AND (:bookKey = '' OR m.bookKey = '' OR m.bookKey = :bookKey)
          AND (:sessionId = '' OR m.sessionId = '' OR m.sessionId = :sessionId)
        ORDER BY m.importance DESC, m.updatedAt DESC, m.fragmentId ASC
        LIMIT :limit
        """
    )
    fun searchFragments(
        query: String,
        scope: String,
        bookKey: String,
        sessionId: String,
        limit: Int = 8
    ): List<AiMemoryFragment>

    // FTS4's default tokenizer treats a contiguous Han sentence as one token.
    // Literal substring matching supplements MATCH only within a named scope
    // and a real book/session context. Bind the literal, never SQL wildcards.
    @Query(
        """
        SELECT m.* FROM ai_memory_items m
        WHERE length(:literal) BETWEEN 2 AND 8 AND :scope != '' AND (:bookKey != '' OR :sessionId != '')
          AND m.scope IN (:scope, 'global')
          AND (:bookKey = '' OR m.bookKey = '' OR m.bookKey = :bookKey)
          AND (:sessionId = '' OR m.sessionId = '' OR m.sessionId = :sessionId)
          AND (instr(m.subject, :literal) > 0 OR instr(m.predicate, :literal) > 0
            OR instr(m.objectValue, :literal) > 0 OR instr(m.content, :literal) > 0)
        ORDER BY m.importance DESC, m.updatedAt DESC, m.memoryId ASC
        LIMIT :limit
        """
    )
    fun searchLiteralItems(literal: String, scope: String, bookKey: String, sessionId: String, limit: Int): List<AiMemoryItem>

    @Query(
        """
        SELECT m.* FROM ai_memory_fragments m
        WHERE length(:literal) BETWEEN 2 AND 8 AND :scope != '' AND (:bookKey != '' OR :sessionId != '')
          AND m.scope IN (:scope, 'global')
          AND (:bookKey = '' OR m.bookKey = '' OR m.bookKey = :bookKey)
          AND (:sessionId = '' OR m.sessionId = '' OR m.sessionId = :sessionId)
          AND (instr(m.title, :literal) > 0 OR instr(m.chapterTitle, :literal) > 0 OR instr(m.content, :literal) > 0)
        ORDER BY m.importance DESC, m.updatedAt DESC, m.fragmentId ASC
        LIMIT :limit
        """
    )
    fun searchLiteralFragments(literal: String, scope: String, bookKey: String, sessionId: String, limit: Int): List<AiMemoryFragment>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertItem(item: AiMemoryItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertFragment(fragment: AiMemoryFragment)

    @Query(
        """
        INSERT OR REPLACE INTO ai_memory_items_fts(memoryId, subject, predicate, objectValue, content)
        VALUES(:memoryId, :subject, :predicate, :objectValue, :content)
        """
    )
    fun upsertItemFts(memoryId: String, subject: String, predicate: String, objectValue: String, content: String)

    @Query(
        """
        INSERT OR REPLACE INTO ai_memory_fragments_fts(fragmentId, title, content, chapterTitle)
        VALUES(:fragmentId, :title, :content, :chapterTitle)
        """
    )
    fun upsertFragmentFts(fragmentId: String, title: String, content: String, chapterTitle: String)

    @Query("SELECT memoryId FROM ai_memory_items WHERE fingerprint = :fingerprint LIMIT 1")
    fun itemIdByFingerprint(fingerprint: String): String?

    @Query("SELECT fragmentId FROM ai_memory_fragments WHERE contentHash = :contentHash LIMIT 1")
    fun fragmentIdByHash(contentHash: String): String?

    /** Preserve the main table's existing REPLACE-on-unique-key semantics while
     * removing the superseded ID's old index in the same transaction. */
    @Transaction
    fun upsertItemWithFts(item: AiMemoryItem) {
        itemIdByFingerprint(item.fingerprint)?.takeIf { it != item.memoryId }?.let(::deleteItemFts)
        upsertItem(item)
        deleteItemFts(item.memoryId)
        upsertItemFts(item.memoryId, item.subject, item.predicate, item.objectValue, item.content)
    }

    @Transaction
    fun upsertFragmentWithFts(fragment: AiMemoryFragment) {
        fragmentIdByHash(fragment.contentHash)?.takeIf { it != fragment.fragmentId }?.let(::deleteFragmentFts)
        upsertFragment(fragment)
        deleteFragmentFts(fragment.fragmentId)
        upsertFragmentFts(fragment.fragmentId, fragment.title, fragment.content, fragment.chapterTitle)
    }

    @Query("DELETE FROM ai_memory_items WHERE memoryId = :memoryId")
    fun deleteItemRow(memoryId: String)

    @Transaction
    fun deleteItem(memoryId: String) {
        deleteItemFts(memoryId)
        deleteItemRow(memoryId)
    }

    @Query("DELETE FROM ai_memory_fragments WHERE fragmentId = :fragmentId")
    fun deleteFragmentRow(fragmentId: String)

    @Transaction
    fun deleteFragment(fragmentId: String) {
        deleteFragmentFts(fragmentId)
        deleteFragmentRow(fragmentId)
    }

    @Query("DELETE FROM ai_memory_items_fts WHERE memoryId = :memoryId")
    fun deleteItemFts(memoryId: String)

    @Query("DELETE FROM ai_memory_fragments_fts WHERE fragmentId = :fragmentId")
    fun deleteFragmentFts(fragmentId: String)

    @Query("""
        DELETE FROM ai_memory_items_fts WHERE memoryId IN (
            SELECT memoryId FROM ai_memory_items WHERE scope = :scope AND (:bookKey = '' OR bookKey = :bookKey)
        )
    """)
    fun deleteItemFtsByScope(scope: String, bookKey: String)

    @Query("""
        DELETE FROM ai_memory_fragments_fts WHERE fragmentId IN (
            SELECT fragmentId FROM ai_memory_fragments WHERE scope = :scope AND (:bookKey = '' OR bookKey = :bookKey)
        )
    """)
    fun deleteFragmentFtsByScope(scope: String, bookKey: String)

    @Query("DELETE FROM ai_memory_items WHERE scope = :scope AND (:bookKey = '' OR bookKey = :bookKey)")
    fun deleteItemRowsByScope(scope: String, bookKey: String)

    @Query("DELETE FROM ai_memory_fragments WHERE scope = :scope AND (:bookKey = '' OR bookKey = :bookKey)")
    fun deleteFragmentRowsByScope(scope: String, bookKey: String)

    @Transaction
    fun deleteItemsByScope(scope: String, bookKey: String = "") {
        deleteItemFtsByScope(scope, bookKey)
        deleteItemRowsByScope(scope, bookKey)
    }

    @Transaction
    fun deleteFragmentsByScope(scope: String, bookKey: String = "") {
        deleteFragmentFtsByScope(scope, bookKey)
        deleteFragmentRowsByScope(scope, bookKey)
    }

    @Query("UPDATE ai_memory_items SET lastUsedAt = :now WHERE memoryId IN (:ids)")
    fun markItemsUsed(ids: List<String>, now: Long = System.currentTimeMillis())

    @Query("UPDATE ai_memory_fragments SET lastUsedAt = :now WHERE fragmentId IN (:ids)")
    fun markFragmentsUsed(ids: List<String>, now: Long = System.currentTimeMillis())
}
