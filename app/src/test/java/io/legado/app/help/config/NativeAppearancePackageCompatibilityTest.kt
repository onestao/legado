package io.legado.app.help.config

import android.app.Application
import android.graphics.Bitmap
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.ThemeRuntimeKeys
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Literal pre-redesign theme.json fixtures, actual existing local importer/apply/exporter.
 * No accounts, cloud, user files or downloads. Test fixture package names are unique. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAppearancePackageCompatibilityTest {
    @Test fun legacyDayAndNightPackagesKeepOriginalFieldsAssetsAndIndependentReaderGlass() = runBlocking {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val prefs = app.defaultSharedPreferences
        val saved = prefs.all
        val fixture = File(app.cacheDir, "appearance-compat-old").apply { mkdirs() }
        val png = ByteArrayOutputStream().use { bytes ->
            val image = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(0xff536c91.toInt())
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            } finally { image.recycle() }
        }
        // A real bundled, non-user font asset makes the old relative font paths testable.
        val font = app.assets.open("font/number.ttf").use { it.readBytes() }
        assertTrue(font.isNotEmpty())
        fun literalPackage(night: Boolean, rich: Boolean): File {
            // Intentionally not generated from the current Kotlin DTO: an omitted field
            // remains absent, the original package shape and values are the fixture contract.
            val richFields = if (rich) """
                ,"backgroundImgPath":"wall.png","backgroundImgCrop":"center",
                "bookInfoBackgroundImgPath":"wall.png","panelBackgroundImgPath":"wall.png",
                "panelBackgroundScaleType":"fit","panelBorderColor":"#445566","panelBorderAlpha":61,
                "uiCornerScale":1.25,"uiLayoutAlpha":76,"dialogAlpha":82,
                "cardColor":"#FFFAEE","mutedColor":"#ECE1D4","searchFieldBackgroundColor":"#E3D5C4",
                "tabBackgroundColor":"#F1EEE5","shelfColor":"#E0D4C2","cardShadow":0,
                "cardBackgroundBlur":3.5,"uiCornerSearchFollow":true,"uiCornerReplyFollow":false,
                "fontScale":12,"uiFontColor":"#202020","titleFontColor":"#101010",
                "uiFontPath":"font.ttf","titleFontPath":"font.ttf"
            """.trimIndent() else ""
            val json = """{"name":"appearance-compat-fixture","dirName":"appearance-compat-fixture","isNightTheme":$night,
                "updatedAt":123456,"config":{"themeName":"appearance-compat-fixture","isNightTheme":$night,
                "primaryColor":"#123456","accentColor":"#456789","backgroundColor":"#EEEEEE",
                "bottomBackground":"#DDDDDD","transparentNavBar":true,"backgroundImgBlur":4$richFields}}"""
            return File(fixture, if (night) "old-night.zip" else "old-day.zip").also { out ->
                ZipOutputStream(out.outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("theme.json")); zip.write(json.toByteArray()); zip.closeEntry()
                    if (rich) {
                        zip.putNextEntry(ZipEntry("wall.png")); zip.write(png); zip.closeEntry()
                        zip.putNextEntry(ZipEntry("font.ttf")); zip.write(font); zip.closeEntry()
                    }
                }
            }
        }
        var day: ThemePackageManager.Entry? = null
        var night: ThemePackageManager.Entry? = null
        var exported: File? = null
        try {
            UiDesignPreferences.writeReaderGlassOpacity(app, 43)
            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
            day = ThemePackageManager.importZip(literalPackage(false, true))
            night = ThemePackageManager.importZip(literalPackage(true, false))
            val originalDay = ThemePackageManager.getConfig(checkNotNull(day))
            val originalNight = ThemePackageManager.getConfig(checkNotNull(night))
            assertEquals("appearance-compat-fixture", originalDay.themeName)
            assertFalse(originalDay.isNightTheme)
            assertTrue(originalNight.isNightTheme)
            assertEquals("#123456", originalDay.primaryColor)
            assertEquals("#456789", originalDay.accentColor)
            assertEquals(4, originalDay.backgroundImgBlur)
            assertEquals("center", originalDay.backgroundImgCrop)
            assertEquals("fit", originalDay.panelBackgroundScaleType)
            assertEquals("#445566", originalDay.panelBorderColor)
            assertEquals(61, originalDay.panelBorderAlpha)
            assertEquals(1.25f, checkNotNull(originalDay.uiCornerScale), .0001f)
            assertEquals(76, originalDay.uiLayoutAlpha)
            assertEquals(82, originalDay.dialogAlpha)
            assertEquals("#FFFAEE", originalDay.cardColor)
            assertEquals("#ECE1D4", originalDay.mutedColor)
            assertEquals("#E3D5C4", originalDay.searchFieldBackgroundColor)
            assertEquals("#F1EEE5", originalDay.tabBackgroundColor)
            assertEquals("#E0D4C2", originalDay.shelfColor)
            assertEquals(0, originalDay.cardShadow)
            assertEquals(3.5f, checkNotNull(originalDay.cardBackgroundBlur), .0001f)
            assertEquals(true, originalDay.uiCornerSearchFollow)
            assertEquals(false, originalDay.uiCornerReplyFollow)
            assertEquals(12, originalDay.fontScale)
            assertEquals("#202020", originalDay.uiFontColor)
            assertEquals("#101010", originalDay.titleFontColor)
            listOf(originalDay.backgroundImgPath, originalDay.bookInfoBackgroundImgPath,
                originalDay.panelBackgroundImgPath).forEach { path ->
                assertArrayEquals(png, File(checkNotNull(path)).readBytes())
            }
            listOf(originalDay.uiFontPath, originalDay.titleFontPath).forEach { path ->
                assertArrayEquals(font, File(checkNotNull(path)).readBytes())
            }
            assertNull(originalNight.backgroundImgPath)
            assertNull(originalNight.dialogAlpha)
            assertNull(originalNight.fontScale)
            assertNull(originalNight.cardShadow)
            assertNull(originalNight.uiCornerReplyFollow)
            // An explicit legacy false must override the stored true value;
            // an omitted night preference should leave its stored true intact.
            assertTrue(prefs.edit()
                .putBoolean(ThemeRuntimeKeys.uiCornerReplyFollow(false), true)
                .putBoolean(ThemeRuntimeKeys.uiCornerReplyFollow(true), true)
                .putInt(ThemeRuntimeKeys.themeCardShadow(false), 7)
                .commit())
            ThemePackageManager.apply(app, checkNotNull(day), switchNightMode = false, notify = false)
            ThemePackageManager.apply(app, checkNotNull(night), switchNightMode = false, notify = false)
            assertEquals(0xff123456.toInt(), prefs.getInt(PreferKey.cPrimary, 0))
            assertEquals(0xff123456.toInt(), prefs.getInt(PreferKey.cNPrimary, 0))
            assertEquals(82, prefs.getInt(PreferKey.dialogAlpha, -1))
            assertEquals(43, UiDesignPreferences.readReaderGlassOpacity(app))
            assertEquals(UiGlassBlurStrength.HIGH, UiDesignPreferences.readGlassBlur(app))
            assertFalse(prefs.getBoolean(ThemeRuntimeKeys.uiCornerReplyFollow(false), true))
            assertTrue(prefs.getBoolean(ThemeRuntimeKeys.uiCornerReplyFollow(true), false))
            assertEquals(0, prefs.getInt(ThemeRuntimeKeys.themeCardShadow(false), -1))
            assertFalse(prefs.contains(ThemeRuntimeKeys.themeCardShadow(true)))
            // Reload from local package storage via the actual restore route.
            // This is not an independent Android process restart.
            val keys = listOf(PreferKey.cPrimary, PreferKey.cNPrimary,
                ThemeRuntimeKeys.uiCornerReplyFollow(false), ThemeRuntimeKeys.uiCornerReplyFollow(true),
                ThemeRuntimeKeys.themeCardShadow(false), ThemeRuntimeKeys.themeCardShadow(true),
                ThemeRuntimeKeys.dialogAlpha(false), ThemeRuntimeKeys.dialogAlpha(true))
            val applied = prefs.all.filterKeys { it in keys }
            assertTrue(ThemePackageManager.restoreAppliedThemes(app, allowRemote = false))
            assertEquals(applied, prefs.all.filterKeys { it in keys })
            assertEquals(43, UiDesignPreferences.readReaderGlassOpacity(app))
            assertEquals(UiGlassBlurStrength.HIGH, UiDesignPreferences.readGlassBlur(app))

            exported = ThemePackageManager.exportZip(checkNotNull(day))
            assertTrue(checkNotNull(exported).isFile)
            day = ThemePackageManager.importZip(checkNotNull(exported))
            val reimported = ThemePackageManager.getConfig(checkNotNull(day))
            fun noPaths(value: ThemeConfig.Config) = value.copy(backgroundImgPath = null,
                bookInfoBackgroundImgPath = null, panelBackgroundImgPath = null, uiFontPath = null, titleFontPath = null)
            assertEquals(noPaths(originalDay), noPaths(reimported))
            assertArrayEquals(png, File(checkNotNull(reimported.backgroundImgPath)).readBytes())
            assertArrayEquals(font, File(checkNotNull(reimported.uiFontPath)).readBytes())
            assertEquals(originalNight, ThemePackageManager.getConfig(checkNotNull(night)))
            assertEquals(43, UiDesignPreferences.readReaderGlassOpacity(app))
        } finally {
            // Restore isolated preference fixture first, then remove only the two packages we created.
            prefs.edit().clear().also { edit -> saved.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            } } }.commit()
            day?.let { ThemePackageManager.deleteLocal(it) }
            night?.let { ThemePackageManager.deleteLocal(it) }
            exported?.delete()
            fixture.deleteRecursively()
        }
        Unit
    }

    @Test fun legacyRedGzipStillMapsBothThemesAndEncryptedPrivateFormatStaysRejected() = runBlocking {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val folder = File(app.cacheDir, "red-appearance-compat").apply { mkdirs() }
        val gzip = File(folder, "legacy-theme.gz")
        val encryptedUnsupported = File(folder, "red10-private.red")
        val json = """{"version":1,"type":"theme","data":[{"name":"red-appearance-compat-fixture",
            "light":{"primaryColor":"#123456","backgroundColor":"#EEEEEE","cardColor":"#FFFFFF","cardBackgroundBlur":4.5},
            "dark":{"primaryColor":"#ABCDEF","backgroundColor":"#171717","cardColor":"#222222","cardShadow":3}}]}"""
        GZIPOutputStream(gzip.outputStream()).use { it.write(json.toByteArray()) }
        encryptedUnsupported.writeBytes(byteArrayOf(0x52, 0x45, 0x44, 0x10, 0, 0))
        var imported = emptyList<ThemePackageManager.Entry>()
        try {
            imported = ThemePackageManager.importPackage(gzip)
            assertEquals(2, imported.size)
            val day = ThemePackageManager.getConfig(imported.single { !it.packageInfo.isNightTheme })
            val night = ThemePackageManager.getConfig(imported.single { it.packageInfo.isNightTheme })
            assertEquals("#FF123456", day.primaryColor.uppercase())
            assertEquals("#FFABCDEF", night.primaryColor.uppercase())
            assertEquals(4.5f, checkNotNull(day.cardBackgroundBlur), .001f)
            assertEquals(3, night.cardShadow)
            assertTrue(runCatching { ThemePackageManager.importPackage(encryptedUnsupported) }.exceptionOrNull() is IllegalArgumentException)
        } finally {
            imported.forEach { ThemePackageManager.deleteLocal(it) }
            folder.deleteRecursively()
        }
        Unit
    }
}
