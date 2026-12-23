package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KnowledgeChapterCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun actualOnlineStableAndLegacyCachePathsAreReadWithoutChangingFiles() {
        val cache = temp.newFolder("book_cache", "book-a")
        val chapter = BookChapter(url="https://example.org/chapter/1", title="第一章", index=0, bookUrl="book-a")
        val stable = File(cache, chapter.contentCacheFileName())
        val legacy = File(cache, chapter.getFileName())
        val candidates = listOf(stable.name, legacy.name)
        assertTrue(KnowledgeChapterCache.read(cache,candidates,100) is KnowledgeChapterCache.Read.Missing)
        legacy.writeText("旧版缓存，甲遇见乙。")
        assertEquals("旧版缓存，甲遇见乙。", (KnowledgeChapterCache.read(cache,candidates,100) as KnowledgeChapterCache.Read.Available).content)
        stable.writeText("")
        assertEquals("旧版缓存，甲遇见乙。", (KnowledgeChapterCache.read(cache,candidates,100) as KnowledgeChapterCache.Read.Available).content)
        stable.writeText("新版缓存，甲遇见丙。")
        assertEquals("新版缓存，甲遇见丙。", (KnowledgeChapterCache.read(cache,candidates,100) as KnowledgeChapterCache.Read.Available).content)
        assertEquals("旧版缓存，甲遇见乙。",legacy.readText())
        assertEquals("新版缓存，甲遇见丙。",stable.readText())
    }

    @Test fun missingEmptyUnreadableAndBoundedCacheAreDistinct() {
        val cache = temp.newFolder("cache")
        val names=listOf("c-abc.nb")
        val file=File(cache,names.single())
        assertEquals("尚未缓存正文",(KnowledgeChapterCache.read(cache,names,10) as KnowledgeChapterCache.Read.Missing).reason)
        file.writeText(" ")
        assertEquals("缓存存在但正文为空",(KnowledgeChapterCache.read(cache,names,10) as KnowledgeChapterCache.Read.Missing).reason)
        file.delete()
        file.mkdir()
        assertEquals("缓存正文读取失败",(KnowledgeChapterCache.read(cache,names,10) as KnowledgeChapterCache.Read.Missing).reason)
        file.delete()
        file.writeText("0123456789abcdef")
        assertEquals("0123456789",(KnowledgeChapterCache.read(cache,names,10) as KnowledgeChapterCache.Read.Available).content)
    }

    @Test fun skipsUncachedAndVolumeWithoutConsumingSuccessfulQuotaOrOutsideScope() = runBlocking {
        val chapters=(0..60).map { BookChapter(bookUrl="book-a", url="https://example.org/$it",title="章$it",index=it,isVolume=it==25) } +
            BookChapter(bookUrl="other",url="https://other.org/31", title="其他书", index=31)
        val readIndices=mutableListOf<Int>()
        val result=KnowledgeInputs.collectChapters("book-a",chapters,10,55) { c ->
            readIndices += c.index
            if (c.index < 30) KnowledgeChapterCache.Read.Missing("尚未缓存正文")
            else KnowledgeChapterCache.Read.Available("甲遇见乙")
        }
        assertEquals((30..53).toList(),result.chapters.map { it.index })
        assertEquals(54,result.continuationIndex)
        assertFalse(25 in readIndices)
        assertTrue(readIndices.all { it in 10..55 })
        assertTrue(result.skipped.any { it.contains("卷标题") })
    }
}
