package io.legado.app.ui.book.changesource

import org.junit.Assert.*
import org.junit.Test

class ChangeSourceGroupMenuTest {
    private val menu = ChangeSourceGroupMenu()
    private fun build(groups: List<String>, selected: String = "", book: Boolean = true) =
        menu.snapshot(groups, selected, "Group", "All", book)

    @Test fun allAndNamedSameLabelAreDifferent() {
        val snapshot = build(listOf("All", "FB", "Ea"), "All")
        assertEquals(listOf("All", "All", "FB", "Ea"), snapshot.choices.map { it.label })
        assertEquals(4, snapshot.choices.map { it.id }.toSet().size)
        assertEquals("", menu.select(snapshot.choices.first(), snapshot))
        assertNull(menu.select(snapshot.choices[1], snapshot))
        val unchecked = build(listOf("All", "FB"), "FB")
        assertEquals("", menu.select(unchecked.choices[1], unchecked))
    }

    @Test fun orderAndDuplicateHandlingAndStableIds() {
        val first = build(listOf("", "A", "B", "A"))
        assertEquals(listOf("", "A", "B"), first.choices.map { it.name })
        val next = build(listOf("B", "A"))
        assertEquals(first.choices.associate { it.name to it.id }, next.choices.associate { it.name to it.id })
        assertNull(menu.select(first.choices[1], next))
        assertEquals("A", menu.select(next.choices.last(), next))
    }

    @Test fun removalAndReadditionCannotReviveStaleSelection() {
        val first = build(listOf("A"))
        build(emptyList())
        val next = build(listOf("A"))
        assertEquals(first.choices.last().id, next.choices.last().id)
        assertNull(menu.select(first.choices.last(), next))
    }

    @Test fun missingPersistedSelectionDisplaysAllOnlyAndCaptionsRemainDistinct() {
        val fallback = build(listOf("A"), "removed")
        assertEquals("Group", fallback.caption)
        assertTrue(fallback.choices.first().checked)
        assertNull(menu.select(fallback.choices.first(), fallback))
        val book = build(listOf("A"), "A")
        assertEquals("Group(A)", book.caption)
        val chapter = build(listOf("A"), "A", false)
        assertEquals("Group", chapter.caption)
        assertEquals("A", chapter.choices.single { it.checked }.name)
    }

    @Test fun unchangedEmissionDoesNotInvalidateCurrentMenuButSelectionChangeDoes() {
        val first = build(listOf("A", "B"))
        val unchanged = build(listOf("A", "B"))
        assertEquals(first, unchanged)
        assertEquals("A", menu.select(first.choices[1], unchanged))
        val selected = build(listOf("A", "B"), "B")
        assertNull(menu.select(first.choices[1], selected))
        assertEquals("A", menu.select(selected.choices[1], selected))
    }
}
