package io.legado.app

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.BookProgressRevisionSchema
import io.legado.app.data.DatabaseMigrations
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Real checked-in schema118 + exact production 118->119->120 recreate,
 * then actual Room schema121 validation. Schema121 must come from KSP build,
 * never a synthesized identity hash or hand-written exported schema. */
@RunWith(AndroidJUnit4::class)
class BookProgressRevisionMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName, FrameworkSQLiteOpenHelperFactory())
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun actualReconstructed120MigratesWithoutChangingBookOrOtherRows() {
        val name = "progress-revision-120-121-${UUID.randomUUID()}"
        try {
            helper.createDatabase(name, 118).apply {
                execSQL("""
                    INSERT INTO books(bookUrl,origin,name,author,tocUrl,latestChapterTime,totalChapterNum,
                      durChapterIndex,durChapterPos,durChapterTime,syncTime,customTag,lastCheckCount)
                    VALUES('fixture:A','fixture-source','Fixture','','fixture-toc',1,100,20,4,50,99,'keep',9)
                """.trimIndent())
                execSQL("INSERT INTO knowledge_records(id,kind,scope,payload,updatedAt) VALUES('fixture-progress','condition','book','{}',1)")
                beginTransaction()
                try {
                    DatabaseMigrations.MIGRATION_118_119.migrate(this)
                    DatabaseMigrations.MIGRATION_119_120.migrate(this)
                    execSQL("PRAGMA user_version=120")
                    setTransactionSuccessful()
                } finally { endTransaction() }
                query("PRAGMA user_version").use {
                    assertTrue(it.moveToFirst()); assertEquals(120, it.getInt(0))
                }
                close()
            }
            // Target schema121 is actual Room-generated, and helper validates
            // all tables/indices/FKs against it (not only the two new tables).
            val migrated = helper.runMigrationsAndValidate(name, 121, true, DatabaseMigrations.MIGRATION_120_121)
            try {
                migrated.query("SELECT durChapterIndex,durChapterPos,durChapterTime,syncTime,customTag,lastCheckCount FROM books WHERE bookUrl='fixture:A'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(20, it.getInt(0)); assertEquals(4, it.getInt(1))
                    assertEquals(50L, it.getLong(2)); assertEquals(99L, it.getLong(3))
                    assertEquals("keep", it.getString(4)); assertEquals(9, it.getInt(5))
                }
                migrated.query("SELECT payload FROM knowledge_records WHERE id='fixture-progress'").use {
                    assertTrue(it.moveToFirst()); assertEquals("{}", it.getString(0))
                }
                migrated.query("SELECT revision FROM book_progress_row_versions WHERE bookUrl='fixture:A'").use {
                    assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0))
                }
                migrated.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { migrated.close() }
            // Exercise actual generated BookDao and production open verification.
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*DatabaseMigrations.migrations)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.initializeFresh(db)
                    override fun onOpen(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.verifyOnOpen(db)
                }).allowMainThreadQueries().build()
            try {
                val d = db.bookDao
                val old = checkNotNull(d.getBookProgressSnapshot("fixture:A"))
                assertEquals(0L, old.revision)
                assertEquals(1, d.ackBookProgressIfCurrent(old, 100L))
                val next = checkNotNull(d.getBookProgressSnapshot("fixture:A"))
                assertTrue(next.revision > old.revision)
                assertEquals(100L, next.syncTime)
                assertEquals(0, d.ackBookProgressIfCurrent(old, 101L))
                assertEquals("keep", d.getBook("fixture:A")!!.customTag)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }
}
