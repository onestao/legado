package io.legado.app.ui.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceKitEditorBackPolicyTest {
    @Test fun nativeRootOnlyForTarget36DefaultOnNonEinkAndroid16() {
        assertFalse(AppearanceKitEditorBackPolicy.usePlatformRoot(33, false))
        assertFalse(AppearanceKitEditorBackPolicy.usePlatformRoot(34, false))
        assertFalse(AppearanceKitEditorBackPolicy.usePlatformRoot(35, false))
        assertTrue(AppearanceKitEditorBackPolicy.usePlatformRoot(36, false))
        assertFalse(AppearanceKitEditorBackPolicy.usePlatformRoot(36, true))
    }

    @Test fun cleanDraftHasNoLeafBackInterception() {
        assertFalse(AppearanceKitEditorBackPolicy.interceptBack(dirty = false, writing = false))
        assertTrue(AppearanceKitEditorBackPolicy.canExit(writing = false))
    }

    @Test fun dirtyDraftRetainsLegacyCommittedDiscard() {
        assertTrue(AppearanceKitEditorBackPolicy.interceptBack(dirty = true, writing = false))
        assertTrue(AppearanceKitEditorBackPolicy.canExit(writing = false))
        // Reverting the edit to its opening value releases the guard.
        assertFalse(AppearanceKitEditorBackPolicy.interceptBack(dirty = false, writing = false))
    }

    @Test fun writeOwnsBackRegardlessOfDraftAndReleasesWhenFinished() {
        assertTrue(AppearanceKitEditorBackPolicy.interceptBack(dirty = false, writing = true))
        assertTrue(AppearanceKitEditorBackPolicy.interceptBack(dirty = true, writing = true))
        assertFalse(AppearanceKitEditorBackPolicy.canExit(writing = true))
        assertTrue(AppearanceKitEditorBackPolicy.canExit(writing = false))
        assertFalse(AppearanceKitEditorBackPolicy.interceptBack(dirty = false, writing = false))
    }
}
