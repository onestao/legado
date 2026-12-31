package io.legado.app.ui.main.my

import org.junit.Assert.*
import org.junit.Test

class MyPagePresentationTest {
    @Test fun sameQueryOnReentryKeepsMeasuredAnchor() {
        val model = MyPagePresentation("ai")
        val owner = Any()
        model.attach(model.revision, owner)
        model.record(model.revision, owner, MyPagePresentation.Position(2, 17, "AI"))
        model.detach(model.revision, owner)
        assertFalse(model.changeQuery("ai"))
        assertEquals(MyPagePresentation.Position(0, 17, "AI"), model.position!!.resolve(listOf("AI", "other")))
    }

    @Test fun deliberateQueryChangeResetsExactlyOnceAndRejectsOldDispose() {
        val model = MyPagePresentation("")
        val old = Any()
        model.attach(0L, old)
        model.record(0L, old, MyPagePresentation.Position(3, 12, "old"))
        assertTrue(model.changeQuery("file"))
        assertEquals(1L, model.revision)
        assertNull(model.position)
        model.record(0L, old, MyPagePresentation.Position(4, 40, "old"))
        assertFalse(model.changeQuery("file"))
        assertNull(model.position)
        val now = Any()
        model.attach(1L, now)
        model.record(1L, now, MyPagePresentation.Position(0, 2, "file"))
        assertEquals(MyPagePresentation.Position(0, 2, "file"), model.position)
    }

    @Test fun oldMountCannotOverwriteOrDetachNewOwnerOfSameQuery() {
        val model = MyPagePresentation("")
        val outgoing = Any()
        val incoming = Any()
        model.attach(0L, outgoing)
        model.attach(0L, incoming)
        model.record(0L, outgoing, MyPagePresentation.Position(4, 40, "old"))
        model.detach(0L, outgoing)
        assertNull(model.position)
        model.record(0L, incoming, MyPagePresentation.Position(1, 9, "new"))
        assertEquals(MyPagePresentation.Position(1, 9, "new"), model.position)
    }

    @Test fun missingSectionFallsBackToClampedIndexWithoutIncompatibleOffset() {
        val position = MyPagePresentation.Position(4, 121, "removed")
        assertEquals(MyPagePresentation.Position(1, 0, "b"), position.resolve(listOf("a", "b")))
        assertEquals(MyPagePresentation.Position(0, 0, null), position.resolve(emptyList()))
    }

    @Test fun measuredTopFractionClampedOnlyAgainstChangedRealLimit() {
        assertEquals(-30f, myMeasuredTopOffset(-100f, -50f, -60f)!!, 0f)
        assertEquals(-60f, myMeasuredTopOffset(-100f, -110f, -60f)!!, 0f)
        assertEquals(0f, myMeasuredTopOffset(-100f, -30f, 0f)!!, 0f)
        assertNull(myMeasuredTopOffset(-100f, -30f, -100f))
        assertNull(myMeasuredTopOffset(-Float.MAX_VALUE, -30f, -100f))
        assertNull(myMeasuredTopOffset(-100f, -30f, -Float.MAX_VALUE))
    }

    @Test fun initialPreferenceSyncDoesNotStartServiceAndExplicitWriteDispatchesOnce() {
        val owner = MyWebPreferenceActionOwner()
        var dispatched = 0
        val changed = { owner.preferenceChanged { dispatched++ } }
        owner.synchronize(changed)
        assertEquals(0, dispatched)
        owner.explicit(changed) { dispatched++ }
        assertEquals(1, dispatched)
        changed() // genuine external preference write
        assertEquals(2, dispatched)
    }

    @Test fun preferenceWriteFailureCannotMuteFutureExternalAction() {
        val owner = MyWebPreferenceActionOwner()
        var dispatched = 0
        try {
            owner.explicit({ error("write failed") }) { dispatched++ }
            fail("write should fail")
        } catch (_: IllegalStateException) {
            assertEquals(0, dispatched)
        }
        owner.preferenceChanged { dispatched++ }
        assertEquals(1, dispatched)
    }
}
