package io.legado.app.ui.config

import android.app.Application
import io.legado.app.lib.theme.UiDesignPreferences as P
import io.legado.app.lib.theme.UiGlassBlurStrength as Strength
import io.legado.app.lib.theme.UiGlassSurface as Surface
import io.legado.app.lib.theme.UiGlassSurfaceSettings as Value
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class UiGlassSurfacePreferencesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.defaultSharedPreferences

    @Test fun defaultsLegacyFallbackAndCorruptTypes() {
        (P.glassSurfaceKeys + P.GLASS_BLUR + P.READER_GLASS_OPACITY).forEach {
            prefs.edit().remove(it).commit()
        }
        Surface.entries.forEach { assertEquals(Value(Strength.LOW, 39), P.readGlassSurface(context, it)) }
        assertTrue(P.isReaderGlassLinked(context))
        P.writeGlassBlur(context, Strength.HIGH)
        P.writeReaderGlassOpacity(context, 65)
        assertEquals(Value(Strength.HIGH, 65), P.readGlassSurface(context, Surface.READER_TOP))
        assertEquals(Value(Strength.HIGH, 39), P.readGlassSurface(context, Surface.MAIN_NAV))
        prefs.edit().putInt(P.surfaceStrengthKey(Surface.READER_TOP), 23)
            .putString(P.surfaceOpacityKey(Surface.READER_TOP), "broken")
            .putInt(P.READER_GLASS_LINKED, 4).commit()
        assertTrue(P.isReaderGlassLinked(context))
        assertEquals(Value(Strength.HIGH, 65), P.readGlassSurface(context, Surface.READER_BOTTOM))
    }

    @Test fun readerLinkPreservesVisibleValuesAndIndependentWrites() {
        val top = Surface.READER_TOP
        val bottom = Surface.READER_BOTTOM
        val a = Value(Strength.LOW, 31)
        val b = Value(Strength.HIGH, 55)
        P.setReaderGlassLinked(context, true)
        P.writeGlassSurface(context, bottom, a)
        assertEquals(a, P.readGlassSurface(context, top))
        assertEquals(a, P.readGlassSurface(context, bottom))
        P.setReaderGlassLinked(context, false)
        assertEquals(a, P.readGlassSurface(context, bottom))
        P.writeGlassSurface(context, bottom, b)
        assertEquals(a, P.readGlassSurface(context, top))
        assertEquals(b, P.readGlassSurface(context, bottom))
        P.setReaderGlassLinked(context, true)
        assertEquals(a, P.readGlassSurface(context, bottom))
        P.setReaderGlassLinked(context, false)
        assertEquals(a, P.readGlassSurface(context, bottom))
    }

    @Test fun differentSurfacesResetDoNotChangeExistingPreferences() {
        P.writeGlassBlur(context, Strength.MEDIUM)
        P.writeReaderGlassOpacity(context, 72)
        val original = P.read(context)
        val dock = Surface.PLAYER_DOCK
        val sheet = Surface.PLAYER_SHEET
        val nav = Surface.MAIN_NAV
        P.writeGlassSurface(context, dock, Value(Strength.OFF, 0))
        P.writeGlassSurface(context, sheet, Value(Strength.HIGH, 101))
        P.writeGlassSurface(context, nav, Value(Strength.LOW, 24))
        assertEquals(Value(Strength.OFF, 0), P.readGlassSurface(context, dock))
        assertEquals(Value(Strength.HIGH, 100), P.readGlassSurface(context, sheet))
        assertEquals(Value(Strength.LOW, 24), P.readGlassSurface(context, nav))
        P.resetGlassSurface(context, dock)
        assertEquals(Value(Strength.MEDIUM, 39), P.readGlassSurface(context, dock))
        assertEquals(Value(Strength.HIGH, 100), P.readGlassSurface(context, sheet))
        assertEquals(Strength.MEDIUM, P.readGlassBlur(context))
        assertEquals(72, P.readReaderGlassOpacity(context))
        assertEquals(original, P.read(context))
        assertTrue(P.glassSurfaceKeys.none { it in P.keys })
    }

    @Test fun mainTopIndependentCompatibilityAndExplicitReset() {
        val surface = Surface.MAIN_TOP
        P.resetGlassSurface(context, surface)
        P.writeGlassBlur(context, Strength.HIGH)
        P.writeGlassSurface(context, Surface.MAIN_NAV, Value(Strength.MEDIUM, 67))
        P.writeGlassSurface(context, Surface.READER_TOP, Value(Strength.HIGH, 91))
        val legacy = P.readMainTopGlassProfile(context, customPackageSelected = true)
        val builtin = P.readMainTopGlassProfile(context, customPackageSelected = false)
        assertEquals(Value(Strength.OFF, 39), legacy.settings)
        assertTrue(legacy.legacyPackageCompatibility)
        assertFalse(legacy.explicit)
        assertEquals(Value(Strength.LOW, 39), builtin.settings)
        assertFalse(builtin.explicit)
        assertFalse(prefs.contains(P.surfaceStrengthKey(surface)))
        assertFalse(prefs.contains(P.surfaceOpacityKey(surface)))
        P.writeGlassSurface(context, surface, Value(Strength.HIGH, 22))
        val explicit = P.readMainTopGlassProfile(context, customPackageSelected = true)
        assertTrue(explicit.explicit)
        assertFalse(explicit.legacyPackageCompatibility)
        assertEquals(Value(Strength.HIGH, 22), explicit.settings)
        assertEquals(Value(Strength.MEDIUM, 67), P.readGlassSurface(context, Surface.MAIN_NAV))
        P.setReaderGlassLinked(context, false)
        P.writeGlassSurface(context, Surface.READER_BOTTOM, Value(Strength.OFF, 0))
        assertEquals(Value(Strength.HIGH, 22), P.readMainTopGlassProfile(context, true).settings)
        P.resetGlassSurface(context, surface)
        assertEquals(legacy, P.readMainTopGlassProfile(context, true))
        assertEquals(builtin, P.readMainTopGlassProfile(context, false))
        assertFalse(prefs.contains(P.surfaceStrengthKey(surface)))
        assertFalse(prefs.contains(P.surfaceOpacityKey(surface)))
    }
}
