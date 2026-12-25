package io.legado.app.help.ai

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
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
class NextRoleProjectionRoomTest {
    private lateinit var db: AppDatabase
    private val book = "fixture"
    private val key = "next-cache"
    private val dao get() = db.bookCharacterDao
    private val segments = listOf(
        AiReadAloudRoleService.Segment(0, 0, 2, "character", "张甲", confidence = 0.95),
        AiReadAloudRoleService.Segment(0, 2, 4, "character", "李乙", confidence = 0.95),
        AiReadAloudRoleService.Segment(0, 4, 6, "character", "王丙", confidence = 0.95)
    )
    private val candidates = listOf("张甲", "李乙", "王丙").map {
        AiReadAloudRoleService.CharacterCandidate(it, "fixture identity", "男", "", "", 2, 0.98, "fixture text", true)
    }

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val a = dao.insertCharacter(BookCharacter(bookUrl = book, name = "张甲", speechRouteJson = "manual-binding",
            roleLevel = 1, roleLevelSource = BookCharacter.ROLE_LEVEL_SOURCE_MANUAL))
        val b = dao.insertCharacter(BookCharacter(bookUrl = book, name = "李乙").withManualVoiceRoute(""))
        dao.insertKnowledgeRelation(BookCharacterRelation(bookUrl = book, fromCharacterId = a, toCharacterId = b, relationName = "fixture"))
    }
    @After fun close() = db.close()

    private fun projection(existing: List<BookCharacter>) =
        AiReadAloudRoleService.projectDetectedCharacters(book, segments, candidates,
            listOf("甲甲乙乙丙丙"), existing, emptyList(), 100)

    private fun promote(existing: List<BookCharacter>, relations: List<BookCharacterRelation>,
        projected: List<BookCharacter>, allowed: () -> Boolean = { true }, valid: () -> Boolean = { true },
        beforeCache: () -> Unit = {}) =
        AiReadAloudRoleService.commitNextProjection(db, book, mapOf(key to null), existing, relations,
            projected, segments, allowed, valid) { resolved ->
            beforeCache()
            AiReadAloudRoleCache(cacheKey = key, bookUrl = book, segmentsJson = resolved.first.joinToString { "${it.characterId}" })
        }

    @Test fun projectionHasNoDatabaseWritesAndNaturalPromotionAppliesExactlyOnce() {
        val existing = dao.characters(book)
        val relations = dao.relations(book)
        val next = projection(existing)
        assertEquals(existing, dao.characters(book))
        assertEquals(relations, dao.relations(book))
        assertNull(db.aiReadAloudRoleCacheDao.get(key))
        val created = next.single { it.name == "王丙" }
        assertEquals(0L, created.id)
        assertEquals("", created.entityUuid)
        assertEquals("manual-binding", next.single { it.name == "张甲" }.speechRouteJson)
        assertEquals(1, next.single { it.name == "张甲" }.roleLevel)
        assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_MANUAL, next.single { it.name == "张甲" }.roleLevelSource)
        assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT, next.single { it.name == "李乙" }.voiceBindingPolicy)
        val result = checkNotNull(promote(existing, relations, next))
        assertEquals(1, result.second.size)
        assertTrue(result.first.all { it.characterId > 0 })
        assertEquals(3, dao.characters(book).size)
        assertEquals(relations, dao.relations(book))
        existing.forEach { assertEquals(it.entityUuid, dao.getCharacter(it.id)?.entityUuid) }
        assertNull(promote(existing, relations, next))
        assertEquals(3, dao.characters(book).size)
    }

    @Test fun manualEditAndInvalidDirectoryRejectWithoutChangingRoleOrCache() {
        val existing = dao.characters(book)
        val relations = dao.relations(book)
        val next = projection(existing)
        assertNull(promote(existing, relations, next, valid = { false }))
        val manual = existing.first().withManualVoiceRoute("new-explicit")
        dao.updateCharacter(manual)
        assertNull(promote(existing, relations, next))
        assertEquals(manual, dao.getCharacter(manual.id))
        assertEquals(relations, dao.relations(book))
        assertNull(db.aiReadAloudRoleCacheDao.get(key))
        assertEquals(2, dao.characters(book).size)
    }

    @Test fun ownerCancellationDuringPromotionRollsBackActualCharacterAndCacheRows() {
        val existing = dao.characters(book)
        val relations = dao.relations(book)
        val next = projection(existing)
        var live = true
        assertNull(promote(existing, relations, next, allowed = { live }, beforeCache = { live = false }))
        assertEquals(existing, dao.characters(book))
        assertEquals(relations, dao.relations(book))
        assertNull(db.aiReadAloudRoleCacheDao.get(key))
    }
}
