package io.legado.app.help.knowledge

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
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

    /** Fully read chapters by default; current partial chapter is excluded. No uncached network fetch. */
    suspend fun chapters(book: Book, from: Int, to: Int): ChapterBatch = withContext(IO) {
        val count = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        require(count > 0) { "没有可读取的章节" }
        require(from in 0 until count && to in from until count) { "请选择有效章节范围" }
        val selected = appDb.bookChapterDao.getChapterList(book.bookUrl, from, to)
        val results = mutableListOf<ChapterText>()
        val missing = mutableListOf<String>()
        var consumed = 0
        var next: Int? = null
        for ((i, chapter) in selected.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (i >= MAX_CHAPTERS_PER_BATCH || consumed >= MAX_CHARS_PER_BATCH) {
                next = chapter.index
                break
            }
            val raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
            if (raw.isNullOrBlank()) {
                missing.add(chapter.title)
                continue
            }
            val remaining = MAX_CHARS_PER_BATCH - consumed
            // Never silently truncate a chapter and still label it fully analyzed.
            if (raw.length > remaining) {
                if (results.isEmpty()) {
                    results += ChapterText(chapter.index, chapter.title + "（本批仅前段）", raw.take(remaining))
                    missing.add(chapter.title + " 后段未分析，需缩小范围或分段")
                } else next = chapter.index
                break
            }
            results += ChapterText(chapter.index, chapter.title, raw)
            consumed += raw.length
        }
        ChapterBatch(results, missing, next, from, to)
    }
}
