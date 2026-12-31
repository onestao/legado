package io.legado.app.ui.book.toc.rule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TocRuleMenuOwnershipTest {

    @Test fun sameAttachedRuleAdmittedAfterMove() {
        assertTrue(tocRuleHeaderRowCanDispatch(true, 17L, 17L))
    }

    @Test fun recycledDetachedOrMissingRuleRejected() {
        assertFalse(tocRuleHeaderRowCanDispatch(true, 17L, 18L))
        assertFalse(tocRuleHeaderRowCanDispatch(false, 17L, 17L))
        assertFalse(tocRuleHeaderRowCanDispatch(true, 17L, null))
    }

}
