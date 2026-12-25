package io.legado.app.ui.main.explore

import io.legado.app.data.entities.rule.ExploreKind
import org.junit.Assert.*
import org.junit.Test

class DiscoverGroupingPolicyTest {
    @Test fun globalSelectorsRemainIndependentOfOrdinaryGroups() {
        fun selector(name: String, group: String? = null) =
            DiscoverTagItem(ExploreKind(title = name, type = ExploreKind.Type.select,
                action = "local action", chars = arrayOf<String?>("one", "two")), name,
                DiscoverTagItem.Role.GlobalSelect, group)
        val selectors = listOf(selector("A"), selector("B"), selector("C"))
        val only = normalizeDiscoverGroupItems(selectors, "other")
        assertEquals(selectors, only)
        assertTrue(only.all { it.group == null })
        assertTrue(listVisibleDiscoverGroups(only).isEmpty())
        assertFalse(isVisibleDiscoverGroupItem(selector("unexpected", "old").copy(
            kind = ExploreKind(title = "unexpected", type = ExploreKind.Type.select, url = "fixture"))))

        val globalScript = DiscoverTagItem(ExploreKind(title = "script", action = "local action"),
            "script", DiscoverTagItem.Role.ScriptUrl)
        val url = DiscoverTagItem(ExploreKind(title = "books", url = "fixture"), "books",
            DiscoverTagItem.Role.UrlTag)
        val action = DiscoverTagItem(ExploreKind(title = "action", action = "local action"),
            "action", DiscoverTagItem.Role.ActionButton)
        val mixed = normalizeDiscoverGroupItems(selectors + globalScript + url + action, "other")
        assertEquals(6, mixed.size)
        assertEquals(selectors + globalScript, mixed.take(4))
        assertTrue(mixed.take(4).all { it.group == null })
        assertEquals(listOf("other", "other"), mixed.takeLast(2).map { it.group })
        assertEquals(listOf("other"), listVisibleDiscoverGroups(mixed))

        val alreadyGrouped = selectors + globalScript + url.copy(group = "second") +
            action.copy(group = "first") + url.copy(group = "second", text = "more")
        assertEquals(alreadyGrouped, normalizeDiscoverGroupItems(alreadyGrouped, "other"))
        assertEquals(listOf("second", "first"), listVisibleDiscoverGroups(alreadyGrouped))
        assertTrue(listVisibleDiscoverGroups(listOf(selector("old", "other"))).isEmpty())
        assertEquals(3, normalizeDiscoverGroupItems(selectors + globalScript, "other")
            .count { it.role == DiscoverTagItem.Role.GlobalSelect })
        assertTrue(listVisibleDiscoverGroups(normalizeDiscoverGroupItems(selectors + globalScript, "other")).isEmpty())
    }
}
