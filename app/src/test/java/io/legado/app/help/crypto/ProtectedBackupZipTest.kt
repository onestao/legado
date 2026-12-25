package io.legado.app.help.crypto

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ProtectedBackupZipTest {
    @get:Rule val temp = TemporaryFolder()
    private val codec = ProtectedBackupZip
    private val pass = "测试 synthetic 🌏 passphrase".toCharArray()
    private fun makeZip(mib: Int) = temp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            z.setLevel(0)
            z.putNextEntry(ZipEntry("synthetic.bin"))
            val b = ByteArray(65536) { it.toByte() }
            repeat(mib * 16 + 1) { z.write(b) }
            z.closeEntry()
        }
    }
    private fun hash(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val b = ByteArray(65536)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                digest.update(b, 0, n)
            }
        }
        return digest.digest()
    }
    private fun wrapper(raw: ByteArray, extra: Boolean = false, compressed: Boolean = false): File =
        temp.newFile().also { f ->
            ZipOutputStream(f.outputStream()).use { z ->
                z.putNextEntry(ZipEntry(codec.reservedName).apply {
                    time = 946684800000L
                    if (!compressed) {
                        method = ZipEntry.STORED
                        size = raw.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(raw) }.value
                    }
                })
                z.write(raw)
                z.closeEntry()
                if (extra) {
                    z.putNextEntry(ZipEntry("forbidden.txt"))
                    z.write(1)
                    z.closeEntry()
                }
            }
        }
    @Test fun real64MiBTransportZipAndStreamedOpen() {
        val source = makeZip(64)
        val original = hash(source)
        val dir = temp.newFolder()
        assertEquals(ProtectedBackupZip.Format.LegacyZip, codec.detect(source))
        codec.seal(source, dir, pass).use { sealed ->
            val rawSize = source.length() + ProtectedBackupArchive.overheadBytes
            assertEquals(rawSize + codec.framingSize(rawSize), sealed.file.length())
            assertEquals(ProtectedBackupZip.Format.ProtectedV1, codec.detect(sealed.file))
            assertThrows(IOException::class.java) { codec.seal(sealed.file, dir, pass) }
            assertEquals(setOf(sealed.file.name), dir.list()!!.toSet())
            ZipFile(sealed.file).use { z ->
                assertEquals(1, z.size())
                val e = z.entries().nextElement()
                assertEquals(codec.reservedName, e.name)
                assertEquals(rawSize, e.size)
                assertEquals(ZipEntry.STORED, e.method)
            }
            val encrypted = hash(sealed.file)
            codec.openVerified(sealed.file, dir, "测试 synthetic 🌏 passphrase".toCharArray()).use { plain ->
                assertArrayEquals(original, hash(plain.file))
                // No full raw extraction temp during open.
                assertEquals(setOf(sealed.file.name, plain.file.name), dir.list()!!.toSet())
            }
            assertArrayEquals(encrypted, hash(sealed.file))
        }
        assertEquals(0, dir.list()!!.size)
        assertArrayEquals(original, hash(source))
    }
    @Test fun rejectsReservedExtrasUnsupportedBombAndTagAndCrcTampering() {
        val source = makeZip(0)
        val dir = temp.newFolder()
        val marker = File(dir, "unrelated").apply { writeText("keep") }
        ProtectedBackupArchive.seal(source, dir, pass).use { raw ->
            val bytes = raw.file.readBytes()
            fun fails(file: File, invalid: Boolean = true) {
                if (invalid) assertEquals(ProtectedBackupZip.Format.InvalidOrUnsupported, codec.detect(file))
                assertThrows(IOException::class.java) { codec.openVerified(file, dir, pass).close() }
                assertEquals(setOf(marker.name, raw.file.name), dir.list()!!.toSet())
            }
            // Duplicate reserved entries (ZipOutputStream itself refuses duplicate names,
            // so independently rename second same-length entry in local + central records).
            val duplicate = temp.newFile()
            val other = "x" + codec.reservedName.drop(1)
            ZipOutputStream(duplicate.outputStream()).use { z ->
                for (entryName in listOf(codec.reservedName, other)) {
                    z.putNextEntry(ZipEntry(entryName).apply {
                        time = 946684800000L
                        method = ZipEntry.STORED
                        size = bytes.size.toLong(); compressedSize = size
                        crc = CRC32().apply { update(bytes) }.value
                    })
                    z.write(bytes); z.closeEntry()
                }
            }
            RandomAccessFile(duplicate, "rw").use {
                val len = codec.reservedName.length
                val local = 30L + len + bytes.size
                val central = local * 2
                it.seek(local + 30); it.writeByte('l'.code)
                it.seek(central + 46 + len + 46); it.writeByte('l'.code)
            }
            fails(duplicate)
            // Reserved entry is not first: central scan still prevents legacy downgrade.
            val later = temp.newFile()
            ZipOutputStream(later.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("ordinary.txt")); z.write(1); z.closeEntry()
                z.putNextEntry(ZipEntry(codec.reservedName)); z.write(bytes); z.closeEntry()
            }
            fails(later)
            fails(wrapper(bytes, extra = true))
            fails(wrapper(bytes, compressed = true))
            fails(wrapper(ByteArray(2 * 1024 * 1024), compressed = true)) // highly compressible reserved bomb
            fails(wrapper(bytes.copyOf().apply { this[11] = 2 }))
            // Recompute CRC over tampered tag: container valid, inner authentication rejects.
            fails(wrapper(bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }), false)
            // Keep declared CRC and exact framing but corrupt ciphertext.
            val crcError = wrapper(bytes)
            RandomAccessFile(crcError, "rw").use {
                val position = 30L + codec.reservedName.length + 112
                it.seek(position)
                val old = it.readByte()
                it.seek(position)
                it.writeByte(old.toInt() xor 1)
            }
            fails(crcError, false)
            // CRC declarations in local and central agree with each other but not payload.
            val wrongCrc = wrapper(bytes)
            RandomAccessFile(wrongCrc, "rw").use {
                val local = 14L
                val central = 30L + codec.reservedName.length + bytes.size + 16
                it.seek(local); val old = it.readByte()
                it.seek(local); it.writeByte(old.toInt() xor 1)
                it.seek(central); it.writeByte(old.toInt() xor 1)
            }
            fails(wrongCrc, false)
            // Trailing bytes not accepted even when ZipFile can enumerate the entry.
            fails(wrapper(bytes).apply { appendBytes(byteArrayOf(0)) })
            fails(wrapper(bytes).apply { RandomAccessFile(this, "rw").use { it.setLength(length() - 1) } })
            // Central directory advertises a renamed non-reserved entry, but local header is reserved.
            val mismatch = wrapper(bytes)
            RandomAccessFile(mismatch, "rw").use {
                it.seek(30L + codec.reservedName.length + bytes.size + 46)
                it.writeByte('x'.code)
            }
            fails(mismatch)
            assertEquals("keep", marker.readText())
        }
    }
    @Test fun wrongPasswordAndCancellationDoNotPublishOrRemoveOldArchive() {
        val source = makeZip(32)
        val dir = temp.newFolder()
        val original = hash(source)
        codec.seal(source, dir, pass).use { good ->
            val hash = hash(good.file)
            assertThrows(IOException::class.java) { codec.openVerified(good.file, dir, "wrong".toCharArray()) }
            var calls = 0
            assertThrows(CancellationException::class.java) {
                codec.openVerified(good.file, dir, pass) { if (++calls == 10) throw CancellationException() }
            }
            calls = 0
            assertThrows(CancellationException::class.java) {
                codec.seal(source, dir, pass) { if (++calls == 10) throw CancellationException() }
            }
            // Cancel during outer publication copy, after raw stage was created.
            assertThrows(CancellationException::class.java) {
                codec.seal(source, dir, pass) {
                    if (dir.list()!!.any { it.startsWith("protected-backup-zip-") && it != good.file.name })
                        throw CancellationException()
                }
            }
            assertArrayEquals(hash, hash(good.file))
            assertEquals(setOf(good.file.name), dir.list()!!.toSet())
        }
        assertEquals(0, dir.list()!!.size)
        assertArrayEquals(original, hash(source))
    }
    @Test fun sourceCloseFailureAfterAuthenticationCleansOnlyNewVerifiedStage() {
        val source = makeZip(0)
        val dir = temp.newFolder()
        ProtectedBackupArchive.seal(source, dir, pass).use { raw ->
            val input = object : java.io.FilterInputStream(raw.file.inputStream()) {
                override fun close() {
                    super.close()
                    throw IOException("synthetic close failure")
                }
            }
            assertThrows(IOException::class.java) {
                ProtectedBackupArchive.openVerifiedStream(input, raw.file.length(), dir, pass)
            }
            assertEquals(setOf(raw.file.name), dir.list()!!.toSet())
        }
    }
    @Test fun actualZipFileReadsSparseZip64BoundaryFramingWithoutConsumingFakePayload() {
        // Independent fixture constructs only conventional PKWARE records; real ZipFile parses
        // sparse metadata at >4GiB. Payload is deliberately NOT a valid authenticated ciphertext.
        val u32 = 0xffffffffL
        for (raw in listOf(u32 - 1, u32)) {
            val large = raw >= u32
            val name = codec.reservedName.toByteArray(Charsets.US_ASCII)
            val v = if (large) 45 else 10
            val sizeField = if (large) -1 else raw.toInt()
            fun record(cap: Int, add: java.nio.ByteBuffer.() -> Unit): ByteArray =
                java.nio.ByteBuffer.allocate(cap).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply(add).array()
            val extra = if (large) record(20) {
                putShort(1); putShort(16); putLong(raw); putLong(raw)
            } else ByteArray(0)
            val local = record(30 + name.size + extra.size) {
                putInt(0x04034b50); putShort(v.toShort()); putShort(0x800); putShort(0)
                putInt(0); putInt(0); putInt(sizeField); putInt(sizeField)
                putShort(name.size.toShort()); putShort(extra.size.toShort()); put(name); put(extra)
            }
            val central = record(46 + name.size + extra.size) {
                putInt(0x02014b50); putShort(v.toShort()); putShort(v.toShort())
                putShort(0x800); putShort(0); putInt(0); putInt(0); putInt(sizeField); putInt(sizeField)
                putShort(name.size.toShort()); putShort(extra.size.toShort()); putShort(0)
                putShort(0); putShort(0); putInt(0); putInt(0); put(name); put(extra)
            }
            val centralOffset = local.size + raw
            val end64 = record(76) {
                putInt(0x06064b50); putLong(44); putShort(45); putShort(45)
                putInt(0); putInt(0); putLong(1); putLong(1); putLong(central.size.toLong())
                putLong(centralOffset)
                putInt(0x07064b50); putInt(0); putLong(centralOffset + central.size); putInt(1)
            }
            val end = record(22) {
                putInt(0x06054b50); putShort(0); putShort(0); putShort(1); putShort(1)
                putInt(central.size); putInt(-1); putShort(0)
            }
            val sparse = temp.newFile()
            try {
                RandomAccessFile(sparse, "rw").use {
                    it.write(local)
                    it.write("LGDBAKAE".toByteArray() + java.nio.ByteBuffer.allocate(4).putInt(1).array())
                    it.seek(centralOffset)
                    it.write(central); it.write(end64); it.write(end)
                }
                assertEquals(raw + codec.framingSize(raw), sparse.length())
                ZipFile(sparse).use { z -> assertEquals(raw, z.getEntry(codec.reservedName).size) }
                assertEquals(ProtectedBackupZip.Format.ProtectedV1, codec.detect(sparse))
                // Invalid raw header fails before any multi-GiB stage or payload read.
                val dir = temp.newFolder()
                assertThrows(IOException::class.java) { codec.openVerified(sparse, dir, pass) }
                assertEquals(0, dir.list()!!.size)
            } finally { assertTrue(sparse.delete()) }
        }
    }
    @Test fun exactBoundIncludesZip64FramingWithoutPhysicalEightGiBWrite() {
        val u32 = 0xffffffffL
        val ordinary = 30L + codec.reservedName.length + 46 + codec.reservedName.length + 22
        assertEquals(ordinary, codec.framingSize(1024))
        assertEquals(ordinary + 76, codec.framingSize(u32 - 1))
        assertEquals(ordinary + 76 + 40, codec.framingSize(u32))
        val cap = 8L * 1024 * 1024 * 1024
        val raw = cap - codec.framingSize(cap)
        assertEquals(cap, raw + codec.framingSize(raw))
        assertEquals(cap + 1, raw + 1 + codec.framingSize(raw+1))
    }
}
