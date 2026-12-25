package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.BookAiChapterSummary

@Dao
interface BookAiChapterSummaryDao {

    @Query("SELECT * FROM book_ai_chapter_summaries WHERE cacheKey = :cacheKey LIMIT 1")
    fun get(cacheKey: String): BookAiChapterSummary?

    @Query("SELECT * FROM book_ai_chapter_summaries ORDER BY bookUrl, chapterIndex, updatedAt")
    fun all(): List<BookAiChapterSummary>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(summary: BookAiChapterSummary)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertRestored(summary: BookAiChapterSummary)

    @Query("DELETE FROM book_ai_chapter_summaries WHERE bookUrl = :bookUrl")
    fun deleteByBook(bookUrl: String)
}
