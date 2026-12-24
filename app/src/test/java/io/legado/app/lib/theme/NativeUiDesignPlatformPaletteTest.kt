package io.legado.app.lib.theme

import android.app.Application
import android.os.Build
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,31], application=Application::class, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeUiDesignPlatformPaletteTest {
    @Before fun onlyNativeResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    private data class Palette(val primary: Color, val onPrimary: Color, val surface: Color, val onSurface: Color)
    private data class Both(val material: Palette, val miuix: Palette)

    @Test fun platformFallbackAndRealProviderMappingInLightAndDark() {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val original=prefs.all.filterKeys { it in keys }
        val oldMode=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val frame=FrameLayout(activity)
        activity.setContentView(frame)
        var view: ComposeView?=null
        fun capture(settings: UiDesignSettings, night: Boolean): Both {
            AppConfig.isEInkMode=false
            AppConfig.themeMode=if(night) "2" else "1"
            UiDesignPreferences.write(activity,settings)
            view?.disposeComposition()
            frame.removeAllViews()
            val compose=ComposeView(activity)
            frame.addView(compose,FrameLayout.LayoutParams(360,640));view=compose
            var captured: Both?=null
            compose.setContent { LegadoComposeTheme {
                val m=MaterialTheme.colorScheme
                val x=MiuixTheme.colorScheme
                val result=Both(Palette(m.primary,m.onPrimary,m.surface,m.onSurface),
                    Palette(x.primary,x.onPrimary,x.surface,x.onSurface))
                SideEffect { captured=result }
            }}
            repeat(16) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                frame.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY))
                frame.layout(0,0,360,640)
            }
            assertEquals(settings,UiDesignPreferences.read(activity))
            return checkNotNull(captured) { "Actual theme provider did not compose" }.also {
                assertEquals("Both selected component engines receive the same roles",it.material,it.miuix)
            }
        }
        try {
            for(night in listOf(false,true)) for(engine in UiDesignEngine.entries) {
                val existing=UiDesignSettings(engine,UiDesignColorMode.EXISTING,0xff087f88.toInt(),"VIBRANT",false)
                val legacy=capture(existing,night)
                assertNull(activity.uiDesignColorSchemeOrNull(existing,night,false))
                assertEquals(ThemeStore.originalAccentColor(activity),ThemeStore.accentColor(activity))
                val seed=existing.copy(colorMode=UiDesignColorMode.SEED)
                val manual=capture(seed,night)
                val generated=UiDesignColorSchemes.seed(seed.seedArgb,night,seed.paletteStyle)
                assertEquals(Palette(generated.primary,generated.onPrimary,generated.surface,generated.onSurface),manual.material)
                assertEquals(generated.primary.toArgb(),ThemeStore.accentColor(activity))
                assertNull(activity.uiDesignColorSchemeOrNull(seed,night,true))
                val system=existing.copy(colorMode=UiDesignColorMode.SYSTEM)
                val resolved=capture(system,night)
                if(Build.VERSION.SDK_INT<31) {
                    assertNull(activity.uiDesignColorSchemeOrNull(system,night,false))
                    assertEquals(0L,activity.uiDesignSystemPaletteFingerprint(system))
                    assertEquals(legacy,resolved)
                    assertEquals(ThemeStore.originalAccentColor(activity),ThemeStore.accentColor(activity))
                } else {
                    val actual=if(night) dynamicDarkColorScheme(activity) else dynamicLightColorScheme(activity)
                    val expected=Palette(actual.primary,actual.onPrimary,actual.surface,actual.onSurface)
                    assertEquals(expected,resolved.material)
                    val resolver=checkNotNull(activity.uiDesignColorSchemeOrNull(system,night,false))
                    assertEquals(expected,Palette(resolver.primary,resolver.onPrimary,resolver.surface,resolver.onSurface))
                    assertEquals(actual.primary.toArgb(),ThemeStore.accentColor(activity))
                    assertEquals(listOf(
                        android.R.color.system_accent1_500,android.R.color.system_accent2_500,android.R.color.system_accent3_500,
                        android.R.color.system_neutral1_500,android.R.color.system_neutral2_500).fold(0L) { hash,id -> hash*31L+activity.getColor(id) },
                        activity.uiDesignSystemPaletteFingerprint(system))
                }
                assertEquals("SYSTEM fallback never rewrites the restored choice",system,UiDesignPreferences.read(activity))
            }
        } finally {
            view?.disposeComposition(); owner.pause().stop().destroy()
            AppConfig.themeMode=oldMode; AppConfig.isEInkMode=oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                original.forEach { (key,value) -> when(value) {
                    is String -> edit.putString(key,value)
                    is Int -> edit.putInt(key,value)
                    is Boolean -> edit.putBoolean(key,value)
                    else -> Unit
                }}
            }.commit()
        }
    }
}
