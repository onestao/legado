package io.legado.app.help.crypto

import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Standard ZIP bridge for cloud/SAF transport. Only a canonical single STORED encrypted entry is
 * allowed. No plaintext manifest, source names, password metadata or ZIP comments. The raw
 * authenticated codec is unchanged, and only its verified private stage is returned for parsing.
 */
internal object ProtectedBackupZip {
    internal const val reservedName = "legado-protected.bin"
    private val name = reservedName.toByteArray(Charsets.US_ASCII)
    private const val maxOuter = 8L * 1024 * 1024 * 1024
    private const val reserve = 256L * 1024 * 1024
    private const val U32 = 0xffffffffL
    private const val chunk = 64 * 1024

    enum class Format { LegacyZip, ProtectedV1, InvalidOrUnsupported }

    private fun requireZip(ok: Boolean) {
        if (!ok) throw IOException("Invalid protected ZIP container")
    }

    // STORED standard local record + central record + EOCD; ZIP64 adds size extras,
    // ZIP64 end record and locator. At the boundary central offset may need ZIP64 even
    // while raw entry size fits in 32 bits.
    internal fun framingSize(raw: Long): Long {
        require(raw > 0 && raw <= maxOuter)
        val size64 = raw >= U32
        val local = 30L + name.size + if (size64) 20 else 0
        val central = 46L + name.size + if (size64) 20 else 0
        val end64 = local + raw >= U32
        return local + central + 22 + if (end64) 76 else 0
    }

    private fun RandomAccessFile.u16(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8)

    private fun RandomAccessFile.u32(): Long = u16().toLong() or (u16().toLong() shl 16)

    private fun RandomAccessFile.u64(): Long {
        val low = u32()
        val high = u32()
        requireZip(high <= 1) // cap <= 8 GiB, no signed overflow
        return low or (high shl 32)
    }

    private fun RandomAccessFile.nameAndSizeExtra(nameLength: Int, extraLength: Int, raw: Long) {
        requireZip(nameLength == name.size)
        val actual = ByteArray(nameLength).also(::readFully)
        requireZip(actual.contentEquals(name))
        if (raw >= U32) {
            requireZip(extraLength == 20 && u16() == 1 && u16() == 16 &&
                u64() == raw && u64() == raw)
        } else requireZip(extraLength == 0)
    }

    // Check exact local/central agreement, no unreferenced local entries, gaps, comments or
    // trailing bytes. Read only fixed-length metadata; payload length is bounded before seeking.
    private fun checkFraming(file: File, raw: Long, crc: Long) {
        requireZip(raw > ProtectedBackupArchive.overheadBytes &&
            raw <= maxOuter && file.length() == raw + framingSize(raw) && file.length() <= maxOuter)
        val size64 = raw >= U32
        val sizeField = if (size64) U32 else raw
        RandomAccessFile(file, "r").use { f ->
            requireZip(f.u32() == 0x04034b50L)
            val localVersion = f.u16()
            requireZip(localVersion == if (size64) 45 else 10)
            requireZip(f.u16() == 0x800 && f.u16() == 0) // UTF-8/STORED, no data descriptor
            val time = f.u32()
            requireZip(f.u32() == crc && f.u32() == sizeField && f.u32() == sizeField)
            val n = f.u16()
            val e = f.u16()
            f.nameAndSizeExtra(n, e, raw)
            val central = f.filePointer + raw
            f.seek(central)
            requireZip(f.u32() == 0x02014b50L)
            val madeBy = f.u16()
            requireZip((madeBy and 0xff) == localVersion && f.u16() == localVersion)
            requireZip(f.u16() == 0x800 && f.u16() == 0 && f.u32() == time)
            requireZip(f.u32() == crc && f.u32() == sizeField && f.u32() == sizeField)
            val cn = f.u16()
            val ce = f.u16()
            requireZip(f.u16() == 0 && f.u16() == 0 && f.u16() == 0) // comments/disk/internal attributes
            requireZip(f.u32() == 0L && f.u32() == 0L) // external attributes/local offset=0
            f.nameAndSizeExtra(cn, ce, raw)
            val centralEnd = f.filePointer
            val centralSize = centralEnd - central
            if (central >= U32) {
                requireZip(f.u32() == 0x06064b50L && f.u64() == 44L)
                requireZip((f.u16() and 0xff) == 45 && f.u16() == 45)
                requireZip(f.u32() == 0L && f.u32() == 0L)
                requireZip(f.u64() == 1L && f.u64() == 1L)
                requireZip(f.u64() == centralSize && f.u64() == central)
                requireZip(f.u32() == 0x07064b50L && f.u32() == 0L &&
                    f.u64() == centralEnd && f.u32() == 1L)
            }
            requireZip(f.u32() == 0x06054b50L && f.u16() == 0 && f.u16() == 0 &&
                f.u16() == 1 && f.u16() == 1 && f.u32() == centralSize &&
                f.u32() == minOf(central, U32) && f.u16() == 0 && f.filePointer == f.length())
        }
    }

    private data class StoredHeader(val raw: Long, val crc: Long)

    // Fixed first-local metadata is bounded before java.util.zip.ZipFile reads the central directory.
    private fun storedHeader(file: File): StoredHeader? = RandomAccessFile(file, "r").use { f ->
        if (f.length() < 30 + name.size || f.u32() != 0x04034b50L) return@use null
        f.seek(14)
        val crc = f.u32()
        val compressed = f.u32()
        val uncompressed = f.u32()
        val n = f.u16()
        val e = f.u16()
        if (n != name.size || !ByteArray(n).also(f::readFully).contentEquals(name)) return@use null
        requireZip(compressed == uncompressed)
        val raw = if (compressed == U32) {
            requireZip(e == 20 && f.u16() == 1 && f.u16() == 16)
            val size = f.u64()
            requireZip(size >= U32 && f.u64() == size)
            size
        } else compressed
        checkFraming(file, raw, crc)
        StoredHeader(raw, crc)
    }

    private fun openEntry(file: File, zip: ZipFile, header: StoredHeader): ZipEntry {
        requireZip(file.length() in 1..maxOuter && zip.size() == 1 && zip.comment.isNullOrEmpty())
        val entry = zip.getEntry(reservedName) ?: throw IOException("Protected ZIP entry missing")
        requireZip(entry.name == reservedName && !entry.isDirectory && entry.method == ZipEntry.STORED &&
            entry.size == entry.compressedSize && entry.crc in 0..U32 && entry.comment.isNullOrEmpty())
        requireZip(entry.size == header.raw && entry.crc == header.crc)
        return entry
    }

    // Bounded central-directory scan for ordinary ZIP detection. No construction of ZipFile
    // against an unknown archive; no allocation proportional to central-directory length.
    // Existing extractor remains responsible for actual entry safety/content/duplicate checks.
    private fun legacyHasReservedEntry(file: File): Boolean = RandomAccessFile(file, "r").use { f ->
        val end = f.length()
        requireZip(end >= 22)
        val tail = ByteArray(minOf(65557L, end).toInt())
        f.seek(end - tail.size)
        f.readFully(tail)
        fun u16At(p: Int) = (tail[p].toInt() and 255) or ((tail[p+1].toInt() and 255) shl 8)
        var pos = tail.size - 22
        while (pos >= 0 && !(u16At(pos) == 0x4b50 && u16At(pos+2) == 0x0605 &&
                pos + 22 + u16At(pos+20) == tail.size)) pos--
        requireZip(pos >= 0)
        val eocd = end - tail.size + pos
        f.seek(eocd + 4)
        requireZip(f.u16() == 0 && f.u16() == 0)
        val diskCount = f.u16()
        var count = f.u16().toLong()
        requireZip(diskCount.toLong() == count)
        var centralSize = f.u32()
        var central = f.u32()
        var centralEnd = eocd
        if (count == 0xffffL || centralSize == U32 || central == U32) {
            requireZip(eocd >= 20)
            f.seek(eocd - 20)
            requireZip(f.u32() == 0x07064b50L && f.u32() == 0L)
            val zip64 = f.u64()
            requireZip(f.u32() == 1L && zip64 in 0..(eocd - 20 - 56))
            f.seek(zip64)
            requireZip(f.u32() == 0x06064b50L)
            val recordSize = f.u64()
            requireZip(recordSize >= 44 && recordSize == eocd - 20 - zip64 - 12)
            f.u16(); f.u16()
            requireZip(f.u32() == 0L && f.u32() == 0L)
            val count64 = f.u64()
            requireZip(count64 == f.u64() && (count == 0xffffL || count64 == count))
            count = count64
            val size64 = f.u64()
            val offset64 = f.u64()
            requireZip((centralSize == U32 || centralSize == size64) && (central == U32 || central == offset64))
            centralSize = size64
            central = offset64
            centralEnd = zip64
        }
        requireZip(count in 0..100_000 && central <= centralEnd &&
            centralSize == centralEnd - central && count <= centralSize / 46)
        f.seek(central)
        repeat(count.toInt()) {
            requireZip(f.filePointer <= centralEnd - 46 && f.u32() == 0x02014b50L)
            f.skipBytes(24)
            val n = f.u16()
            val e = f.u16()
            val c = f.u16()
            f.skipBytes(12)
            requireZip(n.toLong() + e + c <= centralEnd - f.filePointer)
            if (n == name.size) {
                if (ByteArray(n).also(f::readFully).contentEquals(name)) return@use true
                f.seek(f.filePointer + e + c)
            } else f.seek(f.filePointer + n + e + c)
        }
        requireZip(f.filePointer == centralEnd)
        false
    }

    fun detect(file: File): Format {
        if (file.length() !in 1..maxOuter) return Format.InvalidOrUnsupported
        return try {
            val header = storedHeader(file)
            if (header == null) {
                if (ProtectedBackupArchive.detect(file) != ProtectedBackupArchive.Format.LegacyZip ||
                    legacyHasReservedEntry(file)) Format.InvalidOrUnsupported else Format.LegacyZip
            } else ZipFile(file).use { zip ->
                val entry = openEntry(file, zip, header)
                zip.getInputStream(entry).use {
                    val h = ByteArray(12)
                    java.io.DataInputStream(it).readFully(h)
                    if (h.copyOfRange(0,8).contentEquals("LGDBAKAE".toByteArray(Charsets.US_ASCII)) &&
                        java.nio.ByteBuffer.wrap(h, 8, 4).int == 1) Format.ProtectedV1
                    else Format.InvalidOrUnsupported
                }
            }
        } catch (_: IOException) { Format.InvalidOrUnsupported }
    }

    /** CRC must be checked at actual EOF before the raw codec finalizes authenticated output. */
    private class CheckedStream(input: InputStream, private val size: Long, private val expectedCrc: Long) :
        FilterInputStream(input) {
        private var count = 0L
        private val crc = CRC32()
        private fun end(): Int {
            requireZip(count == size && crc.value == expectedCrc)
            return -1
        }
        override fun read(): Int {
            val value = super.read()
            if (value < 0) return end()
            requireZip(++count <= size)
            crc.update(value)
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n < 0) return end()
            count += n
            requireZip(count <= size)
            crc.update(b, off, n)
            return n
        }
    }

    fun openVerified(file: File, directory: File, password: CharArray,
                     checkpoint: () -> Unit = {}): ProtectedBackupArchive.OwnedStage {
        checkpoint()
        requireZip(file.length() in 1..maxOuter)
        val header = storedHeader(file) ?: throw IOException("Protected ZIP entry missing")
        var owned: ProtectedBackupArchive.OwnedStage? = null
        try {
            return ZipFile(file).use { zip ->
                val entry = openEntry(file, zip, header)
                ProtectedBackupArchive.openVerifiedStream(
                    CheckedStream(zip.getInputStream(entry), entry.size, entry.crc),
                    entry.size, directory, password, checkpoint
                ).also { owned = it }
            }
        } catch (error: Throwable) {
            try { owned?.close() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    fun seal(zipFile: File, directory: File, password: CharArray,
             checkpoint: () -> Unit = {}): ProtectedBackupArchive.OwnedStage {
        val payload = zipFile.length()
        requireZip(payload in 1..ProtectedBackupArchive.maxPayloadBytes)
        val raw = payload + ProtectedBackupArchive.overheadBytes
        val outer = raw + framingSize(raw)
        requireZip(outer <= maxOuter)
        requireZip(detect(zipFile) == Format.LegacyZip)
        // Raw temporary and final ZIP coexist only during seal. Open streams raw directly.
        if (!directory.isDirectory || directory.usableSpace < raw + outer + reserve)
            throw IOException("Insufficient private backup staging storage")
        var owned: ProtectedBackupArchive.OwnedStage? = null
        try {
            return ProtectedBackupArchive.seal(zipFile, directory, password, checkpoint).use { inner ->
                val crc = CRC32()
                val buffer = ByteArray(chunk)
                inner.file.inputStream().use { input ->
                    while (true) {
                        checkpoint()
                        val n = input.read(buffer)
                        if (n < 0) break
                        crc.update(buffer, 0, n)
                    }
                }
                checkpoint()
                val file = File.createTempFile("protected-backup-zip-", ".stage", directory)
                try {
                    FileOutputStream(file).use { output ->
                        // finish and fsync before ZipOutputStream closes the same file descriptor.
                        ZipOutputStream(output).use { stream ->
                            val entry = ZipEntry(reservedName).apply {
                                method = ZipEntry.STORED
                                size = raw
                                compressedSize = raw
                                this.crc = crc.value
                                time = 946684800000L // DOS representable on all supported timezones
                            }
                            stream.putNextEntry(entry)
                            inner.file.inputStream().use { input ->
                                while (true) {
                                    checkpoint()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    stream.write(buffer, 0, n)
                                }
                            }
                            stream.closeEntry()
                            stream.finish()
                            checkpoint()
                            output.fd.sync()
                        }
                    }
                    checkpoint()
                    val header = storedHeader(file) ?: throw IOException("Protected ZIP entry missing")
                    ZipFile(file).use { openEntry(file, it, header) }
                    ProtectedBackupArchive.OwnedStage(file).also { owned = it }
                } catch (error: Throwable) {
                    if (!file.delete()) error.addSuppressed(IOException("Unable to remove owned backup ZIP stage"))
                    throw error
                }
            }
        } catch (error: Throwable) {
            try { owned?.close() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }
}
