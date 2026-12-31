package io.legado.app.ui.main.bookshelf.style2

import org.junit.Assert.*
import org.junit.Test

class ShelfPagePresentationTest {
    @Test fun oldSameGroupAndSortCannotReturnAfterABARestart() {
        val owner = ShelfPageQueryOwner()
        val a = owner.begin(1, 2)
        assertTrue(owner.canRestore(a, 1, 2))
        val b = owner.begin(2, 2)
        val aAgain = owner.begin(1, 2)
        assertFalse(owner.acceptDatabase(a, 1, 2))
        assertFalse(owner.acceptFailure(b, 1, 2))
        assertFalse(owner.canRestore(a, 1, 2))
        assertTrue(owner.canRestore(aAgain, 1, 2))
    }

    @Test fun validEmptyDatabaseAndFailureCannotBeOverwrittenByLateCache() {
        val owner = ShelfPageQueryOwner()
        val request = owner.begin(1, 2)
        assertTrue(owner.acceptDatabase(request, 1, 2))
        assertFalse(owner.canRestore(request, 1, 2))
        assertTrue(owner.acceptDatabase(request, 1, 2)) // later DB emission same live request
        val retry = owner.begin(1, 2)
        assertTrue(owner.canRestore(retry, 1, 2))
        assertTrue(owner.acceptFailure(retry, 1, 2))
        assertFalse(owner.canRestore(retry, 1, 2))
        owner.invalidate()
        assertFalse(owner.acceptDatabase(retry, 1, 2))
    }

    @Test fun sortChangesInvalidateActualRequestEvenBeforeReplacement() {
        val owner = ShelfPageQueryOwner()
        val request = owner.begin(4, 1)
        assertFalse(owner.acceptDatabase(request, 4, 3))
        assertFalse(owner.canRestore(request, 4, 3))
        val replacement = owner.begin(4, 3)
        assertTrue(owner.acceptDatabase(replacement, 4, 3))
    }

    @Test fun pendingExactSortIoCannotAdmitOldOrResolveTwice() {
        val owner = ShelfPageQueryOwner()
        val pending = owner.begin(4)
        assertNull(pending.sort)
        assertFalse(owner.canRestore(pending, 4, 0))
        val newer = owner.begin(4)
        assertFalse(owner.resolveSort(pending, 4, 3))
        assertTrue(owner.resolveSort(newer, 4, 2))
        assertFalse(owner.resolveSort(newer, 4, 3))
        assertTrue(owner.canRestore(newer, 4, 2))
        assertFalse(owner.canRestore(newer, 4, 3))
    }

    @Test fun retainedScrollWaitsForActualKeyThenSeedsCorrectReorderedIndex() {
        val memory = ShelfPositionMemory()
        val scope = ShelfPositionScope(1, 2)
        memory.save(scope, ShelfPosition("book:saved", 7, 31))
        assertNull(memory.resolve(scope, listOf("folder:1"), complete = false))
        assertEquals(ShelfPosition("book:saved", 1, 31),
            memory.resolve(scope, listOf("folder:1", "book:saved"), complete = true))
        assertEquals(ShelfPosition("book:other", 1, 0),
            memory.resolve(scope, listOf("folder:1", "book:other"), complete = true))
        assertEquals(ShelfPosition.Top, memory.resolve(scope, emptyList(), complete = true))
        val differentLayout = ShelfPositionScope(1, 0)
        assertEquals(ShelfPosition.Top, memory.resolve(differentLayout, listOf("book:saved"), complete = true))
    }

    @Test fun hiddenExplicitGotoTopCannotBeResurrectedByOldDisposalAndConsumesOnce() {
        val memory = ShelfPositionMemory()
        val a = ShelfPositionScope(1, 0)
        val b = ShelfPositionScope(2, 0)
        memory.save(a, ShelfPosition("book:old", 4, 17))
        memory.requestTop(a)
        memory.save(a, ShelfPosition("book:retired", 5, 22))
        assertEquals(ShelfPosition.Top, memory.resolve(a, listOf("book:retired"), true))
        assertFalse(memory.consumeTop(b))
        assertTrue(memory.consumeTop(a))
        assertFalse(memory.consumeTop(a))
        memory.save(a, ShelfPosition("book:new", 3, 11))
        assertEquals(ShelfPosition("book:new", 0, 11), memory.resolve(a, listOf("book:new"), true))
        memory.requestTop(a)
        memory.discardTopUnless(b)
        assertFalse(memory.consumeTop(a))
        memory.clear()
        assertEquals(ShelfPosition.Top, memory.resolve(a, listOf("book:new"), true))
    }

    @Test fun explicitSavedGroupPositionCanRestoreAcrossFreshViewOwner() {
        val scope = ShelfPositionScope(5, 3)
        val old = ShelfPositionMemory()
        old.save(scope, ShelfPosition("book:real", 8, 27))
        val stored = requireNotNull(old.savedPosition(scope))
        val restored = ShelfPositionMemory()
        restored.restore(scope, stored)
        assertEquals(ShelfPosition("book:real", 1, 27),
            restored.resolve(scope, listOf("book:other", "book:real"), true))
    }

    @Test fun realBodyInitialPlacementAdmittedOnceNotRecreatedOnDataChange() {
        val latch = ShelfInitialPositionLatch()
        assertNull(latch.resolve(null))
        val first = ShelfPosition("book:real", 3, 42)
        assertSame(first, latch.resolve(first))
        assertSame(first, latch.resolve(null))
        assertSame(first, latch.resolve(ShelfPosition.Top))
        assertEquals(ShelfPosition.Top, ShelfInitialPositionLatch().resolve(ShelfPosition.Top))
    }

    @Test fun olderQueuedSameCacheWriteCannotSupersedeLatestOrClearIt() {
        val tickets = ShelfSnapshotWriteTickets()
        val a1 = tickets.issue("style2-a")
        val b = tickets.issue("style2-b")
        val a2 = tickets.issue("style2-a")
        assertFalse(tickets.isLatest(a1))
        assertTrue(tickets.isLatest(a2))
        assertTrue(tickets.isLatest(b))
        tickets.finish(a1)
        assertTrue(tickets.isLatest(a2))
        tickets.finish(a2)
        assertFalse(tickets.isLatest(a2))
        assertTrue(tickets.isLatest(b))
    }
}
