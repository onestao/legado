package io.legado.app.help.config

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Observer
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.eventObservable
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
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Duration

/**
 * Real preference listener, kit projection, ThemeStore, theme providers, bus
 * delivery, hot Compose state preservation, and explicit legacy Activity recreate. This intentionally
 * avoids the full MainActivity's network/reader initialization in JVM tests.
 * It is NOT an Android-16 device reproduction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeThemeModeTransitionTest {
    @Before fun resources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun actualPreferenceChangesPublishOneEventAndHotApplyWithoutRecreate() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.defaultSharedPreferences
        val saved = prefs.all.toMap()
        val savedMode = AppConfig.themeMode
        val savedInk = AppConfig.isEInkMode
        val savedNightMode = AppCompatDelegate.getDefaultNightMode()
        val events = mutableListOf<String>()
        val observable = eventObservable<String>(EventBus.RECREATE)
        val observer = Observer<String> { events += it }
        // No custom appearance kit in this test; all resource colors remain real.
        prefs.edit().putString(PreferKey.themeMode, "1")
            .remove(PreferKey.currentAppearanceKitId).commit()
        AppConfig.themeMode = "1"
        AppConfig.isEInkMode = false
        ThemeConfig.applyDayNightInit(app)
        prefs.registerOnSharedPreferenceChangeListener(AppConfig)
        observable.observeForever(observer)
        val owner = Robolectric.buildActivity(ThemeModeFixtureActivity::class.java).setup()

        fun drain(activity: ThemeModeFixtureActivity, frames: Int = 8) {
            repeat(frames) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                activity.root.measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
                )
                activity.root.layout(0, 0, 360, 640)
            }
        }

        fun awaitModeEvent(before: Int, mode: String): String {
            // Projection uses Dispatchers.IO. Pump the actual UI Looper while
            // waiting for the worker, never replace the production dispatcher.
            val deadline = System.nanoTime() + 10_000_000_000L
            while (events.size == before && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                Thread.sleep(5)
            }
            assertEquals("one actual RECREATE event for mode $mode", before + 1, events.size)
            assertEquals(mode, prefs.getString(PreferKey.themeMode, null))
            assertEquals(mode, AppConfig.themeMode)
            assertEquals(mode == "3", AppConfig.isEInkMode)
            assertEquals(
                if (mode == "0") AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else if (AppConfig.isNightTheme) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                AppCompatDelegate.getDefaultNightMode()
            )
            val event = events.last()
            val generation = ThemeModeTransitionGate.generationOf(event)
            assertNotNull("mode transition must be generation tagged", generation)
            assertEquals(generation, ThemeConfig.committedModeTransitionGeneration())
            return event
        }

        fun hotApplyAndCheck(mode: String, count: Int, before: Map<Int, ThemeModeFixtureActivity.Capture>) {
            val current = owner.get()
            drain(current, 16)
            assertSame(current, owner.get())
            assertEquals("both actual Compose hosts entered composition", setOf(0, 1), current.captures.keys)
            current.captures.forEach { (index, capture) ->
                assertEquals(mode, capture.mode)
                assertEquals(capture.material, capture.miuix)
                assertEquals(capture.material.luminance() < 0.5f, AppConfig.isNightTheme)
                // E-Ink can deliberately choose the non-expressive theme provider.
                // Ordinary day/night/follow switches must retain local Compose state.
                val previous = before[index]
                if (previous != null && previous.mode != "3" && mode != "3") {
                    assertSame(previous.rememberedToken, capture.rememberedToken)
                }
            }
            assertEquals("lifecycle replay must not emit a duplicate event", count, events.size)
        }

        try {
            drain(owner.get())
            for (engine in UiDesignEngine.entries) {
                UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(
                    engine = engine, colorMode = UiDesignColorMode.EXISTING
                ))
                drain(owner.get())
                for (mode in listOf("0", "2", "3", "1", "2", "0")) {
                    if (AppConfig.themeMode == mode) continue
                    val before = events.size
                    val capturesBefore = owner.get().captures.toMap()
                    prefs.edit().putString(PreferKey.themeMode, mode).commit()
                    val event = awaitModeEvent(before, mode)
                    assertTrue(owner.get().gate.shouldHandle(event))
                    assertFalse(owner.get().gate.shouldHandle(event))
                    hotApplyAndCheck(mode, before + 1, capturesBefore)
                }
            }
            // Retained-value stores resume at a future frame boundary. Exercise
            // an actual stop -> mode commit -> resume while preserving the owner.
            val backgroundCaptures = owner.get().captures.toMap()
            owner.pause().stop()
            val backgroundBefore = events.size
            val backgroundMode = if (AppConfig.themeMode == "2") "1" else "2"
            prefs.edit().putString(PreferKey.themeMode, backgroundMode).commit()
            val backgroundEvent = awaitModeEvent(backgroundBefore, backgroundMode)
            owner.restart().start().resume().visible()
            assertTrue(owner.get().gate.shouldHandle(backgroundEvent))
            hotApplyAndCheck(backgroundMode, backgroundBefore + 1, backgroundCaptures)

            // Multiple manual requests on one Looper turn may start old IO work;
            // only the latest preference must commit the global runtime theme.
            val before = events.size
            val rapidCaptures = owner.get().captures.toMap()
            listOf("1", "2", "3", "1").forEach {
                prefs.edit().putString(PreferKey.themeMode, it).commit()
            }
            val event = awaitModeEvent(before, "1")
            assertTrue(owner.get().gate.shouldHandle(event))
            hotApplyAndCheck("1", before + 1, rapidCaptures)
            // A same-mode explicit refresh (e.g. completed restore) stays valid.
            val refreshBefore = events.size
            ThemeConfig.applyDayNight(app)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(refreshBefore + 1, events.size)
            assertEquals("", events.last())
            // A legitimate explicit legacy refresh still rebuilds and renders.
            assertTrue(owner.get().gate.shouldHandle(events.last()))
            val old = owner.get()
            owner.recreate()
            val replacement = owner.get()
            assertNotSame(old, replacement)
            drain(replacement, 16)
            assertEquals(setOf(0, 1), replacement.captures.keys)
        } finally {
            observable.removeObserver(observer)
            prefs.unregisterOnSharedPreferenceChangeListener(AppConfig)
            owner.pause().stop().destroy()
            prefs.edit().clear().apply {
                for ((key, value) in saved) when (value) {
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }.commit()
            AppConfig.themeMode = savedMode
            AppConfig.isEInkMode = savedInk
            AppCompatDelegate.setDefaultNightMode(savedNightMode)
        }
    }
}

/** Two independent actual ComposeView hosts with stable IDs across Activity recreation. */
class ThemeModeFixtureActivity : ComponentActivity() {
    data class Capture(val mode: String?, val material: Color, val miuix: Color, val rememberedToken: Any)
    internal val gate = ThemeActivityRecreationGate()
    val captures = linkedMapOf<Int, Capture>()
    lateinit var root: LinearLayout
        private set

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        gate.initialized(ThemeConfig.committedModeTransitionGeneration())
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        listOf(R.id.main_native_chrome, R.id.settings_overview_content_compose).forEachIndexed { index, id ->
            val compose = ComposeView(this).apply {
                this.id = id
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    LegadoComposeTheme {
                        val mode = AppConfig.themeMode
                        val material = MaterialTheme.colorScheme.background
                        val miuix = MiuixTheme.colorScheme.background
                        val rememberedToken = remember { Any() }
                        SideEffect { captures[index] = Capture(mode, material, miuix, rememberedToken) }
                        Text("Theme $mode")
                    }
                }
            }
            root.addView(compose, LinearLayout.LayoutParams(360, 300))
        }
    }
}
