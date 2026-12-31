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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual generated Room DAO and actual production revision initializer/open
 * verifier, isolated synthetic books. No global appDb or cloud operations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BookProgressDurableRoomTest {
    private fun fixture(url: String = "fixture:A") = Book(bookUrl = url, origin = "fixture-source",
        name = "Fixture", author = "", tocUrl = "fixture-toc",
        latestChapterTitle = null, latestChapterTime = 1L, totalChapterNum = 100,
        durChapterTitle = null, durChapterIndex = 20, durChapterPos = 4,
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

    private fun snapshot(d: BookDao, url: String = "fixture:A") =
        checkNotNull(d.getBookProgressSnapshot(url))

    private fun chapter(db: AppDatabase, index: Int, url: String = "fixture:A",
                        title: String = "raw chapter") = BookChapter(
        url = "chapter:$index", title = title, bookUrl = url, index = index)

    private fun proof(d: BookDao, index: Int, title: String = "earlier",
                      max: Int = 100, url: String = "fixture:A") = BookProgressTargetChapterProof(
        checkNotNull(d.getBookProgressTargetChapter(url, index)), title,
        BookProgressPositionKind.TEXT_OFFSET, max)

    @Test fun freshDatabaseExactScopedApplyAndAckPreserveTargetedMetadata() {
        withDb { db ->
            val d = db.bookDao
            d.insertRaw(fixture())
            db.bookChapterDao.insert(chapter(db, 12))
            val old = snapshot(d)
            assertTrue(old.revision > 0 && old.databaseNonce.length == 32)
            db.openHelper.writableDatabase.execSQL(
                "UPDATE books SET customTag='new', `group`=7, customIntro='concurrent', lastCheckCount=9")
            assertEquals(old, snapshot(d))
            val owner = BookProgressLocalOwner()
            val scope = owner.open(old.bookUrl)
            val lease = checkNotNull(owner.capture(scope, old))
            val result = owner.commitLocalProgress(lease,
                BookProgressLocalMutation.Apply(BookProgressLocalPosition("earlier", 12, 3, 20L),
                    100L, BookProgressPullIntent.USER_CONFIRMED_REPLACE, proof(d, 12)), d)
            assertEquals(BookProgressPublicationAdmission.LOCAL_APPLIED, result)
            val applied = d.getBook(old.bookUrl)!!
            assertEquals(12, applied.durChapterIndex)
            assertEquals(3, applied.durChapterPos)
            assertEquals("earlier", applied.durChapterTitle)
            assertEquals(20L, applied.durChapterTime)
            assertEquals(100L, applied.syncTime)
            assertEquals("new", applied.customTag)
            assertEquals(7L, applied.group)
            assertEquals("concurrent", applied.customIntro)
            assertEquals(9, applied.lastCheckCount)
            val current = snapshot(d)
            assertTrue(current.revision > old.revision)
            val ackLease = checkNotNull(owner.capture(scope, current))
            assertEquals(BookProgressPublicationAdmission.LOCAL_APPLIED,
                owner.commitLocalProgress(ackLease, BookProgressLocalMutation.Ack(101L), d))
            val after = snapshot(d)
            assertTrue(after.revision > current.revision)
            assertEquals(current.copy(syncTime = 101L, revision = after.revision), after)
            assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,
                owner.commitLocalProgress(ackLease, BookProgressLocalMutation.Ack(102L), d))
        }
    }

    @Test fun ordinaryProgressAbaAndMetadataFullWriterRevokeOldProof() {
        withDb { db ->
            val d = db.bookDao
            d.insertRaw(fixture())
            db.bookChapterDao.insert(chapter(db, 12))
            val old = snapshot(d)
            val oldProof = proof(d, 12, "old")
            d.updateReadProgress(old.bookUrl, 0, "forward", 30, 5, 80L)
            assertEquals(0, d.applyBookProgressIfCurrent(old, BookProgressLocalPosition("old", 12, 0, 20L), 100L, oldProof))
            d.updateReadProgress(old.bookUrl, 0, null, 20, 4, 50L)
            val aba = snapshot(d)
            assertEquals(old.copy(revision = aba.revision), aba)
            assertTrue(aba.revision > old.revision)
            assertEquals(0, d.ackBookProgressIfCurrent(old, 101L))
            // Whole row writer mentions protected fields even when values unchanged.
            d.updateRaw(d.getBook(old.bookUrl)!!.copy(customTag = "new"))
            assertTrue(snapshot(d).revision > aba.revision)
            assertEquals(0, d.ackBookProgressIfCurrent(aba, 101L))
            assertEquals(99L, snapshot(d).syncTime)
        }
    }

    @Test fun identicalDeleteRecreateAndSameKeyReplaceNeedNewDurableVersion() {
        withDb { db ->
            val d = db.bookDao
            val original = fixture()
            d.insertRaw(original)
            val old = snapshot(d)
            val owner = BookProgressLocalOwner()
            val scope = owner.open(old.bookUrl)
            val lease = checkNotNull(owner.capture(scope, old))
            d.delete(original)
            assertNull(d.getBookProgressSnapshot(old.bookUrl))
            d.insertRaw(original)
            val recreated = snapshot(d)
            assertEquals(old.copy(revision = recreated.revision), recreated)
            assertTrue(recreated.revision > old.revision)
            assertEquals(BookProgressPublicationAdmission.STALE_DURABLE_SNAPSHOT,
                owner.commitLocalProgress(lease, BookProgressLocalMutation.Ack(100L), d))
            d.insertRaw(original) // actual Room REPLACE
            val replaced = snapshot(d)
            assertTrue(replaced.revision > recreated.revision)
            assertEquals(0, d.ackBookProgressIfCurrent(recreated, 101L))
            d.insertRaw(fixture("fixture:B")) // unique name/author conflict removes A
            assertNull(d.getBookProgressSnapshot(old.bookUrl))
            assertTrue(snapshot(d, "fixture:B").revision > replaced.revision)
            assertEquals(0, d.ackBookProgressIfCurrent(replaced, 101L))
        }
    }

    @Test fun catalogInvalidNumberClockAndTransactionRollbackAreNotFalseSuccess() {
        withDb { db ->
            val d = db.bookDao
            val original = fixture()
            d.insertRaw(original)
            val old = snapshot(d)
            d.updateRaw(original.copy(tocUrl = "new-toc", latestChapterTime = 2L))
            assertEquals(0, d.ackBookProgressIfCurrent(old, 100L))
            val current = snapshot(d)
            assertEquals(0, d.ackBookProgressIfCurrent(current, 98L))
            db.bookChapterDao.insert(chapter(db, 21))
            val target = proof(d, 21)
            assertEquals(0, d.applyBookProgressIfCurrent(current, BookProgressLocalPosition("earlier", 100, 0, 20L), 101L, target))
            assertEquals(0, d.applyBookProgressIfCurrent(current, BookProgressLocalPosition("earlier", 21, -1, 20L), 101L, target))
            try {
                db.runInTransaction(Runnable {
                    d.updateReadTime(current.bookUrl, 700L)
                    throw IllegalStateException("synthetic rollback")
                })
                fail("expected rollback")
            } catch (expected: IllegalStateException) {
                assertEquals("synthetic rollback", expected.message)
            }
            assertEquals(current, snapshot(d))
        }
    }

    @Test fun exactChapterChangedMissingWrongSourceAndBoundRejectWithoutBookMutation() {
        withDb { db ->
            val d = db.bookDao
            d.insertRaw(fixture())
            val row = chapter(db, 12)
            db.bookChapterDao.insert(row)
            val captured = snapshot(d)
            val p = proof(d, 12, max = 3)
            val position = BookProgressLocalPosition("earlier", 12, 3, 20L)
            fun apply(target: BookProgressTargetChapterProof = p, pos: BookProgressLocalPosition = position) =
                d.applyBookProgressIfCurrent(captured, pos, 101L, target)
            assertEquals(0, apply(pos = position.copy(chapterPos = 4)))
            assertEquals(0, apply(pos = position.copy(title = "wrong")))
            assertEquals(0, apply(p.copy(chapter = p.chapter.copy(origin = "wrong"))))
            assertEquals(0, apply(p.copy(chapter = p.chapter.copy(bookUrl = "fixture:B"))))
            assertEquals(0, apply(p.copy(chapter = p.chapter.copy(chapterIndex = 13))))
            db.bookChapterDao.update(row.copy(title = "changed", baseUrl = "new source"))
            assertEquals(captured, snapshot(d))
            assertEquals(0, apply())
            db.bookChapterDao.insert(row.copy(url = "different-chapter"))
            assertEquals(0, apply())
            db.openHelper.writableDatabase.execSQL("DELETE FROM chapters WHERE bookUrl='fixture:A'")
            assertNull(d.getBookProgressTargetChapter(captured.bookUrl, 12))
            assertEquals(0, apply())
            assertEquals(captured, snapshot(d))
            // Ack is only the existing exact book receipt, never an attempt to change chapters.
            assertEquals(1, d.ackBookProgressIfCurrent(captured, 101L))
            val after = snapshot(d)
            assertEquals(captured.copy(syncTime = 101L, revision = after.revision), after)
        }
    }

    @Test fun unavailableOrExhaustedCounterPreservesOrdinaryReadingWithoutProof() {
        for (sql in listOf("DELETE FROM book_progress_generation",
            "UPDATE book_progress_generation SET revision=9223372036854775807")) {
            withDb { db ->
                val d = db.bookDao
                d.insertRaw(fixture())
                val old = snapshot(d)
                db.openHelper.writableDatabase.execSQL(sql)
                assertEquals(0, d.ackBookProgressIfCurrent(old, 100L))
                d.updateReadProgress(old.bookUrl, 0, "local", 21, 2, 60L)
                assertEquals(21, d.getBook(old.bookUrl)!!.durChapterIndex)
                assertNull(d.getBookProgressSnapshot(old.bookUrl))
            }
        }
    }

    @Test fun independentRoomConnectionsWithWalRejectEarlierAbaGrant() {
        val context = RuntimeEnvironment.getApplication()
        val file = "progress-durable-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, file)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(callback()).allowMainThreadQueries().build()
        val first = open()
        val executor = Executors.newSingleThreadExecutor()
        try {
            first.bookDao.insertRaw(fixture())
            val captured = snapshot(first.bookDao)
            val other = open()
            try {
                val changed = CountDownLatch(1)
                val job = executor.submit(Callable {
                    other.bookDao.upProgress(captured.bookUrl, 17)
                    other.bookDao.upProgress(captured.bookUrl, captured.durChapterPos)
                    changed.countDown()
                })
                assertTrue(changed.await(10, TimeUnit.SECONDS))
                job.get(10, TimeUnit.SECONDS)
                val now = snapshot(first.bookDao)
                assertEquals(captured.copy(revision = now.revision), now)
                assertTrue(now.revision > captured.revision)
                assertEquals(0, first.bookDao.ackBookProgressIfCurrent(captured, 100L))
                assertEquals(1, first.bookDao.ackBookProgressIfCurrent(now, 100L))
            } finally { other.close() }
        } finally {
            executor.shutdownNow()
            first.close()
            context.deleteDatabase(file)
        }
    }

    @Test fun missingTriggerOnReopenRevokesProofInsteadOfReseeding() {
        val context = RuntimeEnvironment.getApplication()
        val file = "progress-reopen-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, file)
            .addCallback(callback()).allowMainThreadQueries().build()
        try {
            val first = open()
            val captured = try {
                first.bookDao.insertRaw(fixture())
                snapshot(first.bookDao).also {
                    first.openHelper.writableDatabase.execSQL("DROP TRIGGER book_progress_revision_update")
                }
            } finally { first.close() }
            val reopened = open()
            try {
                assertNull(reopened.bookDao.getBookProgressSnapshot(captured.bookUrl))
                assertEquals(0, reopened.bookDao.ackBookProgressIfCurrent(captured, 100L))
                reopened.bookDao.upProgress(captured.bookUrl, 8)
                assertEquals(8, reopened.bookDao.getBook(captured.bookUrl)!!.durChapterPos)
                assertNull(reopened.bookDao.getBookProgressSnapshot(captured.bookUrl))
            } finally { reopened.close() }
            val again = open()
            try { assertNull(again.bookDao.getBookProgressSnapshot(captured.bookUrl)) }
            finally { again.close() }
        } finally { context.deleteDatabase(file) }
    }
}
