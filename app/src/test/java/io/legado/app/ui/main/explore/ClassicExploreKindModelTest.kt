package io.legado.app.ui.main.explore

import org.junit.Assert.*
import org.junit.Test

class ClassicExploreKindModelTest {
    private val source = ClassicExploreSourceRevision("source-A", 1L)

    @Test fun sameSourceBinderJoinsOneRequestAndHiddenCompletionRetainsData() {
        val model = ClassicExploreKindModel<List<String>>()
        val request = checkNotNull(model.begin(source, false))
        assertTrue(model.isLoading(source))
        assertNull(model.begin(source, false))
        // No render owner is required to publish valid business data. The
        // adapter separately admits a fresh holder/lease to read this value.
        assertTrue(model.publish(request, listOf("genre")))
        assertFalse(model.isLoading(source))
        assertEquals(listOf("genre"), model.snapshot(source))
    }

    @Test fun explicitRefreshSupersedesOldCompletionAndCancellation() {
        val model = ClassicExploreKindModel<String>()
        val old = checkNotNull(model.begin(source, false))
        val fresh = checkNotNull(model.begin(source, true))
        assertFalse(model.publish(old, "old"))
        model.cancel(old)
        assertTrue(model.isLoading(source))
        assertTrue(model.publish(fresh, "new"))
        assertEquals("new", model.snapshot(source))
    }

    @Test fun exactSourceRevisionAndIndependentSourceKeysRemainDistinct() {
        val model = ClassicExploreKindModel<String>()
        val edited = source.copy(lastUpdateTime = 2L)
        val other = ClassicExploreSourceRevision("source-B", 1L)
        val old = checkNotNull(model.begin(source, false))
        val b = checkNotNull(model.begin(other, false))
        val fresh = checkNotNull(model.begin(edited, false))
        assertFalse(model.publish(old, "old"))
        assertTrue(model.publish(b, "other"))
        assertTrue(model.publish(fresh, "edited"))
        assertNull(model.snapshot(source))
        assertEquals("edited", model.snapshot(edited))
        assertEquals("other", model.snapshot(other))
    }

    @Test fun actualAdapterCommitRejectsOldHolderEditedSourceAndRevokedLease() {
        val owner = Any()
        val reusedHolderOwner = Any()
        assertTrue(classicExploreCanPublish(owner, owner, source, source, source.url, true, true))
        assertFalse(classicExploreCanPublish(reusedHolderOwner, owner, source, source, source.url, true, true))
        assertFalse(classicExploreCanPublish(owner, owner, source, source.copy(lastUpdateTime = 2L), source.url, true, true))
        assertFalse(classicExploreCanPublish(owner, owner, source, null, source.url, true, true))
        assertFalse(classicExploreCanPublish(owner, owner, source, source, source.url, true, false))
        assertFalse(classicExploreCanPublish(owner, owner, source, source, null, true, true))
        assertTrue(classicExploreCanPublish(owner, owner, source, source, null, false, true))
    }

    @Test fun lifetimeClearRevokesOldDataRequestsWithoutResurrection() {
        val model = ClassicExploreKindModel<String>()
        assertTrue(model.publish(checkNotNull(model.begin(source, false)), "committed"))
        val old = checkNotNull(model.begin(source, true))
        model.clear()
        assertNull(model.snapshot(source))
        assertFalse(model.publish(old, "stale"))
        val replacement = checkNotNull(model.begin(source, false))
        model.cancel(old)
        assertTrue(model.publish(replacement, "latest"))
        assertEquals("latest", model.snapshot(source))
    }
}
