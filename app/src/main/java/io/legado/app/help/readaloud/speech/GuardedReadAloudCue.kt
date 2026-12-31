package io.legado.app.help.readaloud.speech

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A prepared cue belongs to one live chapter object, owner, policy and queue. */
internal class GuardedReadAloudCue(
    val generation: Long,
    val session: Long,
    val chapter: Any,
    val cue: Int,
    private val fullText: String,
    val epoch: Any
) {
    fun sameCue(session: Long, chapter: Any?, cue: Int, fullText: String?): Boolean =
        this.session == session && this.chapter === chapter && this.cue == cue && this.fullText == fullText

    fun owns(generation: Long, session: Long, chapter: Any?, cue: Int, fullText: String?, epoch: Any): Boolean =
        this.generation == generation && this.epoch === epoch && sameCue(session, chapter, cue, fullText)

}

/** Every actual media item gets a new receipt even if narrator A shares B's logical cue owner. */
internal class GuardedMediaReceipt {
    val mediaId: String = "guarded-" + java.util.UUID.randomUUID()
    private val opened = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val completed = AtomicBoolean(false)

    /** Exact event-time item plus period ownership; absence never proves a live item. */
    fun ownsEvent(eventMediaId: String?, eventPeriod: Any?, currentMediaId: String?, currentPeriod: Any?): Boolean =
        eventMediaId == mediaId && currentMediaId == mediaId && eventPeriod != null && eventPeriod == currentPeriod

    fun markOpened() { opened.set(true) }
    fun markStarted(): Boolean {
        if (!opened.get()) return false
        started.set(true)
        return true
    }
    fun wasStarted(): Boolean = started.get()
    fun mayFinishMaterialized(): Boolean = opened.get() && started.get() && !completed.get()
    fun hasCompleted(): Boolean = completed.get()

    /** Missing event-period identity is not completion. A verified live terminal
     *  state may only pause this still-current, unconfirmed cue without blame. */
    fun mayPauseUnconfirmed(currentMediaId: String?, actualTerminal: Boolean, sameOwner: Boolean): Boolean =
        currentMediaId == mediaId && actualTerminal && sameOwner && !completed.get()

    fun completeOnce(): Boolean = started.get() && completed.compareAndSet(false, true)
}

/** Android's documented TTS WAV output, accepted only with proven integer PCM format and audible samples.
 *  Reject truncated/unsupported/header-only and digital silence. Do not infer audible speech/language from PCM.
 *  Keep the actual opened descriptor for verification and playback, not a second path lookup. */
internal object VerifiedLocalPcmWav {
    private const val MAX_BYTES = 64L * 1024L * 1024L
    private const val PCM = 1
    private val riff = "RIFF".toByteArray(Charsets.US_ASCII)
    private val wave = "WAVE".toByteArray(Charsets.US_ASCII)
    private val fmt = "fmt ".toByteArray(Charsets.US_ASCII)
    private val data = "data".toByteArray(Charsets.US_ASCII)

    fun valid(file: File): Boolean = runCatching { open(file).use { true } }.getOrDefault(false)

    /** Guarded local/system cache only. A nonempty corrupt file is not a hit.
     *  Materialize and validate private temp outside lock; replace atomically under
     *  exact caller publication fence. Never delete an existing path as cleanup. */
    suspend fun writeFenced(
        target: File,
        whileCurrent: (() -> Boolean) -> Boolean,
        producer: suspend (File) -> Boolean
    ): Boolean {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (target.isFile && valid(target)) {
            // Opening for actual playback validates the same descriptor again.
            return whileCurrent { context.ensureActive(); target.isFile }
        }
        if (!whileCurrent { context.ensureActive(); true }) return false
        val parent = requireNotNull(target.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        val temp = File.createTempFile(".guarded-pcm-", ".part", parent)
        return try {
            if (!producer(temp) || !valid(temp)) return false
            context.ensureActive()
            // Same-directory rename only, no overwrite-by-copy/partial visibility.
            whileCurrent { context.ensureActive(); temp.renameTo(target) }
        } finally { temp.delete() }
    }

    fun open(file: File): FileInputStream {
        val input = FileInputStream(file)
        try {
            if (!valid(input.channel)) throw IOException("本地系统音源未输出有效的非静音 PCM WAV")
            input.channel.position(0)
            return input
        } catch (error: Throwable) {
            input.close()
            throw error
        }
    }

    private fun valid(channel: FileChannel): Boolean {
        val length = channel.size()
        if (length !in 44L..MAX_BYTES) return false
        fun read(n: Int): ByteBuffer {
            val buffer = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) throw IOException("截断 PCM")
            buffer.flip()
            return buffer
        }
        fun ByteBuffer.id(): ByteArray = ByteArray(4).also { get(it) }
        fun ByteBuffer.u32(): Long = int.toLong() and 0xffffffffL
        fun ByteBuffer.u16(): Int = short.toInt() and 0xffff
        val header = read(12)
        if (!header.id().contentEquals(riff) || header.u32() + 8L != length ||
            !header.id().contentEquals(wave)) return false
        var bits = 0
        var blockAlign = 0
        var seenData = false
        var notSilent = false
        var chunks = 0
        while (channel.position() < length) {
            if (++chunks > 128 || length - channel.position() < 8) return false
            val h = read(8)
            val name = h.id()
            val size = h.u32()
            val start = channel.position()
            val end = start + size
            val padded = end + (size and 1L)
            if (end < start || padded > length) return false
            when {
                name.contentEquals(fmt) -> {
                    if (bits != 0 || seenData || size < 16L) return false
                    val f = read(16)
                    val format = f.u16()
                    val channels = f.u16()
                    val rate = f.u32()
                    val bytesPerSecond = f.u32()
                    blockAlign = f.u16()
                    bits = f.u16()
                    if (format != PCM || channels !in 1..2 || rate !in 8_000L..192_000L ||
                        bits !in listOf(8, 16) || blockAlign != channels * bits / 8 ||
                        bytesPerSecond != rate * blockAlign) return false
                }
                name.contentEquals(data) -> {
                    if (bits == 0 || seenData || size <= 0L || size % blockAlign != 0L) return false
                    seenData = true
                    val silentByte = if (bits == 8) 128 else 0
                    var remaining = size
                    val buffer = ByteBuffer.allocate(8192)
                    while (remaining > 0L) {
                        buffer.clear()
                        buffer.limit(minOf(buffer.capacity().toLong(), remaining).toInt())
                        val n = channel.read(buffer)
                        if (n <= 0) return false
                        remaining -= n
                        buffer.flip()
                        while (buffer.hasRemaining()) if ((buffer.get().toInt() and 255) != silentByte) {
                            notSilent = true
                        }
                    }
                }
            }
            channel.position(padded)
        }
        return seenData && notSilent && channel.position() == length
    }
}

/** Conservative per-service ledger of ranges which may already have reached an online provider.
 *  Queue generation, policy epoch, voice and rate are deliberately not keys. Overlapping
 *  replacement segmentation cannot auto-resend an unconfirmed prior range. No claim is
 *  refunded merely because the response failed. Process-death persistence is out of scope. */
internal class GuardedLogicalCueAttempts {
    private data class Chapter(val book: String, val url: String, val index: Int)
    private val ranges = mutableMapOf<Chapter, java.util.TreeMap<Int, Int>>()

    @Synchronized
    fun claim(book: String, chapterUrl: String, chapterIndex: Int, start: Int, length: Int): Boolean {
        if (book.isBlank() || chapterIndex < 0 || start < 0 || length <= 0 || start > Int.MAX_VALUE - length) return false
        val end = start + length
        val chapter = ranges.getOrPut(Chapter(book, chapterUrl, chapterIndex)) { java.util.TreeMap() }
        if (chapter.floorEntry(start)?.value?.let { it > start } == true ||
            chapter.ceilingEntry(start)?.key?.let { it < end } == true) return false
        chapter[start] = end
        return true
    }
}

/** A revoked owner cancels the exact socket even if cancellation precedes Call creation.
 *  The action is invoked without a monitor; never hold a publication lock across body IO. */
internal class GuardedBodyCancellation {
    private val retired = AtomicBoolean(false)
    private val attached = AtomicBoolean(false)
    private val cancel = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)

    fun attach(action: () -> Unit) {
        if (!attached.compareAndSet(false, true)) {
            action()
            throw CancellationException("Guarded body already owns its first Call")
        }
        cancel.set(action)
        if (retired.get()) cancel.getAndSet(null)?.invoke()
    }

    fun revoke() {
        retired.set(true)
        cancel.getAndSet(null)?.invoke()
    }

    fun isRevoked(): Boolean = retired.get()
}
