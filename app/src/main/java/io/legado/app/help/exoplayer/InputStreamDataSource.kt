package io.legado.app.help.exoplayer

import android.annotation.SuppressLint
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.math.min


@SuppressLint("UnsafeOptInUsageError")
class InputStreamDataSource(private val supplier: () -> InputStream) : BaseDataSource(false) {
    private var dataSpec: DataSpec? = null
    private var bytesRemaining: Long = 0
    private var opened = false
    private var inputStream: InputStream? = null

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        // Media3 may reuse this DataSource after close() or a failed open/seek.
        // The supplier must be called per open; never reuse a closed stream.
        if (opened || inputStream != null) close()
        this.dataSpec = dataSpec
        try {
            transferInitializing(dataSpec)
            val stream = supplier.invoke()
            inputStream = stream
            var remaining = dataSpec.position
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    // InputStream.skip() may return zero before EOF.
                    if (stream.read() == -1) throw EOFException("Cannot reach requested stream offset")
                    remaining--
                }
            }
            bytesRemaining = dataSpec.length
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (error: Throwable) {
            try {
                close()
            } catch (closeError: Throwable) {
                if (closeError !== error) error.addSuppressed(closeError)
            }
            throw error
        }
    }

    override fun getUri(): Uri? = dataSpec?.uri

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) return 0
        val stream = inputStream ?: throw IOException("DataSource is not open")
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val bytesToRead =
            if (bytesRemaining == C.LENGTH_UNSET.toLong()) readLength
            else min(bytesRemaining, readLength.toLong()).toInt()

        val bytesRead = stream.read(buffer, offset, bytesToRead)

        if (bytesRead == -1) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                // End of stream reached before the explicitly requested range.
                throw EOFException()
            }
            return C.RESULT_END_OF_INPUT
        }

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead.toLong()
        }
        if (bytesRead > 0) bytesTransferred(bytesRead)
        return bytesRead
    }

    @Throws(IOException::class)
    override fun close() {
        val stream = inputStream
        val wasOpen = opened
        inputStream = null
        opened = false
        dataSpec = null
        bytesRemaining = 0L
        try {
            stream?.close()
        } finally {
            if (wasOpen) transferEnded()
        }
    }
}
