package io.legado.app.help.config

import android.app.Application
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class MainTopConfigTokensTest {
    @Test fun exactExistingLegacyParserPreservesIndependentWallpaperAndForegroundTokens() {
        val raw = """{"name":"old","isNightMode":true,"style":"regular","tagBarColor":123,
            "tagBarAlpha":36,"tagSelectedColor":456,"tagSelectedAlpha":77,"wallpaperPath":"old.png",
            "wallpaperCropLeft":0.1,"wallpaperCropTop":0.2,"wallpaperCropRight":0.9,"wallpaperCropBottom":0.8,
            "wallpaperAlpha":24,"backgroundColor":789,"cornerScale":1.25,"expandFiltersByDefault":true,
            "hideFilterToggleWhenExpanded":true,"showSearchInDefaultStyle":true,"updatedAt":123,"future":{"keep":null}}"""
        val tokens = TopBarConfig.parsePresentationTokens(raw, expectedNight = true)!!
        assertEquals("regular", tokens.style)
        assertEquals(123, tokens.tagBarColor)
        assertEquals(36, tokens.tagBarAlpha)
        assertEquals(456, tokens.tagSelectedColor)
        assertEquals(77, tokens.tagSelectedAlpha)
        assertEquals("old.png", tokens.wallpaperPath)
        assertEquals(.1f, tokens.wallpaperCropLeft!!, 0f)
        assertEquals(.8f, tokens.wallpaperCropBottom!!, 0f)
        assertEquals(24, tokens.wallpaperAlpha)
        assertEquals(789, tokens.backgroundColor)
        assertEquals(1.25f, tokens.cornerScale!!, 0f)
        assertTrue(tokens.expandFiltersByDefault && tokens.hideFilterToggleWhenExpanded && tokens.showSearchInDefaultStyle)
        assertNull(TopBarConfig.parsePresentationTokens(raw, expectedNight = false))
        assertNull(TopBarConfig.parsePresentationTokens("invalid-json", expectedNight = true))
    }

    @Test fun realLegacyFileParserAndAssetDigestKeepRawPackageBytes() {
        val root = Files.createTempDirectory("main-top-real-legacy").toFile()
        try {
            val dir = File(root, "night/legacy").apply { mkdirs() }
            val cfg = File(dir, "top_bar.json").apply {
                writeText("""{"name":"legacy","isNightMode":true,"style":"default","wallpaperPath":"x.png",
                    "wallpaperAlpha":12,"backgroundColor":123,"tagBarAlpha":98,"tagSelectedAlpha":88,
                    "future":{"unknown":"retain"}}""")
            }
            val wallpaper = File(dir, "x.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val original = cfg.readBytes()
            val selected = MainTopSelection(true, "legacy")
            val result = MainTopPackageFiles.read(root, selected,
                parse = { TopBarConfig.parsePresentationTokens(it, selected.isNight) })
            assertEquals(MainTopPackageSource.LOCAL, result.source)
            assertEquals(12, result.tokens!!.wallpaperAlpha)
            assertEquals(98, result.tokens.tagBarAlpha)
            assertEquals(wallpaper.canonicalPath, (result.wallpaper as MainTopWallpaper.VerifiedLocal).path)
            assertArrayEquals(original, cfg.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
