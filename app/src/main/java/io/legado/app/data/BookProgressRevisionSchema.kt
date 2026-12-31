package io.legado.app.data

import androidx.sqlite.db.SupportSQLiteDatabase

/** Database-owned local progress revision. Not a backup/transport identity.
 * Only migration and fresh creation may seed the counter. Runtime integrity
 * failures revoke cloud admission without preventing ordinary local reading. */
internal object BookProgressRevisionSchema {
    private const val INSERT_TRIGGER = "book_progress_revision_insert"
    private const val UPDATE_TRIGGER = "book_progress_revision_update"
    private const val DELETE_TRIGGER = "book_progress_revision_delete"

    private const val REDUCE = """
        DELETE FROM book_progress_row_versions WHERE bookUrl=NEW.bookUrl;
        UPDATE book_progress_generation SET revision=revision+1 WHERE id=0
          AND enabled=1 AND length(databaseNonce)=32
          AND databaseNonce NOT GLOB '*[^0-9a-f]*'
          AND typeof(revision)='integer' AND revision>=0
          AND revision<9223372036854775807;
        INSERT INTO book_progress_row_versions(bookUrl,revision)
          SELECT NEW.bookUrl,revision FROM book_progress_generation WHERE id=0 AND changes()=1;
    """

    // The immediately preceding UPDATE's changes() guards allocation. If the
    // counter is missing, exhausted or disabled, touched proof is removed and
    // the original books write still succeeds. No silent generation reset.
    private val triggers = linkedMapOf(
        INSERT_TRIGGER to """
            CREATE TRIGGER book_progress_revision_insert AFTER INSERT ON books BEGIN
            $REDUCE
            END
        """.trimIndent(),
        UPDATE_TRIGGER to """
            CREATE TRIGGER book_progress_revision_update AFTER UPDATE OF
              bookUrl,origin,originName,name,author,tocUrl,latestChapterTitle,latestChapterTime,totalChapterNum,
              durChapterTitle,durChapterIndex,durChapterPos,durChapterTime,durVolumeIndex,chapterInVolumeIndex,syncTime
              ON books BEGIN
            $REDUCE
            END
        """.trimIndent(),
        DELETE_TRIGGER to """
            CREATE TRIGGER book_progress_revision_delete AFTER DELETE ON books BEGIN
              DELETE FROM book_progress_row_versions WHERE bookUrl=OLD.bookUrl;
            END
        """.trimIndent(),
    )

    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE book_progress_generation (
                id INTEGER NOT NULL PRIMARY KEY, databaseNonce TEXT NOT NULL,
                revision INTEGER NOT NULL, enabled INTEGER NOT NULL)
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE book_progress_row_versions (
                bookUrl TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL,
                FOREIGN KEY(bookUrl) REFERENCES books(bookUrl) ON UPDATE CASCADE ON DELETE CASCADE)
        """.trimIndent())
        initializeFresh(db)
    }

    /** Called by Room onCreate after it has generated the two entity tables,
     * or in the actual 120->121 migration transaction after table creation. */
    fun initializeFresh(db: SupportSQLiteDatabase) {
        db.execSQL("""
            INSERT INTO book_progress_generation(id,databaseNonce,revision,enabled)
            VALUES(0,lower(hex(randomblob(16))),0,1)
        """.trimIndent())
        db.execSQL("""
            INSERT INTO book_progress_row_versions(bookUrl,revision)
            SELECT bookUrl,0 FROM books
        """.trimIndent())
        installTriggers(db)
    }

    private fun installTriggers(db: SupportSQLiteDatabase) {
        triggers.values.forEach(db::execSQL)
    }

    private fun hasRow(db: SupportSQLiteDatabase, sql: String): Boolean =
        db.query(sql).use { it.moveToFirst() }

    private fun normalized(sql: String): String =
        sql.trim().trimEnd(';').replace(Regex("\\s+"), " ")

    private fun hasExactTriggers(db: SupportSQLiteDatabase): Boolean {
        val actual = linkedMapOf<String, String>()
        db.query("""
            SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name IN
             ('book_progress_revision_insert','book_progress_revision_update','book_progress_revision_delete')
        """.trimIndent()).use { cursor ->
            while (cursor.moveToNext()) {
                actual[cursor.getString(0)] = normalized(cursor.getString(1))
            }
        }
        return actual == triggers.mapValues { normalized(it.value) }
    }

    /**
     * Room identity hash does not validate SQLite triggers. An uncertain gap
     * may never preserve old publication authority: disable the allocator
     * first and repair only our trigger definitions in the same transaction.
     * Do not create missing counters, re-backfill, or re-enable automatically.
     */
    fun verifyOnOpen(db: SupportSQLiteDatabase) {
        val ownsTransaction = !db.inTransaction()
        if (ownsTransaction) db.beginTransaction()
        try {
            if (!hasExactTriggers(db)) {
                db.execSQL("UPDATE book_progress_generation SET enabled=0")
                triggers.keys.forEach { db.execSQL("DROP TRIGGER IF EXISTS $it") }
                installTriggers(db)
            }
            val usableCounter = hasRow(db, """
                SELECT 1 FROM book_progress_generation WHERE id=0 AND enabled=1
                AND length(databaseNonce)=32 AND databaseNonce NOT GLOB '*[^0-9a-f]*'
                AND typeof(revision)='integer' AND revision>=0 AND revision<9223372036854775807
                AND (SELECT count(*) FROM book_progress_generation)=1
            """.trimIndent())
            val foreignKeys = db.query("PRAGMA foreign_keys").use {
                it.moveToFirst() && it.getInt(0) == 1
            }
            val invalidEvidence = usableCounter && (
                hasRow(db, """
                    SELECT 1 FROM books b LEFT JOIN book_progress_row_versions v ON v.bookUrl=b.bookUrl
                    WHERE v.bookUrl IS NULL LIMIT 1
                """.trimIndent()) ||
                hasRow(db, """
                    SELECT 1 FROM book_progress_row_versions v
                    LEFT JOIN books b ON b.bookUrl=v.bookUrl
                    JOIN book_progress_generation g ON g.id=0
                    WHERE b.bookUrl IS NULL OR typeof(v.revision)!='integer'
                      OR v.revision<0 OR v.revision>g.revision LIMIT 1
                """.trimIndent())
            )
            if (!usableCounter || !foreignKeys || invalidEvidence) {
                db.execSQL("UPDATE book_progress_generation SET enabled=0")
            }
            if (ownsTransaction) db.setTransactionSuccessful()
        } finally {
            if (ownsTransaction) db.endTransaction()
        }
    }
}
