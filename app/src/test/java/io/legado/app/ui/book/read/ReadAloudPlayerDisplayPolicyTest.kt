package io.legado.app.ui.book.read

import org.junit.Assert.*
import org.junit.Test

class ReadAloudPlayerDisplayPolicyTest {
    @Test fun scalesBodyNotItsDefaultAndProtectsLineHeight() {
        assertEquals(23f, ReadAloudPlayerTypography.font(23f,100,16f), .01f)
        assertEquals(32f, ReadAloudPlayerTypography.line(23f,32f,100,16f), .01f)
        assertEquals(16.1f, ReadAloudPlayerTypography.font(23f,70,16f), .01f)
        assertEquals(34.5f, ReadAloudPlayerTypography.font(23f,150,16f), .01f)
        assertEquals(48f, ReadAloudPlayerTypography.line(23f,32f,150,16f), .01f)
        assertEquals(11f, ReadAloudPlayerTypography.font(12f,0,11f), .01f)
        assertEquals(150, ReadAloudPlayerTypography.clamp(999))
        assertTrue(ReadAloudPanelLayout.immersiveLayout(320f,180f,1f,150).textFirst)
    }

    @Test fun boundedPagesCoverEveryIndexExactlyOnce() {
        val count = 433
        val pages = (0 until ReadAloudChapterPages.count(count)).map { ReadAloudChapterPages.range(it,count) }
        assertEquals((0 until count).toList(), pages.flatMap { it.toList() })
        assertTrue(pages.all { it.count() <= 12 })
        assertEquals(432..432, pages.last())
        assertEquals(3, ReadAloudChapterPages.pageFor(47,count))
        assertEquals(0, ReadAloudChapterPages.clamp(-1,count))
        assertEquals(pages.lastIndex, ReadAloudChapterPages.clamp(999,count))
        assertTrue(ReadAloudChapterPages.range(1,0).isEmpty())
    }

    @Test fun genuineIndexGapsVolumeAndOrderArePreserved() {
        val request = ReadAloudChapterPageRequest("book",2,50,4,0)
        val rows = listOf(ReadAloudChapterBrowseRow("book",27,"chapter",false),
            ReadAloudChapterBrowseRow("book",24,"volume",true))
        assertEquals(rows.reversed(), validatedChapterPage(request,rows))
        assertTrue(validatedChapterPage(request,emptyList()).isEmpty())
        assertNotEquals(request, request.copy(generation=1))
        assertNotEquals(request, request.copy(openToken=5))
    }

    @Test fun rejectsStaleBookDuplicateAndOutsidePage() {
        val request = ReadAloudChapterPageRequest("book",2,50,4,0)
        val row = ReadAloudChapterBrowseRow("book",24,"chapter",false)
        for (bad in listOf(listOf(row,row),listOf(row.copy(bookUrl="other")),listOf(row.copy(index=36)))) {
            assertThrows(IllegalArgumentException::class.java) { validatedChapterPage(request,bad) }
        }
    }
}
