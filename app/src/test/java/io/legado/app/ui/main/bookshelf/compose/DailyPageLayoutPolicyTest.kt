package io.legado.app.ui.main.bookshelf.compose

import org.junit.Assert.*
import org.junit.Test

class DailyPageLayoutPolicyTest {
    @Test fun cachedBooksRemainContentDuringLoadOrFailure() {
        assertEquals(DailyPageLayoutPolicy.ContentState.CONTENT, DailyPageLayoutPolicy.contentState(12, false, false))
        assertEquals(DailyPageLayoutPolicy.ContentState.CONTENT, DailyPageLayoutPolicy.contentState(12, false, true))
    }

    @Test fun loadingNeverMasqueradesAsEmpty() {
        assertEquals(DailyPageLayoutPolicy.ContentState.LOADING, DailyPageLayoutPolicy.contentState(0, false, false))
        assertEquals(DailyPageLayoutPolicy.ContentState.EMPTY, DailyPageLayoutPolicy.contentState(0, true, false))
        assertEquals(DailyPageLayoutPolicy.ContentState.ERROR, DailyPageLayoutPolicy.contentState(0, false, true))
    }

    @Test fun narrowOrLargeFontBookListStacksStatus() {
        assertTrue(DailyPageLayoutPolicy.stackStatus(280f, 1f))
        assertTrue(DailyPageLayoutPolicy.stackStatus(390f, 2f))
        assertFalse(DailyPageLayoutPolicy.stackStatus(390f, 1f))
    }

    @Test fun coverNeverExpandsBeyondConfiguredSize() {
        assertEquals(94f, DailyPageLayoutPolicy.limitCoverWidth(94f, 390f), 0f)
        assertEquals(58f, DailyPageLayoutPolicy.limitCoverWidth(58f, 390f), 0f)
        assertTrue(DailyPageLayoutPolicy.limitCoverWidth(94f, 280f) < 94f)
    }

    @Test fun rankingRowsReserveTextSpaceAsFontIncreases() {
        assertEquals(88f, DailyPageLayoutPolicy.rankingRowHeight(88f, 1f), 0f)
        assertEquals(176f, DailyPageLayoutPolicy.rankingRowHeight(88f, 2f), 0f)
    }

    @Test fun recordMetricsSwitchToOneColumnAtVeryNarrowOrLargeFont() {
        assertTrue(DailyPageLayoutPolicy.singleMetricColumn(280f, 1f))
        assertTrue(DailyPageLayoutPolicy.singleMetricColumn(390f, 2f))
        assertFalse(DailyPageLayoutPolicy.singleMetricColumn(600f, 1.3f))
    }
}
