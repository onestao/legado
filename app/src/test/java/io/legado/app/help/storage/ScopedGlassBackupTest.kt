package io.legado.app.help.storage
import android.app.Application
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class ScopedGlassBackupTest {
    @Test fun scopedGlassFollowsThemeIgnoreAndPrivateTypedRestore() {
        val app = RuntimeEnvironment.getApplication(); app.injectAsAppCtx()
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.glassSurfaceKeys
        val old = prefs.all.filterKeys { it in keys }
        val oldIgnore = BackupConfig.ignoreConfig["themeConfig"]
        val top = io.legado.app.lib.theme.UiGlassSurface.READER_TOP
        val bottom = io.legado.app.lib.theme.UiGlassSurface.READER_BOTTOM
        val mainTop = io.legado.app.lib.theme.UiGlassSurface.MAIN_TOP
        val a = io.legado.app.lib.theme.UiGlassSurfaceSettings(io.legado.app.lib.theme.UiGlassBlurStrength.LOW, 39)
        val b = io.legado.app.lib.theme.UiGlassSurfaceSettings(io.legado.app.lib.theme.UiGlassBlurStrength.HIGH, 71)
        try {
            prefs.edit().also { editor -> keys.forEach { editor.remove(it) } }.commit()
            UiDesignPreferences.setReaderGlassLinked(app, false)
            UiDesignPreferences.writeGlassSurface(app, top, a)
            UiDesignPreferences.writeGlassSurface(app, bottom, b)
            BackupConfig.ignoreConfig["themeConfig"] = false
            val mainTopKeys = setOf(UiDesignPreferences.surfaceStrengthKey(mainTop), UiDesignPreferences.surfaceOpacityKey(mainTop))
            val oldTyped = prefs.all.filterKeys { it in keys && BackupConfig.keyIsNotIgnore(it) }
            assertTrue(oldTyped.keys.none { it in mainTopKeys })
            // Old archive has neither new key; restore on a cleared target must not invent an explicit top setting.
            prefs.edit().also { editor -> keys.forEach { editor.remove(it) } }.commit()
            prefs.edit().also { editor -> oldTyped.forEach { (key, value) ->
                Restore.putPreferenceValue(editor, key, value)
            } }.commit()
            assertEquals(a, UiDesignPreferences.readGlassSurface(app, top))
            assertEquals(b, UiDesignPreferences.readGlassSurface(app, bottom))
            assertFalse(UiDesignPreferences.readMainTopGlassProfile(app, true).explicit)
            assertTrue(mainTopKeys.none(prefs::contains))
            UiDesignPreferences.writeGlassSurface(app, mainTop, b)
            val typed = prefs.all.filterKeys { it in keys && BackupConfig.keyIsNotIgnore(it) }
            assertEquals(false, typed[UiDesignPreferences.READER_GLASS_LINKED])
            assertEquals("HIGH", typed[UiDesignPreferences.surfaceStrengthKey(bottom)])
            assertEquals(71, typed[UiDesignPreferences.surfaceOpacityKey(bottom)])
            assertEquals("HIGH", typed[UiDesignPreferences.surfaceStrengthKey(mainTop)])
            assertEquals(71, typed[UiDesignPreferences.surfaceOpacityKey(mainTop)])
            assertTrue(BasicBackupProjection.project(typed).keys.none { it in keys })
            BackupConfig.ignoreConfig["themeConfig"] = true
            assertTrue(keys.none { BackupConfig.keyIsNotIgnore(it) })
            BackupConfig.ignoreConfig["themeConfig"] = false
            prefs.edit().also { editor -> keys.forEach { editor.remove(it) } }.commit()
            prefs.edit().also { editor -> typed.forEach { (key, value) ->
                Restore.putPreferenceValue(editor, key, value)
            } }.commit()
            assertFalse(UiDesignPreferences.isReaderGlassLinked(app))
            assertEquals(a, UiDesignPreferences.readGlassSurface(app, top))
            assertEquals(b, UiDesignPreferences.readGlassSurface(app, bottom))
            assertEquals(b, UiDesignPreferences.readMainTopGlassProfile(app, true).settings)
            assertTrue(UiDesignPreferences.readMainTopGlassProfile(app, true).explicit)
        } finally {
            if (oldIgnore == null) BackupConfig.ignoreConfig.remove("themeConfig")
            else BackupConfig.ignoreConfig["themeConfig"] = oldIgnore
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                old.forEach { (key, value) -> Restore.putPreferenceValue(editor, key, value) }
            }.commit()
        }
    }
}
