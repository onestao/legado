package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.BookCharacter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CharacterCastingBatchTest {
    private fun voice(tone: String) = SpeechRoute(
        engineType = SpeechRoute.ENGINE_HTTP,
        engineValue = "123",
        speakerName = "测试音色",
        toneID = tone
    )

    @Test
    fun existingAssignmentsAreProtectedEvenWithUnknownProvenance() {
        val rows = listOf(
            BookCharacter(id = 1L, speechRouteJson = "legacy format, leave alone"),
            BookCharacter(id = 2L, name = "未配音"),
            BookCharacter(id = 3L, name = "无合适音色")
        )
        val plan = CharacterCastingBatch.plan("synthetic-book", rows, 10) {
            check(it.id != 1L) { "existing assignment must not enter the ranker" }
            if (it.id == 2L) voice("one") else SpeechRoute()
        }
        assertEquals(listOf(2L), plan.entries.map { it.character.id })
        assertEquals(1, plan.preserved)
        assertEquals(1, plan.unmatched)
    }

    @Test
    fun staleVoiceOrRoleRequiresANewPreview() {
        val row = BookCharacter(id = 10L, name = "甲", updatedAt = 100L)
        val first = CharacterCastingBatch.plan("synthetic-book", listOf(row), 1) { voice("one") }
        val same = CharacterCastingBatch.plan("synthetic-book", listOf(row.copy()), 1) { voice("one") }
        val changed = CharacterCastingBatch.plan("synthetic-book", listOf(row), 1) { voice("two") }
        val edited = CharacterCastingBatch.plan("synthetic-book", listOf(row.copy(updatedAt = 101L)), 1) { voice("one") }
        assertEquals(first.token, same.token)
        assertNotEquals(first.token, changed.token)
        assertNotEquals(first.token, edited.token)
    }
}
