package io.legado.app.ui.book.read.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightRuleEditorBackPolicyTest {
    @Test fun nativeRootOnlyOnNonEinkAndroid16OrLater() {
        assertFalse(HighlightRuleEditorBackPolicy.usePlatformRoot(35, false))
        assertFalse(HighlightRuleEditorBackPolicy.usePlatformRoot(36, true))
        assertTrue(HighlightRuleEditorBackPolicy.usePlatformRoot(36, false))
    }

    @Test fun cleanAndRevertedDraftReleaseNativeRoot() {
        assertFalse(HighlightRuleEditorBackPolicy.interceptBack(true, false, false, false))
        assertTrue(HighlightRuleEditorBackPolicy.interceptBack(true, true, false, false))
        assertFalse(HighlightRuleEditorBackPolicy.interceptBack(true, false, false, false))
        assertTrue(HighlightRuleEditorBackPolicy.canExit(true, false))
    }

    @Test fun failedLoadCanEscapeAndRestoredDirtyDoesNotPretendClean() {
        assertFalse(HighlightRuleEditorBackPolicy.isDirty(false, false, false, false))
        assertFalse(HighlightRuleEditorBackPolicy.isDirty(true, false, true, true))
        assertTrue(HighlightRuleEditorBackPolicy.isDirty(true, false, false, true))
        assertTrue(HighlightRuleEditorBackPolicy.isDirty(true, false, true, false))
        assertTrue(HighlightRuleEditorBackPolicy.isDirty(true, true, true, true))
    }

    @Test fun actualSaveRetainsOwnerEvenOnCleanDraft() {
        assertTrue(HighlightRuleEditorBackPolicy.interceptBack(true, false, true, false))
        assertFalse(HighlightRuleEditorBackPolicy.canExit(true, true))
        assertFalse(HighlightRuleEditorBackPolicy.interceptBack(true, false, false, false))
    }

    @Test fun assetLookupRevokesNativePreviewButDoesNotBlockOrdinaryExit() {
        assertTrue(HighlightRuleEditorBackPolicy.interceptBack(true, false, false, true))
        assertTrue(HighlightRuleEditorBackPolicy.canExit(true, false))
        assertFalse(HighlightRuleEditorBackPolicy.interceptBack(true, false, false, false))
    }

    @Test fun legacyRootNeverInstallsAdditionalInterception() {
        assertFalse(HighlightRuleEditorBackPolicy.interceptBack(false, true, true, true))
        assertTrue(HighlightRuleEditorBackPolicy.canExit(false, true))
    }
}
