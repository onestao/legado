package io.legado.app.help.knowledge

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.CacheManifestHelper
import io.legado.app.help.book.isLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

object KnowledgeInputs {
    const val MAX_FILE_BYTES = 10 * 1024 * 1024
    const val MAX_CHAPTERS_PER_BATCH = 24
    const val MAX_CHARS_PER_BATCH = 120_000

    data class SourceFile(val name: String, val bytes: ByteArray)
    data class ChapterText(val index: Int, val title: String, val content: String)
    data class ChapterBatch(val chapters: List<ChapterText>, val skipped: List<String>,
                            val continuationIndex: Int?, val firstIndex: Int, val lastIndex: Int)

    suspend fun read(context: Context, uri: Uri): SourceFile = withContext(IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) null else {
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                        require(cursor.getLong(sizeColumn) <= MAX_FILE_BYTES) { "文件超过 10 MB，请拆分后导入" }
                    }
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameColumn >= 0) cursor.getString(nameColumn) else null
                }
            }.orEmpty().ifBlank { "导入资料" }
        val output = ByteArrayOutputStream()
        resolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                require(output.size() + n <= MAX_FILE_BYTES) { "文件超过 10 MB，请拆分后导入" }
                output.write(buffer, 0, n)
            }
        } ?: error("无法打开资料文件")
        require(output.size() > 0) { "文件没有内容" }
        SourceFile(name.take(240), output.toByteArray())
    }

    /** Only same-book/same-source cached manifests may substitute a missing Room directory. */
    private fun directory(book: Book): List<BookChapter> {
        val current = appDb.bookChapterDao.getChapterList(book.bookUrl)
        if (current.isNotEmpty() || book.isLocal) return current
        val manifest = CacheManifestHelper.read(book) ?: return emptyList()
        if (manifest.bookUrl != book.bookUrl || manifest.origin != book.origin) return emptyList()
        if (manifest.folderName.isNotBlank() && manifest.folderName != book.getFolderName()) return emptyList()
        return CacheManifestHelper.toChapters(manifest)
    }

    suspend fun chapterCount(book: Book): Int = withContext(IO) {
        directory(book).maxOfOrNull { it.index }?.let { it + 1 } ?: 0
    }

    /** Only user-selected chapters. Online content is read from the exact cache files used
     * by BookHelp/CacheBook; neither reader download fallback nor cloud sync is invoked. */
    suspend fun chapters(book: Book, from: Int, to: Int): ChapterBatch = withContext(IO) {
        val chapters = directory(book)
        val count = chapters.maxOfOrNull { it.index }?.let { it + 1 } ?: 0
        require(count > 0) { "没有本地目录或同源缓存目录，请先打开书籍目录" }
        require(from in 0 until count && to in from until count) { "请选择有效章节范围" }
        collectChapters(book.bookUrl, chapters, from, to) { chapter ->
            if (book.isLocal) {
                val raw = BookHelp.getContent(book, chapter)
                if (raw.isNullOrBlank()) KnowledgeChapterCache.Read.Missing("本地正文为空或不可用")
                else KnowledgeChapterCache.Read.Available(raw.take(MAX_CHARS_PER_BATCH + 1))
            } else {
                // getChapterCacheFileNames preserves stable URL-hash first, legacy title/index second.
                KnowledgeChapterCache.read(
                    BookHelp.getCacheDir(book),
                    BookHelp.getChapterCacheFileNames(book, chapter),
                    MAX_CHARS_PER_BATCH + 1
                )
            }
        }
    }

    internal suspend fun collectChapters(
        bookUrl: String, chapters: List<BookChapter>, from: Int, to: Int,
        read: (BookChapter) -> KnowledgeChapterCache.Read
    ): ChapterBatch {
        val selected = chapters.asSequence().filter { it.index in from..to && it.bookUrl == bookUrl }
            .sortedBy { it.index }.distinctBy { it.index }.toList()
        val byIndex = selected.associateBy { it.index }
        val results = mutableListOf<ChapterText>()
        val missing = mutableListOf<String>()
        var consumed = 0
        var next: Int? = null
        // Uncached entries and volume headers do not use the successful-chapter quota.
        for (index in from..to) {
            currentCoroutineContext().ensureActive()
            if (results.size >= MAX_CHAPTERS_PER_BATCH || consumed >= MAX_CHARS_PER_BATCH) {
                next = index
                break
            }
            val chapter = byIndex[index]
            if (chapter == null) {
                missing.add("第 ${index+1} 章：本地目录缺失")
                continue
            }
            if (chapter.isVolume) {
                missing.add("${chapter.title}：卷标题，无正文")
                continue
            }
            val cached = try { read(chapter)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { KnowledgeChapterCache.Read.Missing("正文读取失败") }
            if (cached is KnowledgeChapterCache.Read.Missing) {
                missing.add("${chapter.title}：${cached.reason}")
                continue
            }
            val raw = (cached as KnowledgeChapterCache.Read.Available).content
            val remaining = MAX_CHARS_PER_BATCH - consumed
            if (raw.length > remaining) {
                if (results.isEmpty()) {
                    results += ChapterText(chapter.index, chapter.title + "（本批仅前段）", raw.take(remaining))
                    missing.add(chapter.title + " 后段未分析，需分段")
                    if (index < to) next = index + 1
                } else next = index
                break
            }
            results += ChapterText(chapter.index, chapter.title, raw)
            consumed += raw.length
        }
        return ChapterBatch(results, missing, next, from, to)
    }
}
