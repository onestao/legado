package io.legado.app.help.crypto

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class ProtectedBackupArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val codec = ProtectedBackupArchive
    private val password = "测试 synthetic 🌏 passphrase".toCharArray()

    private fun zip(mib: Int = 0): File = temporary.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { out ->
            out.setLevel(0)
            out.putNextEntry(ZipEntry("synthetic.bin"))
            val block = ByteArray(64 * 1024) { it.toByte() }
            repeat(mib * 16 + 1) { out.write(block) }
            out.closeEntry()
        }
    }

    private fun digest(f: File): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val b = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                sha.update(b, 0, n)
            }
        }
        return sha.digest()
    }

    @Test fun genuine64MiBZipTwoIndependentPasswordsAndFreshSalt() {
        val source = zip(64)
        val privateDir = temporary.newFolder()
        val hash = digest(source)
        codec.seal(source, privateDir, password.copyOf()).use { first ->
            assertEquals(codec.detect(first.file), ProtectedBackupArchive.Format.ProtectedV1)
            assertEquals(source.length() + codec.overheadBytes, first.file.length())
            codec.openVerified(first.file, privateDir, "测试 synthetic 🌏 passphrase".toCharArray()).use { restored ->
                assertArrayEquals(hash, digest(restored.file))
            }
            codec.seal(source, privateDir, password.copyOf()).use { second ->
                assertFalse(digest(first.file).contentEquals(digest(second.file)))
            }
        }
        assertArrayEquals(hash, digest(source))
        assertEquals(0, privateDir.list()!!.size)
    }

    @Test fun authenticatedHeaderAndBodyInteroperateWithIndependentJca() {
        val source = zip()
        codec.seal(source, temporary.newFolder(), password).use { encrypted ->
            val data = encrypted.file.readBytes()
            val prefix = data.copyOfRange(0, 64)
            val bb = ByteBuffer.wrap(prefix)
            bb.position(8)
            assertEquals(1, bb.int)
            assertEquals(600_000, bb.int)
            assertEquals(source.length(), bb.long)
            val salt = ByteArray(16).also(bb::get)
            val wrapIv = ByteArray(12).also(bb::get)
            val bodyIv = ByteArray(12).also(bb::get)
            val spec = PBEKeySpec(password, salt, 600_000, 256)
            val kek = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            spec.clearPassword()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(128, wrapIv))
            cipher.updateAAD(prefix)
            val wrapped = data.copyOfRange(64, 112)
            val dek = cipher.doFinal(wrapped)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(128, bodyIv))
            cipher.updateAAD(prefix + wrapped)
            assertArrayEquals(source.readBytes(), cipher.doFinal(data, 112, data.size - 112))
            // Independent writer uses the same exact header and KDF/AEAD contract.
            val plaintext = source.readBytes().apply { this[100] = (this[100].toInt() xor 1).toByte() }
            val independent = temporary.newFile()
            // Never reuse the production ciphertext nonce/key: generate a fresh independent header.
            val random = java.security.SecureRandom()
            val fresh = prefix.copyOf().also {
                val fields = ByteArray(40).also(random::nextBytes)
                System.arraycopy(fields, 0, it, 24, fields.size)
            }
            val freshSpec = PBEKeySpec(password, fresh.copyOfRange(24,40), 600_000, 256)
            val freshKek = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(freshSpec).encoded
            freshSpec.clearPassword()
            val freshDek = ByteArray(32).also(random::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(freshKek, "AES"), GCMParameterSpec(128, fresh.copyOfRange(40,52)))
            cipher.updateAAD(fresh)
            val freshWrapped = cipher.doFinal(freshDek)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(freshDek, "AES"), GCMParameterSpec(128, fresh.copyOfRange(52,64)))
            cipher.updateAAD(fresh + freshWrapped)
            independent.writeBytes(fresh + freshWrapped + cipher.doFinal(plaintext))
            codec.openVerified(independent, temporary.newFolder(), password).use {
                assertArrayEquals(plaintext, it.file.readBytes())
            }
        }
    }

    @Test fun badAuthenticationLengthVersionAndCancellationLeaveOriginalAndNoStage() {
        val source = zip(32)
        val original = digest(source)
        val dir = temporary.newFolder()
        val unrelated = File(dir, "unrelated").apply { writeText("keep") }
        codec.seal(source, dir, password).use { encrypted ->
            val hash = digest(encrypted.file)
            fun fails(input: File, pw: CharArray = password) {
                assertThrows(IOException::class.java) { codec.openVerified(input, dir, pw).close() }
                assertEquals(setOf(unrelated.name, encrypted.file.name), dir.list()!!.toSet())
            }
            fails(encrypted.file, "wrong".toCharArray())
            for (offset in listOf(8L, 12L, 16L, 24L, 40L, 52L, 64L, 112L, encrypted.file.length() - 1)) {
                val tampered = temporary.newFile()
                encrypted.file.copyTo(tampered, overwrite = true)
                RandomAccessFile(tampered, "rw").use {
                    it.seek(offset); val old = it.readByte(); it.seek(offset); it.writeByte(old.toInt() xor 1)
                }
                fails(tampered)
                tampered.delete()
            }
            for (cut in listOf(1L, 64L, encrypted.file.length() - 1, encrypted.file.length() + 1)) {
                val damaged = temporary.newFile()
                encrypted.file.copyTo(damaged, overwrite = true)
                RandomAccessFile(damaged, "rw").use { it.setLength(cut) }
                fails(damaged)
                damaged.delete()
            }
            var calls = 0
            assertThrows(CancellationException::class.java) {
                codec.openVerified(encrypted.file, dir, password) { if (++calls == 10) throw CancellationException() }
            }
            calls = 0
            assertThrows(CancellationException::class.java) {
                codec.seal(source, dir, password) { if (++calls == 10) throw CancellationException() }
            }
            assertEquals(setOf(unrelated.name, encrypted.file.name), dir.list()!!.toSet())
            assertArrayEquals(hash, digest(encrypted.file))
        }
        assertArrayEquals(original, digest(source))
        assertEquals("keep", unrelated.readText())
        assertEquals(setOf(unrelated.name), dir.list()!!.toSet())
    }

    @Test fun fixedPublishedVectorsAndOversizedHeaderRejectBeforeStage() {
        // RFC 7914 section 11 PBKDF2-HMAC-SHA256 test #1 (primitive dependency).
        val generator = org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator(
            org.bouncycastle.crypto.digests.SHA256Digest()
        )
        generator.init("passwd".toByteArray(), "salt".toByteArray(), 1)
        val derived = (generator.generateDerivedParameters(512) as
            org.bouncycastle.crypto.params.KeyParameter).key
        assertEquals(
            "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783",
            derived.joinToString("") { "%02x".format(it) }
        )
        // NIST GCM 128-bit zero key/96-bit zero IV, zero plaintext, no AAD.
        val gcm = org.bouncycastle.crypto.modes.GCMBlockCipher.newInstance(
            org.bouncycastle.crypto.engines.AESEngine.newInstance()
        )
        gcm.init(true, org.bouncycastle.crypto.params.AEADParameters(
            org.bouncycastle.crypto.params.KeyParameter(ByteArray(16)), 128, ByteArray(12)
        ))
        val out = ByteArray(32)
        val n = gcm.processBytes(ByteArray(16), 0, 16, out, 0)
        assertEquals(32, n + gcm.doFinal(out, n))
        assertEquals("0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf",
            out.joinToString("") { "%02x".format(it) })
        val forged = temporary.newFile()
        val prefix = ByteBuffer.allocate(64).put("LGDBAKAE".toByteArray()).putInt(1)
            .putInt(600_000).putLong(codec.maxPayloadBytes + 1).array()
        forged.writeBytes(prefix + ByteArray(64))
        val privateDir = temporary.newFolder()
        assertThrows(IOException::class.java) { codec.openVerified(forged, privateDir, password) }
        assertEquals(0, privateDir.list()!!.size)
    }

    @Test fun legacyDetectionDoesNotGuessProtectedOrUnknown() {
        val source = zip()
        assertEquals(ProtectedBackupArchive.Format.LegacyZip, codec.detect(source))
        assertThrows(IOException::class.java) { codec.openVerified(source, temporary.newFolder(), password) }
        val unknown = temporary.newFile().apply { writeBytes(byteArrayOf(1,2,3,4)) }
        assertEquals(ProtectedBackupArchive.Format.Unknown, codec.detect(unknown))
        val future = temporary.newFile().apply {
            writeBytes("LGDBAKAE".toByteArray() + ByteBuffer.allocate(4).putInt(2).array())
        }
        assertEquals(ProtectedBackupArchive.Format.UnsupportedProtected, codec.detect(future))
        assertThrows(IOException::class.java) { codec.openVerified(future, temporary.newFolder(), password) }
        assertEquals(8L * 1024 * 1024 * 1024, codec.maxPayloadBytes + codec.overheadBytes)
    }
}
