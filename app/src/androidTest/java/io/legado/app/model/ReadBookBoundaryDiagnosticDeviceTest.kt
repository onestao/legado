package io.legado.app.model

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Baseline diagnostic, not optimized handoff acceptance: a synthetic producer
 * holds a real generation before publishing its result, or installs an
 * incomplete synthetic TextChapter via the real slot installer.
 * The normal replacement fetch/layout is production code against local cached
 * text. No real network source, TTS engine, API calls, or user book is involved.
 * Private method reflection is intentionally constrained to diagnostic control
 * of the two race points; do not count this as real transport/layout timing
 * reproduction. These baseline assertions must be replaced by positive
 * preservation assertions when implementing the actual handoff.
 */
@RunWith(AndroidJUnit4::class)
class ReadBookBoundaryDiagnosticDeviceTest {
    @Test fun nativeReaderLateAdjacentFetchGenerationCannotOverwriteReplacement() =
        exercise(direct = false, partialInstalled = false)
    @Test fun directReaderIncompleteAdjacentSlotIsDiscardedAndCurrentCompletesOnce() =
        exercise(direct = true, partialInstalled = true)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun main(task: () -> Unit) = instrumentation.runOnMainSync { task() }
    private fun method(name: String, vararg types: Class<*>) =
        ReadBook::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }
    private fun layoutKey() = method("currentChapterLayoutKey").invoke(ReadBook) as String
    private fun begin(index: Int, key: String) =
        method("beginChapterLoad", Int::class.javaPrimitiveType!!, String::class.java)
            .invoke(ReadBook, index, key) as Long
    private fun currentGeneration(index: Int): Long? =
        method("currentChapterLoadGeneration", Int::class.javaPrimitiveType!!)
            .invoke(ReadBook, index) as Long?
    private fun seed(): Long = (ReadBook::class.java.getDeclaredField("chapterLoadGenerationSeed")
        .apply { isAccessible = true }.get(ReadBook) as AtomicLong).get()
    private fun install(book: Book, index: Int, key: String, generation: Long, chapter: TextChapter) =
        method("installChapterSlot", String::class.java, Int::class.javaPrimitiveType!!,
            String::class.java, Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
            TextChapter::class.java).invoke(ReadBook, book.bookUrl, index, key, generation, 1, chapter) as Boolean

    private class RecordingCallback : ReadBook.CallBack {
        val events = ConcurrentLinkedQueue<String>()
        override fun upMenuView() = Unit
        override fun loadChapterList(book: Book) = Unit
        override fun openDirectTextChapter(index: Int, characterPosition: Int, success: (() -> Unit)?) =
            error("Unexpected explicit open")
        override fun upContent(relativePosition: Int, resetPageOffset: Boolean, success: (() -> Unit)?) {
            events.add("visual:$relativePosition")
            success?.invoke()
        }
        override suspend fun upContentAwait(relativePosition: Int, resetPageOffset: Boolean, success: (() -> Unit)?) {
            upContent(relativePosition, resetPageOffset, success)
        }
        override fun pageChanged() { events.add("page") }
        override fun onReadAloudChapterChanged(chapterIndex: Int, direction: Int) {
            events.add("direct:$chapterIndex:$direction")
        }
        override fun contentLoadFinish() { events.add("complete") }
        override fun upPageAnim(upRecorder: Boolean) = Unit
        override fun notifyBookChanged() = Unit
        override fun sureNewProgress(progress: BookProgress) = Unit
        override fun cancelSelect() = Unit
    }

    private fun exercise(direct: Boolean, partialInstalled: Boolean) {
        require(context.packageName == "io.legado.app.tts.test")
        require(InstrumentationRegistry.getArguments().getString("boundary_fixture") == "disposable-emulator-only")
        require(android.os.Build.FINGERPRINT.lowercase().contains("generic") ||
            android.os.Build.MODEL.lowercase().contains("sdk"))
        // Only a fresh isolated app deployment; refuse to replace an active reader.
        check(ReadBook.book == null && ReadBook.callBack == null && !BaseReadAloudService.isRun)
        val marker = File(context.noBackupFilesDir, "boundary-diagnostic-fixture")
        check(marker.createNewFile() || marker.readText() == "offline-boundary")
        marker.writeText("offline-boundary")
        val mode = if (direct) "direct" else "native"
        val fixture = File(context.cacheDir, "boundary-fixture-$mode.txt")
        fixture.writeText("Fixture only")
        val book = Book(bookUrl = fixture.absolutePath, origin = BookType.localTag,
            originName = fixture.name, name = "Boundary diagnostic $mode", author = "Fixture",
            type = BookType.local or BookType.text)
        val chapters = (0..1).map { index ->
            BookChapter(bookUrl = book.bookUrl, url = "fixture-$mode-$index", title = "Chapter $index", index = index)
        }
        assertNull(appDb.bookDao.getBook(book.bookUrl))
        val oldEngine = AppConfig.textReadEngine
        val callback = RecordingCallback()
        val currentText = "Synthetic replacement chapter.\n" + "Replacement statement.\n".repeat(5)
        val incomplete = TextChapter(chapters[1], 1, chapters[1].title, 2, false, false, false, null)
        var abandoned = -1L
        var before = -1L
        var startedAt = -1L
        val prefix = "stale producer text must never replace current"
        try {
            appDb.bookDao.insert(book)
            appDb.bookChapterDao.insert(*chapters.toTypedArray())
            chapters.forEach { BookHelp.saveText(book, it, if (it.index == 1) currentText else "Initial chapter.") }
            main {
                AppConfig.textReadEngine = if (direct) TextReadEnginePolicy.EPUB else TextReadEnginePolicy.NATIVE
                ReadBook.resetData(book, notifyContent = false)
                ChapterProvider.upViewSize(720, 1000)
                ReadBook.curTextChapter = TextChapter(chapters[0], 0, chapters[0].title, 2,
                    false, false, false, null).apply { isCompleted = true }
                ReadBook.callBack = callback
                assertEquals(2, ReadBook.chapterSize)
                assertEquals(0, ReadBook.durChapterIndex)
                val key = layoutKey()
                abandoned = begin(1, key)
                before = seed()
                assertEquals(abandoned, currentGeneration(1))
                if (partialInstalled) {
                    assertTrue(install(book, 1, key, abandoned, incomplete))
                    assertSame(incomplete, ReadBook.nextTextChapter)
                    assertFalse(incomplete.isCompleted)
                }
                startedAt = SystemClock.elapsedRealtime()
                assertTrue(ReadBook.moveToNextChapter(true, fromReadAloud = true))
                assertEquals(1, ReadBook.durChapterIndex)
                assertEquals(0, ReadBook.durChapterPos)
                assertNotEquals(abandoned, currentGeneration(1))
                assertNotSame(incomplete, ReadBook.curTextChapter)
                // Delayed synthetic producer calls the real callback after cancellation.
                ReadBook.contentLoadFinish(book, chapters[1], prefix, resetPageOffset = false,
                    requestGeneration = abandoned)
            }
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var complete = false
            while (SystemClock.elapsedRealtime() < deadline && !complete) {
                main {
                    complete = ReadBook.curTextChapter?.let {
                        it.chapter.index == 1 && it.chapter.bookUrl == book.bookUrl && it.isCompleted
                    } == true && callback.events.count { it == "complete" } == 1
                }
                if (!complete) SystemClock.sleep(20)
            }
            assertTrue("Actual replacement current layout/callback did not complete", complete)
            main {
                assertTrue("A new generation was required", seed() > before)
                assertNotSame(incomplete, ReadBook.curTextChapter)
                val current = checkNotNull(ReadBook.curTextChapter)
                assertTrue(current.pages.joinToString(" ") { it.text }.contains("Replacement"))
                assertFalse(current.pages.joinToString(" ") { it.text }.contains(prefix))
                assertEquals(1, callback.events.count { it == "complete" })
                if (direct) {
                    assertEquals(1, callback.events.count { it == "direct:1:1" })
                    assertFalse(callback.events.any { it.startsWith("visual:") || it == "page" })
                } else {
                    assertFalse(callback.events.any { it.startsWith("direct:") })
                    assertTrue(callback.events.contains("visual:0"))
                }
            }
            android.util.Log.i("LegadoBoundaryFixture",
                "baseline mode=$mode partial=$partialInstalled elapsedMs=${SystemClock.elapsedRealtime() - startedAt} complete=1 generationReplaced=true")
        } finally {
            main {
                ReadBook.unregister(callback)
                ReadBook.clearTextChapter()
                ReadBook.book = null
                AppConfig.textReadEngine = oldEngine
            }
            chapters.forEach { BookHelp.delContent(book, it) }
            // Discard the test installation after this diagnostic; no shared DB cleanup.
            fixture.delete()
        }
    }
}
