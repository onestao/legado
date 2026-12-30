package io.legado.app.lib.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderDirectionalPreviewTest {
    @Test fun onlyExactDebugTestPackageAndRuntimeSupportExposePreview() {
        val testPackage = "io.legado.app.tts.test"
        assertTrue(readerDirectionalPreviewAllowed(true, testPackage, 33))
        assertTrue(readerDirectionalPreviewAllowed(true, testPackage, 36))
        assertFalse(readerDirectionalPreviewAllowed(true, testPackage, 32))
        assertFalse(readerDirectionalPreviewAllowed(false, testPackage, 36))
        assertFalse(readerDirectionalPreviewAllowed(true, "io.legado.app.tts", 36))
        assertFalse(readerDirectionalPreviewAllowed(true, "io.legado.app.tts.test.test", 36))
    }

    @Test fun sessionStartsOffAndRequiresExplicitOptInAndCanBeTurnedOff() {
        val session = ReaderDirectionalPreviewSession()
        assertFalse(session.isEnabled(true))
        session.setEnabled(true, true)
        assertTrue(session.isEnabled(true))
        assertFalse(session.isEnabled(false))
        session.setEnabled(true, false)
        assertFalse(session.isEnabled(true))
    }

    @Test fun rejectedSelectionAndFreshSessionNeverCarryOldOptIn() {
        val session = ReaderDirectionalPreviewSession()
        session.setEnabled(false, true)
        assertFalse(session.isEnabled(true))
        session.setEnabled(true, true)
        assertTrue(session.isEnabled(true))
        assertFalse(ReaderDirectionalPreviewSession().isEnabled(true))
        session.setEnabled(false, true)
        assertFalse(session.isEnabled(true))
    }
}
