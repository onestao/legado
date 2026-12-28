package io.legado.app.ui.book.read

import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.ReadAloudRoleIdentity
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import org.junit.Assert.*
import org.junit.Test

class PlayerRoleSheetModelsTest {
    private val owner = PlayerRoleSheetOwner("original-book", "canonical", 2, "chapter-url", "original-book:2")
    private fun uuid(id: Long) = id.toString(16).padStart(32, 'a')
    private fun role(id: Long, key: String = owner.characterBookKey, uuid: String = uuid(id)) =
        BookCharacter(id = id, bookUrl = key, entityUuid = uuid, name = "role$id")
    private fun identity(id: Long) = ReadAloudRoleIdentity(owner.characterBookKey, id, uuid(id))
    private val receipt = ReadAloudRoleCueReceipt(owner.bookUrl, owner.chapterIndex, owner.chapterUrl,
        17, "plan-key", 4, "cue-key", identity(5))

    @Test fun unconfirmedChapterDoesNotUseFullLibraryAsFallback() {
        val rows = (1L..14L).map { role(it) }
        val result = playerRoleMembership(owner, rows, false, listOf(identity(5)))
        assertEquals(14, result.all.size)
        assertTrue(result.chapter.isEmpty())
        assertTrue(result.all.all { it.count == 0 })
    }

    @Test fun chapterCountsAreExactAndStableAcrossWrongIdentity() {
        val result = playerRoleMembership(owner, (1L..14L).map { role(it) }, true,
            listOf(identity(5), identity(2), identity(5), identity(6).copy(entityUuid = uuid(9)),
                identity(7).copy(characterBookKey = "other"), identity(15)))
        assertEquals(listOf(5L, 2L), result.chapter.map { it.role.id })
        assertEquals(listOf(2, 1), result.chapter.map { it.count })
        assertEquals(14, result.all.size)
        assertEquals(uuid(5), result.chapter[0].stableKey)
    }

    @Test fun duplicatesInvalidAndForeignRowsAreNotSelectable() {
        val rows = listOf(role(1), role(1, uuid = uuid(9)), role(2), role(3, uuid = uuid(2)),
            role(4, key = "other"), role(5, uuid = ""), role(6), role(7, uuid = uuid(9)))
        val result = playerRoleMembership(owner, rows, true, (1L..6L).map { identity(it) })
        assertEquals(listOf(6L), result.all.map { it.role.id })
        assertEquals(listOf(6L), result.chapter.map { it.role.id })
        assertTrue(playerRoleMembership(owner.copy(chapterUrl = ""), rows, true, listOf(identity(6))).all.isEmpty())
    }

    private fun verify(
        owner: PlayerRoleSheetOwner? = this.owner, confirmed: Boolean = true,
        actual: ReadAloudRoleCueReceipt? = receipt, book: String = receipt.bookUrl,
        chapter: Int = receipt.chapterIndex, chapterUrl: String = receipt.chapterUrl,
        session: Long = receipt.sessionId, plan: String = receipt.planKey,
        cue: Int = receipt.cueIndex, cueKey: String = receipt.cueKey,
        playing: Boolean = true, buffering: Boolean = false,
        modelPlan: String = receipt.planKey, modelCue: String = receipt.cueKey,
        modelRole: ReadAloudRoleIdentity? = identity(5)
    ) = currentPlayerRoleReceipt(owner, confirmed, actual, book, chapter, chapterUrl, session, plan,
        cue, cueKey, playing, buffering, modelPlan, modelCue, modelRole)

    @Test fun speakingRequiresExactOwnerSessionPlanCueAndCanonicalIdentity() {
        assertEquals(receipt, verify())
        assertNull(verify(owner = owner.copy(bookUrl = "same-index-foreign")))
        assertNull(verify(book = "foreign"))
        assertNull(verify(chapter = 3))
        assertNull(verify(chapterUrl = "replaced"))
        assertNull(verify(session = 18))
        assertNull(verify(plan = ""))
        assertNull(verify(plan = "other"))
        assertNull(verify(cue = 5))
        assertNull(verify(cueKey = "other"))
        assertNull(verify(modelPlan = "other"))
        assertNull(verify(modelCue = "other"))
        assertNull(verify(modelRole = identity(5).copy(entityUuid = uuid(6))))
        assertNull(verify(modelRole = null))
    }

    @Test fun noSpeakingDuringPauseBufferOrUnconfirmedAndNoGuessing() {
        assertNull(verify(playing = false))
        assertNull(verify(buffering = true))
        assertNull(verify(confirmed = false))
        assertNull(verify(actual = null))
        assertNull(verify(actual = receipt.copy(planKey = "")))
        assertTrue(isSpeakingPlayerRole(owner, receipt, owner.characterBookKey, 5, uuid(5)))
        assertFalse(isSpeakingPlayerRole(owner, receipt, owner.characterBookKey, 5, uuid(6)))
        assertFalse(isSpeakingPlayerRole(owner, receipt, "other", 5, uuid(5)))
        assertFalse(isSpeakingPlayerRole(owner.copy(chapterUrl = "other"), receipt, owner.characterBookKey, 5, uuid(5)))
        assertFalse(isSpeakingPlayerRole(owner, null, owner.characterBookKey, 5, uuid(5)))
    }

    @Test fun displayReceiptDoesNotChangePlaybackEqualityOrDataClassCopy() {
        val original = ReadAloudPlaybackState(phase = ReadAloudPlaybackState.PHASE_PLAYING)
        val decorated = original.copy().withRoleCueReceiptForDisplay(receipt)
        assertEquals(original, decorated)
        assertEquals(original.hashCode(), decorated.hashCode())
        assertEquals(receipt, decorated.roleCueReceiptForDisplay)
        assertNull(decorated.copy().roleCueReceiptForDisplay)
    }
}
