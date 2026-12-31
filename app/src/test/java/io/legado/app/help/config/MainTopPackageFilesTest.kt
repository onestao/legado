package io.legado.app.help.config

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class MainTopPackageFilesTest {
    private fun tokens(reference: String?) = MainTopTokens(
        "old", "regular", 0x123456, 37, 0x234567, 81,
        reference, .1f, .2f, .9f, .8f, 19, 0x345678, 1.2f, true, false, true, 5L
    )

    @Test fun ownedLocalIdentityChangesAtSamePathAndOriginalBytesRemainUntouched() {
        val root = Files.createTempDirectory("main-top-owned").toFile()
        try {
            val dir = File(root, "day/legacy").apply { mkdirs() }
            val config = File(dir, "top_bar.json").apply { writeText("{\"future\":1}") }
            val wallpaper = File(dir, "bg.png").apply { writeText("a") }
            val raw = config.readBytes()
            val sel = MainTopSelection(false, "legacy")
            val first = MainTopPackageFiles.read(root, sel, parse = { tokens("bg.png") })
            assertEquals(MainTopPackageSource.LOCAL, first.source)
            assertEquals(19, first.tokens!!.wallpaperAlpha)
            assertEquals(.1f, first.tokens.wallpaperCropLeft!!, 0f)
            val before = first.wallpaper as MainTopWallpaper.VerifiedLocal
            val mtime = wallpaper.lastModified()
            wallpaper.writeText("b")
            wallpaper.setLastModified(mtime)
            val second = MainTopPackageFiles.read(root, sel, parse = { tokens("bg.png") })
            val after = second.wallpaper as MainTopWallpaper.VerifiedLocal
            assertEquals(before.path, after.path)
            assertEquals(before.byteCount, after.byteCount)
            assertNotEquals(before.sha256, after.sha256)
            assertArrayEquals(raw, config.readBytes())
            assertEquals(first.packageRevision, second.packageRevision)
            config.writeText("{\"future\":2}")
            assertNotEquals(first.packageRevision, MainTopPackageFiles.read(root, sel, parse = { tokens("bg.png") }).packageRevision)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun missingWrongSlotAndUnownedAssetAreDeferredWithoutDirectoryWrites() {
        val root = Files.createTempDirectory("main-top-deferred").toFile()
        try {
            val day = File(root, "day/old").apply { mkdirs() }
            File(day, "top_bar.json").writeText("{}")
            val outside = File(root, "not-owned.png").apply { writeText("x") }
            val escaped = MainTopPackageFiles.read(root, MainTopSelection(false, "old"),
                parse = { tokens(outside.absolutePath) })
            assertEquals(MainTopPackageSource.LOCAL, escaped.source)
            assertEquals(MainTopWallpaper.Deferred(outside.absolutePath), escaped.wallpaper)
            val wrongSlot = MainTopPackageFiles.read(root, MainTopSelection(true, "old"), parse = { tokens(null) })
            assertEquals(MainTopPackageSource.DEFERRED, wrongSlot.source)
            assertFalse(File(root, "night").exists())
            assertEquals(MainTopPackageSource.DEFERRED,
                MainTopPackageFiles.read(root, MainTopSelection(false, "../old"), parse = { tokens(null) }).source)
            assertEquals("x", outside.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun oldRequestCannotPublishAfterSameSelectionReturns() {
        val gate = MainTopRequestGate()
        val a = MainTopSelection(false, "same")
        val b = MainTopSelection(true, "same")
        val old = gate.begin(a)
        val night = gate.begin(b)
        val current = gate.begin(a)
        assertFalse(gate.isCurrent(old, a))
        assertFalse(gate.isCurrent(night, b))
        assertTrue(gate.isCurrent(current, a))
        assertFalse(gate.isCurrent(current, b))
        gate.invalidate()
        assertFalse(gate.isCurrent(current, a))
    }

    @Test fun cancellationAndConfigRewriteCannotPublishMixedAssetSnapshot() {
        val root = Files.createTempDirectory("main-top-changed").toFile()
        try {
            val day = File(root, "day/old").apply { mkdirs() }
            val config = File(day, "top_bar.json").apply { writeText("{}") }
            val selection = MainTopSelection(false, "old")
            val changed = MainTopPackageFiles.read(root, selection, parse = {
                config.writeText("{\"new\":1}")
                tokens(null)
            })
            assertEquals(MainTopPackageSource.DEFERRED, changed.source)
            val cancelled = java.util.concurrent.CancellationException("cancel")
            try {
                MainTopPackageFiles.read(root, selection, parse = { tokens(null) }, checkCancelled = { throw cancelled })
                fail("Expected real cancellation propagation")
            } catch (actual: java.util.concurrent.CancellationException) {
                assertSame(cancelled, actual)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
