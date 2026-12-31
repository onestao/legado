package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.Update
import io.legado.app.constant.BookType
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.BookSource
import io.legado.app.help.book.isNotShelf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

@Dao
interface BookDao {

    fun flowByGroup(groupId: Long): Flow<List<Book>> {
        return when (groupId) {
            BookGroup.IdRoot -> flowRoot()
            BookGroup.IdAll -> flowAll()
            BookGroup.IdLocal -> flowLocal()
            BookGroup.IdAudio -> flowAudio()
            BookGroup.IdNetNone -> flowNetNoGroup()
            BookGroup.IdLocalNone -> flowLocalNoGroup()
            BookGroup.IdVideo -> flowVideo()
            BookGroup.IdError -> flowUpdateError()
            else -> flowByUserGroup(groupId)
        }.map { list ->
            list.filterNot { it.isNotShelf }
        }
    }

    fun flowShelfByGroup(groupId: Long): Flow<List<BookShelfDisplay>> {
        return when (groupId) {
            BookGroup.IdRoot -> flowShelfRoot()
            BookGroup.IdAll -> flowShelfAll()
            BookGroup.IdLocal -> flowShelfLocal()
            BookGroup.IdAudio -> flowShelfAudio()
            BookGroup.IdNetNone -> flowShelfNetNoGroup()
            BookGroup.IdLocalNone -> flowShelfLocalNoGroup()
            BookGroup.IdVideo -> flowShelfVideo()
            BookGroup.IdError -> flowShelfUpdateError()
            else -> flowShelfByUserGroup(groupId)
        }
    }

    @Query(
        """
        select * from books where type & ${BookType.text} > 0
        and type & ${BookType.local} = 0
        and ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        and (select show from book_groups where groupId = ${BookGroup.IdNetNone}) != 1
        """
    )
    fun flowRoot(): Flow<List<Book>>

    @Query("SELECT * FROM books order by durChapterTime desc")
    fun flowAll(): Flow<List<Book>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfAll(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.text}) > 0
        AND (type & ${BookType.local}) = 0
        AND ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        AND (select show from book_groups where groupId = ${BookGroup.IdNetNone}) != 1
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfRoot(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.audio}) > 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfAudio(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.video}) > 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfVideo(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.local}) > 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfLocal(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.audio}) = 0
        AND (type & ${BookType.local}) = 0
        AND (type & ${BookType.video}) = 0
        AND ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfNetNoGroup(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.local}) > 0
        AND ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfLocalNoGroup(): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (`group` & :group) > 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfByUserGroup(group: Long): Flow<List<BookShelfDisplay>>

    @Query(
        """
        SELECT bookUrl, origin, originName, name, author, intro, customIntro, customTag, coverUrl, customCoverUrl,
        type, `group`, latestChapterTitle, latestChapterTime, lastCheckCount, totalChapterNum,
        durChapterTitle, durChapterIndex, durChapterTime, canUpdate, `order`, readConfig
        FROM books
        WHERE (type & ${BookType.notShelf}) = 0
        AND (type & ${BookType.updateError}) > 0
        ORDER BY durChapterTime DESC
        """
    )
    fun flowShelfUpdateError(): Flow<List<BookShelfDisplay>>

    @Query("SELECT bookUrl, name, author, (type & ${BookType.notShelf}) > 0 AS isNotShelf FROM books")
    fun flowShelfIdentities(): Flow<List<BookShelfIdentity>>

    @Query(
        """
        SELECT bookUrl, name, author, origin, originName, coverUrl, customCoverUrl,
        durChapterTime, type FROM books
        WHERE bookUrl IN (:bookUrls)
        """
    )
    fun getDisplayInfosByUrls(bookUrls: List<String>): List<BookDisplayInfo>

    @Query(
        """
        SELECT bookUrl, name, author, origin, originName, coverUrl, customCoverUrl,
        durChapterTime, type FROM books
        WHERE name IN (:names)
        AND bookUrl = (
            SELECT b2.bookUrl FROM books b2
            WHERE b2.name = books.name
            ORDER BY b2.durChapterTime DESC, b2.bookUrl ASC
            LIMIT 1
        )
        """
    )
    fun getLatestDisplayInfosByNames(names: List<String>): List<BookDisplayInfo>

    @Query(
        """
        SELECT bookUrl, name, author, origin, originName, coverUrl, customCoverUrl,
        durChapterTime, type FROM books
        WHERE name like '%'||:key||'%' or author like '%'||:key||'%'
        ORDER BY durChapterTime DESC
        LIMIT :limit
        """
    )
    fun flowSearchDisplayInfos(key: String, limit: Int = 80): Flow<List<BookDisplayInfo>>

    @Query("SELECT * FROM books WHERE type & ${BookType.audio} > 0")
    fun flowAudio(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE type & ${BookType.video} > 0")
    fun flowVideo(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE type & ${BookType.local} > 0")
    fun flowLocal(): Flow<List<Book>>

    @Query(
        """
        select * from books where type & ${BookType.audio} = 0 and type & ${BookType.local} = 0 and type & ${BookType.video} = 0
        and ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        """
    )
    fun flowNetNoGroup(): Flow<List<Book>>

    @Query(
        """
        select * from books where type & ${BookType.local} > 0
        and ((SELECT sum(groupId) FROM book_groups where groupId > 0) & `group`) = 0
        """
    )
    fun flowLocalNoGroup(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE (`group` & :group) > 0")
    fun flowByUserGroup(group: Long): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE name like '%'||:key||'%' or author like '%'||:key||'%'")
    fun flowSearch(key: String): Flow<List<Book>>

    @Query("SELECT * FROM books where type & ${BookType.updateError} > 0 order by durChapterTime desc")
    fun flowUpdateError(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE (`group` & :group) > 0")
    fun getBooksByGroup(group: Long): List<Book>

    @Query("SELECT * FROM books WHERE `name` in (:names)")
    fun findByName(vararg names: String): List<Book>

    @Query("select * from books where originName = :fileName")
    fun getBookByFileName(fileName: String): Book?

    @Query("SELECT * FROM books WHERE bookUrl = :bookUrl")
    fun getBook(bookUrl: String): Book?

    @Query("SELECT * FROM books WHERE bookUrl IN (:bookUrls)")
    fun getBooks(bookUrls: List<String>): List<Book>

    fun getBooksSafe(bookUrls: List<String>, chunkSize: Int = 100): List<Book> {
        if (bookUrls.isEmpty()) return emptyList()
        val bookMap = bookUrls
            .filter { it.isNotBlank() }
            .distinct()
            .chunked(chunkSize)
            .flatMap { getBooks(it) }
            .associateBy { it.bookUrl }
        return bookUrls.mapNotNull { bookMap[it] }
    }

    @Query("SELECT * FROM books WHERE name = :name and author = :author")
    fun getBook(name: String, author: String): Book?


    @Query("""select distinct bs.* from books, book_sources bs 
        where origin == bookSourceUrl and origin not like '${BookType.localTag}%' 
        and origin not like '${BookType.webDavTag}%'""")
    fun getAllUseBookSource(): List<BookSource>

    @Query("SELECT * FROM books WHERE name = :name and origin = :origin")
    fun getBookByOrigin(name: String, origin: String): Book?

    @get:Query("select count(bookUrl) from books where (SELECT sum(groupId) FROM book_groups)")
    val noGroupSize: Int

    @get:Query("SELECT * FROM books where type & ${BookType.local} = 0")
    val webBooks: List<Book>

    @get:Query("SELECT * FROM books where type & ${BookType.local} = 0 and canUpdate = 1")
    val hasUpdateBooks: List<Book>

    @get:Query(
        """
        SELECT bookUrl, origin, type, totalChapterNum, durChapterIndex, readConfig
        FROM books
        WHERE type & ${BookType.local} = 0
        AND canUpdate = 1
        """
    )
    val updateBookInfos: List<BookUpdateInfo>

    @Query("SELECT bookUrl, readConfig FROM books ORDER BY bookUrl")
    fun restoreRouteSnapshot(): List<BookRestoreRouteSnapshot>

    @get:Query("SELECT * FROM books")
    val all: List<Book>

    @Query("SELECT * FROM books where type & :type > 0 and type & ${BookType.local} = 0")
    fun getByTypeOnLine(type: Int): List<Book>

    @get:Query("SELECT * FROM books where type & ${BookType.text} > 0 ORDER BY durChapterTime DESC limit 1")
    val lastReadBook: Book?

    @get:Query("SELECT bookUrl FROM books")
    val allBookUrls: List<String>

    @get:Query("SELECT bookUrl, name, author, customTag, type, `group` FROM books")
    val allTagInfos: List<BookTagInfo>

    @get:Query("SELECT COUNT(*) FROM books")
    val allBookCount: Int

    @get:Query("select min(`order`) from books")
    val minOrder: Int

    @get:Query("select max(`order`) from books")
    val maxOrder: Int

    @Query("select exists(select 1 from books where bookUrl = :bookUrl)")
    fun has(bookUrl: String): Boolean

    @Query("select exists(select 1 from books where name = :name and author = :author)")
    fun has(name: String, author: String): Boolean

    @Query(
        """select exists(select 1 from books where type & ${BookType.local} > 0 
        and (originName = :fileName or (origin != '${BookType.localTag}' and origin like '%' || :fileName)))"""
    )
    fun hasFile(fileName: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertRaw(vararg book: Book)

    @Update
    fun updateRaw(vararg book: Book)

    @Transaction
    fun insert(vararg book: Book) {
        book.forEach { it.sanitizeForStorage() }
        insertRaw(*book)
    }

    @Transaction
    fun update(vararg book: Book) {
        book.forEach { it.sanitizeForStorage() }
        updateRaw(*book)
    }

    @Delete
    fun delete(vararg book: Book)

    @Query("delete from books where bookUrl = :bookUrl and type & ${BookType.notShelf} > 0")
    fun deleteIfNotShelf(bookUrl: String): Int

    /**
     * Drop the temporary rows for one book identity within a single source.
     *
     * A source may derive an unstable [Book.bookUrl], so the row written when the reader
     * opened the book is not always the row [deleteIfNotShelf] targets on exit; the
     * leftover then surfaces as a book the reader never added. Scoping to `origin` keeps
     * a same-titled book from another source out of it, and the notShelf predicate means
     * a book that really is on the shelf can never be removed here.
     */
    @Query(
        """
        delete from books
        where name = :name and author = :author and origin = :origin
          and type & ${BookType.notShelf} > 0
        """
    )
    fun deleteTempByIdentity(name: String, author: String, origin: String): Int

    @Transaction
    fun replace(oldBook: Book, newBook: Book) {
        newBook.sanitizeForStorage()
        delete(oldBook)
        insertRaw(newBook)
    }

    @Query("update books set durChapterPos = :pos where bookUrl = :bookUrl")
    fun upProgress(bookUrl: String, pos: Int)

    /**
     * Stamp the last-read time without rewriting the row. A whole-row update would carry
     * whatever `type` the in-memory copy holds, which can undo a concurrent shelf-state
     * change made through another screen.
     */
    @Query("update books set durChapterTime = :time where bookUrl = :bookUrl")
    fun updateReadTime(bookUrl: String, time: Long)

    @Query(
        """
        update books set
        lastCheckCount = :lastCheckCount,
        durChapterTitle = :durChapterTitle,
        durChapterIndex = :durChapterIndex,
        durChapterPos = :durChapterPos,
        durChapterTime = :durChapterTime
        where bookUrl = :bookUrl
        """
    )
    fun updateReadProgress(
        bookUrl: String,
        lastCheckCount: Int,
        durChapterTitle: String?,
        durChapterIndex: Int,
        durChapterPos: Int,
        durChapterTime: Long
    )

    /**
     * Exact persisted position and database-owned incarnation token from one
     * statement. Rowid is only supplemental; the monotone revision + nonce
     * is the durable authority. Missing/disabled evidence returns no snapshot.
     */
    @Query(
        """
        SELECT b.rowid AS rowId, b.bookUrl, b.origin, b.originName, b.name, b.author, b.tocUrl,
               b.latestChapterTitle, b.latestChapterTime, b.totalChapterNum,
               b.durChapterTitle, b.durChapterIndex, b.durChapterPos, b.durChapterTime,
               b.durVolumeIndex, b.chapterInVolumeIndex, b.syncTime,
               g.databaseNonce, v.revision
        FROM books b
        JOIN book_progress_row_versions v ON v.bookUrl=b.bookUrl
        JOIN book_progress_generation g ON g.id=0
        WHERE b.bookUrl = :bookUrl AND g.enabled=1
          AND length(g.databaseNonce)=32 AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
          AND typeof(g.revision)='integer' AND g.revision>=0 AND g.revision<9223372036854775807
          AND typeof(v.revision)='integer' AND v.revision>=0 AND v.revision<=g.revision
        """
    )
    fun getBookProgressSnapshot(bookUrl: String): BookProgressDurableSnapshot?

    /** Exact current local catalog target, not a title/index fallback or a remote edition proof.
     * Read all structural identity fields and the current book incarnation in one statement. */
    @Query(
        """
        SELECT c.bookUrl, c.`index` AS chapterIndex, c.url AS rawUrl, c.title AS rawTitle,
            c.baseUrl, c.isVolume, c.isVip, c.isPay, c.resourceUrl, c.tag,
            c.start, c.end, c.startFragmentId, c.endFragmentId, c.variable,
            b.origin, b.tocUrl, g.databaseNonce, v.revision
        FROM chapters c JOIN books b ON b.bookUrl=c.bookUrl
        JOIN book_progress_row_versions v ON v.bookUrl=b.bookUrl
        JOIN book_progress_generation g ON g.id=0
        WHERE c.bookUrl=:bookUrl AND c.`index`=:chapterIndex
          AND g.enabled=1 AND length(g.databaseNonce)=32 AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
          AND typeof(g.revision)='integer' AND g.revision>=0 AND g.revision<9223372036854775807
          AND typeof(v.revision)='integer' AND v.revision>=0 AND v.revision<=g.revision
        """
    )
    fun getBookProgressTargetChapter(bookUrl: String, chapterIndex: Int): BookProgressTargetChapter?

    /** Atomic durable CAS. Caller must also hold the exact live route lease and verified receipt.
     * Compare exact chapter again inside this UPDATE; never substitute title/index alone. */
    @Query(
        """
        UPDATE books SET durChapterTitle = :newDurChapterTitle,
            durChapterIndex = :newDurChapterIndex, durChapterPos = :newDurChapterPos,
            durChapterTime = :newDurChapterTime, syncTime = :newSyncTime
        WHERE rowid = :expectedRowId
          AND bookUrl = :expectedBookUrl
          AND origin = :expectedOrigin
          AND originName = :expectedOriginName
          AND name = :expectedName
          AND author = :expectedAuthor
          AND tocUrl = :expectedTocUrl
          AND latestChapterTitle IS :expectedLatestChapterTitle
          AND latestChapterTime = :expectedLatestChapterTime
          AND totalChapterNum = :expectedTotalChapterNum
          AND durChapterTitle IS :expectedDurChapterTitle
          AND durChapterIndex = :expectedDurChapterIndex
          AND durChapterPos = :expectedDurChapterPos
          AND durChapterTime = :expectedDurChapterTime
          AND durVolumeIndex = :expectedDurVolumeIndex
          AND chapterInVolumeIndex = :expectedChapterInVolumeIndex
          AND syncTime = :expectedSyncTime
          AND rowid > 0 AND trim(bookUrl) != '' AND trim(origin) != '' AND trim(name) != ''
          AND latestChapterTime >= 0 AND totalChapterNum >= 0 AND durChapterIndex >= 0 AND durChapterPos >= 0
          AND durChapterTime >= 0 AND syncTime >= 0 AND durVolumeIndex >= 0
          AND chapterInVolumeIndex >= 0
          AND (totalChapterNum = 0 OR durChapterIndex < totalChapterNum)
          AND :newSyncTime > 0 AND :newSyncTime >= syncTime
          AND EXISTS (
            SELECT 1 FROM book_progress_row_versions v
            JOIN book_progress_generation g ON g.id=0
            WHERE v.bookUrl=books.bookUrl AND v.revision=:expectedRevision
              AND g.databaseNonce=:expectedDatabaseNonce AND g.enabled=1
              AND length(g.databaseNonce)=32 AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
              AND typeof(g.revision)='integer' AND g.revision>=0 AND g.revision<9223372036854775807
              AND typeof(v.revision)='integer' AND v.revision>=0 AND v.revision<=g.revision
          )
          AND :newDurChapterIndex >= 0 AND :newDurChapterIndex < totalChapterNum
          AND :newDurChapterPos >= 0 AND :newDurChapterTime >= 0
          AND :targetBookUrl=bookUrl AND :targetChapterIndex=:newDurChapterIndex
          AND :targetOrigin=origin AND :targetTocUrl=tocUrl
          AND :targetDatabaseNonce=:expectedDatabaseNonce AND :targetRevision=:expectedRevision
          AND trim(:targetRawUrl)!='' AND trim(:targetRawTitle)!=''
          AND :targetIsVolume=0
          AND (:targetStart IS NULL OR :targetStart>=0)
          AND (:targetEnd IS NULL OR :targetEnd>=0)
          AND (:targetStart IS NULL OR :targetEnd IS NULL OR :targetStart<=:targetEnd)
          AND trim(:validatedProgressTitle)!='' AND :newDurChapterTitle=:validatedProgressTitle
          AND :maxPositionInclusive>=0 AND :newDurChapterPos<=:maxPositionInclusive
          AND EXISTS (
            SELECT 1 FROM chapters c
            WHERE c.bookUrl=books.bookUrl AND c.`index`=:targetChapterIndex
              AND c.url=:targetRawUrl AND c.title=:targetRawTitle AND c.baseUrl=:targetBaseUrl
              AND c.isVolume=0 AND c.isVip=:targetIsVip AND c.isPay=:targetIsPay
              AND c.resourceUrl IS :targetResourceUrl AND c.tag IS :targetTag
              AND c.start IS :targetStart AND c.end IS :targetEnd
              AND c.startFragmentId IS :targetStartFragmentId AND c.endFragmentId IS :targetEndFragmentId
              AND c.variable IS :targetVariable
          )
        """
    )
    fun applyBookProgressIfCurrent(
        expectedRowId: Long,
        expectedBookUrl: String,
        expectedOrigin: String,
        expectedOriginName: String,
        expectedName: String,
        expectedAuthor: String,
        expectedTocUrl: String,
        expectedLatestChapterTitle: String?,
        expectedLatestChapterTime: Long,
        expectedTotalChapterNum: Int,
        expectedDurChapterTitle: String?,
        expectedDurChapterIndex: Int,
        expectedDurChapterPos: Int,
        expectedDurChapterTime: Long,
        expectedDurVolumeIndex: Int,
        expectedChapterInVolumeIndex: Int,
        expectedSyncTime: Long,
        expectedDatabaseNonce: String,
        expectedRevision: Long,
        newDurChapterTitle: String?,
        newDurChapterIndex: Int,
        newDurChapterPos: Int,
        newDurChapterTime: Long,
        newSyncTime: Long,
        targetBookUrl: String,
        targetChapterIndex: Int,
        targetRawUrl: String,
        targetRawTitle: String,
        targetBaseUrl: String,
        targetIsVolume: Boolean,
        targetIsVip: Boolean,
        targetIsPay: Boolean,
        targetResourceUrl: String?,
        targetTag: String?,
        targetStart: Long?,
        targetEnd: Long?,
        targetStartFragmentId: String?,
        targetEndFragmentId: String?,
        targetVariable: String?,
        targetOrigin: String,
        targetTocUrl: String,
        targetDatabaseNonce: String,
        targetRevision: Long,
        validatedProgressTitle: String,
        maxPositionInclusive: Int,
    ): Int

    /** Ack stamps only the exact compared incarnation and position clock; no other column. */
    @Query(
        """
        UPDATE books SET syncTime = :newSyncTime
        WHERE rowid = :expectedRowId
          AND bookUrl = :expectedBookUrl
          AND origin = :expectedOrigin
          AND originName = :expectedOriginName
          AND name = :expectedName
          AND author = :expectedAuthor
          AND tocUrl = :expectedTocUrl
          AND latestChapterTitle IS :expectedLatestChapterTitle
          AND latestChapterTime = :expectedLatestChapterTime
          AND totalChapterNum = :expectedTotalChapterNum
          AND durChapterTitle IS :expectedDurChapterTitle
          AND durChapterIndex = :expectedDurChapterIndex
          AND durChapterPos = :expectedDurChapterPos
          AND durChapterTime = :expectedDurChapterTime
          AND durVolumeIndex = :expectedDurVolumeIndex
          AND chapterInVolumeIndex = :expectedChapterInVolumeIndex
          AND syncTime = :expectedSyncTime
          AND rowid > 0 AND trim(bookUrl) != '' AND trim(origin) != '' AND trim(name) != ''
          AND latestChapterTime >= 0 AND totalChapterNum >= 0 AND durChapterIndex >= 0 AND durChapterPos >= 0
          AND durChapterTime >= 0 AND syncTime >= 0 AND durVolumeIndex >= 0
          AND chapterInVolumeIndex >= 0
          AND (totalChapterNum = 0 OR durChapterIndex < totalChapterNum)
          AND :newSyncTime > 0 AND :newSyncTime >= syncTime
          AND EXISTS (
            SELECT 1 FROM book_progress_row_versions v
            JOIN book_progress_generation g ON g.id=0
            WHERE v.bookUrl=books.bookUrl AND v.revision=:expectedRevision
              AND g.databaseNonce=:expectedDatabaseNonce AND g.enabled=1
              AND length(g.databaseNonce)=32 AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
              AND typeof(g.revision)='integer' AND g.revision>=0 AND g.revision<9223372036854775807
              AND typeof(v.revision)='integer' AND v.revision>=0 AND v.revision<=g.revision
          )
        """
    )
    fun ackBookProgressIfCurrent(
        expectedRowId: Long,
        expectedBookUrl: String,
        expectedOrigin: String,
        expectedOriginName: String,
        expectedName: String,
        expectedAuthor: String,
        expectedTocUrl: String,
        expectedLatestChapterTitle: String?,
        expectedLatestChapterTime: Long,
        expectedTotalChapterNum: Int,
        expectedDurChapterTitle: String?,
        expectedDurChapterIndex: Int,
        expectedDurChapterPos: Int,
        expectedDurChapterTime: Long,
        expectedDurVolumeIndex: Int,
        expectedChapterInVolumeIndex: Int,
        expectedSyncTime: Long,
        expectedDatabaseNonce: String,
        expectedRevision: Long,
        newSyncTime: Long,
    ): Int

    /** Convenience mapping to the exact durable compare. No ordinary caller is enabled here. */
    fun applyBookProgressIfCurrent(
        expected: BookProgressDurableSnapshot,
        position: BookProgressLocalPosition,
        newSyncTime: Long,
        targetProof: BookProgressTargetChapterProof,
    ): Int = applyBookProgressIfCurrent(
        expectedRowId = expected.rowId,
        expectedBookUrl = expected.bookUrl,
        expectedOrigin = expected.origin,
        expectedOriginName = expected.originName,
        expectedName = expected.name,
        expectedAuthor = expected.author,
        expectedTocUrl = expected.tocUrl,
        expectedLatestChapterTitle = expected.latestChapterTitle,
        expectedLatestChapterTime = expected.latestChapterTime,
        expectedTotalChapterNum = expected.totalChapterNum,
        expectedDurChapterTitle = expected.durChapterTitle,
        expectedDurChapterIndex = expected.durChapterIndex,
        expectedDurChapterPos = expected.durChapterPos,
        expectedDurChapterTime = expected.durChapterTime,
        expectedDurVolumeIndex = expected.durVolumeIndex,
        expectedChapterInVolumeIndex = expected.chapterInVolumeIndex,
        expectedSyncTime = expected.syncTime,
        expectedDatabaseNonce = expected.databaseNonce,
        expectedRevision = expected.revision,
        newDurChapterTitle = position.title,
        newDurChapterIndex = position.chapterIndex,
        newDurChapterPos = position.chapterPos,
        newDurChapterTime = position.chapterTime,
        newSyncTime = newSyncTime,
        targetBookUrl = targetProof.chapter.bookUrl,
        targetChapterIndex = targetProof.chapter.chapterIndex,
        targetRawUrl = targetProof.chapter.rawUrl,
        targetRawTitle = targetProof.chapter.rawTitle,
        targetBaseUrl = targetProof.chapter.baseUrl,
        targetIsVolume = targetProof.chapter.isVolume,
        targetIsVip = targetProof.chapter.isVip,
        targetIsPay = targetProof.chapter.isPay,
        targetResourceUrl = targetProof.chapter.resourceUrl,
        targetTag = targetProof.chapter.tag,
        targetStart = targetProof.chapter.start,
        targetEnd = targetProof.chapter.end,
        targetStartFragmentId = targetProof.chapter.startFragmentId,
        targetEndFragmentId = targetProof.chapter.endFragmentId,
        targetVariable = targetProof.chapter.variable,
        targetOrigin = targetProof.chapter.origin,
        targetTocUrl = targetProof.chapter.tocUrl,
        targetDatabaseNonce = targetProof.chapter.databaseNonce,
        targetRevision = targetProof.chapter.revision,
        validatedProgressTitle = targetProof.validatedProgressTitle,
        maxPositionInclusive = targetProof.maxPositionInclusive,
    )

    fun ackBookProgressIfCurrent(expected: BookProgressDurableSnapshot, newSyncTime: Long): Int =
        ackBookProgressIfCurrent(
            expectedRowId = expected.rowId,
            expectedBookUrl = expected.bookUrl,
            expectedOrigin = expected.origin,
            expectedOriginName = expected.originName,
            expectedName = expected.name,
            expectedAuthor = expected.author,
            expectedTocUrl = expected.tocUrl,
            expectedLatestChapterTitle = expected.latestChapterTitle,
            expectedLatestChapterTime = expected.latestChapterTime,
            expectedTotalChapterNum = expected.totalChapterNum,
            expectedDurChapterTitle = expected.durChapterTitle,
            expectedDurChapterIndex = expected.durChapterIndex,
            expectedDurChapterPos = expected.durChapterPos,
            expectedDurChapterTime = expected.durChapterTime,
            expectedDurVolumeIndex = expected.durVolumeIndex,
            expectedChapterInVolumeIndex = expected.chapterInVolumeIndex,
            expectedSyncTime = expected.syncTime,
            expectedDatabaseNonce = expected.databaseNonce,
            expectedRevision = expected.revision,
            newSyncTime = newSyncTime,
        )

    /** True only if the local revision allocator itself cannot admit a durable write.
     * Not a proof that this book still exists or that a legacy queued save is safe. */
    @Query(
        """
        SELECT NOT EXISTS (
            SELECT 1 FROM book_progress_generation g
            WHERE g.id=0 AND g.enabled=1 AND length(g.databaseNonce)=32
              AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
              AND typeof(g.revision)='integer' AND g.revision>=0
              AND g.revision<9223372036854775806
        )
        """
    )
    fun isOrdinaryProgressAllocatorUnavailable(): Boolean

    /** Local reader intent only: exact book incarnation + prior position, preserve syncTime
     * and all unrelated columns. No remote receipt/title/edition invented. */
    @Query(
        """
        UPDATE books SET durChapterTitle = :newDurChapterTitle,
            durChapterIndex = :newDurChapterIndex, durChapterPos = :newDurChapterPos,
            durChapterTime = :newDurChapterTime, lastCheckCount = :newLastCheckCount
        WHERE rowid = :expectedRowId
          AND bookUrl = :expectedBookUrl
          AND origin = :expectedOrigin
          AND originName = :expectedOriginName
          AND name = :expectedName
          AND author = :expectedAuthor
          AND tocUrl = :expectedTocUrl
          AND latestChapterTitle IS :expectedLatestChapterTitle
          AND latestChapterTime = :expectedLatestChapterTime
          AND totalChapterNum = :expectedTotalChapterNum
          AND durChapterTitle IS :expectedDurChapterTitle
          AND durChapterIndex = :expectedDurChapterIndex
          AND durChapterPos = :expectedDurChapterPos
          AND durChapterTime = :expectedDurChapterTime
          AND durVolumeIndex = :expectedDurVolumeIndex
          AND chapterInVolumeIndex = :expectedChapterInVolumeIndex
          AND syncTime = :expectedSyncTime
          AND rowid > 0 AND trim(bookUrl) != '' AND trim(origin) != ''
          AND :newDurChapterIndex>=0 AND :newDurChapterPos>=0 AND :newDurChapterTime>=0
          AND :newLastCheckCount>=0
          AND EXISTS (
            SELECT 1 FROM book_progress_row_versions v
            JOIN book_progress_generation g ON g.id=0
            WHERE v.bookUrl=books.bookUrl AND v.revision=:expectedRevision
              AND g.databaseNonce=:expectedDatabaseNonce AND g.enabled=1
              AND length(g.databaseNonce)=32 AND g.databaseNonce NOT GLOB '*[^0-9a-f]*'
              AND typeof(g.revision)='integer' AND g.revision>=0 AND g.revision<9223372036854775806
              AND typeof(v.revision)='integer' AND v.revision>=0 AND v.revision<=g.revision
          )
        """
    )
    fun updateOrdinaryProgressIfCurrent(
        expectedRowId: Long,
        expectedBookUrl: String,
        expectedOrigin: String,
        expectedOriginName: String,
        expectedName: String,
        expectedAuthor: String,
        expectedTocUrl: String,
        expectedLatestChapterTitle: String?,
        expectedLatestChapterTime: Long,
        expectedTotalChapterNum: Int,
        expectedDurChapterTitle: String?,
        expectedDurChapterIndex: Int,
        expectedDurChapterPos: Int,
        expectedDurChapterTime: Long,
        expectedDurVolumeIndex: Int,
        expectedChapterInVolumeIndex: Int,
        expectedSyncTime: Long,
        expectedDatabaseNonce: String,
        expectedRevision: Long,
        newDurChapterTitle: String?,
        newDurChapterIndex: Int,
        newDurChapterPos: Int,
        newDurChapterTime: Long,
        newLastCheckCount: Int,
    ): Int

    /** Same Room transaction: compare and write exactly one row, then capture real postimage.
     * Missing/ambiguous postimage throws to roll back, never returns false local success.
     * Caller invokes on IO outside a preexisting transaction or external owner lock. */
    @Transaction
    fun commitOrdinaryLocalProgress(
        expected: BookProgressDurableSnapshot,
        position: BookProgressLocalPosition,
        lastCheckCount: Int = 0,
    ): BookProgressOrdinaryReceipt? {
        if (!isOrdinaryProgressIdentityUsable(expected) ||
            !isOrdinaryProgressPositionUsable(position, lastCheckCount)) return null
        val affected = updateOrdinaryProgressIfCurrent(
            expectedRowId = expected.rowId,
            expectedBookUrl = expected.bookUrl,
            expectedOrigin = expected.origin,
            expectedOriginName = expected.originName,
            expectedName = expected.name,
            expectedAuthor = expected.author,
            expectedTocUrl = expected.tocUrl,
            expectedLatestChapterTitle = expected.latestChapterTitle,
            expectedLatestChapterTime = expected.latestChapterTime,
            expectedTotalChapterNum = expected.totalChapterNum,
            expectedDurChapterTitle = expected.durChapterTitle,
            expectedDurChapterIndex = expected.durChapterIndex,
            expectedDurChapterPos = expected.durChapterPos,
            expectedDurChapterTime = expected.durChapterTime,
            expectedDurVolumeIndex = expected.durVolumeIndex,
            expectedChapterInVolumeIndex = expected.chapterInVolumeIndex,
            expectedSyncTime = expected.syncTime,
            expectedDatabaseNonce = expected.databaseNonce,
            expectedRevision = expected.revision,
            newDurChapterTitle = position.title,
            newDurChapterIndex = position.chapterIndex,
            newDurChapterPos = position.chapterPos,
            newDurChapterTime = position.chapterTime,
            newLastCheckCount = lastCheckCount,
        )
        if (affected == 0) return null
        check(affected == 1) { "Unexpected ordinary progress affected count" }
        val after = checkNotNull(getBookProgressSnapshot(expected.bookUrl)) {
            "Ordinary progress durable postimage unavailable"
        }
        return BookProgressOrdinaryReceipt(expected, position, lastCheckCount, after).also {
            check(it.hasExactPostimage()) { "Ordinary progress postimage mismatch" }
        }
    }

    // Only replace readConfig; never write a stale full Book when changing its voice.
    @TypeConverters(Book.Converters::class)
    @Query("UPDATE books SET readConfig = :config WHERE bookUrl = :bookUrl")
    fun updateReadConfigForSpeech(bookUrl: String, config: Book.ReadConfig?): Int

    @Query("update books set customTag = :customTag where bookUrl = :bookUrl")
    fun updateCustomTag(bookUrl: String, customTag: String?)

    @Query("update books set `group` = :newGroupId where `group` = :oldGroupId")
    fun upGroup(oldGroupId: Long, newGroupId: Long)

    @Query("update books set `group` = `group` - :group where `group` & :group > 0")
    fun removeGroup(group: Long)

    @Query("delete from books where type & ${BookType.notShelf} > 0")
    fun deleteNotShelfBook()
}

data class BookShelfIdentity(
    val bookUrl: String,
    val name: String,
    val author: String,
    val isNotShelf: Boolean
)

data class BookTagInfo(
    val bookUrl: String,
    val name: String,
    val author: String,
    val customTag: String?,
    val type: Int,
    val group: Long
)

@TypeConverters(Book.Converters::class)
data class BookUpdateInfo(
    val bookUrl: String,
    val origin: String,
    val type: Int,
    val totalChapterNum: Int,
    val durChapterIndex: Int,
    val readConfig: Book.ReadConfig?
) {
    val isLocal: Boolean
        get() {
            if (type == 0) {
                return origin == BookType.localTag || origin.startsWith(BookType.webDavTag)
            }
            return type and BookType.local > 0
        }

    fun getUnreadChapterNum(): Int {
        val config = readConfig ?: return max(totalChapterNum - durChapterIndex - 1, 0)
        if (!config.readSimulating) {
            return max(totalChapterNum - durChapterIndex - 1, 0)
        }
        val startDate = config.startDate ?: return max(totalChapterNum - durChapterIndex - 1, 0)
        val daysPassed = ChronoUnit.DAYS.between(startDate, LocalDate.now()).toInt() + 1
        val chaptersToUnlock =
            max(0, (config.startChapter ?: 0) + (daysPassed * config.dailyChapters))
        return max(min(totalChapterNum, chaptersToUnlock) - durChapterIndex - 1, 0)
    }
}

@TypeConverters(Book.Converters::class)
data class BookShelfDisplay(
    val bookUrl: String,
    val origin: String,
    val originName: String,
    val name: String,
    val author: String,
    val intro: String?,
    val customIntro: String?,
    val customTag: String?,
    val coverUrl: String?,
    val customCoverUrl: String?,
    val type: Int,
    val group: Long,
    val latestChapterTitle: String?,
    val latestChapterTime: Long,
    val lastCheckCount: Int,
    val totalChapterNum: Int,
    val durChapterTitle: String?,
    val durChapterIndex: Int,
    val durChapterTime: Long,
    val canUpdate: Boolean,
    val order: Int,
    val readConfig: Book.ReadConfig?
) {
    val isLocal: Boolean
        get() {
            if (type == 0) {
                return origin == BookType.localTag || origin.startsWith(BookType.webDavTag)
            }
            return type and BookType.local > 0
        }

    val isAudio: Boolean
        get() = type and BookType.audio > 0

    val isVideo: Boolean
        get() = type and BookType.video > 0

    val isImage: Boolean
        get() = type and BookType.image > 0

    fun getDisplayCover(): String? {
        return if (customCoverUrl.isNullOrEmpty()) coverUrl else customCoverUrl
    }

    fun getDisplayIntro(): String? {
        return if (customIntro.isNullOrEmpty()) intro else customIntro
    }

    fun getUnreadChapterNum(): Int {
        return max(simulatedTotalChapterNum() - durChapterIndex - 1, 0)
    }

    private fun simulatedTotalChapterNum(): Int {
        val config = readConfig ?: return totalChapterNum
        if (!config.readSimulating) {
            return totalChapterNum
        }
        val startDate = config.startDate ?: return totalChapterNum
        val daysPassed = ChronoUnit.DAYS.between(startDate, LocalDate.now()).toInt() + 1
        val chaptersToUnlock =
            max(0, (config.startChapter ?: 0) + (daysPassed * config.dailyChapters))
        return min(totalChapterNum, chaptersToUnlock)
    }

    fun toMinimalBook(): Book {
        return Book(
            bookUrl = bookUrl,
            origin = origin,
            originName = originName,
            name = name,
            author = author,
            customTag = customTag,
            coverUrl = coverUrl,
            customCoverUrl = customCoverUrl,
            type = type,
            group = group,
            latestChapterTitle = latestChapterTitle,
            latestChapterTime = latestChapterTime,
            lastCheckCount = lastCheckCount,
            totalChapterNum = totalChapterNum,
            durChapterTitle = durChapterTitle,
            durChapterIndex = durChapterIndex,
            durChapterTime = durChapterTime,
            canUpdate = canUpdate,
            order = order,
            readConfig = readConfig
        )
    }
}

data class BookDisplayInfo(
    val bookUrl: String,
    val name: String,
    val author: String,
    val origin: String,
    val originName: String,
    val coverUrl: String?,
    val customCoverUrl: String?,
    val durChapterTime: Long,
    val type: Int
) {
    fun toBook(): Book {
        return Book(
            bookUrl = bookUrl,
            name = name,
            author = author,
            origin = origin,
            originName = originName,
            coverUrl = coverUrl,
            customCoverUrl = customCoverUrl,
            durChapterTime = durChapterTime,
            type = type
        )
    }
}

/** Read-only projection for restore identity and stale-preview checks. */
@TypeConverters(Book.Converters::class)
data class BookRestoreRouteSnapshot(val bookUrl: String, val readConfig: Book.ReadConfig?)
