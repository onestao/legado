package io.legado.app.ui.management

import org.junit.Assert.*
import org.junit.Test

class RemainingToolsUiPolicyTest {
    @Test fun outOfOrderDirectorySuccessAndFailureCannotReplaceCurrentListing() {
        val requests = LatestDirectoryRequest()
        val oldFolder = requests.next()
        val newFolder = requests.next()
        var accepted = emptyList<String>()
        var error: String? = null
        if (requests.accepts(newFolder)) accepted = listOf("/new/file.txt")
        if (requests.accepts(oldFolder)) accepted = listOf("/old/file.txt")
        if (requests.accepts(oldFolder)) error = "stale directory failure"
        assertEquals(listOf("/new/file.txt"), accepted)
        assertNull(error)
        assertFalse(RemainingToolsUiPolicy.isVisibleFile("/old/file.txt", accepted, false))
        assertTrue(RemainingToolsUiPolicy.isVisibleFile("/new/file.txt", accepted, false))
    }

    @Test fun loadingAndDeletedRowsCannotBeUsedForOpenOrConfirmedDelete() {
        assertFalse(RemainingToolsUiPolicy.isVisibleFile("/root/a.txt", listOf("/root/a.txt"), true))
        assertFalse(RemainingToolsUiPolicy.isVisibleFile("/root/a.txt", emptyList(), false))
        assertTrue(RemainingToolsUiPolicy.isVisibleFile("/root/a.txt", listOf("/root/a.txt"), false))
    }

    @Test fun favoriteGroupFollowsIdentityThroughReorderAndFallsBackSafelyAfterDeletion() {
        assertEquals(2, RemainingToolsUiPolicy.favoriteGroupPosition(listOf("c", "a", "b"), "b", 0))
        assertEquals(0, RemainingToolsUiPolicy.favoriteGroupPosition(listOf("a"), "deleted", 4))
        assertNull(RemainingToolsUiPolicy.favoriteGroupPosition(emptyList(), "deleted", 4))
    }

    @Test fun logFollowingRequiresExplicitChoiceAndActualEntries() {
        assertFalse(RemainingToolsUiPolicy.shouldFollowLogs(false, 200))
        assertFalse(RemainingToolsUiPolicy.shouldFollowLogs(true, 0))
        assertTrue(RemainingToolsUiPolicy.shouldFollowLogs(true, 1))
    }
}
