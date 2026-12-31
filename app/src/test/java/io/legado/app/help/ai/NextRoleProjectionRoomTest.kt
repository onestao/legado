package io.legado.app.help.ai

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.knowledge.KnowledgeLocalVoice
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import io.legado.app.help.knowledge.KnowledgeVoiceHint
import io.legado.app.help.readaloud.speech.BookRoleCastingPlan
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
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

    private fun detection(existing: List<BookCharacter>) =
        AiReadAloudRoleService.projectDetectedFacts(book, segments, candidates,
            listOf("甲甲乙乙丙丙"), existing, 100)

    private fun projection(existing: List<BookCharacter>) = detection(existing).facts

    private fun voice(id: String): KnowledgeVoiceCatalog.Entry {
        val route = SpeechRoute(SpeechRoute.ENGINE_HTTP, "100", speakerName = id, toneID = id)
        val key = SpeechVoiceGroupRepository.routeKey(route)
        val option = SpeechVoiceOption(key, route.engineType, route.engineValue, "fixture", id,
            toneID = id, explicitSpeaker = true)
        return KnowledgeVoiceCatalog.Entry(KnowledgeLocalVoice(key,
            KnowledgeVoiceHint(engine = "fixture", voiceId = id, displayName = id), gender = "男",
            physicalAllocationId = KnowledgeVoiceCatalog.physicalAllocationId(route)), option, route)
    }

    private fun promote(existing: List<BookCharacter>, relations: List<BookCharacterRelation>,
        projected: List<BookCharacter>, allowed: () -> Boolean = { true }, valid: () -> Boolean = { true },
        beforeCache: () -> Unit = {},
        atCommit: (() -> AiReadAloudRoleService.CastProjection)? = null) =
        AiReadAloudRoleService.commitNextProjection(db, book, mapOf(key to null), existing, relations,
            projected, segments, allowed, valid, commitProjection = atCommit?.let { choose -> { write -> write(choose()) } }) { resolved ->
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
    @Test fun ungroupedSharedFillDoesNotChangeManualOrUnknownRowsAndReservesOtherRoles() {
        val occupied = voice("occupied")
        dao.insertCharacter(BookCharacter(bookUrl = book, name = "矛盾外角色",
            speechRouteJson = occupied.route.toJson()))
        val existing = dao.characters(book)
        val moreSegments = segments + AiReadAloudRoleService.Segment(0, 6, 8, "character", "赵丁", confidence = 0.95)
        val moreCandidates = candidates + candidates.last().copy(name = "赵丁")
        val detected = AiReadAloudRoleService.projectDetectedFacts(book, moreSegments, moreCandidates,
            listOf("甲甲乙乙丙丙丁丁"), existing, 100)
        assertEquals(2, detected.targetKeys.size)
        assertEquals(2, detected.facts.filter { it.id == 0L }.map(BookRoleCastingPlan::roleKey).distinct().size)
        val free = listOf(voice("free-a"), voice("free-b"), occupied)
        assertTrue(free.all { it.voice.enabledGroups.isEmpty() })
        val projected = AiReadAloudRoleService.projectDetectedCasting(book, detected, free, emptyMap())
        assertEquals(projected,
            AiReadAloudRoleService.projectDetectedCasting(book, detected, free.reversed(), emptyMap()))
        assertEquals("", projected.pendingVoiceMessage)
        val assigned = projected.rows.filter { it.id == 0L }.map { SpeechRoute.fromJson(it.speechRouteJson) }
        assertEquals(setOf("free-a", "free-b"), assigned.map { it.toneID }.toSet())
        assertTrue(assigned.all { it.source == SpeechRoute.SOURCE_AUTO })
        assertTrue(projected.rows.filter { it.id == 0L }.all { it.entityUuid.isBlank() })
        assertEquals("manual-binding", projected.rows.single { it.name == "张甲" }.speechRouteJson)
        assertEquals(BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,
            projected.rows.single { it.name == "李乙" }.voiceBindingPolicy)
        assertEquals(occupied.route.toJson(), projected.rows.single { it.name == "矛盾外角色" }.speechRouteJson)
        assertEquals(existing, dao.characters(book))
    }

    @Test fun staleCastAtCommitPreservesPaidRecognitionFactsAndNeverWritesStaleVoice() {
        val existing = dao.characters(book)
        val relations = dao.relations(book)
        val detected = detection(existing)
        val cast = AiReadAloudRoleService.projectDetectedCasting(book, detected, listOf(voice("free")), emptyMap())
        assertEquals("", cast.pendingVoiceMessage)
        assertTrue(cast.rows.single { it.name == "王丙" }.speechRouteJson.isNotBlank())
        var checks = 0
        val result = checkNotNull(promote(existing, relations, cast.rows, atCommit = {
            checks++
            detected.factsOnly() // expired/revoked same-book voice snapshot, recognition owner remains live
        }))
        assertEquals(1, checks)
        assertTrue(result.pendingVoiceMessage.contains("待配音"))
        assertEquals(1, result.second.size)
        assertTrue(result.first.all { it.characterId > 0 })
        assertTrue(dao.characters(book).single { it.name == "王丙" }.speechRouteJson.isBlank())
        assertTrue(dao.characters(book).single { it.name == "王丙" }.identity.isNotBlank())
        assertNotNull(db.aiReadAloudRoleCacheDao.get(key))
        assertNull(promote(existing, relations, cast.rows))
    }

    @Test fun emptyOrScarcePoolNeverAutomaticallyReusesOrFabricatesVoice() {
        val existing = dao.characters(book)
        val detected = detection(existing)
        val blank = AiReadAloudRoleService.projectDetectedCasting(book, detected, emptyList(), emptyMap())
        assertTrue(blank.pendingVoiceMessage.contains("待配音"))
        assertEquals(detected.facts, blank.rows)
        val occupied = voice("occupied")
        val existingWithSeat = existing + BookCharacter(id = 200L, bookUrl = book, name = "未参与角色",
            speechRouteJson = occupied.route.toJson(), entityUuid = BookCharacter.newEntityUuid())
        val another = detection(existingWithSeat)
        val denied = AiReadAloudRoleService.projectDetectedCasting(book, another, listOf(occupied), emptyMap())
        assertTrue(denied.pendingVoiceMessage.contains("待配音"))
        assertEquals(another.facts, denied.rows)
    }

}
