package io.legado.app.help.readaloud

import io.legado.app.ui.book.read.page.entities.ReadSelectionPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudResumePolicyTest {
    private fun position(chapter: Int, offset: Int = 42, book: String = "book") =
        ReadSelectionPosition(book, chapter, "chapter-$chapter", offset)

    @Test fun readerNewChapterNeverSilentlyResumesOldAudio() {
        assertTrue(ReadAloudResumePolicy.needsChoice(position(8), position(3), null, null))
    }

    @Test fun staleChapterUrlNeverCountsAsSameChapter() {
        assertTrue(ReadAloudResumePolicy.needsChoice(position(3), position(3).copy(chapterUrl = "older"), 2, 2))
    }

    @Test fun manualPageChangeInSameChapterOffersChoice() {
        assertTrue(ReadAloudResumePolicy.needsChoice(position(3, 500), position(3, 100), 5, 1))
    }

    @Test fun ordinarySamePagePauseResumeDoesNotInterruptWithDialog() {
        assertFalse(ReadAloudResumePolicy.needsChoice(position(3, 105), position(3, 100), 1, 1))
        assertFalse(ReadAloudResumePolicy.needsChoice(position(3), position(3), 1, 1, true))
    }

    @Test fun explicitScrollPositionUsesExactOffset() {
        assertTrue(ReadAloudResumePolicy.needsChoice(position(3, 105), position(3, 100), 1, 1, true))
    }

    @Test fun differentBookCannotOfferAnotherBooksAudio() {
        assertFalse(ReadAloudResumePolicy.needsChoice(position(8, book = "new"), position(3), null, null))
        assertNull(ReadAloudResumePolicy.position(ReadAloudProgressState()))
        val state = ReadAloudProgressState(bookUrl = "book", chapterIndex = 3,
            chapterUrl = "chapter-3", chapterPosition = 219)
        assertEquals(position(3, 219), ReadAloudResumePolicy.position(state))
    }
}
