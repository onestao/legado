package io.legado.app.help.exoplayer

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class InputStreamDataSourceLifecycleTest {
    private val uri = Uri.parse("memory://fixture/bytes")
    private val bytes = ByteArray(10) { it.toByte() }
    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()) =
        DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build()

    // Closed ByteArrayInputStream remains readable by design, so this wrapper
    // deliberately rejects after close and simulates partial/zero skip results.
    private inner class TrackedStream : FilterInputStream(ByteArrayInputStream(bytes)) {
        var closed = false
        private var skipCalls = 0
        private fun checkOpen() { if (closed) throw IOException("closed") }
        override fun skip(n: Long): Long {
            checkOpen()
            skipCalls++
            return if (skipCalls % 2 == 0) 0L else super.skip(minOf(n, 1L))
        }
        override fun read(): Int { checkOpen(); return super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkOpen(); return super.read(b,off,len)
        }
        override fun close() { closed=true; super.close() }
    }
    private class Transfers : TransferListener {
        var initializations=0; var starts=0; var ends=0; var bytes=0
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { initializations++ }
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { starts++ }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            bytes+=bytesTransferred
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { ends++ }
    }
    @Test fun openSeekCloseReopenUsesFreshStreamAndSkipsExactly() {
        val streams=mutableListOf<TrackedStream>()
        val source=InputStreamDataSource { TrackedStream().also { streams.add(it) } }
        val events=Transfers()
        source.addTransferListener(events)
        val buffer=ByteArray(8)
        try {
            assertEquals(3L,source.open(spec(5,3)))
            assertEquals(3,source.read(buffer,0,buffer.size))
            assertArrayEquals(byteArrayOf(5,6,7),buffer.copyOf(3))
            assertEquals(C.RESULT_END_OF_INPUT,source.read(buffer,0,buffer.size))
            source.close()
            assertTrue(streams.single().closed); assertNull(source.getUri())
            assertEquals(C.LENGTH_UNSET.toLong(),source.open(spec(2)))
            assertEquals(8,source.read(buffer,0,buffer.size))
            assertArrayEquals(byteArrayOf(2,3,4,5,6,7,8,9),buffer)
            assertEquals(C.RESULT_END_OF_INPUT,source.read(buffer,0,buffer.size))
        } finally { source.close(); source.close() }
        assertEquals(2,streams.size)
        assertTrue(streams.all { it.closed })
        assertEquals(2,events.initializations); assertEquals(2,events.starts)
        assertEquals(2,events.ends); assertEquals(11,events.bytes)
    }
    @Test fun eofBeforeOffsetClosesFailedStreamAndLetsNextOpenSucceed() {
        val streams=mutableListOf<TrackedStream>()
        val source=InputStreamDataSource { TrackedStream().also { streams.add(it) } }
        val events=Transfers(); source.addTransferListener(events)
        try {
            assertThrows(EOFException::class.java) { source.open(spec(30)) }
            assertTrue(streams.single().closed); assertNull(source.getUri())
            assertEquals(0,events.starts); assertEquals(0,events.ends)
            source.open(spec(9,3))
            val b=ByteArray(4)
            assertEquals(1,source.read(b,0,4)); assertEquals(9,b[0].toInt())
            assertThrows(EOFException::class.java) { source.read(b,0,4) }
        } finally { source.close() }
        assertEquals(2,streams.size); assertTrue(streams.all { it.closed })
        assertEquals(1,events.starts); assertEquals(1,events.ends); assertEquals(1,events.bytes)
    }
}
