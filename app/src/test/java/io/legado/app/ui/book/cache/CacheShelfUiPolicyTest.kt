package io.legado.app.ui.book.cache

import org.junit.Assert.*
import org.junit.Test

class CacheShelfUiPolicyTest {
    @Test fun exportSurvivesReorderButNeverSelectsReplacement() {
        assertEquals(listOf("A"), CacheShelfUiPolicy.resolveExportUrls(listOf("A"), listOf("B", "A")))
        assertNull(CacheShelfUiPolicy.resolveExportUrls(listOf("A"), listOf("B")))
    }

    @Test fun batchUsesOriginalSetAndFailsClosedIfAnyTargetMissing() {
        assertEquals(listOf("A", "B"), CacheShelfUiPolicy.resolveExportUrls(listOf("A", "B"), listOf("C", "B", "A")))
        assertNull(CacheShelfUiPolicy.resolveExportUrls(listOf("A", "B"), listOf("A", "C")))
        assertNull(CacheShelfUiPolicy.resolveExportUrls(emptyList(), listOf("A")))
    }

    @Test fun staleGenerationNeverReappearsAfterModeRoundTrip() {
        val display = CacheShelfUiPolicy.DisplayGeneration()
        val firstBook = display.next()
        val audio = display.next()
        val secondBook = display.next()
        assertFalse(display.accepts(firstBook))
        assertFalse(display.accepts(audio))
        assertTrue(display.accepts(secondBook))
    }

    @Test fun confirmationRejectsChangedContainerEvenIfBookKeyMatches() {
        val original = CacheStorageIdentity("S3|cache|A", "https://a.example", "books", "legado")
        val other = original.copy(storageKey = "S3|cache|B")
        val reconfigured = original.copy(bucket = "other")
        assertTrue(CacheShelfUiPolicy.isSameStorage(original, original.copy()))
        assertFalse(CacheShelfUiPolicy.isSameStorage(original, other))
        assertFalse(CacheShelfUiPolicy.isSameStorage(original, reconfigured))
        assertFalse(CacheShelfUiPolicy.isSameStorage(null, original))
    }

    @Test fun selectorIdentityUsesEchoedTokenNotTransientContractRequestCode() {
        assertTrue(CacheShelfUiPolicy.matchesFolderResult("selection", "selection"))
        assertFalse(CacheShelfUiPolicy.matchesFolderResult("selection", null))
        assertFalse(CacheShelfUiPolicy.matchesFolderResult("selection", "other"))
        assertFalse(CacheShelfUiPolicy.matchesFolderResult(null, null))
    }

    @Test fun staleModeOrSourceVariantCannotExecuteNewListAction() {
        val original = CacheUiIdentity("BOOK", "g", "s", "c")
        val replacement = CacheUiIdentity("BOOK", "g", "s2", "c2")
        val audio = CacheUiIdentity("AUDIO", "g", "s", "c")
        assertFalse(CacheShelfUiPolicy.isVisibleCacheIdentity("AUDIO", original, listOf(audio)))
        assertFalse(CacheShelfUiPolicy.isVisibleCacheIdentity("BOOK", original, listOf(replacement)))
        assertTrue(CacheShelfUiPolicy.isVisibleCacheIdentity("BOOK", original, listOf(replacement, original)))
    }
}
