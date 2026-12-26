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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class BackupConfigReadonlyTest{
    @Test fun scopedGlassFollowsThemeIgnoreAndPrivateTypedRestore() {
        val app = RuntimeEnvironment.getApplication(); app.injectAsAppCtx()
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.glassSurfaceKeys
        val old = prefs.all.filterKeys { it in keys }
        val oldIgnore = BackupConfig.ignoreConfig["themeConfig"]
        val top = io.legado.app.lib.theme.UiGlassSurface.READER_TOP
        val bottom = io.legado.app.lib.theme.UiGlassSurface.READER_BOTTOM
        val a = io.legado.app.lib.theme.UiGlassSurfaceSettings(io.legado.app.lib.theme.UiGlassBlurStrength.LOW, 39)
        val b = io.legado.app.lib.theme.UiGlassSurfaceSettings(io.legado.app.lib.theme.UiGlassBlurStrength.HIGH, 71)
        try {
            prefs.edit().also { editor -> keys.forEach { editor.remove(it) } }.commit()
            UiDesignPreferences.setReaderGlassLinked(app, false)
            UiDesignPreferences.writeGlassSurface(app, top, a)
            UiDesignPreferences.writeGlassSurface(app, bottom, b)
            BackupConfig.ignoreConfig["themeConfig"] = false
            val typed = prefs.all.filterKeys { it in keys && BackupConfig.keyIsNotIgnore(it) }
            assertEquals(false, typed[UiDesignPreferences.READER_GLASS_LINKED])
            assertEquals("HIGH", typed[UiDesignPreferences.surfaceStrengthKey(bottom)])
            assertEquals(71, typed[UiDesignPreferences.surfaceOpacityKey(bottom)])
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
        } finally {
            if (oldIgnore == null) BackupConfig.ignoreConfig.remove("themeConfig")
            else BackupConfig.ignoreConfig["themeConfig"] = oldIgnore
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                old.forEach { (key, value) -> Restore.putPreferenceValue(editor, key, value) }
            }.commit()
        }
    }

    @Test fun missingIgnoreFileIsNotCreatedByReadAndExplicitSaveStillWrites(){
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        val file=File(app.filesDir,"restoreIgnore.json")
        assertFalse(file.exists())
        assertFalse(BackupConfig.ignoreSourceRuntime)
        assertFalse(file.exists())
        BackupConfig.ignoreConfig["sourceRuntime"]=true
        assertTrue(BackupConfig.ignoreSourceRuntime)
        BackupConfig.saveIgnoreConfig()
        assertTrue(file.isFile);assertTrue(org.json.JSONObject(file.readText()).getBoolean("sourceRuntime"))
        BackupConfig.ignoreConfig["sourceRuntime"]=false
        BackupConfig.saveIgnoreConfig()
        assertFalse(org.json.JSONObject(file.readText()).getBoolean("sourceRuntime"))
    }
}
