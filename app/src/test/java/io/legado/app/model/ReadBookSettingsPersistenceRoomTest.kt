package io.legado.app.model

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.legado.app.data.AppDatabase
import io.legado.app.data.BookProgressRevisionSchema
import io.legado.app.data.dao.OrdinaryProgressIdentity
import io.legado.app.data.entities.Book
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Actual Room DAO and schema, no actual appDb/user book. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class ReadBookSettingsPersistenceRoomTest {
    private val identity = OrdinaryProgressIdentity("book:A", "source", "", "toc", "A", "")
    private fun fixture() = Book(bookUrl = identity.bookUrl, origin = identity.origin,
        originName = "", tocUrl = identity.tocUrl, name = identity.name, author = "",
        totalChapterNum = 100, durChapterIndex = 20, durChapterPos = 5, durChapterTitle = "title",
        durChapterTime = 50L, syncTime = 99L, charset = "UTF-8", customTag = "keep",
        readConfig = Book.ReadConfig(ttsEngine = "actual-other-config", delTag = Book.rubyTag,
            pageAnim = 3, playSpeed = 1.25f))

    private inline fun withDb(block: (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.initializeFresh(db)
                override fun onOpen(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.verifyOnOpen(db)
            }).allowMainThreadQueries().build()
        try { block(db) } finally { db.close() }
    }

    @Test fun queuedStaleEpochAndWrongSourceNeverWriteSettings() {
        withDb { db ->
            db.bookDao.insertRaw(fixture())
            val before = db.bookDao.getBook(identity.bookUrl)!!
            assertFalse(ReadBookSettingsPersistence.commitConfig(db, identity,
                ReadBook.ReaderSettingChange.ReSegment(true)) { false })
            assertFalse(ReadBookSettingsPersistence.commitCharset(db, identity, "GBK") { false })
            assertFalse(ReadBookSettingsPersistence.commitConfig(db, identity.copy(origin = "other"),
                ReadBook.ReaderSettingChange.DeleteTag(Book.rubyTag, false)) { true })
            assertFalse(ReadBookSettingsPersistence.commitCharset(db, identity.copy(tocUrl = "other"), "GBK") { true })
            assertEquals(before.readConfig, db.bookDao.getBook(identity.bookUrl)!!.readConfig)
            assertEquals("UTF-8", db.bookDao.getBook(identity.bookUrl)!!.charset)
            assertEquals(99L, db.bookDao.getBook(identity.bookUrl)!!.syncTime)
        }
    }

    @Test fun targetedCurrentConfigMergePreservesOtherTtsFieldsAndProgressClock() {
        withDb { db ->
            db.bookDao.insertRaw(fixture())
            val before = checkNotNull(db.bookDao.getBookProgressSnapshot(identity.bookUrl))
            assertTrue(ReadBookSettingsPersistence.commitConfig(db, identity,
                ReadBook.ReaderSettingChange.DeleteTag(Book.hTag, true)) { true })
            assertTrue(ReadBookSettingsPersistence.commitConfig(db, identity,
                ReadBook.ReaderSettingChange.ImageStyle(Book.imgStyleSingle, true)) { true })
            assertTrue(ReadBookSettingsPersistence.commitConfig(db, identity,
                ReadBook.ReaderSettingChange.ReplaceRule(true)) { true })
            val book = db.bookDao.getBook(identity.bookUrl)!!
            assertTrue(book.getDelTag(Book.hTag))
            assertTrue(book.getDelTag(Book.rubyTag))
            assertEquals("actual-other-config", book.readConfig!!.ttsEngine)
            assertEquals(1.25f, book.readConfig!!.playSpeed, 0f)
            assertEquals(0, book.readConfig!!.pageAnim)
            assertEquals(Book.imgStyleSingle, book.readConfig!!.imageStyle)
            assertEquals(true, book.readConfig!!.useReplaceRule)
            assertEquals(before, db.bookDao.getBookProgressSnapshot(identity.bookUrl))
        }
    }

    @Test fun charsetMergeUsesCurrentRowAfterProgressAdvanceAndPreservesAllCurrentFields() {
        withDb { db ->
            db.bookDao.insertRaw(fixture())
            val before = checkNotNull(db.bookDao.getBookProgressSnapshot(identity.bookUrl))
            db.bookDao.updateReadProgress(identity.bookUrl, 4, "new title", 30, 12, 70L)
            val newer = checkNotNull(db.bookDao.getBookProgressSnapshot(identity.bookUrl))
            assertEquals(1, db.bookDao.ackBookProgressIfCurrent(newer, 101L))
            db.openHelper.writableDatabase.execSQL("UPDATE books SET customTag='new', customIntro='independent', `group`=7")
            val current = checkNotNull(db.bookDao.getBookProgressSnapshot(identity.bookUrl))
            assertTrue(ReadBookSettingsPersistence.commitCharset(db, identity, "GBK") { true })
            val after = checkNotNull(db.bookDao.getBookProgressSnapshot(identity.bookUrl))
            val book = db.bookDao.getBook(identity.bookUrl)!!
            assertEquals("GBK", book.charset)
            assertEquals("actual-other-config", book.readConfig!!.ttsEngine)
            assertEquals("new", book.customTag)
            assertEquals("independent", book.customIntro)
            assertEquals(7L, book.group)
            assertEquals(4, book.lastCheckCount)
            assertTrue(after.revision > current.revision && current.revision > before.revision)
            assertEquals(current.copy(revision = after.revision), after)
            assertEquals(101L, after.syncTime)
        }
    }
}
