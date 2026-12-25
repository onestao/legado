package io.legado.app.help.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.PBEParametersGenerator
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * Standalone authenticated wrapper for an existing backup ZIP, not a restore parser.
 * Callers supply an app-private, non-shared, trusted staging directory. Neither input nor a
 * previously published archive is modified. The caller must close the returned stage after use.
 * No Android provider registration, password storage, network or application state access.
 */
internal object ProtectedBackupArchive {
    private val magic = byteArrayOf(0x4c, 0x47, 0x44, 0x42, 0x41, 0x4b, 0x41, 0x45) // LGDBAKAE
    private const val version = 1
    private const val rounds = 600_000
    private const val prefixSize = 64
    private const val wrappedSize = 48
    private const val tagSize = 16
    internal const val overheadBytes = prefixSize + wrappedSize + tagSize
    private const val maxArchiveBytes = 8L * 1024 * 1024 * 1024
    internal const val maxPayloadBytes = maxArchiveBytes - overheadBytes
    private const val reservedBytes = 256L * 1024 * 1024
    private const val chunk = 64 * 1024

    enum class Format { LegacyZip, ProtectedV1, UnsupportedProtected, Unknown }

    // No trial decryption or downgrade to legacy after magic has been identified.
    fun detect(input: File): Format = FileInputStream(input).use { stream ->
        val head = ByteArray(12)
        var count = 0
        while (count < head.size) {
            val n = stream.read(head, count, head.size - count)
            if (n < 0) break
            count += n
        }
        if (count >= magic.size && head.copyOf(magic.size).contentEquals(magic)) {
            if (count == head.size && ByteBuffer.wrap(head, magic.size, 4).int == version)
                Format.ProtectedV1 else Format.UnsupportedProtected
        } else if (count >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4b.toByte() &&
            ((head[2] == 3.toByte() && head[3] == 4.toByte()) ||
                (head[2] == 5.toByte() && head[3] == 6.toByte()))) Format.LegacyZip
        else Format.Unknown
    }

    /** Only returned after all authenticated bytes and exact EOF have been verified and fsynced. */
    class OwnedStage internal constructor(val file: File) : Closeable {
        override fun close() {
            if (file.exists() && !file.delete()) throw IOException("Unable to remove owned backup stage")
        }
    }

    private data class Header(
        val prefix: ByteArray, val size: Long, val salt: ByteArray,
        val wrapIv: ByteArray, val bodyIv: ByteArray
    )

    private fun makeHeader(size: Long, rng: SecureRandom): Header {
        val salt = ByteArray(16).also(rng::nextBytes)
        val wrapIv = ByteArray(12).also(rng::nextBytes)
        val bodyIv = ByteArray(12).also(rng::nextBytes)
        val prefix = ByteBuffer.allocate(prefixSize).put(magic).putInt(version).putInt(rounds)
            .putLong(size).put(salt).put(wrapIv).put(bodyIv).array()
        return Header(prefix, size, salt, wrapIv, bodyIv)
    }

    private fun parseHeader(input: DataInputStream): Header {
        val prefix = ByteArray(prefixSize).also(input::readFully)
        val b = ByteBuffer.wrap(prefix)
        val signature = ByteArray(magic.size).also(b::get)
        if (!signature.contentEquals(magic) || b.int != version || b.int != rounds)
            throw IOException("Unsupported protected backup format")
        val size = b.long
        checkSize(size)
        return Header(prefix, size, ByteArray(16).also(b::get), ByteArray(12).also(b::get),
            ByteArray(12).also(b::get))
    }

    private fun checkSize(size: Long) {
        if (size !in 1..maxPayloadBytes) throw IOException("Protected backup exceeds size limits")
    }

    // Format policy fixes KDF cost; caller owns password admission, lifetime and UX.
    // No Unicode normalization or silent truncation; independent devices derive identical UTF-8 bytes.
    private fun derive(password: CharArray, salt: ByteArray): ByteArray {
        require(password.size <= 4096) { "Password input exceeds limits" }
        val bytes = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password)
        return try {
            val generator = PKCS5S2ParametersGenerator(SHA256Digest())
            generator.init(bytes, salt, rounds)
            (generator.generateDerivedParameters(256) as KeyParameter).key
        } finally { bytes.fill(0) }
    }

    private fun cipher(encrypt: Boolean, key: ByteArray, iv: ByteArray, aad: ByteArray) =
        GCMBlockCipher.newInstance(AESEngine.newInstance()).apply {
            init(encrypt, AEADParameters(KeyParameter(key), 128, iv, aad))
        }

    private fun wrap(encrypt: Boolean, key: ByteArray, header: Header, data: ByteArray): ByteArray {
        val gcm = cipher(encrypt, key, header.wrapIv, header.prefix)
        val out = ByteArray(gcm.getOutputSize(data.size))
        try {
            val n = gcm.processBytes(data, 0, data.size, out, 0)
            if (n + gcm.doFinal(out, n) != out.size) throw IOException("Invalid protected backup length")
            return out
        } catch (failure: Throwable) {
            out.fill(0)
            throw failure
        }
    }

    // Caller may throw CancellationException here. No stage is returned on cancellation.
    private fun transform(
        encrypt: Boolean, input: DataInputStream, output: FileOutputStream, header: Header,
        wrapped: ByteArray, dek: ByteArray, checkpoint: () -> Unit
    ) {
        val gcm = cipher(encrypt, dek, header.bodyIv, header.prefix + wrapped)
        val inBuf = ByteArray(chunk)
        val outBuf = ByteArray(chunk + 2 * tagSize)
        var remaining = header.size + if (encrypt) 0 else tagSize
        var written = 0L
        try {
            while (remaining > 0) {
                checkpoint()
                val n = minOf(remaining, inBuf.size.toLong()).toInt()
                input.readFully(inBuf, 0, n)
                val produced = gcm.processBytes(inBuf, 0, n, outBuf, 0)
                output.write(outBuf, 0, produced)
                written += produced
                remaining -= n
            }
            checkpoint()
            if (input.read() != -1) throw IOException("Unexpected trailing backup data")
            val final = gcm.doFinal(outBuf, 0)
            output.write(outBuf, 0, final)
            written += final
            val expected = header.size + if (encrypt) tagSize else 0
            if (written != expected) throw IOException("Invalid protected backup length")
            checkpoint()
            output.fd.sync()
            checkpoint()
        } finally { inBuf.fill(0); outBuf.fill(0) }
    }

    private fun stage(directory: File, bytes: Long, write: (FileOutputStream) -> Unit): OwnedStage {
        if (!directory.isDirectory || directory.usableSpace < bytes + reservedBytes)
            throw IOException("Insufficient private backup staging storage")
        val file = File.createTempFile("protected-backup-", ".stage", directory)
        try {
            FileOutputStream(file).use(write)
            return OwnedStage(file)
        } catch (failure: Throwable) {
            if (!file.delete()) failure.addSuppressed(IOException("Unable to remove owned backup stage"))
            // Never leak cryptographic exceptions that could contain implementation internals.
            if (failure is InvalidCipherTextException) {
                val error = IOException("Protected backup authentication failed")
                failure.suppressed.forEach(error::addSuppressed)
                throw error
            }
            throw failure
        }
    }

    fun seal(zip: File, directory: File, password: CharArray, checkpoint: () -> Unit = {}): OwnedStage {
        val size = zip.length()
        checkSize(size)
        if (detect(zip) != Format.LegacyZip) throw IOException("Expected an existing ZIP backup")
        checkpoint()
        val rng = SecureRandom()
        val header = makeHeader(size, rng)
        val dek = ByteArray(32).also(rng::nextBytes)
        try {
            val kek = derive(password, header.salt)
            val wrapped = try { wrap(true, kek, header, dek) } finally { kek.fill(0) }
            checkpoint()
            return stage(directory, size + overheadBytes) { output ->
                output.write(header.prefix)
                output.write(wrapped)
                DataInputStream(FileInputStream(zip).buffered(chunk)).use { input ->
                    transform(true, input, output, header, wrapped, dek, checkpoint)
                }
            }
        } finally { dek.fill(0) }
    }

    fun openVerified(archive: File, directory: File, password: CharArray,
                     checkpoint: () -> Unit = {}): OwnedStage {
        checkpoint()
        return openVerifiedStream(FileInputStream(archive), archive.length(), directory, password, checkpoint)
    }

    /** Takes ownership of input. It must yield exactly the declared bytes, then verified EOF.
     * A container caller must supply a stream that also verifies its container integrity at EOF.
     */
    internal fun openVerifiedStream(source: InputStream, storedLength: Long, directory: File,
                                    password: CharArray, checkpoint: () -> Unit = {}): OwnedStage {
        var verified: OwnedStage? = null
        try {
            return DataInputStream(source.buffered(chunk)).use { input ->
                checkpoint()
                val header = parseHeader(input)
                if (storedLength != header.size + overheadBytes)
                    throw IOException("Invalid protected backup length")
                val wrapped = ByteArray(wrappedSize).also(input::readFully)
                val kek = derive(password, header.salt)
                val dek = try {
                    wrap(false, kek, header, wrapped)
                } catch (_: InvalidCipherTextException) {
                    throw IOException("Protected backup authentication failed")
                } finally { kek.fill(0) }
                try {
                    checkpoint()
                    stage(directory, header.size) { output ->
                        transform(false, input, output, header, wrapped, dek, checkpoint)
                    }.also { verified = it }
                } finally { dek.fill(0) }
            }
        } catch (error: Throwable) {
            try { verified?.close() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }
}
