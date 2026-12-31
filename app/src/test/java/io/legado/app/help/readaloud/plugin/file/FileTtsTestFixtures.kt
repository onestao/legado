package io.legado.app.help.readaloud.plugin.file

import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object FileTtsTestFixtures {

    fun loadResourceText(name: String): String {
        val stream = FileTtsTestFixtures::class.java.classLoader
            ?.getResourceAsStream("tts-file/$name")
            ?: throw AssertionError("Test resource not found: tts-file/$name")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    fun rewriteTargetOrigin(json: String, targetOrigin: String): String =
        json.replace("https://127.0.0.1:8443", targetOrigin)

    fun buildLtpArchive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun buildSingleManifestLtp(manifestJson: String): ByteArray =
        buildLtpArchive(listOf(FileTtsPackageLoader.ROOT_MANIFEST_NAME to manifestJson.toByteArray(Charsets.UTF_8)))

    fun buildStoredSingleManifestLtp(manifestJson: String): ByteArray {
        val data = manifestJson.toByteArray(Charsets.UTF_8)
        val crc = CRC32().apply { update(data) }.value
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            val entry = ZipEntry(FileTtsPackageLoader.ROOT_MANIFEST_NAME).apply {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(entry)
            zos.write(data)
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    /**
     * Builds a ZIP archive containing two entries with the exact same name by writing a
     * same-length sentinel name and patching both local file header and central directory.
     */
    fun buildDuplicateEntryLtp(entryName: String, firstData: ByteArray, secondData: ByteArray): ByteArray {
        require(entryName.isNotEmpty()) { "entryName must not be empty" }
        val replacement = if (entryName.last() == 'n') '1' else 'n'
        val sentinel = entryName.dropLast(1) + replacement
        val raw = buildLtpArchive(listOf(entryName to firstData, sentinel to secondData))
        val targetBytes = sentinel.toByteArray(Charsets.US_ASCII)
        val replaceBytes = entryName.toByteArray(Charsets.US_ASCII)
        var i = 0
        while (i <= raw.size - targetBytes.size) {
            var matched = true
            for (j in targetBytes.indices) {
                if (raw[i + j] != targetBytes[j]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                replaceBytes.copyInto(raw, i)
                i += targetBytes.size
            } else {
                i++
            }
        }
        return raw
    }

    fun createHttpsMockServer(): Pair<MockWebServer, OkHttpFilePluginHttpTransport> {
        val loopback = InetAddress.getByName("127.0.0.1")
        val cert = HeldCertificate.Builder()
            .addSubjectAlternativeName("127.0.0.1")
            .addSubjectAlternativeName("localhost")
            .build()
        val serverCerts = HandshakeCertificates.Builder()
            .heldCertificate(cert)
            .build()
        val clientCerts = HandshakeCertificates.Builder()
            .addTrustedCertificate(cert.certificate)
            .build()

        val server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start(loopback, 0)

        val transport = OkHttpFilePluginHttpTransport.forLoopbackTest(
            clientCerts.sslSocketFactory(),
            clientCerts.trustManager
        )
        return server to transport
    }

    /**
     * Creates a loopback HTTPS server whose certificate is trusted by the returned transport CA
     * but whose SAN does NOT match `127.0.0.1`, proving strict hostname verification stays active.
     */
    fun createMismatchedHostnameHttpsMockServer(): Pair<MockWebServer, OkHttpFilePluginHttpTransport> {
        val cert = HeldCertificate.Builder()
            .commonName("wrong.example.test")
            .addSubjectAlternativeName("wrong.example.test")
            .build()
        val serverCerts = HandshakeCertificates.Builder()
            .heldCertificate(cert)
            .build()
        val clientCerts = HandshakeCertificates.Builder()
            .addTrustedCertificate(cert.certificate)
            .build()

        val server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start(InetAddress.getByName("127.0.0.1"), 0)

        val transport = OkHttpFilePluginHttpTransport.forLoopbackTest(
            clientCerts.sslSocketFactory(),
            clientCerts.trustManager
        )
        return server to transport
    }

    fun taggedWav(amplitude: Short, frames: Int = 64, sampleRate: Int = 24_000): ByteArray {
        val pcm = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val s = (if (i % 2 == 0) amplitude else (-amplitude).toShort()).toInt()
            pcm[i * 2] = (s and 0xFF).toByte()
            pcm[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return wrapWavPcm16(sampleRate, 1, pcm)
    }

    fun stereoTaggedWav(amplitude: Short, frames: Int = 64, sampleRate: Int = 24_000): ByteArray {
        val pcm = ByteArray(frames * 4)
        for (i in 0 until frames) {
            val s = (if (i % 2 == 0) amplitude else (-amplitude).toShort()).toInt()
            pcm[i * 4] = (s and 0xFF).toByte()
            pcm[i * 4 + 1] = ((s ushr 8) and 0xFF).toByte()
            pcm[i * 4 + 2] = (s and 0xFF).toByte()
            pcm[i * 4 + 3] = ((s ushr 8) and 0xFF).toByte()
        }
        return wrapWavPcm16(sampleRate, 2, pcm)
    }

    fun silenceWav(frames: Int = 64, sampleRate: Int = 24_000): ByteArray =
        wrapWavPcm16(sampleRate, 1, ByteArray(frames * 2))

    fun headerOnlyWav(sampleRate: Int = 24_000): ByteArray =
        wrapWavPcm16(sampleRate, 1, ByteArray(0))

    private fun wrapWavPcm16(sampleRate: Int, channels: Int, pcm: ByteArray): ByteArray {
        val blockAlign = channels * 2
        val byteRate = sampleRate * blockAlign
        val out = ByteArrayOutputStream(44 + pcm.size)
        out.writeAscii("RIFF")
        out.writeInt32LE(36 + pcm.size)
        out.writeAscii("WAVE")
        out.writeAscii("fmt ")
        out.writeInt32LE(16)
        out.writeInt16LE(1)
        out.writeInt16LE(channels)
        out.writeInt32LE(sampleRate)
        out.writeInt32LE(byteRate)
        out.writeInt16LE(blockAlign)
        out.writeInt16LE(16)
        out.writeAscii("data")
        out.writeInt32LE(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    fun validMp3Payload(tagByte: Byte = 0x55): ByteArray {
        val out = ByteArray(417)
        out[0] = 0xFF.toByte()
        out[1] = 0xFB.toByte()
        out[2] = 0x90.toByte()
        out[3] = 0x00.toByte()
        for (i in 4 until out.size) out[i] = tagByte
        return out
    }

    fun validOggPayload(): ByteArray {
        val out = ByteArray(64)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = 0x00
        return out
    }

    fun validFlacPayload(): ByteArray {
        val out = ByteArray(64)
        "fLaC".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        return out
    }

    fun validAdtsAacPayload(): ByteArray {
        val len = 16
        val out = ByteArray(len)
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte()
        out[2] = 0x50.toByte()
        out[3] = (((len ushr 11) and 0x03)).toByte()
        out[4] = ((len ushr 3) and 0xFF).toByte()
        out[5] = (((len and 0x07) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
        return out
    }

    private fun ByteArrayOutputStream.writeAscii(s: String) {
        write(s.toByteArray(Charsets.US_ASCII))
    }

    private fun ByteArrayOutputStream.writeInt16LE(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeInt32LE(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }
}
