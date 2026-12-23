package io.legado.app.ui.book.read.page.provider

import android.app.Application
import io.legado.app.data.entities.BookChapter
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.TextPage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class TextChapterLayoutCompletionTest {

    private fun chapter(index: Int) = TextChapter(
        chapter = BookChapter(url = "chapter-$index", title = "Chapter $index", index = index),
        position = 0,
        title = "Chapter $index",
        chaptersSize = 200,
        sameTitleRemoved = false,
        isVip = false,
        isPay = false,
        effectiveReplaceRules = null
    )

    @Test
    fun repeatedChapterHandoffsPublishCompletionBeforeChannelEof() {
        repeat(100) { index ->
            val chapter = chapter(index)
            val channel = Channel<TextPage>(Channel.UNLIMITED)
            var callbacks = 0
            chapter.listener = object : LayoutProgressListener {
                override fun onLayoutCompleted() { callbacks++ }
            }
            var completedAtEof = false
            var callbackCountAtEof = -1
            channel.invokeOnClose {
                // Runs synchronously at the exact publication boundary, without scheduling luck.
                completedAtEof = chapter.isCompleted
                callbackCountAtEof = callbacks
            }
            assertFalse(chapter.isCompleted)
            completeChapterLayout(channel, chapter)
            assertTrue(channel.tryReceive().isClosed)
            assertTrue("chapter $index was not ready at EOF", completedAtEof)
            assertEquals(1, callbackCountAtEof)
            assertEquals(1, callbacks)
            assertNull(chapter.listener)
        }
    }

    @Test
    fun failingCompletionObserverDoesNotLeaveLayoutChannelOpen() {
        val chapter = chapter(0)
        val channel = Channel<TextPage>()
        val failure = IllegalStateException("observer failed")
        chapter.listener = object : LayoutProgressListener {
            override fun onLayoutCompleted() { throw failure }
        }
        val result = runCatching { completeChapterLayout(channel, chapter) }
        assertSame(failure, result.exceptionOrNull())
        assertTrue(chapter.isCompleted)
        assertTrue(channel.tryReceive().isClosed)
        assertNull(chapter.listener)
    }
}
