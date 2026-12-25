package io.legado.app.help.ai

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class RoleCacheAtomicCommitRoomTest {
    private lateinit var db: AppDatabase

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun close() = db.close()

    private fun row(key: String = "fixture-cache", json: String = "old"): AiReadAloudRoleCache =
        AiReadAloudRoleCache(cacheKey = key, bookUrl = "fixture-book", chapterKey = "fixture-chapter", chapterIndex = 0,
            contentHash = "fixture-hash", segmentsJson = json, updatedAt = 10,
            status = AiReadAloudRoleCache.STATUS_SUCCESS)

    @Test fun exactCacheContentAndManualGuardRejectBeforeAnyRoleMutation() {
        val old = row()
        val changedSameTime = old.copy(segmentsJson = "manual")
        db.aiReadAloudRoleCacheDao.upsert(changedSameTime)
        var writes = 0
        val stale = RoleCacheAtomicCommit.mutate(db, mapOf(old.cacheKey to old), { true }) {
            writes++
            db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "must-not-create"))
        }
        assertNull(stale)
        val invalidManualVersion = RoleCacheAtomicCommit.mutate(db, mapOf(old.cacheKey to changedSameTime), { false }) {
            writes++
            true
        }
        assertNull(invalidManualVersion)
        assertEquals(0, writes)
        assertTrue(db.bookCharacterDao.characters(old.bookUrl).isEmpty())
        assertEquals(changedSameTime, db.aiReadAloudRoleCacheDao.get(old.cacheKey))
    }

    @Test fun invalidatedDuringCommitOrExceptionRollsBackRoleCacheAndKeepsIdentityEdges() {
        val old = row()
        db.aiReadAloudRoleCacheDao.upsert(old)
        val a = db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "A",
            speechRouteJson = "bound"))
        val b = db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "B"))
        val first = checkNotNull(db.bookCharacterDao.getCharacter(a))
        val edge = db.bookCharacterDao.insertKnowledgeRelation(BookCharacterRelation(bookUrl = old.bookUrl,
            fromCharacterId = a, toCharacterId = b, relationName = "friend"))
        var active = true
        val invalidated = RoleCacheAtomicCommit.mutate(db, mapOf(old.cacheKey to old), { active }) {
            db.bookCharacterDao.updateCharacter(first.copy(identity = "stale"))
            db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "stale"))
            db.aiReadAloudRoleCacheDao.upsert(old.copy(segmentsJson = "stale"))
            active = false
            true
        }
        assertNull(invalidated)
        assertEquals(first, db.bookCharacterDao.getCharacter(a))
        assertEquals(2, db.bookCharacterDao.characters(old.bookUrl).size)
        assertEquals(b, db.bookCharacterDao.getRelation(edge)?.toCharacterId)
        assertEquals(old, db.aiReadAloudRoleCacheDao.get(old.cacheKey))
        val failed = runCatching {
            RoleCacheAtomicCommit.mutate(db, mapOf(old.cacheKey to old), { true }) {
                db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "cancelled"))
                db.aiReadAloudRoleCacheDao.upsert(old.copy(segmentsJson = "cancelled"))
                throw CancellationException("fixture")
            }
        }
        assertTrue(failed.exceptionOrNull() is CancellationException)
        assertEquals(old, db.aiReadAloudRoleCacheDao.get(old.cacheKey))
        assertEquals(2, db.bookCharacterDao.characters(old.bookUrl).size)
        assertEquals(first, db.bookCharacterDao.getCharacter(a))
    }

    @Test fun atomicSuccessPersistsExactCandidateAndCacheWithoutAllowingNextGlobalEffects() {
        val old = row()
        db.aiReadAloudRoleCacheDao.upsert(old)
        val committed = RoleCacheAtomicCommit.mutate(db, mapOf(old.cacheKey to old), { true }) {
            val id = db.bookCharacterDao.insertCharacter(BookCharacter(bookUrl = old.bookUrl, name = "Candidate"))
            db.aiReadAloudRoleCacheDao.upsert(old.copy(segmentsJson = "resolved-$id"))
            id
        }
        assertNotNull(committed)
        assertEquals("Candidate", db.bookCharacterDao.getCharacter(committed!!)?.name)
        assertEquals("resolved-$committed", db.aiReadAloudRoleCacheDao.get(old.cacheKey)?.segmentsJson)
        assertTrue(AiReadAloudRoleService.allowsGlobalRoleEffects(AiReadAloudRoleState.STAGE_CURRENT))
        assertFalse(AiReadAloudRoleService.allowsGlobalRoleEffects(AiReadAloudRoleState.STAGE_NEXT))
        assertFalse(AiReadAloudRoleService.allowsGlobalRoleEffects("unknown"))
    }
}
