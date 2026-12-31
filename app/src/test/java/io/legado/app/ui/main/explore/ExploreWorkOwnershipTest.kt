package io.legado.app.ui.main.explore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreWorkOwnershipTest {
    @Test fun sameSourceTagAndRequestAcceptsOnlyOwnedResult() {
        val owner = ExploreWorkOwnership(3, "source" to "tag", 9)
        assertTrue(owner.isCurrent(3, "source" to "tag", 9))
        assertFalse(owner.isCurrent(3, "source" to "other", 9))
        assertFalse(owner.isCurrent(3, "source" to "tag", 10))
    }

    @Test fun sameSuiteAndWidgetRejectsOldRefreshAfterRecreate() {
        val owner = ExploreWorkOwnership(3, "suite" to "config", 9, "widget-config")
        assertFalse(owner.isCurrent(4, "suite" to "config", 9, "widget-config"))
        assertFalse(owner.isCurrent(3, "suite" to "other", 9, "widget-config"))
        assertFalse(owner.isCurrent(3, "suite" to "config", 9, "widget-other"))
        assertFalse(owner.isCurrent(3, "suite" to "config", null, "widget-config"))
        assertTrue(owner.isCurrent(3, "suite" to "config", 9, "widget-config"))
    }

    @Test fun retiredBusinessOwnerCannotPublishWithoutSourceIdentity() {
        val owner = ExploreWorkOwnership(1, "source" to "tag", 1)
        assertFalse(owner.isCurrent(1, null, 1))
    }
}
