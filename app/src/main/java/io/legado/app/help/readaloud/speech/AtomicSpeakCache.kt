package io.legado.app.help.readaloud.speech

import java.io.File
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No visible final cache file until a complete, successful producer finishes. */
internal object AtomicSpeakCache {
    /**
     * Shared FILE lane stream copy. A completed exact cache hit never invokes
     * openStream; a miss retains the original cancellation/atomic promotion.
     */
    suspend fun writeStream(target: File, openStream: suspend () -> InputStream?): Boolean =
        write(target) { temp ->
            val inputStream = openStream() ?: return@write false
            inputStream.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
            true
        }

    /** Synthetic fixture-only guard: no new legacy FILE policy or retry. */
    suspend fun writeStreamGuarded(
        target: File,
        beforePromote: suspend () -> Unit,
        mayDeleteOwnedTemp: () -> Boolean,
        openStream: suspend () -> InputStream?
    ): Boolean = writeInternal(target, beforePromote, mayDeleteOwnedTemp) { temp ->
        val inputStream = openStream() ?: return@writeInternal false
        inputStream.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
        true
    }

    suspend fun write(target: File, producer: suspend (File) -> Boolean): Boolean =
        writeInternal(target, null, null, producer)

    /**
     * For versioned imports only: the caller serializes each short [whileCurrent] callback
     * with gateway publications. Production and audio decoding stay outside that lock.
     * A stale hit is rejected too; only the private temporary is ever removed.
     */
    suspend fun writeFenced(
        target: File,
        whileCurrent: (() -> Boolean) -> Boolean,
        producer: suspend (File) -> Boolean
    ): Boolean {
        val context = currentCoroutineContext()
        fun complete(): Boolean = target.isFile && target.length() > 0L
        context.ensureActive()
        if (whileCurrent { context.ensureActive(); complete() }) return true
        val parent = requireNotNull(target.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        val temp = File.createTempFile(".speak-", ".part", parent)
        return try {
            if (!producer(temp) || !temp.isFile || temp.length() <= 0L) return false
            context.ensureActive()
            whileCurrent {
                context.ensureActive()
                complete() || temp.renameTo(target) || complete()
            }
        } finally {
            temp.delete()
        }
    }

    private suspend fun writeInternal(
        target: File,
        beforePromote: (suspend () -> Unit)?,
        mayDeleteOwnedTemp: (() -> Boolean)?,
        producer: suspend (File) -> Boolean
    ): Boolean {
        currentCoroutineContext().ensureActive()
        if (target.isFile && target.length() > 0L) return true
        val parent = requireNotNull(target.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        val temp = File.createTempFile(".speak-", ".part", parent)
        return try {
            if (!producer(temp) || !temp.isFile || temp.length() <= 0L) return false
            currentCoroutineContext().ensureActive()
            if (beforePromote != null) {
                beforePromote()
                currentCoroutineContext().ensureActive()
            }
            // Same directory promotion. Never fall back to copying partial bytes to a visible key.
            temp.renameTo(target) || (target.isFile && target.length() > 0L)
        } finally {
            if (mayDeleteOwnedTemp == null || mayDeleteOwnedTemp()) temp.delete()
        }
    }
}
