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
class ReaderOpacityBackupTest{
    @Test fun readerOpacityFollowsThemeIgnoreAndTypedPrivatePreferencePath() {
        val app = RuntimeEnvironment.getApplication(); app.injectAsAppCtx()
        val prefs = app.defaultSharedPreferences
        val key = UiDesignPreferences.READER_GLASS_OPACITY
        val oldIgnore = BackupConfig.ignoreConfig["themeConfig"]
        try {
            UiDesignPreferences.writeReaderGlassOpacity(app, 83)
            BackupConfig.ignoreConfig["themeConfig"] = false
            val typed = prefs.all.filterKeys { BackupConfig.keyIsNotIgnore(it) }
            assertEquals(83, typed[key])
            // The public basic compatibility schema must not gain this value.
            assertFalse(key in BasicBackupProjection.project(typed))
            BackupConfig.ignoreConfig["themeConfig"] = true
            assertFalse(BackupConfig.keyIsNotIgnore(key))
            assertFalse(key in prefs.all.filterKeys { BackupConfig.keyIsNotIgnore(it) })
            BackupConfig.ignoreConfig["themeConfig"] = false
            UiDesignPreferences.resetReaderGlassOpacity(app)
            assertNull(UiDesignPreferences.readReaderGlassOpacity(app))
            prefs.edit().also { Restore.putPreferenceValue(it, key, typed[key]) }.commit()
            assertEquals(83, UiDesignPreferences.readReaderGlassOpacity(app))
            assertTrue(prefs.all[key] is Int)
        } finally {
            if (oldIgnore == null) BackupConfig.ignoreConfig.remove("themeConfig")
            else BackupConfig.ignoreConfig["themeConfig"] = oldIgnore
            UiDesignPreferences.resetReaderGlassOpacity(app)
        }
    }

}
