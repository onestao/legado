package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.TtsCancellationSignal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class StreamingAudioInputStreamTest {

    @Test
    fun readsMultipleChunksUntilEof() {
        val signal = TtsCancellationSignal()
        val stream = StreamingAudioInputStream(signal)
        val producer = Thread {
            stream.push(byteArrayOf(1, 2, 3))
            stream.push(byteArrayOf(4, 5))
            stream.complete()
        }
        producer.start()

        val out = ByteArrayOutputStream()
        val buf = ByteArray(2)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        producer.join(2_000)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), out.toByteArray())
    }

    @Test
    fun propagatesProducerFailureAsIOException() {
        val signal = TtsCancellationSignal()
        val stream = StreamingAudioInputStream(signal)
        val producer = Thread {
            stream.push(byteArrayOf(10, 20))
            stream.fail(IllegalStateException("boom"))
        }
        producer.start()

        val buf = ByteArray(8)
        assertEquals(2, stream.read(buf))
        try {
            stream.read(buf)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("boom"))
        } finally {
            producer.join(2_000)
        }
    }

    @Test
    fun closeCancelsSignal() {
        val signal = TtsCancellationSignal()
        val stream = StreamingAudioInputStream(signal)
        stream.close()
        assertTrue(signal.isCancelled)
    }
}
