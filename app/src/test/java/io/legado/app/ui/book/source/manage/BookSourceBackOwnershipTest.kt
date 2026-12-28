package io.legado.app.ui.book.source.manage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookSourceBackOwnershipTest {
    private fun allows(
        query: String = "",
        focused: Boolean = false,
        menu: Boolean = false,
        ime: Boolean? = false,
        ready: Boolean = true,
        parent: Boolean = true,
        platform: Boolean = true
    ) = bookSourceAllowsPlatformExit(query, focused, menu, ime, ready, parent, platform)

    @Test fun quietEmptyPageWithParentAllowsNativeBack() {
        assertTrue(allows())
    }

    @Test fun everyNonemptyQueryIncludingWhitespaceRemainsAppOwned() {
        for (query in listOf("test", " ", "\t", "group:fixture")) assertFalse(allows(query = query))
    }

    @Test fun focusedSearchImeMenuAndUnknownInsetsRemainAppOwned() {
        assertFalse(allows(focused = true))
        assertFalse(allows(menu = true))
        assertFalse(allows(ime = true))
        assertFalse(allows(ime = null))
    }

    @Test fun missingWindowParentOrPlatformOptInRemainAppOwned() {
        assertFalse(allows(ready = false))
        assertFalse(allows(parent = false))
        assertFalse(allows(platform = false))
    }
}
