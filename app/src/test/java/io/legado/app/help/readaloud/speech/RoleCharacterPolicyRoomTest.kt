package io.legado.app.help.readaloud.speech

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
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
class RoleCharacterPolicyRoomTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.bookCharacterDao

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun create(name: String, route: String = "", book: String = "fixture-book"): BookCharacter {
        val id = dao.insertCharacter(BookCharacter(bookUrl = book, name = name, speechRouteJson = route,
            roleLevel = BookCharacter.ROLE_IMPORTANT))
        return checkNotNull(dao.getCharacter(id))
    }

    @Test fun manualDefaultAndLegacyBlanksAreDistinguishedByRealCastingPlan() {
        val legacy = create("Legacy")
        val bound = create("Bound", "legacy-opaque-binding")
        val explicit = create("Explicit")
        val manual = explicit.withManualVoiceRoute("").copy(roleLevelSource = BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
        dao.updateCharacter(manual)
        val current = dao.characters("fixture-book")
        val plan = CharacterCastingBatch.plan("fixture-book", current, 10) {
            assertEquals(legacy.id, it.id)
            SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = "1", toneID = "fixture")
        }
        assertEquals(listOf(legacy.id), plan.entries.map { it.character.id })
        assertEquals(2, plan.preserved)
        assertEquals(bound, dao.getCharacter(bound.id))
        assertEquals(manual, dao.getCharacter(explicit.id))
        assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN, dao.getCharacter(legacy.id)?.roleLevelSource)
        assertFalse(manual.mayAutoAssignVoice())
        assertTrue(legacy.mayAutoAssignVoice())
    }

    @Test fun explicitVoiceUnlockKeepsIdentityAndRelationsAndOldDraftCannotOverwrite() {
        val a = create("A")
        val other = create("Other")
        val external = create("A", "unrelated-route", "different-book")
        val edgeId = dao.insertKnowledgeRelation(BookCharacterRelation(bookUrl = a.bookUrl,
            fromCharacterId = a.id, toCharacterId = other.id, relationName = "friend"))
        val manual = a.withManualVoiceRoute("").copy(roleLevelSource = BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
        dao.updateCharacter(manual)
        val refused = runCatching {
            db.runInTransaction {
                dao.requireCurrentCharacter(a)
                dao.updateCharacter(a.copy(speechRouteJson = "wrong"))
            }
        }
        assertTrue(refused.isFailure)
        assertEquals(manual, dao.getCharacter(a.id))
        val selected = manual.withManualVoiceRoute("explicit-fixture-route")
        db.runInTransaction {
            dao.requireCurrentCharacter(manual)
            dao.updateCharacter(selected)
        }
        assertEquals(a.entityUuid, dao.getCharacter(a.id)?.entityUuid)
        assertEquals(BookCharacter.VOICE_BINDING_LEGACY, dao.getCharacter(a.id)?.voiceBindingPolicy)
        assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_MANUAL, dao.getCharacter(a.id)?.roleLevelSource)
        assertEquals("explicit-fixture-route", dao.getCharacter(a.id)?.speechRouteJson)
        assertEquals(external, dao.getCharacter(external.id))
        assertEquals(other.id, dao.getRelation(edgeId)?.toCharacterId)
        assertEquals(a.id, dao.getRelation(edgeId)?.fromCharacterId)
        val invalid = runCatching { dao.updateCharacter(selected.copy(voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT)) }
        assertTrue(invalid.isFailure)
        assertEquals(selected, dao.getCharacter(a.id))
    }
}
