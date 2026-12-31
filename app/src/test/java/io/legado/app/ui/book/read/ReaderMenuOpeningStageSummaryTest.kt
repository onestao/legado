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

    @Test fun layoutDetailDistinguishesRealMeasuredAndNativeRecordStages() {
        val marks = LongArray(READER_MENU_OPENING_DETAIL_COUNT) { 100L + it }
        val line = readerMenuOpeningDetailSummary(
            epoch = 3, marks = marks, bottomFirstSizeMs = 150, positivePlanMs = 160,
            paletteCommittedMs = 170, top = ReaderMenuOpeningRecordDetail(180_000_000, 1_200_000,
                181_500_000, 300_000, 2), bottom = ReaderMenuOpeningRecordDetail(182_000_000, 400_000,
                182_000_000, 400_000, 1))
        assertEquals("epoch=3 topMemoLookup=107 bottomMemoLookup=108" +
            " topSolverEnter=100 topSolverReturn=101 bottomSolverEnter=102 bottomSolverReturn=103" +
            " topViewportEnter=104 topHostEnter=105 topFirstSize=106" +
            " bottomPanelEnter=109 bottomBodyEnter=110 bottomGridViewport=111 bottomHostEnter=112" +
            " bottomFirstSize=150 globalLayoutFirstValid=113 pairedGeometryReady=114 pairedConfigureEnd=115" +
            " positivePlan=160 paletteCommitted=170" +
            " topFirstRecordStartNs=180000000 topFirstRecordDurationNs=1200000" +
            " topAdmittedRecordStartNs=181500000 topAdmittedRecordDurationNs=300000 topRecordCaptures=2" +
            " bottomFirstRecordStartNs=182000000 bottomFirstRecordDurationNs=400000" +
            " bottomAdmittedRecordStartNs=182000000 bottomAdmittedRecordDurationNs=400000 bottomRecordCaptures=1",
            line)
    }

    @Test fun missingOrUnadmittedNativeRecordNeverImputesZeroWork() {
        val line = checkNotNull(readerMenuOpeningDetailSummary(1,
            LongArray(READER_MENU_OPENING_DETAIL_COUNT) { -1L },
            null,null,null,ReaderMenuOpeningRecordDetail(0,0,0,0,0),null))
        val fields = line.split(' ').associate { token ->
            token.substringBefore('=') to token.substringAfter('=').toLong()
        }
        assertEquals(1L,fields.getValue("epoch"))
        assertEquals(30,fields.size)
        assertEquals(setOf(-1L),fields.filterKeys { it != "epoch" }.values.toSet())
        assertNull(readerMenuOpeningDetailSummary(1,LongArray(9),null,null,null,null,null))
        assertNull(readerMenuOpeningDetailSummary(-1,LongArray(READER_MENU_OPENING_DETAIL_COUNT),null,null,null,null,null))
    }
}
