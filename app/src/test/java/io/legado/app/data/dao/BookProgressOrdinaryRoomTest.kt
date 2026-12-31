package io.legado.app.data.dao

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.legado.app.data.AppDatabase
import io.legado.app.data.BookProgressRevisionSchema
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual generated DAO + revision schema; isolated synthetic data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BookProgressOrdinaryRoomTest {
    private fun fixture() = Book(bookUrl = "fixture:A", origin = "source", name = "fixture",
        author = "", tocUrl = "toc", latestChapterTime = 1L, totalChapterNum = 100,
        durChapterTitle = "old", durChapterIndex = 20, durChapterPos = 5,
        durChapterTime = 50L, syncTime = 99L, lastCheckCount = 2, customTag = "keep")
    private fun callback() = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.initializeFresh(db)
        override fun onOpen(db: SupportSQLiteDatabase) = BookProgressRevisionSchema.verifyOnOpen(db)
    }
    private inline fun withDb(block: (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .addCallback(callback()).allowMainThreadQueries().build()
        try { block(db) } finally { db.close() }
    }
    private fun snapshot(d: BookDao) = checkNotNull(d.getBookProgressSnapshot("fixture:A"))
    private fun pos(index: Int) = BookProgressLocalPosition("title", index, 2, 60L)

    @Test fun targetedRewindSameTransactionPostimageAndNoMetadataOrClockOverwrite() {
        withDb { db ->
            val d = db.bookDao
            d.insertRaw(fixture())
            val captured = snapshot(d)
            assertFalse(d.isOrdinaryProgressAllocatorUnavailable())
            db.openHelper.writableDatabase.execSQL("UPDATE books SET customTag='other', `group`=7, customIntro='keep intro'")
            val r = checkNotNull(d.commitOrdinaryLocalProgress(captured, pos(12), 0))
            assertTrue(r.hasExactPostimage())
            assertEquals(snapshot(d), r.after)
            assertEquals(12, r.after.durChapterIndex)
            assertEquals(99L, r.after.syncTime)
            val current = d.getBook(captured.bookUrl)!!
            assertEquals("other", current.customTag)
            assertEquals("keep intro", current.customIntro)
            assertEquals(7L, current.group)
            assertEquals(0, current.lastCheckCount)
            assertNull(d.commitOrdinaryLocalProgress(captured, pos(14)))
            assertNotNull(d.commitOrdinaryLocalProgress(r.after, pos(21)))
        }
    }

    @Test fun cloudApplyAndAckRejectOlderQueuedOrdinaryIntent() {
        withDb { db ->
            val d = db.bookDao
            d.insertRaw(fixture())
            db.bookChapterDao.insert(BookChapter(url = "fixture:chapter", title = "title",
                bookUrl = "fixture:A", index = 22))
            val old = snapshot(d)
            val chapter = checkNotNull(d.getBookProgressTargetChapter(old.bookUrl, 22))
            val proof = BookProgressTargetChapterProof(chapter, "title", BookProgressPositionKind.TEXT_OFFSET, 4)
            assertEquals(1, d.applyBookProgressIfCurrent(old, pos(22), 100L, proof))
            val cloud = snapshot(d)
            assertNull(d.commitOrdinaryLocalProgress(old, pos(12)))
            assertEquals(cloud, snapshot(d))
            assertEquals(1, d.ackBookProgressIfCurrent(cloud, 101L))
            assertNull(d.commitOrdinaryLocalProgress(cloud, pos(14)))
            val r = checkNotNull(d.commitOrdinaryLocalProgress(snapshot(d), pos(12)))
            assertEquals(101L, r.after.syncTime)
        }
    }

    @Test fun actualAbaSameUrlReplaceAndSourceChangeRejectOldProof() {
        withDb { db ->
            val d = db.bookDao
            val b = fixture()
            d.insertRaw(b)
            val old = snapshot(d)
            d.updateReadProgress(b.bookUrl, 0, "other", 23, 1, 70L)
            d.updateReadProgress(b.bookUrl, 2, "old", 20, 5, 50L)
            assertNull(d.commitOrdinaryLocalProgress(old, pos(12)))
            val a = snapshot(d)
            d.delete(b); d.insertRaw(b)
            assertNull(d.commitOrdinaryLocalProgress(a, pos(12)))
            val recreated = snapshot(d)
            d.insertRaw(b)
            assertNull(d.commitOrdinaryLocalProgress(recreated, pos(12)))
            val replaced = snapshot(d)
            d.updateRaw(b.copy(origin = "different"))
            assertNull(d.commitOrdinaryLocalProgress(replaced, pos(12)))
            assertEquals(20, snapshot(d).durChapterIndex)
        }
    }

    @Test fun unavailableAllocatorDoesNotMintReceiptButLegacyOrdinaryReadingStillWorks() {
        for (sql in listOf("DELETE FROM book_progress_generation",
            "UPDATE book_progress_generation SET enabled=0",
            "UPDATE book_progress_generation SET revision=9223372036854775806")) {
            withDb { db ->
                val d = db.bookDao
                d.insertRaw(fixture())
                val old = snapshot(d)
                db.openHelper.writableDatabase.execSQL(sql)
                assertTrue(d.isOrdinaryProgressAllocatorUnavailable())
                assertNull(d.commitOrdinaryLocalProgress(old, pos(12)))
                assertEquals(20, d.getBook(old.bookUrl)!!.durChapterIndex)
                d.updateReadProgress(old.bookUrl, 0, "legacy", 12, 2, 70L)
                assertEquals(12, d.getBook(old.bookUrl)!!.durChapterIndex)
                assertNull(d.getBookProgressSnapshot(old.bookUrl))
            }
        }
    }

    @Test fun actualIndependentWalConnectionMutationCannotBeOverwrittenByQueuedReceipt() {
        val context = RuntimeEnvironment.getApplication()
        val file = "ordinary-progress-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, file)
            .addCallback(callback()).allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).build()
        val a = open()
        val executor = Executors.newSingleThreadExecutor()
        try {
            a.bookDao.insertRaw(fixture())
            val old = snapshot(a.bookDao)
            val b = open()
            try {
                val won = executor.submit(Callable { b.bookDao.commitOrdinaryLocalProgress(old, pos(23)) })
                    .get(10, TimeUnit.SECONDS)
                assertNotNull(won)
                assertNull(a.bookDao.commitOrdinaryLocalProgress(old, pos(12)))
                assertEquals(23, snapshot(a.bookDao).durChapterIndex)
            } finally { b.close() }
        } finally {
            executor.shutdownNow()
            a.close()
            context.deleteDatabase(file)
        }
    }
}
