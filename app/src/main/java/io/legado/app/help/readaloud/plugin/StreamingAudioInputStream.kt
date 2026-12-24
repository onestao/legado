package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsPluginCancelledException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe bounded-queue [InputStream] bridging a producer plugin thread to ExoPlayer readers.
 */
class StreamingAudioInputStream(
    private val cancellation: TtsCancellationSignal,
    capacity: Int = DEFAULT_CAPACITY
) : InputStream() {

    private val queue = ArrayBlockingQueue<ByteArray>(capacity.coerceAtLeast(4))
    private val closed = AtomicBoolean(false)
    private val completed = AtomicBoolean(false)

    @Volatile
    private var failure: Throwable? = null

    // The producer enqueues only one terminal marker. Keep the observed
    // terminal outcome so every later InputStream read also returns promptly.
    private var terminalFailure: IOException? = null
    @Volatile
    private var terminalReached = false

    private var currentChunk: ByteArray = EMPTY
    private var currentOffset: Int = 0
    private val singleByte = ByteArray(1)

    fun push(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        if (length <= 0) return
        if (closed.get() || cancellation.isCancelled) {
            throw TtsPluginCancelledException()
        }
        val slice = if (offset == 0 && length == bytes.size) {
            bytes.copyOf()
        } else {
            bytes.copyOfRange(offset, offset + length)
        }
        while (!closed.get() && !cancellation.isCancelled) {
            if (queue.offer(slice, POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return
            }
        }
        throw TtsPluginCancelledException()
    }

    fun complete() {
        if (!completed.compareAndSet(false, true)) return
        enqueueSentinel()
    }

    fun fail(error: Throwable) {
        failure = error
        if (completed.compareAndSet(false, true)) {
            enqueueSentinel()
        } else {
            // Ensure a blocked reader observes the failure even after a prior complete().
            enqueueSentinel()
        }
    }

    override fun read(): Int {
        val count = read(singleByte, 0, 1)
        return if (count <= 0) -1 else singleByte[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed.get()) return -1
        if (terminalReached) {
            terminalFailure?.let { throw it }
            return -1
        }
        while (currentOffset >= currentChunk.size) {
            if (closed.get()) return -1
            val next = try {
                queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Stream read interrupted", e)
            } ?: continue
            if (next === EOF) {
                val err = failure
                terminalFailure = err?.let { (it as? IOException) ?: IOException(it.message ?: it.javaClass.simpleName, it) }
                terminalReached = true
                terminalFailure?.let { throw it }
                return -1
            }
            currentChunk = next
            currentOffset = 0
        }
        val toCopy = minOf(len, currentChunk.size - currentOffset)
        System.arraycopy(currentChunk, currentOffset, b, off, toCopy)
        currentOffset += toCopy
        return toCopy
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancellation.cancel()
        queue.clear()
        queue.offer(EOF)
    }

    private fun enqueueSentinel() {
        while (!closed.get()) {
            if (queue.offer(EOF, POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return
            }
        }
    }

    companion object {
        private const val DEFAULT_CAPACITY = 64
        private const val POLL_TIMEOUT_MS = 50L
        private val EMPTY = ByteArray(0)
        private val EOF = ByteArray(0)
    }
}
