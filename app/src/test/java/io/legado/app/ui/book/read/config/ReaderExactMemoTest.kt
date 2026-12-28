package io.legado.app.ui.book.read.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderExactMemoTest {
    @Test fun exactInputsReuseAndDifferentInputsRecompute() {
        val memo = ReaderExactMemo<List<Int>, String>()
        var solves = 0
        val original = listOf(1,2,3,4,5,6)
        assertEquals("1", memo.get(original) { (++solves).toString() })
        assertEquals("1", memo.get(original.toList()) { (++solves).toString() })
        for (index in original.indices) {
            val changed = original.toMutableList().also { it[index] = 100 + index }.toList()
            assertEquals((index+2).toString(), memo.get(changed) { (++solves).toString() })
        }
        assertEquals(7, solves)
    }

    @Test fun nullResultsAreCachedAndOldEntriesEvicted() {
        val memo = ReaderExactMemo<Pair<Int,Int>, String?>(2)
        var solves = 0
        val a = 1 to 60
        val b = 1 to 70
        val c = 2 to 70
        assertNull(memo.get(a) { solves++; null })
        assertEquals("B", memo.get(b) { solves++; "B" })
        assertNull(memo.get(a) { solves++; "wrong" })
        assertEquals("C", memo.get(c) { solves++; "C" })
        assertEquals("B2", memo.get(b) { solves++; "B2" })
        assertEquals(4, solves)
    }
}
