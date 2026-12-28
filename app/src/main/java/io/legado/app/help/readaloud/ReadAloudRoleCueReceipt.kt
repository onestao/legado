package io.legado.app.help.readaloud

import io.legado.app.data.entities.BookCharacter

/** Display proof only: never a route, cache key, request or attribution decision. */
data class ReadAloudRoleIdentity(
    val characterBookKey: String,
    val characterId: Long,
    val entityUuid: String
) {
    fun isValid(): Boolean = characterBookKey.isNotBlank() && characterId > 0L &&
        BookCharacter.validEntityUuid(entityUuid)
}

data class ReadAloudRoleCueReceipt(
    val bookUrl: String,
    val chapterIndex: Int,
    val chapterUrl: String,
    val sessionId: Long,
    val planKey: String,
    val cueIndex: Int,
    val cueKey: String,
    val role: ReadAloudRoleIdentity
) {
    fun isExactFor(
        bookUrl: String?, chapterIndex: Int, chapterUrl: String,
        sessionId: Long, planKey: String, cueIndex: Int, cueKey: String
    ): Boolean = this.bookUrl.isNotBlank() && this.bookUrl == bookUrl &&
        this.chapterIndex >= 0 && this.chapterIndex == chapterIndex &&
        this.chapterUrl.isNotBlank() && this.chapterUrl == chapterUrl &&
        this.sessionId > 0L && this.sessionId == sessionId &&
        this.planKey.isNotBlank() && this.planKey == planKey &&
        this.cueIndex >= 0 && this.cueIndex == cueIndex &&
        this.cueKey.isNotBlank() && this.cueKey == cueKey && role.isValid()
}
