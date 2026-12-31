package io.legado.app.ui.main.explore

import org.junit.Assert.*
import org.junit.Test

class ExploreDialogOwnerTest {
    @Test fun revokeClosesOnlyOwnedDialogAndRejectsLateCallback() {
        val owner = ExploreDialogOwner()
        val closed = mutableListOf<String>()
        val old = owner.begin()
        owner.attach(old) { closed += "old" }
        owner.revoke()
        val next = owner.begin()
        owner.attach(next) { closed += "next" }
        assertFalse(owner.complete(old))
        assertTrue(owner.isCurrent(next))
        assertEquals(listOf("old"), closed)
        owner.revoke()
        assertEquals(listOf("old", "next"), closed)
    }

    @Test fun lateAttachClosesItsOwnHandleAndNeverReplacesCurrent() {
        val owner = ExploreDialogOwner()
        val closed = mutableListOf<String>()
        val old = owner.begin()
        val next = owner.begin()
        owner.attach(next) { closed += "next" }
        owner.attach(old) { closed += "old" }
        assertEquals(listOf("old"), closed)
        assertTrue(owner.complete(next))
        assertFalse(owner.complete(next))
        owner.revoke()
        assertEquals(listOf("old"), closed)
    }
}
