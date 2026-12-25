package io.legado.app.lib.cloud

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One immutable upload snapshot. The digest and upload body come from these
 * exact bytes, not from a second open of the original (possibly mutable) file
 * or ContentProvider. Small byte arrays are cloned; larger inputs are staged
 * in the application's private cache with a fixed byte budget and free reserve.
 */
internal class S3PreparedPayload private constructor(
    val size: Long,
    val digest: String,
    private val bytes: ByteArray?,
    private val snapshot: File?
) : Closeable {
    private val closed = AtomicBoolean(false)

    internal fun writeTo(output: OutputStream, guard: () -> Unit) {
        check(!closed.get()) { "S3 upload payload already closed" }
        guard()
        val input = bytes?.let(::ByteArrayInputStream) ?: checkNotNull(snapshot).inputStream()
        input.use { copyExact(it, output, size, guard) }
    }

    /** Read-only validator for the private streamed snapshot; never expose a
     * mutable path or run validation on a second open of the caller's source. */
    internal fun validateStagedFile(validate: (File) -> Unit) {
        check(!closed.get())
        val staged = checkNotNull(snapshot) { "Upload requires a sealed file snapshot" }
        validate(staged)
        require(staged.isFile && staged.length() == size) { "Upload snapshot changed" }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) snapshot?.delete()
    }

    companion object {
        private const val CHUNK = 64 * 1024

        internal fun fromBytes(
            data: ByteArray, directory: File, reservedFreeBytes: Long, maxBytes: Long, guard: () -> Unit
        ): S3PreparedPayload {
            require(data.size.toLong() <= maxBytes) { "S3 upload exceeds supported size" }
            guard()
            if (data.size <= CHUNK) {
                val copy = data.copyOf()
                val digest = MessageDigest.getInstance("SHA-256").digest(copy).hex()
                guard()
                return S3PreparedPayload(copy.size.toLong(), digest, copy, null)
            }
            return fromStream(data.size.toLong(), directory, reservedFreeBytes, maxBytes, guard) {
                ByteArrayInputStream(data)
            }
        }

        internal fun fromStream(
            expectedSize: Long, directory: File, reservedFreeBytes: Long, maxBytes: Long,
            guard: () -> Unit, open: () -> InputStream
        ): S3PreparedPayload {
            require(expectedSize in 0..maxBytes && reservedFreeBytes >= 0) { "S3 upload size unsupported" }
            guard()
            check(directory.isDirectory || directory.mkdirs()) { "S3 upload staging directory unavailable" }
            checkSpace(directory, expectedSize, reservedFreeBytes)
            val snapshot = File.createTempFile("s3-payload-", ".part", directory)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                open().use { input ->
                    snapshot.outputStream().use { output ->
                        copyExact(input, output, expectedSize, guard, digest) { n ->
                            checkSpace(directory, n.toLong(), reservedFreeBytes)
                        }
                    }
                }
                guard()
                if (snapshot.length() != expectedSize) throw IOException("S3 upload snapshot size changed")
                return S3PreparedPayload(expectedSize, digest.digest().hex(), null, snapshot)
            } catch (error: Throwable) {
                snapshot.delete()
                throw error
            }
        }

        private fun checkSpace(directory: File, bytes: Long, reserve: Long) {
            val usable = directory.usableSpace
            if (usable < reserve || bytes > usable - reserve) throw IOException("S3 upload staging space insufficient")
        }

        private fun copyExact(
            input: InputStream, output: OutputStream, expected: Long, guard: () -> Unit,
            digest: MessageDigest? = null, beforeWrite: (Int) -> Unit = {}
        ) {
            val buffer = ByteArray(CHUNK)
            var count = 0L
            while (true) {
                guard()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException("S3 upload source made no progress")
                guard()
                if (n.toLong() > expected - count) throw IOException("S3 upload source size changed")
                beforeWrite(n)
                output.write(buffer, 0, n)
                digest?.update(buffer, 0, n)
                count += n
            }
            guard()
            if (count != expected) throw IOException("S3 upload source incomplete")
        }

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
