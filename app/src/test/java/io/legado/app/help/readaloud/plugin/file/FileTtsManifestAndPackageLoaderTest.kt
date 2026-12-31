package io.legado.app.help.readaloud.plugin.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FileTtsManifestAndPackageLoaderTest {

    private val loader = FileTtsPackageLoader()

    private fun expectFailure(label: String, expectedSubstring: String? = null, block: () -> Unit) {
        try {
            block()
            fail("Expected FileTtsPluginException for: $label")
        } catch (expected: FileTtsPluginException) {
            val msg = expected.message.orEmpty()
            assertTrue("Error message must be non-blank for $label", msg.isNotBlank())
            if (expectedSubstring != null) {
                assertTrue(
                    "Expected error for '$label' to contain '$expectedSubstring', got: '$msg'",
                    msg.contains(expectedSubstring)
                )
            }
        }
    }

    @Test
    fun singleJsonAndDeflatedAndStoredLtpProduceIdenticalIdentityAndDigest() {
        val rawJson = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val fromJson = loader.loadFromBytes(
            FilePluginSource.LOCAL,
            "renamed-a.json",
            rawJson.toByteArray(Charsets.UTF_8)
        )
        val fromLtp = loader.loadFromBytes(
            FilePluginSource.LOCAL,
            "renamed-b.ltp",
            FileTtsTestFixtures.buildSingleManifestLtp(rawJson)
        )
        val fromStoredLtp = loader.loadFromBytes(
            FilePluginSource.LOCAL,
            "renamed-c.ltp",
            FileTtsTestFixtures.buildStoredSingleManifestLtp(rawJson)
        )

        assertEquals(PackageContainerKind.SINGLE_JSON, fromJson.containerKind)
        assertEquals(PackageContainerKind.LTP_ARCHIVE, fromLtp.containerKind)
        assertEquals(PackageContainerKind.LTP_ARCHIVE, fromStoredLtp.containerKind)
        assertEquals(fromJson.pluginId, fromLtp.pluginId)
        assertEquals(fromJson.engineId, fromLtp.engineId)
        assertEquals(fromJson.contentSha256, fromLtp.contentSha256)
        assertEquals(fromJson.contentSha256, fromStoredLtp.contentSha256)
        assertEquals("file:local:example.http.tts/standard", fromJson.engineId.canonicalEngineCode)

        val parsedEngine = FileTtsIdentity.parseEngineCode(fromJson.engineId.canonicalEngineCode)
        assertEquals(fromJson.engineId, parsedEngine)
        val speakerCode = FileSpeakerId(fromJson.engineId, "narrator_a").canonicalSpeakerCode
        assertEquals(FileSpeakerId(fromJson.engineId, "narrator_a"), FileTtsIdentity.parseSpeakerCode(speakerCode))

        // Same pluginId and same version with modified template yields same identity and DIFFERENT digest.
        val rawV2 = FileTtsTestFixtures.loadResourceText("example-post-v2.json")
        val fromV2 = loader.loadFromBytes(
            FilePluginSource.LOCAL,
            "example-v2.json",
            rawV2.toByteArray(Charsets.UTF_8)
        )
        assertEquals(fromJson.pluginId, fromV2.pluginId)
        assertEquals(fromJson.engineId, fromV2.engineId)
        assertEquals(fromJson.manifest.version, fromV2.manifest.version)
        assertNotEquals(fromJson.contentSha256, fromV2.contentSha256)
    }

    @Test
    fun rejectsBadSchemaRuntimeCapabilitiesDuplicatesSecretsNonWavAndApkSpoofing() {
        val base = FileTtsTestFixtures.loadResourceText("example-post-v1.json")

        expectFailure("unknown schemaVersion") {
            FileTtsManifestParser.parse(base.replace("legado.tts/v1", "legado.tts/v2"))
        }
        expectFailure("unimplemented js runtime") {
            FileTtsManifestParser.parse(base.replace("http-template", "rhino-js"))
        }
        expectFailure("unimplemented capability") {
            FileTtsManifestParser.parse(base.replace("\"http_synthesis\"", "\"streaming\""))
        }
        expectFailure("duplicate json key") {
            FileTtsManifestParser.parse(
                base.replace("\"version\": \"1.0.0\",", "\"version\": \"1.0.0\",\n  \"version\": \"2.0.0\",")
            )
        }
        expectFailure("unknown top-level key") {
            FileTtsManifestParser.parse(
                base.replace("\"version\": \"1.0.0\",", "\"version\": \"1.0.0\",\n  \"script\": \"alert(1)\",")
            )
        }
        expectFailure("duplicate speaker id") {
            FileTtsManifestParser.parse(base.replace("\"id\": \"hero_b\"", "\"id\": \"narrator_a\""))
        }
        expectFailure("duplicate config key") {
            FileTtsManifestParser.parse(base.replace("\"key\": \"profile\"", "\"key\": \"apiKey\""))
        }
        expectFailure("apk package prefix spoofing") {
            FileTtsManifestParser.parse(base.replace("example.http.tts", "io.legado.plugin.tts.fake"))
        }
        expectFailure("secret defaultValue forbidden") {
            FileTtsManifestParser.parse(
                base.replace("\"required\": true,", "\"required\": true,\n      \"defaultValue\": \"hardcoded\",")
            )
        }
        expectFailure("secret referenced in jsonBody") {
            FileTtsManifestParser.parse(
                base.replace("\"profile\": \"{{config.profile}}\"", "\"profile\": \"{{config.apiKey}}\"")
            )
        }
        expectFailure("secret referenced in GET query") {
            val getBase = FileTtsTestFixtures.loadResourceText("example-get-v1.json")
            FileTtsManifestParser.parse(
                getBase.replace("\"emotion\": \"{{request.emotion}}\"", "\"leak\": \"{{config.token}}\"")
            )
        }
        expectFailure("undeclared config placeholder") {
            FileTtsManifestParser.parse(
                base.replace("{{config.profile}}", "{{config.missingKey}}")
            )
        }
        expectFailure("unauthorized extendParams template variable") {
            FileTtsManifestParser.parse(
                base.replace("{{request.emotion}}", "{{extendParams.role}}")
            )
        }
        expectFailure("unauthorized book template variable") {
            FileTtsManifestParser.parse(
                base.replace("{{request.emotion}}", "{{book.name}}")
            )
        }
        expectFailure("trailing garbage json") {
            FileTtsManifestParser.parse("$base trailing")
        }
        // R5: non-WAV response formats rejected at manifest parse time.
        for (unsupportedFormat in listOf("audio/mpeg", "audio/mp3", "audio/ogg", "audio/flac", "audio/aac")) {
            expectFailure("unsupported response format $unsupportedFormat", expectedSubstring = "audio/wav") {
                FileTtsManifestParser.parse(base.replace("\"audio/wav\"", "\"$unsupportedFormat\""))
            }
        }
        // R6: static illegal header characters rejected before reload.
        for ((label, badVal) in listOf(
            "non-ascii header" to "中文头值",
            "DEL char header" to "bad\u007Fval",
            "vertical tab header" to "bad\u000Bval"
        )) {
            expectFailure(label, expectedSubstring = "非法") {
                FileTtsManifestParser.parse(base.replace("\"X-Template-Version\": \"v1\"", "\"X-Template-Version\": \"$badVal\""))
            }
        }
        expectFailure("duplicate plugin registration in runtime") {
            val runtime = FileTtsPluginRuntime(OkHttpFilePluginHttpTransport())
            runtime.registerFromBytes(FilePluginSource.LOCAL, "a.json", base.toByteArray(Charsets.UTF_8))
            runtime.registerFromBytes(FilePluginSource.LOCAL, "b.json", base.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun rejectsOversizedFilesZipBombsCorruptZipsConcatenationCrcMismatchTraversalDuplicatesAndExecutables() {
        val validJson = FileTtsTestFixtures.loadResourceText("example-post-v1.json")
        val smallLoader = FileTtsPackageLoader(
            maxJsonBytes = 256,
            maxArchiveBytes = 2048,
            maxUncompressedBytes = 4096,
            maxArchiveEntries = 4
        )

        expectFailure("single json over limit") {
            smallLoader.loadFromBytes(FilePluginSource.LOCAL, "big.json", validJson.toByteArray(Charsets.UTF_8))
        }
        expectFailure("archive over byte limit") {
            val padded = ByteArray(2500) { 'A'.code.toByte() }
            smallLoader.loadFromBytes(FilePluginSource.LOCAL, "big.ltp", padded)
        }
        expectFailure("unsupported extension .js") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "evil.js", "console.log(1)".toByteArray())
        }
        expectFailure("unsupported extension .apk") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "evil.apk", ByteArray(8))
        }
        expectFailure("missing root manifest.json") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(listOf("sub.json" to "{}".toByteArray()))
            loader.loadFromBytes(FilePluginSource.LOCAL, "nomf.ltp", ltp)
        }
        expectFailure("path traversal ..") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(listOf("../manifest.json" to validJson.toByteArray()))
            loader.loadFromBytes(FilePluginSource.LOCAL, "trav.ltp", ltp)
        }
        expectFailure("absolute path") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(listOf("/manifest.json" to validJson.toByteArray()))
            loader.loadFromBytes(FilePluginSource.LOCAL, "abs.ltp", ltp)
        }
        expectFailure("backslash path") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(listOf("sub\\manifest.json" to validJson.toByteArray()))
            loader.loadFromBytes(FilePluginSource.LOCAL, "bs.ltp", ltp)
        }
        expectFailure("duplicate entry names (exact)", expectedSubstring = "重复条目") {
            val ltp = FileTtsTestFixtures.buildDuplicateEntryLtp(
                "manifest.json",
                validJson.toByteArray(Charsets.UTF_8),
                validJson.toByteArray(Charsets.UTF_8)
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "dup.ltp", ltp)
        }
        expectFailure("duplicate entry names (case-insensitive)", expectedSubstring = "重复条目") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(
                listOf(
                    "manifest.json" to validJson.toByteArray(Charsets.UTF_8),
                    "MANIFEST.JSON" to validJson.toByteArray(Charsets.UTF_8)
                )
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "dup-ci.ltp", ltp)
        }
        expectFailure("nested zip archive") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(
                listOf(
                    "manifest.json" to validJson.toByteArray(),
                    "inner.zip" to ByteArray(4)
                )
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "nested.ltp", ltp)
        }
        expectFailure("embedded dex bytecode") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(
                listOf(
                    "manifest.json" to validJson.toByteArray(),
                    "classes.dex" to ByteArray(4)
                )
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "dex.ltp", ltp)
        }
        expectFailure("embedded native .so") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(
                listOf(
                    "manifest.json" to validJson.toByteArray(),
                    "libevil.so" to ByteArray(4)
                )
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "so.ltp", ltp)
        }
        expectFailure("embedded .js script") {
            val ltp = FileTtsTestFixtures.buildLtpArchive(
                listOf(
                    "manifest.json" to validJson.toByteArray(),
                    "index.js" to "1+1".toByteArray()
                )
            )
            loader.loadFromBytes(FilePluginSource.LOCAL, "js.ltp", ltp)
        }
        expectFailure("too many entries", expectedSubstring = "条目数") {
            val entries = (1..5).map { "f$it.txt" to "x".toByteArray() }
            val ltp = FileTtsTestFixtures.buildLtpArchive(entries)
            smallLoader.loadFromBytes(FilePluginSource.LOCAL, "many.ltp", ltp)
        }
        expectFailure("zip bomb uncompressed stream exceeds limit", expectedSubstring = "1024") {
            val bombLoader = FileTtsPackageLoader(
                maxJsonBytes = 8192,
                maxArchiveBytes = 2048,
                maxUncompressedBytes = 1024,
                maxArchiveEntries = 4
            )
            val hugeSpaces = ByteArray(4_000) { ' '.code.toByte() }
            val ltp = FileTtsTestFixtures.buildLtpArchive(listOf("manifest.json" to hugeSpaces))
            assertTrue("Compressed zip bomb must stay under maxArchiveBytes", ltp.size < 2048)
            bombLoader.loadFromBytes(FilePluginSource.LOCAL, "bomb.ltp", ltp)
        }
        // R3: strict ZIP structure verification.
        val validLtp = FileTtsTestFixtures.buildSingleManifestLtp(validJson)
        expectFailure("truncated .ltp header without EOCD", expectedSubstring = "EOCD") {
            val truncatedHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03, 0x04, 0x05)
            loader.loadFromBytes(FilePluginSource.LOCAL, "trunc.ltp", truncatedHeader)
        }
        expectFailure("stripped 22-byte EOCD", expectedSubstring = "EOCD") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "no-eocd.ltp", validLtp.copyOfRange(0, validLtp.size - 22))
        }
        expectFailure("corrupted .ltp deflate stream", expectedSubstring = "损坏") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "corrupt.ltp", validLtp.copyOfRange(0, validLtp.size / 2))
        }
        expectFailure("appended trailing bytes after EOCD", expectedSubstring = "损坏") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "trailing.ltp", validLtp + byteArrayOf(0x01, 0x02, 0x03))
        }
        expectFailure("concatenated two ZIP archives", expectedSubstring = "损坏") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "concat.ltp", validLtp + validLtp)
        }
        expectFailure("prepended junk before local file header", expectedSubstring = "损坏") {
            loader.loadFromBytes(FilePluginSource.LOCAL, "prepend.ltp", byteArrayOf(0x00, 0x00, 0x00, 0x00) + validLtp)
        }
        expectFailure("local header name mismatch against central directory", expectedSubstring = "不一致") {
            val stored = FileTtsTestFixtures.buildStoredSingleManifestLtp(validJson)
            val nameBytes = "manifest.json".toByteArray(Charsets.US_ASCII)
            val idx = indexOfBytes(stored, nameBytes)
            assertTrue(idx >= 0)
            val tampered = stored.copyOf()
            tampered[idx] = 'M'.code.toByte()
            loader.loadFromBytes(FilePluginSource.LOCAL, "name-mismatch.ltp", tampered)
        }
        expectFailure("payload bit flip fails CRC-32", expectedSubstring = "CRC-32") {
            val stored = FileTtsTestFixtures.buildStoredSingleManifestLtp(validJson)
            val needle = "\"example.http.tts\"".toByteArray(Charsets.US_ASCII)
            val idx = indexOfBytes(stored, needle)
            assertTrue(idx >= 0)
            val tampered = stored.copyOf()
            tampered[idx + 2] = 'X'.code.toByte()
            loader.loadFromBytes(FilePluginSource.LOCAL, "crc-bad.ltp", tampered)
        }
    }

    @Test
    fun rejectsNestedDuplicateKeysEmptyCapabilitiesAndInvalidTimeoutsAndEnforcesIdentityIsolation() {
        val base = FileTtsTestFixtures.loadResourceText("example-post-v1.json")

        expectFailure("nested duplicate key in jsonBody", expectedSubstring = "重复键") {
            FileTtsManifestParser.parse(
                base.replace("\"model\": \"example-tts-v1\",", "\"model\": \"example-tts-v1\",\n      \"model\": \"example-tts-v2\",")
            )
        }
        expectFailure("empty capabilities array", expectedSubstring = "capabilities") {
            FileTtsManifestParser.parse(
                base.replace("\"capabilities\": [\"http_synthesis\"],", "\"capabilities\": [],")
            )
        }
        expectFailure("connectTimeoutMs below minimum", expectedSubstring = "connectTimeoutMs") {
            FileTtsManifestParser.parse(
                base.replace("\"connectTimeoutMs\": 5000,", "\"connectTimeoutMs\": 500,")
            )
        }

        val localPkg = loader.loadFromBytes(FilePluginSource.LOCAL, "first.json", base.toByteArray(Charsets.UTF_8))
        val importedPkg = loader.loadFromBytes(FilePluginSource.IMPORTED, "first.json", base.toByteArray(Charsets.UTF_8))
        assertNotEquals(localPkg.pluginId, importedPkg.pluginId)
        assertNotEquals(localPkg.engineId, importedPkg.engineId)

        val mutatedMeta = base
            .replace("\"name\": \"示例 HTTP TTS 插件\"", "\"name\": \"改名后的插件\"")
            .replace("\"version\": \"1.0.0\"", "\"version\": \"9.9.9\"")
        val renamedPkg = loader.loadFromBytes(FilePluginSource.LOCAL, "renamed-file.json", mutatedMeta.toByteArray(Charsets.UTF_8))
        assertEquals(localPkg.pluginId, renamedPkg.pluginId)
        assertEquals(localPkg.engineId, renamedPkg.engineId)
        assertNotEquals(localPkg.contentSha256, renamedPkg.contentSha256)

        val runtime = FileTtsPluginRuntime(OkHttpFilePluginHttpTransport())
        val provider = runtime.registerFromBytes(FilePluginSource.LOCAL, "iso.json", base.toByteArray(Charsets.UTF_8))
        assertTrue(provider.supportsEngine(localPkg.engineId.canonicalEngineCode))
        for (alias in listOf("standard", "system", "multitts_router", "edgetts", "io.legado.plugin.tts.multitts")) {
            assertTrue("Must NOT claim alias '$alias'", !provider.supportsEngine(alias))
        }
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        for (i in 0..haystack.size - needle.size) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
