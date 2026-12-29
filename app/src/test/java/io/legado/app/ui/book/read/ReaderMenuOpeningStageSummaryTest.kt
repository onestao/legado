package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderMenuOpeningStageSummaryTest {
    private fun summary(
        mountFinished: Long? = 40,
        commit: Long? = 50,
        alreadyLogged: Boolean = false,
        mount: Long? = 20,
        details: Map<String, Long> = emptyMap(),
        epoch: Long = 1,
        currentEpoch: Long = epoch,
        active: Boolean = true,
        closing: Boolean = false,
        legacy: Boolean = false
    ) = readerMenuOpeningStageSummary(
        epoch = epoch, currentEpoch = currentEpoch, presentationActive = active,
        closing = closing, legacySolid = legacy,
        startedMs = 10, mountStartMs = mount,
        mountFinishedMs = mountFinished, firstComposeCommitMs = commit,
        mountDetail = details, alreadyLogged = alreadyLogged
    )

    @Test fun mountFirstWaitsForCommit() {
        assertNull(summary(commit = null))
        assertEquals("epoch=1 start=10 mount=20 mountFinished=40 firstComposeCommit=50", summary())
    }

    @Test fun synchronousCommitWaitsForMountReturn() {
        assertNull(summary(mountFinished = null, commit = 30))
        assertEquals("epoch=1 start=10 mount=20 mountFinished=40 firstComposeCommit=30",
            summary(commit = 30))
    }

    @Test fun alreadyLoggedAndMissingMountDoNotEmit() {
        assertNull(summary(alreadyLogged = true))
        assertNull(summary(mount = null))
    }

    @Test fun inactiveClosingStaleAndLegacyOpeningsDoNotEmit() {
        assertNull(summary(active = false))
        assertNull(summary(closing = true))
        assertNull(summary(currentEpoch = 2))
        assertNull(summary(legacy = true))
    }

    @Test fun reversingCloseRetainsSameEpochDedupAndNewEpochMayEmit() {
        assertNull(summary(closing = true, alreadyLogged = true))
        assertNull(summary(closing = false, alreadyLogged = true))
        assertEquals("epoch=1 start=10 mount=20 mountFinished=40 firstComposeCommit=50",
            summary(closing = false))
        assertEquals("epoch=2 start=10 mount=20 mountFinished=40 firstComposeCommit=50",
            summary(epoch = 2))
    }

    @Test fun logsFixedNumericFieldsAndOmitsUnknownOrMissingDetails() {
        assertEquals(
            "epoch=1 start=10 mount=20 mountFinished=40 firstComposeCommit=30" +
                " attachStart=21 attachEnd=39 themeEnter=22 contentEnter=23" +
                " styleInputsReady=24 appearanceReady=25 fontStart=26 fontsReady=26",
            summary(commit = 30, details = mapOf(
                "private path" to 11L, "appearanceReady" to 25L, "attachEnd" to 39L,
                "contentEnter" to 23L, "attachStart" to 21L, "themeEnter" to 22L,
                "styleInputsReady" to 24L, "fontStart" to 26L, "fontsReady" to 26L
            ))
        )
    }
}
