package io.legado.app.ui.book.read

import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.ReadAloudRoleIdentity

/** Exact reader owner, not just a chapter index or canonical library key. */
data class PlayerRoleSheetOwner(
    val bookUrl: String,
    val characterBookKey: String,
    val chapterIndex: Int,
    val chapterUrl: String,
    val chapterKey: String
) {
    fun isValid(): Boolean = bookUrl.isNotBlank() && characterBookKey.isNotBlank() &&
        chapterIndex >= 0 && chapterUrl.isNotBlank() && chapterKey.isNotBlank()
}

internal enum class PlayerRoleSheetScope { CHAPTER, ALL }

internal data class PlayerRoleMember(val role: BookCharacter, val count: Int) {
    val stableKey: String get() = role.entityUuid
}

internal data class PlayerRoleMembership(
    val all: List<PlayerRoleMember>,
    val chapter: List<PlayerRoleMember>
)

/** Only current persisted canonical identities; no name remap or future projection. */
internal fun playerRoleMembership(
    owner: PlayerRoleSheetOwner,
    rows: List<BookCharacter>,
    confirmed: Boolean,
    occurrences: List<ReadAloudRoleIdentity>
): PlayerRoleMembership {
    if (!owner.isValid()) return PlayerRoleMembership(emptyList(), emptyList())
    val candidates = rows.filter { it.bookUrl == owner.characterBookKey && it.id > 0 &&
        BookCharacter.validEntityUuid(it.entityUuid) }
    val idCounts = candidates.groupingBy { it.id }.eachCount()
    val uuidCounts = candidates.groupingBy { it.entityUuid }.eachCount()
    val validRows = candidates.filter { idCounts[it.id] == 1 && uuidCounts[it.entityUuid] == 1 }
    val byIdentity = validRows.associateBy { ReadAloudRoleIdentity(it.bookUrl, it.id, it.entityUuid) }
    val counts = linkedMapOf<ReadAloudRoleIdentity, Int>()
    if (confirmed) occurrences.forEach { identity ->
        if (identity in byIdentity) counts[identity] = (counts[identity] ?: 0) + 1
    }
    val all = validRows.map { row ->
        PlayerRoleMember(row, counts[ReadAloudRoleIdentity(row.bookUrl, row.id, row.entityUuid)] ?: 0)
    }
    val chapter = counts.map { (identity, count) -> PlayerRoleMember(byIdentity.getValue(identity), count) }
    return PlayerRoleMembership(all, chapter)
}

internal fun currentPlayerRoleReceipt(
    owner: PlayerRoleSheetOwner?,
    confirmed: Boolean,
    actual: ReadAloudRoleCueReceipt?,
    playbackBookUrl: String?,
    playbackChapter: Int,
    playbackChapterUrl: String,
    playbackSession: Long,
    playbackPlanKey: String,
    playbackCueIndex: Int,
    playbackCueKey: String,
    playing: Boolean,
    buffering: Boolean,
    modelPlanKey: String,
    modelCueKey: String?,
    modelRole: ReadAloudRoleIdentity?
): ReadAloudRoleCueReceipt? = actual?.takeIf {
    owner != null && owner.isValid() && confirmed && playing && !buffering &&
        owner.bookUrl == playbackBookUrl && owner.chapterIndex == playbackChapter &&
        owner.chapterUrl == playbackChapterUrl && owner.characterBookKey == it.role.characterBookKey &&
        it.isExactFor(playbackBookUrl, playbackChapter, playbackChapterUrl, playbackSession,
            playbackPlanKey, playbackCueIndex, playbackCueKey) &&
        modelPlanKey == it.planKey && modelCueKey == it.cueKey && modelRole == it.role
}

internal fun isSpeakingPlayerRole(
    owner: PlayerRoleSheetOwner?,
    receipt: ReadAloudRoleCueReceipt?,
    characterBookKey: String,
    characterId: Long,
    entityUuid: String
): Boolean = owner != null && receipt != null && owner.isValid() &&
    owner.bookUrl == receipt.bookUrl && owner.chapterIndex == receipt.chapterIndex &&
    owner.chapterUrl == receipt.chapterUrl && owner.characterBookKey == characterBookKey &&
    receipt.role == ReadAloudRoleIdentity(characterBookKey, characterId, entityUuid) &&
    receipt.role.isValid()
