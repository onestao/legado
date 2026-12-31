package io.legado.app.model

import io.legado.app.data.AppDatabase
import io.legado.app.data.dao.OrdinaryProgressIdentity
import io.legado.app.data.entities.Book

/** Existing local reader settings only. Transaction receives current runtime
 * check from the actual reader owner; no retained Book is written. IO only. */
internal object ReadBookSettingsPersistence {
    private fun Book.matches(identity: OrdinaryProgressIdentity) =
        bookUrl == identity.bookUrl && origin == identity.origin && originName == identity.originName &&
            tocUrl == identity.tocUrl && name == identity.name && author == identity.author

    fun commitConfig(
        db: AppDatabase,
        identity: OrdinaryProgressIdentity,
        change: ReadBook.ReaderSettingChange,
        isCurrent: () -> Boolean,
    ): Boolean {
        var updated = false
        db.runInTransaction {
            if (!isCurrent()) return@runInTransaction
            val stored = db.bookDao.getBook(identity.bookUrl) ?: return@runInTransaction
            if (!stored.matches(identity) || !isCurrent()) return@runInTransaction
            val config = stored.readConfig?.copy() ?: Book.ReadConfig()
            when (change) {
                is ReadBook.ReaderSettingChange.ReSegment -> config.reSegment = change.value
                is ReadBook.ReaderSettingChange.DeleteTag -> config.delTag = if (change.enabled)
                    config.delTag or change.tag else config.delTag and change.tag.inv()
                is ReadBook.ReaderSettingChange.ReplaceRule -> config.useReplaceRule = change.value
                is ReadBook.ReaderSettingChange.ImageStyle -> {
                    config.imageStyle = change.style
                    if (change.setCoverAnimation) config.pageAnim = 0
                }
            }
            check(db.bookDao.updateReadConfigForSpeech(stored.bookUrl, config) == 1)
            updated = true
        }
        return updated
    }

    /** Charset has no targeted DAO; update exact freshly read current row
     * in the same transaction, changing only charset. Caller intentionally
     * retires that runtime's durable progress proof after success and reloads
     * the catalog. Never use old reader Book copy. */
    fun commitCharset(
        db: AppDatabase,
        identity: OrdinaryProgressIdentity,
        charset: String,
        isCurrent: () -> Boolean,
    ): Boolean {
        var updated = false
        db.runInTransaction {
            if (!isCurrent()) return@runInTransaction
            val stored = db.bookDao.getBook(identity.bookUrl) ?: return@runInTransaction
            if (!stored.matches(identity) || !isCurrent()) return@runInTransaction
            if (stored.charset != charset) {
                stored.charset = charset
                db.bookDao.updateRaw(stored)
            }
            updated = true
        }
        return updated
    }
}
