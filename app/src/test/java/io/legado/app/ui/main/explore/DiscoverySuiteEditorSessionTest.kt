package io.legado.app.ui.main.explore

import io.legado.app.data.entities.rule.ExploreKind
import io.legado.app.data.entities.rule.FlexChildStyle
import org.junit.Assert.*
import org.junit.Test

class DiscoverySuiteEditorSessionTest {
    private val originalTarget = DiscoverySuiteWidgetTarget("source-a", "tag1", "old display")
    private val widget = DiscoverySuiteWidget(id = "widget-a", title = "old", type = "random_books", targets = listOf(originalTarget))
    private val suite = DiscoverySuite(id = "suite-a", widgets = listOf(widget))
    private fun editor(original: DiscoverySuiteWidget? = widget, owner: Long = 1) =
        DiscoverySuiteEditorSession(owner, suite, original, original?.title ?: "new", "random_books")

    @Test fun dirtyBackDecisionRequiresExplicitConfirmation() {
        val clean = editor()
        val dirty = clean.copy(title = "changed")
        assertEquals(DiscoveryEditorBackDecision.Close, clean.backDecision(clean.owner, null, false))
        assertEquals(DiscoveryEditorBackDecision.Confirm, dirty.backDecision(dirty.owner, null, false))
        val request = DiscoveryEditorDiscardRequest(dirty.owner)
        val newerRequest = DiscoveryEditorDiscardRequest(dirty.owner)
        val foreign = DiscoveryEditorDiscardRequest(99)
        assertEquals(DiscoveryEditorBackDecision.Ignore, dirty.backDecision(dirty.owner, request, false))
        assertEquals(DiscoveryEditorBackDecision.Ignore, dirty.backDecision(dirty.owner, null, true))
        assertEquals(DiscoveryEditorBackDecision.Ignore, dirty.backDecision(99, null, false))
        assertTrue(dirty.canResolveDiscard(dirty.owner, request, request))
        assertFalse(dirty.canResolveDiscard(dirty.owner, foreign, foreign))
        assertFalse(dirty.canResolveDiscard(99, request, request))
        assertFalse(dirty.canResolveDiscard(dirty.owner, newerRequest, request))
        assertTrue(dirty.canResolveDiscard(dirty.owner, newerRequest, newerRequest))
        assertFalse(dirty.canResolveDiscard(dirty.owner, null, request))
        assertTrue(dirty.dirty)
    }

    @Test fun queryAndSelectionAreNotDirty() {
        val s = editor()
        assertFalse(s.dirty)
        assertFalse(s.copy(sourceQuery = "search", selectedSourceUrl = "source-b").dirty)
        assertTrue(s.copy(title = "change").dirty)
    }

    @Test fun undoTitleAndTargetRevertDirty() {
        val s = editor()
        val t = DiscoverySuiteWidgetTarget("source-b", "tag2", "new")
        assertTrue(s.toggle(t, "proof").dirty)
        assertFalse(s.toggle(t, "proof").toggle(t, "proof").dirty)
        assertFalse(s.copy(title = "change").copy(title = "old").dirty)
    }

    @Test fun currentOriginalMustMatchEntireWidget() {
        val s = editor()
        assertTrue(s.matches(suite))
        assertFalse(s.matches(null))
        assertFalse(s.matches(suite.copy(id = "another")))
        assertFalse(s.matches(suite.copy(widgets = emptyList())))
        assertFalse(s.matches(suite.copy(widgets = listOf(widget.copy(targets = listOf(originalTarget.copy(title = "changed")))))))
    }

    @Test fun newEditorRequiresSameSuiteSnapshot() {
        val a = editor(null, owner = 7)
        val b = editor(null, owner = 8)
        assertNotEquals(a.owner, b.owner)
        assertTrue(a.matches(suite))
        assertFalse(a.matches(suite.copy(name = "other")))
    }

    @Test fun newSelectionsPreserveImmutableExistingMetadata() {
        val s = editor()
        val b = DiscoverySuiteWidgetTarget("source-b", "tag2", "new")
        val c = DiscoverySuiteWidgetTarget("source-c", "tag3", "new")
        val result = s.toggle(b, "p1").toggle(c, "p2")
        assertEquals(listOf(originalTarget, b, c), result.targets)
        assertEquals(mapOf("source-b" to "p1", "source-c" to "p2"), result.newSourceFingerprints())
        assertEquals("old display", result.targets.first().title)
    }

    @Test fun sameSourceDifferentVersionMustFailClosed() {
        val b = DiscoverySuiteWidgetTarget("source-b", "tag2", "new")
        val c = b.copy(tagUrl = "tag3")
        val result = editor().toggle(b, "p1").toggle(c, "p2")
        assertTrue(result.newSourceFingerprints().containsKey("source-b"))
        assertNull(result.newSourceFingerprints()["source-b"])
    }

    @Test fun staleProofNotUsedWhenNeededTargetNotProven() {
        val target = DiscoverySuiteWidgetTarget("source-b", "tag2", "new")
        val result = editor().copy(targets = listOf(target))
        assertNull(result.newSourceFingerprints()["source-b"])
    }

    @Test fun typeTrimmingRemovesEvidenceAndRetainsOrder() {
        val b = DiscoverySuiteWidgetTarget("source-b", "tag2", "new")
        val s = editor().toggle(b, "proof").withType("horizontal_books")
        assertEquals(listOf(originalTarget), s.targets)
        assertTrue(s.selectedEvidence.isEmpty())
        assertTrue(s.dirty)
    }

    @Test fun boundedSelectionDoesNotTruncateExisting() {
        val s = editor()
        val choices = (1..35).map { DiscoverySuiteWidgetTarget("source-$it", "new-$it", "title") }
        val full = choices.fold(s) { draft, target -> draft.toggle(target, "p") }
        assertEquals(30, full.targets.size)
        assertEquals(originalTarget, full.targets.first())
        val rank = full.withType("rank_buttons")
        assertEquals(9, rank.targets.size)
        assertEquals(rank, rank.toggle(choices.last(), "p"))
    }

    @Test fun storeDelimiterCollisionDoesNotAdmitSecondTarget() {
        val a = DiscoverySuiteWidgetTarget("one", "two\nthree", "a")
        val b = DiscoverySuiteWidgetTarget("one\ntwo", "three", "b")
        val s = editor(null).toggle(a, "proof1")
        assertEquals(a.selectionKey(), b.selectionKey())
        assertEquals(s, s.toggle(b, "proof2"))
    }

    @Test fun newEditorIdRemainsFixedAcrossDraftCopies() {
        val s = editor(null).copy(creationId = "unique-new-widget")
        assertEquals(s.creationId, s.copy(title = "changed").withType("horizontal_books").creationId)
        assertFalse(s.matches(suite.copy(widgets = suite.widgets + widget.copy(id = s.creationId!!))))
    }

    @Test fun fallbackRechecksCurrentSelectionRatherThanOldSnapshot() {
        val old = editor().copy(selectedSourceUrl = "removed")
        val fresh = old.copy(selectedSourceUrl = "chosen-later")
        val available = listOf("first", "chosen-later")
        assertEquals("first", old.fallbackSource(available))
        assertNull(fresh.fallbackSource(available))
        assertNull(old.fallbackSource(emptyList()))
    }

    @Test fun requestTokensAreIndependentAndOneUse() {
        val epoch = DiscoverySuiteTagEpoch()
        val a = epoch.begin("a")!!
        val b = epoch.begin("b")!!
        assertNull(epoch.begin("a"))
        assertFalse(epoch.owns("a", b))
        assertFalse(epoch.finish("a", b))
        assertTrue(epoch.owns("a", a))
        assertTrue(epoch.finish("a", a))
        val next = epoch.begin("a")!!
        assertFalse(epoch.finish("a", a))
        assertTrue(epoch.owns("a", next))
        assertTrue(epoch.finish("b", b))
    }

    @Test fun separateEpochDoesNotAcceptOldToken() {
        val previous = DiscoverySuiteTagEpoch()
        val next = DiscoverySuiteTagEpoch()
        val oldToken = previous.begin("same")!!
        val newToken = next.begin("same")!!
        assertFalse(next.owns("same", oldToken))
        assertFalse(next.finish("same", oldToken))
        assertTrue(next.owns("same", newToken))
    }
}


/** R2 regression cases: run these alone when checking the shared resolver diagnostic boundary. */
class DiscoverySuiteResolverErrorTest {
    private fun diagnostic(error: Throwable): ExploreKind =
        ExploreKind("ERROR:${error.localizedMessage}", error.stackTraceToString())

    @Test fun sharedCatchShapeRecognizesRealThrowableRendering() {
        assertTrue(diagnostic(IllegalStateException("failure")).isDiscoveryResolverError())
        assertTrue(diagnostic(IllegalStateException()).isDiscoveryResolverError())
        assertTrue(diagnostic(IllegalStateException("null")).isDiscoveryResolverError())
        assertTrue(diagnostic(IllegalStateException("line one\nline two")).isDiscoveryResolverError())
    }

    @Test fun similarTitlesAndUrlsAreNotEnoughToRejectTag() {
        val error = diagnostic(IllegalStateException("failure"))
        assertFalse(ExploreKind(error.title, "https://example.invalid/errors").isDiscoveryResolverError())
        assertFalse(error.copy(title = "Normal title").isDiscoveryResolverError())
        assertFalse(error.copy(title = "ERROR:different").isDiscoveryResolverError())
        assertFalse(ExploreKind("ERROR:failure", "java.lang.IllegalStateException: failure\nnot a stack frame").isDiscoveryResolverError())
        assertFalse(ExploreKind("ERROR:failure", "java.lang.IllegalStateException: failure\n").isDiscoveryResolverError())
    }

    @Test fun exactOptionalDefaultsArePartOfTheDiagnosticEnvelope() {
        val error = diagnostic(IllegalStateException("failure"))
        listOf(
            error.copy(type = ExploreKind.Type.text),
            error.copy(action = ""),
            error.copy(chars = emptyArray()),
            error.copy(default = ""),
            error.copy(viewName = ""),
            error.copy(style = FlexChildStyle())
        ).forEach { assertFalse(it.isDiscoveryResolverError()) }
    }

    @Test fun mixedResolverResultRetainsNormalItemsInOrderAndSuppressesDiagnostic() {
        val first = ExploreKind("ERROR: news", "https://example.invalid/news")
        val bad = diagnostic(IllegalStateException("failure"))
        val last = ExploreKind("Normal", "@js: result")
        val mixed = listOf(first, bad, last).withoutDiscoveryResolverDiagnostics()
        assertTrue(mixed.failed)
        assertEquals(2, mixed.kinds.size)
        assertSame(first, mixed.kinds[0])
        assertSame(last, mixed.kinds[1])
        assertTrue(admitsDiscoveryTagCatalog(mixed.failed, mixed.kinds.any { it.discoverySelectableUrl() != null }))

        val only = listOf(bad).withoutDiscoveryResolverDiagnostics()
        assertTrue(only.failed)
        assertTrue(only.kinds.isEmpty())
        assertFalse(admitsDiscoveryTagCatalog(only.failed, only.kinds.any { it.discoverySelectableUrl() != null }))
        val button = ExploreKind("Preview action", "https://example.invalid/action", type = ExploreKind.Type.button)
        val failedWithButton = listOf(bad, button).withoutDiscoveryResolverDiagnostics()
        assertEquals(listOf(button), failedWithButton.kinds)
        assertFalse(admitsDiscoveryTagCatalog(failedWithButton.failed,
            failedWithButton.kinds.any { it.discoverySelectableUrl() != null }))

        val normal = listOf(first, last).withoutDiscoveryResolverDiagnostics()
        assertFalse(normal.failed)
        assertEquals(listOf(first, last), normal.kinds)
        assertTrue(admitsDiscoveryTagCatalog(false, false))
    }

    @Test fun diagnosticActionCannotAdmitTargetOrProofAndOriginalRemainsExact() {
        val original = DiscoverySuiteWidgetTarget("source", "old-tag", "old legitimate")
        val widget = DiscoverySuiteWidget(id = "widget", title = "original", targets = listOf(original))
        val suite = DiscoverySuite(id = "suite", widgets = listOf(widget))
        val draft = DiscoverySuiteEditorSession(1, suite, widget, "original", "random_books")
        val bad = diagnostic(IllegalStateException("failure"))
        val target = DiscoverySuiteWidgetTarget("source", bad.url.orEmpty().trim(), "truncated label")
        val result = draft.toggleResolved(bad, target, "valid-fingerprint")
        assertSame(draft, result)
        assertEquals(listOf(original), result.targets)
        assertTrue(result.selectedEvidence.isEmpty())
        assertTrue(result.newSourceFingerprints().isEmpty())
        assertFalse(result.dirty)
    }

    @Test fun validResolvedUrlStillSelectsAndWrongKindOrUrlIsRejected() {
        val suite = DiscoverySuite(id = "suite")
        val draft = DiscoverySuiteEditorSession(1, suite, null, "new", "random_books")
        val kind = ExploreKind("ERROR: legitimate title", "@js: result")
        val target = DiscoverySuiteWidgetTarget("source", kind.url!!, "legitimate")
        val next = draft.toggleResolved(kind, target, "proof")
        assertEquals(listOf(target), next.targets)
        assertEquals(mapOf("source" to "proof"), next.newSourceFingerprints())
        assertSame(draft, draft.toggleResolved(kind.copy(type = ExploreKind.Type.button), target, "proof"))
        assertSame(draft, draft.toggleResolved(kind, target.copy(tagUrl = "other"), "proof"))
    }
}
