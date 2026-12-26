package io.legado.app.ui.config

import android.app.Application
import io.legado.app.base.AppContextWrapper
import io.legado.app.utils.spToPx
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import splitties.init.injectAsAppCtx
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
            0xff336699.toInt(), "NEUTRAL", false, uiFontScale = 9)
        UiDesignPreferences.write(context, selected)
        val exported = prefs.all.filterKeys { it in UiDesignPreferences.keys }
        assertEquals(UiDesignPreferences.keys, exported.keys)
        assertTrue(exported[UiDesignPreferences.ENGINE] is String)
        assertTrue(exported[UiDesignPreferences.COLOR_MODE] is String)
        assertTrue(exported[UiDesignPreferences.SEED_ARGB] is Int)
        assertTrue(exported[UiDesignPreferences.PALETTE_STYLE] is String)
        assertTrue(exported[UiDesignPreferences.GLASS] is Boolean)
        assertTrue(exported[UiDesignPreferences.FONT_SCALE] is Int)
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

    @Test fun independentGlassStrengthWithLegacyDefaultAndTypedRestore() {
        val old = prefs.all
        try {
            prefs.edit().remove(UiDesignPreferences.GLASS_BLUR).commit()
            assertEquals(UiGlassBlurStrength.MEDIUM, UiDesignPreferences.readGlassBlur(context))
            val appearance = UiDesignSettings(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,
                colorMode=UiDesignColorMode.SEED, glass=true, uiFontScale=11)
            UiDesignPreferences.write(context,appearance)
            for (strength in UiGlassBlurStrength.entries) {
                UiDesignPreferences.writeGlassBlur(context,strength)
                assertEquals(strength,UiDesignPreferences.readGlassBlur(context))
                assertEquals(appearance,UiDesignPreferences.read(context))
                assertEquals(strength.name,prefs.getString(UiDesignPreferences.GLASS_BLUR,null))
            }
            UiDesignPreferences.writeGlassBlur(context,UiGlassBlurStrength.HIGH)
            UiDesignPreferences.write(context,appearance.copy(glass=false))
            assertEquals(UiGlassBlurStrength.HIGH,UiDesignPreferences.readGlassBlur(context))
            UiDesignPreferences.write(context,appearance)
            assertEquals(UiGlassBlurStrength.HIGH,UiDesignPreferences.readGlassBlur(context))
            val exported=prefs.getString(UiDesignPreferences.GLASS_BLUR,null)
            prefs.edit().remove(UiDesignPreferences.GLASS_BLUR).commit()
            assertEquals(UiGlassBlurStrength.MEDIUM,UiDesignPreferences.readGlassBlur(context))
            prefs.edit().putString(UiDesignPreferences.GLASS_BLUR,exported).commit()
            assertEquals(UiGlassBlurStrength.HIGH,UiDesignPreferences.readGlassBlur(context))
            prefs.edit().putString(UiDesignPreferences.GLASS_BLUR,"unknown").commit()
            assertEquals(UiGlassBlurStrength.MEDIUM,UiDesignPreferences.readGlassBlur(context))
        } finally {
            prefs.edit().clear().also { editor -> old.forEach { (k,v) -> when(v) {
                is Int -> editor.putInt(k,v); is Boolean -> editor.putBoolean(k,v)
                is String -> editor.putString(k,v); is Long -> editor.putLong(k,v)
                is Float -> editor.putFloat(k,v)
                is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(k,v as Set<String>)
                else -> Unit
            } } }.commit()
        }
    }

    @Test fun readerOpacityIsIndependentTypedAndLegacyAbsent() {
        val key = UiDesignPreferences.READER_GLASS_OPACITY
        UiDesignPreferences.resetReaderGlassOpacity(context)
        assertNull(UiDesignPreferences.readReaderGlassOpacity(context))
        assertFalse(prefs.contains(key))
        assertFalse(key in UiDesignPreferences.keys)
        val settings = UiDesignPreferences.read(context)
        UiDesignPreferences.writeGlassBlur(context, UiGlassBlurStrength.HIGH)
        for (opacity in listOf(0, 50, 99, 100)) {
            UiDesignPreferences.writeReaderGlassOpacity(context, opacity)
            assertEquals(opacity, UiDesignPreferences.readReaderGlassOpacity(context))
            assertEquals(opacity, prefs.all[key])
            assertEquals(settings, UiDesignPreferences.read(context))
            assertEquals(UiGlassBlurStrength.HIGH, UiDesignPreferences.readGlassBlur(context))
        }
        UiDesignPreferences.writeReaderGlassOpacity(context, -1)
        assertEquals(0, UiDesignPreferences.readReaderGlassOpacity(context))
        UiDesignPreferences.writeReaderGlassOpacity(context, 101)
        assertEquals(100, UiDesignPreferences.readReaderGlassOpacity(context))
        prefs.edit().putString(key, "50").commit()
        assertNull(UiDesignPreferences.readReaderGlassOpacity(context))
        prefs.edit().putInt(key, 101).commit()
        assertNull(UiDesignPreferences.readReaderGlassOpacity(context))
        UiDesignPreferences.writeReaderGlassOpacity(context, 73)
        UiDesignPreferences.write(context, settings.copy(glass = false))
        assertEquals(73, UiDesignPreferences.readReaderGlassOpacity(context))
        UiDesignPreferences.resetReaderGlassOpacity(context)
        assertNull(UiDesignPreferences.readReaderGlassOpacity(context))
        assertFalse(prefs.contains(key))
        UiDesignPreferences.write(context, settings)
    }

    @Test @Config(sdk=[35], application=Application::class, manifest=Config.NONE)
    fun offAlsoDisablesLegacyViewGlassWithoutChangingDesign() {
        context.injectAsAppCtx()
        val original=UiDesignPreferences.read(context)
        val strength=UiDesignPreferences.readGlassBlur(context)
        val ink=io.legado.app.help.config.AppConfig.isEInkMode
        try {
            io.legado.app.help.config.AppConfig.isEInkMode=false
            UiDesignPreferences.write(context,original.copy(glass=true))
            UiDesignPreferences.writeGlassBlur(context,UiGlassBlurStrength.OFF)
            assertFalse(io.legado.app.lib.theme.UiGlassPolicy.allowed(context))
            UiDesignPreferences.writeGlassBlur(context,UiGlassBlurStrength.LOW)
            val lowRam=context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice ?: true
            assertEquals(!lowRam,io.legado.app.lib.theme.UiGlassPolicy.allowed(context))
            io.legado.app.help.config.AppConfig.isEInkMode=true
            assertFalse(io.legado.app.lib.theme.UiGlassPolicy.allowed(context))
            assertEquals(UiGlassBlurStrength.LOW,UiDesignPreferences.readGlassBlur(context))
        } finally {
            io.legado.app.help.config.AppConfig.isEInkMode=ink
            UiDesignPreferences.write(context,original)
            UiDesignPreferences.writeGlassBlur(context,strength)
        }
    }

    @Test fun globalUiSizePreservesThemeDefaultsAndIndependentReaderPixels() {
        prefs.edit().putString(PreferKey.themeMode, "1").putInt(PreferKey.fontScale, 12)
            .putInt(PreferKey.fontScaleN, 14).remove(UiDesignPreferences.FONT_SCALE).commit()
        val beforeReaderPixels = 18f.spToPx()
        // Migration: old theme packages keep their previous size until user overrides.
        assertEquals(0, UiDesignPreferences.read(context).uiFontScale)
        assertEquals(1.2f, AppContextWrapper.getFontScale(context), .001f)
        UiDesignPreferences.write(context, UiDesignPreferences.read(context).copy(uiFontScale = 9))
        assertEquals(.9f, AppContextWrapper.getFontScale(context), .001f)
        prefs.edit().putString(PreferKey.themeMode, "2").commit()
        assertEquals(.9f, AppContextWrapper.getFontScale(context), .001f)
        assertEquals(12, prefs.getInt(PreferKey.fontScale, 0))
        assertEquals(14, prefs.getInt(PreferKey.fontScaleN, 0))
        assertEquals(1.4f, AppContextWrapper.resolveUiFontScale(0, 14, 1.25f), .001f)
        assertEquals(1.25f, AppContextWrapper.resolveUiFontScale(-1, 14, 1.25f), .001f)
        assertEquals(1.25f, AppContextWrapper.resolveUiFontScale(0, 0, 1.25f), .001f)
        val wrapped = AppContextWrapper.wrap(context)
        assertEquals(.9f, wrapped.resources.configuration.fontScale, .001f)
        assertEquals(beforeReaderPixels, 18f.spToPx(), .001f)
        UiDesignPreferences.write(context, UiDesignPreferences.read(context).copy(uiFontScale = 0))
        assertEquals(1.4f, AppContextWrapper.getFontScale(context), .001f)
        assertEquals(0, UiDesignPreferences.normalizedFontScale(100))
    }
}
