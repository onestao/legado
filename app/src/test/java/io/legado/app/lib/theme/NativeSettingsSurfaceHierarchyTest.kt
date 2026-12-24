package io.legado.app.lib.theme

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import io.legado.app.base.AppContextWrapper
import io.legado.app.utils.sysConfiguration
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.config.compose.settingContrastRatio
import io.legado.app.ui.widget.compose.AppSettingPalette
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import io.legado.app.ui.widget.compose.ordinarySettingMaterial
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual native theme + shared setting palette, not an invented preview. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeSettingsSurfaceHierarchyTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialRestingSurfaceAndExplicitTransparentChoice() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode, PreferKey.uiLayoutAlpha,
            PreferKey.uiLayoutAlphaN, PreferKey.themeCardColor, PreferKey.themeCardColorN)
        val saved = prefs.all.filterKeys { it in keys }
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val root = FrameLayout(activity)
        val host = ComposeView(activity).apply { id = View.generateViewId() }
        root.addView(host, FrameLayout.LayoutParams(-1, -1)); activity.setContentView(root)
        var palette: AppSettingPalette? = null
        var nativeLow = Color.Unspecified
        try {
            AppConfig.isEInkMode = false
            AppConfig.themeMode = "1"
            prefs.edit().putString(PreferKey.themeMode, "1")
                .putInt(PreferKey.uiLayoutAlpha, 100).putInt(PreferKey.uiLayoutAlphaN, 100).commit()
            val initial = UiDesignSettings(engine = UiDesignEngine.MATERIAL_EXPRESSIVE,
                colorMode = UiDesignColorMode.SEED, glass = true)
            UiDesignPreferences.write(activity, initial)
            host.setContent { LegadoComposeTheme {
                val low = MaterialTheme.colorScheme.surfaceContainerLow
                val shared = rememberAppSettingPalette()
                SideEffect { palette = shared; nativeLow = low }
            } }
            fun settle(): AppSettingPalette {
                repeat(20) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 360, 640)
                }
                return checkNotNull(palette)
            }
            for (engine in UiDesignEngine.entries) for (night in listOf(false, true)) {
                AppConfig.themeMode = if (night) "2" else "1"
                prefs.edit().putString(PreferKey.themeMode, AppConfig.themeMode).commit()
                val design = initial.copy(engine = engine)
                UiDesignPreferences.write(activity, design)
                val rest = settle()
                if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) assertEquals(nativeLow.toArgb(), rest.row)
                assertNull("Opaque normal list must not gain a static glass gradient", rest.materialHighlight)
                assertNotEquals("Pressed/selected state is distinct from rest", rest.row, rest.rowPressed)
                assertTrue(settingContrastRatio(rest.primaryText, Color(rest.row)) >= 4.5f)
                assertTrue(settingContrastRatio(rest.secondaryText, Color(rest.row)) >= 4.5f)
                UiDesignPreferences.write(activity, design.copy(glass = false))
                val disabled = settle()
                assertEquals(rest.row, disabled.row)
                assertEquals(rest.panelRadiusPx, disabled.panelRadiusPx)
                assertNull(disabled.materialHighlight)
            }
            AppConfig.themeMode = "1"
            prefs.edit().putString(PreferKey.themeMode, "1").putInt(PreferKey.uiLayoutAlpha, 80).commit()
            UiDesignPreferences.write(activity, initial)
            val translucent = settle()
            assertNull("An explicitly translucent ordinary row is not synthetic glass", translucent.materialHighlight)
            assertTrue(translucent.row ushr 24 in 204..255)
            UiDesignPreferences.write(activity, initial.copy(glass = false))
            val noGlass = settle()
            assertEquals(translucent.row, noGlass.row)
            assertEquals(translucent.panelRadiusPx, noGlass.panelRadiusPx)
            assertNull(noGlass.materialHighlight)
            // Explicit legacy theme pack card color is preserved at rest.
            val custom = 0xffa8c4d0.toInt()
            prefs.edit().putInt(PreferKey.uiLayoutAlpha, 100)
                .putString(PreferKey.themeCardColor, "#A8C4D0").commit()
            UiDesignPreferences.write(activity, initial.copy(colorMode = UiDesignColorMode.EXISTING))
            assertEquals(custom, settle().row)
            println("Actual M3 rest/pressed/transparent = ${nativeLow.toArgb()} / ${noGlass.rowPressed} / ${translucent.row}")
        } finally {
            host.disposeComposition()
            owner.pause().stop().destroy()
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is String -> edit.putString(key, value)
                    is Int -> edit.putInt(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    else -> Unit
                } }
            }.commit()
        }
    }

    @Test fun ordinaryAlphaPreservesKnownBackdropAndRaisesOnlyForContrast() {
        val chosen = Color(0xffb0a1c0).copy(alpha = .2f)
        val fixed = ordinarySettingMaterial(chosen, Color.White, false)
        assertEquals(chosen.alpha, fixed.color.alpha, .005f)
        val variable = ordinarySettingMaterial(chosen, Color.White, true)
        assertTrue(variable.color.alpha >= chosen.alpha)
        assertEquals(chosen.red, variable.color.red, .005f)
        assertEquals(chosen.green, variable.color.green, .005f)
        assertEquals(chosen.blue, variable.color.blue, .005f)
        assertTrue(variable.contrast(variable.readable(Color.Gray)) >= 4.5f)
    }

    @Test fun uiFontScalePreviewAndResetWithStaleContextAndNestedTheme() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode, PreferKey.fontScale)
        val saved = prefs.all.filterKeys { it in keys }
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val root = FrameLayout(activity)
        activity.setContentView(root)
        AppConfig.isEInkMode = false
        AppConfig.themeMode = "1"
        prefs.edit().putString(PreferKey.themeMode, "1").putInt(PreferKey.fontScale, 0).commit()
        val initial = UiDesignSettings(engine = UiDesignEngine.MATERIAL_EXPRESSIVE, uiFontScale = 9)
        UiDesignPreferences.write(activity, initial)
        // This host is genuinely wrapped at 0.9, like a legacy activity that has
        // not reopened after changing the UI font size.
        val staleContext = AppContextWrapper.wrap(activity)
        val host = ComposeView(staleContext).apply { id = View.generateViewId() }
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        var outer = 0f
        var inner = 0f
        var outerDp = 0f
        var innerDp = 0f
        try {
            host.setContent { LegadoComposeTheme {
                val density = LocalDensity.current
                SideEffect { outer = density.fontScale; outerDp = density.density }
                LegadoComposeTheme {
                    val innerDensity = LocalDensity.current
                    SideEffect { inner = innerDensity.fontScale; innerDp = innerDensity.density }
                }
            } }
            fun assertScale(expected: Float) {
                repeat(20) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 360, 640)
                }
                assertEquals(expected, outer, .001f)
                assertEquals(expected, inner, .001f)
                assertEquals(staleContext.resources.displayMetrics.density, outerDp, .001f)
                assertEquals(outerDp, innerDp, .001f)
            }
            assertScale(.9f)
            assertEquals(.9f, staleContext.resources.configuration.fontScale, .001f)
            UiDesignPreferences.write(activity, initial.copy(uiFontScale = 12))
            assertScale(1.2f)
            UiDesignPreferences.write(activity, initial.copy(uiFontScale = 0))
            assertScale(sysConfiguration.fontScale)
            assertEquals("Legacy context awaits safe reopening", .9f, staleContext.resources.configuration.fontScale, .001f)
        } finally {
            host.disposeComposition()
            owner.pause().stop().destroy()
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                saved.forEach { (key,value) -> when(value) {
                    is String -> edit.putString(key,value)
                    is Int -> edit.putInt(key,value)
                    is Boolean -> edit.putBoolean(key,value)
                    else -> Unit
                } }
            }.commit()
        }
    }
}
