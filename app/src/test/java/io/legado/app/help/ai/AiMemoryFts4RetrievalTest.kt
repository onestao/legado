package io.legado.app.help.ai

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.dao.AiMemoryDao
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.ui.main.ai.AiChatMessage
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Production generated Room DAO, private synthetic database; no user memory/network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiMemoryFts4RetrievalTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.aiMemoryDao
    private val ctx = AiMemoryContext(scope = "book", bookKey = "fixture-book", sessionId = "fixture-session")

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun item(id: String, text: String, priority: Int = 1, book: String = ctx.bookKey,
        session: String = ctx.sessionId, scope: String = ctx.scope, fingerprint: String = "fp-$id") =
        AiMemoryItem(memoryId = id, content = text, importance = priority, bookKey = book,
            sessionId = session, scope = scope, fingerprint = fingerprint, updatedAt = 1)

    private fun fragment(id: String, text: String, priority: Int = 1, book: String = ctx.bookKey,
        session: String = ctx.sessionId, scope: String = ctx.scope, hash: String = "hash-$id") =
        AiMemoryFragment(fragmentId = id, content = text, importance = priority, bookKey = book,
            sessionId = session, scope = scope, contentHash = hash, updatedAt = 1)

    private fun messages(text: String) = listOf(AiChatMessage(role = AiChatMessage.Role.USER, content = text))

    @Test fun generatedDaoAndRetrieverFindRareHitBeyondFirst80() {
        db.runInTransaction {
            repeat(90) {
                dao.upsertItemWithFts(item("ordinary-$it", "unrelated", 99))
                dao.upsertFragmentWithFts(fragment("ordinary-$it", "unrelated", 99))
            }
            dao.upsertItemWithFts(item("rare", "sword alpha"))
            dao.upsertFragmentWithFts(fragment("rare", "sword alpha"))
            // Same term outside the requested book, session and scope.
            for ((id, book, session) in listOf(
                Triple("other-book", "other", ctx.sessionId),
                Triple("other-session", ctx.bookKey, "other")
            )) {
                dao.upsertItemWithFts(item(id, "alpha", 100, book, session))
                dao.upsertFragmentWithFts(fragment(id, "alpha", 100, book, session))
            }
            dao.upsertItemWithFts(item("other-scope", "alpha", 100, scope = "character"))
            dao.upsertFragmentWithFts(fragment("other-scope", "alpha", 100, scope = "character"))
            dao.upsertItemWithFts(item("global", "alpha", 5, "", "", "global"))
            dao.upsertFragmentWithFts(fragment("global", "alpha", 5, "", "", "global"))
            // Legacy duplicated FTS rows must not consume the caller's SQL limit.
            dao.upsertItemFts("global", "", "", "", "alpha")
            dao.upsertFragmentFts("global", "", "alpha", "")
        }
        assertFalse(dao.candidateItems(ctx.scope, ctx.bookKey, ctx.sessionId).any { it.memoryId == "rare" })
        assertFalse(dao.candidateFragments(ctx.scope, ctx.bookKey, ctx.sessionId).any { it.fragmentId == "rare" })
        assertEquals(listOf("global", "rare"),
            dao.searchItems("\"alpha\"", ctx.scope, ctx.bookKey, ctx.sessionId, 2).map { it.memoryId })
        assertEquals(listOf("global", "rare"),
            dao.searchFragments("\"alpha\"", ctx.scope, ctx.bookKey, ctx.sessionId, 2).map { it.fragmentId })
        assertEquals("global", dao.searchItems("\"alpha\"", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().memoryId)
        assertEquals("global", dao.searchFragments("\"alpha\"", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().fragmentId)
        val errors = mutableListOf<String>()
        val result = AiMemoryRetriever.retrieveWithDao(dao, ctx, messages("alpha"), 2, { errors.add(it) })
        assertTrue(errors.isEmpty())
        assertEquals(setOf("global", "rare"), result.items.map { it.memoryId }.toSet())
        assertEquals(setOf("global", "rare"), result.fragments.map { it.fragmentId }.toSet())
        assertTrue(checkNotNull(dao.item("rare")).lastUsedAt > 0L)
        assertTrue(checkNotNull(dao.fragment("rare")).lastUsedAt > 0L)
        assertEquals(0L, checkNotNull(dao.item("ordinary-0")).lastUsedAt)
        assertEquals(0L, checkNotNull(dao.fragment("ordinary-0")).lastUsedAt)
        // Empty filter arguments retain the pre-existing wildcard semantics.
        assertEquals(setOf("global", "rare", "other-book", "other-session", "other-scope"),
            dao.searchItems("\"alpha\"", "", "", "", 10).map { it.memoryId }.toSet())
        assertEquals(setOf("global", "rare", "other-book", "other-session", "other-scope"),
            dao.searchFragments("\"alpha\"", "", "", "", 10).map { it.fragmentId }.toSet())
        for (id in listOf("tie-b", "tie-a")) {
            dao.upsertItemWithFts(item(id, "stabletie", 20))
            dao.upsertFragmentWithFts(fragment(id, "stabletie", 20))
        }
        assertEquals("tie-a", dao.searchItems("\"stabletie\"", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().memoryId)
        assertEquals("tie-a", dao.searchFragments("\"stabletie\"", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().fragmentId)
    }

    @Test fun boundedHanLiteralFindsSubstringInsideContinuousChineseText() {
        db.runInTransaction {
            repeat(90) {
                dao.upsertItemWithFts(item("ordinary-$it", "无关", 99))
                dao.upsertFragmentWithFts(fragment("ordinary-$it", "无关", 99))
            }
            dao.upsertItemWithFts(item("han", "甲乙丙丁玄武城旧事"))
            dao.upsertFragmentWithFts(fragment("han", "甲乙丙丁玄武城旧事"))
            dao.upsertItemWithFts(item("other", "玄武城", 100, book = "unrelated"))
            dao.upsertFragmentWithFts(fragment("other", "玄武城", 100, session = "unrelated"))
        }
        assertFalse(dao.candidateItems(ctx.scope, ctx.bookKey, ctx.sessionId).any { it.memoryId == "han" })
        assertFalse(dao.candidateFragments(ctx.scope, ctx.bookKey, ctx.sessionId).any { it.fragmentId == "han" })
        assertEquals("han", dao.searchLiteralItems("玄武城", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().memoryId)
        assertEquals("han", dao.searchLiteralFragments("玄武城", ctx.scope, ctx.bookKey, ctx.sessionId, 1).single().fragmentId)
        assertTrue(dao.searchLiteralItems("玄武城", "", "", "", 1).isEmpty())
        assertTrue(dao.searchLiteralFragments("玄武城", "book", "", "", 1).isEmpty())
        val errors = mutableListOf<String>()
        val result = AiMemoryRetriever.retrieveWithDao(dao, ctx, messages("玄武城"), 1, { errors.add(it) })
        assertTrue(errors.isEmpty())
        assertEquals("han", result.items.single().memoryId)
        assertEquals("han", result.fragments.single().fragmentId)
        // Supplementary-plane Han codepoint must not be split by the bounded sampler.
        val terms = AiMemoryRetriever.hanLiteralTerms("古𠀀城发生什么")
        assertTrue(terms.size <= 6)
        assertTrue(terms.all { term ->
            term.codePointCount(0, term.length) in 2..8 &&
                term.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        })
    }

    @Test fun literalOperatorsAndBlankInputDoNotInjectFtsSyntax() {
        dao.upsertItemWithFts(item("word", "OR NEAR alpha"))
        dao.upsertFragmentWithFts(fragment("word", "OR NEAR alpha"))
        val query = AiMemoryRetriever.buildFtsQuery("OR NEAR \"alpha\"* :()")
        assertEquals("\"OR\" OR \"NEAR\" OR \"alpha\"", query)
        assertEquals("word", dao.searchItems(query, ctx.scope, ctx.bookKey, ctx.sessionId).single().memoryId)
        assertEquals("word", dao.searchFragments(query, ctx.scope, ctx.bookKey, ctx.sessionId).single().fragmentId)
        assertEquals("", AiMemoryRetriever.buildFtsQuery(" \" * : () ___"))
        val failures = mutableListOf<String>()
        assertFalse(AiMemoryRetriever.retrieveWithDao(dao, ctx, messages(" "), 8, { failures.add(it) }).isNotEmpty)
        assertFalse(AiMemoryRetriever.retrieveWithDao(dao, ctx, messages("alpha"), 0, { failures.add(it) }).isNotEmpty)
        // Symbol-only retains old candidate fallback without a malformed MATCH.
        assertEquals("word", AiMemoryRetriever.retrieveWithDao(dao, ctx, messages("* :"), 1, { failures.add(it) }).items.single().memoryId)
        assertTrue(failures.isEmpty())
        val bounded = AiMemoryRetriever.buildFtsQuery((1..200).joinToString(" ") { "word$it" })
        assertEquals(8, bounded.split(" OR ").size)
    }

    private fun ftsCount(table: String, column: String, id: String): Int =
        db.openHelper.readableDatabase.query("SELECT count(*) FROM $table WHERE $column = ?", arrayOf(id)).use {
            check(it.moveToFirst())
            it.getInt(0)
        }

    @Test fun transactionUpdatesReplacementsAndDeletesKeepActualIndexInSync() {
        val old = item("old", "before", fingerprint = "same")
        val oldFragment = fragment("old", "before", hash = "same")
        dao.upsertItemWithFts(old)
        dao.upsertFragmentWithFts(oldFragment)
        dao.upsertItemWithFts(old.copy(content = "after"))
        dao.upsertFragmentWithFts(oldFragment.copy(content = "after"))
        assertTrue(dao.searchItems("\"before\"", ctx.scope, ctx.bookKey, ctx.sessionId).isEmpty())
        assertTrue(dao.searchFragments("\"before\"", ctx.scope, ctx.bookKey, ctx.sessionId).isEmpty())
        assertEquals("old", dao.searchItems("\"after\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().memoryId)
        assertEquals("old", dao.searchFragments("\"after\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().fragmentId)
        dao.upsertItemWithFts(item("replacement", "replacement", fingerprint = "same"))
        dao.upsertFragmentWithFts(fragment("replacement", "replacement", hash = "same"))
        assertNull(dao.item("old"))
        assertNull(dao.fragment("old"))
        assertEquals(0, ftsCount("ai_memory_items_fts", "memoryId", "old"))
        assertEquals(0, ftsCount("ai_memory_fragments_fts", "fragmentId", "old"))
        assertEquals("replacement", dao.searchItems("\"replacement\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().memoryId)
        assertEquals("replacement", dao.searchFragments("\"replacement\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().fragmentId)
        dao.deleteItem("replacement")
        dao.deleteFragment("replacement")
        assertEquals(0, ftsCount("ai_memory_items_fts", "memoryId", "replacement"))
        assertEquals(0, ftsCount("ai_memory_fragments_fts", "fragmentId", "replacement"))
        assertTrue(dao.searchItems("\"replacement\"", ctx.scope, ctx.bookKey, ctx.sessionId).isEmpty())
        assertTrue(dao.searchFragments("\"replacement\"", ctx.scope, ctx.bookKey, ctx.sessionId).isEmpty())
        dao.upsertItemWithFts(item("remove", "scoped"))
        dao.upsertItemWithFts(item("keep", "scoped", book = "other"))
        dao.upsertFragmentWithFts(fragment("remove", "scoped"))
        dao.upsertFragmentWithFts(fragment("keep", "scoped", book = "other"))
        dao.deleteItemsByScope(ctx.scope, ctx.bookKey)
        dao.deleteFragmentsByScope(ctx.scope, ctx.bookKey)
        assertEquals(0, ftsCount("ai_memory_items_fts", "memoryId", "remove"))
        assertEquals(0, ftsCount("ai_memory_fragments_fts", "fragmentId", "remove"))
        assertEquals("keep", dao.searchItems("\"scoped\"", "book", "other", ctx.sessionId).single().memoryId)
        assertEquals("keep", dao.searchFragments("\"scoped\"", "book", "other", ctx.sessionId).single().fragmentId)
        dao.upsertItemWithFts(item("blank-old", "beforeblank", fingerprint = ""))
        dao.upsertFragmentWithFts(fragment("blank-old", "beforeblank", hash = ""))
        dao.upsertItemWithFts(item("blank-new", "afterblank", fingerprint = ""))
        dao.upsertFragmentWithFts(fragment("blank-new", "afterblank", hash = ""))
        assertNull(dao.item("blank-old"))
        assertNull(dao.fragment("blank-old"))
        assertEquals(0, ftsCount("ai_memory_items_fts", "memoryId", "blank-old"))
        assertEquals(0, ftsCount("ai_memory_fragments_fts", "fragmentId", "blank-old"))
        dao.upsertItemWithFts(item("global", "scopeglobal", scope = "global", book = "", session = ""))
        dao.upsertFragmentWithFts(fragment("global", "scopeglobal", scope = "global", book = "", session = ""))
        dao.deleteItemsByScope("book")
        dao.deleteFragmentsByScope("book")
        assertNull(dao.item("keep"))
        assertNull(dao.fragment("keep"))
        assertNull(dao.item("blank-new"))
        assertNull(dao.fragment("blank-new"))
        assertEquals(0, ftsCount("ai_memory_items_fts", "memoryId", "blank-new"))
        assertEquals(0, ftsCount("ai_memory_fragments_fts", "fragmentId", "blank-new"))
        assertEquals("global", dao.searchItems("\"scopeglobal\"", "book", "other", ctx.sessionId).single().memoryId)
        assertEquals("global", dao.searchFragments("\"scopeglobal\"", "book", "other", ctx.sessionId).single().fragmentId)
    }

    @Test fun failedScopedWriteRollsBackSupersededIndexCleanup() {
        dao.upsertItemWithFts(item("old", "stable", fingerprint = "same"))
        dao.upsertFragmentWithFts(fragment("old", "stable", hash = "same"))
        // Failure after the transaction has removed the superseded FTS ID but
        // before row insert. Test-only triggers on ordinary tables, not mocks.
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_item BEFORE INSERT ON ai_memory_items
            WHEN NEW.content = 'blocked' BEGIN SELECT RAISE(ABORT, 'fixture'); END
        """.trimIndent())
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_fragment BEFORE INSERT ON ai_memory_fragments
            WHEN NEW.content = 'blocked' BEGIN SELECT RAISE(ABORT, 'fixture'); END
        """.trimIndent())
        assertThrows(Exception::class.java) { dao.upsertItemWithFts(item("new", "blocked", fingerprint = "same")) }
        assertThrows(Exception::class.java) { dao.upsertFragmentWithFts(fragment("new", "blocked", hash = "same")) }
        assertNull(dao.item("new"))
        assertNull(dao.fragment("new"))
        assertEquals("old", dao.searchItems("\"stable\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().memoryId)
        assertEquals("old", dao.searchFragments("\"stable\"", ctx.scope, ctx.bookKey, ctx.sessionId).single().fragmentId)
    }

    @Test fun lookupErrorIsObservableWithoutSensitiveContentAndCancellationPropagates() {
        dao.upsertItemWithFts(item("fallback", "fixture"))
        dao.upsertFragmentWithFts(fragment("fallback", "fixture"))
        val failureDao = object : AiMemoryDao by dao {
            override fun searchItems(query: String, scope: String, bookKey: String, sessionId: String, limit: Int): List<AiMemoryItem> =
                throw SQLiteException("PRIVATE_QUERY $query $bookKey $sessionId")
            override fun searchFragments(query: String, scope: String, bookKey: String, sessionId: String, limit: Int): List<AiMemoryFragment> =
                throw SQLiteException("PRIVATE_QUERY $query $bookKey $sessionId")
        }
        val errors = mutableListOf<String>()
        val result = AiMemoryRetriever.retrieveWithDao(failureDao, ctx, messages("privateword"), 1, { errors.add(it) })
        assertEquals("fallback", result.items.single().memoryId)
        assertEquals("fallback", result.fragments.single().fragmentId)
        assertEquals(2, errors.size)
        assertTrue(errors.all { it.contains("fallback used") })
        assertTrue(errors.none {
            it.contains("PRIVATE_QUERY") || it.contains("privateword") ||
                it.contains(ctx.bookKey) || it.contains(ctx.sessionId)
        })
        val cancelledDao = object : AiMemoryDao by dao {
            override fun searchItems(query: String, scope: String, bookKey: String, sessionId: String, limit: Int): List<AiMemoryItem> =
                throw CancellationException("fixture")
        }
        assertThrows(CancellationException::class.java) {
            AiMemoryRetriever.retrieveWithDao(cancelledDao, ctx, messages("privateword"), 1, { errors.add(it) })
        }
        assertEquals(2, errors.size)
    }
}
