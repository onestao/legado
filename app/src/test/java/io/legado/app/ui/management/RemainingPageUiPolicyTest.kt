package io.legado.app.ui.management

import org.junit.Assert.*
import org.junit.Test

class RemainingPageUiPolicyTest {
    @Test fun classicExpansionFollowsProviderIdentityAcrossReorderAndFilter() {
        assertEquals(2, RemainingPageUiPolicy.expandedIndex(listOf("first", "second", "active"), "active"))
        assertEquals(0, RemainingPageUiPolicy.expandedIndex(listOf("active", "first", "second"), "active"))
        assertEquals(-1, RemainingPageUiPolicy.expandedIndex(listOf("first", "second"), "active"))
    }

    @Test fun oldProviderOrPreviousBindingCannotRenderIntoCurrentRow() {
        val old = Any()
        val active = Any()
        assertFalse(RemainingPageUiPolicy.isCurrentBinding(active, old, "provider-a", "provider-a"))
        assertFalse(RemainingPageUiPolicy.isCurrentBinding(active, active, "provider-b", "provider-a"))
        assertFalse(RemainingPageUiPolicy.isCurrentBinding(null, null, "provider-a", "provider-a"))
        assertTrue(RemainingPageUiPolicy.isCurrentBinding(active, active, "provider-a", "provider-a"))
    }

    @Test fun listRulePreviewIsBoundedAndNeverExecutesOrEditsPattern() {
        val original = "(?<=header)\\w+\n<script>"
        assertEquals("(?<=header)\\w+↵<script>", RemainingPageUiPolicy.preview(original))
        assertEquals("(?<=…", RemainingPageUiPolicy.preview(original, 4))
        assertEquals("", RemainingPageUiPolicy.preview(null))
        assertEquals("(?<=header)\\w+\n<script>", original)
    }
}
