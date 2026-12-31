package io.legado.app.ui.main.explore

import org.junit.Assert.*
import org.junit.Test

class ExplorePresentationMemoryTest {
    private val list = ExplorePresentationMemory.Scope("modern-list", listOf("source", "tag"))
    private val grid = ExplorePresentationMemory.Scope("modern-grid", listOf("source", "tag"))

    @Test fun exactKeyRestoresMeasuredItemAfterReorderWithoutCrossingScope() {
        val memory = ExplorePresentationMemory()
        val owner = Any()
        memory.acquire(list, owner)
        memory.save(list, owner, ExplorePresentationMemory.Position(4, 35, "book-b"))
        memory.release(list, owner)
        val measured = memory.position(list)!!
        assertEquals(ExplorePresentationMemory.Position(1, 35, "book-b"),
            measured.resolve(listOf("book-a", "book-b", "book-c")))
        assertNull(memory.position(grid))
        assertNull(memory.position(list.copy(identity = listOf("different-source", "tag"))))
    }

    @Test fun retiredOwnerCannotReplaceNewMountOrResetPage() {
        val memory = ExplorePresentationMemory()
        val old = Any()
        val new = Any()
        memory.acquire(list, old)
        memory.save(list, old, ExplorePresentationMemory.Position(2, 50, "old"))
        memory.acquire(list, new)
        memory.save(list, old, ExplorePresentationMemory.Position(7))
        memory.release(list, old)
        memory.save(list, new, ExplorePresentationMemory.Position(3, 10, "new"))
        assertEquals(3, memory.position(list)?.index)
        memory.reset(list)
        memory.save(list, new, ExplorePresentationMemory.Position(9))
        assertNull(memory.position(list))
    }

    @Test fun temporaryEmptyModelDoesNotDestroyStoredValueAndShrunkListClamps() {
        val memory = ExplorePresentationMemory()
        val owner = Any()
        val saved = ExplorePresentationMemory.Position(8, 90, "removed")
        memory.acquire(list, owner)
        memory.save(list, owner, saved)
        assertEquals(ExplorePresentationMemory.Position(0), saved.resolve(emptyList()))
        assertEquals(saved, memory.position(list))
        assertEquals(ExplorePresentationMemory.Position(1, 0, "b"), saved.resolve(listOf("a", "b")))
        assertEquals(ExplorePresentationMemory.Position(1, 0, "b"),
            saved.copy(index = 1).resolve(listOf("a", "b")))
    }

    @Test fun rankSelectionIsExactAndPagerFractionClamps() {
        val memory = ExplorePresentationMemory()
        val rank = ExplorePresentationMemory.Scope("suite-rank", listOf("suite-a", "widget-a", "t1", "t2"))
        memory.selectTarget(rank, "t2")
        assertEquals("t2", memory.selectedTarget(rank, listOf("t1","t2")))
        assertNull(memory.selectedTarget(rank, listOf("t1")))
        assertNull(memory.selectedTarget(rank.copy(identity = listOf("suite-b", "widget-a", "t1", "t2")), listOf("t1","t2")))
        assertEquals(ExplorePresentationMemory.Position(2, fraction = 0.25f),
            ExplorePresentationMemory.Position(2, fraction = 0.25f).page(4))
        assertEquals(ExplorePresentationMemory.Position(0),
            ExplorePresentationMemory.Position(2, fraction = 0.25f).page(1))
    }

    @Test fun scrollSignalConsumedOnlyOnceAndModesRemainIndependent() {
        val memory = ExplorePresentationMemory()
        assertFalse(memory.shouldScrollToTop("modern", 0))
        assertTrue(memory.shouldScrollToTop("modern", 1))
        memory.didScrollToTop("modern", 1)
        assertFalse(memory.shouldScrollToTop("modern", 1))
        assertTrue(memory.shouldScrollToTop("modern", 2))
        assertTrue(memory.shouldScrollToTop("suite", 1))
    }

    @Test fun primitiveSnapshotStorageIsBounded() {
        val memory = ExplorePresentationMemory(limit = 2)
        val scopes = (1..3).map { list.copy(identity = listOf("source", it.toString())) }
        for (scope in scopes) {
            val owner = Any()
            memory.acquire(scope, owner)
            memory.save(scope, owner, ExplorePresentationMemory.Position(1))
            memory.release(scope, owner)
        }
        assertNull(memory.position(scopes.first()))
        assertNotNull(memory.position(scopes.last()))
    }
}
