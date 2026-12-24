package io.legado.app.help.readaloud

import io.legado.app.ui.book.read.page.entities.ReadSelectionPosition

/** A reader entry must not silently resume audio from a different chapter/page. */
internal object ReadAloudResumePolicy {
    fun position(progress: ReadAloudProgressState): ReadSelectionPosition? {
        if (progress.bookUrl.isBlank() || progress.chapterIndex < 0 ||
            progress.chapterUrl.isBlank() || progress.chapterPosition < 0
        ) return null
        return ReadSelectionPosition(
            progress.bookUrl, progress.chapterIndex, progress.chapterUrl, progress.chapterPosition
        )
    }

    fun needsChoice(
        reader: ReadSelectionPosition,
        speech: ReadSelectionPosition,
        readerPage: Int?,
        speechPage: Int?,
        compareExactPosition: Boolean = false
    ): Boolean {
        if (reader.bookUrl != speech.bookUrl) return false
        if (reader.chapterIndex != speech.chapterIndex || reader.chapterUrl != speech.chapterUrl) return true
        if (readerPage != null && speechPage != null && readerPage != speechPage) return true
        return compareExactPosition && reader.chapterPosition != speech.chapterPosition
    }
}
