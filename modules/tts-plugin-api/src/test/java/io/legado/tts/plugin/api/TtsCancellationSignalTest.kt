package io.legado.tts.plugin.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsCancellationSignalTest {

    @Test
    fun cancelNotifiesListenerOnceAndThrows() {
        val signal = TtsCancellationSignal()
        assertFalse(signal.isCancelled)
        var calls = 0
        signal.setOnCancelListener { calls++ }
        signal.throwIfCancelled()

        signal.cancel()
        signal.cancel()

        assertTrue(signal.isCancelled)
        assertEquals(1, calls)
        assertTrue(runCatching { signal.throwIfCancelled() }.exceptionOrNull() is TtsPluginCancelledException)
    }

    @Test
    fun listenerAttachedAfterCancelRunsImmediately() {
        val signal = TtsCancellationSignal()
        signal.cancel()
        var called = false
        signal.setOnCancelListener { called = true }
        assertTrue(called)
    }
}
