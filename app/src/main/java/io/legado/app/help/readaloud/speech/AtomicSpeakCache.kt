package io.legado.app.help.readaloud.speech

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No visible final cache file until a complete, successful producer finishes. */
internal object AtomicSpeakCache {
    suspend fun write(target: File, producer: suspend (File) -> Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        if (target.isFile && target.length() > 0L) return true
        val parent = requireNotNull(target.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        val temp = File.createTempFile(".speak-", ".part", parent)
        return try {
            if (!producer(temp) || !temp.isFile || temp.length() <= 0L) return false
            currentCoroutineContext().ensureActive()
            // Same directory promotion. Never fall back to copying partial bytes to a visible key.
            temp.renameTo(target) || (target.isFile && target.length() > 0L)
        } finally {
            temp.delete()
        }
    }
}
