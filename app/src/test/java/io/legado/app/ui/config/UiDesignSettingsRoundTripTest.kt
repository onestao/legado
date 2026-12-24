package io.legado.app.ui.config

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class UiDesignSettingsRoundTripTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.defaultSharedPreferences

    @Test
    fun switchesDoNotAlterExistingAppearanceOrReadingSettings() {
        val original = mapOf(
            PreferKey.cPrimary to 0xff345678.toInt(),
            PreferKey.cNPrimary to 0xff654321.toInt(),
            PreferKey.readStyleSelect to 2,
            PreferKey.uiFontPath to "custom.ttf"
        )
        prefs.edit().putInt(PreferKey.cPrimary, original.getValue(PreferKey.cPrimary) as Int)
            .putInt(PreferKey.cNPrimary, original.getValue(PreferKey.cNPrimary) as Int)
            .putInt(PreferKey.readStyleSelect, 2)
            .putString(PreferKey.uiFontPath, "custom.ttf").commit()
        val config = UiDesignSettings(UiDesignEngine.MATERIAL_EXPRESSIVE, UiDesignColorMode.SEED,
            0xff145678.toInt(), "EXPRESSIVE", false)
        UiDesignPreferences.write(context, config)
        assertEquals(config, UiDesignPreferences.read(context))
        UiDesignPreferences.write(context, config.copy(engine = UiDesignEngine.MIUIX,
            colorMode = UiDesignColorMode.EXISTING))
        assertEquals(config.copy(engine = UiDesignEngine.MIUIX,
            colorMode = UiDesignColorMode.EXISTING), UiDesignPreferences.read(context))
        original.forEach { (key, value) -> assertEquals(value, prefs.all[key]) }
    }

    @Test
    fun typedPreferenceRoundTripMatchesExistingBackupRestoreFormat() {
        val selected = UiDesignSettings(UiDesignEngine.MATERIAL_EXPRESSIVE, UiDesignColorMode.SYSTEM,
            0xff336699.toInt(), "NEUTRAL", false)
        UiDesignPreferences.write(context, selected)
        val exported = prefs.all.filterKeys { it in UiDesignPreferences.keys }
        assertEquals(UiDesignPreferences.keys, exported.keys)
        assertTrue(exported[UiDesignPreferences.ENGINE] is String)
        assertTrue(exported[UiDesignPreferences.COLOR_MODE] is String)
        assertTrue(exported[UiDesignPreferences.SEED_ARGB] is Int)
        assertTrue(exported[UiDesignPreferences.PALETTE_STYLE] is String)
        assertTrue(exported[UiDesignPreferences.GLASS] is Boolean)
        // A new installation (or a backup predating the feature) has safe defaults.
        prefs.edit().also { editor -> UiDesignPreferences.keys.forEach { editor.remove(it) } }.commit()
        assertEquals(UiDesignSettings(), UiDesignPreferences.read(context))
        // Match Restore.restoreConfig: restore only primitive typed preferences.
        prefs.edit().also { editor -> exported.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Boolean -> editor.putBoolean(key, value)
                else -> error("Unsupported preference type: $key")
            }
        } }.commit()
        assertEquals(selected, UiDesignPreferences.read(context))
    }
}
