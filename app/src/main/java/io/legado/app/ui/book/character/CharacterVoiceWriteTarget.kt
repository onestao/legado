package io.legado.app.ui.book.character

import io.legado.app.data.entities.BookCharacter

/** Owns a complete, detached pre-dialog row; callers cannot mutate the proof. */
internal class CharacterVoiceWriteTarget(row: BookCharacter) {
    private val proof = row.copy()

    fun matchesScope(bookKey: String, characterId: Long, optionalUuid: String): Boolean =
        bookKey.isNotBlank() && characterId > 0L &&
            proof.bookUrl == bookKey && proof.id == characterId &&
            BookCharacter.validEntityUuid(proof.entityUuid) &&
            (optionalUuid.isBlank() || optionalUuid == proof.entityUuid)

    fun expectedRow(): BookCharacter = proof.copy()

    fun proposedRow(routeJson: String, now: Long): BookCharacter =
        proof.withManualVoiceRoute(routeJson).copy(updatedAt = now)
}

/** Missing saved Book is a view-only continuity case, never a write authority. */
internal enum class CharacterCardAccess { DENIED, READ_ONLY_MISSING_BOOK, WRITABLE }

internal fun resolveCharacterCardAccess(
    row: BookCharacter?,
    bookUrl: String,
    requestedBookKey: String,
    requestedId: Long,
    optionalUuid: String,
    savedBookKey: String?
): CharacterCardAccess {
    if (row == null || requestedId <= 0L || requestedBookKey.isBlank() ||
        row.id != requestedId || row.bookUrl != requestedBookKey ||
        (optionalUuid.isNotBlank() && row.entityUuid != optionalUuid)) {
        return CharacterCardAccess.DENIED
    }
    if (savedBookKey != null) {
        return if (savedBookKey == requestedBookKey) CharacterCardAccess.WRITABLE
        else CharacterCardAccess.DENIED
    }
    // A relation entry may omit the optional intent UUID. Even then the
    // current row must have a real valid UUID and an exact canonical key.
    return if (bookUrl.isNotBlank() &&
        CharacterVoiceWriteTarget(row).matchesScope(requestedBookKey, requestedId, optionalUuid)) {
        CharacterCardAccess.READ_ONLY_MISSING_BOOK
    } else CharacterCardAccess.DENIED
}
