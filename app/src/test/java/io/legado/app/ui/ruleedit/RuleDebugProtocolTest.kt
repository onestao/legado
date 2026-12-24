package io.legado.app.ui.ruleedit

import org.junit.Assert.assertEquals
import org.junit.Test

class RuleDebugProtocolTest {
    @Test fun emptyOrShortQueriesInsertPrefixWithoutSending() {
        assertEquals("++" to false,debugPrefixCompletion("++",null))
        assertEquals("--" to false,debugPrefixCompletion("--",""))
        assertEquals("++" to false,debugPrefixCompletion("++","--"))
    }
    @Test fun originalPrefixAndSubmissionRemainExact() {
        assertEquals("++https://example.org/toc" to true,debugPrefixCompletion("++","https://example.org/toc"))
        assertEquals("--https://example.org/chapter" to true,debugPrefixCompletion("--","--https://example.org/chapter"))
        assertEquals("--++url" to true,debugPrefixCompletion("--","++url"))
    }
}
