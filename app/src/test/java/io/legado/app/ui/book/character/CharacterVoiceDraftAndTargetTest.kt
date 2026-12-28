package io.legado.app.ui.book.character

import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.speech.SpeechEmotion
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.ui.book.read.config.CharacterVoiceDraft
import io.legado.app.ui.book.read.config.isExactCharacterCatalogRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure model tests of the production role draft, detached row and exact catalog matcher.
 * No database, Compose rendering, audition or provider calls. The final equality
 * simulation is not a test of the Room transaction or its lifecycle ownership.
 */
class CharacterVoiceDraftAndTargetTest {
    private val uuid = "a".repeat(32)
    private val baseline = BookCharacter(
        id = 41L, bookUrl = "book-A", name = "A", biography = "biography",
        speechRouteJson = "old", entityUuid = uuid, createdAt = 7L, updatedAt = 1L
    )
    private val style = SpeechEmotion("Calm", "calm")
    private val first = SpeechVoiceOption(
        key = "1", engineType = SpeechRoute.ENGINE_HTTP, engineValue = "42",
        engineName = "Engine", speakerName = "Voice", toneID = "same",
        groupId = "g1", groupName = "Group 1", explicitSpeaker = true,
        styles = listOf(style)
    )
    private val second = first.copy(key = "2", groupId = "g2", groupName = "Group 2")
    private val catalog = SpeechVoiceEngineGroup(
        key = "engine", title = "Engine", subtitle = "Fixture",
        engineType = SpeechRoute.ENGINE_HTTP, engineValue = "42",
        options = listOf(first, second), hasPerSpeakerStyles = true
    )

    @Test fun emptyDraftCannotConfirm() {
        val draft = CharacterVoiceDraft<String>()
        assertFalse(draft.needsDiscardConfirmation)
        assertNull(draft.confirm())
    }

    @Test fun draftChoiceAndDiscardNeverDeliverCandidate() {
        val delivered = mutableListOf<String>()
        val draft = CharacterVoiceDraft<String>().choose("x")
        assertEquals("x", draft.candidate)
        assertTrue(draft.needsDiscardConfirmation)
        assertTrue(delivered.isEmpty())
        val discarded = draft.discard()
        discarded.confirm()?.let { delivered.add(it.second) }
        assertTrue(discarded.closed)
        assertFalse(discarded.needsDiscardConfirmation)
        assertNull(discarded.candidate)
        assertTrue(delivered.isEmpty())
    }

    @Test fun lastSelectedCandidateIsDeliveredAtMostOnce() {
        val draft = CharacterVoiceDraft<String>().choose("x").choose("y")
        val delivery = checkNotNull(draft.confirm())
        assertEquals("y", delivery.second)
        assertTrue(delivery.first.closed)
        assertNull(delivery.first.confirm())
        assertSame(delivery.first, delivery.first.choose("z"))
    }

    @Test fun openingFullRowProofIsDetachedFromInputAndReturnedCopies() {
        val row = baseline.copy()
        val opening = CharacterVoiceWriteTarget(row)
        row.name = "changed"
        row.speechRouteJson = "different"
        val returned = opening.expectedRow()
        returned.biography = "mutated"
        returned.bookUrl = "book-B"
        assertEquals(baseline, opening.expectedRow())
    }

    @Test fun exactBookRoleAndActualUuidWithOptionalIntentUuidAreRequired() {
        val opening = CharacterVoiceWriteTarget(baseline)
        assertTrue(opening.matchesScope("book-A", 41L, uuid))
        assertTrue(opening.matchesScope("book-A", 41L, ""))
        assertFalse(opening.matchesScope("book-B", 41L, uuid))
        assertFalse(opening.matchesScope("book-A", 42L, uuid))
        assertFalse(opening.matchesScope("", 41L, uuid))
        assertFalse(opening.matchesScope("book-A", 0L, uuid))
        assertFalse(opening.matchesScope("book-A", 41L, "b".repeat(32)))
        assertFalse(CharacterVoiceWriteTarget(baseline.copy(entityUuid = ""))
            .matchesScope("book-A", 41L, ""))
    }

    @Test fun explicitManualVoiceChangesOnlyRoutePolicyAndTimestamp() {
        val opening = CharacterVoiceWriteTarget(baseline)
        val expected = baseline.copy(speechRouteJson = "new",
            voiceBindingPolicy = BookCharacter.VOICE_BINDING_LEGACY, updatedAt = 99L)
        assertEquals(expected, opening.proposedRow(" new ", 99L))
        assertEquals(baseline, opening.expectedRow())
        val fromDefault = baseline.copy(speechRouteJson = "",
            voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT)
        assertEquals(expected, CharacterVoiceWriteTarget(fromDefault).proposedRow(" new ", 99L))
    }

    @Test fun explicitDefaultResetPreventsAccidentalAutoAssignment() {
        val opening = CharacterVoiceWriteTarget(baseline)
        val reset = opening.proposedRow("", 99L)
        assertEquals(baseline.copy(speechRouteJson = "",
            voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT, updatedAt = 99L), reset)
        assertFalse(reset.mayAutoAssignVoice())
        assertEquals(baseline, opening.expectedRow())
    }

    @Test fun exactCatalogRequiresConfiguredManualRouteIncludingStyle() {
        val selected = first.toRoute(style)
        assertTrue(isExactCharacterCatalogRoute(selected, listOf(catalog)))
        assertFalse(isExactCharacterCatalogRoute(selected.copy(source = SpeechRoute.SOURCE_AUTO), listOf(catalog)))
        assertFalse(isExactCharacterCatalogRoute(SpeechRoute(), listOf(catalog)))
    }

    @Test fun identicalToneInDifferentGroupCannotReplaceRemovedOption() {
        val selected = first.toRoute(style)
        assertFalse(isExactCharacterCatalogRoute(selected, listOf(catalog.copy(options = listOf(second)))))
        assertTrue(isExactCharacterCatalogRoute(second.toRoute(style), listOf(catalog)))
    }

    @Test fun removedOrRenamedStyleRejectsPreviouslySelectedRoute() {
        val selected = first.toRoute(style)
        val withoutStyle = first.copy(styles = emptyList())
        val renamed = first.copy(styles = listOf(style.copy(emotionName = "Changed")))
        assertFalse(isExactCharacterCatalogRoute(selected, listOf(catalog.copy(options = listOf(withoutStyle)))))
        assertFalse(isExactCharacterCatalogRoute(selected, listOf(catalog.copy(options = listOf(renamed)))))
        assertTrue(isExactCharacterCatalogRoute(first.toRoute(), listOf(catalog)))
    }

    @Test fun removedSourceAndChangedSpeakerRejectPreviouslySelectedRoute() {
        assertFalse(isExactCharacterCatalogRoute(first.toRoute(), emptyList()))
        assertFalse(isExactCharacterCatalogRoute(first.toRoute(),
            listOf(catalog.copy(options = listOf(first.copy(speakerName = "Changed"))))))
    }

    @Test fun simulatedFullRowEqualityRejectsConflictingOrDeletedRows() {
        val opening = CharacterVoiceWriteTarget(baseline)
        val acceptedRows = mutableListOf<BookCharacter>()
        // This models an equality decision only; actual Room CAS is untested.
        fun simulate(current: BookCharacter?) {
            if (current == opening.expectedRow()) acceptedRows.add(opening.proposedRow("new", 99L))
        }
        simulate(baseline.copy(name = "edited"))
        simulate(null)
        simulate(baseline.copy(entityUuid = "b".repeat(32)))
        assertTrue(acceptedRows.isEmpty())
        simulate(baseline.copy())
        assertEquals(listOf(baseline.copy(speechRouteJson = "new",
            voiceBindingPolicy = BookCharacter.VOICE_BINDING_LEGACY, updatedAt = 99L)), acceptedRows)
    }

    @Test fun missingBookPreservesExactValidRoleAsReadOnly() {
        assertEquals(CharacterCardAccess.READ_ONLY_MISSING_BOOK,
            resolveCharacterCardAccess(baseline, "saved-url", "book-A", 41L, uuid, null))
        // Existing relation entry omits the intent UUID; the actual valid row
        // UUID and exact canonical key are still mandatory.
        assertEquals(CharacterCardAccess.READ_ONLY_MISSING_BOOK,
            resolveCharacterCardAccess(baseline, "saved-url", "book-A", 41L, "", null))
    }

    @Test fun missingBookDeniesAbsentWrongOrInvalidRoleIdentity() {
        fun access(row: BookCharacter?, key: String = "book-A", id: Long = 41L,
                   intentUuid: String = uuid, url: String = "saved-url") =
            resolveCharacterCardAccess(row, url, key, id, intentUuid, null)
        assertEquals(CharacterCardAccess.DENIED, access(null))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, key = "book-B"))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, key = ""))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, id = 42L))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, id = 0L))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, intentUuid = "b".repeat(32)))
        assertEquals(CharacterCardAccess.DENIED, access(baseline.copy(entityUuid = ""), intentUuid = ""))
        assertEquals(CharacterCardAccess.DENIED, access(baseline, url = ""))
    }

    @Test fun presentBookCanonicalMismatchDeniesEvenExactRole() {
        assertEquals(CharacterCardAccess.WRITABLE,
            resolveCharacterCardAccess(baseline, "saved-url", "book-A", 41L, uuid, "book-A"))
        assertEquals(CharacterCardAccess.DENIED,
            resolveCharacterCardAccess(baseline, "saved-url", "book-A", 41L, uuid, "book-B"))
        assertEquals(CharacterCardAccess.DENIED,
            resolveCharacterCardAccess(baseline, "saved-url", "book-A", 41L, uuid, ""))
        assertEquals(CharacterCardAccess.DENIED,
            resolveCharacterCardAccess(baseline.copy(bookUrl = "book-B"), "saved-url", "book-A", 41L, uuid, "book-A"))
    }
}
