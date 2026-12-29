package io.legado.app.ui.book.read.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphRuleEditorBackPolicyTest {
    @Test fun api36NonEinkOnly() {
        assertFalse(ParagraphRuleEditorBackPolicy.usePlatformRoot(34, false))
        assertFalse(ParagraphRuleEditorBackPolicy.usePlatformRoot(35, false))
        assertTrue(ParagraphRuleEditorBackPolicy.usePlatformRoot(36, false))
        assertFalse(ParagraphRuleEditorBackPolicy.usePlatformRoot(36, true))
    }

    @Test fun compareRawEditorFieldsAndCookieNotNormalizedSnapshot() {
        val opening = listOf("name", "url", "ui", "3000", "script", "library")
        assertFalse(ParagraphRuleEditorBackPolicy.fieldsChanged(opening, opening.toList(), false, false))
        opening.indices.forEach { i ->
            val current = opening.toMutableList().apply { this[i] = this[i] + " " }
            assertTrue(ParagraphRuleEditorBackPolicy.fieldsChanged(opening, current, false, false))
        }
        assertTrue(ParagraphRuleEditorBackPolicy.fieldsChanged(opening, opening, false, true))
    }

    @Test fun cleanAndRevertedDraftReleaseOwner() {
        assertFalse(ParagraphRuleEditorBackPolicy.interceptBack(false, false, false, false, false, false))
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(true, false, false, false, false, false))
        assertFalse(ParagraphRuleEditorBackPolicy.interceptBack(false, false, false, false, false, false))
        assertTrue(ParagraphRuleEditorBackPolicy.canExit(false, false))
    }

    @Test fun childAndReadOnlyPasteRetainLocalOwnerButCanExit() {
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(false, true, false, false, false, false))
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(false, false, true, false, false, false))
        assertTrue(ParagraphRuleEditorBackPolicy.canExit(false, false))
    }

    @Test fun debugAdmissionConservativelyRetainsLegacyOwnerButAllowsExit() {
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(false, false, false, false, false, true))
        assertTrue(ParagraphRuleEditorBackPolicy.canExit(false, false))
    }

    @Test fun actualSaveAndSuccessfulResultCannotBeOvertakenByOrdinaryExit() {
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(false, false, false, true, false, false))
        assertFalse(ParagraphRuleEditorBackPolicy.canExit(true, false))
        assertTrue(ParagraphRuleEditorBackPolicy.interceptBack(false, false, false, false, true, false))
        assertFalse(ParagraphRuleEditorBackPolicy.canExit(false, true))
        assertTrue(ParagraphRuleEditorBackPolicy.canExit(false, false))
    }
}
