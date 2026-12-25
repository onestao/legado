package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.ParagraphRule
import io.legado.app.ui.association.ParagraphRuleImportPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class ParagraphRuleActionsTest {
    @Test fun normalActionsAndCompactLoginArePreserved() {
        val normal = ParagraphRule(name = "fixture", script = "result")
        assertEquals(listOf(ParagraphRuleAction.EDIT, ParagraphRuleAction.EXPORT,
            ParagraphRuleAction.COPY, ParagraphRuleAction.VARS, ParagraphRuleAction.DELETE),
            paragraphRuleActions(normal, includeLogin = false))
        assertEquals(listOf(ParagraphRuleAction.EDIT, ParagraphRuleAction.EXPORT,
            ParagraphRuleAction.COPY, ParagraphRuleAction.VARS, ParagraphRuleAction.LOGIN,
            ParagraphRuleAction.DELETE), paragraphRuleActions(normal, includeLogin = true))
    }

    @Test fun largeReadOnlyRuleCannotEnterEditCopyOrVars() {
        // Pure in-memory metadata; never write a >4 MiB fixture into Room.
        val oversized = ParagraphRule(script = "x".repeat(ParagraphRuleImportPolicy.MAX_EDITABLE_BYTES.toInt() + 1))
        assertEquals(listOf(ParagraphRuleAction.EXPORT, ParagraphRuleAction.DELETE),
            paragraphRuleActions(oversized, includeLogin = false))
        assertEquals(listOf(ParagraphRuleAction.EXPORT, ParagraphRuleAction.LOGIN, ParagraphRuleAction.DELETE),
            paragraphRuleActions(oversized, includeLogin = true))
    }
}
