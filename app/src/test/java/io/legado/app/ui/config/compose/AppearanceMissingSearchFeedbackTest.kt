package io.legado.app.ui.config.compose

import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceMissingSearchFeedbackTest {
    @Test fun onlyOptedInResumedExplicitSearchWithPendingTargetReports() {
        for (optedIn in listOf(false, true)) {
            for (origin in listOf(false, true)) {
                for (pending in listOf(false, true)) {
                    for (resumed in listOf(false, true)) {
                        assertEquals(optedIn && origin && pending && resumed,
                            shouldReportMissingSettingTarget(optedIn, origin, pending, resumed))
                    }
                }
            }
        }
    }
}
