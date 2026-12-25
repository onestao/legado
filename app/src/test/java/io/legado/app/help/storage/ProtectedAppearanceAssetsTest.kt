package io.legado.app.help.storage

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtectedAppearanceAssetsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val imageA get() = File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes()
    private val imageB get() = File("src/main/res/mipmap-hdpi/ic_launcher.png").readBytes()
    private val font get() = File("src/main/assets/font/number.ttf").readBytes()
    private fun root() = temporary.newFolder("managed").canonicalFile
    private fun stage() = temporary.newFolder("inner").canonicalFile
    private fun asset(root: File, dir: String, name: String, bytes: ByteArray): File =
        File(File(root, dir).apply { mkdirs() }, name).apply { writeBytes(bytes) }
    private fun layouts(native: String = "[]", shared: String = "{}", epub: String = "[]",
                        epubShared: String = "{}") = linkedMapOf("readConfig.json" to native,
        "shareReadConfig.json" to shared, "epubReadConfig.json" to epub,
        "epubShareReadConfig.json" to epubShared)
    private fun export(root: File, stage: File, data: Map<String, String> = layouts(),
                       theme: String = "[]", prefs: Map<String, *> = emptyMap<String, String>(),
                       sdk: Int = 26, cancel: () -> Unit = {}, max: Long = 512L * 1024 * 1024,
                       reserve: Long = 0) = ProtectedAppearanceAssets.exportForSdk(sdk, root, stage,
        data, theme, prefs, cancel, max, reserve)
    private fun content(stage: File) = File(stage, ProtectedAppearanceAssets.DIRECTORY)
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    @Test fun actualSevenRootsFourLayoutsThemeAndFontDeduplicatedNoPaths() {
        val root = root()
        val stage = stage()
        val bg = asset(root, "bg", "private.png", imageA)
        val fontFile = asset(root, "font", "private.ttf", font)
        val bgRoots = listOf("backgroundImage", "backgroundImageNight", "bookInfoBackgroundImage",
            "bookInfoBackgroundImageNight", "panelBackgroundImage", "panelBackgroundImageNight")
        val assets = bgRoots.map { asset(root, it, "private.png", imageA) }
        val prefs = bgRoots.zip(assets.map { it.path }).toMap() + mapOf("ui_font_path" to fontFile.path,
            "unrelatedSecret" to "never-serialize-this-value")
        val themes = """[{"isNightTheme":false,"backgroundImgPath":"${assets[0].path}","bookInfoBackgroundImgPath":"${assets[2].path}","panelBackgroundImgPath":"${assets[4].path}","titleFontPath":"${fontFile.path}"}]"""
        val data = layouts("""[{"bgType":2,"bgStr":"private.png","bgTypeNight":1,"bgStrNight":"built-in","bgTypeEInk":0,"bgStrEInk":"#eee","textFont":"${fontFile.path}"}]""",
            """{"bgTypeNight":2,"bgStrNight":"${bg.path}"}""",
            """[{"bgTypeEInk":2,"bgStrEInk":"private.png"}]""",
            """{"bgType":2,"bgStr":"private.png"}""")
        val result = export(root, stage, data, themes, prefs)
        assertTrue(result is ProtectedAppearanceAssets.Result.Complete)
        assertEquals(16, result.manifest.references.size)
        assertEquals(setOf("bg", "font") + bgRoots, result.manifest.references.map { it.reference.root }.toSet())
        assertEquals(setOf("readConfig.json", "shareReadConfig.json", "epubReadConfig.json",
            "epubShareReadConfig.json", "themeConfig.json", "config.xml"),
            result.manifest.references.map { it.reference.owner }.toSet())
        assertEquals(imageA.size.toLong() + font.size, result.manifest.uniqueBytes)
        val blobs = File(content(stage), "blobs")
        assertEquals(setOf(digest(imageA), digest(font)), blobs.list()!!.toSet())
        assertArrayEquals(imageA, File(blobs, digest(imageA)).readBytes())
        assertArrayEquals(font, File(blobs, digest(font)).readBytes())
        val json = File(content(stage), "manifest.json").readText()
        assertFalse(json.contains(root.path))
        assertFalse(json.contains("private.png"))
        assertFalse(json.contains("private.ttf"))
        assertFalse(json.contains("never-serialize-this-value"))
        assertArrayEquals(imageA, bg.readBytes())
        assertArrayEquals(font, fontFile.readBytes())
    }

    @Test fun sameBasenameDifferentActualBytesNotMerged() {
        val root = root()
        val stage = stage()
        val first = asset(root, "backgroundImage", "same.png", imageA)
        val second = asset(root, "backgroundImageNight", "same.png", imageB)
        val result = export(root, stage, prefs = mapOf("backgroundImage" to first.path,
            "backgroundImageNight" to second.path))
        assertTrue(result is ProtectedAppearanceAssets.Result.Complete)
        assertEquals(setOf(digest(imageA), digest(imageB)), result.manifest.references.map { it.sha256 }.toSet())
        assertEquals(imageA.size.toLong() + imageB.size, result.manifest.uniqueBytes)
    }

    @Test fun traversalSymlinkForeignRemoteAndMissingNeverRead() {
        val root = root()
        val stage = stage()
        val outside = temporary.newFolder("outside").resolve("outside.png").apply { writeBytes(imageA) }
        val bg = File(root, "bg").apply { mkdir() }
        Files.createSymbolicLink(File(bg, "link.png").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "backgroundImage").toPath(), outside.parentFile.toPath())
        val result = export(root, stage, layouts("""[
            {"bgType":2,"bgStr":"link.png"},
            {"bgType":2,"bgStr":"../outside/outside.png"},
            {"bgType":2,"bgStr":"https://invalid.example/no-fetch.png"},
            {"bgType":2,"bgStr":"${outside.path}"},
            {"bgType":2,"bgStr":"missing.png"},
            {"textFont":"@font:possibly elsewhere"}
            ]"""), prefs = mapOf("backgroundImage" to File(root, "backgroundImage/outside.png").path))
        assertTrue(result is ProtectedAppearanceAssets.Result.Partial)
        assertTrue(result.manifest.references.isEmpty())
        assertEquals(7, result.manifest.pending.size)
        assertEquals(1, result.manifest.pending.count { it.reason == ProtectedAppearanceAssets.Reason.MISSING })
        assertEquals(0, File(content(stage), "blobs").list()!!.size)
        assertArrayEquals(imageA, outside.readBytes())
    }

    @Test fun unsupportedTypeAndFakeImageNotExported() {
        val root = root()
        val stage = stage()
        asset(root, "bg", "broken.png", ByteArray(32) { 11 })
        asset(root, "bg", "font.png", font)
        val wrongExtension = asset(root, "font", "picture.ttf", imageA)
        val result = export(root, stage, layouts("""[{"bgType":2,"bgStr":"broken.png"},
            {"bgType":2,"bgStr":"font.png"},{"textFont":"${wrongExtension.path}"}]"""))
        assertTrue(result is ProtectedAppearanceAssets.Result.Partial)
        assertTrue(result.manifest.pending.all { it.reason == ProtectedAppearanceAssets.Reason.UNSUPPORTED_FORMAT })
        assertEquals(3, result.manifest.pending.size)
        assertTrue(result.manifest.references.isEmpty())
    }

    @Test fun api24And25ExplicitPendingForActualValidFile() {
        val root = root()
        asset(root, "bg", "valid.png", imageA)
        for (sdk in listOf(24, 25)) {
            val stage = temporary.newFolder("inner$sdk").canonicalFile
            val result = export(root, stage, layouts("""[{"bgType":2,"bgStr":"valid.png"}]"""), sdk = sdk)
            assertTrue(result is ProtectedAppearanceAssets.Result.Partial)
            assertEquals(ProtectedAppearanceAssets.Reason.UNSUPPORTED_PLATFORM, result.manifest.pending.single().reason)
            assertTrue(result.manifest.references.isEmpty())
            assertTrue(File(content(stage), "blobs").list()!!.isEmpty())
        }
    }

    @Test fun changedSourceDuringReadNeverPublishesStaleBytes() {
        val root = root()
        val stage = stage()
        val source = asset(root, "bg", "changing.png", imageA)
        var steps = 0
        val result = export(root, stage, layouts("""[{"bgType":2,"bgStr":"changing.png"}]"""), cancel = {
            if (content(stage).isDirectory && ++steps == 3) source.writeBytes(imageB)
        })
        assertTrue(result is ProtectedAppearanceAssets.Result.Partial)
        assertEquals(ProtectedAppearanceAssets.Reason.CHANGED_SOURCE, result.manifest.pending.single().reason)
        assertTrue(result.manifest.references.isEmpty())
        assertArrayEquals(imageB, source.readBytes())
    }


    @Test fun sameSizeSameMtimeChangeAndOversizeNeverPublish() {
        val root = root()
        val stage = stage()
        val source = asset(root, "bg", "changing.png", imageA)
        val firstMtime = Files.getLastModifiedTime(source.toPath())
        val mutated = imageA.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val oversized = File(root, "bg/oversized.png")
        java.io.RandomAccessFile(oversized, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        var steps = 0
        val result = export(root, stage, layouts("""[{"bgType":2,"bgStr":"changing.png"},
            {"bgType":2,"bgStr":"oversized.png"}]"""), cancel = {
            if (content(stage).isDirectory && ++steps == 3) {
                source.writeBytes(mutated)
                Files.setLastModifiedTime(source.toPath(), firstMtime)
            }
        })
        assertTrue(result is ProtectedAppearanceAssets.Result.Partial)
        assertEquals(setOf(ProtectedAppearanceAssets.Reason.CHANGED_SOURCE,
            ProtectedAppearanceAssets.Reason.UNSUPPORTED_FORMAT), result.manifest.pending.map { it.reason }.toSet())
        assertTrue(result.manifest.references.isEmpty())
        assertArrayEquals(mutated, source.readBytes())
        assertEquals(64L * 1024 * 1024 + 1, oversized.length())
    }

    @Test fun diskLimitAndCancellationCleanOnlyOwnedStagingWithoutTouchingPriorArchive() {
        val root = root()
        val stage = stage()
        val source = asset(root, "bg", "valid.png", imageA)
        val existing = File(stage, "old.zip").apply { writeBytes(byteArrayOf(3, 1, 2)) }
        val mutable = layouts("""[{"bgType":2,"bgStr":"valid.png"}]""")
        val oldHash = digest(existing.readBytes())
        assertThrows(IllegalArgumentException::class.java) { export(root, stage, mutable, max = 1) }
        assertFalse(content(stage).exists())
        assertThrows(IllegalArgumentException::class.java) { export(root, stage, mutable, reserve = Long.MAX_VALUE) }
        assertFalse(content(stage).exists())
        assertThrows(CancellationException::class.java) {
            export(root, stage, mutable, cancel = {
                if (File(content(stage), "blobs").list()?.isNotEmpty() == true) throw CancellationException()
            })
        }
        assertFalse(content(stage).exists())
        assertEquals(oldHash, digest(existing.readBytes()))
        assertArrayEquals(imageA, source.readBytes())
    }

    @Test fun existingStageAndMalformedSnapshotCannotOverwrite() {
        val root = root()
        val stage = stage()
        val ownedByAnother = File(content(stage).apply { mkdir() }, "keep").apply { writeText("original") }
        assertThrows(IllegalStateException::class.java) { export(root, stage) }
        assertEquals("original", ownedByAnother.readText())
        val other = temporary.newFolder("second").canonicalFile
        assertThrows(IllegalArgumentException::class.java) { export(root, other, layouts() - "readConfig.json") }
        assertFalse(content(other).exists())
    }
}
